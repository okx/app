import test from "node:test";
import assert from "node:assert/strict";
import { privateKeyToAccount } from "viem/accounts";
import { session, MemoryOfferStore, serializeCredential, signVoucher, readOfferId, attachReceipt, decodeReceipt } from "../dist/index.js";

const CHANNEL_CONTRACT = "0x4444444444444444444444444444444444444444";
const CHAIN_ID = 196;
const CURRENCY = "0x5555555555555555555555555555555555555555";
const payer = privateKeyToAccount(`0x${"1".repeat(64)}`);
const attacker = privateKeyToAccount(`0x${"2".repeat(64)}`);
const seller = privateKeyToAccount(`0x${"9".repeat(64)}`);

function makeCtx(secretKey, store = new MemoryOfferStore(), previousSecretKeys = []) {
  return {
    realm: "test.merchant",
    store,
    pollPending: false,
    pollIntervalMs: 1,
    pollMaxAttempts: 1,
    ...(secretKey ? { secretKey } : {}),
    ...(previousSecretKeys.length > 0 ? { previousSecretKeys } : {}),
  };
}

function fakeSaClient(settledAmount = "1000000") {
  return {
    calls: [],
    async settle(req) {
      this.calls.push(req);
      return {
        success: true,
        status: "success",
        protocol: "app/1",
        method: "evm",
        intent: "session",
        payer: payer.address.toLowerCase(),
        settledAmount,
        timestamp: new Date().toISOString(),
      };
    },
  };
}

function buildAccessor(saClient, secretKey, store, previousSecretKeys) {
  const ctx = makeCtx(secretKey, store, previousSecretKeys);
  const accessor = session({ saClient, signer: seller }).bind(ctx);
  const handler = accessor.handle({
    amount: "1000000",
    currency: CURRENCY,
    recipient: seller.address.toLowerCase(),
    channelContract: CHANNEL_CONTRACT,
    chainId: CHAIN_ID,
    methodDetails: { chainId: CHAIN_ID, acceptedTypes: ["authorization"] },
  });
  return { ctx, accessor, handler };
}

class RacyOfferStore {
  offers = new Map();
  tails = new Map();

  async get(offerId) {
    return this.offers.get(offerId);
  }

  async update(offerId, fn) {
    const snapshot = this.offers.get(offerId);
    await new Promise((resolve) => setTimeout(resolve, 5));
    const next = fn(snapshot);
    this.offers.set(offerId, next);
    return next;
  }

  async list() {
    return [...this.offers.values()];
  }

  async remove(offerId) {
    this.offers.delete(offerId);
  }

  async executeAtomically(offerId, fn) {
    const previous = this.tails.get(offerId) ?? Promise.resolve();
    let release;
    const gate = new Promise((resolve) => { release = resolve; });
    const tail = previous.then(() => gate);
    this.tails.set(offerId, tail);
    await previous;
    try {
      return await fn();
    } finally {
      release();
      if (this.tails.get(offerId) === tail) this.tails.delete(offerId);
    }
  }
}

async function issueChallenge(handler) {
  const res = await handler(new Request("http://test/session"));
  assert.equal(res.status, 402);
  const body = await res.challenge.json();
  return body.challenge;
}

async function openChannel(handler, challenge, channelId) {
  const payload = {
    action: "open",
    type: "authorization",
    channelId,
    authorization: {
      from: payer.address.toLowerCase(),
      to: CHANNEL_CONTRACT,
      value: "1000000",
      validAfter: "0",
      validBefore: "9999999999",
      nonce: `0x${"a".repeat(64)}`,
    },
    signature: `0x${"b".repeat(130)}`,
    salt: `0x${"d".repeat(64)}`,
  };
  const header = serializeCredential({ challenge, payload });
  const res = await handler(new Request("http://test/session", { headers: { authorization: header } }));
  assert.equal(res.status, 200);
  assert.equal(res.receipt.success, true);
  return res;
}

test("meterVoucher accepts a voucher signed by the channel's payer after open", async () => {
  const { accessor, handler } = buildAccessor(fakeSaClient());
  const channelId = `0x${"c".repeat(64)}`;
  const challenge = await issueChallenge(handler);
  await openChannel(handler, challenge, channelId);

  const voucherSignature = await signVoucher(payer, {
    channelContract: CHANNEL_CONTRACT,
    chainId: CHAIN_ID,
    channelId,
    cumulativeAmount: "100000",
  });
  const voucherHeader = serializeCredential({
    challenge,
    payload: { action: "voucher", channelId, cumulativeAmount: "100000", voucherSignature },
  });
  const outcome = await accessor.meterVoucher(voucherHeader, "1000");
  assert.equal(outcome.units, 1);
  assert.equal(outcome.spent, "1000");
  assert.equal(outcome.cumulative, "100000");
});

