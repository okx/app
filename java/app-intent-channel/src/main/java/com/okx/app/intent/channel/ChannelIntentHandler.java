package com.okx.app.intent.channel;

import com.okx.app.core.FacilitatorGateway;
import com.okx.app.core.GatewayCommand;
import com.okx.app.core.GatewayResult;
import com.okx.app.core.IntentHandler;
import com.okx.app.core.PaymentContext;
import com.okx.app.core.PaymentException;
import com.okx.app.core.PaymentOperation;
import com.okx.app.crypto.ChannelCrypto;
import com.okx.app.crypto.EvmSignatureVerifier;
import com.okx.app.protocol.PaymentMandate;
import com.okx.app.protocol.PaymentOffer;
import com.okx.app.protocol.PaymentReceipt;
import com.okx.app.protocol.credential.ChannelVoucherCredential;
import com.okx.app.protocol.intent.ChannelIntent;

import java.io.IOException;
import java.math.BigInteger;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/** Complete Seller-side channel lifecycle: open, top-up, voucher, settle, close and status. */
public final class ChannelIntentHandler implements IntentHandler {
    private static final String ZERO_ADDRESS = "0x0000000000000000000000000000000000000000";
    private static final BigInteger UINT256_MAX = BigInteger.ONE.shiftLeft(256).subtract(BigInteger.ONE);
    private static final Set<PaymentOperation> OPERATIONS = Set.of(
            PaymentOperation.OPEN, PaymentOperation.TOP_UP,
            PaymentOperation.VOUCHER, PaymentOperation.CLOSE);

    private final FacilitatorGateway gateway;
    private final ChannelStateStore store;
    private final ChannelPayeeSigner payeeSigner;
    private final ChannelNonceProvider nonceProvider;
    private final BigInteger defaultDeadline;
    private final ConcurrentHashMap<String, ReentrantLock> channelLocks = new ConcurrentHashMap<>();

    public ChannelIntentHandler(FacilitatorGateway gateway, ChannelStateStore store,
                                ChannelPayeeSigner payeeSigner) {
        this(gateway, store, payeeSigner, new UuidChannelNonceProvider(), UINT256_MAX);
    }

    public ChannelIntentHandler(FacilitatorGateway gateway, ChannelStateStore store,
                                ChannelPayeeSigner payeeSigner,
                                ChannelNonceProvider nonceProvider,
                                BigInteger defaultDeadline) {
        this.gateway = Objects.requireNonNull(gateway, "gateway");
        this.store = Objects.requireNonNull(store, "store");
        this.payeeSigner = Objects.requireNonNull(payeeSigner, "payeeSigner");
        this.nonceProvider = Objects.requireNonNull(nonceProvider, "nonceProvider");
        this.defaultDeadline = defaultDeadline == null ? UINT256_MAX : defaultDeadline;
    }

    @Override public String intentKind() { return ChannelIntent.KIND; }
    @Override public Set<String> credentialKinds() { return Set.of(ChannelVoucherCredential.KIND); }
    @Override public Set<PaymentOperation> operations() { return OPERATIONS; }

    @Override
    public boolean enforceOfferExpiry(PaymentContext context, PaymentMandate mandate) {
        // An established channel outlives its opening quote. CLOSE still requires
        // its bound OPEN state, voucher/balance checks and a fresh payee signature.
        // Do not relax the original quote window for new funding or consumption.
        return context.operation() != PaymentOperation.CLOSE
                && IntentHandler.super.enforceOfferExpiry(context, mandate);
    }

    @Override
    public Optional<String> attemptId(PaymentContext context, PaymentMandate mandate) {
        ChannelVoucherCredential credential = (ChannelVoucherCredential) mandate.credential();
        if (context.operation() == PaymentOperation.VOUCHER) {
            // A voucher is reusable prepaid capacity. Each protected-resource
            // request must reach the store's atomic debit/CAS path.
            return Optional.empty();
        }
        if (context.operation() == PaymentOperation.TOP_UP && credential.topUpSalt() != null) {
            // Distinct signed top-ups share the channel's original offerId;
            // topUpSalt is the protocol-level identity for one top-up.
            return Optional.of(context.offer().offerId() + "::TOP_UP::"
                    + credential.topUpSalt().toLowerCase(java.util.Locale.ROOT));
        }
        return IntentHandler.super.attemptId(context, mandate);
    }

    @Override
    public PaymentReceipt handle(PaymentContext context, PaymentMandate mandate)
            throws IOException, InterruptedException {
        ChannelVoucherCredential credential = (ChannelVoucherCredential) mandate.credential();
        requireAction(context.operation(), credential.action());
        return switch (context.operation()) {
            case OPEN -> open(context, mandate, credential);
            case TOP_UP -> topUp(context, mandate, credential);
            case VOUCHER -> voucher(context, mandate, credential);
            case CLOSE -> close(context, mandate, credential);
            default -> throw new PaymentException("APP_INVALID_OPERATION", "invalid channel operation");
        };
    }

    @Override
    public PaymentReceipt resume(PaymentContext context, PaymentMandate mandate)
            throws IOException, InterruptedException {
        return resume(context, mandate, new PaymentReceipt(null, context.offer().offerId(),
                PaymentReceipt.Status.pending, null, null, null, null, null, Instant.now()));
    }

