import test from "node:test";
import assert from "node:assert/strict";
import { encodeFunctionData, parseAbi, keccak256, toHex, hashTypedData } from "viem";
import { AppSaApiClient, createSubscriptionChangeReferenceResolver, scheduledChangeContext,
  buildSubscriptionTermsTypedData, subscriptionDomain, encodeJcsB64 } from "../dist/index.js";
import { reconcilePendingReceipt } from "../dist/server/index.js";

const a = (n) => `0x${n.repeat(40)}`, b = (n) => `0x${n.repeat(64)}`;
const contract = a("1"), subId = b("2"), hash = b("3"), oldHash = b("4"), blockHash = b("5"), relayer = a("6");
const cancelHash = b("8");
const terms = { payer: a("7"), merchant: a("8"), facilitator: a("9"), token: a("a"), amountPerPeriod: "1",
  periodSec: 1800, maxPeriods: 3, startAt: 0, initialChargePeriods: 0, initialChargeAmount: "0",
  termsDeadline: 2_100_000_000, permitHash: b("b"), salt: b("c"), planTier: 1,
  changeFromSubId: subId, changeEffectiveAt: 2, periodMode: 0 };
const newSubId = hashTypedData(buildSubscriptionTermsTypedData(subscriptionDomain(196, contract), terms));
const context = { action: "schedule", offerId: "change-evidence", subId, newSubId, chainId: 196, subscriptionContract: contract, planTier: 1 };
const ABI = parseAbi([
  "function scheduleDowngrade((address payer,address merchant,address facilitator,address token,uint160 amountPerPeriod,uint64 periodSec,uint32 maxPeriods,uint64 startAt,uint32 initialChargePeriods,uint160 initialChargeAmount,uint64 termsDeadline,bytes32 permitHash,bytes32 salt,uint8 planTier,bytes32 changeFromSubId,uint8 changeEffectiveAt,uint8 periodMode) terms,((address token,uint160 amount,uint48 expiration,uint48 nonce) details,address spender,uint256 sigDeadline) permit,bytes permitSig,bytes termsSig)",
  "function cancelPendingChange((bytes32 subId,bytes32 newSubId,bytes32 nonce,uint64 deadline,bytes signature) authorization)",
]);
function fixture(cancel = false) {
  const c = cancel ? { ...context, action: "cancel-pending", nonce: "1", deadline: 2_100_000_000 } : context;
  const input = cancel ? encodeFunctionData({ abi: ABI, functionName: "cancelPendingChange", args: [{ subId, newSubId, nonce: b("0").slice(0, -1) + "1", deadline: 2_100_000_000n, signature: "0x" + "d".repeat(130) }] })
    : encodeFunctionData({ abi: ABI, functionName: "scheduleDowngrade", args: [terms,
      { details: { token: terms.token, amount: 14n, expiration: 2_100_000_000, nonce: 1 }, spender: contract, sigDeadline: 2_100_000_000n },
      "0x" + "d".repeat(130), "0x" + "e".repeat(130)] });
  assert.equal(input.slice(0, 10), cancel ? "0xfb4a20fe" : "0xcd7af691", "verified 17-field deployed ABI selector");
  const topic = keccak256(toHex(cancel ? "PendingChangeCanceled(bytes32,address)" : "DowngradeScheduled(bytes32,bytes32,uint8)"));
  const log = { address: contract, topics: [topic, subId, cancel ? "0x" + "0".repeat(24) + relayer.slice(2) : newSubId],
    data: cancel ? "0x" : "0x" + "0".repeat(63) + "1", transactionHash: hash, blockHash, blockNumber: "0x63", removed: false };
  return { c, chain: "0xc4", log, tx: { hash, to: contract, from: relayer, input },
    receipt: { transactionHash: hash, to: contract, status: "0x1", blockNumber: "0x63", blockHash, logs: [log] }, block: { hash: blockHash } };
}
const resolver = (f) => createSubscriptionChangeReferenceResolver({ chainId: 196, subscriptionContract: contract, lookbackBlocks: 100,
  rpc: async (method) => ({ eth_chainId: f.chain, eth_blockNumber: "0x64", eth_getLogs: [f.log],
    eth_getTransactionByHash: f.tx, eth_getTransactionReceipt: f.receipt, eth_getBlockByNumber: f.block })[method] });

