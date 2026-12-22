package com.okx.app.facilitator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.okx.app.core.FacilitatorGateway;
import com.okx.app.core.AppErrorReason;
import com.okx.app.core.GatewayCommand;
import com.okx.app.core.GatewayResult;
import com.okx.app.core.PaymentException;
import com.okx.app.core.PaymentOperation;
import com.okx.app.crypto.SubscriptionCrypto;
import com.okx.app.crypto.SubscriptionPlanId;
import com.okx.app.protocol.JsonSupport;
import com.okx.app.protocol.PaymentReceipt;
import com.okx.app.protocol.Protocol;
import com.okx.app.protocol.RefundRequest;
import com.okx.app.protocol.credential.ChannelVoucherCredential;
import com.okx.app.protocol.credential.SubscriptionCredential;
import com.okx.app.protocol.intent.ExactIntent;
import com.okx.app.protocol.intent.MeteredIntent;
import com.okx.app.protocol.intent.SubscriptionIntent;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import javax.net.ssl.SSLHandshakeException;
import org.web3j.utils.Numeric;

/** Authenticated Java client for the unified OKX APP/1 Facilitator API. */
public final class OkxFacilitatorGateway implements FacilitatorGateway {
    public static final String API_ROOT = "/api/v6/pay/app/v1";
    private static final int MAX_RETRIES = 3;
    private static final long BASE_RETRY_DELAY_MS = 1_000;
    private static final ObjectMapper JSON = JsonSupport.MAPPER;

    private final OkxAuth auth;
    private final HttpExecutor http;
    private final String baseUrl;
    private final Duration timeout;
    private final AppPayWireMapper wire = new AppPayWireMapper();
    private final SubscriptionCancellationReferenceResolver cancellationResolver;
    private final SubscriptionChangeReferenceResolver changeResolver;
    private final Map<String, GatewayResult> changeReceipts = new ConcurrentHashMap<>();
    private final Map<String, SubscriptionCancellationReferenceResolver.Context> cancellationContexts = new ConcurrentHashMap<>();

    public OkxFacilitatorGateway(OkxFacilitatorConfig config) {
        Objects.requireNonNull(config, "config");
        this.auth = new OkxAuth(config.apiKey, config.secretKey, config.passphrase);
        this.baseUrl = Objects.requireNonNull(config.baseUrl, "baseUrl").replaceAll("/+$", "");
        this.timeout = Objects.requireNonNull(config.requestTimeout, "requestTimeout");
        this.cancellationResolver = config.cancellationReferenceResolver;
        this.changeResolver = config.subscriptionChangeReferenceResolver;
        if (config.httpExecutor != null) {
            this.http = config.httpExecutor;
        } else {
            HttpClient client = config.httpClient != null ? config.httpClient
                    : HttpClient.newBuilder().connectTimeout(config.connectTimeout).build();
            this.http = new JdkHttpExecutor(client);
        }
    }

    @Override
    public GatewayResult execute(GatewayCommand command) throws IOException, InterruptedException {
        Objects.requireNonNull(command, "command");
        return switch (command.offer().intent().kind()) {
            case "exact", "metered" -> executeImmediate(command);
            case "subscription" -> executeSubscription(command);
            case "channel" -> executeChannel(command);
            default -> throw new PaymentException("APP_INVALID_INTENT",
                    "unknown intent: " + command.offer().intent().kind());
        };
    }

    @Override
    public void verify(GatewayCommand command) throws IOException, InterruptedException {
        JsonNode verified = post(API_ROOT + "/verify", wire.verifyRequest(command));
        if (!verified.path("valid").isBoolean() || !verified.path("valid").asBoolean()) {
            String reason = failureReason(verified, AppErrorReason.INVALID_PARAMS);
            throw new PaymentException(reason, reason);
        }
        validateField(verified, "payer", command.mandate().payer());
    }

    @Override
    public GatewayResult settleVerified(GatewayCommand command) throws IOException, InterruptedException {
        return receipt(command, post(API_ROOT + "/settle", wire.settleRequest(command)), null, null);
    }