    @Override
    public PaymentReceipt resume(PaymentContext context, PaymentMandate mandate, PaymentReceipt previous)
            throws IOException, InterruptedException {
        ChannelVoucherCredential credential = (ChannelVoucherCredential) mandate.credential();
        requireAction(context.operation(), credential.action());
        if (context.operation() == PaymentOperation.VOUCHER) {
            throw new PaymentException("APP_PAYMENT_RESUME_UNSUPPORTED",
                    "a local channel voucher cannot have a pending settlement");
        }
        if (context.operation() == PaymentOperation.CLOSE) {
            var state = store.find(credential.channelId()).orElseThrow(() ->
                    new PaymentException("APP_CHANNEL_NOT_FOUND", "channel not found"));
            validateBinding(context.offer(), mandate.payer(), state);
            var accepted = state.closeAttempt();
            if (accepted != null && !accepted.cumulativeAmount().equals(credential.cumulativeAmount())) {
                throw new PaymentException("APP_CHANNEL_AMOUNT_MISMATCH", "close identity cannot change");
            }
            if (accepted != null && accepted.receipt() != null &&
                    (accepted.receipt().status() == PaymentReceipt.Status.success
                            || accepted.receipt().status() == PaymentReceipt.Status.failed)) {
                if (accepted.receipt().status() == PaymentReceipt.Status.success) {
                    applyCloseSuccess(credential.channelId(), credential.cumulativeAmount(), new GatewayResult(
                            accepted.receipt().status(), state.payer(), credential.cumulativeAmount(),
                            accepted.receipt().onchain() == null ? null : accepted.receipt().onchain().txHash(),
                            null, null, state.channelId(), "channel", null, null));
                }
                return accepted.receipt();
            }
        }
        GatewayResult result = gateway.resume(new GatewayCommand(context.offer(), mandate,
                context.operation(), null, context.offer().offerId(), false), previous);
        if (context.operation() == PaymentOperation.CLOSE && (previous.onchain() == null
                || previous.onchain().txHash() == null
                || !previous.onchain().txHash().equalsIgnoreCase(result.transactionHash()))) {
            return previous;
        }
        String receiptAmount = result.amount();
        if (context.operation() == PaymentOperation.CLOSE) {
            validateBinding(context.offer(), mandate.payer(), store.find(credential.channelId())
                    .orElseThrow(() -> new PaymentException("APP_CHANNEL_NOT_FOUND", "channel not found")));
            rememberCloseReceipt(credential.channelId(), context.offer(), credential.cumulativeAmount(),
                    result.toReceipt(context.offer().offerId(), credential.cumulativeAmount()));
        }
        if (result.status() == PaymentReceipt.Status.success) {
            switch (context.operation()) {
                case OPEN -> {
                    receiptAmount = authoritativeStatusDeposit(result).toString();
                    applyOpenSuccess(context, mandate, credential, result);
                }
                case TOP_UP -> {
                    receiptAmount = authoritativeStatusDeposit(result).toString();
                    applyTopUpSuccess(credential, result);
                }
                case CLOSE -> {
                    receiptAmount = credential.cumulativeAmount();
                    applyCloseSuccess(credential.channelId(), credential.cumulativeAmount(), result);
                }
                default -> throw new PaymentException("APP_INVALID_OPERATION",
                        "invalid pending channel operation");
            }
        }
        return result.toReceipt(context.offer().offerId(), receiptAmount);
    }

    private PaymentReceipt open(PaymentContext context, PaymentMandate mandate,
                                ChannelVoucherCredential credential)
            throws IOException, InterruptedException {
        ChannelIntent intent = (ChannelIntent) context.offer().intent();
        if (!payeeSigner.address().equalsIgnoreCase(context.offer().payee())) {
            throw new PaymentException("APP_CHANNEL_PAYEE_SIGNER_MISMATCH",
                    "channel payee signer does not match the offered payee");
        }
        String signerForId = credential.authorizedSigner() == null
                ? ZERO_ADDRESS : credential.authorizedSigner();
        if (credential.channelId() == null || credential.salt() == null) {
            throw new PaymentException("APP_CHANNEL_FIELDS_REQUIRED",
                    "channelId and salt are required to open a channel");
        }
        long chainId = chainId(context.offer().network());
        String expectedId = ChannelCrypto.channelId(mandate.payer(), context.offer().payee(),
                context.offer().asset(), credential.salt(), signerForId, intent.contract(), chainId);
        if (!expectedId.equalsIgnoreCase(credential.channelId())) {
            throw new PaymentException("APP_CHANNEL_ID_MISMATCH", "channelId does not match channel terms");
        }
        validateFundingAuthorization(context, mandate, credential, intent.deposit(),
                ChannelCrypto.openAuthorizationNonce(mandate.payer(), context.offer().payee(),
                        context.offer().asset(), credential.salt(), signerForId));

        ChannelStateStore.ChannelState existing = store.find(credential.channelId()).orElse(null);
        if (existing != null && !existing.offerId().equals(context.offer().offerId())) {
            throw new PaymentException("APP_CHANNEL_OFFER_MISMATCH",
                    "channelId is already bound to another offerId");
        }
        GatewayResult result = execute(context, mandate);
        if (result.status() == PaymentReceipt.Status.success) {
            applyOpenSuccess(context, mandate, credential, result);
        }
        return result.toReceipt(context.offer().offerId());
    }

