package com.okx.app.facilitator;

import java.util.Objects;

/** Buyer or merchant EIP-712 authorization for APP subscription cancellation. */
public record SubscriptionCancelAuthorization(
        int action, int initiator, String subId, String nonce, long deadline, String signature) {
    public SubscriptionCancelAuthorization {
        Objects.requireNonNull(subId, "subId");
        Objects.requireNonNull(nonce, "nonce");
        Objects.requireNonNull(signature, "signature");
        if (deadline < 1) throw new IllegalArgumentException("deadline must be positive");
    }
}