test("schedule and cancel-pending resolve their own canonical transaction, not the prior upgrade/schedule", async () => {
  for (const cancel of [false, true]) { const f = fixture(cancel); assert.equal(await resolver(f)(f.c), hash); }
});
test("change evidence rejects wrong action hash, terms, chain, subIds, nonce, failed receipt and reorg", async () => {
  for (const change of [
    (f) => { f.tx.hash = oldHash; }, (f) => { f.tx.input = "0xbbd15133" + f.tx.input.slice(10); },
    (f) => { f.tx.input = f.tx.input.slice(0, 10 + 4 * 64) + "0".repeat(63) + "2" + f.tx.input.slice(10 + 5 * 64); },
    (f) => { f.chain = "0x1"; }, (f) => { f.log.topics[2] = b("f"); },
    (f) => { f.receipt.status = "0x0"; }, (f) => { f.block.hash = b("f"); },
  ]) { const f = fixture(); change(f); assert.equal(await resolver(f)(f.c), undefined); }
  const f = fixture(true);
  assert.equal(await resolver(f)({ ...f.c, nonce: "2" }), undefined);
  assert.equal(await resolver(f)({ ...f.c, newSubId: b("f") }), undefined);
  assert.equal(await resolver(f)({ ...f.c, deadline: f.c.deadline + 1 }), undefined);
});
test("stale upstream references are stripped; action-only pending recovery never polls offer or submits twice", async () => {
  const before = globalThis.fetch;
  let posts = 0, proven = false;
  globalThis.fetch = async (url) => { posts++; return Response.json({ protocol: "app/1", method: "evm", intent: "subscription",
    offerId: context.offerId, payer: terms.payer, success: true, status: "success", settledAmount: "2",
    reference: String(url).endsWith("cancel-pending-change") ? hash : oldHash, timestamp: new Date().toISOString() }); };
  try {
    const client = new AppSaApiClient({ apiKey: "offline-placeholder", secretKey: "offline-placeholder", passphrase: "offline-placeholder",
      subscriptionChangeReferenceResolver: async (c) => { assert.equal(c.newSubId, newSubId); assert.equal("signature" in c, false);
        return proven ? c.action === "schedule" ? hash : cancelHash : undefined; } });
    const request = { amount: "1", currency: terms.token, recipient: terms.merchant, subscriptionContract: contract,
      facilitator: terms.facilitator, periodMode: "fixed_seconds", periodSec: 1800, maxPeriods: 3, startAt: 0,
      plan: { id: b("f"), tier: 1 }, changeFrom: { fromSubId: subId, effectiveAt: "period_end" },
      methodDetails: { chainId: 196, feePayer: true, acceptedTypes: ["permit2"] }, termsDeadline: terms.termsDeadline, salt: terms.salt, permitHash: terms.permitHash };
    const req = { challenge: { protocol: "app/1", method: "evm", intent: "subscription", realm: "offline.example", id: "offline",
      opaque: encodeJcsB64({ offerId: context.offerId }), expires: "2036-01-01T00:00:00Z", request: encodeJcsB64(request) },
      payload: { type: "permit2", from: terms.payer, token: terms.token, spender: contract, allowance: "14", nonce: 1,
        expiration: 2_100_000_000, sigDeadline: 2_100_000_000, signature: "0x" + "d".repeat(130), termsSignature: "0x" + "e".repeat(130) } };
    const accepted = await client.settle(req);
    assert.equal(accepted.status, "pending"); assert.equal(accepted.reference, undefined); assert.equal(accepted.settledAmount, "0");
    const c = scheduledChangeContext(req); assert.equal(c.newSubId, newSubId);
    client.getOffer = async () => { throw Error("must not borrow latest offer success/hash"); };
    proven = true;
    const recovered = await reconcilePendingReceipt(client, context.offerId, accepted, 0, 1, undefined, c);
    assert.equal(recovered.status, "success"); assert.equal(recovered.reference, hash); assert.equal(recovered.settledAmount, "0");
    assert.equal(posts, 1);
    const cancel = await client.subscriptionCancelPendingChange({ offerId: context.offerId,
      authorization: { subId, newSubId, nonce: "1", deadline: 2_100_000_000, signature: "offline-not-replayed" } });
    assert.equal(cancel.reference, cancelHash); assert.equal(cancel.settledAmount, "0");
    assert.equal(posts, 2);
    const unavailable = new AppSaApiClient({ apiKey: "offline-placeholder", secretKey: "offline-placeholder", passphrase: "offline-placeholder",
      subscriptionChangeReferenceResolver: async () => { throw Error("read unavailable"); } });
    assert.equal((await unavailable.settle(req)).reference, undefined);
    assert.equal((await unavailable.subscriptionChangeReceipt(c)).status, "pending");
    assert.equal(posts, 3, "failed evidence reads must not repeat settle");
  } finally { globalThis.fetch = before; }
});

test("change evidence scans at most 100 blocks per read without gaps or writes", async () => {
  const ranges = [];
  const resolve = createSubscriptionChangeReferenceResolver({ chainId: 196, subscriptionContract: contract, lookbackBlocks: 251,
    rpc: async (method, params) => {
      if (method === "eth_chainId") return "0xc4";
      if (method === "eth_blockNumber") return "0x100";
      assert.equal(method, "eth_getLogs");
      ranges.push([Number(BigInt(params[0].fromBlock)), Number(BigInt(params[0].toBlock))]);
      return [];
    } });
  assert.equal(await resolve(context), undefined);
  assert.deepEqual(ranges, [[157, 256], [57, 156], [6, 56]]);
});
