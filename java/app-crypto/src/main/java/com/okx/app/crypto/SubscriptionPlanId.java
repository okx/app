package com.okx.app.crypto;

import org.web3j.crypto.Hash;
import org.web3j.utils.Numeric;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Converts a human-readable subscription plan ID to its canonical wire value. */
public final class SubscriptionPlanId {
    private SubscriptionPlanId() {}

    /**
     * The deployed Facilitator stores plan ids as bytes32 keccak256(UTF-8 business id).
     * Already-canonical bytes32 values are preserved to make mapping idempotent.
     */
    public static String canonical(String businessId) {
        if (businessId == null || businessId.isBlank()) {
            throw new IllegalArgumentException("subscription planId must not be blank");
        }
        if (businessId.matches("(?i)0x[0-9a-f]{64}")) {
            return businessId.toLowerCase(Locale.ROOT);
        }
        return Numeric.toHexString(Hash.sha3(businessId.getBytes(StandardCharsets.UTF_8)));
    }
}
