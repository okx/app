import test from "node:test";
import assert from "node:assert/strict";
import {
  buildChallengeHeader,
  buildOpaque,
  canonicalize,
  computeChallengeId,
  encodeJcsB64,
  parseChallengeHeader,
  parseCredential,
  serializeCredential,
  verifyChallengeId,
  issueChallenge,
  settleCredential,
  MemoryOfferStore,
  readOfferId,
} from "../dist/index.js";

test("credential errors omit the Authorization header and decoder input", () => {
  const malformed = Buffer.from("not-json-input").toString("base64url");
  for (const value of ["Unsupported example", "Authorization: Unsupported example", "Payment %", `Payment ${malformed}`]) {
    assert.throws(() => parseCredential(value), { message: "Invalid Payment credential" });
  }
});

test("JCS encoding is independent of object key insertion order", () => {
  const a = { orderId: "order_123", offerId: "550e8400" };
  const b = { offerId: "550e8400", orderId: "order_123" };
  assert.equal(canonicalize(a), canonicalize(b));
  assert.equal(encodeJcsB64(a), "eyJvZmZlcklkIjoiNTUwZTg0MDAiLCJvcmRlcklkIjoib3JkZXJfMTIzIn0");
});

test("challenge id matches the Rust HMAC tuple", async () => {
  const challenge = {
    id: "",
    realm: "api.merchant.com",
    protocol: "app/1",
    method: "evm",
    intent: "charge",
    expires: "2026-07-10T12:05:00Z",
    request: "eyJhbW91bnQiOiIxMDAwMDAwIn0",
    opaque: "eyJvZmZlcklkIjoibzEifQ",
  };
  challenge.id = await computeChallengeId("seller-secret", challenge);
  assert.equal(challenge.id, "HJNfZhIRzugbL2nl8Vkvvi0CNlurg9fKm_VYjlFY_Mk");
  assert.equal(await verifyChallengeId("seller-secret", challenge), true);
  assert.equal(await verifyChallengeId("seller-secret", { ...challenge, realm: "evil.test" }), false);
});

test("challenge and lowercase credential headers round-trip", () => {
  const challenge = {
    id: "offer-1",
    realm: "merchant.test",
    protocol: "app/1",
    method: "evm",
    intent: "charge",
    expires: "2099-01-01T00:00:00Z",
    request: encodeJcsB64({ amount: "10" }),
    opaque: buildOpaque({ offerId: "offer-1" }),
  };
  assert.deepEqual(parseChallengeHeader(buildChallengeHeader(challenge)), challenge);
  const header = serializeCredential({ challenge, source: "did:pkh:eip155:196:0xabc", payload: { type: "hash" } });
  assert.deepEqual(parseCredential(header.replace(/^Payment/, "payment")).challenge, challenge);
});

test("seller runtime supports challenge-key rotation, rejects tampering, and replays success", async () => {
  const ctx = {
    realm: "merchant.test",
    secretKey: "challenge-secret",
    store: new MemoryOfferStore(),
    pollPending: false,
    pollIntervalMs: 1,
    pollMaxAttempts: 1,
  };
  const offered = { amount: "10", currency: "token", methodDetails: { chainId: 196 } };
  const issued = await issueChallenge(ctx, "charge", offered);
  const { challenge } = await issued.challenge.json();
  ctx.secretKey = "rotated-challenge-secret";
  ctx.previousSecretKeys = ["challenge-secret"];
  let calls = 0;
  const saClient = {
    async settle() {
      calls++;
      return {
        success: true,
        status: "success",
        protocol: "app/1",
        method: "evm",
        intent: "charge",
        offerId: readOfferId(challenge.opaque),
        payer: "0xbuyer",
        settledAmount: "10",
        timestamp: new Date().toISOString(),
      };
    },
  };
  const authorization = serializeCredential({ challenge, payload: { type: "authorization" } });
  const settled = await settleCredential({
    ctx,
    saClient,
    authorization,
    intent: "charge",
    authoritativeRequest: offered,
  });
  assert.equal(settled.receipt.success, true);
  const replay = await settleCredential({ ctx, saClient, authorization, intent: "charge", authoritativeRequest: offered });
  assert.deepEqual(replay.receipt, settled.receipt);
  assert.equal(calls, 1, "terminal replay must not call the Facilitator again");

  const second = await issueChallenge(ctx, "charge", offered);
  const secondChallenge = (await second.challenge.json()).challenge;
  const forged = serializeCredential({
    challenge: { ...secondChallenge, request: encodeJcsB64({ ...offered, amount: "1" }) },
    payload: {},
  });
  await assert.rejects(
    settleCredential({ ctx, saClient, authorization: forged, intent: "charge", authoritativeRequest: offered }),
    (error) => error.reason === "signature_invalid",
  );
});

