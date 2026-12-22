package com.okx.app.transport.jakarta;

import com.okx.app.protocol.JsonSupport;
import com.okx.app.core.OfferTemplate;
import com.okx.app.core.PaymentOperation;
import com.okx.app.protocol.intent.ExactIntent;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.web3j.crypto.ECKeyPair;
import org.web3j.crypto.Hash;
import org.web3j.crypto.Keys;
import org.web3j.crypto.Sign;
import org.web3j.utils.Numeric;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.nio.charset.StandardCharsets;
import com.fasterxml.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;

class SubscriptionAccessAuthorizerTest {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final String SUB_ID = "0x" + "ab".repeat(32);
    private static final String MERCHANT = "0x" + "ab".repeat(20);

    @Test
    void validSelfSignatureRequiresAPaidMatchingPeriodNotAnActiveFlag() throws Exception {
        ECKeyPair key = ECKeyPair.create(BigInteger.ONE);
        String payer = "0x" + Keys.getAddress(key.getPublicKey());
        String encoded = proof(key, payer, NOW.getEpochSecond());
        MockHttpServletRequest request = new MockHttpServletRequest();

        SubscriptionAccessAuthorizer cancelledButPaid = authorizer((proof, route, ignored) ->
                new SubscriptionAccessAuthorizer.Entitlement(
                        false, payer, SUB_ID, null, null, MERCHANT, 2L, 2L));
        SubscriptionAccessAuthorizer activeButUnpaid = authorizer((proof, route, ignored) ->
                new SubscriptionAccessAuthorizer.Entitlement(
                        true, payer, SUB_ID, null, null, MERCHANT, 1L, 2L));
        SubscriptionAccessAuthorizer wrongPlanPolicy = new SubscriptionAccessAuthorizer(
                (proof, route, ignored) -> new SubscriptionAccessAuthorizer.Entitlement(
                        true, payer, SUB_ID, "0x" + "11".repeat(32), 1, MERCHANT, 2L, 2L),
                (entitlement, route, ignored) -> entitlement.tier() == 2,
                Duration.ofMinutes(5), Clock.fixed(NOW, ZoneOffset.UTC));

        assertThat(cancelledButPaid.verifyCanonical(encoded, route(MERCHANT), request)).isTrue();
        assertThat(activeButUnpaid.verifyCanonical(encoded, route(MERCHANT), request)).isFalse();
        assertThat(wrongPlanPolicy.verifyCanonical(encoded, route(MERCHANT), request)).isFalse();
    }

    @Test
    void futureTimestampOutsideWindowFailsClosedBeforeResolver() throws Exception {
        ECKeyPair key = ECKeyPair.create(BigInteger.ONE);
        String payer = "0x" + Keys.getAddress(key.getPublicKey());
        String encoded = proof(key, payer, NOW.plusSeconds(301).getEpochSecond());
        SubscriptionAccessAuthorizer verifier = authorizer((proof, route, ignored) ->
                new SubscriptionAccessAuthorizer.Entitlement(
                        true, payer, SUB_ID, null, null, null, 1L, 1L));

        assertThat(verifier.verifyCanonical(encoded, route(MERCHANT), new MockHttpServletRequest())).isFalse();
    }

