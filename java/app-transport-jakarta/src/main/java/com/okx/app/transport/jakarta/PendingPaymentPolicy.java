package com.okx.app.transport.jakarta;

import java.time.Duration;
import java.util.Objects;

/** Bounded, read-only recovery policy for an APP/1 mutation that initially returns pending. */
public record PendingPaymentPolicy(boolean enabled, Duration interval, int maxAttempts) {
    public PendingPaymentPolicy {
        Objects.requireNonNull(interval, "interval");
        if (interval.isNegative()) throw new IllegalArgumentException("interval must not be negative");
        if (maxAttempts < 0 || (enabled && maxAttempts == 0)) {
            throw new IllegalArgumentException("enabled polling requires at least one attempt");
        }
    }

    public static PendingPaymentPolicy disabled() {
        return new PendingPaymentPolicy(false, Duration.ZERO, 0);
    }

    public static PendingPaymentPolicy polling(Duration interval, int maxAttempts) {
        return new PendingPaymentPolicy(true, interval, maxAttempts);
    }
}
