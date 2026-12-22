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

class SubscriptionInitialProgressTest {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant START = NOW.plusSeconds(3600);
    private static final String SUB = "0x" + "22".repeat(32);
    private static final String BUYER = "0x" + "11".repeat(20);
    private static final String PLAN = "0x" + "64".repeat(32);

    @Test void quoteOnlyRegistrationNeverInventsPaymentEvenWithInitialCharge() {
        for (var initial : new SubscriptionIntent.InitialCharge[] {
                null, new SubscriptionIntent.InitialCharge(2, "1", true) }) {
            var store = new InMemorySubscriptionStateStore();
            var calls = new AtomicInteger();
            var scheduler = new SubscriptionScheduler(store, (id, sync) -> {
                calls.incrementAndGet();
                throw new AssertionError("unknown progress must not be charged");
            }, Clock.fixed(NOW, ZoneOffset.UTC));
            var state = scheduler.register("offer-1", intent(initial), null);
            assertThat(state.status()).isEqualTo(SubscriptionStateStore.State.Status.reconciling);
            assertThat(state.lastChargedPeriod()).isZero(); // placeholder, subId is still unknown
            assertThat(state.subId()).isNull();
            assertThat(state.nextChargeAt()).isEqualTo(Instant.MAX);
            assertThat(scheduler.runDue(START.plusSeconds(3600))).isEmpty();
            assertThat(calls).hasValue(0);
        }
    }

    @Test void futureStartKnownZeroIsDueAtStartNotOnePeriodLater() {
        var store = new InMemorySubscriptionStateStore();
        var source = source(new AtomicReference<>(snapshot(0, START)));
        var scheduler = new SubscriptionScheduler(store, (id, sync) -> {
            throw new AssertionError("this test is read-only");
        }, source, Clock.fixed(NOW, ZoneOffset.UTC));
        var state = scheduler.register("offer-1", intent(null), null);
        assertThat(state.subId()).isEqualTo(SUB);
        assertThat(state.lastChargedPeriod()).isZero(); // known unpaid, not unknown
        assertThat(state.status()).isEqualTo(SubscriptionStateStore.State.Status.active);
        assertThat(state.nextChargeAt()).isEqualTo(START);
        assertThat(scheduler.due(START.minusSeconds(1))).isEmpty();
        assertThat(scheduler.due(START)).containsExactly("offer-1");
    }

    @Test void failedInitialReadCanRecoverWithoutRecreatingOrGuessing() throws Exception {
        var store = new InMemorySubscriptionStateStore();
        var actual = new AtomicReference<SubscriptionScheduler.Snapshot>();
        var scheduler = new SubscriptionScheduler(store, (id, sync) -> {
            throw new AssertionError("recovery must not mutate");
        }, source(actual), Clock.fixed(NOW, ZoneOffset.UTC));
        assertThat(scheduler.register("offer-1", intent(null), null).status())
                .isEqualTo(SubscriptionStateStore.State.Status.reconciling);
        actual.set(snapshot(0, START));
        scheduler.reconcile(BUYER, 20);
        assertThat(scheduler.due(START)).containsExactly("offer-1");
        actual.set(snapshot(1, START.plusSeconds(300)));
        scheduler.reconcile(BUYER, 20);
        assertThat(store.find("offer-1").orElseThrow().lastChargedPeriod()).isEqualTo(1);
        actual.set(snapshot(0, START));
        scheduler.reconcile(BUYER, 20);
        assertThat(store.find("offer-1").orElseThrow().lastChargedPeriod()).isEqualTo(1);
        assertThat(store.find("offer-1").orElseThrow().nextChargeAt()).isEqualTo(START.plusSeconds(300));
        scheduler.register("offer-1", intent(null), null);
        assertThat(scheduler.due(START)).isEmpty();
    }

    @Test void trustedPrepaymentUsesActualPeriodCountNotAmountOrQuote() {
        var scheduler = new SubscriptionScheduler(new InMemorySubscriptionStateStore(),
                (id, sync) -> { throw new AssertionError("no charge expected"); });
        var state = scheduler.register(snapshot(2, START.plusSeconds(600)));
        assertThat(state.lastChargedPeriod()).isEqualTo(2);
        assertThat(state.nextChargeAt()).isEqualTo(START.plusSeconds(600));
        assertThat(scheduler.due(START.plusSeconds(599))).isEmpty();
    }

    @Test void partialSnapshotCannotActivateUntilItsNextChargeTimeIsKnown() {
        var scheduler = new SubscriptionScheduler(new InMemorySubscriptionStateStore(),
                (id, sync) -> { throw new AssertionError("no charge expected"); });
        assertThat(scheduler.register(snapshot(0, null)).status())
                .isEqualTo(SubscriptionStateStore.State.Status.reconciling);
        assertThat(scheduler.register(snapshot(0, START)).nextChargeAt()).isEqualTo(START);
        assertThat(scheduler.due(START)).containsExactly("offer-1");
    }

