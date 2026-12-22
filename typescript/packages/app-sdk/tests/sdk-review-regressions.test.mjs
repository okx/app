import test from "node:test";
import assert from "node:assert/strict";
import { charge, refund, MemoryOfferStore, serializeCredential, readOfferId,
  createCachedAccessResolver, subscription, issueChallenge, settleCredential } from "../dist/index.js";
import { reconcilePendingReceipt } from "../dist/server/index.js";

const token = "0x2222222222222222222222222222222222222222";
const payer = "0x1111111111111111111111111111111111111111";
const recipient = "0x3333333333333333333333333333333333333333";
const hash = `0x${"a".repeat(64)}`;
const otherHash = `0x${"b".repeat(64)}`;
const config = { amount: "1", currency: token, recipient, chainId: 196,
  methodDetails: { chainId: 196, acceptedTypes: ["authorization"] } };
const context = () => ({ realm: "seller.test", store: new MemoryOfferStore(), pollPending: true, pollIntervalMs: 0, pollMaxAttempts: 1 });
const receipt = (status = "success", extra = {}) => ({ protocol: "app/1", method: "evm", intent: "charge",
  success: status !== "failed", status, settledAmount: "1", timestamp: new Date().toISOString(), ...extra });
async function authorization(handler, url = "http://seller/paid") {
  const issued = await handler(new Request(url));
  const { challenge } = await issued.challenge.json();
  return serializeCredential({ challenge, payload: { type: "authorization", from: payer, to: recipient,
    value: "1", validAfter: "0", validBefore: "9999999999", nonce: hash, signature: `0x${"c".repeat(130)}` } });
}

for (const status of ["pending", "failed", "timeout"]) test(`non-success ${status} strips business body and headers`, async () => {
  const ctx = context(); ctx.pollPending = false;
  const handler = charge({ saClient: { async verify() { return { valid: true }; }, async settle() { return receipt(status); } } }).bind(ctx)(config);
  const auth = await authorization(handler);
  const result = await handler(new Request("http://seller/paid", { headers: { authorization: auth } }));
  const response = result.withReceipt(new Response("SECRET_BUSINESS_CONTENT", { headers: { "set-cookie": "private", "x-business": "private" } }));
  assert.equal(response.status, 402); assert.equal(response.headers.has("x-business"), false);
  assert.equal(response.headers.has("set-cookie"), false); assert.doesNotMatch(await response.text(), /SECRET_BUSINESS_CONTENT/);
});

test("documented receipt-success gate invokes protected business work only on terminal success", async () => {
  for (const status of ["pending", "failed", "timeout", "success"]) {
    let businessCalls = 0;
    const ctx = context(); ctx.pollPending = false;
    const handler = charge({ saClient: { async verify() { return { valid: true }; }, async settle() { return receipt(status); } } }).bind(ctx)(config);
    const auth = await authorization(handler);
    const request = new Request("http://seller/paid", { headers: { authorization: auth } });
    const serve = async () => {
      const result = await handler(request);
      if (result.status === 402) return result.challenge;
      if (result.receipt.status !== "success") return result.withReceipt(new Response(null));
      businessCalls++;
      return result.withReceipt(Response.json({ data: "protected" }));
    };
    const response = await serve();
    assert.equal(businessCalls, status === "success" ? 1 : 0);
    assert.equal(response.status, status === "success" ? 200 : 402);
  }
});

test("accepted pending survives an unavailable first poll; repeated credential never POSTs twice", async () => {
  let posts = 0; let reads = 0;
  const ctx = context();
  const handler = charge({ saClient: { async verify() { return { valid: true }; }, async settle() { posts++; return receipt("pending", { reference: hash }); },
    async getOffer() { reads++; throw new Error("read unavailable"); } } }).bind(ctx)(config);
  const auth = await authorization(handler);
  for (let i = 0; i < 2; i++) {
    const result = await handler(new Request("http://seller/paid", { headers: { authorization: auth } }));
    assert.equal(result.receipt.status, "pending"); assert.equal(result.receipt.reference, hash);
  }
  assert.equal(posts, 1); assert.equal(reads, 2);
});

test("route/method binding precedes success and pending replay even at the same price", async () => {
  for (const status of ["success", "pending"]) {
    let posts = 0; const ctx = context(); ctx.pollPending = false;
    const saClient = { async verify() { return { valid: true }; }, async settle() { posts++; return receipt(status); } };
    const access = charge({ saClient }).bind(ctx);
    const handler = access(config); const auth = await authorization(handler);
    await handler(new Request("http://seller/paid", { headers: { authorization: auth } }));
    for (const [url, method] of [["http://seller/admin", "GET"], ["http://seller/paid", "POST"]]) {
      await assert.rejects(access(config)(new Request(url, { method, headers: { authorization: auth } })), /HTTP resource/);
    }
    await assert.rejects(access({ ...config, amount: "2" })(new Request("http://seller/paid", { headers: { authorization: auth } })), /offered terms/);
    assert.equal(posts, 1);
  }
});

test("pending recovery matches the original reference, never the latest other channel action", async () => {
  let txStatus = "pending";
  const client = { async getOffer() { return { offerId: "offer", intent: "session", status: "success", reference: otherHash }; },
    async getOfferTransactions() { return { offerId: "offer", transactions: [{ reference: hash, status: txStatus }] }; } };
  const original = receipt("pending", { offerId: "offer", intent: "session", reference: hash, settledAmount: "2" });
  assert.equal((await reconcilePendingReceipt(client, "offer", original, 0, 1)).status, "pending");
  txStatus = "success";
  const final = await reconcilePendingReceipt(client, "offer", original, 0, 1);
  assert.equal(final.status, "success"); assert.equal(final.reference, hash); assert.equal(final.settledAmount, "2");
  assert.equal((await reconcilePendingReceipt(client, "offer", { ...original, reference: undefined }, 0, 1)).status, "pending");
});