    @Override
    public GatewayResult resume(GatewayCommand command, PaymentReceipt previous) throws IOException, InterruptedException {
        var change = scheduledChangeContext(command);
        if (change != null) return recoverChange(change);
        JsonNode offer = get(API_ROOT + "/offer?offerId=" + encoded(command.offer().offerId()));
        GatewayResult latest = offerResult(command, offer,
                command.offer().intent() instanceof SubscriptionIntent ? "subscription" : "channel");
        String hash = previous.onchain() == null ? null : previous.onchain().txHash();
        String createId = initialSubscriptionId(command);
        if (createId != null && previous.accessToken() != null
                && "subscription".equals(previous.accessToken().kind())
                && createId.equalsIgnoreCase(previous.accessToken().id())
                && createId.equalsIgnoreCase(latest.reference())
                && command.offer().offerId().equals(value(offer, "offerId"))
                && "subscription".equals(value(offer, "intent"))
                && command.mandate().payer().equalsIgnoreCase(value(offer, "payer"))
                && command.offer().asset().equalsIgnoreCase(value(offer, "token"))
                && command.offer().payee().equalsIgnoreCase(value(offer, "recipient"))
                && offer.path("chainId").asLong(-1) == chainId(command.offer().network())
                && SubscriptionPlanId.canonical(((SubscriptionIntent) command.offer().intent()).plan().planId())
                        .equalsIgnoreCase(value(offer.path("subscription"), "planId"))
                && (hash == null || hash.equalsIgnoreCase(latest.transactionHash()))
                && (latest.status() != PaymentReceipt.Status.success || latest.transactionHash() != null)) {
            return new GatewayResult(latest.status(), latest.payer(),
                    previous.settledAmount() == null ? latest.amount() : previous.settledAmount(),
                    latest.transactionHash(), latest.blockNumber(), latest.confirmations(),
                    latest.reference(), latest.accessKind(), latest.errorCode(), latest.errorMessage(), latest.metadata());
        }
        // Initial CREATE without a hash must match its original signed subId.
        // CHANGE/CHARGE/channel operations still require the exact accepted hash.
        if (hash == null && (command.offer().intent() instanceof ExactIntent || command.offer().intent() instanceof MeteredIntent)) return latest;
        if (hash != null && hash.equalsIgnoreCase(latest.transactionHash())) return latest;
        if (hash != null) {
            JsonNode history = offerTransactions(command.offer().offerId(), null);
            validateField(history, "offerId", command.offer().offerId());
            for (JsonNode row : history.path("transactions")) {
                if (hash.equalsIgnoreCase(value(row, "reference"))) {
                    PaymentReceipt.Status state = status(text(row, "status", "pending"), false);
                    return new GatewayResult(state, command.mandate().payer(), previous.settledAmount(), hash,
                            null, null, latest.reference(), latest.accessKind(),
                            state == PaymentReceipt.Status.failed ? "APP_SETTLE_FAILED" : null,
                            state == PaymentReceipt.Status.failed ? "payment settlement failed" : null, latest.metadata());
                }
            }
        }
        return new GatewayResult(previous.status(), command.mandate().payer(), previous.settledAmount(), hash,
                null, null, createId != null && previous.accessToken() != null
                        ? previous.accessToken().id() : latest.reference(), latest.accessKind(), null, null, latest.metadata());
    }

    /** Discovers the APP/1 capability matrix and runtime Permit2 proxy addresses. */
    public FacilitatorProfile discoverProfile(String network)
            throws IOException, InterruptedException {
        Objects.requireNonNull(network, "network");
        JsonNode capabilities = get(API_ROOT + "/capabilities");
        String protocol = text(capabilities, "protocol", null);
        if (!Protocol.VERSION.equals(protocol)) {
            throw new IOException("facilitator advertises protocol " + protocol
                    + " but Java SDK requires " + Protocol.VERSION);
        }
        JsonNode evm = capabilities.path("methods").path("evm");
        long chainId = chainId(network);
        boolean supportedChain = false;
        for (JsonNode value : evm.path("chains")) {
            if (value.asLong() == chainId) supportedChain = true;
        }
        if (!supportedChain) {
            throw new IOException("facilitator does not support " + network);
        }
        String facilitator = value(evm, "facilitator");
        String permit2 = value(evm, "permit2Address");
        String exactProxy = value(evm, "exactPermit2Proxy");
        String uptoProxy = value(evm, "uptoPermit2Proxy");
        if (facilitator == null || permit2 == null || exactProxy == null || uptoProxy == null) {
            throw new IOException("facilitator APP capability response is missing EVM addresses");
        }
        return new FacilitatorProfile(network, facilitator, facilitator, null,
                permit2, exactProxy, uptoProxy);
    }

