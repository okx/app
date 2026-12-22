import test from "node:test";
import assert from "node:assert/strict";
import { charge, decodeReceipt, upto, MemoryOfferStore, readOfferId, serializeCredential } from "../dist/index.js";

const address = (digit) => `0x${digit.repeat(40)}`;
const payer = address("1"), currency = address("2"), recipient = address("3");
const hash = `0x${"a".repeat(64)}`;
const signature = `0x${"b".repeat(130)}`;
const url = "http://seller.test/paid";
const context = () => ({ realm: "seller.test", store: new MemoryOfferStore(),
  pollPending: false, pollIntervalMs: 0, pollMaxAttempts: 1 });
const receipt = (intent = "charge", status = "success", settledAmount = "1") => ({
  protocol: "app/1", method: "evm", intent, payer, success: status !== "failed", status,
  settledAmount, reference: hash, timestamp: new Date().toISOString(),
});

async function chargeFixture(saClient) {
  const handler = charge({ saClient }).bind(context())({ amount: "1", currency, recipient, chainId: 196,
    methodDetails: { chainId: 196, acceptedTypes: ["authorization"] } });
  const { challenge } = await (await handler(new Request(url))).challenge.json();
  const authorization = serializeCredential({ challenge, payload: { type: "authorization",
    from: payer, to: recipient, value: "1", validAfter: "0", validBefore: "9999999999",
    nonce: hash, signature } });
  return { challenge, send: () => handler(new Request(url, { headers: { authorization } })) };
}

test("charge verifies before settlement and concurrent/terminal replay does not verify or settle again", async () => {
  const events = [];
  let verifiedRequest;
  const f = await chargeFixture({
    async verify(request) { events.push("verify"); verifiedRequest = structuredClone(request); return { valid: true }; },
    async settle(request) { events.push("settle"); assert.deepEqual(request, verifiedRequest); return receipt(); },
  });
  const [first, concurrent] = await Promise.all([f.send(), f.send()]);
  assert.equal(first.receipt.status, "success");
  assert.deepEqual(concurrent.receipt, first.receipt);
  assert.deepEqual((await f.send()).receipt, first.receipt);
  assert.deepEqual(events, ["verify", "settle"]);
});

test("charge rejected verification never submits settlement", async () => {
  let verifies = 0;
  const f = await chargeFixture({
    async verify() { verifies++; return { valid: false, errorReason: "insufficient_balance", errorMessage: "private details" }; },
    async settle() { assert.fail("rejected verification must not settle"); },
  });
  assert.equal(verifies, 0, "issuing a challenge is not a verification request");
  await assert.rejects(f.send(), {
    reason: "insufficient_balance", message: "insufficient_balance", retriable: true,
  });
  assert.equal(verifies, 1);
});

test("charge verification transport failure never submits settlement", async () => {
  const f = await chargeFixture({
    async verify() { throw new Error("verification unavailable"); },
    async settle() { assert.fail("unavailable verification must not settle"); },
  });
  await assert.rejects(f.send(), /verification unavailable/);
});

test("charge pending replay only reads status, without another verification or settlement", async () => {
  const events = [];
  const f = await chargeFixture({
    async verify() { events.push("verify"); return { valid: true }; },
    async settle() { events.push("settle"); return receipt("charge", "pending"); },
    async getOffer(offerId) { events.push("status"); return { ...receipt(), offerId }; },
  });
  assert.equal((await f.send()).receipt.status, "pending");
  assert.equal((await f.send()).receipt.status, "success");
  assert.deepEqual(events, ["verify", "settle", "status"]);
});

test("charge keeps accepted prepayment when later business returns 500, without automatic refund", async () => {
  const events = [];
  const f = await chargeFixture({
    async verify() { events.push("verify"); return { valid: true }; },
    async settle() { events.push("settle"); return receipt(); },
    async refund() { assert.fail("business failure must not automatically refund"); },
  });
  const paid = await f.send();
  assert.equal(paid.receipt.status, "success");
  const response = paid.withReceipt(new Response("business unavailable", { status: 500 }));
  assert.equal(response.status, 500);
  assert.ok(response.headers.has("Payment-Receipt"));
  assert.equal((await f.send()).receipt.status, "success");
  assert.deepEqual(events, ["verify", "settle"]);
});

for (const actual of ["0", "-1", "1", "3", "900719925474099312345"]) {
  test(`upto forwards actual=${actual} unchanged and preserves the Facilitator's result`, async () => {
    const events = [];
    const positive = BigInt(actual) > 0n;
    const settledAmount = positive ? (BigInt(actual) > 2n ? "2" : actual) : "0";
    const expected = { ...receipt("upto", positive ? "success" : "failed", settledAmount),
      ...(!positive ? { errorReason: "invalid_params", errorMessage: "actualAmount must be > 0" } : {}) };
    const handler = upto({ saClient: {
      async verify() { events.push("verify"); return { valid: true }; },
      async settle(request) { events.push("settle"); assert.equal(request.actualAmount, actual); return expected; },
    } }).bind(context())({ amount: "2", currency, recipient, chainId: 196,
      methodDetails: { chainId: 196, acceptedTypes: ["permit2"], permit2: {
        permit2Address: address("4"), spender: address("5"), facilitator: address("6"), eip712Domain: {},
      } }, measure() { events.push("measure"); return actual; } });
    const { challenge } = await (await handler(new Request(url))).challenge.json();
    const authorization = serializeCredential({ challenge, payload: { type: "permit2", from: payer,
      token: currency, amount: "2", spender: address("5"), nonce: "1", deadline: "9999999999",
      witness: { to: recipient, facilitator: address("6"), validAfter: "0" }, signature } });
    const send = () => handler(new Request(url, { headers: { authorization } }));
    const result = await send();
    assert.deepEqual(result.receipt, { ...expected, offerId: readOfferId(challenge.opaque),
      ...(!positive ? { errorMessage: "invalid_params" } : {}) });
    assert.equal(result.withReceipt(new Response("resource")).status, positive ? 200 : 402);
    assert.deepEqual((await send()).receipt, result.receipt);
    assert.deepEqual(events, ["verify", "measure", "settle"]);
  });
}

test("failed payment and replay omit upstream text from the body and Payment-Receipt", async () => {
  let calls = 0;
  const f = await chargeFixture({
    async verify() { return { valid: true }; },
    async settle() {
      calls++;
      return { ...receipt("charge", "failed"), errorReason: "private reason",
        errorMessage: "private details", msg: "private msg", error_message: "private alias" };
    },
  });
  for (const result of [await f.send(), await f.send()]) {
    const response = result.withReceipt(new Response("protected resource"));
    assert.equal(response.status, 402);
    const header = decodeReceipt(response.headers.get("Payment-Receipt"));
    assert.equal(header.errorReason, "internal_error");
    assert.equal(header.errorMessage, "internal_error");
    assert.deepEqual((await response.json()).receipt, header);
    assert.doesNotMatch(JSON.stringify(header), /private|protected resource/);
  }
  assert.equal(calls, 1);
});
