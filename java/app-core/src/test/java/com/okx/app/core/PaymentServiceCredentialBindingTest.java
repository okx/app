package com.okx.app.core;

import com.okx.app.protocol.PaymentChallenge;
import com.okx.app.protocol.PaymentMandate;
import com.okx.app.protocol.PaymentOffer;
import com.okx.app.protocol.PaymentReceipt;
import com.okx.app.protocol.credential.ChannelVoucherCredential;
import com.okx.app.protocol.credential.Eip3009Credential;
import com.okx.app.protocol.credential.PaymentCredential;
import com.okx.app.protocol.credential.Permit2Credential;
import com.okx.app.protocol.credential.SubscriptionCredential;
import com.okx.app.protocol.intent.ExactIntent;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaymentServiceCredentialBindingTest {
    private static final Instant NOW = Instant.parse("2026-10-13T00:00:00Z");
    private static final String HASH = bytes32(1);
    private static final String PAYER = address(1);
    private static final String SOURCE = "did:pkh:eip155:196:" + PAYER;

    @Test
    void everyReceiptStateRejectsAnotherPayerAmountSignatureNonceOrSourceBeforeRecovery() throws Exception {
        for (PaymentReceipt.Status status : PaymentReceipt.Status.values()) {
            Fixture f = fixture(status);
            PaymentMandate original = mandate(eip("1", bytes32(2), bytes32(3)), PAYER, SOURCE, null);
            f.service.execute(f.context, original);
            for (PaymentMandate changed : List.of(
                    mandate(original.credential(), address(2), SOURCE, null),
                    mandate(eip("2", bytes32(2), bytes32(3)), PAYER, SOURCE, null),
                    mandate(eip("1", bytes32(4), bytes32(3)), PAYER, SOURCE, null),
                    mandate(eip("1", bytes32(2), bytes32(4)), PAYER, SOURCE, null),
                    mandate(original.credential(), PAYER, "did:pkh:eip155:196:" + address(2), null))) {
                assertMismatch(() -> f.service.execute(f.context, changed));
                assertMismatch(() -> f.service.resume(f.context, changed));
            }
            assertThat(f.handler.posts).isEqualTo(1);
            assertThat(f.handler.reads).isZero();
            f.service.execute(f.context, original);
            assertThat(f.handler.posts).isEqualTo(1);
        }
    }

    @Test
    void bothSubscriptionSignaturesAndTheEntireSignedTermsRemainBound() throws Exception {
        Fixture f = fixture(PaymentReceipt.Status.success);
        SubscriptionCredential original = subscription(bytes32(8), NOW.getEpochSecond() + 300);
        f.service.execute(f.context, mandate(original, PAYER, SOURCE, null));
        for (SubscriptionCredential changed : List.of(
                new SubscriptionCredential(196, original.terms(), original.permit(), "different-terms-signature", original.permitSignature(), false),
                new SubscriptionCredential(196, original.terms(), original.permit(), original.termsSignature(), "different-permit-signature", false),
                subscription(bytes32(9), original.terms().termsDeadline()),
                subscription(original.terms().salt(), original.terms().termsDeadline() + 1))) {
            assertMismatch(() -> f.service.execute(f.context, mandate(changed, PAYER, SOURCE, null)));
        }
        assertThat(f.handler.posts).isEqualTo(1);
    }

    @Test
    void allCredentialFamiliesBindTheirSignatures() throws Exception {
        for (List<PaymentCredential> pair : List.of(
                List.<PaymentCredential>of(eip("1", bytes32(2), bytes32(3)), eip("1", bytes32(2), bytes32(4))),
                List.<PaymentCredential>of(permit("fixture-signature"), permit("different-fixture-signature")),
                List.<PaymentCredential>of(channel("fixture-signature"), channel("different-fixture-signature")),
                List.<PaymentCredential>of(subscription(bytes32(8), 300), subscription(bytes32(9), 300)))) {
            Fixture f = fixture(PaymentReceipt.Status.success);
            f.service.execute(f.context, mandate(pair.get(0), PAYER, SOURCE, null));
            assertMismatch(() -> f.service.execute(f.context, mandate(pair.get(1), PAYER, SOURCE, null)));
            assertThat(f.handler.posts).isEqualTo(1);
        }
    }

    @Test
    void metadataSignedAtCanChangeButBuyerSignedChallengeCannot() throws Exception {
        Fixture f = fixture(PaymentReceipt.Status.success);
        PaymentChallenge challenge = new PaymentChallenge("challenge", "seller.test", null, null,
                "charge", NOW.plusSeconds(5), "opaque", "e30");
        PaymentMandate original = mandate(eip("1", bytes32(2), bytes32(3)), PAYER, SOURCE, challenge);
        PaymentReceipt receipt = f.service.execute(f.context, original);
        PaymentMandate repackaged = new PaymentMandate(original.protocol(), original.offerRef(), PAYER,
                original.credential(), NOW.plusSeconds(1), challenge, SOURCE);
        assertThat(f.service.execute(f.context, repackaged)).isEqualTo(receipt);
        PaymentChallenge changed = new PaymentChallenge(challenge.id(), challenge.realm(), null, null,
                challenge.intent(), challenge.expires(), challenge.opaque(), "eyJzYWx0IjoiY2hhbmdlZCJ9");
        assertMismatch(() -> f.service.execute(f.context, mandate(original.credential(), PAYER, SOURCE, changed)));
        assertThat(f.handler.posts).isEqualTo(1);
    }

    @Test
    void expiredOriginalCredentialResumesButAnotherCredentialCannotBorrowTheResult() throws Exception {
        Fixture f = fixture(PaymentReceipt.Status.pending);
        PaymentMandate original = mandate(eip("1", bytes32(2), bytes32(3)), PAYER, SOURCE, null);
        f.service.execute(f.context, original);
        PaymentService afterExpiry = new PaymentService(new IntentHandlerRegistry(List.of(f.handler)), ignored -> HASH,
                f.store, Clock.fixed(NOW.plusSeconds(10), ZoneOffset.UTC));
        assertMismatch(() -> afterExpiry.execute(f.context, mandate(eip("1", bytes32(2), bytes32(4)), PAYER, SOURCE, null)));
        assertThat(afterExpiry.resume(f.context, original).status()).isEqualTo(PaymentReceipt.Status.success);
        assertThat(f.handler.posts).isEqualTo(1);
        assertThat(f.handler.reads).isEqualTo(1);
    }

    @Test
    void receiptOnlyLegacyRowsAreNeverAdoptedAsTheCurrentAuthorization() {
        for (PaymentReceipt.Status status : PaymentReceipt.Status.values()) {
            Fixture f = fixture(status);
            f.store.save("offer::PAY", receipt(status));
            assertThatThrownBy(() -> f.service.execute(f.context, mandate(eip("1", bytes32(2), bytes32(3)), PAYER, SOURCE, null)))
                    .isInstanceOfSatisfying(PaymentException.class, e -> assertThat(e.code()).isEqualTo("APP_PAYMENT_ATTEMPT_UNBOUND"));
            assertThat(f.handler.posts).isZero(); assertThat(f.handler.reads).isZero();
            assertThat(f.store.find("offer::PAY")).contains(receipt(status));
        }
    }

    @Test
    void unsupportedReceiptOnlyStoreFailsBeforeFirstMutation() {
        CountingHandler handler = new CountingHandler(PaymentReceipt.Status.success);
        PaymentAttemptStore legacy = new PaymentAttemptStore() {
            public Optional<PaymentReceipt> find(String key) { return Optional.empty(); }
            public void save(String key, PaymentReceipt receipt) { throw new AssertionError("must not write"); }
            public PaymentReceipt executeAtomically(String key, AttemptExecution execution) { throw new AssertionError("must not execute"); }
        };
        PaymentService service = new PaymentService(new IntentHandlerRegistry(List.of(handler)), ignored -> HASH,
                legacy, Clock.fixed(NOW, ZoneOffset.UTC));
        assertThatThrownBy(() -> service.execute(PaymentContext.pay(offer()), mandate(eip("1", bytes32(2), bytes32(3)), PAYER, SOURCE, null)))
                .isInstanceOfSatisfying(PaymentException.class, e -> assertThat(e.code()).isEqualTo("APP_PAYMENT_ATTEMPT_STORE_UNSUPPORTED"));
        assertThat(handler.posts).isZero();
    }

    @Test
    void mismatchCannotTriggerDeferredMeasurementOrReplaceAcceptedIdentity() throws Exception {
        Fixture f = fixture(PaymentReceipt.Status.success);
        PaymentMandate original = mandate(eip("1", bytes32(2), bytes32(3)), PAYER, SOURCE, null);
        f.service.execute(f.context, original);
        assertMismatch(() -> f.service.execute(f.context, mandate(eip("1", bytes32(2), bytes32(4)), PAYER, SOURCE, null),
                () -> { throw new AssertionError("must not measure"); }));
        assertThat(f.service.execute(f.context, original).status()).isEqualTo(PaymentReceipt.Status.success);
        assertThat(f.handler.posts).isEqualTo(1);
    }

    @Test
    void concurrentDifferentPayerUsesSameBusinessLockAndCannotSubmitAgain() throws Exception {
        Fixture f = fixture(PaymentReceipt.Status.success);
        f.handler.entered = new CountDownLatch(1); f.handler.proceed = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> f.service.execute(f.context, mandate(eip("1", bytes32(2), bytes32(3)), PAYER, SOURCE, null)));
            assertThat(f.handler.entered.await(5, TimeUnit.SECONDS)).isTrue();
            var foreign = executor.submit(() -> f.service.execute(f.context, mandate(eip("1", bytes32(2), bytes32(3)), address(2), SOURCE, null)));
            f.handler.proceed.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS).status()).isEqualTo(PaymentReceipt.Status.success);
            assertThatThrownBy(() -> foreign.get(5, TimeUnit.SECONDS)).hasCauseInstanceOf(PaymentException.class);
            assertThat(f.handler.posts).isEqualTo(1);
        } finally { f.handler.proceed.countDown(); executor.shutdownNow(); }
    }

    private static void assertMismatch(ThrowingAction action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(PaymentException.class,
                e -> assertThat(e.code()).isEqualTo("APP_PAYMENT_CREDENTIAL_MISMATCH"));
    }

    private static Fixture fixture(PaymentReceipt.Status status) {
        CountingHandler handler = new CountingHandler(status);
        InMemoryPaymentAttemptStore store = new InMemoryPaymentAttemptStore();
        PaymentService service = new PaymentService(new IntentHandlerRegistry(List.of(handler)), ignored -> HASH,
                store, Clock.fixed(NOW, ZoneOffset.UTC));
        return new Fixture(service, PaymentContext.pay(offer()), handler, store);
    }

    private static PaymentOffer offer() {
        return new PaymentOffer(null, "offer", "eip155:196", address(3), address(4), new ExactIntent("1", null),
                PaymentOffer.Mode.instant, null, null, NOW.plusSeconds(5), null,
                new PaymentOffer.SigningHint(List.of(Eip3009Credential.KIND), null, null, null, null));
    }

    private static PaymentMandate mandate(PaymentCredential credential, String payer, String source, PaymentChallenge challenge) {
        return new PaymentMandate(null, new PaymentMandate.OfferRef("offer", HASH), payer, credential, NOW, challenge, source);
    }

    private static Eip3009Credential eip(String amount, String nonce, String r) {
        return new Eip3009Credential(PAYER, address(4), amount, 0, NOW.getEpochSecond() + 5, nonce, 27, r, bytes32(5));
    }

    private static Permit2Credential permit(String signature) {
        return new Permit2Credential(address(5), new Permit2Credential.Permitted(address(3), "1"), address(6), "1",
                NOW.getEpochSecond() + 5, signature, new Permit2Credential.Witness(address(4), address(6), 0));
    }

    private static ChannelVoucherCredential channel(String signature) {
        return new ChannelVoucherCredential("voucher", bytes32(7), "1", 0, signature, null, null, null, null);
    }

    private static SubscriptionCredential subscription(String salt, long deadline) {
        var terms = new SubscriptionCredential.SubscriptionTerms(PAYER, address(4), address(6), address(3), "1",
                2000, 3, 0, 1, "1", deadline, bytes32(7), salt, 1, bytes32(0), 0, 0, bytes32(10));
        var permit = new SubscriptionCredential.PermitSingle(new SubscriptionCredential.PermitDetails(address(3), "3", 2000, 1),
                address(6), "2000");
        return new SubscriptionCredential(196, terms, permit, "fixture-terms-signature", "fixture-permit-signature", false);
    }

    private static PaymentReceipt receipt(PaymentReceipt.Status status) {
        return new PaymentReceipt(null, "offer", status, "1", new PaymentReceipt.OnchainInfo(bytes32(12), null, null), null, null, null, NOW);
    }
    private static String address(int n) { return "0x" + String.format("%040x", n); }
    private static String bytes32(int n) { return "0x" + String.format("%064x", n); }
    private record Fixture(PaymentService service, PaymentContext context, CountingHandler handler, InMemoryPaymentAttemptStore store) {}
    @FunctionalInterface private interface ThrowingAction { void run() throws Exception; }

    private static final class CountingHandler implements IntentHandler {
        private final PaymentReceipt.Status initial;
        private int posts, reads;
        private CountDownLatch entered, proceed;
        CountingHandler(PaymentReceipt.Status initial) { this.initial = initial; }
        public String intentKind() { return ExactIntent.KIND; }
        public Set<String> credentialKinds() { return Set.of(Eip3009Credential.KIND, Permit2Credential.KIND,
                ChannelVoucherCredential.KIND, SubscriptionCredential.KIND); }
        public Set<PaymentOperation> operations() { return Set.of(PaymentOperation.PAY); }
        public PaymentReceipt handle(PaymentContext context, PaymentMandate mandate) throws InterruptedException {
            posts++; if (entered != null) { entered.countDown(); proceed.await(); } return receipt(initial);
        }
        public PaymentReceipt resume(PaymentContext context, PaymentMandate mandate) { reads++; return receipt(PaymentReceipt.Status.success); }
    }
}
