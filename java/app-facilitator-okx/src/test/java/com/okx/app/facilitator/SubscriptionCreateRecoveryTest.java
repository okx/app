package com.okx.app.facilitator;

import com.okx.app.core.GatewayCommand;
import com.okx.app.core.IntentHandler;
import com.okx.app.core.IntentHandlerRegistry;
import com.okx.app.core.PaymentContext;
import com.okx.app.core.PaymentOperation;
import com.okx.app.core.PaymentService;
import com.okx.app.crypto.SubscriptionCrypto;
import com.okx.app.protocol.JsonSupport;
import com.okx.app.protocol.PaymentMandate;
import com.okx.app.protocol.PaymentOffer;
import com.okx.app.protocol.PaymentReceipt;
import com.okx.app.protocol.credential.SubscriptionCredential;
import com.okx.app.protocol.intent.SubscriptionIntent;
import org.junit.jupiter.api.Test;
import org.web3j.utils.Numeric;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SubscriptionCreateRecoveryTest {
    private static final String PAYER = address(1), TOKEN = address(2), MERCHANT = address(3);
    private static final String CONTRACT = address(4), FACILITATOR = address(5);
    private static final String PLAN = bytes32(6), HASH = bytes32(7);

    @Test
    void initialCreateWithoutHashRecoversOnlyTheOriginalSubIdUsingGetAndPreservesAmount() throws Exception {
        var command = command(PaymentOperation.CREATE, 8);
        String subId = subId(command);
        var reads = new AtomicInteger(); var posts = new AtomicInteger();
        var config = config();
        config.httpExecutor = (method, uri, body, headers, timeout) -> {
            if ("POST".equals(method)) {
                posts.incrementAndGet();
                return new HttpExecutor.HttpResult(200, "{\"protocol\":\"app/1\",\"status\":\"pending\",\"success\":true,\"settledAmount\":\"1\"}");
            }
            return new HttpExecutor.HttpResult(200, view(subId, reads.incrementAndGet() == 1 ? "pending" : "success", reads.get() == 1 ? null : HASH));
        };
        var gateway = new OkxFacilitatorGateway(config);
        var accepted = gateway.execute(command).toReceipt(command.offer().offerId());
        assertThat(accepted.status()).isEqualTo(PaymentReceipt.Status.pending);
        assertThat(accepted.onchain()).isNull();
        assertThat(accepted.accessToken().id()).isEqualTo(subId);
        var pending = gateway.resume(command, accepted).toReceipt(command.offer().offerId());
        assertThat(pending.status()).isEqualTo(PaymentReceipt.Status.pending);
        var done = gateway.resume(command, pending);
        assertThat(done.status()).isEqualTo(PaymentReceipt.Status.success);
        assertThat(done.transactionHash()).isEqualTo(HASH);
        assertThat(done.amount()).isEqualTo("1"); // status projection's totalPulled is 3, not this operation's amount.
        assertThat(posts).hasValue(1); assertThat(reads).hasValue(2);
    }

    @Test
    void missingReferenceWrongSubIdOrResignedIdentityNeverBorrowLatestSuccess() throws Exception {
        var command = command(PaymentOperation.CREATE, 8);
        var original = pending(command, subId(command));
        for (String response : List.of(view(bytes32(99), "success", HASH), view(subId(command), "success", null),
                view(subId(command), "success", HASH).replace("\"planId\":\"" + PLAN, "\"planId\":\"" + bytes32(99)),
                "{\"status\":\"success\",\"reference\":\"" + HASH + "\"}")) {
            var gateway = gateway(response);
            var result = gateway.resume(command, original);
            assertThat(result.status()).isEqualTo(PaymentReceipt.Status.pending);
            assertThat(result.reference()).isEqualTo(subId(command));
        }
        var resigned = command(PaymentOperation.CREATE, 9);
        var result = gateway(view(subId(resigned), "success", HASH)).resume(resigned, original);
        assertThat(result.status()).isEqualTo(PaymentReceipt.Status.pending);
        assertThat(result.reference()).isEqualTo(subId(command));
    }

    @Test
    void otherOperationsAndLegacyUnboundCreateCannotUseThisNoHashException() throws Exception {
        var create = command(PaymentOperation.CREATE, 8);
        var legacy = new PaymentReceipt(null, "subscription-offer", PaymentReceipt.Status.pending, "1", null, null, null, null, Instant.now());
        assertThat(gateway(view(subId(create), "success", HASH)).resume(create, legacy).status()).isEqualTo(PaymentReceipt.Status.pending);
        for (var op : List.of(PaymentOperation.CHANGE, PaymentOperation.CHARGE)) {
            var another = command(op, 8);
            assertThat(gateway(view(subId(create), "success", HASH)).resume(another, pending(create, subId(create))).status())
                    .isEqualTo(PaymentReceipt.Status.pending);
        }
    }

    @Test
    void wrongEconomicBindingThrowsAndMatchingFailureDoesNotRequireHash() throws Exception {
        var command = command(PaymentOperation.CREATE, 8);
        var previous = pending(command, subId(command));
        var wrong = gateway(view(subId(command), "success", HASH).replace("\"chainId\":196", "\"chainId\":1"));
        assertThatThrownBy(() -> wrong.resume(command, previous)).isInstanceOf(com.okx.app.core.PaymentException.class);
        assertThat(gateway(view(subId(command), "failed", null)).resume(command, previous).status()).isEqualTo(PaymentReceipt.Status.failed);
    }

    @Test
    void acceptedReceiptSurvivesDetailFailuresAndCachedReplayNeverPostsAgain() throws Exception {
        for (String fault : List.of("io", "business", "malformed", "mismatched")) {
            var command = command(PaymentOperation.CREATE, 8);
            var posts = new AtomicInteger();
            var reads = new AtomicInteger();
            var config = config();
            config.httpExecutor = (method, uri, body, headers, timeout) -> {
                if ("POST".equals(method)) {
                    posts.incrementAndGet();
                    return new HttpExecutor.HttpResult(200, settled("success"));
                }
                if (reads.incrementAndGet() == 1) {
                    if (fault.equals("io")) throw new IOException("detail unavailable");
                    if (fault.equals("business")) return new HttpExecutor.HttpResult(200,
                            "{\"code\":\"invalid_params\",\"msg\":\"detail unavailable\"}");
                    if (fault.equals("malformed")) return new HttpExecutor.HttpResult(200, "not json");
                    return new HttpExecutor.HttpResult(200, view(subId(command), "success", HASH)
                            .replace("subscription-offer", "another-offer"));
                }
                return new HttpExecutor.HttpResult(200, view(subId(command), "success", HASH));
            };
            var gateway = new OkxFacilitatorGateway(config);
            // Exercise the real attempt store around the gateway; cryptographic
            // credential validation is covered independently by intent tests.
            IntentHandler adapter = new IntentHandler() {
                public String intentKind() { return command.offer().intent().kind(); }
                public Set<String> credentialKinds() { return Set.of(command.mandate().credential().kind()); }
                public Set<PaymentOperation> operations() { return Set.of(PaymentOperation.CREATE); }
                public PaymentReceipt handle(PaymentContext context, PaymentMandate mandate)
                        throws IOException, InterruptedException {
                    return gateway.execute(command).toReceipt(context.offer().offerId());
                }
            };
            var service = new PaymentService(new IntentHandlerRegistry(List.of(adapter)),
                    ignored -> command.mandate().offerRef().offerHash());
            var context = new PaymentContext(command.offer(), command.operation(), null, null, false);
            for (int attempt = 0; attempt < 2; attempt++) {
                var accepted = service.execute(context, command.mandate());
                assertThat(accepted.status()).as(fault).isEqualTo(PaymentReceipt.Status.success);
                assertThat(accepted.onchain().txHash()).isEqualTo(HASH);
                assertThat(accepted.settledAmount()).isEqualTo("1");
                assertThat(accepted.accessToken()).isNull();
            }
            assertThat(posts).as(fault).hasValue(1);
            assertThat(reads).as(fault).hasValue(1);
            // A separate explicit STATUS read can obtain the missing identity;
            // terminal cached success does not automatically rerun enrichment.
            var status = gateway.execute(new GatewayCommand(command.offer(), command.mandate(),
                    PaymentOperation.STATUS, null, command.offer().offerId(), false));
            assertThat(status.reference()).isEqualTo(subId(command));
            assertThat(posts).hasValue(1);
            assertThat(reads).hasValue(2);
        }
    }

    @Test
    void successfulDetailEnrichmentKeepsOriginalMutationAmountAndHash() throws Exception {
        var command = command(PaymentOperation.CREATE, 8);
        var posts = new AtomicInteger();
        var config = config();
        config.httpExecutor = (method, uri, body, headers, timeout) -> {
            if ("POST".equals(method)) {
                posts.incrementAndGet();
                return new HttpExecutor.HttpResult(200, settled("success"));
            }
            return new HttpExecutor.HttpResult(200, view(subId(command), "success", bytes32(99)));
        };
        var accepted = new OkxFacilitatorGateway(config).execute(command).toReceipt(command.offer().offerId());
        assertThat(accepted.status()).isEqualTo(PaymentReceipt.Status.success);
        assertThat(accepted.accessToken().id()).isEqualTo(subId(command));
        assertThat(accepted.onchain().txHash()).isEqualTo(HASH);
        assertThat(accepted.settledAmount()).isEqualTo("1");
        assertThat(posts).hasValue(1);
    }

    @Test
    void interruptedOptionalDetailReadPreservesAcceptedEvidenceAndInterruptFlag() throws Exception {
        var command = command(PaymentOperation.CREATE, 8);
        var config = config();
        config.httpExecutor = (method, uri, body, headers, timeout) -> {
            if ("POST".equals(method)) return new HttpExecutor.HttpResult(200, settled("success"));
            throw new InterruptedException("detail interrupted");
        };
        try {
            var accepted = new OkxFacilitatorGateway(config).execute(command);
            assertThat(accepted.status()).isEqualTo(PaymentReceipt.Status.success);
            assertThat(accepted.transactionHash()).isEqualTo(HASH);
            assertThat(accepted.reference()).isNull();
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void invalidMutationReceiptStillFailsBeforeOptionalDetailLookup() {
        var command = command(PaymentOperation.CREATE, 8);
        var reads = new AtomicInteger();
        var config = config();
        config.httpExecutor = (method, uri, body, headers, timeout) -> {
            if ("GET".equals(method)) reads.incrementAndGet();
            return new HttpExecutor.HttpResult(200, settled("success").replace("subscription-offer", "another-offer"));
        };
        assertThatThrownBy(() -> new OkxFacilitatorGateway(config).execute(command))
                .isInstanceOf(com.okx.app.core.PaymentException.class);
        assertThat(reads).hasValue(0);
    }

    private static String settled(String status) {
        return JsonSupport.MAPPER.createObjectNode().put("protocol", "app/1")
                .put("offerId", "subscription-offer").put("intent", "subscription").put("method", "evm")
                .put("status", status).put("success", true).put("payer", PAYER)
                .put("settledAmount", "1").put("reference", HASH).toString();
    }

    private static GatewayCommand command(PaymentOperation operation, int salt) {
        var intent = new SubscriptionIntent("1", SubscriptionIntent.AmountMode.fixed, 2000,
                SubscriptionIntent.PeriodMode.fixed_seconds, 3, Instant.EPOCH, CONTRACT,
                new SubscriptionIntent.Plan(PLAN, "Test", null, 1, List.of()),
                new SubscriptionIntent.InitialCharge(1, "1", true), SubscriptionIntent.RefundPolicy.no_prorate, null);
        var offer = new PaymentOffer(null, "subscription-offer", "eip155:196", TOKEN, MERCHANT, intent,
                PaymentOffer.Mode.persistent, null, new PaymentOffer.FacilitatorRef(FACILITATOR, null, null, List.of("subscription")),
                Instant.now().plusSeconds(30000), null,
                new PaymentOffer.SigningHint(List.of("subscription"), null, null, null, null));
        var permit = new SubscriptionCredential.PermitSingle(new SubscriptionCredential.PermitDetails(TOKEN, "16", 2100000000, 1), CONTRACT, "2100000000");
        var terms = new SubscriptionCredential.SubscriptionTerms(PAYER, MERCHANT, FACILITATOR, TOKEN,
                "1", 2000, 3, 0, 1, "1", 2100000000, Numeric.toHexString(SubscriptionCrypto.permitHash(permit)),
                bytes32(salt), 1, bytes32(0), 0, 0, PLAN);
        var credential = new SubscriptionCredential(196, terms, permit, "0x" + "ab".repeat(65), "0x" + "cd".repeat(65), false);
        var mandate = new PaymentMandate(null, new PaymentMandate.OfferRef(offer.offerId(), bytes32(1)), PAYER, credential, Instant.now());
        return new GatewayCommand(offer, mandate, operation, null, offer.offerId(), false);
    }

    private static String subId(GatewayCommand command) {
        return Numeric.toHexString(SubscriptionCrypto.termsDigest(((SubscriptionCredential) command.mandate().credential()).terms(), 196, CONTRACT));
    }

    private static PaymentReceipt pending(GatewayCommand command, String id) {
        return new PaymentReceipt(null, command.offer().offerId(), PaymentReceipt.Status.pending, "1", null,
                new PaymentReceipt.AccessToken(id, "subscription", null), null, null, Instant.now());
    }

    private static String view(String id, String state, String hash) {
        var row = JsonSupport.MAPPER.createObjectNode().put("offerId", "subscription-offer").put("intent", "subscription")
                .put("status", state).put("payer", PAYER).put("chainId", 196).put("token", TOKEN).put("recipient", MERCHANT).put("settledAmount", "3");
        if (hash != null) row.put("reference", hash);
        row.putObject("subscription").put("subId", id).put("planId", PLAN);
        return row.toString();
    }

    private static OkxFacilitatorGateway gateway(String response) {
        var config = config(); config.httpExecutor = (method, uri, body, headers, timeout) -> {
            assertThat(method).isEqualTo("GET"); return new HttpExecutor.HttpResult(200, response);
        };
        return new OkxFacilitatorGateway(config);
    }

    private static OkxFacilitatorConfig config() {
        // Public, nonfunctional test fixtures; never credentials for a live service.
        var config = new OkxFacilitatorConfig("test-api", "test-secret", "test-passphrase");
        config.baseUrl = "https://facilitator.test"; return config;
    }
    private static String address(int n) { return "0x" + String.format("%040x", n); }
    private static String bytes32(int n) { return "0x" + String.format("%064x", n); }
}