    private PaymentReceipt topUp(PaymentContext context, PaymentMandate mandate,
                                 ChannelVoucherCredential credential)
            throws IOException, InterruptedException {
        if (credential.channelId() == null || credential.additionalDeposit() == null
                || credential.topUpSalt() == null) {
            throw new PaymentException("APP_CHANNEL_FIELDS_REQUIRED",
                    "channelId, additionalDeposit and topUpSalt are required for topUp");
        }
        BigInteger additional = decimal(credential.additionalDeposit(), "additionalDeposit");
        if (additional.signum() <= 0) {
            throw new PaymentException("APP_INVALID_AMOUNT", "additionalDeposit must be positive");
        }
        ChannelStateStore.ChannelState state = requireOpen(credential.channelId());
        validateBinding(context.offer(), mandate.payer(), state);
        String expectedNonce = ChannelCrypto.topUpAuthorizationNonce(state.channelId(),
                additional.toString(), state.payer(), credential.topUpSalt());
        validateFundingAuthorization(context, mandate, credential,
                additional.toString(), expectedNonce);

        GatewayResult result = execute(context, mandate);
        if (result.status() == PaymentReceipt.Status.success) {
            applyTopUpSuccess(credential, result);
        }
        return result.toReceipt(context.offer().offerId());
    }

    private PaymentReceipt voucher(PaymentContext context, PaymentMandate mandate,
                                   ChannelVoucherCredential credential) {
        if (credential.channelId() == null || credential.cumulativeAmount() == null
                || credential.signature() == null) {
            throw new PaymentException("APP_CHANNEL_FIELDS_REQUIRED",
                    "channelId, cumulativeAmount and signature are required for voucher");
        }
        BigInteger cumulative = decimal(credential.cumulativeAmount(), "cumulativeAmount");
        BigInteger debit = decimal(context.actualAmount(), "actualAmount");
        if (debit.signum() <= 0) {
            throw new PaymentException("APP_INVALID_AMOUNT", "actualAmount must be positive");
        }
        ChannelIntent intent = (ChannelIntent) context.offer().intent();
        for (int retry = 0; retry < 3; retry++) {
            ChannelStateStore.ChannelState state = requireOpen(credential.channelId());
            validateBinding(context.offer(), mandate.payer(), state);
            if (cumulative.compareTo(state.deposit()) > 0) {
                throw new PaymentException("APP_AMOUNT_EXCEEDS_DEPOSIT", "voucher exceeds channel deposit");
            }
            int comparison = cumulative.compareTo(state.lastAccepted());
            if (comparison < 0) {
                throw new PaymentException("APP_VOUCHER_NOT_MONOTONIC", "voucher amount moved backwards");
            }
            if (comparison == 0 && !credential.signature().equalsIgnoreCase(state.lastSignature())) {
                throw new PaymentException("APP_VOUCHER_SIGNATURE_MISMATCH",
                        "same cumulative amount has a different signature");
            }
            if (comparison > 0 && cumulative.subtract(state.lastAccepted())
                    .compareTo(new BigInteger(intent.minVoucherDelta())) < 0) {
                throw new PaymentException("APP_VOUCHER_DELTA_TOO_SMALL", "voucher delta is below minimum");
            }
            verifyVoucher(context.offer(), credential.channelId(),
                    credential.cumulativeAmount(), credential.signature(), state.authorizedSigner());
            BigInteger available = cumulative.subtract(state.spent());
            if (available.compareTo(debit) < 0) {
                throw new PaymentException("APP_CHANNEL_BALANCE_LOW",
                        "accepted voucher balance is insufficient");
            }
            ChannelStateStore.ChannelState next = copy(state, state.deposit(), cumulative,
                    credential.signature(), state.settledOnChain(), state.spent().add(debit),
                    state.units() + 1, state.state());
            if (store.replace(state.channelId(), state.version(), next)) {
                return new PaymentReceipt(null, context.offer().offerId(), PaymentReceipt.Status.success,
                        debit.toString(), null,
                        new PaymentReceipt.AccessToken(state.channelId(), "channel", null),
                        null, null, Instant.now());
            }
        }
        throw new PaymentException("APP_CHANNEL_CONCURRENT_UPDATE", "channel update retry exhausted");
    }

    private PaymentReceipt close(PaymentContext context, PaymentMandate mandate,
                                 ChannelVoucherCredential request)
            throws IOException, InterruptedException {
        if (request.channelId() == null || request.cumulativeAmount() == null) {
            throw new PaymentException("APP_CHANNEL_FIELDS_REQUIRED",
                    "channelId and cumulativeAmount are required for close");
        }
        ReentrantLock lock = channelLocks.computeIfAbsent(request.channelId(), ignored -> new ReentrantLock());
        lock.lock();
        try {
            BigInteger cumulative = decimal(request.cumulativeAmount(), "cumulativeAmount");
            ChannelStateStore.ChannelState state = requireOpen(request.channelId());
            validateCloseSnapshot(context, mandate, state, cumulative);
            boolean waiver = cumulative.compareTo(state.settledOnChain()) <= 0;
            String voucherSignature = waiver ? "" : state.lastSignature();
            // Preparing the authorization has no submission effect. Nonce/signing
            // failures must leave the channel OPEN and safe to retry.
            BigInteger nonce = nonceProvider.allocate(state.payee(), state.channelId());
            String deadline = defaultDeadline.toString();
            PaymentOffer.Eip712Domain domain = channelDomain(context.offer());
            ChannelVoucherCredential credential = managementCredential("close", state.channelId(),
                    cumulative.toString(), voucherSignature,
                    payeeSigner.signCloseAuthorization(state.channelId(), cumulative.toString(),
                            nonce.toString(), deadline, domain), nonce.toString(), deadline);
            PaymentMandate signed = internalMandate(context.offer(), state.payer(), credential);
            // Signing may race voucher consumption. Re-check the latest snapshot
            // in the freeze CAS, after preparation but before any gateway I/O.
            state = freezeForClose(context, mandate, request.channelId(), cumulative);
            GatewayResult result = execute(context, signed);
            rememberCloseReceipt(state.channelId(), context.offer(), cumulative.toString(),
                    result.toReceipt(context.offer().offerId(), cumulative.toString()));
            if (result.status() == PaymentReceipt.Status.success) {
                applyCloseSuccess(state.channelId(), cumulative.toString(), result);
                channelLocks.remove(state.channelId(), lock);
            }
            return result.toReceipt(context.offer().offerId(), cumulative.toString());
        } finally {
            lock.unlock();
        }
    }