test("meterVoucher debits and returns a per-use off-chain receipt for each accepted voucher access", async () => {
  const client = fakeSaClient();
  const { ctx, accessor, handler } = buildAccessor(client);
  const channelId = `0x${"c".repeat(64)}`;
  const challenge = await issueChallenge(handler);
  await openChannel(handler, challenge, channelId);
  const voucherSignature = await signVoucher(payer, {
    channelContract: CHANNEL_CONTRACT,
    chainId: CHAIN_ID,
    channelId,
    cumulativeAmount: "2",
  });
  const voucherHeader = serializeCredential({
    challenge,
    payload: { action: "voucher", channelId, cumulativeAmount: "2", voucherSignature },
  });

  const first = await accessor.meterVoucher(voucherHeader, "1");
  const second = await accessor.meterVoucher(voucherHeader, "1");

  assert.equal(first.units, 1);
  assert.equal(second.units, 2);
  assert.equal(second.spent, "2");
  assert.equal(second.remaining, "0");
  for (const outcome of [first, second]) {
    assert.equal(outcome.receipt.protocol, "app/1");
    assert.equal(outcome.receipt.method, "evm");
    assert.equal(outcome.receipt.intent, "session");
    assert.equal(outcome.receipt.offerId, readOfferId(challenge.opaque));
    assert.equal(outcome.receipt.payer, payer.address.toLowerCase());
    assert.equal(outcome.receipt.status, "success");
    assert.equal(outcome.receipt.success, true);
    assert.equal(outcome.receipt.settledAmount, "1"); // Per-use debit, never cumulative or deposit.
    assert.equal(outcome.receipt.reference, undefined); // No new on-chain transaction.
    assert.ok(Number.isFinite(Date.parse(outcome.receipt.timestamp)));
    const response = attachReceipt(Response.json({ data: "offline resource", outcome }), outcome.receipt);
    assert.equal(response.status, 200);
    assert.deepEqual(decodeReceipt(response.headers.get("Payment-Receipt")), outcome.receipt);
    assert.deepEqual((await response.json()).outcome.receipt, outcome.receipt);
  }
  assert.equal(client.calls.length, 1); // Only OPEN; metering must never call settle.
  const record = await ctx.store.get(readOfferId(challenge.opaque));
  assert.equal(record.receipt.settledAmount, "1000000"); // Preserve accepted deposit evidence.
  await assert.rejects(accessor.meterVoucher(voucherHeader, "1"), /insufficient channel balance/);
  assert.equal((await ctx.store.get(readOfferId(challenge.opaque))).detail.units, 2);
  assert.equal(client.calls.length, 1);
});

test("meterVoucher requires a canonical positive decimal unit price", async () => {
  for (const invalidPrice of ["0", "-1", "0x1", "01", "+1"]) {
    const { accessor, handler } = buildAccessor(fakeSaClient());
    const channelId = `0x${"c".repeat(64)}`;
    const challenge = await issueChallenge(handler);
    await openChannel(handler, challenge, channelId);
    const voucherSignature = await signVoucher(payer, {
      channelContract: CHANNEL_CONTRACT,
      chainId: CHAIN_ID,
      channelId,
      cumulativeAmount: "10",
    });
    const voucherHeader = serializeCredential({
      challenge,
      payload: { action: "voucher", channelId, cumulativeAmount: "10", voucherSignature },
    });
    await assert.rejects(
      accessor.meterVoucher(voucherHeader, invalidPrice),
      (error) => error.reason === "invalid_params",
      `unitPrice=${invalidPrice} must fail closed`,
    );
  }
});

test("meterVoucher accepts an unexpired challenge signed by a configured previous key", async () => {
  const { ctx, accessor, handler } = buildAccessor(fakeSaClient(), "old-challenge-key");
  const channelId = `0x${"c".repeat(64)}`;
  const challenge = await issueChallenge(handler);
  await openChannel(handler, challenge, channelId);
  ctx.secretKey = "new-challenge-key";
  ctx.previousSecretKeys = ["old-challenge-key"];
  const voucherSignature = await signVoucher(payer, {
    channelContract: CHANNEL_CONTRACT,
    chainId: CHAIN_ID,
    channelId,
    cumulativeAmount: "1",
  });
  const voucherHeader = serializeCredential({
    challenge,
    payload: { action: "voucher", channelId, cumulativeAmount: "1", voucherSignature },
  });

  const outcome = await accessor.meterVoucher(voucherHeader, "1");
  assert.equal(outcome.spent, "1");
});

