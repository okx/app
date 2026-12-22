package com.okx.app.core;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;

/** Uncapped period math shared by entitlement caching and scheduling. */
public final class SubscriptionPeriodMath {
    private SubscriptionPeriodMath() {}

    public static long elapsed(int mode, Instant start, Instant anchor, long periodSec, Instant now) {
        if (now.isBefore(start)) return 0;
        if (mode == 1) return months(anchor, now) - months(anchor, start) + 1;
        if (periodSec <= 0) throw new IllegalArgumentException("fixed period must be positive");
        return (now.getEpochSecond() - start.getEpochSecond()) / periodSec + 1;
    }

    public static Instant next(int mode, Instant start, Instant anchor, long periodSec, long paidPeriod) {
        if (mode == 1) return anchor.atZone(ZoneOffset.UTC).plusMonths(months(anchor, start) + paidPeriod).toInstant();
        return start.plusSeconds(Math.multiplyExact(periodSec, paidPeriod));
    }

    private static long months(Instant anchor, Instant time) {
        if (!time.isAfter(anchor)) return 0;
        var base = anchor.atZone(ZoneOffset.UTC);
        long count = ChronoUnit.MONTHS.between(YearMonth.from(base), YearMonth.from(time.atZone(ZoneOffset.UTC)));
        if (base.plusMonths(count).toInstant().isAfter(time)) count--;
        return Math.max(0, count);
    }
}
