package com.okx.app.core;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import static org.assertj.core.api.Assertions.assertThat;

class SubscriptionPeriodMathTest {
    @Test void fixedPeriodsAreUncappedAndBoundariesAreExact() {
        var start = Instant.ofEpochSecond(100);
        assertThat(SubscriptionPeriodMath.elapsed(0, start, start, 60, Instant.ofEpochSecond(99))).isZero();
        assertThat(SubscriptionPeriodMath.elapsed(0, start, start, 60, Instant.ofEpochSecond(159))).isEqualTo(1);
        assertThat(SubscriptionPeriodMath.elapsed(0, start, start, 60, Instant.ofEpochSecond(160))).isEqualTo(2);
        assertThat(SubscriptionPeriodMath.next(0, start, start, 60, 3)).isEqualTo(Instant.ofEpochSecond(280));
    }
    @Test void calendarMonthUsesTheOriginalAnchorAcrossLeapYearAndMonthEnd() {
        var anchor = Instant.parse("2028-01-31T10:00:00Z");
        var february = Instant.parse("2028-02-29T10:00:00Z");
        assertThat(SubscriptionPeriodMath.elapsed(1, anchor, anchor, 0, february.minusSeconds(1))).isEqualTo(1);
        assertThat(SubscriptionPeriodMath.elapsed(1, anchor, anchor, 0, february)).isEqualTo(2);
        assertThat(SubscriptionPeriodMath.next(1, anchor, anchor, 0, 2)).isEqualTo(Instant.parse("2028-03-31T10:00:00Z"));
    }
}
