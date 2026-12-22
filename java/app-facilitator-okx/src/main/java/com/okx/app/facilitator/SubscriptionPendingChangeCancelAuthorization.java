package com.okx.app.facilitator;

import java.util.Objects;

/** Payer EIP-712 authorization for cancelling a pending subscription plan change. */
public record SubscriptionPendingChangeCancelAuthorization(
        String subId, String newSubId, String nonce, long deadline, String signature) {
    public SubscriptionPendingChangeCancelAuthorization {
        Objects.requireNonNull(subId, "subId");
        Objects.requireNonNull(newSubId, "newSubId");
        Objects.requireNonNull(nonce, "nonce");
        Objects.requireNonNull(signature, "signature");
        if (deadline < 1) throw new IllegalArgumentException("deadline must be positive");
    }
}
