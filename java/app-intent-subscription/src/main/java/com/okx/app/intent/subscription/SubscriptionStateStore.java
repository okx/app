package com.okx.app.intent.subscription;

import com.okx.app.protocol.intent.SubscriptionIntent;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.UnaryOperator;

/** Durable-store SPI for seller-side subscription scheduling and reconciliation. */
public interface SubscriptionStateStore {
    Optional<State> find(String offerId);
    State update(String offerId, UnaryOperator<State> update);
    List<State> list();

    record State(
            String offerId,
            String planId,
            SubscriptionIntent.PeriodMode periodMode,
            Instant startAt,
            Instant billingAnchor,
            Instant nextChargeAt,
            int periodsCharged,
            int maxPeriods,
            long periodSec,
            PendingChange pendingChange,
            Status status,
            String subId,
            String payer,
            int lastChargedPeriod,
            int elapsedPeriods,
            Instant updatedAt,
            String changedToSubId) {
        /** Source-compatible constructor for stores created before authoritative reconciliation. */
        public State(String offerId, String planId, SubscriptionIntent.PeriodMode periodMode,
                     Instant startAt, Instant billingAnchor, Instant nextChargeAt,
                     int periodsCharged, int maxPeriods, long periodSec,
                     PendingChange pendingChange, Status status) {
            this(offerId, planId, periodMode, startAt, billingAnchor, nextChargeAt,
                    periodsCharged, maxPeriods, periodSec, pendingChange, status,
                    null, null, periodsCharged, Math.max(1, periodsCharged),
                    Instant.now(), null);
        }

        public enum Status { active, completed, cancelled, reconciling }
        public record PendingChange(String planId, SubscriptionIntent.PeriodMode periodMode,
                                    int maxPeriods, long periodSec) {}
    }
}
