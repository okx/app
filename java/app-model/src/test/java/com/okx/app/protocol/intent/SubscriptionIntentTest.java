package com.okx.app.protocol.intent;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SubscriptionIntentTest {
    @Test
    void calendarMonthRequiresZeroPeriodSec() {
        SubscriptionIntent intent = intent(SubscriptionIntent.PeriodMode.calendar_month, 0);
        assertThat(intent.periodMode()).isEqualTo(SubscriptionIntent.PeriodMode.calendar_month);
        assertThat(intent.periodSec()).isZero();
    }

    @Test
    void calendarMonthRejectsNonZeroPeriodSec() {
        assertThatThrownBy(() -> intent(SubscriptionIntent.PeriodMode.calendar_month, 300))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("periodSec must be 0");
    }

    @Test
    void fixedSecondsRejectsZeroPeriodSec() {
        assertThatThrownBy(() -> intent(SubscriptionIntent.PeriodMode.fixed_seconds, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("periodSec must be positive");
    }

    @Test
    void fixedSecondsAcceptsPositivePeriodSec() {
        SubscriptionIntent intent = intent(SubscriptionIntent.PeriodMode.fixed_seconds, 300);
        assertThat(intent.periodSec()).isEqualTo(300);
    }

    @Test
    void periodModeIsRequired() {
        assertThatThrownBy(() -> new SubscriptionIntent("1", SubscriptionIntent.AmountMode.fixed,
                300, null, 12, Instant.EPOCH, "0x" + "9".repeat(40), null, null,
                SubscriptionIntent.RefundPolicy.no_prorate, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("intent.periodMode");
    }

    @Test
    void maxPeriodsMustBePositive() {
        assertThatThrownBy(() -> new SubscriptionIntent("1", SubscriptionIntent.AmountMode.fixed,
                300, SubscriptionIntent.PeriodMode.fixed_seconds, 0, Instant.EPOCH,
                "0x" + "9".repeat(40),
                new SubscriptionIntent.Plan("0x" + "64".repeat(32), "Demo", null, 1, List.of()),
                null, SubscriptionIntent.RefundPolicy.no_prorate, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxPeriods must be positive");
    }

    @Test
    void planAndTierAreRequired() {
        assertThatThrownBy(() -> new SubscriptionIntent("1", SubscriptionIntent.AmountMode.fixed,
                300, SubscriptionIntent.PeriodMode.fixed_seconds, 1, Instant.EPOCH,
                "0x" + "9".repeat(40), null, null,
                SubscriptionIntent.RefundPolicy.no_prorate, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("intent.plan");
        assertThatThrownBy(() -> new SubscriptionIntent.Plan(
                "0x" + "64".repeat(32), "Demo", null, null, List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("plan.tier");
    }

    private static SubscriptionIntent intent(SubscriptionIntent.PeriodMode periodMode, long periodSec) {
        return new SubscriptionIntent("1", SubscriptionIntent.AmountMode.fixed, periodSec,
                periodMode, 12, Instant.EPOCH, "0x" + "9".repeat(40),
                new SubscriptionIntent.Plan("0x" + "64".repeat(32), "Demo Basic", null, 1, List.of()),
                new SubscriptionIntent.InitialCharge(1, "1", true),
                SubscriptionIntent.RefundPolicy.no_prorate, null);
    }
}
