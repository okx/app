package com.okx.app.transport.jakarta;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.okx.app.core.OfferHasher;
import com.okx.app.core.PaymentException;
import com.okx.app.protocol.JsonSupport;
import com.okx.app.protocol.PaymentChallenge;
import com.okx.app.protocol.PaymentCredentialEnvelope;
import com.okx.app.protocol.PaymentMandate;
import com.okx.app.protocol.PaymentOffer;
import com.okx.app.protocol.PaymentReceipt;
import com.okx.app.protocol.credential.SubscriptionCredential;
import com.okx.app.protocol.intent.ChannelIntent;
import com.okx.app.protocol.intent.MeteredIntent;
import com.okx.app.protocol.intent.SubscriptionIntent;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CanonicalAppCodecTest {
    private static final OfferHasher HASHER = ignored -> "0x" + "44".repeat(32);
    private static final String PAYER = address(1);
    private static final String PAYEE = address(2);
    private static final String TOKEN = address(3);
    private static final String FACILITATOR = address(4);
    private static final String PERMIT2 = address(5);
    private static final String SPENDER = address(6);
    private final CanonicalAppCodec codec = new CanonicalAppCodec();
    private final AppHeaderCodec base64 = new AppHeaderCodec();

    @Test
    void uptoAndSessionChallengesExposeCurrentAgentWalletShapes() {
        PaymentChallenge upto = codec.issue(meteredOffer(), HASHER);
        JsonNode uptoRequest = base64.decode(upto.request(), JsonNode.class);
        assertThat(upto.intent()).isEqualTo("upto");
        assertThat(uptoRequest.at("/methodDetails/acceptedTypes/0").asText()).isEqualTo("permit2");
        assertThat(uptoRequest.at("/methodDetails/acceptedTypes").size()).isEqualTo(1);
        assertThat(uptoRequest.at("/methodDetails/permit2/facilitator").asText())
                .isEqualTo(FACILITATOR);

        PaymentChallenge session = codec.issue(channelOffer(), HASHER);
        JsonNode sessionRequest = base64.decode(session.request(), JsonNode.class);
        assertThat(session.intent()).isEqualTo("session");
        assertThat(sessionRequest.path("channelContract").asText()).isEqualTo(SPENDER);
        assertThat(sessionRequest.at("/methodDetails/escrowContract").asText()).isEqualTo(SPENDER);
        assertThat(sessionRequest.at("/methodDetails/acceptedTypes/0").asText())
                .isEqualTo("authorization");
    }

    @Test
    void subscriptionAllowsOnlyBuyerSignedRequestExtensionsAndMapsFlatPayload() {
        PaymentOffer offer = subscriptionOffer();
        PaymentChallenge issued = codec.issue(offer, HASHER);
        ObjectNode request = (ObjectNode) base64.decode(issued.request(), JsonNode.class);
        request.put("termsDeadline", issued.expires().getEpochSecond());
        request.put("salt", bytes32("aa"));
        request.put("permitHash", bytes32("bb"));
        PaymentChallenge echoed = new PaymentChallenge(issued.id(), issued.realm(), issued.protocol(),
                issued.method(), issued.intent(), issued.expires(), issued.opaque(), base64.encode(request));
        JsonNode payload = JsonSupport.MAPPER.valueToTree(Map.of(
                "type", "permit2", "from", PAYER, "token", TOKEN, "allowance", "12",
                "spender", SPENDER, "nonce", 7, "expiration", 2_100_000_000,
                "sigDeadline", 2_100_000_000, "signature", signature("cc"),
                "termsSignature", signature("dd")));
        PaymentCredentialEnvelope envelope = new PaymentCredentialEnvelope(echoed,
                "did:pkh:eip155:196:" + PAYER, payload);

        PaymentOffer decodedOffer = codec.validateAndReadOffer(envelope, HASHER);
        PaymentMandate mandate = codec.mandate(envelope, decodedOffer, HASHER);

        assertThat(decodedOffer).isEqualTo(offer);
        assertThat(mandate.challenge()).isEqualTo(echoed);
        assertThat(mandate.credential()).isInstanceOf(SubscriptionCredential.class);
        SubscriptionCredential credential = (SubscriptionCredential) mandate.credential();
        assertThat(credential.permit().details().nonce()).isEqualTo(7);
        assertThat(credential.terms().planId()).isEqualTo(bytes32("64"));
        assertThat(credential.terms().permitHash()).isEqualTo(bytes32("bb"));
    }

    @Test
    void canonicalPendingReceiptExposesTransactionHashAsReference() {
        String txHash = bytes32("99");
        PaymentReceipt receipt = new PaymentReceipt(null, "channel-offer",
                PaymentReceipt.Status.pending, "1",
                new PaymentReceipt.OnchainInfo(txHash, null, null),
                null, null, null, Instant.parse("2026-09-30T12:36:02Z"));

        JsonNode wire = base64.decode(codec.receipt(receipt, channelOffer(), PAYER), JsonNode.class);

        assertThat(wire.path("status").asText()).isEqualTo("pending");
        assertThat(wire.path("reference").asText()).isEqualTo(txHash);
    }

    @Test
    void incompleteSubscriptionSignedEchoIsRejectedBeforeCreatingAMandate() {
        for (String field : List.of("termsDeadline", "salt", "permitHash")) {
            for (String invalidKind : List.of("absent", "null", "blank")) {
                PaymentOffer offer = subscriptionOffer();
                PaymentChallenge issued = codec.issue(offer, HASHER);
                ObjectNode request = (ObjectNode) base64.decode(issued.request(), JsonNode.class);
                request.put("termsDeadline", issued.expires().getEpochSecond());
                request.put("salt", bytes32("aa"));
                request.put("permitHash", bytes32("bb"));
                if ("absent".equals(invalidKind)) request.remove(field);
                else if ("null".equals(invalidKind)) request.putNull(field);
                else request.put(field, " ");
                PaymentChallenge echoed = new PaymentChallenge(issued.id(), issued.realm(), issued.protocol(),
                        issued.method(), issued.intent(), issued.expires(), issued.opaque(), base64.encode(request));
                PaymentCredentialEnvelope envelope = new PaymentCredentialEnvelope(echoed, null,
                        JsonSupport.MAPPER.valueToTree(Map.of("from", PAYER)));
                assertThat(codec.validateAndReadOffer(envelope, HASHER)).isEqualTo(offer);
                assertThatThrownBy(() -> codec.mandate(envelope, offer, HASHER))
                        .isInstanceOf(PaymentException.class)
                        .hasMessageContaining("challenge.request missing or invalid field: " + field)
                        .satisfies(error -> assertThat(((PaymentException) error).code())
                                .isEqualTo("APP_INVALID_CREDENTIAL"));
            }
        }
    }

    private static PaymentOffer meteredOffer() {
        return offer("metered", new MeteredIntent("10",
                new MeteredIntent.Meter("request", "1", 1, null), null),
                new PaymentOffer.SigningHint(List.of("permit2"),
                        new PaymentOffer.Eip712Domain("Permit2", null, 196, PERMIT2, null),
                        null, PERMIT2, SPENDER));
    }

    @Test void longChallengeHeadersAndQuotedValuesRoundTripWithoutRecursiveRegexOverflow() {
        var source = codec.issue(subscriptionOffer(), HASHER);
        var large = new PaymentChallenge(source.id(), "quoted-\\\\-\"-realm", source.protocol(), source.method(),
                source.intent(), source.expires(), "e".repeat(65_536), source.request());
        assertThat(codec.parseChallengeHeader(codec.challengeHeader(large))).isEqualTo(large);
    }

    @Test void changeQuoteBindsSellerChangeFromAndUsesCorrectEffectiveAtCode() {
        for (var effective : SubscriptionIntent.ChangeEffectiveAt.values()) {
            var create = subscriptionOffer(); var original = (SubscriptionIntent) create.intent();
            var changed = new SubscriptionIntent(original.amountPerPeriod(), original.amountMode(), original.periodSec(), original.periodMode(),
                    original.maxPeriods(), original.startAt(), original.contract(), original.plan(), original.initialCharge(), original.refundPolicy(), original.memo(),
                    new SubscriptionIntent.ChangeFrom(bytes32("ef"), effective));
            var template = new com.okx.app.core.OfferTemplate(create.network(), create.asset(), create.payee(), changed,
                    create.mode(), create.access(), create.facilitator(), create.signingHint(), java.time.Duration.ofMinutes(5)).forChange(create.offerId());
            var offer = template.create("POST", create.resource().url(), "change");
            assertThat(offer.offerId()).isEqualTo(create.offerId());
            var issued = codec.issue(offer, HASHER);
            var request = (ObjectNode) base64.decode(issued.request(), JsonNode.class);
            assertThat(request.at("/changeFrom/effectiveAt").asText()).isEqualTo(effective.name());
            request.put("termsDeadline", issued.expires().getEpochSecond()); request.put("salt", bytes32("aa")); request.put("permitHash", bytes32("bb"));
            var echoed = new PaymentChallenge(issued.id(), issued.realm(), issued.protocol(), issued.method(), issued.intent(), issued.expires(), issued.opaque(), base64.encode(request));
            JsonNode payload = JsonSupport.MAPPER.valueToTree(Map.of("from", PAYER, "token", TOKEN, "allowance", "12", "spender", SPENDER,
                    "nonce", 7, "expiration", 2_100_000_000L, "sigDeadline", 2_100_000_000L, "signature", signature("cc"), "termsSignature", signature("dd")));
            var envelope = new PaymentCredentialEnvelope(echoed, null, payload);
            var decoded = codec.validateAndReadOffer(envelope, HASHER);
            assertThat(((SubscriptionCredential) codec.mandate(envelope, decoded, HASHER).credential()).terms().changeEffectiveAt()).isEqualTo(effective.code());
            ((ObjectNode) request.path("changeFrom")).put("effectiveAt", effective == SubscriptionIntent.ChangeEffectiveAt.immediate ? "period_end" : "immediate");
            var tampered = new PaymentChallenge(issued.id(), issued.realm(), issued.protocol(), issued.method(), issued.intent(), issued.expires(), issued.opaque(), base64.encode(request));
            assertThatThrownBy(() -> codec.validateAndReadOffer(new PaymentCredentialEnvelope(tampered, null, payload), HASHER)).isInstanceOf(PaymentException.class);
        }
        assertThat(base64.decode(codec.issue(subscriptionOffer(), HASHER).request(), JsonNode.class).has("changeFrom")).isFalse();
    }

    private static PaymentOffer channelOffer() {
        return offer("channel", new ChannelIntent(SPENDER, "10", "1", null,
                        3_600, 300L, true, null),
                new PaymentOffer.SigningHint(List.of("channel-voucher"),
                        new PaymentOffer.Eip712Domain("Token", "1", 196, TOKEN, null),
                        new PaymentOffer.Eip712Domain("Channel", "1", 196, SPENDER, null),
                        null, null));
    }

    @Test void exactQuoteNeverAdvertisesUnimplementedHashButRetainsPermit2() {
        var hint = new PaymentOffer.SigningHint(List.of("permit2", "hash"), null, null, PERMIT2, SPENDER);
        var quote = codec.issue(offer("exact", new com.okx.app.protocol.intent.ExactIntent("1", null), hint), HASHER);
        var accepted = base64.decode(quote.request(), JsonNode.class).at("/methodDetails/acceptedTypes");
        assertThat(accepted.toString()).isEqualTo("[\"permit2\"]");
    }

    private static PaymentOffer subscriptionOffer() {
        SubscriptionIntent intent = new SubscriptionIntent("1", SubscriptionIntent.AmountMode.fixed,
                300, SubscriptionIntent.PeriodMode.fixed_seconds, 12, Instant.EPOCH, SPENDER,
                new SubscriptionIntent.Plan(bytes32("64"), "Demo", null, 1, List.of()),
                new SubscriptionIntent.InitialCharge(1, "1", true),
                SubscriptionIntent.RefundPolicy.no_prorate, null);
        return offer("subscription", intent, new PaymentOffer.SigningHint(List.of("subscription"),
                new PaymentOffer.Eip712Domain("A2APaySubscription", "1", 196, SPENDER, null),
                null, PERMIT2, SPENDER));
    }

    private static PaymentOffer offer(String id, com.okx.app.protocol.intent.PaymentIntent intent,
                                      PaymentOffer.SigningHint hint) {
        return new PaymentOffer(null, id + "-offer", "eip155:196", TOKEN, PAYEE, intent,
                PaymentOffer.Mode.persistent, null,
                new PaymentOffer.FacilitatorRef(FACILITATOR, null, null, hint.credentialTypes()),
                Instant.now().plusSeconds(300),
                new PaymentOffer.Resource("http://merchant.test/" + id, "POST", id, "application/json"),
                hint);
    }

    private static String address(int value) { return "0x" + String.format("%040x", value); }
    private static String bytes32(String pair) { return "0x" + pair.repeat(32); }
    private static String signature(String pair) { return "0x" + pair.repeat(65); }
}
