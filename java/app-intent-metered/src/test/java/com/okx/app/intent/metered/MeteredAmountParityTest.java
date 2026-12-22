package com.okx.app.intent.metered;

import com.okx.app.core.*;
import com.okx.app.protocol.*;
import com.okx.app.protocol.credential.Permit2Credential;
import com.okx.app.protocol.intent.MeteredIntent;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.*;

class MeteredAmountParityTest {
    private static final String HASH = "0x" + "ab".repeat(32);
    private static String address(int n) { return "0x" + String.format("%040x", n); }

    private static PaymentOffer offer() {
        return new PaymentOffer(null, "amount-parity-offer", "eip155:196", address(1), address(2),
                new MeteredIntent("2", new MeteredIntent.Meter("request", "1", 1, null), null),
                PaymentOffer.Mode.instant, null,
                new PaymentOffer.FacilitatorRef(address(3), null, null, List.of("permit2")),
                Instant.now().plusSeconds(300), null,
                new PaymentOffer.SigningHint(List.of("permit2"), null, null, address(4), address(5)));
    }

    private static PaymentMandate mandate(PaymentOffer offer) {
        var credential = new Permit2Credential(address(4), new Permit2Credential.Permitted(address(1), "2"),
                address(5), "1", Instant.now().plusSeconds(300).getEpochSecond(), "0x" + "cd".repeat(65),
                new Permit2Credential.Witness(address(2), address(3), 0));
        return new PaymentMandate(null, new PaymentMandate.OfferRef(offer.offerId(), HASH),
                address(6), credential, Instant.now());
    }

    @Test void directAmountsAreForwardedWithoutLocalRangeChecks() throws Exception {
        for (String actual : List.of("0", "-1", "1", "3", "900719925474099312345")) {
            var events = new ArrayList<String>();
            var gateway = new AmountGateway(actual, events);
            var offer = offer();
            var context = new PaymentContext(offer, PaymentOperation.PAY, actual, null, false);
            var receipt = new MeteredIntentHandler(gateway).handle(context, mandate(offer));
            assertReceipt(actual, receipt);
            assertThat(events).containsExactly("execute");
        }
    }

    @Test void deferredAmountsVerifyThenMeasureThenSettleWithoutLocalRangeChecks() throws Exception {
        for (String actual : List.of("0", "-1", "1", "3", "900719925474099312345")) {
            var events = new ArrayList<String>();
            var gateway = new AmountGateway(actual, events);
            var service = new PaymentService(new IntentHandlerRegistry(List.of(new MeteredIntentHandler(gateway))),
                    ignored -> HASH);
            var offer = offer();
            var mandate = mandate(offer);
            java.util.function.Supplier<String> measure = () -> { events.add("measure"); return actual; };
            var receipt = service.execute(PaymentContext.pay(offer), mandate, measure);
            assertReceipt(actual, receipt);
            assertThat(service.execute(PaymentContext.pay(offer), mandate, measure)).isEqualTo(receipt);
            assertThat(events).containsExactly("verify", "measure", "settle");
        }
    }

    @Test void missingAmountsStillFailBeforeSettlement() {
        for (String actual : new String[] { null, "", " " }) {
            var events = new ArrayList<String>();
            var handler = new MeteredIntentHandler(new AmountGateway("unused", events));
            var offer = offer();
            var mandate = mandate(offer);
            assertThatThrownBy(() -> handler.handle(
                    new PaymentContext(offer, PaymentOperation.PAY, actual, null, false), mandate))
                    .isInstanceOf(PaymentException.class).hasMessageContaining("requires actualAmount");
            assertThat(events).isEmpty();
            assertThatThrownBy(() -> handler.handleDeferred(PaymentContext.pay(offer), mandate, () -> actual))
                    .isInstanceOf(PaymentException.class).hasMessageContaining("requires actualAmount");
            assertThat(events).containsExactly("verify");
        }
    }

    private static void assertReceipt(String actual, PaymentReceipt receipt) {
        boolean positive = new BigInteger(actual).signum() > 0;
        assertThat(receipt.status()).isEqualTo(positive ? PaymentReceipt.Status.success : PaymentReceipt.Status.failed);
        assertThat(receipt.settledAmount()).isEqualTo(positive
                ? new BigInteger(actual).min(BigInteger.TWO).toString() : "0");
        if (!positive) assertThat(receipt.failure().code()).isEqualTo("APP_REMOTE_AMOUNT_INVALID");
    }

    /** Models the existing remote contract; the handler must not preempt or rewrite it. */
    private static final class AmountGateway implements FacilitatorGateway {
        private final String expected;
        private final List<String> events;
        private AmountGateway(String expected, List<String> events) { this.expected = expected; this.events = events; }
        @Override public void verify(GatewayCommand command) { events.add("verify"); }
        @Override public GatewayResult execute(GatewayCommand command) { events.add("execute"); return result(command); }
        @Override public GatewayResult settleVerified(GatewayCommand command) { events.add("settle"); return result(command); }
        private GatewayResult result(GatewayCommand command) {
            assertThat(command.actualAmount()).isEqualTo(expected);
            boolean positive = new BigInteger(expected).signum() > 0;
            return new GatewayResult(positive ? PaymentReceipt.Status.success : PaymentReceipt.Status.failed,
                    address(6), positive ? new BigInteger(expected).min(BigInteger.TWO).toString() : "0",
                    positive ? HASH : null, null, null, null, null,
                    positive ? null : "APP_REMOTE_AMOUNT_INVALID", positive ? null : "actualAmount must be > 0");
        }
    }
}
