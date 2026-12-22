package com.okx.app.facilitator;

/** Opt-in trusted read-only evidence, containing no signature or Authorization. */
@FunctionalInterface
public interface SubscriptionCancellationReferenceResolver {
    String resolve(Context context) throws Exception;
    record Context(String offerId, String subId, int action, Integer initiator, String nonce, Long deadline) {}
}