    /** Seller-initiated settlement using the latest locally accepted voucher. */
    public PaymentReceipt settle(PaymentOffer offer, String channelId,
                                 String cumulativeOverride, boolean syncSettle)
            throws IOException, InterruptedException {
        ReentrantLock lock = channelLocks.computeIfAbsent(channelId, ignored -> new ReentrantLock());
        lock.lock();
        try {
            ChannelStateStore.ChannelState state = requireOpen(channelId);
            validateBinding(offer, state.payer(), state);
            BigInteger cumulative = cumulativeOverride == null
                    ? state.lastAccepted() : decimal(cumulativeOverride, "cumulativeAmount");
            if (cumulative.compareTo(state.settledOnChain()) <= 0) {
                return new PaymentReceipt(null, offer.offerId(), PaymentReceipt.Status.success,
                        state.settledOnChain().toString(), null,
                        new PaymentReceipt.AccessToken(channelId, "channel", null),
                        null, null, Instant.now());
            }
            if (!cumulative.equals(state.lastAccepted()) || state.lastSignature() == null) {
                throw new PaymentException("APP_CHANNEL_VOUCHER_REQUIRED",
                        "settle cumulativeAmount must reuse the latest accepted voucher");
            }
            verifyVoucher(offer, channelId, cumulative.toString(),
                    state.lastSignature(), state.authorizedSigner());
            BigInteger nonce = nonceProvider.allocate(state.payee(), channelId);
            String deadline = defaultDeadline.toString();
            PaymentOffer.Eip712Domain domain = channelDomain(offer);
            ChannelVoucherCredential credential = managementCredential("settle", channelId,
                    cumulative.toString(), state.lastSignature(),
                    payeeSigner.signSettleAuthorization(channelId, cumulative.toString(),
                            nonce.toString(), deadline, domain), nonce.toString(), deadline);
            PaymentMandate mandate = internalMandate(offer, state.payer(), credential);
            GatewayResult result = gateway.execute(new GatewayCommand(offer, mandate,
                    PaymentOperation.SETTLE, null, offer.offerId(), syncSettle));
            if (result.status() == PaymentReceipt.Status.success) {
                updateState(channelId, cumulative, state.state());
            }
            return result.toReceipt(offer.offerId());
        } finally {
            lock.unlock();
        }
    }

    /** Recover an already submitted close using its stored offer, without a Buyer credential. */
    public ChannelStatus status(String offerId, String channelId)
            throws IOException, InterruptedException {
        var state = store.find(channelId).orElseThrow(() ->
                new PaymentException("APP_CHANNEL_NOT_FOUND", "channel not found"));
        if (!state.offerId().equals(offerId)) {
            throw new PaymentException("APP_CHANNEL_OFFER_MISMATCH", "channel offerId mismatch");
        }
        var attempt = state.closeAttempt();
        if (attempt == null || attempt.offer() == null) {
            throw new PaymentException("APP_CHANNEL_CLOSE_EVIDENCE_REQUIRED",
                    "status without an offer requires a persisted close attempt");
        }
        return status(attempt.offer(), channelId);
    }

