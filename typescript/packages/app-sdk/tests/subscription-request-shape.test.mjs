import test from "node:test";
import assert from "node:assert/strict";
import { keccak256, toHex } from "viem";
import {
  subscription,
  decodeJcsB64,
  encodeJcsB64,
  MemoryOfferStore,
  readOfferId,
  serializeCredential,
} from "../dist/index.js";

/**
 * Regression guard for two real bugs caught during live E2E testing of
 * subscription create — both failed BEFORE any on-chain transaction, one
 * as a generic uncaught `internal_error`, the other as a clean but
 * previously-unvalidated `invalid_bytes32: planId`.
 */

const CHAIN_ID = 196;
const CURRENCY = "0x5555555555555555555555555555555555555555";
const RECIPIENT = "0x6666666666666666666666666666666666666666";
const SUBSCRIPTION_CONTRACT = "0x3333333333333333333333333333333333333333";

function fakeSaClient() {
  return {
    async capabilities() {
      return {
        protocol: "app/1",
        methods: { evm: { chains: [CHAIN_ID], permit2Address: "0x0000000000000000000000000000000000000000", feePayer: true, facilitator: "0x7031aa09e51501e86f0de032150060d9504c463a" } },
        intents: {},
      };
    },
  };
}

test("subscription create sends startAt=0 (not a Date.now() snapshot) when config.startAt is omitted", async () => {
  const ctx = { realm: "test.merchant", store: { get: async () => undefined, update: async (id, fn) => ({ offerId: id, offered: null, ...fn(undefined) }) } };
  const accessor = subscription({ saClient: fakeSaClient() }).bind(ctx);
  const handler = accessor.handle({
    amount: "1",
    currency: CURRENCY,
    recipient: RECIPIENT,
    subscriptionContract: SUBSCRIPTION_CONTRACT,
    chainId: CHAIN_ID,
    periodMode: "fixed_seconds",
    periodSec: 300,
    maxPeriods: 2,
    plan: { id: keccak256(toHex("demo_plan")), tier: 1 },
    methodDetails: { chainId: CHAIN_ID, acceptedTypes: ["permit2"] },
  });

  const res = await handler(new Request("http://test/subscription", { method: "POST" }));
  const { challenge } = await res.challenge.json();
  const decoded = decodeJcsB64(challenge.request);
  assert.equal(decoded.startAt, 0, "omitted startAt must be the 0 sentinel, never null and never a wall-clock snapshot");
});

test("subscription create rejects a plan.id that is not 0x + 64 hex chars", async () => {
  const ctx = { realm: "test.merchant", store: { get: async () => undefined, update: async () => {} } };
  const accessor = subscription({ saClient: fakeSaClient() }).bind(ctx);
  assert.throws(
    () =>
      accessor.handle({
        amount: "1",
        currency: CURRENCY,
        recipient: RECIPIENT,
        subscriptionContract: SUBSCRIPTION_CONTRACT,
        chainId: CHAIN_ID,
        periodMode: "fixed_seconds",
        periodSec: 300,
        maxPeriods: 2,
        // The exact real-world mistake: a human-readable id instead of bytes32.
        plan: { id: "demo_plan", tier: 1 },
        methodDetails: { chainId: CHAIN_ID, acceptedTypes: ["permit2"] },
      }),
    (error) => error.reason === "invalid_params" && /plan\.id/.test(error.message),
    "a non-bytes32 plan.id must fail fast locally, not round-trip to the Facilitator for invalid_bytes32",
  );
});

