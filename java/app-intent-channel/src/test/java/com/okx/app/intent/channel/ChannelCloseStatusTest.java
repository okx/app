package com.okx.app.intent.channel;

import com.okx.app.core.FacilitatorGateway;
import com.okx.app.core.GatewayResult;
import com.okx.app.core.PaymentContext;
import com.okx.app.core.PaymentException;
import com.okx.app.core.PaymentOperation;
import com.okx.app.protocol.JsonSupport;
import com.okx.app.protocol.PaymentMandate;
import com.okx.app.protocol.PaymentOffer;
import com.okx.app.protocol.PaymentReceipt;
import com.okx.app.protocol.credential.ChannelVoucherCredential;
import com.okx.app.protocol.intent.ChannelIntent;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigInteger;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ChannelCloseStatusTest {
    private static final String PAYER = "0x" + "11".repeat(20);
    private static final String PAYEE = "0x" + "22".repeat(20);
    private static final String TOKEN = "0x" + "33".repeat(20);
    private static final String ESCROW = "0x" + "44".repeat(20);
    private static final String CHANNEL = "0x" + "55".repeat(32);
    private static final String HASH = "0x" + "66".repeat(32);
    private static final String OLD_HASH = "0x" + "77".repeat(32);

    @Test void readOnlyStatusRecoversExactCloseDespiteStaleClosingProjection() throws Exception {
        Fixture f = new Fixture(PaymentReceipt.Status.pending, HASH);
        var result = f.handler().status(f.offer.offerId(), CHANNEL);
        assertThat(result.state()).isEqualTo(ChannelStateStore.ChannelState.State.CLOSED);
        assertThat(result.settledOnChain()).isEqualTo(BigInteger.TWO);
        assertThat(result.receipt().settledAmount()).isEqualTo("2");
        assertThat(result.receipt().onchain().txHash()).isEqualTo(HASH);
        assertThat(result.upstreamState()).isEqualTo("CLOSING");
        assertThat(result.upstreamSettledOnChain()).isZero();
        assertThat(result.projectionLagging()).isTrue();
        assertThat(result.spent()).isEqualTo(BigInteger.TWO);
        assertThat(result.units()).isEqualTo(2);
        assertThat(f.reads).hasValue(2);
    }

    @Test void anotherActionsSuccessCannotResolveAnAcceptedClose() throws Exception {
        Fixture f = new Fixture(PaymentReceipt.Status.pending, HASH);
        f.latestHash = OLD_HASH;
        var result = f.handler().status(f.offer.offerId(), CHANNEL);
        assertThat(result.state()).isEqualTo(ChannelStateStore.ChannelState.State.CLOSING);
        assertThat(result.receipt().status()).isEqualTo(PaymentReceipt.Status.pending);
        assertThat(result.settledOnChain()).isZero();
        f.latestHash = HASH;
        assertThat(f.handler().status(f.offer.offerId(), CHANNEL).state())
                .isEqualTo(ChannelStateStore.ChannelState.State.CLOSED);
    }

    @Test void noAcceptedHashOrUnknownOutcomeNeverBorrowsLatestSuccess() throws Exception {
        for (boolean unknown : List.of(false, true)) {
            Fixture f = new Fixture(PaymentReceipt.Status.pending, null);
            if (unknown) f.setReceipt(null);
            f.remoteState = "CLOSED";
            var status = f.handler().status(f.offer.offerId(), CHANNEL);
            assertThat(status.state()).isEqualTo(ChannelStateStore.ChannelState.State.CLOSING);
            assertThat(status.settledOnChain()).isZero();
            if (unknown) assertThat(status.receipt()).isNull();
            else assertThat(status.receipt().onchain()).isNull();
            assertThat(f.reads).hasValue(1);
        }
    }

    @Test void successAndFailureStayMonotonicDuringReadOutages() throws Exception {
        for (var state : List.of(PaymentReceipt.Status.success, PaymentReceipt.Status.pending, PaymentReceipt.Status.failed)) {
            Fixture f = new Fixture(state, HASH);
            f.unavailable = true;
            var result = f.handler().status(f.offer.offerId(), CHANNEL);
            assertThat(result.upstreamAvailable()).isFalse();
            assertThat(result.receipt().onchain().txHash()).isEqualTo(HASH);
            assertThat(result.state()).isEqualTo(state == PaymentReceipt.Status.success
                    ? ChannelStateStore.ChannelState.State.CLOSED : ChannelStateStore.ChannelState.State.CLOSING);
            assertThat(result.settledOnChain()).isEqualTo(state == PaymentReceipt.Status.success ? BigInteger.TWO : BigInteger.ZERO);
        }
    }

    @Test void failedCloseCannotBecomeSuccessJustBecauseLatestOfferSucceeded() throws Exception {
        Fixture f = new Fixture(PaymentReceipt.Status.failed, HASH);
        var result = f.handler().status(f.offer.offerId(), CHANNEL);
        assertThat(result.receipt().status()).isEqualTo(PaymentReceipt.Status.failed);
        assertThat(result.state()).isEqualTo(ChannelStateStore.ChannelState.State.CLOSING);
        assertThat(result.settledOnChain()).isZero();
    }

    @Test void closedStateCannotRegressToUpstreamOpenAndResumeUsesRecordedSuccess() throws Exception {
        Fixture f = new Fixture(PaymentReceipt.Status.pending, HASH);
        var handler = f.handler();
        var pending = f.state().closeAttempt().receipt();
        handler.status(f.offer.offerId(), CHANNEL);
        f.remoteState = "OPEN";
        assertThat(handler.status(f.offer.offerId(), CHANNEL).state()).isEqualTo(ChannelStateStore.ChannelState.State.CLOSED);
        int reads = f.reads.get();
        var mandate = new PaymentMandate(null, new PaymentMandate.OfferRef(f.offer.offerId(), HASH), PAYER,
                new ChannelVoucherCredential("close", CHANNEL, "2", 0, null, null, null, null, null), Instant.now());
        assertThat(handler.resume(new PaymentContext(f.offer, PaymentOperation.CLOSE, null, null, false), mandate, pending)
                .status()).isEqualTo(PaymentReceipt.Status.success);
        assertThat(f.reads).hasValue(reads);
    }

    @Test void closeEvidenceSurvivesSerializationAndHandlerRecreation() throws Exception {
        Fixture f = new Fixture(PaymentReceipt.Status.pending, HASH);
        var restored = JsonSupport.MAPPER.readValue(JsonSupport.MAPPER.writeValueAsString(f.state()),
                ChannelStateStore.ChannelState.class);
        var store = new InMemoryChannelStateStore();
        store.saveIfAbsent(restored);
        assertThat(new ChannelIntentHandler(f.gateway(), store, noSigning()).status(f.offer.offerId(), CHANNEL).state())
                .isEqualTo(ChannelStateStore.ChannelState.State.CLOSED);
    }

    @Test void wrongOfferChannelOrPayerCannotApplyCloseSuccess() throws Exception {
        Fixture f = new Fixture(PaymentReceipt.Status.pending, HASH);
        assertThatThrownBy(() -> f.handler().status("another-offer", CHANNEL))
                .isInstanceOf(PaymentException.class).hasMessageContaining("offerId mismatch");
        f.remoteChannel = OLD_HASH;
        assertThatThrownBy(() -> f.handler().status(f.offer.offerId(), CHANNEL))
                .isInstanceOf(PaymentException.class).hasMessageContaining("binding mismatch");
        f.remoteChannel = CHANNEL;
        f.remotePayer = PAYEE;
        assertThatThrownBy(() -> f.handler().status(f.offer.offerId(), CHANNEL))
                .isInstanceOf(PaymentException.class).hasMessageContaining("binding mismatch");
        assertThat(f.state().state()).isEqualTo(ChannelStateStore.ChannelState.State.CLOSING);
    }

    @Test void storedCloseAmountMustStayInsideTheOriginalChannelBalance() {
        Fixture f = new Fixture(PaymentReceipt.Status.pending, HASH);
        var current = f.state();
        f.store.replace(CHANNEL, current.version(), current.withCloseAttempt(
                new ChannelStateStore.CloseAttempt(f.offer, "4", current.closeAttempt().receipt())));
        assertThatThrownBy(() -> f.handler().status(f.offer.offerId(), CHANNEL))
                .isInstanceOf(PaymentException.class).hasMessageContaining("stored close operation binding mismatch");
        assertThat(f.state().settledOnChain()).isZero();
    }

    @Test void resumeRejectsUnrelatedSuccessEvenFromACustomGateway() throws Exception {
        Fixture f = new Fixture(PaymentReceipt.Status.pending, HASH);
        FacilitatorGateway unrelated = new FacilitatorGateway() {
            public GatewayResult execute(com.okx.app.core.GatewayCommand command) {
                throw new AssertionError("resume must not submit");
            }
            public GatewayResult resume(com.okx.app.core.GatewayCommand command, PaymentReceipt previous) {
                return new GatewayResult(PaymentReceipt.Status.success, PAYER, "0", OLD_HASH,
                        null, null, CHANNEL, "channel", null, null);
            }
        };
        var handler = new ChannelIntentHandler(unrelated, f.store, noSigning());
        var mandate = new PaymentMandate(null, new PaymentMandate.OfferRef(f.offer.offerId(), HASH), PAYER,
                new ChannelVoucherCredential("close", CHANNEL, "2", 0, null, null, null, null, null), Instant.now());
        var previous = f.state().closeAttempt().receipt();
        assertThat(handler.resume(new PaymentContext(f.offer, PaymentOperation.CLOSE, null, null, false), mandate, previous))
                .isEqualTo(previous);
        assertThat(f.state().state()).isEqualTo(ChannelStateStore.ChannelState.State.CLOSING);
        assertThat(f.state().settledOnChain()).isZero();
    }

    private static ChannelPayeeSigner noSigning() {
        return new ChannelPayeeSigner() {
            public String address() { return PAYEE; }
            public String signSettleAuthorization(String id, String amount, String nonce, String deadline, PaymentOffer.Eip712Domain domain) {
                throw new AssertionError("status must not sign");
            }
            public String signCloseAuthorization(String id, String amount, String nonce, String deadline, PaymentOffer.Eip712Domain domain) {
                throw new AssertionError("status must not sign");
            }
        };
    }

    private static final class Fixture {
        final InMemoryChannelStateStore store = new InMemoryChannelStateStore();
        final AtomicInteger reads = new AtomicInteger();
        final PaymentOffer offer = new PaymentOffer(null, "close-status", "eip155:196", TOKEN, PAYEE,
                new ChannelIntent(ESCROW, "3", "0", null, 3600, 300L, true, "test"),
                PaymentOffer.Mode.persistent, null, new PaymentOffer.FacilitatorRef(PAYEE, null, null,
                List.of(ChannelVoucherCredential.KIND)), Instant.now().minusSeconds(60), null,
                new PaymentOffer.SigningHint(List.of(ChannelVoucherCredential.KIND), null,
                        new PaymentOffer.Eip712Domain("EVM Payment Channel", "1", 196, ESCROW, null), null, null));
        String latestHash = HASH;
        String remoteState = "CLOSING";
        String remoteChannel = CHANNEL;
        String remotePayer = PAYER;
        boolean unavailable;

        Fixture(PaymentReceipt.Status status, String hash) {
            var receipt = new PaymentReceipt(null, offer.offerId(), status, "2",
                    hash == null ? null : new PaymentReceipt.OnchainInfo(hash, null, null), null, null, null, Instant.now());
            store.saveIfAbsent(new ChannelStateStore.ChannelState(CHANNEL, offer.offerId(), PAYER, PAYEE, TOKEN, ESCROW,
                    196, PAYER, BigInteger.valueOf(3), BigInteger.TWO, null, BigInteger.ZERO,
                    BigInteger.TWO, 2, ChannelStateStore.ChannelState.State.CLOSING, 0,
                    new ChannelStateStore.CloseAttempt(offer, "2", receipt)));
        }

        ChannelStateStore.ChannelState state() { return store.find(CHANNEL).orElseThrow(); }
        void setReceipt(PaymentReceipt receipt) {
            var state = state();
            store.replace(CHANNEL, state.version(), state.withCloseAttempt(new ChannelStateStore.CloseAttempt(offer, "2", receipt)));
        }
        FacilitatorGateway gateway() {
            return command -> {
                if (command.operation() != PaymentOperation.STATUS) throw new AssertionError("status must not submit a mutation");
                reads.incrementAndGet();
                if (unavailable) throw new IOException("status unavailable");
                return new GatewayResult(PaymentReceipt.Status.success, remotePayer, "0", latestHash, null, null,
                        CHANNEL, "channel", null, null, Map.of("channelId", remoteChannel, "deposit", "3",
                        "settledOnChain", "0", "sessionStatus", remoteState));
            };
        }
        ChannelIntentHandler handler() { return new ChannelIntentHandler(gateway(), store, noSigning()); }
    }
}
