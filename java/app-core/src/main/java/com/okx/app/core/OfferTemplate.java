package com.okx.app.core;

import com.okx.app.protocol.PaymentOffer;
import com.okx.app.protocol.intent.PaymentIntent;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** Immutable seller route configuration used to create per-request offers. */
public record OfferTemplate(
        String network,
        String asset,
        String payee,
        PaymentIntent intent,
        PaymentOffer.Mode mode,
        PaymentOffer.AccessSpec access,
        PaymentOffer.FacilitatorRef facilitator,
        PaymentOffer.SigningHint signingHint,
        Duration ttl,
        String lifecycleOfferId) {

    public OfferTemplate(String network, String asset, String payee, PaymentIntent intent, PaymentOffer.Mode mode,
                         PaymentOffer.AccessSpec access, PaymentOffer.FacilitatorRef facilitator,
                         PaymentOffer.SigningHint signingHint, Duration ttl) {
        this(network, asset, payee, intent, mode, access, facilitator, signingHint, ttl, null);
    }

    /** Plan changes keep the original subscription offerId; never create a new business identity. */
    public OfferTemplate forChange(String originalOfferId) {
        if (!(intent instanceof com.okx.app.protocol.intent.SubscriptionIntent subscription) || subscription.changeFrom() == null) {
            throw new IllegalArgumentException("forChange requires subscription changeFrom terms");
        }
        if (originalOfferId == null || originalOfferId.isBlank()) throw new IllegalArgumentException("original offerId is required");
        return new OfferTemplate(network, asset, payee, intent, mode, access, facilitator, signingHint, ttl, originalOfferId);
    }

    public PaymentOffer create(String method, String resourceUrl, String description) {
        Duration effectiveTtl = ttl == null ? Duration.ofSeconds(30_000) : ttl;
        if (intent instanceof com.okx.app.protocol.intent.SubscriptionIntent subscription && subscription.changeFrom() != null && lifecycleOfferId == null) {
            throw new IllegalArgumentException("subscription change template requires forChange(originalOfferId)");
        }
        return new PaymentOffer(null, lifecycleOfferId == null ? UUID.randomUUID().toString() : lifecycleOfferId, network, asset, payee,
                intent, mode == null ? PaymentOffer.Mode.instant : mode,
                access, facilitator, Instant.now().plus(effectiveTtl),
                new PaymentOffer.Resource(resourceUrl, method, description, "application/json"),
                signingHint);
    }
}