    /** Read-only status. Close recovery matches its accepted hash, not the latest offer action. */
    public ChannelStatus status(PaymentOffer offer, String channelId)
            throws IOException, InterruptedException {
        ReentrantLock lock = channelLocks.computeIfAbsent(channelId, ignored -> new ReentrantLock());
        lock.lock();
        try {
            ChannelStateStore.ChannelState state = store.find(channelId)
                    .orElseThrow(() -> new PaymentException("APP_CHANNEL_NOT_FOUND", "channel not found"));
            validateBinding(offer, state.payer(), state);
            ChannelVoucherCredential credential = new ChannelVoucherCredential(
                    "status", channelId, null, 0, null, null, null, null, null);
            GatewayResult result = null;
            try { result = gateway.execute(new GatewayCommand(offer,
                    internalMandate(offer, state.payer(), credential), PaymentOperation.STATUS,
                    null, offer.offerId(), false));
            } catch (IOException unavailable) {
                if (state.closeAttempt() == null || state.closeAttempt().receipt() == null) throw unavailable;
            }
            if (result != null && ((result.payer() != null && !result.payer().equalsIgnoreCase(state.payer()))
                    || (result.metadata().containsKey("channelId") &&
                    !result.metadata().get("channelId").equalsIgnoreCase(state.channelId())))) {
                throw new PaymentException("APP_RECEIPT_MISMATCH", "Facilitator channel status binding mismatch");
            }
            var attempt = state.closeAttempt();
            PaymentReceipt receipt = attempt == null ? null : attempt.receipt();
            if (attempt != null) {
                validateBinding(attempt.offer(), state.payer(), state);
                BigInteger submitted = decimal(attempt.cumulativeAmount(), "close cumulativeAmount");
                if (submitted.compareTo(state.spent()) < 0 || submitted.compareTo(state.deposit()) > 0
                        || (receipt != null && !offer.offerId().equals(receipt.offerId()))) {
                    throw new PaymentException("APP_RECEIPT_MISMATCH", "stored close operation binding mismatch");
                }
                if (result != null && receipt != null && (receipt.status() == PaymentReceipt.Status.pending
                        || receipt.status() == PaymentReceipt.Status.timeout)
                        && receipt.onchain() != null && receipt.onchain().txHash() != null) {
                    var original = internalMandate(attempt.offer(), state.payer(),
                            managementCredential("close", channelId, attempt.cumulativeAmount(), null, null, null, null));
                    try {
                        GatewayResult recovered = gateway.resume(new GatewayCommand(attempt.offer(), original,
                                PaymentOperation.CLOSE, null, offer.offerId(), false), receipt);
                        // A custom Gateway must not turn another action's success into this close.
                        if (receipt.onchain().txHash().equalsIgnoreCase(recovered.transactionHash())) {
                            receipt = recovered.toReceipt(offer.offerId(), attempt.cumulativeAmount());
                            rememberCloseReceipt(channelId, attempt.offer(), attempt.cumulativeAmount(), receipt);
                        }
                    } catch (IOException unavailable) {
                        // Keep the accepted pending receipt and the frozen local channel.
                    }
                }
                if (receipt != null && receipt.status() == PaymentReceipt.Status.success) {
                    applyCloseSuccess(channelId, attempt.cumulativeAmount(), new GatewayResult(
                            receipt.status(), state.payer(), attempt.cumulativeAmount(),
                            receipt.onchain() == null ? null : receipt.onchain().txHash(), null, null,
                            channelId, "channel", null, null));
                }
            } else if (result != null && result.status() == PaymentReceipt.Status.success) {
                refreshStatus(channelId, result);
            }
            ChannelStateStore.ChannelState current = store.find(channelId)
                    .orElseThrow(() -> new PaymentException("APP_CHANNEL_NOT_FOUND", "channel not found"));
            if (current.closeAttempt() != null) receipt = current.closeAttempt().receipt();
            String upstreamState = result == null ? null : result.metadata().get("sessionStatus");
            BigInteger upstreamSettled = result == null || !result.metadata().containsKey("settledOnChain")
                    ? null : decimal(result.metadata().get("settledOnChain"), "settledOnChain");
            return new ChannelStatus(current.offerId(), current.channelId(), current.payer(),
                    current.payee(), current.deposit(), current.lastAccepted(),
                    current.settledOnChain(), current.spent(), current.units(), current.state(),
                    receipt != null ? receipt : attempt != null || result == null ? null : result.toReceipt(offer.offerId()),
                    upstreamState, upstreamSettled, result == null ? null : result.transactionHash(), result != null,
                    (upstreamState != null && !upstreamState.equals(current.state().name()))
                            || (upstreamSettled != null && upstreamSettled.compareTo(current.settledOnChain()) < 0));
        } finally { lock.unlock(); }
    }

    private void rememberCloseReceipt(String channelId, PaymentOffer offer, String cumulative,
                                      PaymentReceipt receipt) {
        for (int retry = 0; retry < 3; retry++) {
            var current = store.find(channelId).orElseThrow(() ->
                    new PaymentException("APP_CHANNEL_NOT_FOUND", "channel not found"));
            validateBinding(offer, current.payer(), current);
            var prior = current.closeAttempt();
            if (prior != null && !prior.cumulativeAmount().equals(cumulative)) {
                throw new PaymentException("APP_CHANNEL_AMOUNT_MISMATCH", "close identity cannot change");
            }
            if (prior != null && prior.receipt() != null && prior.receipt().onchain() != null) {
                String originalHash = prior.receipt().onchain().txHash();
                String currentHash = receipt.onchain() == null ? null : receipt.onchain().txHash();
                if (originalHash != null && currentHash != null && !originalHash.equalsIgnoreCase(currentHash)) {
                    throw new PaymentException("APP_RECEIPT_MISMATCH", "close transaction hash cannot change");
                }
            }
            if (prior != null && prior.receipt() != null &&
                    (prior.receipt().status() == PaymentReceipt.Status.success
                            || prior.receipt().status() == PaymentReceipt.Status.failed)) return;
            var next = copy(current, current.deposit(), current.lastAccepted(), current.lastSignature(),
                    current.settledOnChain(), current.spent(), current.units(), current.state())
                    .withCloseAttempt(new ChannelStateStore.CloseAttempt(offer, cumulative, receipt));
            if (store.replace(channelId, current.version(), next)) return;
        }
        throw new PaymentException("APP_CHANNEL_CONCURRENT_UPDATE", "close receipt update retry exhausted");
    }

    private GatewayResult execute(PaymentContext context, PaymentMandate mandate)
            throws IOException, InterruptedException {
        return gateway.execute(new GatewayCommand(context.offer(), mandate,
                context.operation(), context.actualAmount(), context.reference(), context.syncSettle()));
    }