async function signedEchoFixture() {
  const forwarded = [];
  const store = new MemoryOfferStore();
  const handler = subscription({ saClient: {
    ...fakeSaClient(),
    async settle(request) {
      forwarded.push(request);
      return { success: true, status: "success", protocol: "app/1", method: "evm",
        intent: "subscription", offerId: readOfferId(request.challenge.opaque),
        settledAmount: "1", timestamp: new Date().toISOString() };
    },
  } }).bind({ realm: "test.merchant", store, pollPending: false }).handle({
    amount: "1", currency: CURRENCY, recipient: RECIPIENT,
    subscriptionContract: SUBSCRIPTION_CONTRACT, chainId: CHAIN_ID,
    periodMode: "fixed_seconds", periodSec: 2000, maxPeriods: 3,
    plan: { id: keccak256(toHex("demo_plan")), tier: 1 },
    methodDetails: { chainId: CHAIN_ID, acceptedTypes: ["permit2"] },
  });
  const quote = await handler(new Request("http://test/subscription", { method: "POST" }));
  const { challenge } = await quote.challenge.json();
  // Public dummy signatures: transport validation only, no wallet or network calls.
  const payload = { type: "permit2", from: "0x1111111111111111111111111111111111111111",
    token: CURRENCY, allowance: "14", spender: SUBSCRIPTION_CONTRACT, nonce: 1,
    expiration: 2_100_000_000, sigDeadline: 2_100_000_000,
    signature: `0x${"b".repeat(130)}`, termsSignature: `0x${"c".repeat(130)}` };
  const fields = { termsDeadline: 2_100_000_000, salt: `0x${"e".repeat(64)}`,
    permitHash: `0x${"f".repeat(64)}` };
  const submit = (request) => handler(new Request("http://test/subscription", {
    method: "POST", headers: { authorization: serializeCredential({
      challenge: { ...challenge, request: encodeJcsB64(request) }, payload,
    }) },
  }));
  return { challenge, payload, fields, submit, forwarded };
}

test("subscription original quote is not a complete signed credential and never reaches settle", async () => {
  const fixture = await signedEchoFixture();
  const original = decodeJcsB64(fixture.challenge.request);
  assert.equal(Object.hasOwn(original, "termsDeadline"), false);
  await assert.rejects(fixture.submit(original), (error) =>
    error.reason === "invalid_params" && error.retriable === false &&
    /challenge\.request missing or invalid field: termsDeadline/.test(error.message));
  assert.equal(fixture.forwarded.length, 0);
});

for (const [field, invalidValues] of [
  ["termsDeadline", [undefined, null, 0, -1, "2100000000"]],
  ["salt", [undefined, null, "", "0x1234"]],
  ["permitHash", [undefined, null, "", "0x1234"]],
]) {
  for (const [index, value] of invalidValues.entries()) {
    test(`subscription invalid signed ${field} case ${index} fails before settle`, async () => {
      const fixture = await signedEchoFixture();
      const request = { ...decodeJcsB64(fixture.challenge.request), ...fixture.fields };
      if (value === undefined) delete request[field];
      else request[field] = value;
      await assert.rejects(fixture.submit(request), (error) =>
        error.reason === "invalid_params" && error.retriable === false && error.message.includes(field));
      assert.equal(fixture.forwarded.length, 0);
    });
  }
}

test("subscription complete signed echo is forwarded unchanged and identical replay never resettles", async () => {
  const fixture = await signedEchoFixture();
  const request = { ...decodeJcsB64(fixture.challenge.request), ...fixture.fields };
  const result = await fixture.submit(request);
  assert.equal(result.receipt.status, "success");
  assert.equal(fixture.forwarded[0].challenge.request, encodeJcsB64(request));
  assert.deepEqual(fixture.forwarded[0].payload, fixture.payload);
  assert.equal((await fixture.submit(request)).receipt.status, "success");
  assert.equal(fixture.forwarded.length, 1);
});

