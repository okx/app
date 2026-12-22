import test from "node:test";
import assert from "node:assert/strict";
import { MemoryOfferStore, subscription } from "../dist/index.js";

const BUYER = "0x1111111111111111111111111111111111111111";
const TOKEN = "0x2222222222222222222222222222222222222222";
const SUB_ID = `0x${"3".repeat(64)}`;
const PLAN_ID = `0x${"4".repeat(64)}`;

function context(store) {
  return {
    realm: "merchant.test",
    store,
    pollPending: false,
    pollIntervalMs: 1,
    pollMaxAttempts: 1,
  };
}

function row(overrides = {}) {
  return {
    offerId: "offer-1",
    subId: SUB_ID,
    chainIndex: 196,
    state: 1,
    payer: BUYER,
    token: TOKEN,
    amountPerPeriod: "1",
    periodSec: 60,
    periodMode: 0,
    maxPeriods: 3,
    startAt: 100,
    billingAnchorAt: 100,
    initialChargePeriods: 1,
    initialChargeAmount: "1",
    lastChargedPeriod: 1,
    totalPulled: "1",
    planId: PLAN_ID,
    planTier: 1,
    isActive: true,
    serviceEnded: false,
    currentPeriod: 2,
    elapsedPeriods: 2,
    nextChargeableAt: 160,
    ...overrides,
  };
}

test("subscription list rehydrates scheduler state after restart", async () => {
  const store = new MemoryOfferStore();
  const saClient = {
    async subscriptionList() { return { subscriptions: [row()] }; },
  };
  const accessor = subscription({ saClient }).bind(context(store));
  assert.equal(await accessor.reconcile(BUYER), 1);
  assert.deepEqual(await accessor.due(159), []);
  assert.deepEqual(await accessor.due(160), ["offer-1"]);
  const state = (await store.get("offer-1")).detail;
  assert.equal(state.subId, SUB_ID);
  assert.equal(state.lastChargedPeriod, 1);
  assert.equal(state.elapsedPeriods, 2);
});

test("ambiguous/idempotent charge errors reconcile authoritative periods instead of recharging", async () => {
  const store = new MemoryOfferStore();
  let chargeCalls = 0;
  const saClient = {
    async subscriptionList() { return { subscriptions: [row(chargeCalls > 0
      ? { lastChargedPeriod: 2, nextChargeableAt: 220, totalPulled: "2" } : {})] }; },
    async subscriptionCharge() {
      chargeCalls++;
      throw new Error("period_not_due");
    },
    async getOffer() {
      return {
        offerId: "offer-1",
        status: "success",
        settledAmount: "2",
        subscription: {
          subId: SUB_ID,
          planId: PLAN_ID,
          currentPeriod: 2,
          lastChargedPeriod: 2,
          nextChargeAt: "1970-01-01T00:03:40.000Z",
        },
      };
    },
  };
  const accessor = subscription({ saClient }).bind(context(store));
  await accessor.reconcile(BUYER);
  const outcomes = await accessor.runDueCharges(160);
  assert.equal(outcomes.length, 1);
  assert.ok(outcomes[0].result instanceof Error);
  assert.equal(chargeCalls, 1);
  assert.deepEqual(await accessor.due(219), []);
  assert.deepEqual(await accessor.due(220), ["offer-1"]);
  assert.equal((await store.get("offer-1")).detail.lastChargedPeriod, 2);
});

test("ambiguous charge with unavailable authority enters reconciliation-required state", async () => {
  const store = new MemoryOfferStore();
  let unavailable = false;
  let chargeCalls = 0;
  const saClient = {
    async subscriptionList() {
      if (unavailable) throw new Error("status unavailable");
      return { subscriptions: [row()] };
    },
    async getOffer() { throw new Error("status unavailable"); },
    async subscriptionCharge() {
      chargeCalls++;
      return { success: true, status: "timeout", protocol: "app/1", timestamp: new Date().toISOString() };
    },
  };
  const accessor = subscription({ saClient }).bind(context(store));
  await accessor.reconcile(BUYER);
  unavailable = true;

  await accessor.runDueCharges(160);
  await accessor.runDueCharges(160);

  assert.equal(chargeCalls, 1, "scheduler must not retry until authoritative reconciliation succeeds");
  assert.equal((await store.get("offer-1")).detail.status, "reconciling");
});

test("same subscription keeps paid progress and a complete buyer snapshot wins over stale offer", async () => {
  const store = new MemoryOfferStore(); let current = row({ lastChargedPeriod: 2, totalPulled: "2", nextChargeableAt: 220 });
  let offerReads = 0;
  const accessor = subscription({ saClient: { async subscriptionList() { return { subscriptions: [current] }; },
    async subscriptionCharge() { return { protocol: "app/1", method: "evm", success: true, status: "success", period: 2 }; },
    async getOffer() { offerReads++; return { offerId: "offer-1", status: "success", subscription: { subId: SUB_ID, lastChargedPeriod: 1, nextChargeAt: new Date(160000).toISOString() } }; }
  } }).bind(context(store));
  await accessor.reconcile(BUYER); current = row(); await accessor.reconcile(BUYER);
  assert.equal((await store.get("offer-1")).detail.lastChargedPeriod, 2);
  await accessor.charge("offer-1");
  assert.equal((await store.get("offer-1")).detail.lastChargedPeriod, 2); assert.equal(offerReads, 0);
});

test("explicit subscription successor resets its own schedule and rejects the retired row", async () => {
  const store = new MemoryOfferStore(); const successor = `0x${"5".repeat(64)}`;
  let rows = [row({ lastChargedPeriod: 2, nextChargeableAt: 220, changedToSubId: successor })];
  const accessor = subscription({ saClient: { async subscriptionList() { return { subscriptions: rows }; } } }).bind(context(store));
  await accessor.reconcile(BUYER);
  rows = [rows[0], row({ subId: successor, startAt: 200, billingAnchorAt: 200, lastChargedPeriod: 1, nextChargeableAt: 260 })];
  await accessor.reconcile(BUYER);
  const state = (await store.get("offer-1")).detail; assert.equal(state.subId, successor); assert.equal(state.lastChargedPeriod, 1); assert.equal(state.startAt, 200);
  rows = [row({ lastChargedPeriod: 2, nextChargeableAt: 220 })]; await accessor.reconcile(BUYER);
  assert.equal((await store.get("offer-1")).detail.subId, successor);
});

test("success without period does not invent a period; real period may skip an unpaid period", async () => {
  for (const period of [undefined, 3]) {
    const store = new MemoryOfferStore(); let readsFail = false; let calls = 0;
    const accessor = subscription({ saClient: { async subscriptionList() { if (readsFail) throw new Error("unavailable"); return { subscriptions: [row()] }; },
      async getOffer() { throw new Error("unavailable"); }, async subscriptionCharge() { calls++; return { protocol: "app/1", method: "evm", success: true, status: "success", period }; }
    } }).bind(context(store));
    await accessor.reconcile(BUYER); readsFail = true; await accessor.runDueCharges(160);
    const state = (await store.get("offer-1")).detail;
    assert.equal(state.lastChargedPeriod, period ?? 1);
    assert.equal(state.status, period ? "completed" : "reconciling");
    await accessor.runDueCharges(160); assert.equal(calls, 1);
  }
});