    private void applyOpenSuccess(PaymentContext context, PaymentMandate mandate,
                                  ChannelVoucherCredential credential, GatewayResult result) {
        ChannelStateStore.ChannelState existing = store.find(credential.channelId()).orElse(null);
        if (existing != null) {
            if (!existing.offerId().equals(context.offer().offerId())) {
                throw new PaymentException("APP_CHANNEL_OFFER_MISMATCH",
                        "channelId is already bound to another offerId");
            }
            return;
        }
        ChannelIntent intent = (ChannelIntent) context.offer().intent();
        String signerForId = credential.authorizedSigner() == null
                ? ZERO_ADDRESS : credential.authorizedSigner();
        String voucherSigner = ZERO_ADDRESS.equalsIgnoreCase(signerForId)
                ? mandate.payer() : signerForId;
        BigInteger authoritativeDeposit = authoritativeDeposit(result);
        boolean saved = store.saveIfAbsent(new ChannelStateStore.ChannelState(
                credential.channelId(), context.offer().offerId(), mandate.payer(),
                context.offer().payee(), context.offer().asset(), intent.contract(),
                chainId(context.offer().network()), voucherSigner, authoritativeDeposit,
                BigInteger.ZERO, null, BigInteger.ZERO, BigInteger.ZERO, 0,
                ChannelStateStore.ChannelState.State.OPEN, 0));
        if (!saved) requireSameOffer(credential.channelId(), context.offer().offerId());
    }

    private void applyTopUpSuccess(ChannelVoucherCredential credential, GatewayResult result) {
        requireOpen(credential.channelId());
        updateDeposit(credential.channelId(), authoritativeDeposit(result));
    }

    private void applyCloseSuccess(String channelId, String cumulativeAmount, GatewayResult result) {
        BigInteger submitted = decimal(cumulativeAmount, "cumulativeAmount");
        for (int retry = 0; retry < 3; retry++) {
            ChannelStateStore.ChannelState current = store.find(channelId).orElseThrow(() ->
                    new PaymentException("APP_CHANNEL_NOT_FOUND", "channel not found"));
            BigInteger deposit = result.metadata().containsKey("deposit")
                    ? decimal(result.metadata().get("deposit"), "deposit") : current.deposit();
            BigInteger projected = result.metadata().containsKey("settledOnChain")
                    ? decimal(result.metadata().get("settledOnChain"), "settledOnChain")
                    : current.settledOnChain();
            // A successful close has already submitted this signed cumulative amount. The
            // Facilitator's session read model may lag and still report 0; never let that stale
            // projection lower either the submitted amount or locally known settlement.
            BigInteger settled = submitted.max(projected).max(current.settledOnChain());
            ChannelStateStore.ChannelState.State lifecycle = ChannelStateStore.ChannelState.State.CLOSED;
            if (current.state() == lifecycle && settled.equals(current.settledOnChain())
                    && deposit.compareTo(current.deposit()) <= 0) return;
            ChannelStateStore.ChannelState next = copy(current, deposit.max(current.deposit()), current.lastAccepted(),
                    current.lastSignature(), settled, current.spent(), current.units(), lifecycle);
            if (store.replace(channelId, current.version(), next)) return;
        }
        throw new PaymentException("APP_CHANNEL_CONCURRENT_UPDATE",
                "close status update retry exhausted");
    }

    private static BigInteger authoritativeDeposit(GatewayResult result) {
        String value = result.metadata().get("deposit");
        return decimal(value == null ? result.amount() : value, "Facilitator deposit");
    }

    private static BigInteger authoritativeStatusDeposit(GatewayResult result) {
        String value = result.metadata().get("deposit");
        if (value == null) {
            throw new PaymentException("APP_CHANNEL_DEPOSIT_MISSING",
                    "Facilitator channel status is missing the authoritative deposit");
        }
        return decimal(value, "Facilitator deposit");
    }

    private static void validateFundingAuthorization(PaymentContext context, PaymentMandate mandate,
                                                     ChannelVoucherCredential credential,
                                                     String expectedValue, String expectedNonce) {
        if (credential.authorization() == null) {
            if (credential.transactionHash() == null || credential.transactionHash().isBlank()) {
                throw new PaymentException("APP_CHANNEL_FUNDING_REQUIRED",
                        "channel funding requires an authorization or transaction hash");
            }
            return;
        }
        ChannelIntent intent = (ChannelIntent) context.offer().intent();
        var authorization = credential.authorization();
        if (!authorization.from().equalsIgnoreCase(mandate.payer())
                || !authorization.to().equalsIgnoreCase(intent.contract())
                || !authorization.value().equals(expectedValue)
                || !authorization.nonce().equalsIgnoreCase(expectedNonce)) {
            throw new PaymentException("APP_CHANNEL_AUTHORIZATION_MISMATCH",
                    "channel funding authorization does not match the offered terms");
        }
        long now = Instant.now().getEpochSecond();
        // The offer and the EIP-3009 authorization are separate validity windows.
        // Wallets deliberately give the on-chain authorization a short buffer beyond
        // the offer expiry so the Facilitator still has time to submit it. PaymentService
        // already rejects an expired offer; only enforce the token authorization's own
        // active window here.
        if (authorization.validAfter() > now || authorization.validBefore() <= now) {
            throw new PaymentException("APP_CHANNEL_AUTHORIZATION_EXPIRED",
                    "channel funding authorization is not currently valid");
        }
        PaymentOffer.Eip712Domain tokenDomain = context.offer().signingHint() == null
                ? null : context.offer().signingHint().eip712Domain();
        if (tokenDomain == null
                || tokenDomain.chainId() != chainId(context.offer().network())
                || !tokenDomain.verifyingContract().equalsIgnoreCase(context.offer().asset())) {
            throw new PaymentException("APP_CHANNEL_DOMAIN_MISMATCH",
                    "channel funding domain does not match the offered token");
        }
        try {
            EvmSignatureVerifier.verify(ChannelCrypto.openAuthorizationDigest(authorization, tokenDomain),
                    authorization.signature(), mandate.payer());
        } catch (RuntimeException e) {
            throw new PaymentException("APP_CHANNEL_SIGNATURE_INVALID",
                    "channel funding authorization signature is invalid");
        }
    }