test("failed credential replay is stable and concurrent identical submissions settle once", async () => {
  const ctx = {
    realm: "merchant.test",
    secretKey: "challenge-secret",
    store: new MemoryOfferStore(),
    pollPending: false,
    pollIntervalMs: 1,
    pollMaxAttempts: 1,
  };
  const offered = { amount: "10", currency: "token", methodDetails: { chainId: 196 } };
  const issued = await issueChallenge(ctx, "charge", offered);
  const { challenge } = await issued.challenge.json();
  const authorization = serializeCredential({ challenge, payload: { type: "authorization" } });
  let calls = 0;
  const failedClient = {
    async settle() {
      calls++;
      await new Promise((resolve) => setTimeout(resolve, 5));
      return {
        success: false,
        status: "failed",
        protocol: "app/1",
        method: "evm",
        intent: "charge",
        offerId: readOfferId(challenge.opaque),
        timestamp: new Date().toISOString(),
        errorReason: "signature_invalid",
      };
    },
  };
  const submit = () => settleCredential({
    ctx,
    saClient: failedClient,
    authorization,
    intent: "charge",
    authoritativeRequest: offered,
  });
  const [first, concurrent] = await Promise.all([submit(), submit()]);
  const replay = await submit();
  assert.deepEqual(concurrent.receipt, first.receipt);
  assert.deepEqual(replay.receipt, first.receipt);
  assert.equal(calls, 1);
});

test("pending credential replay queries offer status without resubmitting settlement", async () => {
  const ctx = {
    realm: "merchant.test",
    secretKey: "challenge-secret",
    store: new MemoryOfferStore(),
    pollPending: false,
    pollIntervalMs: 1,
    pollMaxAttempts: 1,
  };
  const offered = { amount: "10", currency: "token", methodDetails: { chainId: 196 } };
  const issued = await issueChallenge(ctx, "charge", offered);
  const { challenge } = await issued.challenge.json();
  const authorization = serializeCredential({ challenge, payload: { type: "authorization" } });
  const resignedAuthorization = serializeCredential({
    challenge,
    payload: { type: "authorization", nonce: `0x${"9".repeat(64)}` },
  });
  let settleCalls = 0;
  let statusCalls = 0;
  const saClient = {
    async settle() {
      settleCalls++;
      return {
        success: true,
        status: "pending",
        protocol: "app/1",
        method: "evm",
        intent: "charge",
        payer: "0xbuyer",
        settledAmount: "10",
        reference: `0x${"8".repeat(64)}`,
        timestamp: new Date().toISOString(),
      };
    },
    async getOffer() {
      statusCalls++;
      return { status: "success", settledAmount: "10" };
    },
  };

  const first = await settleCredential({
    ctx,
    saClient,
    authorization,
    intent: "charge",
    authoritativeRequest: offered,
    attemptId: "charge:pay",
  });
  await assert.rejects(settleCredential({
    ctx, saClient, authorization: resignedAuthorization, intent: "charge",
    authoritativeRequest: offered, attemptId: "charge:pay",
  }), /original payment attempt/);
  const resumed = await settleCredential({
    ctx,
    saClient,
    authorization,
    intent: "charge",
    authoritativeRequest: offered,
    attemptId: "charge:pay",
  });
  const cached = await settleCredential({
    ctx,
    saClient,
    authorization,
    intent: "charge",
    authoritativeRequest: offered,
    attemptId: "charge:pay",
  });

  assert.equal(first.receipt.status, "pending");
  assert.equal(resumed.receipt.status, "success");
  assert.deepEqual(cached.receipt, resumed.receipt);
  assert.equal(settleCalls, 1, "only the original credential may resume; no replay POSTs again");
  assert.equal(statusCalls, 1, "pending replay must recover through GET /offer");
});

test("pending credential remains recoverable after its challenge expires", async () => {
  const realNow = Date.now;
  let now = Date.parse("2026-09-30T00:00:00.000Z");
  Date.now = () => now;
  try {
    const ctx = {
      realm: "merchant.test",
      secretKey: "challenge-secret",
      store: new MemoryOfferStore(),
      pollPending: false,
      pollIntervalMs: 1,
      pollMaxAttempts: 1,
    };
    const offered = { amount: "10", currency: "token", methodDetails: { chainId: 196 } };
    const issued = await issueChallenge(ctx, "charge", offered, { expiresInSec: 1 });
    const { challenge } = await issued.challenge.json();
    const authorization = serializeCredential({ challenge, payload: { type: "authorization" } });
    let settleCalls = 0;
    let statusCalls = 0;
    const saClient = {
      async settle() {
        settleCalls++;
        return {
          success: true,
          status: "pending",
          protocol: "app/1",
          method: "evm",
          intent: "charge",
          payer: "0xbuyer",
          settledAmount: "10",
          reference: `0x${"8".repeat(64)}`,
          timestamp: new Date(now).toISOString(),
        };
      },
      async getOffer() {
        statusCalls++;
        return { status: "success", settledAmount: "10" };
      },
    };

    const first = await settleCredential({
      ctx,
      saClient,
      authorization,
      intent: "charge",
      authoritativeRequest: offered,
      attemptId: "charge:pay",
    });
    now += 2_000;
    const resumed = await settleCredential({
      ctx,
      saClient,
      authorization,
      intent: "charge",
      authoritativeRequest: offered,
      attemptId: "charge:pay",
    });

    assert.equal(first.receipt.status, "pending");
    assert.equal(resumed.receipt.status, "success");
    assert.equal(settleCalls, 1, "expired recovery must not POST /settle again");
    assert.equal(statusCalls, 1, "expired recovery must use GET /offer");
  } finally {
    Date.now = realNow;
  }
});
