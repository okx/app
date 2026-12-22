import test from "node:test";
import assert from "node:assert/strict";
import { MemoryOfferStore, subscription, decodeJcsB64, encodeJcsB64,
  readOfferId, serializeCredential } from "../dist/index.js";

// Public dummy transport data only: no wallet, keys, network or real payments.
const PAYER = `0x${"11".repeat(20)}`;
const TOKEN = `0x${"22".repeat(20)}`;
const RECIPIENT = `0x${"33".repeat(20)}`;
const CONTRACT = `0x${"44".repeat(20)}`;
const FACILITATOR = `0x${"55".repeat(20)}`;
const PLAN = `0x${"66".repeat(32)}`;
const SUB = `0x${"77".repeat(32)}`;
const START = 2_000_000_000;

async function fixture(overrides = {}, { paid, offerOnly = false, amount = "0" } = {}) {
  const store = new MemoryOfferStore();
  const config = { amount: "1", currency: TOKEN, recipient: RECIPIENT,
    subscriptionContract: CONTRACT, chainId: 196, periodMode: "fixed_seconds", periodSec: 300,
    maxPeriods: 3, startAt: new Date(START * 1000).toISOString(), plan: { id: PLAN, tier: 1 },
    methodDetails: { chainId: 196, acceptedTypes: ["permit2"] }, ...overrides };
  let offerId, snapshot, offerView, posts = 0, charges = 0;
  const client = {
    async capabilities() { return { protocol: "app/1", methods: { evm: { facilitator: FACILITATOR } } }; },
    async settle() {
      posts++;
      return { protocol: "app/1", method: "evm", intent: "subscription", offerId,
        payer: PAYER, success: true, status: "success", settledAmount: amount, timestamp: new Date().toISOString() };
    },
    async subscriptionList() {
      if (!snapshot) throw new Error("authority unavailable");
      return { subscriptions: [snapshot] };
    },
    async getOffer() {
      if (!offerView) throw new Error("authority unavailable");
      return offerView;
    },
    async subscriptionCharge() {
      charges++;
      return { status: "success", offerId, period: 1, settledAmount: "1" };
    },
  };
  const accessor = subscription({ saClient: client }).bind({ realm: "merchant.test", store, pollPending: false });
  const handler = accessor.handle(config);
  const quote = await handler(new Request("https://merchant.test/subscription", { method: "POST" }));
  const { challenge } = await quote.challenge.json();
  offerId = readOfferId(challenge.opaque);
  const row = (paid = 0, changes = {}) => ({ offerId, subId: SUB, chainIndex: 196, state: 1,
    payer: PAYER, token: TOKEN, amountPerPeriod: "1", periodSec: config.periodSec,
    periodMode: config.periodMode === "calendar_month" ? 1 : 0, maxPeriods: 3,
    startAt: Math.floor(Date.parse(config.startAt) / 1000), billingAnchorAt: Math.floor(Date.parse(config.startAt) / 1000),
    initialChargePeriods: config.initialCharge?.periods ?? 0, initialChargeAmount: config.initialCharge?.amount ?? "0",
    lastChargedPeriod: paid, totalPulled: String(paid), planId: PLAN, planTier: 1,
    isActive: true, serviceEnded: false, currentPeriod: paid, elapsedPeriods: paid,
    nextChargeableAt: Math.floor(Date.parse(config.startAt) / 1000) + paid * config.periodSec, ...changes });
  const view = (paid = 0, changes = {}) => ({ offerId, payer: PAYER, status: "success",
    subscription: { subId: SUB, planId: PLAN, lastChargedPeriod: paid,
      nextChargeAt: new Date((START + paid * 300) * 1000).toISOString(), ...changes } });
  if (paid !== undefined) { if (offerOnly) offerView = view(paid); else snapshot = row(paid); }
  const signed = { ...challenge, request: encodeJcsB64({ ...decodeJcsB64(challenge.request),
    termsDeadline: 2_100_000_000, permitHash: `0x${"88".repeat(32)}`, salt: `0x${"99".repeat(32)}` }) };
  const authorization = serializeCredential({ challenge: signed, payload: { type: "permit2", from: PAYER,
    token: TOKEN, spender: CONTRACT, allowance: "3", nonce: 1, expiration: 2_100_000_000,
    sigDeadline: 2_100_000_000, signature: `0x${"a".repeat(130)}`, termsSignature: `0x${"b".repeat(130)}` } });
  const submit = () => handler(new Request("https://merchant.test/subscription", {
    method: "POST", headers: { authorization } }));
  return { accessor, submit, row, view, offerId, state: async () => (await store.get(offerId)).detail,
    setList(value) { snapshot = value; }, setOffer(value) { offerView = value; },
    posts: () => posts, charges: () => charges };
}

for (const initialCharge of [undefined, { periods: 2, amount: "1" }]) {
  test(`accepted CREATE with unreadable progress stays unknown (${initialCharge ? "prepay quote" : "no initial charge"})`, async () => {
    const f = await fixture(initialCharge ? { initialCharge } : {});
    const result = await f.submit();
    assert.equal(result.receipt.status, "success");
    assert.equal(result.receipt.settledAmount, "0");
    const state = await f.state();
    assert.equal(state.progressConfirmed, false);
    assert.equal(state.lastChargedPeriod, 0);
    assert.equal(state.status, "reconciling");
    assert.deepEqual(await f.accessor.runDueCharges(START + 3000), []);
    assert.equal((await f.submit()).receipt.status, "success");
    assert.equal(f.posts(), 1); assert.equal(f.charges(), 0);
  });
}