    /**
     * Also resolves the subscription contract from the buyer-aware on-chain allowance endpoint.
     * The contract is network-global, while the returned nonce and allowances remain buyer-specific.
     */
    public FacilitatorProfile discoverProfile(String network, String buyer, String token)
            throws IOException, InterruptedException {
        FacilitatorProfile base = discoverProfile(network);
        JsonNode allowance = subscriptionAllowanceStatus(network, buyer, token);
        String subscription = value(allowance, "subscriptionContract");
        String permit2 = first(value(allowance, "permit2Contract"), base.permit2Contract());
        if (subscription == null) {
            throw new IOException("subscription allowance response is missing subscriptionContract");
        }
        return new FacilitatorProfile(network, base.immediateFacilitatorAddress(),
                base.subscriptionFacilitatorAddress(), subscription, permit2,
                base.exactPermit2Spender(), base.meteredPermit2Spender());
    }

    /** Returns the buyer's authoritative Permit2 uint48 nonce and allowance state. */
    public JsonNode subscriptionAllowanceStatus(String network, String buyer, String token)
            throws IOException, InterruptedException {
        String query = "?buyer=" + encoded(buyer)
                + "&token=" + encoded(token)
                + "&chainId=" + chainId(network);
        return get(API_ROOT + "/subscription/allowance-status" + query);
    }

    /** Authoritative APP offer status. */
    public JsonNode offer(String offerId) throws IOException, InterruptedException {
        return get(API_ROOT + "/offer?offerId=" + encoded(offerId));
    }

    /** Authoritative buyer-side subscription rows for APP-Access and restart recovery. */
    public List<BuyerSubscription> subscriptionList(String buyer, int limit, int offset)
            throws IOException, InterruptedException {
        if (limit < 1 || limit > 100) {
            throw new IllegalArgumentException("subscription list limit must be between 1 and 100");
        }
        if (offset < 0) throw new IllegalArgumentException("subscription list offset must not be negative");
        JsonNode rows = get(API_ROOT + "/subscription/list?buyer=" + encoded(buyer)
                + "&limit=" + limit + "&offset=" + offset).path("subscriptions");
        if (!rows.isArray()) throw new IOException("subscription list response is missing subscriptions");
        List<BuyerSubscription> result = new ArrayList<>();
        for (JsonNode row : rows) result.add(JSON.treeToValue(row, BuyerSubscription.class));
        return List.copyOf(result);
    }

    /** Authoritative charge/refund movement history for an APP offer. */
    public JsonNode offerTransactions(String offerId, String type)
            throws IOException, InterruptedException {
        String path = API_ROOT + "/offer/transactions?offerId=" + encoded(offerId);
        if (type != null && !type.isBlank()) {
            if (!"charge".equals(type) && !"refund".equals(type)) {
                throw new IllegalArgumentException("transaction type must be charge or refund");
            }
            path += "&type=" + encoded(type);
        }
        return get(path);
    }

    /** Seller-initiated period charge using the original subscription offerId. */
    public SubscriptionChargeResult subscriptionCharge(String offerId, boolean syncSettle)
            throws IOException, InterruptedException {
        JsonNode response = post(API_ROOT + "/subscription/charge",
                map("offerId", offerId, "syncSettle", syncSettle));
        return new SubscriptionChargeResult(directReceipt(response, offerId),
                response.hasNonNull("period") ? response.path("period").asInt() : null,
                response.path("planChangeTriggered").asBoolean(false),
                value(response, "newSubId"));
    }

    /** Relay a signed cancellation using the original subscription offerId. */
    public PaymentReceipt subscriptionCancel(String offerId,
                                             SubscriptionCancelAuthorization authorization,
                                             boolean syncSettle)
            throws IOException, InterruptedException {
        Objects.requireNonNull(authorization, "authorization");
        if (cancellationResolver != null) cancellationContexts.put(offerId,
                new SubscriptionCancellationReferenceResolver.Context(offerId, authorization.subId(),
                        authorization.action(), authorization.initiator(), authorization.nonce(), authorization.deadline()));
        PaymentReceipt receipt = directReceipt(post(API_ROOT + "/subscription/cancel", map(
                "offerId", offerId,
                "cancelAuthorization", map(
                        "action", authorization.action(),
                        "initiator", authorization.initiator(),
                        "subId", authorization.subId(),
                        "nonce", authorization.nonce(),
                        "deadline", authorization.deadline(),
                        "signature", authorization.signature()),
                "syncSettle", syncSettle)), offerId);
        if (receipt.onchain() == null && receipt.status() != PaymentReceipt.Status.failed) {
            String hash = subscriptionCancellationReference(offerId, null);
            if (hash != null) return new PaymentReceipt(receipt.protocol(), receipt.offerId(), receipt.status(), receipt.settledAmount(),
                    new PaymentReceipt.OnchainInfo(hash, null, null), receipt.accessToken(), receipt.failure(), receipt.signature(), receipt.issuedAt());
        }
        return receipt;
    }

