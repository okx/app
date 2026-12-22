package com.okx.app.intent.subscription;

import com.okx.app.protocol.PaymentReceipt;
import com.okx.app.protocol.intent.SubscriptionIntent;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class SubscriptionSchedulerTest {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    @Test
    void onlyTerminalSuccessAdvancesTheSchedule() {
        InMemorySubscriptionStateStore store = new InMemorySubscriptionStateStore();
        SubscriptionScheduler timeoutScheduler = new SubscriptionScheduler(store,
                (offerId, sync) -> receipt(offerId, PaymentReceipt.Status.timeout),
                Clock.fixed(NOW, ZoneOffset.UTC));
        timeoutScheduler.register(paidFirstSnapshot());

        timeoutScheduler.runDue(NOW.plusSeconds(300));
        assertThat(store.find("offer-1").orElseThrow().periodsCharged()).isEqualTo(1);
        assertThat(store.find("offer-1").orElseThrow().status())
                .isEqualTo(SubscriptionStateStore.State.Status.reconciling);
        assertThat(timeoutScheduler.runDue(NOW.plusSeconds(300))).isEmpty();

        InMemorySubscriptionStateStore successStore = new InMemorySubscriptionStateStore();
        SubscriptionScheduler successScheduler = new SubscriptionScheduler(successStore,
                (SubscriptionScheduler.PeriodChargeClient) (offerId, sync) -> new SubscriptionScheduler.PeriodChargeResult(
                        receipt(offerId, PaymentReceipt.Status.success), 2, false, null),
                Clock.fixed(NOW, ZoneOffset.UTC));
        successScheduler.register(paidFirstSnapshot());
        successScheduler.runDue(NOW.plusSeconds(300));
        assertThat(successStore.find("offer-1").orElseThrow().periodsCharged()).isEqualTo(2);
    }

    @Test
    void genericSuccessWithoutPeriodCannotInventAPaidPeriod() {
        var store = new InMemorySubscriptionStateStore();
        var scheduler = new SubscriptionScheduler(store, (id, sync) -> receipt(id, PaymentReceipt.Status.success),
                Clock.fixed(NOW, ZoneOffset.UTC));
        scheduler.register(paidFirstSnapshot());
        scheduler.runDue(NOW.plusSeconds(300));
        assertThat(store.find("offer-1").orElseThrow().lastChargedPeriod()).isEqualTo(1);
        assertThat(store.find("offer-1").orElseThrow().status()).isEqualTo(SubscriptionStateStore.State.Status.reconciling);
        assertThat(scheduler.runDue(NOW.plusSeconds(300))).isEmpty();
    }

    @Test
    void confirmedPeriodMaySkipUnpaidPeriodsAndNeverRegressesOnStaleAuthority() throws Exception {
        var store = new InMemorySubscriptionStateStore();
        var scheduler = new SubscriptionScheduler(store,
                (SubscriptionScheduler.PeriodChargeClient) (id, sync) -> new SubscriptionScheduler.PeriodChargeResult(
                        receipt(id, PaymentReceipt.Status.success), 3, false, null), Clock.fixed(NOW, ZoneOffset.UTC));
        scheduler.register(paidFirstSnapshot());
        scheduler.runDue(NOW.plusSeconds(600));
        assertThat(store.find("offer-1").orElseThrow().lastChargedPeriod()).isEqualTo(3);
        assertThat(store.find("offer-1").orElseThrow().nextChargeAt()).isEqualTo(NOW.plusSeconds(900));
    }

    @Test
    void restartRehydrationAndAmbiguousChargeFailureUseAuthoritativeState() throws Exception {
        InMemorySubscriptionStateStore store = new InMemorySubscriptionStateStore();
        AtomicReference<SubscriptionScheduler.Snapshot> authoritative =
                new AtomicReference<>(snapshot(1, NOW.plusSeconds(60)));
        SubscriptionScheduler.ReconciliationSource source = new SubscriptionScheduler.ReconciliationSource() {
            @Override
            public SubscriptionScheduler.Snapshot offer(String offerId) {
                return authoritative.get();
            }

            @Override
            public List<SubscriptionScheduler.Snapshot> list(String buyer, int limit, int offset) {
                return offset == 0 ? List.of(authoritative.get()) : List.of();
            }
        };
        AtomicInteger chargeCalls = new AtomicInteger();
        SubscriptionScheduler scheduler = new SubscriptionScheduler(store, (offerId, sync) -> {
            chargeCalls.incrementAndGet();
            authoritative.set(snapshot(2, NOW.plusSeconds(120)));
            throw new java.io.IOException("period_not_due");
        }, source, Clock.fixed(NOW, ZoneOffset.UTC));

        assertThat(scheduler.reconcile("0x" + "11".repeat(20), 20)).isEqualTo(1);
        assertThat(scheduler.due(NOW.plusSeconds(59))).isEmpty();
        assertThat(scheduler.due(NOW.plusSeconds(60))).containsExactly("offer-1");

        List<SubscriptionScheduler.ChargeOutcome> outcomes =
                scheduler.runDue(NOW.plusSeconds(60));
        assertThat(outcomes).hasSize(1);
        assertThat(outcomes.get(0).error()).hasMessage("period_not_due");
        assertThat(chargeCalls).hasValue(1);
        assertThat(store.find("offer-1").orElseThrow().lastChargedPeriod()).isEqualTo(2);
        assertThat(scheduler.due(NOW.plusSeconds(119))).isEmpty();
        assertThat(scheduler.due(NOW.plusSeconds(120))).containsExactly("offer-1");
    }

    private static SubscriptionIntent intent() {
        return new SubscriptionIntent("1", SubscriptionIntent.AmountMode.fixed, 300,
                SubscriptionIntent.PeriodMode.fixed_seconds, 3, Instant.EPOCH,
                "0x" + "9".repeat(40),
                new SubscriptionIntent.Plan("0x" + "64".repeat(32), "Demo", null, 1, List.of()),
                null, SubscriptionIntent.RefundPolicy.no_prorate, null);
    }

    private static SubscriptionScheduler.Snapshot paidFirstSnapshot() {
        return new SubscriptionScheduler.Snapshot("offer-1", "0x" + "22".repeat(32),
                "0x" + "11".repeat(20), "0x" + "64".repeat(32),
                SubscriptionIntent.PeriodMode.fixed_seconds, NOW, NOW, NOW.plusSeconds(300),
                1, 3, 1, 300, true, false, null);
    }

    private static PaymentReceipt receipt(String offerId, PaymentReceipt.Status status) {
        return new PaymentReceipt(null, offerId, status, "1", null, null, null, null, NOW);
    }

    private static SubscriptionScheduler.Snapshot snapshot(int lastChargedPeriod, Instant next) {
        return new SubscriptionScheduler.Snapshot("offer-1", "0x" + "22".repeat(32),
                "0x" + "11".repeat(20), "0x" + "64".repeat(32),
                SubscriptionIntent.PeriodMode.fixed_seconds, NOW, NOW, next,
                lastChargedPeriod, 3, lastChargedPeriod + 1, 60,
                true, false, null);
    }
}
