package com.okx.app.intent.subscription;

import com.okx.app.protocol.PaymentReceipt;
import com.okx.app.protocol.intent.SubscriptionIntent;
import com.okx.app.core.SubscriptionPeriodMath;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Seller-side due scan. State advances only on terminal {@code success}; pending/timeout fail closed. */
public final class SubscriptionScheduler {
    private final SubscriptionStateStore store;
    private final ChargeClient charger;
    private final ReconciliationSource reconciliation;
    private final Clock clock;

    public SubscriptionScheduler(SubscriptionStateStore store, ChargeClient charger) {
        this(store, charger, null, Clock.systemUTC());
    }

    public SubscriptionScheduler(SubscriptionStateStore store, ChargeClient charger, Clock clock) {
        this(store, charger, null, clock);
    }

    public SubscriptionScheduler(SubscriptionStateStore store, ChargeClient charger,
                                 ReconciliationSource reconciliation, Clock clock) {
        this.store = Objects.requireNonNull(store, "store");
        this.charger = Objects.requireNonNull(charger, "charger");
        this.reconciliation = reconciliation;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Track an accepted creation, not proof that any period was paid. Until a
     * trusted snapshot is available the schedule is unknown and cannot be due.
     * Configure a reconciliation source, call reconcile, or register a Snapshot.
     */
    public SubscriptionStateStore.State register(String offerId, SubscriptionIntent intent,
                                                  Instant billingAnchor) {
        Objects.requireNonNull(offerId, "offerId");
        Objects.requireNonNull(intent, "intent");
        if (intent.initialCharge() != null && intent.initialCharge().periodCount() > intent.maxPeriods()) {
            throw new IllegalArgumentException("initial periods exceed maxPeriods");
        }
        Instant start = Instant.EPOCH.equals(intent.startAt()) ? clock.instant() : intent.startAt();
        Instant anchor = billingAnchor == null ? start : billingAnchor;
        store.update(offerId, current -> current != null ? current
                : new SubscriptionStateStore.State(offerId, intent.plan().planId(),
                intent.periodMode(), start, anchor, Instant.MAX, 0, intent.maxPeriods(),
                intent.periodSec(), null, SubscriptionStateStore.State.Status.reconciling,
                null, null, 0, 0, clock.instant(), null));
        reconcileOffer(offerId);
        return store.find(offerId).orElseThrow();
    }

    /** Register actual post-create status, never a snapshot inferred from quote/amount. */
    public SubscriptionStateStore.State register(Snapshot snapshot) {
        apply(snapshot);
        return store.find(snapshot.offerId()).orElseThrow();
    }

    public SubscriptionStateStore.State change(String offerId, SubscriptionIntent replacement,
                                                boolean immediate) {
        return store.update(offerId, current -> {
            if (current == null) throw new IllegalArgumentException("subscription offer not registered");
            if (immediate) {
                return new SubscriptionStateStore.State(current.offerId(), replacement.plan().planId(),
                        replacement.periodMode(), current.startAt(), current.billingAnchor(),
                        current.nextChargeAt(), current.periodsCharged(), replacement.maxPeriods(),
                        replacement.periodSec(), null, current.status(), current.subId(),
                        current.payer(), current.lastChargedPeriod(), current.elapsedPeriods(),
                        clock.instant(), current.changedToSubId());
            }
            return new SubscriptionStateStore.State(current.offerId(), current.planId(),
                    current.periodMode(), current.startAt(), current.billingAnchor(),
                    current.nextChargeAt(), current.periodsCharged(), current.maxPeriods(),
                    current.periodSec(), new SubscriptionStateStore.State.PendingChange(
                    replacement.plan().planId(), replacement.periodMode(), replacement.maxPeriods(),
                    replacement.periodSec()), current.status(), current.subId(), current.payer(),
                    current.lastChargedPeriod(), current.elapsedPeriods(), clock.instant(),
                    current.changedToSubId());
        });
    }

    /** Apply a period-end change only after authoritative status says it was activated. */
    public SubscriptionStateStore.State activatePendingChange(String offerId) {
        return store.update(offerId, current -> {
            if (current == null || current.pendingChange() == null) {
                throw new IllegalArgumentException("subscription has no pending change");
            }
            var pending = current.pendingChange();
            return new SubscriptionStateStore.State(current.offerId(), pending.planId(),
                    pending.periodMode(), current.startAt(), current.billingAnchor(),
                    current.nextChargeAt(), current.periodsCharged(), pending.maxPeriods(),
                    pending.periodSec(), null, current.status(), current.subId(), current.payer(),
                    current.lastChargedPeriod(), current.elapsedPeriods(), clock.instant(),
                    current.changedToSubId());
        });
    }

    public List<String> due() { return due(clock.instant()); }

    public List<String> due(Instant now) {
        return store.list().stream()
                .filter(state -> state.status() == SubscriptionStateStore.State.Status.active)
                .filter(state -> !state.nextChargeAt().isAfter(now))
                .filter(state -> state.periodsCharged() < state.maxPeriods())
                .map(SubscriptionStateStore.State::offerId)
                .toList();
    }

    public List<ChargeOutcome> runDue(Instant now) {
        List<ChargeOutcome> outcomes = new ArrayList<>();
        for (String offerId : due(now)) {
            int previousPeriod = store.find(offerId).map(SubscriptionStateStore.State::lastChargedPeriod)
                    .orElse(0);
            try {
                var before = store.find(offerId).orElseThrow();
                PeriodChargeResult result = charger instanceof PeriodChargeClient periodClient
                        ? periodClient.chargePeriod(offerId, true) : new PeriodChargeResult(charger.charge(offerId, true), null, false, null);
                PaymentReceipt receipt = result.receipt();
                if (!offerId.equals(receipt.offerId())) throw new IllegalArgumentException("charge returned another offer");
                if (receipt.status() == PaymentReceipt.Status.success) {
                    boolean synced = reconcileOffer(offerId);
                    int authoritativePeriod = store.find(offerId)
                            .map(SubscriptionStateStore.State::lastChargedPeriod)
                            .orElse(previousPeriod);
                    var after = store.find(offerId).orElseThrow();
                    if ((!synced || authoritativePeriod <= previousPeriod) && result.period() != null
                            && result.period() > previousPeriod && result.period() <= before.maxPeriods()
                            && Objects.equals(before.subId(), after.subId())
                            && !result.planChangeTriggered() && result.newSubId() == null) {
                        advance(offerId, result.period());
                    }
                    failClosedIfStillAmbiguous(offerId, previousPeriod, now);
                } else if (receipt.status() != PaymentReceipt.Status.success) {
                    reconcileOffer(offerId);
                    failClosedIfStillAmbiguous(offerId, previousPeriod, now);
                }
                outcomes.add(new ChargeOutcome(offerId, receipt, null));
            } catch (Exception error) {
                // period_not_due / charge_in_flight / all_periods_charged and
                // ambiguous transport failures self-heal from authoritative state.
                reconcileOffer(offerId);
                failClosedIfStillAmbiguous(offerId, previousPeriod, now);
                outcomes.add(new ChargeOutcome(offerId, null, error));
            }
        }
        return List.copyOf(outcomes);
    }

    public void markCancelled(String offerId) {
        store.update(offerId, current -> {
            if (current == null) throw new IllegalArgumentException("subscription offer not registered");
            return copy(current, current.periodsCharged(), current.nextChargeAt(),
                    SubscriptionStateStore.State.Status.cancelled, clock.instant());
        });
    }

    /** Rehydrate all buyer subscriptions after a process restart. */
    public int reconcile(String buyer, int pageSize) throws Exception {
        if (reconciliation == null) {
            throw new IllegalStateException("authoritative subscription source is not configured");
        }
        if (buyer == null || buyer.isBlank()) throw new IllegalArgumentException("buyer is required");
        if (pageSize < 1 || pageSize > 100) {
            throw new IllegalArgumentException("pageSize must be between 1 and 100");
        }
        int reconciled = 0;
        for (int offset = 0, page = 0; page < 100; page++, offset += pageSize) {
            List<Snapshot> snapshots = reconciliation.list(buyer, pageSize, offset);
            for (Snapshot snapshot : snapshots) {
                apply(snapshot);
                reconciled++;
            }
            if (snapshots.size() < pageSize) break;
        }
        return reconciled;
    }

    private void advance(String offerId, int confirmedPeriod) {
        store.update(offerId, current -> {
            if (current == null) throw new IllegalArgumentException("subscription offer not registered");
            int periods = Math.max(current.lastChargedPeriod(), confirmedPeriod);
            return copy(current, periods,
                    SubscriptionPeriodMath.next(current.periodMode() == SubscriptionIntent.PeriodMode.calendar_month ? 1 : 0,
                            current.startAt(), current.billingAnchor(), current.periodSec(), periods),
                    periods >= current.maxPeriods() ? SubscriptionStateStore.State.Status.completed
                            : SubscriptionStateStore.State.Status.active, clock.instant());
        });
    }

    private static SubscriptionStateStore.State copy(SubscriptionStateStore.State state, int periods,
                                                     Instant next, SubscriptionStateStore.State.Status status,
                                                     Instant updatedAt) {
        return new SubscriptionStateStore.State(state.offerId(), state.planId(), state.periodMode(),
                state.startAt(), state.billingAnchor(), next, periods, state.maxPeriods(),
                state.periodSec(), state.pendingChange(), status, state.subId(), state.payer(),
                periods, Math.max(state.elapsedPeriods(), periods), updatedAt,
                state.changedToSubId());
    }

    private boolean reconcileOffer(String offerId) {
        if (reconciliation == null) return false;
        try {
            Snapshot snapshot = reconciliation.offer(offerId);
            if (snapshot == null || !offerId.equals(snapshot.offerId())) return false;
            apply(snapshot);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private void failClosedIfStillAmbiguous(String offerId, int previousPeriod, Instant attemptedAt) {
        store.update(offerId, current -> {
            if (current == null) throw new IllegalArgumentException("subscription offer not registered");
            if (current.status() == SubscriptionStateStore.State.Status.active
                    && current.lastChargedPeriod() <= previousPeriod
                    && !current.nextChargeAt().isAfter(attemptedAt)) {
                return copy(current, current.periodsCharged(), current.nextChargeAt(),
                        SubscriptionStateStore.State.Status.reconciling, clock.instant());
            }
            return current;
        });
    }

    private void apply(Snapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        store.update(snapshot.offerId(), current -> {
            boolean sameSub = current != null && current.subId() != null && current.subId().equalsIgnoreCase(snapshot.subId());
            if (current != null && current.subId() != null && !sameSub
                    && (current.changedToSubId() == null || !current.changedToSubId().equalsIgnoreCase(snapshot.subId()))) return current;
            int paid = sameSub ? Math.max(current.lastChargedPeriod(), snapshot.lastChargedPeriod()) : snapshot.lastChargedPeriod();
            SubscriptionStateStore.State.PendingChange pending = current != null
                    && current.planId().equalsIgnoreCase(snapshot.planId())
                    ? current.pendingChange() : null;
            SubscriptionStateStore.State.Status status = snapshot.serviceEnded()
                    || paid >= snapshot.maxPeriods()
                    ? SubscriptionStateStore.State.Status.completed
                    : snapshot.active() ? SubscriptionStateStore.State.Status.active
                    : SubscriptionStateStore.State.Status.cancelled;
            if (status == SubscriptionStateStore.State.Status.active && snapshot.nextChargeAt() == null) {
                status = SubscriptionStateStore.State.Status.reconciling;
            }
            Instant nextChargeAt = snapshot.nextChargeAt() == null
                    ? Instant.MAX : snapshot.nextChargeAt();
            if (sameSub && (snapshot.lastChargedPeriod() < current.lastChargedPeriod()
                    || (!Instant.MAX.equals(current.nextChargeAt()) && current.nextChargeAt().isAfter(nextChargeAt)))) {
                nextChargeAt = current.nextChargeAt();
            }
            if (sameSub && (current.status() == SubscriptionStateStore.State.Status.cancelled
                    || current.status() == SubscriptionStateStore.State.Status.completed)) status = current.status();
            return new SubscriptionStateStore.State(snapshot.offerId(), snapshot.planId(),
                    snapshot.periodMode(), snapshot.startAt(), snapshot.billingAnchor(),
                    nextChargeAt, paid, snapshot.maxPeriods(),
                    snapshot.periodSec(), pending, status, snapshot.subId(), snapshot.payer(),
                    paid, sameSub ? Math.max(current.elapsedPeriods(), snapshot.elapsedPeriods()) : snapshot.elapsedPeriods(), clock.instant(),
                    snapshot.changedToSubId());
        });
    }

    @FunctionalInterface
    public interface ChargeClient {
        PaymentReceipt charge(String offerId, boolean syncSettle) throws Exception;
    }

    /** Adapter for the real APP charge receipt.period; legacy ChargeClient remains source compatible. */
    @FunctionalInterface
    public interface PeriodChargeClient extends ChargeClient {
        PeriodChargeResult chargePeriod(String offerId, boolean syncSettle) throws Exception;
        @Override default PaymentReceipt charge(String offerId, boolean syncSettle) throws Exception {
            return chargePeriod(offerId, syncSettle).receipt();
        }
    }

    public record PeriodChargeResult(PaymentReceipt receipt, Integer period, boolean planChangeTriggered, String newSubId) {}

    public interface ReconciliationSource {
        Snapshot offer(String offerId) throws Exception;
        List<Snapshot> list(String buyer, int limit, int offset) throws Exception;
    }

    /** Complete authority row used for both store rehydration and post-charge self-healing. */
    public record Snapshot(
            String offerId,
            String subId,
            String payer,
            String planId,
            SubscriptionIntent.PeriodMode periodMode,
            Instant startAt,
            Instant billingAnchor,
            Instant nextChargeAt,
            int lastChargedPeriod,
            int maxPeriods,
            int elapsedPeriods,
            long periodSec,
            boolean active,
            boolean serviceEnded,
            String changedToSubId) {
        public Snapshot {
            Objects.requireNonNull(offerId, "offerId");
            if (subId == null || subId.isBlank()) throw new IllegalArgumentException("subId is required");
            Objects.requireNonNull(planId, "planId");
            Objects.requireNonNull(periodMode, "periodMode");
            Objects.requireNonNull(startAt, "startAt");
            Objects.requireNonNull(billingAnchor, "billingAnchor");
            if (lastChargedPeriod < 0 || maxPeriods < 1 || lastChargedPeriod > maxPeriods
                    || elapsedPeriods < 0) throw new IllegalArgumentException("invalid subscription progress");
        }
    }

    public record ChargeOutcome(String offerId, PaymentReceipt receipt, Exception error) {}
}