test("meterVoucher serializes concurrent debit decisions through the offer store", async () => {
  const store = new RacyOfferStore();
  const { accessor, handler } = buildAccessor(fakeSaClient(), undefined, store);
  const channelId = `0x${"c".repeat(64)}`;
  const challenge = await issueChallenge(handler);
  await openChannel(handler, challenge, channelId);
  const voucherSignature = await signVoucher(payer, {
    channelContract: CHANNEL_CONTRACT,
    chainId: CHAIN_ID,
    channelId,
    cumulativeAmount: "2",
  });
  const voucherHeader = serializeCredential({
    challenge,
    payload: { action: "voucher", channelId, cumulativeAmount: "2", voucherSignature },
  });

  const outcomes = await Promise.all([
    accessor.meterVoucher(voucherHeader, "1"),
    accessor.meterVoucher(voucherHeader, "1"),
  ]);

  assert.deepEqual(outcomes.map((outcome) => outcome.units).sort(), [1, 2]);
  assert.deepEqual(outcomes.map((outcome) => outcome.spent).sort(), ["1", "2"]);
});

test("meterVoucher rejects a voucher signed by someone other than the channel's payer (the regression)", async () => {
  const { accessor, handler } = buildAccessor(fakeSaClient());
  const channelId = `0x${"c".repeat(64)}`;
  const challenge = await issueChallenge(handler);
  await openChannel(handler, challenge, channelId);

  const forgedSignature = await signVoucher(attacker, {
    channelContract: CHANNEL_CONTRACT,
    chainId: CHAIN_ID,
    channelId,
    cumulativeAmount: "999000",
  });
  const forgedHeader = serializeCredential({
    challenge,
    payload: { action: "voucher", channelId, cumulativeAmount: "999000", voucherSignature: forgedSignature },
  });
  await assert.rejects(accessor.meterVoucher(forgedHeader, "1000"), (error) => error.reason === "signature_invalid");
});

test("meterVoucher rejects a voucher claiming more than the channel's locked deposit", async () => {
  const { accessor, handler } = buildAccessor(fakeSaClient("1000000"));
  const channelId = `0x${"c".repeat(64)}`;
  const challenge = await issueChallenge(handler);
  await openChannel(handler, challenge, channelId);

  const oversizedSignature = await signVoucher(payer, {
    channelContract: CHANNEL_CONTRACT,
    chainId: CHAIN_ID,
    channelId,
    cumulativeAmount: "2000000",
  });
  const oversizedHeader = serializeCredential({
    challenge,
    payload: { action: "voucher", channelId, cumulativeAmount: "2000000", voucherSignature: oversizedSignature },
  });
  await assert.rejects(accessor.meterVoucher(oversizedHeader, "1000"), (error) => error.reason === "invalid_params");
});

test("meterVoucher rejects a valid signature for a different channel under the same offer", async () => {
  const { accessor, handler } = buildAccessor(fakeSaClient());
  const openedChannelId = `0x${"c".repeat(64)}`;
  const otherChannelId = `0x${"e".repeat(64)}`;
  const challenge = await issueChallenge(handler);
  await openChannel(handler, challenge, openedChannelId);

  const signature = await signVoucher(payer, {
    channelContract: CHANNEL_CONTRACT,
    chainId: CHAIN_ID,
    channelId: otherChannelId,
    cumulativeAmount: "100000",
  });
  const header = serializeCredential({
    challenge,
    payload: { action: "voucher", channelId: otherChannelId, cumulativeAmount: "100000", voucherSignature: signature },
  });
  await assert.rejects(
    accessor.meterVoucher(header, "1000"),
    (error) => error.reason === "invalid_params" && /channelId/.test(error.message),
  );
});

test("meterVoucher fails closed for a channel that was never opened", async () => {
  const { accessor, handler } = buildAccessor(fakeSaClient());
  const challenge = await issueChallenge(handler); // no open() call
  const channelId = `0x${"e".repeat(64)}`;
  const signature = await signVoucher(payer, {
    channelContract: CHANNEL_CONTRACT,
    chainId: CHAIN_ID,
    channelId,
    cumulativeAmount: "1",
  });
  const header = serializeCredential({
    challenge,
    payload: { action: "voucher", channelId, cumulativeAmount: "1", voucherSignature: signature },
  });
  await assert.rejects(accessor.meterVoucher(header, "1"), (error) => error.reason === "offer_not_found");
});

