package com.okx.app.core;

import com.okx.app.protocol.PaymentMandate;
import com.okx.app.protocol.PaymentOffer;
import com.okx.app.protocol.PaymentReceipt;
import com.okx.app.protocol.credential.Eip3009Credential;
import com.okx.app.protocol.intent.ExactIntent;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaymentServiceReplayTest {
    private static final Instant START = Instant.parse("2026-08-26T00:00:00Z");
    private static final String HASH = "0x" + "44".repeat(32);
    private static final String TX_HASH = "0x" + "99".repeat(32);

    @Test
    void exactPendingAttemptCanReachSuccessAfterOfferExpires() throws Exception {
        MutableClock clock = new MutableClock(START);
        SequencedHandler handler = new SequencedHandler();
        PaymentService service = service(handler, clock);
        PaymentOffer offer = offer(START.plusSeconds(5));
        PaymentMandate mandate = mandate(offer, START);
        PaymentContext context = PaymentContext.pay(offer);

        assertThat(service.execute(context, mandate).status())
                .isEqualTo(PaymentReceipt.Status.pending);

        clock.set(START.plusSeconds(10));
        PaymentReceipt terminal = service.execute(context, mandate);
        PaymentReceipt cached = service.execute(context, mandate);

        assertThat(terminal.status()).isEqualTo(PaymentReceipt.Status.success);
        assertThat(cached).isEqualTo(terminal);
        assertThat(handler.handleCalls).isEqualTo(1);
        assertThat(handler.resumeCalls).isEqualTo(1);
    }

    @Test
    void explicitResumeIsReadonlyAndPreservesOriginalTransactionReference() throws Exception {
        SequencedHandler handler = new SequencedHandler();
        PaymentService service = service(handler, new MutableClock(START));
        PaymentOffer offer = offer(START.plusSeconds(5));
        PaymentMandate mandate = mandate(offer, START);
        PaymentContext context = PaymentContext.pay(offer);

        PaymentReceipt pending = service.execute(context, mandate);
        PaymentReceipt terminal = service.resume(context, mandate);

        assertThat(pending.onchain().txHash()).isEqualTo(TX_HASH);
        assertThat(terminal.status()).isEqualTo(PaymentReceipt.Status.success);
        assertThat(terminal.onchain().txHash()).isEqualTo(TX_HASH);
        assertThat(handler.handleCalls).isEqualTo(1);
        assertThat(handler.resumeCalls).isEqualTo(1);
    }

    @Test
    void explicitResumeCannotCreateAMissingMutation() {
        SequencedHandler handler = new SequencedHandler();
        PaymentService service = service(handler, new MutableClock(START));
        PaymentOffer offer = offer(START.plusSeconds(5));

        assertThatThrownBy(() -> service.resume(PaymentContext.pay(offer), mandate(offer, START)))
                .isInstanceOfSatisfying(PaymentException.class,
                        error -> assertThat(error.code())
                                .isEqualTo("APP_PAYMENT_ATTEMPT_NOT_FOUND"));
        assertThat(handler.handleCalls).isZero();
        assertThat(handler.resumeCalls).isZero();
    }

    @Test
    void expiredRetryWithNewServerSignedAtAndSameAuthorizationReadsRecordedSuccess() throws Exception {
        MutableClock clock = new MutableClock(START);
        SequencedHandler handler = new SequencedHandler();
        PaymentService service = service(handler, clock);
        PaymentOffer offer = offer(START.plusSeconds(5));

        // First attempt reaches pending then success, exactly like exactPendingAttemptCanReachSuccessAfterOfferExpires.
        service.execute(PaymentContext.pay(offer), mandate(offer, START));
        PaymentReceipt success = service.execute(PaymentContext.pay(offer), mandate(offer, START));

        clock.set(START.plusSeconds(10));

        // Only server metadata signedAt changes; payer, source and all Buyer authorization
        // fields remain identical. This is not a newly signed payment credential.
        PaymentReceipt retried = service.execute(PaymentContext.pay(offer),
                mandate(offer, START.plusSeconds(1)));

        assertThat(retried).isEqualTo(success);
        assertThat(handler.handleCalls).isEqualTo(1);
        assertThat(handler.resumeCalls).isEqualTo(1);
    }

    @Test
    void differentOperationOnSameOfferIdDoesNotBorrowAnotherOperationsReceipt() throws Exception {
        MutableClock clock = new MutableClock(START);
        SequencedHandler handler = new SequencedHandler();
        PaymentService service = service(handler, clock);
        PaymentOffer offer = offer(START.plusSeconds(5));

        service.execute(PaymentContext.pay(offer), mandate(offer, START));
        service.execute(PaymentContext.pay(offer), mandate(offer, START));
        assertThat(handler.handleCalls).isEqualTo(1);
        assertThat(handler.resumeCalls).isEqualTo(1);

        // Same offerId, but a different operation: must run its own handle(), not short-circuit
        // to the PAY operation's cached receipt.
        PaymentContext statusContext = new PaymentContext(offer, PaymentOperation.STATUS,
                null, null, false);
        service.execute(statusContext, mandate(offer, START));

        assertThat(handler.handleCalls).isEqualTo(2);
    }

    @Test
    void freshExpiredOfferStillFailsClosed() {
        MutableClock clock = new MutableClock(START.plusSeconds(10));
        SequencedHandler handler = new SequencedHandler();
        PaymentOffer offer = offer(START.plusSeconds(5));

        assertThatThrownBy(() -> service(handler, clock).execute(
                PaymentContext.pay(offer), mandate(offer, START)))
                .isInstanceOfSatisfying(PaymentException.class,
                        error -> assertThat(error.code()).isEqualTo("APP_OFFER_EXPIRED"));
        assertThat(handler.handleCalls).isZero();
        assertThat(handler.resumeCalls).isZero();
    }

    @Test
    void concurrentIdenticalReplayCannotSubmitSettlementTwice() throws Exception {
        BlockingHandler handler = new BlockingHandler();
        PaymentService service = service(handler, new MutableClock(START));
        PaymentOffer offer = offer(START.plusSeconds(5));
        PaymentMandate mandate = mandate(offer, START);
        PaymentContext context = PaymentContext.pay(offer);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<PaymentReceipt> first = executor.submit(() -> service.execute(context, mandate));
            assertThat(handler.entered.await(5, TimeUnit.SECONDS)).isTrue();
            Future<PaymentReceipt> replay = executor.submit(() -> service.execute(context, mandate));
            handler.proceed.countDown();

            assertThat(first.get(5, TimeUnit.SECONDS).status())
                    .isEqualTo(PaymentReceipt.Status.pending);
            assertThat(replay.get(5, TimeUnit.SECONDS).status())
                    .isEqualTo(PaymentReceipt.Status.success);
            assertThat(handler.handleCalls).isEqualTo(1);
            assertThat(handler.resumeCalls).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void immediatelyTerminalReceiptIsPersistedAndNeverExecutesTwice() throws Exception {
        FixedSuccessHandler handler = new FixedSuccessHandler();
        PaymentService service = service(handler, new MutableClock(START));
        PaymentOffer offer = offer(START.plusSeconds(5));
        PaymentMandate mandate = mandate(offer, START);

        PaymentReceipt first = service.execute(PaymentContext.pay(offer), mandate);
        PaymentReceipt replay = service.execute(PaymentContext.pay(offer), mandate);

        assertThat(first.status()).isEqualTo(PaymentReceipt.Status.success);
        assertThat(replay).isEqualTo(first);
        assertThat(handler.handleCalls).isEqualTo(1);
    }

    @Test
    void pendingCloseReplayResumesStatusWithoutExecutingCloseTwice() throws Exception {
        CloseSequencedHandler handler = new CloseSequencedHandler();
        PaymentService service = service(handler, new MutableClock(START));
        PaymentOffer offer = offer(START.plusSeconds(5));
        PaymentContext close = new PaymentContext(offer, PaymentOperation.CLOSE,
                null, null, true);

        PaymentReceipt pending = service.execute(close, mandate(offer, START));
        // Repackaging the same authorization with a new server signedAt still
        // resumes the original close. A changed Buyer signature would be rejected.
        PaymentReceipt success = service.execute(close, mandate(offer, START.plusSeconds(1)));
        PaymentReceipt cached = service.execute(close, mandate(offer, START.plusSeconds(2)));

        assertThat(pending.status()).isEqualTo(PaymentReceipt.Status.pending);
        assertThat(success.status()).isEqualTo(PaymentReceipt.Status.success);
        assertThat(success.settledAmount()).isEqualTo("2");
        assertThat(cached).isEqualTo(success);
        assertThat(handler.closeCalls).isEqualTo(1);
        assertThat(handler.statusResumeCalls).isEqualTo(1);
    }

    @Test
    void timeoutAttemptResumesStatusInsteadOfBecomingAPermanentCachedTerminal() throws Exception {
        TimeoutThenSuccessHandler handler = new TimeoutThenSuccessHandler();
        PaymentService service = service(handler, new MutableClock(START));
        PaymentOffer offer = offer(START.plusSeconds(5));
        PaymentContext context = PaymentContext.pay(offer);

        PaymentReceipt timeout = service.execute(context, mandate(offer, START));
        PaymentReceipt success = service.execute(context, mandate(offer, START.plusSeconds(1)));
        PaymentReceipt cached = service.execute(context, mandate(offer, START.plusSeconds(2)));

        assertThat(timeout.status()).isEqualTo(PaymentReceipt.Status.timeout);
        assertThat(success.status()).isEqualTo(PaymentReceipt.Status.success);
        assertThat(cached).isEqualTo(success);
        assertThat(handler.handleCalls).isEqualTo(1);
        assertThat(handler.resumeCalls).isEqualTo(1);
    }

    @Test
    void statusIsAReadThroughOperationAndIsNeverServedFromTheAttemptCache() throws Exception {
        StatusHandler handler = new StatusHandler();
        PaymentService service = service(handler, new MutableClock(START.plusSeconds(10)));
        PaymentOffer expiredOffer = offer(START.plusSeconds(5));
        PaymentContext status = new PaymentContext(expiredOffer, PaymentOperation.STATUS,
                null, expiredOffer.offerId(), false);

        PaymentReceipt first = service.execute(status, mandate(expiredOffer, START));
        PaymentReceipt second = service.execute(status, mandate(expiredOffer, START.plusSeconds(1)));

        assertThat(first.status()).isEqualTo(PaymentReceipt.Status.success);
        assertThat(second.status()).isEqualTo(PaymentReceipt.Status.success);
        assertThat(handler.handleCalls).isEqualTo(2);
    }

    private static PaymentService service(IntentHandler handler, Clock clock) {
        return new PaymentService(new IntentHandlerRegistry(List.of(handler)), ignored -> HASH,
                new InMemoryPaymentAttemptStore(), clock);
    }

    private static PaymentOffer offer(Instant validBefore) {
        return new PaymentOffer(null, "offer-1", "eip155:196", address(1), address(2),
                new ExactIntent("1", "replay test"), PaymentOffer.Mode.instant, null, null,
                validBefore, new PaymentOffer.Resource("http://localhost/paid", "GET",
                "paid route", "application/json"),
                new PaymentOffer.SigningHint(List.of(Eip3009Credential.KIND),
                        new PaymentOffer.Eip712Domain("Token", "1", 196, address(1), null),
                        null, null, null));
    }

    private static PaymentMandate mandate(PaymentOffer offer, Instant signedAt) {
        Eip3009Credential credential = new Eip3009Credential(address(3), offer.payee(), "1", 0,
                offer.validBefore().getEpochSecond(), bytes32(5), 27, bytes32(6), bytes32(7));
        return new PaymentMandate(null,
                new PaymentMandate.OfferRef(offer.offerId(), HASH), address(3), credential, signedAt);
    }

    private static String address(int value) {
        return "0x" + String.format("%040x", value);
    }

    private static String bytes32(int value) {
        return "0x" + String.format("%064x", value);
    }

    private static final class SequencedHandler implements IntentHandler {
        private int handleCalls;
        private int resumeCalls;

        @Override public String intentKind() { return ExactIntent.KIND; }
        @Override public Set<String> credentialKinds() { return Set.of(Eip3009Credential.KIND); }
        @Override public Set<PaymentOperation> operations() {
            return Set.of(PaymentOperation.PAY, PaymentOperation.STATUS);
        }

        @Override
        public PaymentReceipt handle(PaymentContext context, PaymentMandate mandate) {
            handleCalls++;
            return receipt(context, PaymentReceipt.Status.pending);
        }

        @Override
        public PaymentReceipt resume(PaymentContext context, PaymentMandate mandate) {
            resumeCalls++;
            return receipt(context, PaymentReceipt.Status.success);
        }

        private static PaymentReceipt receipt(PaymentContext context, PaymentReceipt.Status status) {
            PaymentReceipt.OnchainInfo onchain = status == PaymentReceipt.Status.pending
                    ? new PaymentReceipt.OnchainInfo(TX_HASH, null, null) : null;
            return new PaymentReceipt(null, context.offer().offerId(), status, "1", onchain,
                    null, null, null, START);
        }
    }

    private static final class BlockingHandler implements IntentHandler {
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch proceed = new CountDownLatch(1);
        private int handleCalls;
        private int resumeCalls;

        @Override public String intentKind() { return ExactIntent.KIND; }
        @Override public Set<String> credentialKinds() { return Set.of(Eip3009Credential.KIND); }
        @Override public Set<PaymentOperation> operations() { return Set.of(PaymentOperation.PAY); }

        @Override
        public PaymentReceipt handle(PaymentContext context, PaymentMandate mandate)
                throws InterruptedException {
            handleCalls++;
            entered.countDown();
            proceed.await();
            return receipt(context, PaymentReceipt.Status.pending);
        }

        @Override
        public PaymentReceipt resume(PaymentContext context, PaymentMandate mandate) {
            resumeCalls++;
            return receipt(context, PaymentReceipt.Status.success);
        }

        private static PaymentReceipt receipt(PaymentContext context, PaymentReceipt.Status status) {
            return new PaymentReceipt(null, context.offer().offerId(), status, "1", null,
                    null, null, null, START);
        }
    }

    private static final class FixedSuccessHandler implements IntentHandler {
        private int handleCalls;

        @Override public String intentKind() { return ExactIntent.KIND; }
        @Override public Set<String> credentialKinds() { return Set.of(Eip3009Credential.KIND); }
        @Override public Set<PaymentOperation> operations() { return Set.of(PaymentOperation.PAY); }

        @Override
        public PaymentReceipt handle(PaymentContext context, PaymentMandate mandate) {
            handleCalls++;
            return new PaymentReceipt(null, context.offer().offerId(), PaymentReceipt.Status.success,
                    "1", null, null, null, null, START);
        }
    }

    private static final class CloseSequencedHandler implements IntentHandler {
        private int closeCalls;
        private int statusResumeCalls;

        @Override public String intentKind() { return ExactIntent.KIND; }
        @Override public Set<String> credentialKinds() { return Set.of(Eip3009Credential.KIND); }
        @Override public Set<PaymentOperation> operations() { return Set.of(PaymentOperation.CLOSE); }

        @Override
        public PaymentReceipt handle(PaymentContext context, PaymentMandate mandate) {
            closeCalls++;
            return new PaymentReceipt(null, context.offer().offerId(), PaymentReceipt.Status.pending,
                    "2", null, null, null, null, START);
        }

        @Override
        public PaymentReceipt resume(PaymentContext context, PaymentMandate mandate) {
            statusResumeCalls++;
            return new PaymentReceipt(null, context.offer().offerId(), PaymentReceipt.Status.success,
                    "0", null, null, null, null, START.plusSeconds(1));
        }
    }

    private static final class TimeoutThenSuccessHandler implements IntentHandler {
        private int handleCalls;
        private int resumeCalls;

        @Override public String intentKind() { return ExactIntent.KIND; }
        @Override public Set<String> credentialKinds() { return Set.of(Eip3009Credential.KIND); }
        @Override public Set<PaymentOperation> operations() { return Set.of(PaymentOperation.PAY); }

        @Override
        public PaymentReceipt handle(PaymentContext context, PaymentMandate mandate) {
            handleCalls++;
            return new PaymentReceipt(null, context.offer().offerId(), PaymentReceipt.Status.timeout,
                    "1", null, null, null, null, START);
        }

        @Override
        public PaymentReceipt resume(PaymentContext context, PaymentMandate mandate) {
            resumeCalls++;
            return new PaymentReceipt(null, context.offer().offerId(), PaymentReceipt.Status.success,
                    "1", null, null, null, null, START.plusSeconds(1));
        }
    }

    private static final class StatusHandler implements IntentHandler {
        private int handleCalls;

        @Override public String intentKind() { return ExactIntent.KIND; }
        @Override public Set<String> credentialKinds() { return Set.of(Eip3009Credential.KIND); }
        @Override public Set<PaymentOperation> operations() { return Set.of(PaymentOperation.STATUS); }

        @Override
        public PaymentReceipt handle(PaymentContext context, PaymentMandate mandate) {
            handleCalls++;
            return new PaymentReceipt(null, context.offer().offerId(), PaymentReceipt.Status.success,
                    "1", null, null, null, null, START);
        }
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        private MutableClock(Instant current) {
            this.current = current;
        }

        private void set(Instant current) {
            this.current = current;
        }

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return current; }
    }
}