    private static void verifyVoucher(PaymentOffer offer, String channelId,
                                      String cumulativeAmount, String signature, String signer) {
        PaymentOffer.Eip712Domain domain = channelDomain(offer);
        ChannelCrypto.verifyVoucher(ChannelCrypto.voucherDigest(channelId, cumulativeAmount,
                domain.name(), domain.version(), domain.chainId(), domain.verifyingContract()),
                signature, signer);
    }

    private static PaymentOffer.Eip712Domain channelDomain(PaymentOffer offer) {
        PaymentOffer.Eip712Domain domain = offer.signingHint() == null
                ? null : offer.signingHint().channelDomain();
        if (domain == null) {
            throw new PaymentException("APP_CHANNEL_DOMAIN_REQUIRED", "channel signing domain is required");
        }
        return domain;
    }

    private ChannelStateStore.ChannelState requireOpen(String channelId) {
        ChannelStateStore.ChannelState state = store.find(channelId)
                .orElseThrow(() -> new PaymentException("APP_CHANNEL_NOT_FOUND", "channel not found"));
        if (state.state() != ChannelStateStore.ChannelState.State.OPEN) {
            throw new PaymentException("APP_CHANNEL_NOT_OPEN", "channel is not open");
        }
        return state;
    }

    private ChannelStateStore.ChannelState requireOpenOrClosing(String channelId) {
        ChannelStateStore.ChannelState state = store.find(channelId)
                .orElseThrow(() -> new PaymentException("APP_CHANNEL_NOT_FOUND", "channel not found"));
        if (state.state() == ChannelStateStore.ChannelState.State.CLOSED) {
            throw new PaymentException("APP_CHANNEL_CLOSED", "channel is closed");
        }
        return state;
    }

    private void requireSameOffer(String channelId, String offerId) {
        ChannelStateStore.ChannelState concurrent = store.find(channelId)
                .orElseThrow(() -> new PaymentException("APP_CHANNEL_CONCURRENT_UPDATE",
                        "channel open raced with another request"));
        if (!concurrent.offerId().equals(offerId)) {
            throw new PaymentException("APP_CHANNEL_OFFER_MISMATCH",
                    "channelId was concurrently bound to another offerId");
        }
    }

    private static void validateBinding(PaymentOffer offer, String payer,
                                        ChannelStateStore.ChannelState state) {
        if (!state.offerId().equals(offer.offerId())) {
            throw new PaymentException("APP_CHANNEL_OFFER_MISMATCH",
                    "channel lifecycle must reuse the channel open offerId");
        }
        if (!state.payer().equalsIgnoreCase(payer)) {
            throw new PaymentException("APP_CHANNEL_PAYER_MISMATCH",
                    "channel payer does not match the open payer");
        }
        ChannelIntent intent = (ChannelIntent) offer.intent();
        if (!state.payee().equalsIgnoreCase(offer.payee())
                || !state.token().equalsIgnoreCase(offer.asset())
                || !state.escrow().equalsIgnoreCase(intent.contract())
                || state.chainId() != chainId(offer.network())) {
            throw new PaymentException("APP_CHANNEL_TERMS_MISMATCH",
                    "channel lifecycle terms differ from the open offer");
        }
    }

    private void updateDeposit(String channelId, BigInteger deposit) {
        for (int retry = 0; retry < 3; retry++) {
            ChannelStateStore.ChannelState current = store.find(channelId)
                    .orElseThrow(() -> new PaymentException("APP_CHANNEL_NOT_FOUND", "channel not found"));
            if (current.state() != ChannelStateStore.ChannelState.State.OPEN) {
                throw new PaymentException("APP_CHANNEL_NOT_OPEN", "channel is closing or closed");
            }
            ChannelStateStore.ChannelState next = copy(current, deposit.max(current.deposit()), current.lastAccepted(),
                    current.lastSignature(), current.settledOnChain(), current.spent(),
                    current.units(), current.state());
            if (store.replace(channelId, current.version(), next)) return;
        }
        throw new PaymentException("APP_CHANNEL_CONCURRENT_UPDATE", "deposit update retry exhausted");
    }

    /** Re-check the exact consumption snapshot in the CAS that closes the gate. */
    private ChannelStateStore.ChannelState freezeForClose(PaymentContext context, PaymentMandate mandate,
                                                          String channelId, BigInteger cumulative) {
        for (int retry = 0; retry < 3; retry++) {
            var current = requireOpen(channelId);
            validateCloseSnapshot(context, mandate, current, cumulative);
            var closing = copy(current, current.deposit(), current.lastAccepted(), current.lastSignature(),
                    current.settledOnChain(), current.spent(), current.units(), ChannelStateStore.ChannelState.State.CLOSING)
                    .withCloseAttempt(new ChannelStateStore.CloseAttempt(context.offer(), cumulative.toString(), null));
            if (store.replace(channelId, current.version(), closing)) return current;
        }
        throw new PaymentException("APP_CHANNEL_CONCURRENT_UPDATE", "close gate retry exhausted");
    }