test("meterVoucher rejects a non-monotonic (replayed/regressed) cumulativeAmount", async () => {
  const { accessor, handler } = buildAccessor(fakeSaClient());
  const channelId = `0x${"c".repeat(64)}`;
  const challenge = await issueChallenge(handler);
  await openChannel(handler, challenge, channelId);

  const sign = (amount) =>
    signVoucher(payer, { channelContract: CHANNEL_CONTRACT, chainId: CHAIN_ID, channelId, cumulativeAmount: amount });

  const first = await sign("100000");
  await accessor.meterVoucher(
    serializeCredential({ challenge, payload: { action: "voucher", channelId, cumulativeAmount: "100000", voucherSignature: first } }),
    "1000",
  );

  const regressed = await sign("50000");
  await assert.rejects(
    accessor.meterVoucher(
      serializeCredential({ challenge, payload: { action: "voucher", channelId, cumulativeAmount: "50000", voucherSignature: regressed } }),
      "1000",
    ),
    (error) => error.reason === "invalid_params",
  );
});

test("handle() rejects voucher/close credentials directly (they need Seller co-signature via settleVoucher/close)", async () => {
  const { handler } = buildAccessor(fakeSaClient());
  const channelId = `0x${"c".repeat(64)}`;
  const challenge = await issueChallenge(handler);
  await openChannel(handler, challenge, channelId);

  const closeHeader = serializeCredential({
    challenge,
    payload: { action: "close", channelId, cumulativeAmount: "100000", signature: "" },
  });
  await assert.rejects(
    handler(new Request("http://test/session", { headers: { authorization: closeHeader } })),
    (error) => error.reason === "invalid_params",
  );
});

test("closeFromCredential forwards a Buyer close credential with a Seller CloseAuthorization", async () => {
  const saClient = fakeSaClient();
  saClient.closeCalls = [];
  saClient.sessionClose = async function sessionClose(req) {
    this.closeCalls.push(req);
    return {
      success: true,
      status: "success",
      protocol: "app/1",
      method: "evm",
      intent: "session",
      payer: payer.address.toLowerCase(),
      settledAmount: "100000",
      offerId: req.offerId,
      timestamp: new Date().toISOString(),
    };
  };

  const { accessor, handler } = buildAccessor(saClient);
  const challenge = await issueChallenge(handler);
  const channelId = `0x${"c".repeat(64)}`;
  await openChannel(handler, challenge, channelId);
  const voucherSignature = await signVoucher(payer, {
    channelContract: CHANNEL_CONTRACT,
    chainId: CHAIN_ID,
    channelId,
    cumulativeAmount: "100000",
  });
  const closeHeader = serializeCredential({
    challenge,
    payload: { action: "close", channelId, cumulativeAmount: "100000", signature: voucherSignature },
  });

  const receipt = await accessor.closeFromCredential(closeHeader, {
    channelContract: CHANNEL_CONTRACT,
    chainId: CHAIN_ID,
    nonce: "123",
    deadline: "9999999999",
    syncSettle: true,
  });

  assert.equal(receipt.status, "success");
  assert.equal(saClient.closeCalls.length, 1);
  assert.equal(saClient.closeCalls[0].channelId, channelId);
  assert.equal(saClient.closeCalls[0].cumulativeAmount, "100000");
  assert.equal(saClient.closeCalls[0].voucherSignature, voucherSignature);
  assert.match(saClient.closeCalls[0].payeeSignature, /^0x[0-9a-f]{130}$/i);
  assert.equal(saClient.closeCalls[0].nonce, "123");
  assert.equal(saClient.closeCalls[0].deadline, "9999999999");
  assert.equal(saClient.closeCalls[0].syncSettle, true);
});

