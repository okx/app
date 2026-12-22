package com.okx.app.facilitator;

/** Public operation identity only; never retain signatures or wallet credentials. */
@FunctionalInterface
public interface SubscriptionChangeReferenceResolver {
    String resolve(Context context) throws Exception;
    record Context(String action, String offerId, String subId, String newSubId,
                   Long chainId, String subscriptionContract, Integer planTier, String nonce, Long deadline) {}
}