    /** Read-only recovery; never repeats the cancel POST, even after a timeout. */
    public String subscriptionCancellationReference(String offerId, String subId) {
        var context = cancellationContexts.get(offerId);
        if (context != null && subId != null && !context.subId().equalsIgnoreCase(subId)) return null;
        if (context == null && subId != null) context = new SubscriptionCancellationReferenceResolver.Context(offerId, subId, 0, null, null, null);
        if (cancellationResolver == null || context == null) return null;
        try {
            String hash = cancellationResolver.resolve(context);
            return hash != null && hash.matches("(?i)0x[0-9a-f]{64}") ? hash : null;
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt(); return null;
        } catch (Exception unavailable) { return null; } // Preserve the accepted receipt.
    }

    /** Relay a payer-signed cancellation of a pending plan change. */
    public PaymentReceipt subscriptionCancelPendingChange(
            String offerId, SubscriptionPendingChangeCancelAuthorization authorization,
            boolean syncSettle) throws IOException, InterruptedException {
        Objects.requireNonNull(authorization, "authorization");
        var change = new SubscriptionChangeReferenceResolver.Context("cancel-pending", offerId,
                authorization.subId(), authorization.newSubId(), null, null, null, authorization.nonce(), authorization.deadline());
        rememberChange(change);
        PaymentReceipt accepted = directReceipt(post(API_ROOT + "/subscription/cancel-pending-change", map(
                "offerId", offerId,
                "authorization", map(
                        "subId", authorization.subId(),
                        "newSubId", authorization.newSubId(),
                        "nonce", authorization.nonce(),
                        "deadline", authorization.deadline(),
                        "signature", authorization.signature()),
                "syncSettle", syncSettle)), offerId);
        if (accepted.status() == PaymentReceipt.Status.failed) changeReceipts.put(changeKey(change),
                new GatewayResult(PaymentReceipt.Status.failed, null, "0", null, null, null, null, null,
                        "APP_SETTLE_FAILED", "pending change cancellation failed"));
        return subscriptionChangeReceipt(change);
    }

    /** Only reads current-action evidence. Never polls an offer's unrelated latest transaction or resubmits a write. */
    public PaymentReceipt subscriptionChangeReceipt(SubscriptionChangeReferenceResolver.Context context) {
        return recoverChange(context).toReceipt(context.offerId());
    }

    private void rememberChange(SubscriptionChangeReferenceResolver.Context c) {
        changeReceipts.putIfAbsent(changeKey(c), new GatewayResult(PaymentReceipt.Status.pending, null, "0", null,
                null, null, c.subId(), "subscription", null, null));
    }

