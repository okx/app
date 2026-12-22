package com.okx.app.transport.jakarta;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CachingEntitlementResolverTest {
    @Test
    void paidRowsUseBoundedCacheButUnpaidRowsRefreshAndOutagesFailClosed() {
        String payer = "0x" + "11".repeat(20);
        String subId = "0x" + "22".repeat(32);
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<SubscriptionAccessAuthorizer.Entitlement> latest =
                new AtomicReference<>(entitlement(payer, subId, 1, 1));
        AtomicReference<Boolean> fail = new AtomicReference<>(false);
        CachingEntitlementResolver resolver = new CachingEntitlementResolver(
                (proof, route, request) -> {
                    calls.incrementAndGet();
                    if (fail.get()) throw new IllegalStateException("status unavailable");
                    return latest.get();
                }, Duration.ofSeconds(30),
                Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC));
        var proof = new SubscriptionAccessAuthorizer.Proof(subId, payer, 0, "unused");

        assertThat(resolver.resolve(proof, null, null).lastChargedPeriod()).isEqualTo(1);
        assertThat(resolver.resolve(proof, null, null).lastChargedPeriod()).isEqualTo(1);
        assertThat(calls).hasValue(1);

        // A different subscription starts unpaid, so it is never trusted as a fast path.
        String unpaidSubId = "0x" + "33".repeat(32);
        var unpaidProof = new SubscriptionAccessAuthorizer.Proof(unpaidSubId, payer, 0, "unused");
        latest.set(entitlement(payer, unpaidSubId, 1, 2));
        assertThat(resolver.resolve(unpaidProof, null, null).lastChargedPeriod()).isEqualTo(1);
        latest.set(entitlement(payer, unpaidSubId, 2, 2));
        assertThat(resolver.resolve(unpaidProof, null, null).lastChargedPeriod()).isEqualTo(2);

        String missingSubId = "0x" + "44".repeat(32);
        fail.set(true);
        assertThatThrownBy(() -> resolver.resolve(
                new SubscriptionAccessAuthorizer.Proof(missingSubId, payer, 0, "unused"),
                null, null)).isInstanceOf(com.okx.app.core.PaymentException.class).hasMessageContaining("temporarily unavailable");
    }

    private static SubscriptionAccessAuthorizer.Entitlement entitlement(
            String payer, String subId, long paid, long elapsed) {
        return new SubscriptionAccessAuthorizer.Entitlement(
                true, payer, subId, null, null, null, paid, elapsed, 0,
                Instant.parse("2026-01-01T00:00:00Z").minusSeconds((elapsed - 1) * 60),
                Instant.parse("2026-01-01T00:00:00Z"), 60L);
    }

    @Test
    void periodBoundaryInsideTtlRefreshesUnpaidStateAndMissingScheduleIsReadThrough() {
        var time = new AtomicReference<>(Instant.ofEpochSecond(159));
        Clock clock = new Clock() {
            public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            public Clock withZone(java.time.ZoneId zone) { return this; }
            public Instant instant() { return time.get(); }
        };
        var calls = new AtomicInteger();
        var proof = new SubscriptionAccessAuthorizer.Proof("sub", "payer", 0, "unused");
        var resolver = new CachingEntitlementResolver((p, route, request) -> {
            calls.incrementAndGet();
            return new SubscriptionAccessAuthorizer.Entitlement(true, "payer", "sub", null, null, null,
                    1L, time.get().getEpochSecond() < 160 ? 1L : 2L,
                    0, Instant.ofEpochSecond(100), Instant.ofEpochSecond(100), 60L);
        }, Duration.ofSeconds(30), clock);
        assertThat(resolver.resolve(proof, null, null).elapsedPeriods()).isEqualTo(1);
        time.set(Instant.ofEpochSecond(160));
        assertThat(resolver.resolve(proof, null, null).elapsedPeriods()).isEqualTo(2);
        assertThat(calls).hasValue(2);
        var legacy = new CachingEntitlementResolver((p, route, request) -> {
            calls.incrementAndGet(); return new SubscriptionAccessAuthorizer.Entitlement(true, "payer", "sub", null, null, null, 1L, 1L);
        }, Duration.ofSeconds(30), clock);
        legacy.resolve(proof, null, null); legacy.resolve(proof, null, null);
        assertThat(calls).hasValue(4);
    }

    @Test
    void freshAuthoritativeUnpaidPeriodIsNotLoweredByASlowerSellerClock() {
        for (var ttl : java.util.List.of(Duration.ZERO, Duration.ofSeconds(30))) {
            var fresh = new SubscriptionAccessAuthorizer.Entitlement(true, "payer", "sub", null, null, null,
                    1L, 2L, 0, Instant.ofEpochSecond(100), Instant.ofEpochSecond(100), 60L);
            var resolver = new CachingEntitlementResolver((proof, route, request) -> fresh, ttl,
                    Clock.fixed(Instant.ofEpochSecond(159), ZoneOffset.UTC));
            var result = resolver.resolve(new SubscriptionAccessAuthorizer.Proof("sub", "payer", 0, "unused"), null, null);
            assertThat(result).isSameAs(fresh);
            assertThat(result.elapsedPeriods()).isEqualTo(2);
            assertThat(SubscriptionAccessAuthorizer.paidForCurrentPeriod(result)).isFalse();
        }
    }

    @Test
    void freshAuthoritativePaidWindowIsNotDeniedByAFasterSellerClock() {
        var fresh = new SubscriptionAccessAuthorizer.Entitlement(false, "payer", "sub", null, null, null,
                1L, 1L, 0, Instant.ofEpochSecond(100), Instant.ofEpochSecond(100), 60L);
        var resolver = new CachingEntitlementResolver((proof, route, request) -> fresh, Duration.ofSeconds(30),
                Clock.fixed(Instant.ofEpochSecond(160), ZoneOffset.UTC));
        var result = resolver.resolve(new SubscriptionAccessAuthorizer.Proof("sub", "payer", 0, "unused"), null, null);
        assertThat(result).isSameAs(fresh);
        assertThat(SubscriptionAccessAuthorizer.paidForCurrentPeriod(result)).isTrue();
    }
}