test("future-start authoritative paid=0 activates first charge at start, not start+period", async () => {
  const f = await fixture({}, { paid: 0 });
  await f.submit();
  const state = await f.state();
  assert.equal(state.progressConfirmed, true); assert.equal(state.scheduleConfirmed, true);
  assert.equal(state.lastChargedPeriod, 0); assert.equal(state.nextChargeAt, START);
  assert.deepEqual(await f.accessor.due(START - 1), []);
  assert.deepEqual(await f.accessor.due(START), [f.offerId]);
  f.setList(f.row(1));
  await f.accessor.runDueCharges(START);
  assert.equal((await f.state()).lastChargedPeriod, 1);
  assert.equal((await f.state()).nextChargeAt, START + 300);
  assert.equal(f.charges(), 1);
});

test("unknown can recover through read-only reconcile; confirmed progress never regresses to stale zero", async () => {
  const f = await fixture();
  await f.submit();
  f.setList(f.row(0)); await f.accessor.reconcile(PAYER);
  assert.equal((await f.state()).nextChargeAt, START);
  f.setList(f.row(2)); await f.accessor.reconcile(PAYER);
  f.setList(f.row(0)); await f.accessor.reconcile(PAYER);
  assert.equal((await f.state()).lastChargedPeriod, 2);
  assert.equal((await f.state()).nextChargeAt, START + 600);
  assert.equal(f.posts(), 1); assert.equal(f.charges(), 0);
});

test("offer-only authoritative zero replaces unknown sentinel and later full schedule can recover", async () => {
  const f = await fixture({}, { paid: 0, offerOnly: true });
  await f.submit();
  assert.equal((await f.state()).progressConfirmed, true);
  assert.equal((await f.state()).scheduleConfirmed, false);
  assert.equal((await f.state()).nextChargeAt, START);
  assert.deepEqual(await f.accessor.due(START), [f.offerId]);
  f.setList(f.row(0)); await f.accessor.reconcile(PAYER);
  assert.equal((await f.state()).scheduleConfirmed, true);
  assert.equal((await f.state()).nextChargeAt, START);
});

test("offer-only timing must not invent next period from a provisional start when subsequent reads fail", async () => {
  const f = await fixture({}, { paid: 0, offerOnly: true });
  await f.submit();
  f.setOffer(undefined);
  await f.accessor.runDueCharges(START);
  assert.equal((await f.state()).status, "reconciling");
  assert.equal((await f.state()).lastChargedPeriod, 0);
  assert.equal(f.charges(), 1);
  assert.deepEqual(await f.accessor.runDueCharges(START), []);
});

test("missing paid count is not silently treated as known zero", async () => {
  const f = await fixture(); f.setOffer(f.view(0, { lastChargedPeriod: undefined }));
  await f.submit();
  assert.equal((await f.state()).progressConfirmed, false);
  assert.equal((await f.state()).status, "reconciling");
});

test("missing next-charge timestamp suspends scheduling until a complete snapshot arrives", async () => {
  const f = await fixture(); f.setOffer(f.view(0, { nextChargeAt: undefined }));
  await f.submit();
  assert.equal((await f.state()).progressConfirmed, true);
  assert.equal((await f.state()).status, "reconciling");
  f.setList(f.row(0)); await f.accessor.reconcile(PAYER);
  assert.deepEqual(await f.accessor.due(START), [f.offerId]);
});

for (const paid of [1, 2]) {
  test(`authoritative paid=${paid} keeps ordinary/prepaid schedule independent of settled amount`, async () => {
    const f = await fixture({ initialCharge: { periods: 2, amount: "1" } }, { paid, amount: "1" });
    assert.equal((await f.submit()).receipt.settledAmount, "1");
    assert.equal((await f.state()).lastChargedPeriod, paid);
    assert.equal((await f.state()).nextChargeAt, START + paid * 300);
    assert.deepEqual(await f.accessor.due(START + paid * 300 - 1), []);
  });
}

test("immediate start keeps wire zero but follows the actual authority start and paid-first schedule", async () => {
  const actualStart = Math.floor(Date.now() / 1000) - 2;
  const f = await fixture({ startAt: undefined }, { amount: "1" });
  f.setList(f.row(1, { startAt: actualStart, billingAnchorAt: actualStart, nextChargeableAt: actualStart + 300 }));
  assert.equal((await f.submit()).receipt.status, "success");
  assert.equal((await f.state()).startAt, actualStart);
  assert.equal((await f.state()).lastChargedPeriod, 1);
  assert.equal((await f.state()).nextChargeAt, actualStart + 300);
  assert.deepEqual(await f.accessor.due(actualStart + 299), []);
  assert.equal(f.posts(), 1);
});

test("calendar future start uses authority's zero and month-end timing", async () => {
  const start = Date.parse("2030-01-31T00:00:00Z") / 1000;
  const next = Date.parse("2030-02-28T00:00:00Z") / 1000;
  const f = await fixture({ periodMode: "calendar_month", periodSec: 0, startAt: new Date(start * 1000).toISOString() });
  f.setList(f.row(0, { nextChargeableAt: start })); await f.submit();
  assert.deepEqual(await f.accessor.due(start), [f.offerId]);
  f.setList(f.row(1, { nextChargeableAt: next })); await f.accessor.reconcile(PAYER);
  assert.equal((await f.state()).lastChargedPeriod, 1);
  assert.equal((await f.state()).nextChargeAt, next);
});
