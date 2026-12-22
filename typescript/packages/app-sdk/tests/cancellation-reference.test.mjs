import test from "node:test";
import assert from "node:assert/strict";
import { keccak256, toHex } from "viem";
import { AppSaApiClient, createCancellationReferenceResolver, cancellationRpc } from "../dist/index.js";

const contract = `0x${"1".repeat(40)}`, subId = `0x${"2".repeat(64)}`;
const hash = `0x${"3".repeat(64)}`, blockHash = `0x${"4".repeat(64)}`, relayer = `0x${"5".repeat(40)}`;
const topic = keccak256(toHex("Canceled(bytes32,uint8,address)"));
const context = { offerId: "offline", subId, action: 0, initiator: 0, nonce: "1", deadline: 123 };
const word = (value) => BigInt(value).toString(16).padStart(64, "0");
function fixture() {
  const input = "0xde7f9b36" + word(32) + word(0) + subId.slice(2) + word(0) + word(1) + word(123)
    + word(192) + word(65) + "00".repeat(96);
  const log = { address: contract, topics: [topic, subId], data: `0x${word(0)}${"0".repeat(24)}${relayer.slice(2)}`,
    transactionHash: hash, blockHash, blockNumber: "0x270f", removed: false };
  return { chain: "0xc4", tx: { hash, to: contract, from: relayer, input }, log,
    receipt: { transactionHash: hash, to: contract, status: "0x1", blockHash, blockNumber: "0x270f", logs: [log] },
    block: { hash: blockHash } };
}
function resolver(f) {
  return createCancellationReferenceResolver({ chainId: 196, subscriptionContract: contract, lookbackBlocks: 1000,
    rpc: async (method) => {
      return ({ eth_chainId: f.chain, eth_blockNumber: "0x2710", eth_getLogs: [f.log],
        eth_getTransactionByHash: f.tx, eth_getTransactionReceipt: f.receipt, eth_getBlockByNumber: f.block })[method];
    } });
}
test("cancellation reference requires canonical successful current action evidence", async () => {
  assert.equal(await resolver(fixture())(context), hash);
  assert.equal(await resolver(fixture())({ offerId: "offline", subId, action: 0 }), hash, "read-only status after restart");
});
test("cancellation resolver rejects wrong chain, nonce, contract, CREATE input and reorg", async () => {
  const variants = [
    (f) => { f.chain = "0x1"; }, (f) => { f.tx.to = `0x${"6".repeat(40)}`; },
    (f) => { f.tx.input = "0x78dea054" + f.tx.input.slice(10); }, (f) => { f.receipt.status = "0x0"; },
    (f) => { f.block.hash = `0x${"7".repeat(64)}`; }, (f) => { f.log.topics[1] = `0x${"8".repeat(64)}`; },
  ];
  for (const change of variants) { const f = fixture(); change(f); assert.equal(await resolver(f)(context), undefined); }
  assert.equal(await resolver(fixture())({ ...context, nonce: "2" }), undefined);
  assert.equal(await resolver(fixture())({ ...context, deadline: 124 }), undefined);
});
test("cancellation transport forbids transaction writes", async () => {
  await assert.rejects(cancellationRpc("http://127.0.0.1:1")("eth_sendTransaction", []), /read-only/);
});
test("cancellation log scans obey the X Layer 100-block limit without gaps", async () => {
  const f = fixture(); const ranges = [];
  f.log.blockNumber = f.receipt.blockNumber = "0x2616"; // 9750, inside the third range.
  const resolve = createCancellationReferenceResolver({ chainId: 196, subscriptionContract: contract, lookbackBlocks: 1000,
    rpc: async (method, params) => {
      if (method === "eth_getLogs") {
        const { fromBlock, toBlock } = params[0]; const start = BigInt(fromBlock), end = BigInt(toBlock);
        assert.ok(end - start + 1n <= 100n); ranges.push([start, end]);
        return ranges.length === 3 ? [f.log] : [];
      }
      return ({ eth_chainId: f.chain, eth_blockNumber: "0x2710",
        eth_getTransactionByHash: f.tx, eth_getTransactionReceipt: f.receipt, eth_getBlockByNumber: f.block })[method];
    } });
  assert.equal(await resolve(context), hash);
  assert.deepEqual(ranges, [[9901n, 10000n], [9801n, 9900n], [9701n, 9800n]]);
});
test("cancel hash enrichment and status recovery never replay a mutating POST", async () => {
  const oldFetch = globalThis.fetch; let posts = 0; let evidenceCalls = 0;
  globalThis.fetch = async () => { posts++; return Response.json({ code: 0, data: {
    offerId: "offline", status: "success", success: true, reference: "" } }); };
  try {
    const client = new AppSaApiClient({ apiKey: "offline-placeholder", secretKey: "offline-placeholder", passphrase: "offline-placeholder",
      cancellationReferenceResolver: async (c) => { evidenceCalls++; assert.equal(c.nonce, "1"); assert.equal("signature" in c, false); return hash; } });
    const req = { offerId: "offline", cancelAuthorization: { ...context, signature: "offline-test-only" }, syncSettle: true };
    assert.equal((await client.subscriptionCancel(req)).reference, hash);
    assert.equal(await client.subscriptionCancellationReference("offline", subId), hash);
    assert.equal(await client.subscriptionCancellationReference("offline", `0x${"9".repeat(64)}`), undefined);
    assert.equal(posts, 1); assert.equal(evidenceCalls, 2);
    const unavailable = new AppSaApiClient({ apiKey: "offline-placeholder", secretKey: "offline-placeholder", passphrase: "offline-placeholder",
      cancellationReferenceResolver: async () => { throw Error("offline timeout"); } });
    assert.equal((await unavailable.subscriptionCancel(req)).status, "success", "accepted response survives RPC failure");
    assert.equal(posts, 2);
  } finally { globalThis.fetch = oldFetch; }
});
