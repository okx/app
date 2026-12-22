import test from "node:test";
import assert from "node:assert/strict";
import { privateKeyToAccount } from "viem/accounts";
import {
  charge,
  session,
  subscription,
  MemoryOfferStore,
  serializeCredential,
  decodeJcsB64,
  encodeJcsB64,
} from "../dist/index.js";

/**
 * Regression guard for a real bug caught during live E2E testing: the
 * backend's `success` field means "this /settle call was accepted for
 * processing", which can be `true` while `status` is still `pending` (not
 * yet terminal on-chain). Everywhere in the SDK that used to gate on
 * `receipt.success` instead of `receipt.status === "success"` would release
 * protected content, or activate local channel/subscription state, on a
 * settlement that was NOT actually final yet — observed live as
 * "HTTP 200 + business content returned, Payment-Receipt still pending".
 */

const CHANNEL_CONTRACT = "0x4444444444444444444444444444444444444444";
const CHAIN_ID = 196;
const CURRENCY = "0x5555555555555555555555555555555555555555";
const payer = privateKeyToAccount(`0x${"1".repeat(64)}`);
const seller = privateKeyToAccount(`0x${"9".repeat(64)}`);

function makeCtx() {
  return {
    realm: "test.merchant",
    store: new MemoryOfferStore(),
    pollPending: false,
    pollIntervalMs: 1,
    pollMaxAttempts: 1,
  };
}

function pendingButAcceptedSaClient() {
  return {
    async verify() { return { valid: true }; },
    async settle() {
      // Exactly the shape observed live: success=true (accepted), but the
      // settlement is not yet terminal.
      return {
        success: true,
        status: "pending",
        protocol: "app/1",
        method: "evm",
        intent: "charge",
        payer: payer.address.toLowerCase(),
        settledAmount: "1",
        timestamp: new Date().toISOString(),
      };
    },
  };
}

test("withReceipt fails closed to 402 when status=pending even though success=true", async () => {
  const ctx = makeCtx();
  const accessor = charge({ saClient: pendingButAcceptedSaClient() }).bind(ctx);
  const handler = accessor({
    amount: "1",
    currency: CURRENCY,
    recipient: seller.address.toLowerCase(),
    chainId: CHAIN_ID,
    methodDetails: { chainId: CHAIN_ID, acceptedTypes: ["authorization"] },
  });

  const res1 = await handler(new Request("http://test/paid-resource"));
  assert.equal(res1.status, 402);
  const { challenge } = await res1.challenge.json();

  const authHeader = serializeCredential({
    challenge,
    payload: {
      type: "authorization",
      from: payer.address.toLowerCase(),
      to: seller.address.toLowerCase(),
      value: "1",
      validAfter: "0",
      validBefore: "9999999999",
      nonce: `0x${"a".repeat(64)}`,
      signature: `0x${"b".repeat(130)}`,
    },
  });

  const result = await handler(new Request("http://test/paid-resource", { headers: { authorization: authHeader } }));
  assert.equal(result.status, 200); // settleCredential's own status is always 200
  assert.equal(result.receipt.status, "pending");
  assert.equal(result.receipt.success, true); // the exact trap: success=true, status=pending

  const wireResponse = result.withReceipt(Response.json({ data: "should NOT be visible while pending" }));
  assert.equal(wireResponse.status, 402, "content must not be released while status is pending, regardless of success");
  assert.doesNotMatch(await wireResponse.text(), /should NOT be visible/);
});