    private GatewayResult recoverChange(SubscriptionChangeReferenceResolver.Context c) {
        rememberChange(c);
        GatewayResult accepted = changeReceipts.get(changeKey(c));
        if (accepted.status() != PaymentReceipt.Status.pending || changeResolver == null) return accepted;
        try {
            String hash = changeResolver.resolve(c);
            if (hash != null && hash.matches("(?i)0x[0-9a-f]{64}")) {
                var terminal = new GatewayResult(PaymentReceipt.Status.success, accepted.payer(), "0", hash,
                        null, null, c.subId(), "subscription", null, null);
                changeReceipts.put(changeKey(c), terminal);
                return terminal;
            }
        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        catch (Exception unavailable) { /* Keep accepted pending; never borrow CREATE/upgrade/schedule hash. */ }
        return accepted;
    }

    private static String changeKey(SubscriptionChangeReferenceResolver.Context c) {
        return c.offerId() + ":" + c.action() + ":" + c.subId().toLowerCase(java.util.Locale.ROOT) + ":"
                + c.newSubId().toLowerCase(java.util.Locale.ROOT) + ":" + (c.nonce() == null ? "" :
                (c.nonce().startsWith("0x") ? new java.math.BigInteger(c.nonce().substring(2), 16) : new java.math.BigInteger(c.nonce())).toString())
                + ":" + (c.deadline() == null ? "" : c.deadline());
    }

    private static SubscriptionChangeReferenceResolver.Context scheduledChangeContext(GatewayCommand command) {
        if (!(command.offer().intent() instanceof SubscriptionIntent intent) || intent.changeFrom() == null
                || intent.changeFrom().effectiveAt() != SubscriptionIntent.ChangeEffectiveAt.period_end
                || !(command.mandate().credential() instanceof SubscriptionCredential credential)) return null;
        long chain = chainId(command.offer().network());
        String id = Numeric.toHexString(SubscriptionCrypto.termsDigest(credential.terms(), chain, intent.contract()));
        return new SubscriptionChangeReferenceResolver.Context("schedule", command.offer().offerId(),
                intent.changeFrom().fromSubId(), id, chain, intent.contract(), intent.plan().tier(), null, null);
    }

    /**
     * Seller-initiated refund — not a GatewayCommand/challenge flow, so this returns a
     * PaymentReceipt directly rather than going through PaymentService/IntentHandler.
     */
    public PaymentReceipt refund(RefundRequest request) throws IOException, InterruptedException {
        Objects.requireNonNull(request, "request");
        JsonNode response = post(API_ROOT + "/refund", wire.refundRequest(request));
        validateSuccessFlag(response);
        validateField(response, "offerId", request.refundOfferId());
        validateField(response, "intent", "refund");
        validateField(response, "method", "evm");
        String responseProtocol = value(response, "protocol");
        if (!Protocol.VERSION.equals(responseProtocol)) {
            throw new PaymentException("APP_PROTOCOL_MISMATCH",
                    "facilitator refund receipt protocol must be " + Protocol.VERSION);
        }
        boolean success = response.path("success").asBoolean(false);
        String rawStatus = text(response, "status", "pending");
        PaymentReceipt.Status status = status(rawStatus, success);
        PaymentReceipt.Failure failure = status == PaymentReceipt.Status.failed
                ? receiptFailure(response) : null;
        return new PaymentReceipt(Protocol.VERSION,
                first(value(response, "offerId"), request.refundOfferId()),
                status, value(response, "settledAmount"), onchain(response), null, failure, null,
                parseInstant(value(response, "timestamp")));
    }

    private GatewayResult executeImmediate(GatewayCommand command)
            throws IOException, InterruptedException {
        if (command.operation() == PaymentOperation.STATUS) {
            return offerResult(command,
                    get(API_ROOT + "/offer?offerId=" + encoded(requiredReference(command))), null);
        }
        JsonNode verified = post(API_ROOT + "/verify", wire.verifyRequest(command));
        if (!verified.path("valid").asBoolean(false)) {
            String reason = failureReason(verified, AppErrorReason.INVALID_PARAMS);
            return new GatewayResult(PaymentReceipt.Status.failed, command.mandate().payer(),
                    amount(command), null, null, null, null, null, reason, reason);
        }
        return receipt(command, post(API_ROOT + "/settle", wire.settleRequest(command)),
                null, null);
    }

    private GatewayResult executeSubscription(GatewayCommand command)
            throws IOException, InterruptedException {
        var change = scheduledChangeContext(command);
        if (change != null && command.operation() == PaymentOperation.STATUS) return recoverChange(change);
        if (command.operation() == PaymentOperation.STATUS) {
            String offerId = requiredReference(command);
            return offerResult(command, get(API_ROOT + "/offer?offerId=" + encoded(offerId)),
                    "subscription");
        }
        if (command.operation() == PaymentOperation.CHARGE) {
            String offerId = requiredReference(command);
            return receipt(command, post(API_ROOT + "/subscription/charge",
                    map("offerId", offerId, "syncSettle", command.syncSettle())),
                    offerId, "subscription");
        }
        if (command.operation() != PaymentOperation.PAY
                && command.operation() != PaymentOperation.CREATE
                && command.operation() != PaymentOperation.CHANGE) {
            throw new PaymentException("APP_INVALID_OPERATION",
                    "subscription operation is not implemented: " + command.operation());
        }
        if (change != null) rememberChange(change);
        JsonNode settled = post(API_ROOT + "/settle", wire.settleRequest(command));
        // Validate the mutation's receipt before attempting optional enrichment.
        // A failed detail read must not discard an accepted payment and cause
        // PaymentService to submit the same operation again on the next request.
        GatewayResult accepted = receipt(command, settled, null, "subscription");
        if (change != null) {
            if (accepted.status() == PaymentReceipt.Status.failed) changeReceipts.put(changeKey(change),
                    new GatewayResult(accepted.status(), accepted.payer(), "0", null, null, null,
                            change.subId(), "subscription", accepted.errorCode(), accepted.errorMessage()));
            return recoverChange(change);
        }
        if (accepted.status() != PaymentReceipt.Status.success) {
            // Candidate identity is evidence for recovery, NOT an active entitlement.
            // Transport releases neither business content nor access on pending.
            return receipt(command, settled, initialSubscriptionId(command), "subscription");
        }
        try {
            JsonNode offer = get(API_ROOT + "/offer?offerId=" + encoded(command.offer().offerId()));
            validateResponse(command, offer);
            return receipt(command, settled, value(offer.path("subscription"), "subId"), "subscription");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException unavailableDetail) {
            // Payment evidence is still valid. Missing subscription identity is
            // recovered by a separate read-only status query, never a new POST.
        }
        return accepted;
    }

    private GatewayResult executeChannel(GatewayCommand command)
            throws IOException, InterruptedException {
        ChannelVoucherCredential credential =
                (ChannelVoucherCredential) command.mandate().credential();
        return switch (command.operation()) {
            case OPEN, TOP_UP, SETTLE -> receipt(command,
                    post(API_ROOT + "/settle", wire.settleRequest(command)),
                    credential.channelId(), "channel");
            case CLOSE -> receipt(command,
                    post(API_ROOT + "/session/close", wire.channelCloseRequest(command)),
                    credential.channelId(), "channel");
            case STATUS -> offerResult(command,
                    get(API_ROOT + "/offer?offerId=" + encoded(requiredReference(command))),
                    "channel");
            default -> throw new PaymentException("APP_INVALID_OPERATION",
                    "channel operation does not use the Facilitator: " + command.operation());
        };
    }

    private GatewayResult receipt(GatewayCommand command, JsonNode response,
                                  String accessReference, String accessKind) {
        validateResponse(command, response);
        validateSuccessFlag(response);
        String responseProtocol = value(response, "protocol");
        if (!Protocol.VERSION.equals(responseProtocol)) {
            throw new PaymentException("APP_PROTOCOL_MISMATCH",
                    "facilitator receipt protocol must be " + Protocol.VERSION);
        }
        boolean success = response.path("success").asBoolean(false);
        String rawStatus = text(response, "status", "pending");
        PaymentReceipt.Status status = status(rawStatus, success);
        String errorCode = status == PaymentReceipt.Status.failed
                ? failureReason(response, AppErrorReason.INTERNAL_ERROR) : null;
        Map<String, String> metadata = new LinkedHashMap<>();
        put(metadata, "channelId", value(response, "channelId"));
        put(metadata, "deposit", value(response, "deposit"));
        put(metadata, "settledOnChain", value(response, "settledOnChain"));
        put(metadata, "sessionStatus", value(response, "sessionStatus"));
        return new GatewayResult(status,
                text(response, "payer", command.mandate().payer()),
                text(response, "settledAmount", amount(command)),
                value(response, "reference"), null, null,
                accessReference, accessKind, errorCode, errorCode, metadata);
    }

    private PaymentReceipt directReceipt(JsonNode response, String fallbackOfferId) {
        validateSuccessFlag(response);
        validateField(response, "offerId", fallbackOfferId);
        validateField(response, "method", "evm");
        validateField(response, "intent", "subscription");
        String responseProtocol = value(response, "protocol");
        if (responseProtocol != null && !Protocol.VERSION.equals(responseProtocol)) {
            throw new PaymentException("APP_PROTOCOL_MISMATCH",
                    "facilitator receipt protocol must be " + Protocol.VERSION);
        }
        boolean success = response.path("success").asBoolean(false);
        PaymentReceipt.Status status = status(text(response, "status", "pending"), success);
        PaymentReceipt.Failure failure = status == PaymentReceipt.Status.failed
                ? receiptFailure(response) : null;
        return new PaymentReceipt(Protocol.VERSION, first(value(response, "offerId"), fallbackOfferId),
                status, value(response, "settledAmount"), onchain(response), null, failure, null,
                parseInstant(value(response, "timestamp")));
    }

    private GatewayResult offerResult(GatewayCommand command, JsonNode response, String accessKind) {
        validateResponse(command, response);
        validateField(response, "token", command.offer().asset());
        validateField(response, "recipient", command.offer().payee());
        if (response.hasNonNull("chainId") && response.path("chainId").asLong() != chainId(command.offer().network())) {
            throw new PaymentException("APP_RECEIPT_MISMATCH", "Facilitator response chain binding mismatch");
        }
        if (command.mandate().credential() instanceof ChannelVoucherCredential credential) {
            validateField(response.path("session"), "channelId", credential.channelId());
        }
        String rawStatus = text(response, "status", "pending");
        PaymentReceipt.Status status = status(rawStatus,
                "success".equalsIgnoreCase(rawStatus));
        String accessReference = null;
        if ("subscription".equals(accessKind)) {
            accessReference = value(response.path("subscription"), "subId");
        } else if ("channel".equals(accessKind)) {
            accessReference = value(response.path("session"), "channelId");
        }
        Map<String, String> metadata = new LinkedHashMap<>();
        JsonNode session = response.path("session");
        put(metadata, "channelId", value(session, "channelId"));
        put(metadata, "deposit", value(session, "deposit"));
        put(metadata, "settledOnChain", value(session, "settledOnChain"));
        put(metadata, "sessionStatus", value(session, "sessionStatus"));
        return new GatewayResult(status, value(response, "payer"),
                first(value(response, "settledAmount"), value(response, "amount")),
                value(response, "reference"), null, null,
                accessReference, accessKind,
                status == PaymentReceipt.Status.failed ? "APP_OFFER_FAILED" : null,
                status == PaymentReceipt.Status.failed ? "facilitator offer failed" : null,
                metadata);
    }

    private JsonNode post(String path, Object body) throws IOException, InterruptedException {
        return request("POST", path, JSON.writeValueAsString(body));
    }

    private JsonNode get(String path) throws IOException, InterruptedException {
        return request("GET", path, null);
    }

    private JsonNode request(String method, String path, String body)
            throws IOException, InterruptedException {
        for (int attempt = 0; ; attempt++) {
            HttpExecutor.HttpResult response;
            try {
                response = http.execute(method, URI.create(baseUrl + path), body,
                        auth.headers(method, path, body), timeout);
            } catch (SSLHandshakeException e) {
                // A TLS handshake failure happens before an HTTP request can be delivered.
                // Retrying only this transport phase is safe even for settlement POSTs; generic
                // I/O failures remain non-retryable because their delivery state is ambiguous.
                if (attempt >= MAX_RETRIES) throw e;
                Thread.sleep(BASE_RETRY_DELAY_MS * (1L << attempt));
                continue;
            }
            if (attempt < MAX_RETRIES && retryable(response)) {
                Thread.sleep(BASE_RETRY_DELAY_MS * (1L << attempt));
                continue;
            }
            return unwrap(response);
        }
    }

    private static boolean retryable(HttpExecutor.HttpResult response) {
        if (response.statusCode() == 429) return true;
        if (response.statusCode() >= 200 && response.statusCode() < 300) {
            try {
                return "50011".equals(JSON.readTree(response.body()).path("code").asText());
            } catch (Exception ignored) {
                return false;
            }
        }
        return false;
    }

    private static String failureReason(JsonNode response, AppErrorReason fallback) {
        String explicit = first(value(response, "errorReason"), value(response, "error_reason"));
        return AppErrorReason.fromWireValue(explicit).orElse(fallback).wireValue();
    }

    private static PaymentReceipt.Failure receiptFailure(JsonNode response) {
        String reason = failureReason(response, AppErrorReason.INTERNAL_ERROR);
        return new PaymentReceipt.Failure(reason, reason);
    }

    private static JsonNode unwrap(HttpExecutor.HttpResult response) throws IOException {
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("facilitator HTTP " + response.statusCode());
        }
        JsonNode root;
        try {
            root = JSON.readTree(response.body());
        } catch (IOException | IllegalArgumentException invalid) {
            // Parser exceptions can include fragments of the response.
            throw new IOException("invalid Facilitator JSON response");
        }
        if (root == null || root.isMissingNode()) throw new IOException("invalid Facilitator JSON response");
        if (!root.has("code")) return root;
        String code = root.path("code").asText();
        if ("0".equals(code)) {
            JsonNode data = root.get("data");
            return data == null || data.isNull() ? JSON.createObjectNode() : data;
        }
        // Only use upstream text for legacy classification. Never expose it as the message.
        String explicit = first(value(root, "errorReason"), value(root, "error_reason"));
        var reason = AppErrorReason.fromWireValue(explicit).or(() -> AppErrorReason.fromWireValue(code));
        if (reason.isPresent()) {
            String wire = reason.get().wireValue();
            throw new PaymentException(wire, wire);
        }
        String message = first(value(root, "errorMessage"), value(root, "error_message"), value(root, "msg"));
        if ("APP_PAY_INVALID_PARAMS".equals(code) || (message != null && message.startsWith("Invalid challenge.request:"))) {
            throw new PaymentException("invalid_params", "invalid_params");
        }
        // Keep the transport failure boundary for unknown business codes.
        throw new IOException("internal_error");
    }

