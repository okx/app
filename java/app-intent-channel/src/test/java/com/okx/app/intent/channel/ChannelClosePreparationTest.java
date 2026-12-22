package com.okx.app.intent.channel;

import com.okx.app.core.FacilitatorGateway;
import com.okx.app.core.GatewayResult;
import com.okx.app.core.IntentHandlerRegistry;
import com.okx.app.core.PaymentContext;
import com.okx.app.core.PaymentException;
import com.okx.app.core.PaymentOperation;
import com.okx.app.core.PaymentService;
import com.okx.app.protocol.PaymentMandate;
import com.okx.app.protocol.PaymentOffer;
import com.okx.app.protocol.PaymentReceipt;
import com.okx.app.protocol.credential.ChannelVoucherCredential;
import com.okx.app.protocol.intent.ChannelIntent;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigInteger;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ChannelClosePreparationTest {
    private static final String PAYER = "0x" + "11".repeat(20);
    private static final String PAYEE = "0x" + "22".repeat(20);
    private static final String ASSET = "0x" + "33".repeat(20);
    private static final String ESCROW = "0x" + "44".repeat(20);
    private static final String HASH = "0x" + "55".repeat(32);
    private static final String CHANNEL = "0x" + "66".repeat(32);
    private static final String SIGNATURE = "0x" + "aa".repeat(65);

    @Test void expiredOpeningQuoteCanCloseAnEstablishedBoundChannel() throws Exception {
        Fixture f = new Fixture(true);
        AtomicInteger submissions = new AtomicInteger();
        AtomicInteger signatures = new AtomicInteger();
        var handler = f.handler(f.successGateway(submissions), signer(signatures::incrementAndGet),
                (payee, channel) -> BigInteger.ONE);
        var service = expiredService(handler, f.offer);

        assertThat(service.execute(f.context, f.mandate).status()).isEqualTo(PaymentReceipt.Status.success);
        assertThat(service.execute(f.context, f.mandate).status()).isEqualTo(PaymentReceipt.Status.success);
        assertThat(f.state().state()).isEqualTo(ChannelStateStore.ChannelState.State.CLOSED);
        assertThat(signatures).hasValue(1);
        assertThat(submissions).hasValue(1);
    }

    @Test void expiryExemptionDoesNotApplyToOpenTopUpOrVoucher() {
        for (var operation : List.of(PaymentOperation.OPEN, PaymentOperation.TOP_UP, PaymentOperation.VOUCHER)) {
            Fixture f = new Fixture(true);
            AtomicInteger submissions = new AtomicInteger();
            var handler = f.handler(f.successGateway(submissions), signer(() -> {
                throw new AssertionError("expired non-close must not sign");
            }), (payee, channel) -> BigInteger.ONE);
            var context = new PaymentContext(f.offer, operation, null, null, true);
            var credential = new ChannelVoucherCredential(operation == PaymentOperation.TOP_UP ? "topUp"
                    : operation == PaymentOperation.OPEN ? "open" : "voucher", CHANNEL, "0", 0,
                    null, null, null, null, null);
            var mandate = new PaymentMandate(null, f.mandate.offerRef(), PAYER, credential, Instant.now());
            assertThatThrownBy(() -> expiredService(handler, f.offer).execute(context, mandate))
                    .isInstanceOf(PaymentException.class).hasMessage("payment offer has expired");
            assertThat(f.state().state()).isEqualTo(ChannelStateStore.ChannelState.State.OPEN);
            assertThat(submissions).hasValue(0);
        }
    }

    @Test void expiredCloseStillRequiresOriginalPayerChannelAndOfferHash() {
        Fixture f = new Fixture(true);
        AtomicInteger submissions = new AtomicInteger();
        var handler = f.handler(f.successGateway(submissions), signer(() -> {
            throw new AssertionError("invalid close must not sign");
        }), (payee, channel) -> BigInteger.ONE);
        var service = expiredService(handler, f.offer);
        var otherPayer = new PaymentMandate(null, f.mandate.offerRef(), ASSET,
                f.mandate.credential(), Instant.now());
        assertThatThrownBy(() -> service.execute(f.context, otherPayer))
                .isInstanceOf(PaymentException.class).hasMessageContaining("payer does not match");
        var missingChannel = new PaymentMandate(null, f.mandate.offerRef(), PAYER,
                new ChannelVoucherCredential("close", HASH, "0", 0, null, null, null, null, null), Instant.now());
        assertThatThrownBy(() -> service.execute(f.context, missingChannel))
                .isInstanceOf(PaymentException.class).hasMessageContaining("channel not found");
        var tampered = new PaymentMandate(null, new PaymentMandate.OfferRef(f.offer.offerId(), CHANNEL),
                PAYER, f.mandate.credential(), Instant.now());
        assertThatThrownBy(() -> service.execute(f.context, tampered))
                .isInstanceOf(PaymentException.class).hasMessageContaining("offerHash does not match");
        assertThat(f.state().state()).isEqualTo(ChannelStateStore.ChannelState.State.OPEN);
        assertThat(submissions).hasValue(0);
    }

    @Test void expiredPendingCloseRecoversReadOnlyWithoutSigningAgain() throws Exception {
        Fixture f = new Fixture(true);
        AtomicInteger submissions = new AtomicInteger();
        AtomicInteger reads = new AtomicInteger();
        AtomicInteger signatures = new AtomicInteger();
        FacilitatorGateway gateway = command -> {
            boolean status = command.operation() == PaymentOperation.STATUS;
            if (status) reads.incrementAndGet(); else submissions.incrementAndGet();
            return new GatewayResult(status ? PaymentReceipt.Status.success : PaymentReceipt.Status.pending,
                    PAYER, "0", HASH, null, null, CHANNEL, "channel", null, null);
        };
        var handler = f.handler(gateway, signer(signatures::incrementAndGet), (payee, channel) -> BigInteger.ONE);
        var service = expiredService(handler, f.offer);
        assertThat(service.execute(f.context, f.mandate).status()).isEqualTo(PaymentReceipt.Status.pending);
        assertThat(f.state().state()).isEqualTo(ChannelStateStore.ChannelState.State.CLOSING);
        assertThat(service.resume(f.context, f.mandate).status()).isEqualTo(PaymentReceipt.Status.success);
        assertThat(signatures).hasValue(1);
        assertThat(submissions).hasValue(1);
        assertThat(reads).hasValue(1);
    }

    @Test void nonceFailureLeavesOpenAndTheSameCloseCanBeRetried() throws Exception {
        Fixture f = new Fixture(true);
        AtomicInteger allocations = new AtomicInteger();
        AtomicInteger signatures = new AtomicInteger();
        AtomicInteger submissions = new AtomicInteger();
        ChannelNonceProvider nonces = (payee, channel) -> {
            if (allocations.incrementAndGet() == 1) throw new IllegalStateException("nonce unavailable");
            return BigInteger.TWO;
        };
        var handler = f.handler(f.successGateway(submissions), signer(() -> signatures.incrementAndGet()), nonces);
        var service = service(handler);
        var before = f.state();

        assertThatThrownBy(() -> service.execute(f.context, f.mandate))
                .isInstanceOf(IllegalStateException.class).hasMessage("nonce unavailable");
        assertThat(f.state()).isEqualTo(before);
        assertThat(submissions).hasValue(0);
        assertThat(signatures).hasValue(0);

        assertThat(service.execute(f.context, f.mandate).status()).isEqualTo(PaymentReceipt.Status.success);
        service.execute(f.context, f.mandate);
        assertThat(f.state().state()).isEqualTo(ChannelStateStore.ChannelState.State.CLOSED);
        assertThat(allocations).hasValue(2);
        assertThat(signatures).hasValue(1);
        assertThat(submissions).hasValue(1);
    }

    @Test void signingFailureLeavesOpenAndTheSameCloseCanBeRetried() throws Exception {
        Fixture f = new Fixture(true);
        AtomicInteger signatures = new AtomicInteger();
        AtomicInteger submissions = new AtomicInteger();
        var handler = f.handler(f.successGateway(submissions), signer(() -> {
            if (signatures.incrementAndGet() == 1) throw new IllegalStateException("signer unavailable");
        }), (payee, channel) -> BigInteger.ONE);
        var service = service(handler);
        var before = f.state();

        assertThatThrownBy(() -> service.execute(f.context, f.mandate))
                .isInstanceOf(IllegalStateException.class).hasMessage("signer unavailable");
        assertThat(f.state()).isEqualTo(before);
        assertThat(submissions).hasValue(0);

        var receipt = service.execute(f.context, f.mandate);
        assertThat(receipt.status()).isEqualTo(PaymentReceipt.Status.success);
        assertThat(receipt.settledAmount()).isEqualTo("0");
        assertThat(service.execute(f.context, f.mandate)).isEqualTo(receipt);
        assertThat(signatures).hasValue(2);
        assertThat(submissions).hasValue(1);
    }

    @Test void missingSigningDomainLeavesOpenWithoutSubmitting() {
        Fixture f = new Fixture(false);
        AtomicInteger submissions = new AtomicInteger();
        AtomicInteger signatures = new AtomicInteger();
        var handler = f.handler(f.successGateway(submissions), signer(() -> signatures.incrementAndGet()),
                (payee, channel) -> BigInteger.ONE);
        var before = f.state();

        assertThatThrownBy(() -> handler.handle(f.context, f.mandate))
                .isInstanceOf(PaymentException.class).hasMessageContaining("channel signing domain is required");
        assertThat(f.state()).isEqualTo(before);
        assertThat(signatures).hasValue(0);
        assertThat(submissions).hasValue(0);
    }

    @Test void consumptionDuringSigningIsRecheckedBeforeFreezing() {
        Fixture f = new Fixture(true);
        AtomicInteger submissions = new AtomicInteger();
        var handler = f.handler(f.successGateway(submissions), signer(() -> {
            assertThat(f.state().state()).isEqualTo(ChannelStateStore.ChannelState.State.OPEN);
            f.update(BigInteger.valueOf(3), BigInteger.ONE, 1);
        }), (payee, channel) -> BigInteger.ONE);

        assertThatThrownBy(() -> handler.handle(f.context, f.mandate))
                .isInstanceOf(PaymentException.class).hasMessageContaining("outside the channel balance");
        assertThat(f.state().state()).isEqualTo(ChannelStateStore.ChannelState.State.OPEN);
        assertThat(f.state().spent()).isEqualTo(BigInteger.ONE);
        assertThat(f.state().units()).isEqualTo(1);
        assertThat(submissions).hasValue(0);
    }

    @Test void validConcurrentDepositUpdateIsPreservedByTheFinalFreeze() throws Exception {
        Fixture f = new Fixture(true);
        AtomicInteger submissions = new AtomicInteger();
        var handler = f.handler(f.successGateway(submissions), signer(() -> {
            assertThat(f.state().state()).isEqualTo(ChannelStateStore.ChannelState.State.OPEN);
            f.update(BigInteger.valueOf(4), BigInteger.ZERO, 0);
        }), (payee, channel) -> BigInteger.ONE);

        assertThat(handler.handle(f.context, f.mandate).status()).isEqualTo(PaymentReceipt.Status.success);
        assertThat(f.state().state()).isEqualTo(ChannelStateStore.ChannelState.State.CLOSED);
        assertThat(f.state().deposit()).isEqualTo(BigInteger.valueOf(4));
        assertThat(submissions).hasValue(1);
    }

    @Test void unknownSubmissionStaysFrozenAndCannotSignOrSubmitAgain() throws Exception {
        Fixture f = new Fixture(true);
        AtomicInteger signatures = new AtomicInteger();
        AtomicInteger submissions = new AtomicInteger();
        FacilitatorGateway gateway = command -> {
            if (command.operation() == PaymentOperation.STATUS) {
                return new GatewayResult(PaymentReceipt.Status.success, PAYER, "0", HASH,
                        null, null, CHANNEL, "channel", null, null,
                        Map.of("deposit", "3", "settledOnChain", "0", "sessionStatus", "OPEN"));
            }
            assertThat(f.state().state()).isEqualTo(ChannelStateStore.ChannelState.State.CLOSING);
            submissions.incrementAndGet();
            throw new IOException("response lost after possible submission");
        };
        var handler = f.handler(gateway, signer(() -> signatures.incrementAndGet()),
                (payee, channel) -> BigInteger.ONE);
        var service = service(handler);

        assertThatThrownBy(() -> service.execute(f.context, f.mandate))
                .isInstanceOf(IOException.class).hasMessageContaining("response lost");
        assertThat(f.state().state()).isEqualTo(ChannelStateStore.ChannelState.State.CLOSING);
        assertThatThrownBy(() -> service.execute(f.context, f.mandate))
                .isInstanceOf(PaymentException.class).hasMessageContaining("channel is not open");
        handler.status(f.offer, CHANNEL);
        assertThat(f.state().state()).isEqualTo(ChannelStateStore.ChannelState.State.CLOSING);
        assertThat(signatures).hasValue(1);
        assertThat(submissions).hasValue(1);
    }

    private static PaymentService service(ChannelIntentHandler handler) {
        return new PaymentService(new IntentHandlerRegistry(List.of(handler)), ignored -> HASH);
    }

    private static PaymentService expiredService(ChannelIntentHandler handler, PaymentOffer offer) {
        return new PaymentService(new IntentHandlerRegistry(List.of(handler)), ignored -> HASH,
                new com.okx.app.core.InMemoryPaymentAttemptStore(),
                Clock.fixed(offer.validBefore().plusSeconds(1), ZoneOffset.UTC));
    }

    private static ChannelPayeeSigner signer(Runnable onSign) {
        return new ChannelPayeeSigner() {
            @Override public String address() { return PAYEE; }
            @Override public String signSettleAuthorization(String id, String amount, String nonce,
                    String deadline, PaymentOffer.Eip712Domain domain) {
                throw new AssertionError("close must not sign a settlement authorization");
            }
            @Override public String signCloseAuthorization(String id, String amount, String nonce,
                    String deadline, PaymentOffer.Eip712Domain domain) {
                onSign.run();
                return SIGNATURE;
            }
        };
    }

    private static final class Fixture {
        private final InMemoryChannelStateStore store = new InMemoryChannelStateStore();
        private final PaymentOffer offer;
        private final PaymentMandate mandate;
        private final PaymentContext context;

        private Fixture(boolean withDomain) {
            var domain = new PaymentOffer.Eip712Domain("EVM Payment Channel", "1", 196, ESCROW, null);
            offer = new PaymentOffer(null, "close-preparation", "eip155:196", ASSET, PAYEE,
                    new ChannelIntent(ESCROW, "3", "0", null, 3600, 300L, true, "test"),
                    PaymentOffer.Mode.persistent, null,
                    new PaymentOffer.FacilitatorRef(PAYEE, null, null, List.of(ChannelVoucherCredential.KIND)),
                    Instant.now().plusSeconds(300), null,
                    new PaymentOffer.SigningHint(List.of(ChannelVoucherCredential.KIND), null,
                            withDomain ? domain : null, null, null));
            var credential = new ChannelVoucherCredential("close", CHANNEL, "0", 0,
                    null, null, null, null, null);
            mandate = new PaymentMandate(null, new PaymentMandate.OfferRef(offer.offerId(), HASH),
                    PAYER, credential, Instant.now());
            context = new PaymentContext(offer, PaymentOperation.CLOSE, null, null, true);
            store.saveIfAbsent(new ChannelStateStore.ChannelState(CHANNEL, offer.offerId(), PAYER, PAYEE,
                    ASSET, ESCROW, 196, PAYER, BigInteger.valueOf(3), BigInteger.ZERO, null,
                    BigInteger.ZERO, BigInteger.ZERO, 0, ChannelStateStore.ChannelState.State.OPEN, 0));
        }

        private ChannelStateStore.ChannelState state() { return store.find(CHANNEL).orElseThrow(); }

        private ChannelIntentHandler handler(FacilitatorGateway gateway, ChannelPayeeSigner signer,
                                             ChannelNonceProvider nonces) {
            return new ChannelIntentHandler(gateway, store, signer, nonces, BigInteger.valueOf(9999999999L));
        }

        private FacilitatorGateway successGateway(AtomicInteger submissions) {
            return command -> {
                assertThat(state().state()).isEqualTo(ChannelStateStore.ChannelState.State.CLOSING);
                submissions.incrementAndGet();
                return new GatewayResult(PaymentReceipt.Status.success, PAYER, "0", HASH,
                        null, null, CHANNEL, "channel", null, null);
            };
        }

        private void update(BigInteger deposit, BigInteger spent, long units) {
            var current = state();
            assertThat(store.replace(CHANNEL, current.version(), new ChannelStateStore.ChannelState(
                    current.channelId(), current.offerId(), current.payer(), current.payee(), current.token(),
                    current.escrow(), current.chainId(), current.authorizedSigner(), deposit,
                    current.lastAccepted(), current.lastSignature(), current.settledOnChain(), spent, units,
                    current.state(), current.version() + 1))).isTrue();
        }
    }
}
