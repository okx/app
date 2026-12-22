package com.okx.app.protocol;

import com.fasterxml.jackson.databind.JsonMappingException;
import com.okx.app.protocol.credential.Eip3009Credential;
import com.okx.app.protocol.intent.ExactIntent;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProtocolModelTest {
    @Test
    void offerAndMandateRoundTripKeepTaggedTypes() throws Exception {
        PaymentOffer offer = offer(new ExactIntent("7", "test"));
        String json = JsonSupport.MAPPER.writeValueAsString(offer);
        PaymentOffer decoded = JsonSupport.MAPPER.readValue(json, PaymentOffer.class);
        assertThat(decoded).isEqualTo(offer);
        assertThat(json).contains("\"protocol\":\"app/1\"");
        assertThat(json).contains("\"kind\":\"exact\"");
        assertThat(json.split("\\\"kind\\\"").length - 1).isEqualTo(1);

        Eip3009Credential credential = new Eip3009Credential(
                address(1), address(2), "7", 1, 10, bytes32(3), 27, bytes32(4), bytes32(5));
        PaymentMandate mandate = new PaymentMandate(null,
                new PaymentMandate.OfferRef("offer-1", "0x01"), address(1), credential,
                Instant.parse("2026-01-01T00:00:00Z"));
        PaymentMandate mandateDecoded = JsonSupport.MAPPER.readValue(
                JsonSupport.MAPPER.writeValueAsBytes(mandate), PaymentMandate.class);
        assertThat(mandateDecoded).isEqualTo(mandate);
    }

    @Test
    void unknownIntentFailsClosed() {
        String json = """
                {"protocol":"app/1","offerId":"o","network":"eip155:196",
                 "asset":"0x1111111111111111111111111111111111111111",
                 "payee":"0x2222222222222222222222222222222222222222",
                 "intent":{"kind":"escrow","amount":"1"},"mode":"instant",
                 "validBefore":"2027-01-01T00:00:00Z",
                 "signingHint":{"credentialTypes":["eip3009"]}}
                """;
        assertThatThrownBy(() -> JsonSupport.MAPPER.readValue(json, PaymentOffer.class))
                .isInstanceOf(JsonMappingException.class);
    }

    @Test
    void mandateRequiresOfferHash() {
        assertThatThrownBy(() -> new PaymentMandate.OfferRef("offer-1", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("offerRef.offerHash");
    }

    private static PaymentOffer offer(com.okx.app.protocol.intent.PaymentIntent intent) {
        return new PaymentOffer(null, "offer-1", "eip155:196", address(1), address(2),
                intent, PaymentOffer.Mode.instant, null, null,
                Instant.parse("2027-01-01T00:00:00Z"),
                new PaymentOffer.Resource("http://localhost/demo", "GET", "demo", "application/json"),
                new PaymentOffer.SigningHint(List.of("eip3009"),
                        new PaymentOffer.Eip712Domain("Token", "1", 196, address(1), null),
                        null, null, null));
    }

    private static String address(int value) { return "0x" + String.format("%040x", value); }
    private static String bytes32(int value) { return "0x" + String.format("%064x", value); }
}