test("empty-signature close reuses the verified cached voucher without changing its amount", async () => {
  const client = fakeSaClient("3");
  const closeCalls = [];
  client.sessionClose = async (request) => {
    closeCalls.push(request);
    return { protocol: "app/1", method: "evm", intent: "session", offerId: request.offerId,
      success: true, status: "success", settledAmount: request.cumulativeAmount, timestamp: new Date().toISOString() };
  };
  const { ctx, accessor, handler } = buildAccessor(client);
  const challenge = await issueChallenge(handler);
  const channelId = `0x${"c".repeat(64)}`;
  await openChannel(handler, challenge, channelId);
  const voucherSignature = await signVoucher(payer, {
    channelContract: CHANNEL_CONTRACT, chainId: CHAIN_ID, channelId, cumulativeAmount: "2",
  });
  await accessor.meterVoucher(serializeCredential({ challenge,
    payload: { action: "voucher", channelId, cumulativeAmount: "2", voucherSignature } }), "1");
  const authorization = serializeCredential({ challenge,
    payload: { action: "close", channelId, cumulativeAmount: "2", signature: "" } });
  const input = { channelContract: CHANNEL_CONTRACT, chainId: CHAIN_ID, nonce: "123", deadline: "9999999999" };

  const receipt = await accessor.closeFromCredential(authorization, input);
  assert.equal(receipt.status, "success");
  assert.equal(closeCalls.length, 1);
  assert.equal(closeCalls[0].voucherSignature, voucherSignature);
  assert.equal(closeCalls[0].cumulativeAmount, "2");
  const record = await ctx.store.get(readOfferId(challenge.opaque));
  assert.equal(record.detail.lifecycle, "CLOSED");
  assert.equal(record.detail.settledOnChain, "2");
  assert.equal(record.detail.spent, "1");
  assert.equal(record.detail.units, 1);
  assert.deepEqual(await accessor.closeFromCredential(authorization, { ...input, nonce: "456" }), receipt);
  assert.equal(closeCalls.length, 1, "successful replay must not resubmit close");
});

for (const invalidCache of ["missing", "wrong amount", "wrong channel", "wrong offer", "wrong signer"]) {
  test(`empty-signature close rejects ${invalidCache} evidence before signing, freezing or posting`, async () => {
    const client = fakeSaClient("3");
    let posts = 0, signatures = 0;
    client.sessionClose = async () => { posts++; throw new Error("must not post"); };
    const { ctx, handler } = buildAccessor(client);
    const accessor = session({ saClient: client, signer: { ...seller,
      async signTypedData(...args) { signatures++; return seller.signTypedData(...args); },
    } }).bind(ctx);
    const challenge = await issueChallenge(handler);
    const channelId = `0x${"c".repeat(64)}`;
    await openChannel(handler, challenge, channelId);
    const offerId = readOfferId(challenge.opaque);
    if (invalidCache !== "missing") {
      const voucherChannel = invalidCache === "wrong channel" ? `0x${"e".repeat(64)}` : channelId;
      const amount = invalidCache === "wrong amount" ? "3" : "2";
      const voucherSignature = await signVoucher(invalidCache === "wrong signer" ? attacker : payer, {
        channelContract: CHANNEL_CONTRACT, chainId: CHAIN_ID, channelId: voucherChannel, cumulativeAmount: amount,
      });
      const otherChallenge = invalidCache === "wrong offer" ? await issueChallenge(handler) : challenge;
      await ctx.store.update(offerId, (record) => ({ ...record, detail: { ...record.detail,
        voucher: serializeCredential({ challenge: otherChallenge,
          payload: { action: "voucher", channelId: voucherChannel, cumulativeAmount: amount, voucherSignature } }),
      } }));
    }
    const authorization = serializeCredential({ challenge,
      payload: { action: "close", channelId, cumulativeAmount: "2", signature: "" } });
    await assert.rejects(accessor.closeFromCredential(authorization, {
      channelContract: CHANNEL_CONTRACT, chainId: CHAIN_ID, nonce: "123", deadline: "9999999999",
    }), (error) => ["invalid_params", "signature_invalid"].includes(error.reason));
    assert.equal(signatures, 0);
    assert.equal(posts, 0);
    const record = await ctx.store.get(offerId);
    assert.equal(record.detail.lifecycle ?? "OPEN", "OPEN");
    assert.equal(record.mutations?.["session:close"], undefined);
  });
}

for (const amount of ["0", "2"]) {
  test(`empty-signature close permits ${amount === "0" ? "unused" : "already settled"} channel without a voucher`, async () => {
    const client = fakeSaClient("3");
    const calls = [];
    client.sessionClose = async (request) => {
      calls.push(request);
      return { protocol: "app/1", method: "evm", intent: "session", success: true,
        status: "success", settledAmount: amount, timestamp: new Date().toISOString() };
    };
    const { ctx, accessor, handler } = buildAccessor(client);
    const challenge = await issueChallenge(handler);
    const channelId = `0x${"c".repeat(64)}`;
    await openChannel(handler, challenge, channelId);
    if (amount !== "0") await ctx.store.update(readOfferId(challenge.opaque), (record) => ({ ...record,
      detail: { ...record.detail, spent: amount, settledOnChain: amount } }));
    const authorization = serializeCredential({ challenge,
      payload: { action: "close", channelId, cumulativeAmount: amount, signature: "" } });
    assert.equal((await accessor.closeFromCredential(authorization, {
      channelContract: CHANNEL_CONTRACT, chainId: CHAIN_ID, nonce: "123", deadline: "9999999999",
    })).status, "success");
    assert.equal(calls.length, 1);
    assert.equal(calls[0].voucherSignature, "");
  });
}

