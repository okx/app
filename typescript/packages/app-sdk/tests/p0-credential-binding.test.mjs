import test from "node:test";
import assert from "node:assert/strict";
import { charge, MemoryOfferStore, serializeCredential, parseCredential, readOfferId,
  issueChallenge, settleCredential } from "../dist/index.js";

const payer = `0x${"11".repeat(20)}`, token = `0x${"22".repeat(20)}`, recipient = `0x${"33".repeat(20)}`;
const nonce = `0x${"44".repeat(32)}`, hash = `0x${"55".repeat(32)}`;
const url = "http://seller.test/resource";
const config = { amount: "1", currency: token, recipient, chainId: 196,
  methodDetails: { chainId: 196, acceptedTypes: ["authorization"] } };

async function fixture(status) {
  const ctx = { realm: "seller.test", store: new MemoryOfferStore(), pollPending: false, pollIntervalMs: 0, pollMaxAttempts: 1 };
  let posts = 0, reads = 0;
  const handler = charge({ saClient: {
    async verify() { return { valid: true }; },
    async settle() { posts++; return { protocol: "app/1", method: "evm", intent: "charge", payer,
      success: status !== "failed", status, settledAmount: "1", reference: hash, timestamp: new Date().toISOString() }; },
    async getOffer(offerId) { reads++; return { offerId, intent: "charge", method: "evm", payer,
      status: "success", settledAmount: "1", reference: hash }; },
  } }).bind(ctx)(config);
  const { challenge } = await (await handler(new Request(url))).challenge.json();
  const parts = { challenge, source: `did:pkh:eip155:196:${payer}`, payload: {
    type: "authorization", from: payer, to: recipient, value: "1", validAfter: "0", validBefore: "9999999999",
    nonce, signature: `0x${"aa".repeat(65)}`,
  } };
  const auth = serializeCredential(parts);
  const send = authorization => handler(new Request(url, { headers: { authorization } }));
  return { ctx, parts, auth, send, posts: () => posts, reads: () => reads };
}

for (const status of ["success", "pending", "timeout", "failed"]) {
  test(`${status} receipt cannot authorize a different payer/signature/amount/nonce/source`, async () => {
    const f = await fixture(status);
    await f.send(f.auth);
    for (const change of [
      { payload: { from: token } }, { payload: { value: "2" } }, { payload: { nonce: hash } },
      { payload: { signature: `0x${"bb".repeat(65)}` } }, { source: `did:pkh:eip155:196:${token}` },
    ]) {
      const changed = { ...f.parts, ...change, payload: { ...f.parts.payload, ...change.payload } };
      await assert.rejects(f.send(serializeCredential(changed)), /original payment attempt/);
    }
    assert.equal(f.posts(), 1); assert.equal(f.reads(), 0);
    const original = await f.send(f.auth);
    assert.equal(original.receipt.status, status === "pending" || status === "timeout" ? "success" : status);
    assert.equal(f.posts(), 1);
  });
}

test("outer JSON key order and Authorization whitespace do not change credential identity", async () => {
  const f = await fixture("success");
  const first = await f.send(f.auth);
  const reordered = { payload: Object.fromEntries(Object.entries(f.parts.payload).reverse()),
    source: f.parts.source, challenge: Object.fromEntries(Object.entries(f.parts.challenge).reverse()) };
  const encoded = Buffer.from(JSON.stringify(reordered)).toString("base64url");
  assert.deepEqual((await f.send(`Payment   ${encoded}`)).receipt, first.receipt);
  assert.equal(f.posts(), 1);
});

test("persisted identity survives a new handler/context without granting a foreign payer", async () => {
  const f = await fixture("success"); await f.send(f.auth);
  const offerId = readOfferId(f.parts.challenge.opaque);
  const restored = new MemoryOfferStore();
  const saved = JSON.parse(JSON.stringify(await f.ctx.store.get(offerId)));
  await restored.update(offerId, () => saved);
  const handler = charge({ saClient: { async settle() { assert.fail("restored acceptance must not POST again"); } } })
    .bind({ ...f.ctx, store: restored })(config);
  const send = authorization => handler(new Request(url, { headers: { authorization } }));
  assert.equal((await send(f.auth)).receipt.status, "success");
  await assert.rejects(send(serializeCredential({ ...f.parts, payload: { ...f.parts.payload, from: token } })), /original payment attempt/);
});

for (const status of ["success", "pending", "timeout", "failed"]) {
  test(`legacy ${status} attempt without identity fails closed without a POST or status query`, async () => {
    const f = await fixture(status); await f.send(f.auth);
    const offerId = readOfferId(f.parts.challenge.opaque);
    await f.ctx.store.update(offerId, current => ({ ...current, attemptDetails: undefined }));
    await assert.rejects(f.send(f.auth), /no credential identity/);
    assert.equal(f.posts(), 1); assert.equal(f.reads(), 0);
  });
}

