package com.okx.app.transport.jakarta;

import com.okx.app.crypto.EvmSignatureVerifier;
import com.okx.app.core.PaymentException;
import com.okx.app.protocol.JsonSupport;
import com.okx.app.protocol.access.AccessProof;
import jakarta.servlet.http.HttpServletRequest;
import org.web3j.crypto.Hash;
import org.web3j.utils.Numeric;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Objects;

/**
 * Verifies the current APP-Access EIP-191 proof and resolves authoritative subscription state.
 * A self-signature never grants access without a matching, currently-paid entitlement.
 */
public final class SubscriptionAccessAuthorizer implements AccessVerifier {
    private final EntitlementResolver resolver;
    private final EntitlementPolicy policy;
    private final long windowSeconds;
    private final Clock clock;

    public SubscriptionAccessAuthorizer(EntitlementResolver resolver, EntitlementPolicy policy) {
        this(resolver, policy, Duration.ofMinutes(5), Clock.systemUTC());
    }

    public SubscriptionAccessAuthorizer(EntitlementResolver resolver, EntitlementPolicy policy,
                                        Duration window, Clock clock) {
        this.resolver = Objects.requireNonNull(resolver, "resolver");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.windowSeconds = Objects.requireNonNull(window, "window").toSeconds();
        if (windowSeconds < 0) throw new IllegalArgumentException("window must not be negative");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public boolean verify(AccessProof proof, ProtectedRoute route, HttpServletRequest request) {
        return false;
    }

    @Override
    public boolean verifyCanonical(String encodedProof, ProtectedRoute route,
                                   HttpServletRequest request) {
        try {
            // The target merchant comes from the current trusted route, never from the proof
            // or resolver. A permissive custom plan policy cannot disable this binding.
            if (route == null) return false;
            requireHex(route.offer().payee(), 20, "route.payee");
            var json = JsonSupport.MAPPER.readTree(
                    Base64.getUrlDecoder().decode(encodedProof.trim().replace('+', '-').replace('/', '_')));
            if (json.has("kind") && (!json.path("kind").isTextual() || !"subscription-id".equals(json.path("kind").asText()))) return false;
            Proof proof = JsonSupport.MAPPER.treeToValue(json, Proof.class);
            requireHex(proof.subId(), 32, "subId");
            requireHex(proof.payer(), 20, "payer");
            requireHex(proof.signature(), 65, "signature");
            long now = clock.instant().getEpochSecond();
            if (proof.timestamp() < 0 || Math.abs(Math.subtractExact(now, proof.timestamp())) > windowSeconds) {
                return false;
            }
            EvmSignatureVerifier.verifyPersonalMessage(digest(proof), proof.signature(), proof.payer());
            Entitlement entitlement;
            try { entitlement = resolver.resolve(proof, route, request); }
            catch (RuntimeException unavailable) {
                throw new PaymentException("APP_ACCESS_UNAVAILABLE", "subscription status is temporarily unavailable");
            }
            return entitlement != null
                    && entitlement.payer().equalsIgnoreCase(proof.payer())
                    && entitlement.subId().equalsIgnoreCase(proof.subId())
                    && entitlement.merchant() != null
                    && entitlement.merchant().equalsIgnoreCase(route.offer().payee())
                    && paidForCurrentPeriod(entitlement)
                    && policy.authorize(entitlement, route, request);
        } catch (PaymentException error) {
            if ("APP_ACCESS_UNAVAILABLE".equals(error.code())) throw error;
            return false;
        } catch (RuntimeException | java.io.IOException error) {
            return false;
        }
    }

    static boolean paidForCurrentPeriod(Entitlement entitlement) {
        return entitlement.lastChargedPeriod() != null
                && entitlement.elapsedPeriods() != null
                && entitlement.elapsedPeriods() > 0
                && entitlement.lastChargedPeriod() >= entitlement.elapsedPeriods();
    }

    private static byte[] digest(Proof proof) {
        byte[] subId = Numeric.hexStringToByteArray(proof.subId());
        byte[] payer = Numeric.hexStringToByteArray(proof.payer());
        byte[] timestamp = uint256(proof.timestamp());
        ByteBuffer packed = ByteBuffer.allocate(32 + 20 + 32);
        packed.put(subId).put(payer).put(timestamp);
        return Hash.sha3(packed.array());
    }

    private static byte[] uint256(long value) {
        byte[] raw = BigInteger.valueOf(value).toByteArray();
        byte[] output = new byte[32];
        int length = Math.min(raw.length, output.length);
        System.arraycopy(raw, raw.length - length, output, output.length - length, length);
        return output;
    }

    private static void requireHex(String value, int bytes, String field) {
        if (value == null || !value.matches("(?i)^0x[0-9a-f]{" + (bytes * 2) + "}$")) {
            throw new IllegalArgumentException(field + " has invalid shape");
        }
    }

    public record Proof(String subId, String payer, long timestamp, String signature, String kind) {
        /** Preserve source compatibility with the historical four-field proof. */
        public Proof(String subId, String payer, long timestamp, String signature) {
            this(subId, payer, timestamp, signature, null);
        }
    }

    public record Entitlement(boolean active, String payer, String subId,
                              String planId, Integer tier, String merchant,
                              Long lastChargedPeriod, Long elapsedPeriods,
                              Integer periodMode, java.time.Instant startAt,
                              java.time.Instant billingAnchor, Long periodSec) {
        public Entitlement(boolean active, String payer, String subId, String planId, Integer tier,
                           String merchant, Long lastChargedPeriod, Long elapsedPeriods) {
            this(active, payer, subId, planId, tier, merchant, lastChargedPeriod, elapsedPeriods,
                    null, null, null, null);
        }
        /** Compatibility constructor; missing period facts deliberately fail closed. */
        public Entitlement(boolean active, String payer, String subId,
                           String planId, Integer tier, String merchant) {
            this(active, payer, subId, planId, tier, merchant, null, null);
        }

        public Entitlement {
            Objects.requireNonNull(payer, "payer");
            Objects.requireNonNull(subId, "subId");
        }
    }

    @FunctionalInterface
    public interface EntitlementResolver {
        Entitlement resolve(Proof proof, ProtectedRoute route, HttpServletRequest request);
    }

    /** Adds plan/tier/resource policy after the mandatory current-route merchant binding. */
    @FunctionalInterface
    public interface EntitlementPolicy {
        boolean authorize(Entitlement entitlement, ProtectedRoute route, HttpServletRequest request);
    }
}