    private static String amount(GatewayCommand command) {
        if (command.actualAmount() != null) return command.actualAmount();
        if (command.offer().intent() instanceof ExactIntent exact) return exact.amount();
        if (command.offer().intent() instanceof MeteredIntent metered) return metered.ceiling();
        if (command.offer().intent() instanceof SubscriptionIntent subscription) {
            return subscription.initialCharge() == null ? subscription.amountPerPeriod()
                    : subscription.initialCharge().totalAmount();
        }
        return null;
    }

    private static String initialSubscriptionId(GatewayCommand command) {
        if ((command.operation() != PaymentOperation.PAY && command.operation() != PaymentOperation.CREATE)
                || !(command.offer().intent() instanceof SubscriptionIntent subscription)
                || subscription.changeFrom() != null || subscription.plan() == null
                || !(command.mandate().credential() instanceof SubscriptionCredential credential)
                || credential.terms().changeEffectiveAt() != 0 || credential.terms().changeFromSubId() == null
                || !credential.terms().changeFromSubId().matches("(?i)0x0{64}")) return null;
        return Numeric.toHexString(SubscriptionCrypto.termsDigest(credential.terms(),
                chainId(command.offer().network()), subscription.contract()));
    }

    private static PaymentReceipt.Status status(String raw, boolean success) {
        if ("timeout".equalsIgnoreCase(raw)) return PaymentReceipt.Status.timeout;
        if ("pending".equalsIgnoreCase(raw) || "processing".equalsIgnoreCase(raw)
                || "settling".equalsIgnoreCase(raw)) {
            return PaymentReceipt.Status.pending;
        }
        if ("success".equalsIgnoreCase(raw) || "confirmed".equalsIgnoreCase(raw)) return PaymentReceipt.Status.success;
        if ("failed".equalsIgnoreCase(raw)) return PaymentReceipt.Status.failed;
        throw new PaymentException("APP_RECEIPT_MISMATCH", "unknown Facilitator payment status");
    }