test("a legacy success without a keyed attempt is not a bearer access ticket", async () => {
  const f = await fixture("success"); await f.send(f.auth);
  await f.ctx.store.update(readOfferId(f.parts.challenge.opaque), current => ({ ...current, attempts: undefined }));
  await assert.rejects(f.send(f.auth), error => error.reason === "duplicate_offer");
  assert.equal(f.posts(), 1);
});

test("upto cached identity is checked before verification, measurement or recovery", async () => {
  const ctx = { realm: "seller.test", store: new MemoryOfferStore(), pollPending: false, pollIntervalMs: 0, pollMaxAttempts: 1 };
  const terms = { amount: "2" };
  const { challenge } = await (await issueChallenge(ctx, "upto", terms)).challenge.json();
  let measures = 0, verifies = 0, posts = 0;
  const parts = { challenge, payload: { type: "permit2", from: payer, amount: "2", signature: "fixture-signature" } };
  const input = { ctx, intent: "upto", authoritativeRequest: terms, attemptId: "upto:pay", verifyFirst: true,
    authorization: serializeCredential(parts), actualAmount: () => { measures++; return "1"; },
    saClient: { async verify() { verifies++; return { valid: true }; },
      async settle() { posts++; return { protocol: "app/1", method: "evm", intent: "upto", payer,
        success: true, status: "success", settledAmount: "1", timestamp: new Date().toISOString() }; } } };
  await settleCredential(input);
  await assert.rejects(settleCredential({ ...input, authorization: serializeCredential({ ...parts,
    payload: { ...parts.payload, signature: "different-fixture-signature" } }) }), /original payment attempt/);
  await settleCredential(input);
  assert.deepEqual([verifies, measures, posts], [1, 1, 1]);
});

test("equivalent embedded request JSON is bound semantically rather than by encoding order", async () => {
  const f = await fixture("success"); await f.send(f.auth);
  const parts = parseCredential(f.auth);
  const request = JSON.parse(Buffer.from(parts.challenge.request, "base64url").toString());
  parts.challenge.request = Buffer.from(JSON.stringify(Object.fromEntries(Object.entries(request).reverse()))).toString("base64url");
  await f.send(serializeCredential(parts)); assert.equal(f.posts(), 1);
});

test("low-level one-shot API also keeps a stable key when the caller omits attemptId", async () => {
  const ctx = { realm: "seller.test", store: new MemoryOfferStore(), pollPending: false, pollIntervalMs: 0, pollMaxAttempts: 1 };
  const terms = { amount: "1" };
  const { challenge } = await (await issueChallenge(ctx, "charge", terms)).challenge.json();
  let posts = 0;
  const input = { ctx, intent: "charge", authoritativeRequest: terms,
    authorization: serializeCredential({ challenge, payload: { from: payer, signature: "original-fixture" } }),
    saClient: { async settle() { posts++; return { success: true, status: "pending", intent: "charge", payer, timestamp: new Date().toISOString() }; } } };
  await settleCredential(input);
  await assert.rejects(settleCredential({ ...input, authorization: serializeCredential({ challenge,
    payload: { from: token, signature: "different-fixture" } }) }), /original payment attempt/);
  assert.equal(posts, 1);
});

test("concurrent foreign credential cannot acquire a second business attempt", async () => {
  const ctx = { realm: "seller.test", store: new MemoryOfferStore(), pollPending: false, pollIntervalMs: 0, pollMaxAttempts: 1 };
  const terms = { amount: "1" };
  const { challenge } = await (await issueChallenge(ctx, "charge", terms)).challenge.json();
  let release, entered, posts = 0;
  const submitted = new Promise(resolve => { entered = resolve; });
  const input = { ctx, intent: "charge", authoritativeRequest: terms, attemptId: "charge:pay",
    authorization: serializeCredential({ challenge, payload: { from: payer, signature: "original-fixture" } }),
    saClient: { async settle() { posts++; entered(); await new Promise(resolve => { release = resolve; });
      return { success: true, status: "success", intent: "charge", payer, timestamp: new Date().toISOString() }; } } };
  const first = settleCredential(input);
  await submitted;
  const foreign = settleCredential({ ...input, authorization: serializeCredential({ challenge,
    payload: { from: token, signature: "different-fixture" } }) });
  const denied = assert.rejects(foreign, /original payment attempt/);
  release(); await first; await denied; assert.equal(posts, 1);
});