test("closeFromCredential keeps the submitted cumulative amount when the terminal session projection is stale", async () => {
  const saClient = fakeSaClient();
  saClient.closeCalls = [];
  saClient.statusCalls = 0;
  saClient.sessionClose = async function sessionClose(req) {
    this.closeCalls.push(req);
    return {
      success: true,
      status: "pending",
      protocol: "app/1",
      method: "evm",
      intent: "session",
      payer: payer.address.toLowerCase(),
      settledAmount: "100000",
      offerId: req.offerId,
      reference: `0x${"8".repeat(64)}`,
      timestamp: new Date().toISOString(),
    };
  };
  saClient.getOffer = async function getOffer() {
    this.statusCalls++;
    return { status: "success", settledAmount: "0", reference: `0x${"8".repeat(64)}` };
  };

  const { accessor, handler } = buildAccessor(saClient);
  const challenge = await issueChallenge(handler);
  const channelId = `0x${"c".repeat(64)}`;
  await openChannel(handler, challenge, channelId);
  const voucherSignature = await signVoucher(payer, {
    channelContract: CHANNEL_CONTRACT, chainId: CHAIN_ID, channelId, cumulativeAmount: "100000",
  });
  await accessor.meterVoucher(serializeCredential({ challenge,
    payload: { action: "voucher", channelId, cumulativeAmount: "100000", voucherSignature } }), "1");
  const closeHeader = serializeCredential({
    challenge,
    payload: { action: "close", channelId, cumulativeAmount: "100000", signature: "" },
  });

  const first = await accessor.closeFromCredential(closeHeader, {
    channelContract: CHANNEL_CONTRACT,
    chainId: CHAIN_ID,
    nonce: "123",
    deadline: "9999999999",
    syncSettle: true,
  });
  const resumed = await accessor.closeFromCredential(closeHeader, {
    channelContract: CHANNEL_CONTRACT,
    chainId: CHAIN_ID,
    nonce: "456",
    deadline: "9999999999",
    syncSettle: true,
  });
  const cached = await accessor.closeFromCredential(closeHeader, {
    channelContract: CHANNEL_CONTRACT,
    chainId: CHAIN_ID,
    nonce: "789",
    deadline: "9999999999",
    syncSettle: true,
  });

  assert.equal(first.status, "pending");
  assert.equal(resumed.status, "success");
  assert.equal(resumed.settledAmount, "100000");
  assert.deepEqual(cached, resumed);
  assert.equal(saClient.closeCalls.length, 1, "pending replay must not POST /session/close again");
  assert.equal(saClient.statusCalls, 1, "pending replay must recover through GET /offer");
  assert.equal(saClient.closeCalls[0].nonce, "123", "later Seller nonces must be ignored");
});

test("closeFromCredential rejects a close credential whose Seller challenge binding was tampered", async () => {
  const saClient = fakeSaClient();
  saClient.sessionClose = async () => assert.fail("tampered close must not reach the Facilitator");
  const { accessor, handler } = buildAccessor(saClient, "challenge-secret");
  const challenge = await issueChallenge(handler);
  const channelId = `0x${"c".repeat(64)}`;
  const closeHeader = serializeCredential({
    challenge: { ...challenge, id: `0x${"f".repeat(64)}` },
    payload: { action: "close", channelId, cumulativeAmount: "0", signature: "" },
  });

  await assert.rejects(
    accessor.closeFromCredential(closeHeader, {
      channelContract: CHANNEL_CONTRACT,
      chainId: CHAIN_ID,
      nonce: "123",
      deadline: "9999999999",
      syncSettle: true,
    }),
    (error) => error.reason === "signature_invalid" && /binding/.test(error.message),
  );
});

test("open replay never resets spent/units or replaces the original signer", async () => {
  const client = fakeSaClient(); const { ctx, accessor, handler } = buildAccessor(client);
  const challenge = await issueChallenge(handler); const channelId = `0x${"c".repeat(64)}`;
  await openChannel(handler, challenge, channelId);
  const signature = await signVoucher(payer, { channelContract: CHANNEL_CONTRACT, chainId: CHAIN_ID, channelId, cumulativeAmount: "2" });
  const auth = serializeCredential({ challenge, payload: { action: "voucher", channelId, cumulativeAmount: "2", voucherSignature: signature } });
  await accessor.meterVoucher(auth, "1");
  const originalOpen = client.calls[0];
  const replay = serializeCredential({ challenge, payload: { ...originalOpen.payload, authorizedSigner: attacker.address.toLowerCase() } });
  await assert.rejects(handler(new Request("http://test/session", { headers: { authorization: replay } })), /original payment attempt/);
  await handler(new Request("http://test/session", { headers: { authorization: serializeCredential({ challenge, payload: originalOpen.payload }) } }));
  const state = (await ctx.store.list())[0].detail;
  assert.equal(state.spent, "1"); assert.equal(state.units, 1); assert.equal(state.signer, payer.address.toLowerCase());
  assert.equal(client.calls.length, 1); assert.equal((await accessor.meterVoucher(auth, "1")).spent, "2");
});