    private static SubscriptionAccessAuthorizer authorizer(
            SubscriptionAccessAuthorizer.EntitlementResolver resolver) {
        return new SubscriptionAccessAuthorizer(resolver, (entitlement, route, request) -> true,
                Duration.ofMinutes(5),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void canonicalKindStandardBase64AndNormalizedRecoveryIdAreCompatible() throws Exception {
        ECKeyPair key = ephemeralKey();
        String payer = "0x" + Keys.getAddress(key);
        ObjectNode json = (ObjectNode) JsonSupport.MAPPER.readTree(Base64.getUrlDecoder().decode(proof(key, payer, NOW.getEpochSecond())));
        String original = json.path("signature").asText();
        String normalized = original.substring(0, original.length() - 2)
                + String.format("%02x", Integer.parseInt(original.substring(original.length() - 2), 16) - 27);
        var verifier = authorizer((p, route, request) -> new SubscriptionAccessAuthorizer.Entitlement(
                true, payer, SUB_ID, null, null, MERCHANT, 1L, 1L));
        for (boolean kind : new boolean[]{false, true}) for (String signature : new String[]{original, normalized}) {
            json.put("signature", signature);
            if (kind) json.put("kind", "subscription-id"); else json.remove("kind");
            byte[] bytes = JsonSupport.MAPPER.writeValueAsBytes(json);
            assertThat(verifier.verifyCanonical(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes), route(MERCHANT), null)).isTrue();
            assertThat(verifier.verifyCanonical(Base64.getEncoder().encodeToString(bytes), route(MERCHANT), null)).isTrue();
        }
    }

    @Test
    void wrongKindNullKindAndInvalidRecoveryIdFailBeforeEntitlementLookup() throws Exception {
        ECKeyPair key = ephemeralKey();
        String payer = "0x" + Keys.getAddress(key);
        ObjectNode json = (ObjectNode) JsonSupport.MAPPER.readTree(Base64.getUrlDecoder().decode(proof(key, payer, NOW.getEpochSecond())));
        var verifier = authorizer((p, route, request) -> { throw new AssertionError("invalid proof reached resolver"); });
        json.put("kind", "channel-id");
        assertThat(verifier.verifyCanonical(Base64.getEncoder().encodeToString(JsonSupport.MAPPER.writeValueAsBytes(json)), route(MERCHANT), null)).isFalse();
        json.putNull("kind");
        assertThat(verifier.verifyCanonical(Base64.getEncoder().encodeToString(JsonSupport.MAPPER.writeValueAsBytes(json)), route(MERCHANT), null)).isFalse();
        json.put("kind", "subscription-id");
        String signature = json.path("signature").asText();
        json.put("signature", signature.substring(0, signature.length() - 2) + "02");
        assertThat(verifier.verifyCanonical(Base64.getEncoder().encodeToString(JsonSupport.MAPPER.writeValueAsBytes(json)), route(MERCHANT), null)).isFalse();
    }

    @Test
    void currentRouteMerchantCannotBeDisabledByAnAllowAllPlanPolicy() throws Exception {
        ECKeyPair key = ephemeralKey();
        String payer = "0x" + Keys.getAddress(key);
        String encoded = proof(key, payer, NOW.getEpochSecond());
        var verifier = authorizer((proof, route, request) -> new SubscriptionAccessAuthorizer.Entitlement(
                true, payer, SUB_ID, "0x" + "11".repeat(32), 1, MERCHANT, 1L, 1L));
        assertThat(verifier.verifyCanonical(encoded, route(MERCHANT), null)).isTrue();
        assertThat(verifier.verifyCanonical(encoded, route("0x" + "33".repeat(20)), null)).isFalse();
        assertThat(verifier.verifyCanonical(encoded, route("0x" + MERCHANT.substring(2).toUpperCase()), null)).isTrue();
    }

    @Test
    void missingMerchantOrCurrentRouteCannotAuthorizeAPaidProof() throws Exception {
        ECKeyPair key = ephemeralKey();
        String payer = "0x" + Keys.getAddress(key);
        String encoded = proof(key, payer, NOW.getEpochSecond());
        var verifier = authorizer((proof, route, request) -> new SubscriptionAccessAuthorizer.Entitlement(
                true, payer, SUB_ID, null, null, null, 1L, 1L));
        assertThat(verifier.verifyCanonical(encoded, route(MERCHANT), null)).isFalse();
        var noLookup = authorizer((proof, route, request) -> { throw new AssertionError("missing route reached resolver"); });
        assertThat(noLookup.verifyCanonical(encoded, null, null)).isFalse();
        assertThat(noLookup.verifyCanonical(encoded, route("merchant-a"), null)).isFalse();
    }

    private static ProtectedRoute route(String merchant) {
        var template = new OfferTemplate("eip155:196", "0x" + "44".repeat(20), merchant,
                new ExactIntent("1", "subscription resource"), null, null, null, null,
                Duration.ofMinutes(5));
        return ProtectedRoute.fixed("GET", "/subscription-resource", "paid resource", template,
                PaymentOperation.PAY, null);
    }

    private static ECKeyPair ephemeralKey() throws Exception {
        Process process = new ProcessBuilder("openssl", "rand", "-hex", "32").start();
        String entropy = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        if (process.waitFor() != 0) throw new IllegalStateException("test entropy unavailable");
        return ECKeyPair.create(new BigInteger(entropy, 16));
    }

    private static String proof(ECKeyPair key, String payer, long timestamp) throws Exception {
        byte[] packed = ByteBuffer.allocate(84)
                .put(Numeric.hexStringToByteArray(SUB_ID))
                .put(Numeric.hexStringToByteArray(payer))
                .put(uint256(timestamp))
                .array();
        Sign.SignatureData signed = Sign.signPrefixedMessage(Hash.sha3(packed), key);
        String signature = "0x" + Numeric.toHexStringNoPrefix(signed.getR())
                + Numeric.toHexStringNoPrefix(signed.getS())
                + Numeric.toHexStringNoPrefix(signed.getV());
        byte[] json = JsonSupport.MAPPER.writeValueAsBytes(
                new SubscriptionAccessAuthorizer.Proof(SUB_ID, payer, timestamp, signature));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(json);
    }

    private static byte[] uint256(long value) {
        byte[] raw = BigInteger.valueOf(value).toByteArray();
        byte[] output = new byte[32];
        System.arraycopy(raw, 0, output, output.length - raw.length, raw.length);
        return output;
    }
}
