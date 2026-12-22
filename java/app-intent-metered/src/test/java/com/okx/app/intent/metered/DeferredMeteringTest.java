package com.okx.app.intent.metered;

import com.okx.app.core.*;
import com.okx.app.protocol.*;
import com.okx.app.protocol.credential.Permit2Credential;
import com.okx.app.protocol.intent.MeteredIntent;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;

class DeferredMeteringTest {
    private static String address(int n) { return "0x" + String.format("%040x", n); }
    private static final String HASH = "0x" + "ab".repeat(32);
    private PaymentOffer offer() {
        return new PaymentOffer(null, "meter-offer", "eip155:196", address(1), address(2),
                new MeteredIntent("2", new MeteredIntent.Meter("request", "1", 1, null), null), PaymentOffer.Mode.instant, null,
                new PaymentOffer.FacilitatorRef(address(3), null, null, List.of("permit2")),
                Instant.now().plusSeconds(300), null,
                new PaymentOffer.SigningHint(List.of("permit2"), null, null, address(4), address(5)));
    }
    private PaymentMandate mandate(PaymentOffer offer) {
        var permit = new Permit2Credential(address(4), new Permit2Credential.Permitted(address(1), "2"),
                address(5), "1", Instant.now().plusSeconds(300).getEpochSecond(), "0x" + "cd".repeat(65),
                new Permit2Credential.Witness(address(2), address(3), 0));
        return new PaymentMandate(null, new PaymentMandate.OfferRef(offer.offerId(), HASH), address(6), permit, Instant.now());
    }
    @Test void verifiesBeforeMeasuringAndBothPendingAndTerminalReplayNeverMeasureAgain() throws Exception {
        var events = new ArrayList<String>(); var measures = new AtomicInteger();
        FacilitatorGateway gateway = new FacilitatorGateway() {
            public void verify(GatewayCommand command) { events.add("verify"); }
            public GatewayResult settleVerified(GatewayCommand command) { events.add("settle"); assertThat(command.actualAmount()).isEqualTo("1"); return result(PaymentReceipt.Status.pending); }
            public GatewayResult execute(GatewayCommand command) { assertThat(command.operation()).isEqualTo(PaymentOperation.STATUS); events.add("status"); return result(PaymentReceipt.Status.success); }
            private GatewayResult result(PaymentReceipt.Status status) { return new GatewayResult(status, address(6), "1", HASH, null, null, null, null, null, null); }
        };
        var service = new PaymentService(new IntentHandlerRegistry(List.of(new MeteredIntentHandler(gateway))), ignored -> HASH);
        var offer = offer(); var mandate = mandate(offer); var context = PaymentContext.pay(offer);
        java.util.function.Supplier<String> amount = () -> { measures.incrementAndGet(); events.add("measure"); return "1"; };
        assertThat(service.execute(context, mandate, amount).status()).isEqualTo(PaymentReceipt.Status.pending);
        assertThat(service.execute(context, mandate, amount).status()).isEqualTo(PaymentReceipt.Status.success);
        service.execute(context, mandate, amount);
        assertThat(events).containsExactly("verify", "measure", "settle", "status"); assertThat(measures).hasValue(1);
    }
    @Test void rejectedVerificationAndTamperedOfferNeverInvokeMetering() {
        var calls = new AtomicInteger(); var measures = new AtomicInteger();
        FacilitatorGateway gateway = new FacilitatorGateway() {
            public void verify(GatewayCommand command) { calls.incrementAndGet(); throw new PaymentException("APP_VERIFY_FAILED", "invalid credential"); }
            public GatewayResult execute(GatewayCommand command) { throw new AssertionError("must not settle"); }
        };
        var service = new PaymentService(new IntentHandlerRegistry(List.of(new MeteredIntentHandler(gateway))), ignored -> HASH);
        var offer = offer(); var mandate = mandate(offer);
        assertThatThrownBy(() -> service.execute(PaymentContext.pay(offer), mandate, () -> { measures.incrementAndGet(); return "1"; })).isInstanceOf(PaymentException.class);
        assertThat(measures).hasValue(0); assertThat(calls).hasValue(1);
        var wrong = new PaymentMandate(null, new PaymentMandate.OfferRef("another", HASH), mandate.payer(), mandate.credential(), Instant.now());
        assertThatThrownBy(() -> service.execute(PaymentContext.pay(offer), wrong, () -> { measures.incrementAndGet(); return "1"; })).isInstanceOf(PaymentException.class);
        assertThat(measures).hasValue(0);
    }
}