test("old topup replay cannot lower a newer deposit", async () => {
  const client = fakeSaClient("1"); let total = 1;
  client.settle = async function(req) { this.calls.push(req); if (req.payload.action === "topup") total++;
    return { protocol: "app/1", method: "evm", intent: "session", success: true, status: "success", settledAmount: String(total), timestamp: new Date().toISOString() }; };
  const { ctx, handler } = buildAccessor(client); const challenge = await issueChallenge(handler); const channelId = `0x${"c".repeat(64)}`;
  await openChannel(handler, challenge, channelId);
  const header = (salt) => serializeCredential({ challenge, payload: { action: "topup", channelId,
    type: "authorization", additionalDeposit: "1", topUpSalt: `0x${salt.repeat(64)}`,
    authorization: { from: payer.address.toLowerCase(), to: CHANNEL_CONTRACT, value: "1", validAfter: "0", validBefore: "9999999999", nonce: `0x${salt.repeat(64)}` },
    signature: `0x${"b".repeat(130)}` } });
  for (const auth of [header("a"), header("e"), header("a")]) await handler(new Request("http://test/session", { headers: { authorization: auth } }));
  assert.equal((await ctx.store.list())[0].detail.deposit, "3"); assert.equal(client.calls.length, 3);
});

test("close pending and success both freeze cached voucher consumption and new topup", async () => {
  for (const status of ["pending", "success"]) {
    const client = fakeSaClient(); client.sessionClose = async () => ({ protocol: "app/1", method: "evm", intent: "session", success: true, status,
      settledAmount: "2", timestamp: new Date().toISOString() });
    const { accessor, handler } = buildAccessor(client); const challenge = await issueChallenge(handler); const channelId = `0x${"c".repeat(64)}`;
    await openChannel(handler, challenge, channelId);
    const signature = await signVoucher(payer, { channelContract: CHANNEL_CONTRACT, chainId: CHAIN_ID, channelId, cumulativeAmount: "2" });
    const auth = serializeCredential({ challenge, payload: { action: "voucher", channelId, cumulativeAmount: "2", voucherSignature: signature } });
    await accessor.meterVoucher(auth, "1");
    await accessor.close({ offerId: readOfferId(challenge.opaque),
      channelId, cumulativeAmount: "2", voucherSignature: signature, channelContract: CHANNEL_CONTRACT, chainId: CHAIN_ID, nonce: "1", deadline: "9999999999" });
    await assert.rejects(accessor.meterVoucher(auth, "1"), /closing or closed/);
    const topup = serializeCredential({ challenge, payload: { action: "topup", type: "hash", channelId, additionalDeposit: "1", topUpSalt: `0x${"e".repeat(64)}`, hash: `0x${"f".repeat(64)}` } });
    await assert.rejects(handler(new Request("http://test/session", { headers: { authorization: topup } })), /closing|reconciliation/);
  }
});

test("minVoucherDelta applies only to a new voucher, not each prepaid resource access", async () => {
  const client = fakeSaClient(); const ctx = makeCtx();
  const accessor = session({ saClient: client, signer: seller, minVoucherDelta: "2" }).bind(ctx);
  const handler = accessor.handle({ amount: "1000000", currency: CURRENCY, recipient: seller.address,
    channelContract: CHANNEL_CONTRACT, chainId: CHAIN_ID, methodDetails: { chainId: CHAIN_ID, acceptedTypes: ["authorization"] } });
  const challenge = await issueChallenge(handler); const channelId = `0x${"c".repeat(64)}`; await openChannel(handler, challenge, channelId);
  const make = async (amount) => serializeCredential({ challenge, payload: { action: "voucher", channelId, cumulativeAmount: amount,
    voucherSignature: await signVoucher(payer, { channelContract: CHANNEL_CONTRACT, chainId: CHAIN_ID, channelId, cumulativeAmount: amount }) } });
  await assert.rejects(accessor.meterVoucher(await make("1"), "1"), /minVoucherDelta/);
  const auth = await make("2"); assert.equal((await accessor.meterVoucher(auth, "1")).units, 1);
  assert.equal((await accessor.meterVoucher(auth, "1")).units, 2);
});