test("single-payment recovery enriches a missing reference and rejects another offer", async () => {
  const original = receipt("pending", { offerId: "offer" });
  const final = await reconcilePendingReceipt({ async getOffer() { return { offerId: "offer", status: "success", reference: hash }; } }, "offer", original, 0, 1);
  assert.equal(final.reference, hash);
  await assert.rejects(reconcilePendingReceipt({ async getOffer() { return { offerId: "wrong", status: "success" }; } }, "offer", original, 0, 1), /binding mismatch/);
});

test("receipt offer/intent/method mismatches cannot unlock resources", async () => {
  for (const extra of [{ offerId: "another" }, { intent: "session" }, { method: "other" }, { protocol: "other" }, { status: "unexpected" }]) {
    const ctx = context(); const handler = charge({ saClient: { async verify() { return { valid: true }; }, async settle() { return receipt("success", extra); } } }).bind(ctx)(config);
    const auth = await authorization(handler);
    await assert.rejects(handler(new Request("http://seller/paid", { headers: { authorization: auth } })), /Facilitator/);
  }
});

test("access cache recalculates the current period inside TTL, not stale elapsedPeriods", async () => {
  let now = 159; let calls = 0;
  const proof = { payer, subId: hash };
  const resolver = createCachedAccessResolver(async () => { calls++; return { ...proof, active: true,
    lastChargedPeriod: 1, elapsedPeriods: now < 160 ? 1 : 2, periodMode: 0, startAt: 100, billingAnchorAt: 100, periodSec: 60 }; },
    { ttlSecs: 30, nowEpochSec: () => now });
  assert.equal((await resolver(proof)).elapsedPeriods, 1); now = 160;
  assert.equal((await resolver(proof)).elapsedPeriods, 2); assert.equal(calls, 2);
});

test("access without a complete schedule is read-through, never a stale fast path", async () => {
  let calls = 0;
  const resolver = createCachedAccessResolver(async (proof) => { calls++; return { ...proof, active: true, lastChargedPeriod: 1, elapsedPeriods: calls }; });
  await resolver({ payer, subId: hash }); assert.equal((await resolver({ payer, subId: hash })).elapsedPeriods, 2);
});

test("stable refund identity survives a lost response without re-signing or reposting", async () => {
  const ctx = context(); let signs = 0; let posts = 0; let original;
  const signer = { address: recipient, async signTypedData() { signs++; return `0x${"d".repeat(130)}`; } };
  const execute = refund({ signer, saClient: { async refund(request) { posts++; original = request; throw new Error("lost response"); },
    async getOffer(id) { return { offerId: id, originOfferId: "origin", intent: "refund", status: "success", settledAmount: "1", reference: hash }; } } }).bind(ctx);
  const input = { originOfferId: "origin", businessKey: "refund-order-1", to: payer, token, amount: "1", chainId: 196, tokenName: "TEST", tokenVersion: "1" };
  await assert.rejects(execute(input), /lost response/);
  const final = await execute(input); assert.equal(final.offerId, original.refundOfferId); assert.equal(final.reference, hash);
  await assert.rejects(execute({ ...input, amount: "2" }), /original business terms/);
  assert.equal(signs, 1); assert.equal(posts, 1);
  await assert.rejects(execute({ ...input, businessKey: undefined }), /stable/);
});

test("local apply failure still records accepted success and safely retries apply without another POST", async () => {
  const ctx = context(); let posts = 0; let fail = true;
  const terms = { amount: "1" }; const issued = await issueChallenge(ctx, "charge", terms);
  const { challenge } = await issued.challenge.json();
  const auth = serializeCredential({ challenge, payload: { type: "hash" } });
  const input = { ctx, intent: "charge", authorization: auth, authoritativeRequest: terms, attemptId: "one",
    saClient: { async settle() { posts++; return receipt("success"); } },
    applyReceipt(record) { if (fail) throw new Error("local effect failed"); return { ...record, appliedAttempts: { one: true } }; } };
  await assert.rejects(settleCredential(input), /local state reconciliation/);
  assert.equal((await ctx.store.get(readOfferId(challenge.opaque))).attempts.one.status, "success");
  fail = false; assert.equal((await settleCredential(input)).receipt.status, "success"); assert.equal(posts, 1);
});

test("omitted upstream intent cannot disable multi-action pending recovery guards", async () => {
  const original = receipt("pending", { intent: undefined });
  const client = { async getOffer() { return { offerId: "offer", intent: "session", status: "success", reference: otherHash }; } };
  assert.equal((await reconcilePendingReceipt(client, "offer", original, 0, 1)).status, "pending");
});

test("calendar-month access invalidates at the leap-year month-end boundary", async () => {
  const anchor = Date.UTC(2028, 0, 31, 10) / 1000;
  const boundary = Date.UTC(2028, 1, 29, 10) / 1000;
  let now = boundary - 1; let reads = 0;
  const resolver = createCachedAccessResolver(async proof => { reads++; return { ...proof, active: true,
    lastChargedPeriod: 1, elapsedPeriods: now < boundary ? 1 : 2, periodMode: 1, startAt: anchor, billingAnchorAt: anchor, periodSec: 0 }; },
    { ttlSecs: 30, nowEpochSec: () => now });
  const proof = { payer, subId: hash }; assert.equal((await resolver(proof)).elapsedPeriods, 1);
  now = boundary; assert.equal((await resolver(proof)).elapsedPeriods, 2); assert.equal(reads, 2);
});