    private static PaymentReceipt.OnchainInfo onchain(JsonNode response) {
        String reference = value(response, "reference");
        return reference == null ? null : new PaymentReceipt.OnchainInfo(reference, null, null);
    }

    private static void validateSuccessFlag(JsonNode response) {
        if (("success".equalsIgnoreCase(value(response, "status")) || "confirmed".equalsIgnoreCase(value(response, "status"))) && response.hasNonNull("success") &&
                (!response.path("success").isBoolean() || !response.path("success").asBoolean())) {
            throw new PaymentException("APP_RECEIPT_MISMATCH", "contradictory Facilitator success flag");
        }
    }

    private static void validateResponse(GatewayCommand command, JsonNode response) {
        validateField(response, "protocol", Protocol.VERSION);
        validateField(response, "method", "evm");
        validateField(response, "offerId", command.offer().offerId());
        String intent = switch (command.offer().intent().kind()) {
            case "exact" -> "charge";
            case "metered" -> "upto";
            case "channel" -> "session";
            default -> command.offer().intent().kind();
        };
        validateField(response, "intent", intent);
        validateField(response, "payer", command.mandate().payer());
    }

    private static void validateField(JsonNode response, String field, String expected) {
        if (response.hasNonNull(field) && expected != null &&
                (!response.path(field).isTextual() || !expected.equalsIgnoreCase(response.path(field).asText()))) {
            throw new PaymentException("APP_RECEIPT_MISMATCH", "Facilitator response " + field + " binding mismatch");
        }
    }

