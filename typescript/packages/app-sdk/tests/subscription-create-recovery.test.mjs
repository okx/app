import test from "node:test";
import assert from "node:assert/strict";
import { hashTypedData } from "viem";
import { MemoryOfferStore, issueChallenge, settleCredential, serializeCredential,
  decodeJcsB64, encodeJcsB64, readOfferId, buildSubscriptionTermsTypedData, subscriptionDomain } from "../dist/index.js";

const payer = `0x${"11".repeat(20)}`;
const token = `0x${"22".repeat(20)}`;
const recipient = `0x${"33".repeat(20)}`;
const contract = `0x${"44".repeat(20)}`;
const facilitator = `0x${"55".repeat(20)}`;
const planId = `0x${"66".repeat(32)}`;
const hash = `0x${"77".repeat(32)}`;
const signedFields = { termsDeadline: 2_100_000_000, permitHash: `0x${"88".repeat(32)}`, salt: `0x${"99".repeat(32)}` };
const terms = { amount: "1", currency: token, recipient, subscriptionContract: contract,
  periodMode: "fixed_seconds", periodSec: 2000, maxPeriods: 3, startAt: 0,
  initialCharge: { periods: 1, amount: "1" }, plan: { id: planId, tier: 1 }, facilitator,
  methodDetails: { chainId: 196, acceptedTypes: ["permit2"] } };
const subId = hashTypedData(buildSubscriptionTermsTypedData(subscriptionDomain(196, contract), {
  payer, merchant: recipient, facilitator, token, amountPerPeriod: "1", periodSec: 2000,
  maxPeriods: 3, startAt: 0, initialChargePeriods: 1, initialChargeAmount: "1",
  ...signedFields, planTier: 1, periodMode: 0,
}));
const payload = { from: payer, token, spender: contract, allowance: "16", nonce: 1,
  expiration: 2_100_000_000, sigDeadline: 2_100_000_000,
  signature: `0x${"a".repeat(130)}`, termsSignature: `0x${"b".repeat(130)}` };

async function fixture(read, pollMaxAttempts = 3) {
  const ctx = { realm: "seller.test", store: new MemoryOfferStore(), pollPending: true, pollIntervalMs: 0, pollMaxAttempts };
  const quote = await issueChallenge(ctx, "subscription", terms);
  const { challenge } = await quote.challenge.json();
  const offerId = readOfferId(challenge.opaque);
  const signedChallenge = { ...challenge, request: encodeJcsB64({ ...decodeJcsB64(challenge.request), ...signedFields }) };
  const authorization = serializeCredential({ challenge: signedChallenge, payload });
  let posts = 0, reads = 0;
  const pending = { protocol: "app/1", method: "evm", intent: "subscription", payer,
    offerId, success: true, status: "pending", settledAmount: "1", timestamp: new Date().toISOString() };
  const view = { offerId, intent: "subscription", payer, chainId: 196, token, recipient,
    status: "success", reference: hash, settledAmount: "3", subscription: { subId, planId } };
  const input = { ctx, authorization, intent: "subscription", authoritativeRequest: terms,
    attemptId: "subscription:create", saClient: {
      async settle() { posts++; return pending; },
      async getOffer() { reads++; return read(view, reads); },
    } };
  return { ctx, input, offerId, signedChallenge, posts: () => posts, reads: () => reads };
}

test("CREATE polls without an initial hash, fills the matching hash and preserves first-charge amount", async () => {
  const f = await fixture((view, read) => read === 1 ? { ...view, status: "pending", reference: undefined } : view);
  const result = await settleCredential(f.input);
  assert.equal(result.receipt.status, "success"); assert.equal(result.receipt.reference, hash);
  assert.equal(result.receipt.settledAmount, "1"); assert.equal(f.reads(), 2); assert.equal(f.posts(), 1);
  assert.equal((await f.ctx.store.get(f.offerId)).subscriptionCreateBindings["subscription:create"].subId, subId);
  await settleCredential(f.input); assert.equal(f.posts(), 1); assert.equal(f.reads(), 2);
});