test("session open does not activate channel state (for meterVoucher) when status=pending", async () => {
  const ctx = makeCtx();
  const saClient = {
    async settle() {
      return {
        success: true,
        status: "pending",
        protocol: "app/1",
        method: "evm",
        intent: "session",
        payer: payer.address.toLowerCase(),
        settledAmount: "2",
        timestamp: new Date().toISOString(),
      };
    },
  };
  const accessor = session({ saClient, signer: seller }).bind(ctx);
  const handler = accessor.handle({
    amount: "2",
    currency: CURRENCY,
    recipient: seller.address.toLowerCase(),
    channelContract: CHANNEL_CONTRACT,
    chainId: CHAIN_ID,
    methodDetails: { chainId: CHAIN_ID, acceptedTypes: ["authorization"] },
  });

  const res1 = await handler(new Request("http://test/session"));
  const { challenge } = await res1.challenge.json();
  const channelId = `0x${"c".repeat(64)}`;
  const openHeader = serializeCredential({
    challenge,
    payload: {
      action: "open",
      type: "authorization",
      channelId,
      authorization: {
        from: payer.address.toLowerCase(),
        to: CHANNEL_CONTRACT,
        value: "2",
        validAfter: "0",
        validBefore: "9999999999",
        nonce: `0x${"a".repeat(64)}`,
      },
      signature: `0x${"b".repeat(130)}`,
      salt: `0x${"d".repeat(64)}`,
    },
  });
  const openResult = await handler(new Request("http://test/session", { headers: { authorization: openHeader } }));
  assert.equal(openResult.receipt.status, "pending");

  // Because open never reached status=success, the channel must NOT be
  // considered opened — meterVoucher must fail closed, not silently accept
  // a voucher against a deposit that was never confirmed.
  await assert.rejects(
    accessor.meterVoucher(
      serializeCredential({ challenge, payload: { action: "voucher", channelId, cumulativeAmount: "1", voucherSignature: `0x${"e".repeat(130)}` } }),
      "1",
    ),
    (error) => error.reason === "offer_not_found",
  );
});

test("subscription create does not activate the local scheduler when status=pending", async () => {
  const ctx = makeCtx();
  const saClient = {
    async capabilities() {
      return { protocol: "app/1", methods: { evm: { chains: [CHAIN_ID], permit2Address: "0x0000000000000000000000000000000000000000", feePayer: true, facilitator: "0x7031aa09e51501e86f0de032150060d9504c463a" } }, intents: {} };
    },
    async settle() {
      return {
        success: true,
        status: "pending",
        protocol: "app/1",
        method: "evm",
        intent: "subscription",
        payer: payer.address.toLowerCase(),
        settledAmount: "1",
        timestamp: new Date().toISOString(),
      };
    },
  };
  const accessor = subscription({ saClient }).bind(ctx);
  const handler = accessor.handle({
    amount: "1",
    currency: CURRENCY,
    recipient: seller.address.toLowerCase(),
    subscriptionContract: "0x3333333333333333333333333333333333333333",
    chainId: CHAIN_ID,
    periodMode: "fixed_seconds",
    periodSec: 300,
    maxPeriods: 2,
    plan: { id: `0x${"a".repeat(64)}`, tier: 1 },
    // Omitted deliberately: exercises the default "0" wire sentinel path.
    methodDetails: { chainId: CHAIN_ID, acceptedTypes: ["permit2"] },
  });

  const res1 = await handler(new Request("http://test/subscription", { method: "POST" }));
  const { challenge } = await res1.challenge.json();
  const mandateHeader = serializeCredential({
    challenge: { ...challenge, request: encodeJcsB64({
      ...decodeJcsB64(challenge.request),
      termsDeadline: 9999999999,
      salt: `0x${"d".repeat(64)}`,
      permitHash: `0x${"e".repeat(64)}`,
    }) },
    payload: {
      from: payer.address.toLowerCase(),
      token: CURRENCY,
      allowance: "2",
      spender: "0x3333333333333333333333333333333333333333",
      nonce: 1,
      expiration: 9999999999,
      sigDeadline: 9999999999,
      signature: `0x${"b".repeat(130)}`,
      termsSignature: `0x${"c".repeat(130)}`,
    },
  });
  const createResult = await handler(new Request("http://test/subscription", { method: "POST", headers: { authorization: mandateHeader } }));
  assert.equal(createResult.receipt.status, "pending");

  // The local due-charge scheduler must not consider this subscription
  // active — runDueCharges must not attempt to charge a period that was
  // never confirmed as created.
  const due = await accessor.due();
  assert.deepEqual(due, []);
});