    private static String requiredReference(GatewayCommand command) {
        if (command.reference() == null || command.reference().isBlank()) {
            throw new PaymentException("APP_REFERENCE_REQUIRED", "operation requires an offerId");
        }
        return command.reference();
    }

    private static Instant parseInstant(String value) {
        if (value == null) return Instant.now();
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException e) {
            return Instant.now();
        }
    }

    private static long chainId(String network) {
        if (network == null || !network.startsWith("eip155:")) {
            throw new PaymentException("APP_INVALID_NETWORK", "network must be eip155:<chainId>");
        }
        return Long.parseLong(network.substring("eip155:".length()));
    }

    private static String encoded(String value) {
        return URLEncoder.encode(Objects.requireNonNull(value, "query value"), StandardCharsets.UTF_8);
    }

    private static String text(JsonNode node, String field, String fallback) {
        JsonNode value = node == null ? null : node.get(field);
        return value == null || value.isNull() || value.asText().isBlank() ? fallback : value.asText();
    }

    private static String value(JsonNode node, String field) {
        if (node == null || node.isMissingNode()) return null;
        JsonNode value = node.get(field);
        return value == null || value.isNull() || value.asText().isBlank() ? null : value.asText();
    }

    private static String first(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) return value;
        }
        return null;
    }

    private static Map<String, Object> map(Object... entries) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i < entries.length; i += 2) {
            result.put((String) entries[i], entries[i + 1]);
        }
        return result;
    }

    private static void put(Map<String, String> target, String key, String value) {
        if (value != null) target.put(key, value);
    }
}