test("subscription change reuses the original offerId and distinct signed changes each settle once", async () => {
  const store = new MemoryOfferStore();
  const ctx = {
    realm: "test.merchant",
    secretKey: "production-challenge-key",
    store,
    pollPending: false,
    pollIntervalMs: 1,
    pollMaxAttempts: 1,
  };
  let settleCalls = 0;
  const saClient = {
    ...fakeSaClient(),
    async settle(req) {
      settleCalls++;
      return {
        success: true,
        status: "success",
        protocol: "app/1",
        method: "evm",
        intent: "subscription",
        offerId: readOfferId(req.challenge.opaque),
        settledAmount: "1",
        timestamp: new Date().toISOString(),
      };
    },
  };
  const accessor = subscription({ saClient }).bind(ctx);
  const base = {
    amount: "1",
    currency: CURRENCY,
    recipient: RECIPIENT,
    subscriptionContract: SUBSCRIPTION_CONTRACT,
    chainId: CHAIN_ID,
    periodMode: "fixed_seconds",
    periodSec: 300,
    maxPeriods: 2,
    plan: { id: keccak256(toHex("base_plan")), tier: 1 },
    methodDetails: { chainId: CHAIN_ID, acceptedTypes: ["permit2"] },
  };
  const payload = {
    type: "permit2",
    from: "0x1111111111111111111111111111111111111111",
    token: CURRENCY,
    allowance: "100",
    spender: SUBSCRIPTION_CONTRACT,
    nonce: 1,
    expiration: 2_100_000_000,
    sigDeadline: 2_100_000_000,
    signature: `0x${"b".repeat(130)}`,
    termsSignature: `0x${"c".repeat(130)}`,
  };

  const createHandler = accessor.handle(base);
  const create402 = await createHandler(new Request("http://test/subscription"));
  const createChallenge = (await create402.challenge.json()).challenge;
  const originalOfferId = readOfferId(createChallenge.opaque);
  const createEcho = {
    ...createChallenge,
    request: encodeJcsB64({
      ...decodeJcsB64(createChallenge.request),
      termsDeadline: 2_100_000_000,
      salt: `0x${"e".repeat(64)}`,
      permitHash: `0x${"f".repeat(64)}`,
    }),
  };
  await createHandler(new Request("http://test/subscription", {
    headers: { authorization: serializeCredential({ challenge: createEcho, payload }) },
  }));

  const changedPlanId = keccak256(toHex("changed_plan"));
  const changeHandler = accessor.handle({
    ...base,
    plan: { id: changedPlanId, tier: 2 },
    changeFrom: {
      offerId: originalOfferId,
      fromSubId: `0x${"d".repeat(64)}`,
      effectiveAt: "immediate",
    },
  });
  const change402 = await changeHandler(new Request("http://test/subscription"));
  const changeBody = await change402.challenge.json();
  assert.equal(changeBody.offerId, originalOfferId);
  assert.deepEqual(decodeJcsB64(changeBody.challenge.request).changeFrom, {
    fromSubId: `0x${"d".repeat(64)}`,
    effectiveAt: "immediate",
  });
  const changed = await changeHandler(new Request("http://test/subscription", {
    headers: { authorization: serializeCredential({
      challenge: {
        ...changeBody.challenge,
        request: encodeJcsB64({
          ...decodeJcsB64(changeBody.challenge.request),
          termsDeadline: 2_100_000_000,
          salt: `0x${"e".repeat(64)}`,
          permitHash: `0x${"f".repeat(64)}`,
        }),
      },
      payload,
    }) },
  }));
  assert.equal(changed.receipt.status, "success");
  assert.equal((await store.get(originalOfferId)).detail.planId, changedPlanId);

  const secondChangedPlanId = keccak256(toHex("second_changed_plan"));
  const secondChangeHandler = accessor.handle({
    ...base,
    plan: { id: secondChangedPlanId, tier: 3 },
    changeFrom: {
      offerId: originalOfferId,
      fromSubId: `0x${"d".repeat(64)}`,
      effectiveAt: "immediate",
    },
  });
  const second402 = await secondChangeHandler(new Request("http://test/subscription"));
  const secondBody = await second402.challenge.json();
  const secondChanged = await secondChangeHandler(new Request("http://test/subscription", {
    headers: { authorization: serializeCredential({
      challenge: {
        ...secondBody.challenge,
        request: encodeJcsB64({
          ...decodeJcsB64(secondBody.challenge.request),
          termsDeadline: 2_100_000_000,
          salt: `0x${"1".repeat(64)}`,
          permitHash: `0x${"2".repeat(64)}`,
        }),
      },
      payload,
    }) },
  }));

  assert.equal(secondChanged.receipt.status, "success");
  assert.equal(settleCalls, 3, "create plus two distinct signed changes must reach the Facilitator");
  assert.equal((await store.get(originalOfferId)).detail.planId, secondChangedPlanId);
});