    private static void validateCloseSnapshot(PaymentContext context, PaymentMandate mandate,
                                               ChannelStateStore.ChannelState state, BigInteger cumulative) {
        validateBinding(context.offer(), mandate.payer(), state);
        if (cumulative.compareTo(state.spent()) < 0 || cumulative.compareTo(state.deposit()) > 0) {
            throw new PaymentException("APP_CHANNEL_AMOUNT_MISMATCH", "close cumulative is outside the channel balance");
        }
        if (cumulative.compareTo(state.settledOnChain()) > 0) {
            if (!cumulative.equals(state.lastAccepted()) || state.lastSignature() == null) {
                throw new PaymentException("APP_CHANNEL_VOUCHER_REQUIRED", "close must reuse the latest accepted voucher");
            }
            verifyVoucher(context.offer(), state.channelId(), cumulative.toString(),
                    state.lastSignature(), state.authorizedSigner());
        }
    }

    private void updateState(String channelId, BigInteger settledOnChain,
                             ChannelStateStore.ChannelState.State lifecycle) {
        for (int retry = 0; retry < 3; retry++) {
            ChannelStateStore.ChannelState current = store.find(channelId)
                    .orElseThrow(() -> new PaymentException("APP_CHANNEL_NOT_FOUND", "channel not found"));
            ChannelStateStore.ChannelState.State monotonic = current.state().ordinal() > lifecycle.ordinal()
                    ? current.state() : lifecycle;
            ChannelStateStore.ChannelState next = copy(current, current.deposit(), current.lastAccepted(),
                    current.lastSignature(), settledOnChain.max(current.settledOnChain()), current.spent(), current.units(), monotonic);
            if (store.replace(channelId, current.version(), next)) return;
        }
        throw new PaymentException("APP_CHANNEL_CONCURRENT_UPDATE", "channel state update retry exhausted");
    }

    private void refreshStatus(String channelId, GatewayResult result) {
        for (int retry = 0; retry < 3; retry++) {
            ChannelStateStore.ChannelState current = store.find(channelId)
                    .orElseThrow(() -> new PaymentException("APP_CHANNEL_NOT_FOUND", "channel not found"));
            BigInteger deposit = result.metadata().containsKey("deposit")
                    ? decimal(result.metadata().get("deposit"), "deposit") : current.deposit();
            BigInteger settled = result.metadata().containsKey("settledOnChain")
                    ? decimal(result.metadata().get("settledOnChain"), "settledOnChain")
                    : current.settledOnChain();
            ChannelStateStore.ChannelState.State lifecycle = switch (
                    result.metadata().getOrDefault("sessionStatus", current.state().name())) {
                case "CLOSING" -> ChannelStateStore.ChannelState.State.CLOSING;
                case "CLOSED" -> ChannelStateStore.ChannelState.State.CLOSED;
                default -> ChannelStateStore.ChannelState.State.OPEN;
            };
            if (current.state().ordinal() > lifecycle.ordinal()) lifecycle = current.state();
            ChannelStateStore.ChannelState next = copy(current, deposit.max(current.deposit()), current.lastAccepted(),
                    current.lastSignature(), settled.max(current.settledOnChain()), current.spent(), current.units(), lifecycle);
            if (store.replace(channelId, current.version(), next)) return;
        }
        throw new PaymentException("APP_CHANNEL_CONCURRENT_UPDATE", "status refresh retry exhausted");
    }

    private static ChannelStateStore.ChannelState copy(ChannelStateStore.ChannelState state,
            BigInteger deposit, BigInteger lastAccepted, String lastSignature,
            BigInteger settledOnChain, BigInteger spent, long units,
            ChannelStateStore.ChannelState.State lifecycle) {
        return new ChannelStateStore.ChannelState(state.channelId(), state.offerId(), state.payer(),
                state.payee(), state.token(), state.escrow(), state.chainId(), state.authorizedSigner(),
                deposit, lastAccepted, lastSignature, settledOnChain, spent, units,
                lifecycle, state.version() + 1, state.closeAttempt());
    }

    private static ChannelVoucherCredential managementCredential(
            String action, String channelId, String cumulativeAmount, String voucherSignature,
            String payeeSignature, String nonce, String deadline) {
        return new ChannelVoucherCredential(action, channelId, cumulativeAmount, 0,
                voucherSignature, null, null, null, null,
                null, null, payeeSignature, nonce, deadline);
    }

    private static PaymentMandate internalMandate(PaymentOffer offer, String payer,
                                                   ChannelVoucherCredential credential) {
        return new PaymentMandate(null, new PaymentMandate.OfferRef(offer.offerId(), "internal"),
                payer, credential, Instant.now());
    }

    private static void requireAction(PaymentOperation operation, String action) {
        String expected = switch (operation) {
            case OPEN -> "open";
            case TOP_UP -> "topup";
            case VOUCHER -> "voucher";
            case CLOSE -> "close";
            default -> "";
        };
        if (!expected.equalsIgnoreCase(action)) {
            throw new PaymentException("APP_ACTION_MISMATCH",
                    "credential action does not match requested operation");
        }
    }

    private static BigInteger decimal(String value, String field) {
        if (value == null || !value.matches("[0-9]+")) {
            throw new PaymentException("APP_INVALID_AMOUNT", field + " must be an unsigned decimal");
        }
        return new BigInteger(value);
    }

    private static long chainId(String network) {
        if (network == null || !network.startsWith("eip155:")) {
            throw new PaymentException("APP_INVALID_NETWORK", "channel requires an EVM network");
        }
        return Long.parseLong(network.substring("eip155:".length()));
    }
}
