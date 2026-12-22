package com.okx.app.transport.jakarta;

import jakarta.servlet.http.HttpServletRequest;

import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;

/**
 * Bounded APP-Access fast path. Stale, unpaid, or owner-mismatched entries are
 * refreshed from the authoritative source; source failure returns null so the
 * transport emits an unauthorized response without offering a new subscription.
 */
public final class CachingEntitlementResolver
        implements SubscriptionAccessAuthorizer.EntitlementResolver {
    private final SubscriptionAccessAuthorizer.EntitlementResolver authoritative;
    private final long ttlSeconds;
    private final Clock clock;
    private final ConcurrentHashMap<String, Cached> cache = new ConcurrentHashMap<>();

    public CachingEntitlementResolver(
            SubscriptionAccessAuthorizer.EntitlementResolver authoritative,
            Duration ttl) {
        this(authoritative, ttl, Clock.systemUTC());
    }

    CachingEntitlementResolver(
            SubscriptionAccessAuthorizer.EntitlementResolver authoritative,
            Duration ttl, Clock clock) {
        this.authoritative = Objects.requireNonNull(authoritative, "authoritative");
        this.ttlSeconds = Objects.requireNonNull(ttl, "ttl").toSeconds();
        if (ttlSeconds < 0) throw new IllegalArgumentException("ttl must not be negative");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public SubscriptionAccessAuthorizer.Entitlement resolve(
            SubscriptionAccessAuthorizer.Proof proof,
            ProtectedRoute route,
            HttpServletRequest request) {
        long now = clock.instant().getEpochSecond();
        String key = proof.subId().toLowerCase(java.util.Locale.ROOT);
        Cached cached = cache.get(key);
        long age = cached == null ? -1 : now - cached.updatedAt();
        SubscriptionAccessAuthorizer.Entitlement current = cached == null ? null : currentPeriod(cached.value(), now);
        if (ttlSeconds > 0 && cached != null && age >= 0 && age <= ttlSeconds
                && cached.value().payer().equalsIgnoreCase(proof.payer())
                && current != null && SubscriptionAccessAuthorizer.paidForCurrentPeriod(current)) {
            return current;
        }
        try {
            SubscriptionAccessAuthorizer.Entitlement fresh =
                    authoritative.resolve(proof, route, request);
            if (fresh != null) cache.put(key, new Cached(fresh, now));
            // Use the entitlement's authoritative period on a fresh lookup.
            // Local period math is only used for the cached fast path above.
            return fresh;
        } catch (RuntimeException error) {
            throw new com.okx.app.core.PaymentException("APP_ACCESS_UNAVAILABLE", "subscription status is temporarily unavailable");
        }
    }

    private static SubscriptionAccessAuthorizer.Entitlement currentPeriod(
            SubscriptionAccessAuthorizer.Entitlement value, long now) {
        if (value.periodMode() == null || value.startAt() == null || value.periodSec() == null
                || value.startAt().getEpochSecond() <= 0) return null;
        long elapsed;
        if (now < value.startAt().getEpochSecond()) elapsed = 0;
        else if (value.periodMode() == 0 && value.periodSec() > 0) {
            elapsed = (now - value.startAt().getEpochSecond()) / value.periodSec() + 1;
        } else if (value.periodMode() == 1 && value.periodSec() == 0) {
            Instant anchor = value.billingAnchor() == null || value.billingAnchor().equals(Instant.EPOCH)
                    ? value.startAt() : value.billingAnchor();
            elapsed = months(anchor, Instant.ofEpochSecond(now)) - months(anchor, value.startAt()) + 1;
        } else return null;
        return new SubscriptionAccessAuthorizer.Entitlement(value.active(), value.payer(), value.subId(),
                value.planId(), value.tier(), value.merchant(), value.lastChargedPeriod(), elapsed,
                value.periodMode(), value.startAt(), value.billingAnchor(), value.periodSec());
    }

    private static long months(Instant anchor, Instant time) {
        if (!time.isAfter(anchor)) return 0;
        var base = anchor.atZone(ZoneOffset.UTC);
        long count = ChronoUnit.MONTHS.between(YearMonth.from(base), YearMonth.from(time.atZone(ZoneOffset.UTC)));
        if (base.plusMonths(count).toInstant().isAfter(time)) count--;
        return Math.max(0, count);
    }

    private record Cached(SubscriptionAccessAuthorizer.Entitlement value, long updatedAt) {}
}