test("mid-channel settle reuses its stable cumulative identity and preserves consumption", async () => {
  const client = fakeSaClient(); let settlementCalls = 0;
  const baseSettle = client.settle.bind(client);
  client.settle = async (request) => { if (request.payload.action === "voucher") { settlementCalls++; return {
    protocol: "app/1", method: "evm", intent: "session", success: true, status: "success", settledAmount: "2", timestamp: new Date().toISOString() }; }
    return baseSettle(request); };
  const { ctx, accessor, handler } = buildAccessor(client); const challenge = await issueChallenge(handler); const channelId = `0x${"c".repeat(64)}`;
  await openChannel(handler, challenge, channelId);
  const signature = await signVoucher(payer, { channelContract: CHANNEL_CONTRACT, chainId: CHAIN_ID, channelId, cumulativeAmount: "2" });
  const auth = serializeCredential({ challenge, payload: { action: "voucher", channelId, cumulativeAmount: "2", voucherSignature: signature } });
  await accessor.meterVoucher(auth, "1");
  const input = { authorization: auth, channelContract: CHANNEL_CONTRACT, chainId: CHAIN_ID, nonce: "1", deadline: "9999999999" };
  const first = await accessor.settleVoucher(input); const second = await accessor.settleVoucher({ ...input, nonce: "2" });
  assert.deepEqual(second, first); assert.equal(settlementCalls, 1);
  const state = (await ctx.store.list())[0].detail; assert.equal(state.spent, "1"); assert.equal(state.units, 1); assert.equal(state.settledOnChain, "2");
});

test("mid-channel settle lost response never signs or submits again", async () => {
  const client = fakeSaClient(); const baseSettle = client.settle.bind(client); let calls = 0;
  client.settle = async request => { if (request.payload.action === "voucher") { calls++; throw new Error("lost response"); } return baseSettle(request); };
  const { accessor, handler } = buildAccessor(client); const challenge = await issueChallenge(handler); const channelId = `0x${"c".repeat(64)}`;
  await openChannel(handler, challenge, channelId);
  const signature = await signVoucher(payer, { channelContract: CHANNEL_CONTRACT, chainId: CHAIN_ID, channelId, cumulativeAmount: "2" });
  const auth = serializeCredential({ challenge, payload: { action: "voucher", channelId, cumulativeAmount: "2", voucherSignature: signature } });
  await accessor.meterVoucher(auth, "1");
  const input = { authorization: auth, channelContract: CHANNEL_CONTRACT, chainId: CHAIN_ID, nonce: "1", deadline: "9999999999" };
  await assert.rejects(accessor.settleVoucher(input), /lost response/);
  await assert.rejects(accessor.settleVoucher({ ...input, nonce: "2" }), /unknown/); assert.equal(calls, 1);
});

test("pending settle recovers exactly its hash and preserves consumed capacity", async () => {
  const client = fakeSaClient(); const baseSettle = client.settle.bind(client); let calls = 0;
  const reference = `0x${"8".repeat(64)}`;
  client.settle = async request => { if (request.payload.action === "voucher") { calls++; return { protocol: "app/1", method: "evm",
    success: true, status: "pending", settledAmount: "2", reference, timestamp: new Date().toISOString() }; } return baseSettle(request); };
  client.getOffer = async () => ({ status: "success", reference, settledAmount: "0" });
  const { ctx, accessor, handler } = buildAccessor(client); const challenge = await issueChallenge(handler); const channelId = `0x${"c".repeat(64)}`;
  await openChannel(handler, challenge, channelId);
  const signature = await signVoucher(payer, { channelContract: CHANNEL_CONTRACT, chainId: CHAIN_ID, channelId, cumulativeAmount: "2" });
  const auth = serializeCredential({ challenge, payload: { action: "voucher", channelId, cumulativeAmount: "2", voucherSignature: signature } });
  await accessor.meterVoucher(auth, "1");
  const input = { authorization: auth, channelContract: CHANNEL_CONTRACT, chainId: CHAIN_ID, nonce: "1", deadline: "9999999999" };
  assert.equal((await accessor.settleVoucher(input)).status, "pending");
  assert.equal((await accessor.settleVoucher({ ...input, nonce: "2" })).status, "success"); assert.equal(calls, 1);
  const state = (await ctx.store.list())[0].detail; assert.equal(state.spent, "1"); assert.equal(state.units, 1); assert.equal(state.settledOnChain, "2");
});