test("CREATE waits for a populated subscription block and for a success reference", async () => {
  const f = await fixture((view, read) => read === 1 ? { ...view, subscription: undefined } :
    read === 2 ? { ...view, reference: undefined } : view);
  assert.equal((await settleCredential(f.input)).receipt.status, "success");
  assert.equal(f.reads(), 3); assert.equal(f.posts(), 1);
});

for (const [name, change] of [
  ["another subId", { subscription: { subId: `0x${"f".repeat(64)}`, planId } }],
  ["another plan", { subscription: { subId, planId: `0x${"e".repeat(64)}` } }],
  ["another chain", { chainId: 1 }],
  ["another token", { token: recipient }],
  ["another recipient", { recipient: token }],
]) test(`CREATE cannot borrow success from ${name}`, async () => {
  const f = await fixture(view => ({ ...view, ...change }), 2);
  assert.equal((await settleCredential(f.input)).receipt.status, "pending");
  assert.equal(f.posts(), 1); assert.equal(f.reads(), 2);
});

test("CREATE query outage retains acceptance; resumed query uses original identity, not a re-signed salt", async () => {
  const f = await fixture((view, read) => { if (read === 1) throw new Error("unavailable"); return view; });
  assert.equal((await settleCredential(f.input)).receipt.status, "pending");
  const changed = { ...f.signedChallenge, request: encodeJcsB64({ ...terms, ...signedFields, salt: `0x${"c".repeat(64)}` }) };
  await assert.rejects(settleCredential({ ...f.input, authorization: serializeCredential({ challenge: changed, payload }) }), /original payment attempt/);
  assert.equal(f.reads(), 1, "a different authorization cannot even borrow read-only recovery");
  const resumed = await settleCredential(f.input);
  assert.equal(resumed.receipt.status, "success"); assert.equal(resumed.receipt.reference, hash); assert.equal(f.posts(), 1);
});

test("CREATE binds both signatures, payer and all buyer-signed challenge fields", async () => {
  const f = await fixture(view => view);
  await settleCredential(f.input);
  for (const changed of [
    { payload: { ...payload, from: token } },
    { payload: { ...payload, signature: `0x${"d".repeat(130)}` } },
    { payload: { ...payload, termsSignature: `0x${"e".repeat(130)}` } },
    ...[{ termsDeadline: signedFields.termsDeadline + 1 }, { salt: hash }, { permitHash: hash }].map(fields => ({
      challenge: { ...f.signedChallenge, request: encodeJcsB64({ ...terms, ...signedFields, ...fields }) },
    })),
  ]) {
    const authorization = serializeCredential({ challenge: f.signedChallenge, payload, ...changed });
    await assert.rejects(settleCredential({ ...f.input, authorization }), /original payment attempt/);
  }
  assert.equal(f.posts(), 1); assert.equal(f.reads(), 1);
});

test("bound CREATE can recover failed without a transaction hash", async () => {
  const f = await fixture(view => ({ ...view, status: "failed", reference: undefined }));
  assert.equal((await settleCredential(f.input)).receipt.status, "failed"); assert.equal(f.posts(), 1);
});

test("new expired CREATE remains rejected before submission", async () => {
  const f = await fixture(view => view);
  const expired = { ...f.signedChallenge, expires: new Date(Date.now() - 1000).toISOString() };
  await assert.rejects(settleCredential({ ...f.input, authorization: serializeCredential({ challenge: expired, payload }) }), /expired/);
  assert.equal(f.posts(), 0);
});

test("challenge defaults to 30000 seconds but explicit shorter TTL still applies", async () => {
  const ctx = { realm: "seller.test", store: new MemoryOfferStore() };
  for (const expiresInSec of [undefined, 7]) {
    const before = Date.now();
    const result = await issueChallenge(ctx, "subscription", terms, expiresInSec === undefined ? {} : { expiresInSec });
    const { challenge } = await result.challenge.json();
    const ttl = (Date.parse(challenge.expires) - before) / 1000;
    assert.ok(ttl >= (expiresInSec ?? 30000) && ttl < (expiresInSec ?? 30000) + 2);
  }
});
