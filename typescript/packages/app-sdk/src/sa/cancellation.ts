import { keccak256, toHex } from "viem";

/** Public operation metadata only; never retains a signature or Authorization. */
export interface CancellationReferenceContext {
  offerId: string;
  subId: string;
  action: number;
  initiator?: number;
  nonce?: string;
  deadline?: number;
}
export type CancellationReferenceResolver = (context: CancellationReferenceContext) => Promise<string | undefined>;
export type ReadOnlyRpc = (method: string, params: unknown[]) => Promise<any>;
const TOPIC = keccak256(toHex("Canceled(bytes32,uint8,address)"));
const SELECTOR = "0xde7f9b36";

/** Opt-in transport; this implementation can only call read-only JSON-RPC methods. */
export function cancellationRpc(url: string): ReadOnlyRpc {
  if (!/^https?:\/\//.test(url)) throw new Error("RPC URL must be HTTP(S)");
  let nextRequestAt = 0;
  return async (method, params) => {
    if (!["eth_chainId", "eth_blockNumber", "eth_getLogs", "eth_getTransactionByHash",
      "eth_getTransactionReceipt", "eth_getBlockByNumber"].includes(method)) throw new Error("read-only RPC required");
    // Pace public-RPC reads, including concurrent callers, without retrying writes.
    const scheduledAt = Math.max(Date.now(), nextRequestAt);
    nextRequestAt = scheduledAt + 500;
    const waitMs = scheduledAt - Date.now();
    if (waitMs > 0) await new Promise<void>((resolve) => setTimeout(resolve, waitMs));
    const response = await fetch(url, { method: "POST", headers: { "content-type": "application/json" },
      body: JSON.stringify({ jsonrpc: "2.0", id: 1, method, params }), signal: AbortSignal.timeout(4_000) });
    const body = await response.json() as { result?: unknown; error?: unknown };
    if (!response.ok || body.error || body.result === undefined) throw new Error("cancellation evidence unavailable");
    return body.result;
  };
}

/**
 * Resolve the CURRENT cancellation, not Offer.reference (which may be CREATE).
 * ABI pins come from the deployed Subscription contract / SubscriptionAbiConst.
 * Query bounded recent blocks; verify event, calldata/nonce/deadline, successful
 * receipt, contract, chain, and canonical block. No writes or auto-resubmission.
 */
export function createCancellationReferenceResolver(options: {
  chainId: number; subscriptionContract: string; rpc: ReadOnlyRpc; lookbackBlocks?: number;
}): CancellationReferenceResolver {
  const contract = options.subscriptionContract.toLowerCase();
  if (!/^0x[0-9a-f]{40}$/.test(contract)) throw new Error("invalid subscription contract");
  const lookback = options.lookbackBlocks ?? 8_192;
  if (!Number.isSafeInteger(lookback) || lookback < 1 || lookback > 100_000) throw new Error("invalid lookback blocks");
  const rpc = options.rpc;
  return async (context) => {
    const subId = context.subId.toLowerCase();
    if (!/^0x[0-9a-f]{64}$/.test(subId) || context.action !== 0) return undefined;
    if (BigInt(await rpc("eth_chainId", [])) !== BigInt(options.chainId)) return undefined;
    const tip = BigInt(await rpc("eth_blockNumber", []));
    const floor = tip >= BigInt(lookback - 1) ? tip - BigInt(lookback - 1) : 0n;
    const hex = (value: bigint) => `0x${value.toString(16)}`;
    for (let end = tip; end >= floor;) {
      // X Layer public RPC limits eth_getLogs to 100 blocks per request.
      const start = end - floor >= 99n ? end - 99n : floor;
      const logs = await rpc("eth_getLogs", [{ address: contract, topics: [TOPIC, subId],
        fromBlock: hex(start), toBlock: hex(end) }]);
      if (!Array.isArray(logs) || logs.length > 100) return undefined;
      const found = new Set<string>();
      for (const log of logs) {
        if (log.removed || log.topics?.length !== 2 || !same(log.address, contract) || !same(log.topics?.[0], TOPIC) ||
            !same(log.topics?.[1], subId) || !hash(log.transactionHash)) continue;
        const logBlock = BigInt(log.blockNumber);
        if (logBlock < start || logBlock > end) continue;
        const tx = await rpc("eth_getTransactionByHash", [log.transactionHash]);
        if (!tx || !same(tx.hash, log.transactionHash) || !same(tx.to, contract) ||
            !matchesCalldata(tx.input, context)) continue;
        const receipt = await rpc("eth_getTransactionReceipt", [log.transactionHash]);
        if (!receipt || BigInt(receipt.status ?? "0x0") !== 1n || !same(receipt.to, contract) ||
            !same(receipt.transactionHash, log.transactionHash) || !hash(receipt.blockHash) ||
            !same(receipt.blockHash, log.blockHash) || BigInt(receipt.blockNumber) !== logBlock) continue;
        const events = (receipt.logs ?? []).filter((item: any) => item.topics?.length === 2 && same(item.address, contract) &&
          same(item.topics?.[0], TOPIC) && same(item.topics?.[1], subId));
        if (events.length !== 1 || !matchesEvent(events[0].data, tx)) continue;
        const block = await rpc("eth_getBlockByNumber", [receipt.blockNumber, false]);
        if (!block || !same(block.hash, receipt.blockHash)) continue;
        found.add(log.transactionHash);
      }
      if (found.size > 1) return undefined;
      if (found.size === 1) return [...found][0];
      if (start === floor) break;
      end = start - 1n;
    }
    return undefined;
  };
}

function matchesCalldata(input: unknown, context: CancellationReferenceContext): boolean {
  if (typeof input !== "string" || !/^0x[0-9a-f]+$/i.test(input) || !input.toLowerCase().startsWith(SELECTOR)) return false;
  const word = (index: number) => input.slice(10 + index * 64, 10 + (index + 1) * 64);
  if (input.length < 10 + 8 * 64 || BigInt(`0x${word(0)}`) !== 32n || BigInt(`0x${word(1)}`) !== 0n ||
      !same(`0x${word(2)}`, context.subId)) return false;
  const initiator = Number(BigInt(`0x${word(3)}`));
  if (initiator !== 0 && initiator !== 1) return false;
  if (context.initiator !== undefined && initiator !== context.initiator) return false;
  if (context.nonce !== undefined && BigInt(`0x${word(4)}`) !== BigInt(context.nonce)) return false;
  if (context.deadline !== undefined && BigInt(`0x${word(5)}`) !== BigInt(context.deadline)) return false;
  return true;
}
function matchesEvent(data: unknown, tx: any): boolean {
  if (typeof data !== "string" || !/^0x[0-9a-f]{128}$/i.test(data)) return false;
  const initiator = BigInt(`0x${data.slice(2, 66)}`);
  return initiator === BigInt(`0x${tx.input.slice(202, 266)}`) && same(`0x${data.slice(-40)}`, tx.from);
}
function same(a: unknown, b: unknown): boolean { return typeof a === "string" && typeof b === "string" && a.toLowerCase() === b.toLowerCase(); }
function hash(value: unknown): value is string { return typeof value === "string" && /^0x[0-9a-f]{64}$/i.test(value); }