    @Test void knownZeroFirstChargeAdvancesOnlyOnConfirmedPeriodOne() {
        var store = new InMemorySubscriptionStateStore();
        var calls = new AtomicInteger();
        var scheduler = new SubscriptionScheduler(store,
                (SubscriptionScheduler.PeriodChargeClient) (id, sync) -> {
                    calls.incrementAndGet();
                    return new SubscriptionScheduler.PeriodChargeResult(new PaymentReceipt(null, id,
                            PaymentReceipt.Status.success, "1", null, null, null, null, NOW), 1, false, null);
                }, Clock.fixed(NOW, ZoneOffset.UTC));
        scheduler.register(snapshot(0, START));
        scheduler.runDue(START);
        assertThat(store.find("offer-1").orElseThrow().lastChargedPeriod()).isEqualTo(1);
        assertThat(store.find("offer-1").orElseThrow().nextChargeAt()).isEqualTo(START.plusSeconds(300));
        assertThat(scheduler.runDue(START)).isEmpty();
        assertThat(calls).hasValue(1);
    }

    @Test void calendarFutureStartAlsoStartsUnpaidAndPreservesAuthorityTiming() {
        var start = Instant.parse("2026-01-31T00:00:00Z");
        var scheduler = new SubscriptionScheduler(new InMemorySubscriptionStateStore(),
                (id, sync) -> { throw new AssertionError("no charge expected"); });
        scheduler.register(new SubscriptionScheduler.Snapshot("offer-1", SUB, BUYER, PLAN,
                SubscriptionIntent.PeriodMode.calendar_month, start, start, start,
                0, 3, 0, 0, true, false, null));
        assertThat(scheduler.due(start)).containsExactly("offer-1");
        var next = Instant.parse("2026-02-28T00:00:00Z");
        var state = scheduler.register(new SubscriptionScheduler.Snapshot("offer-1", SUB, BUYER, PLAN,
                SubscriptionIntent.PeriodMode.calendar_month, start, start, next,
                1, 3, 1, 0, true, false, null));
        assertThat(state.nextChargeAt()).isEqualTo(next);
        assertThat(scheduler.due(start)).isEmpty();
    }

    @Test void anotherOffersSnapshotCannotSatisfyRegistration() {
        var wrong = snapshot(1, START.plusSeconds(300));
        var source = new SubscriptionScheduler.ReconciliationSource() {
            @Override public SubscriptionScheduler.Snapshot offer(String id) { return wrong; }
            @Override public List<SubscriptionScheduler.Snapshot> list(String buyer, int limit, int offset) { return List.of(); }
        };
        var store = new InMemorySubscriptionStateStore();
        var scheduler = new SubscriptionScheduler(store,
                (id, sync) -> { throw new AssertionError("no charge expected"); }, source, Clock.systemUTC());
        assertThat(scheduler.register("another-offer", intent(null), null).status())
                .isEqualTo(SubscriptionStateStore.State.Status.reconciling);
        assertThat(store.find("offer-1")).isEmpty();
    }

    private static SubscriptionScheduler.ReconciliationSource source(
            AtomicReference<SubscriptionScheduler.Snapshot> actual) {
        return new SubscriptionScheduler.ReconciliationSource() {
            @Override public SubscriptionScheduler.Snapshot offer(String id) throws Exception {
                if (actual.get() == null) throw new java.io.IOException("authority unavailable");
                return actual.get();
            }
            @Override public List<SubscriptionScheduler.Snapshot> list(String buyer, int limit, int offset) {
                return offset == 0 && actual.get() != null ? List.of(actual.get()) : List.of();
            }
        };
    }

    private static SubscriptionIntent intent(SubscriptionIntent.InitialCharge initial) {
        return new SubscriptionIntent("1", SubscriptionIntent.AmountMode.fixed, 300,
                SubscriptionIntent.PeriodMode.fixed_seconds, 3, START,
                "0x" + "9".repeat(40), new SubscriptionIntent.Plan(PLAN, "Test", null, 1, List.of()),
                initial, SubscriptionIntent.RefundPolicy.no_prorate, null);
    }

    private static SubscriptionScheduler.Snapshot snapshot(int paid, Instant next) {
        return new SubscriptionScheduler.Snapshot("offer-1", SUB, BUYER, PLAN,
                SubscriptionIntent.PeriodMode.fixed_seconds, START, START, next,
                paid, 3, paid, 300, true, false, null);
    }
}
