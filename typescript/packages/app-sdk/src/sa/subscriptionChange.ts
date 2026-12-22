import { hashTypedData, keccak256, toHex, type Address, type Hex } from "viem";
import { decodeJcsB64 } from "../core/jcs.js";
import { readOfferId } from "../core/offer.js";
import { buildSubscriptionTermsTypedData, subscriptionDomain } from "../core/eip712/subscription.js";
import { subscriptionRequestSchema, subscriptionSignedRequestFieldsSchema, subscriptionPayloadSchema } from "../schemas/subscription.js";
import type { SettleRequest } from "./types.js";
import type { ReadOnlyRpc } from "./cancellation.js";

/** Public action identity only. No signatures, Authorization or private credentials. */
export interface SubscriptionChangeContext {
  action: "schedule" | "cancel-pending";
  offerId: string; subId: string; newSubId: string;
  chainId?: number; subscriptionContract?: string; planTier?: number;
  nonce?: string; deadline?: number;
}
export type SubscriptionChangeReferenceResolver = (context: SubscriptionChangeContext) => Promise<string | undefined>;
export const subscriptionChangeKey = (c: SubscriptionChangeContext): string =>
  `${c.offerId}:${c.action}:${c.subId.toLowerCase()}:${c.newSubId.toLowerCase()}:${c.nonce === undefined ? "" : BigInt(c.nonce).toString()}:${c.deadline ?? ""}`;

export function scheduledChangeContext(req: SettleRequest): SubscriptionChangeContext | undefined {
  if (req.challenge.intent !== "subscription") return undefined;
  const decoded = decodeJcsB64(req.challenge.request) as { changeFrom?: unknown };
  if (!decoded.changeFrom) return undefined;
  const terms = subscriptionRequestSchema.parse(decoded);
  if (terms.changeFrom?.effectiveAt !== "period_end") return undefined;
  const signed = subscriptionSignedRequestFieldsSchema.parse(decoded);
  const payload = subscriptionPayloadSchema.parse(req.payload);
  const newSubId = hashTypedData(buildSubscriptionTermsTypedData(
    subscriptionDomain(terms.methodDetails.chainId, terms.subscriptionContract as Address), {
      payer: payload.from as Address, merchant: terms.recipient as Address, facilitator: terms.facilitator as Address,
      token: terms.currency as Address, amountPerPeriod: terms.amount, periodSec: terms.periodSec,
      maxPeriods: terms.maxPeriods, startAt: terms.startAt, initialChargePeriods: terms.initialCharge?.periods ?? 0,
      initialChargeAmount: terms.initialCharge?.amount ?? "0", termsDeadline: signed.termsDeadline,
      salt: signed.salt as Hex, permitHash: signed.permitHash as Hex, planTier: terms.plan.tier,
      changeFromSubId: terms.changeFrom.fromSubId as Hex, changeEffectiveAt: 2,
      periodMode: terms.periodMode === "calendar_month" ? 1 : 0,
    }));
  return { action: "schedule", offerId: readOfferId(req.challenge.opaque), subId: terms.changeFrom.fromSubId,
    newSubId, chainId: terms.methodDetails.chainId, subscriptionContract: terms.subscriptionContract, planTier: terms.plan.tier };
}

/** Deployed ABI: bind the scheduled terms digest, or cancellation's exact IDs/nonce, to a canonical successful tx. */
export function createSubscriptionChangeReferenceResolver(options: {
  chainId: number; subscriptionContract: string; rpc: ReadOnlyRpc; lookbackBlocks?: number;
}): SubscriptionChangeReferenceResolver {
  const contract = options.subscriptionContract.toLowerCase(), rpc = options.rpc;
  const lookback = options.lookbackBlocks ?? 1_024;
  if (!Number.isSafeInteger(options.chainId) || options.chainId <= 0 || !/^0x[0-9a-f]{40}$/.test(contract) || !Number.isSafeInteger(lookback) || lookback < 1 || lookback > 10_000) throw new Error("invalid change resolver configuration");
  return async (c) => {
    if (![c.subId, c.newSubId].every(hash) || c.chainId !== undefined && c.chainId !== options.chainId ||
        c.subscriptionContract !== undefined && !same(c.subscriptionContract, contract)) return undefined;
    const schedule = c.action === "schedule";
    if (!schedule && c.action !== "cancel-pending") return undefined;
    if (!schedule && (c.nonce === undefined || c.deadline === undefined)) return undefined;
    const topic = keccak256(toHex(schedule ? "DowngradeScheduled(bytes32,bytes32,uint8)" : "PendingChangeCanceled(bytes32,address)"));
    const selector = keccak256(toHex(schedule
      ? "scheduleDowngrade((address,address,address,address,uint160,uint64,uint32,uint64,uint32,uint160,uint64,bytes32,bytes32,uint8,bytes32,uint8,uint8),((address,uint160,uint48,uint48),address,uint256),bytes,bytes)"
      : "cancelPendingChange((bytes32,bytes32,bytes32,uint64,bytes))")).slice(0, 10);
    if (BigInt(await rpc("eth_chainId", [])) !== BigInt(options.chainId)) return undefined;
    const tip = BigInt(await rpc("eth_blockNumber", [])), floor = tip >= BigInt(lookback - 1) ? tip - BigInt(lookback - 1) : 0n;
    const hex = (n: bigint) => `0x${n.toString(16)}`;
    const event = (log: any) => !log.removed && same(log.address, contract) && log.topics?.length === 3 &&
      same(log.topics[0], topic) && same(log.topics[1], c.subId) &&
      (schedule ? same(log.topics[2], c.newSubId) && /^0x[0-9a-f]{64}$/i.test(log.data) &&
        (c.planTier === undefined || BigInt(log.data) === BigInt(c.planTier)) : /^0x0{24}[0-9a-f]{40}$/i.test(log.topics[2]) && log.data === "0x");
    for (let end = tip; end >= floor;) {
      const start = end - floor >= 99n ? end - 99n : floor;
      const logs = await rpc("eth_getLogs", [{ address: contract, topics: schedule ? [topic, c.subId, c.newSubId] : [topic, c.subId], fromBlock: hex(start), toBlock: hex(end) }]);
      if (!Array.isArray(logs) || logs.length > 100) return undefined;
      const found = new Set<string>();
      for (const log of logs) {
        if (!event(log) || !hash(log.transactionHash) || BigInt(log.blockNumber) < start || BigInt(log.blockNumber) > end) continue;
        const tx = await rpc("eth_getTransactionByHash", [log.transactionHash]);
        if (!same(tx?.hash, log.transactionHash) || !same(tx?.to, contract) || typeof tx?.input !== "string" ||
            !/^0x[0-9a-f]+$/i.test(tx.input) || !tx.input.toLowerCase().startsWith(selector)) continue;
        const word = (i: number) => `0x${tx.input.slice(10 + i * 64, 10 + (i + 1) * 64)}`;
        if (schedule ? tx.input.length < 10 + 25 * 64 || !same(word(14), c.subId) || BigInt(word(15)) !== 2n ||
              (c.planTier !== undefined && BigInt(word(13)) !== BigInt(c.planTier)) :
            tx.input.length < 10 + 7 * 64 || BigInt(word(0)) !== 32n || !same(word(1), c.subId) || !same(word(2), c.newSubId) ||
              BigInt(word(3)) !== BigInt(c.nonce!) || BigInt(word(4)) !== BigInt(c.deadline!)) continue;
        if (schedule) {
          const n = (i: number) => { const value = Number(BigInt(word(i))); if (!Number.isSafeInteger(value)) throw new Error("unsafe terms integer"); return value; };
          const a = (i: number) => `0x${word(i).slice(-40)}` as Address;
          const digest = hashTypedData(buildSubscriptionTermsTypedData(subscriptionDomain(options.chainId, contract as Address), {
            payer: a(0), merchant: a(1), facilitator: a(2), token: a(3), amountPerPeriod: BigInt(word(4)).toString(),
            periodSec: n(5), maxPeriods: n(6), startAt: n(7), initialChargePeriods: n(8), initialChargeAmount: BigInt(word(9)).toString(),
            termsDeadline: n(10), permitHash: word(11) as Hex, salt: word(12) as Hex, planTier: n(13),
            changeFromSubId: word(14) as Hex, changeEffectiveAt: n(15), periodMode: n(16),
          }));
          if (!same(digest, c.newSubId)) continue;
        }
        const receipt = await rpc("eth_getTransactionReceipt", [log.transactionHash]);
        if (BigInt(receipt?.status ?? 0) !== 1n || !same(receipt?.to, contract) || !same(receipt?.transactionHash, log.transactionHash) ||
            !hash(receipt?.blockHash) || !same(receipt.blockHash, log.blockHash) || BigInt(receipt.blockNumber) !== BigInt(log.blockNumber)) continue;
        const events = (receipt.logs ?? []).filter(event);
        if (events.length !== 1 || !schedule && !same(`0x${events[0].topics[2].slice(-40)}`, tx.from)) continue;
        const block = await rpc("eth_getBlockByNumber", [receipt.blockNumber, false]);
        if (same(block?.hash, receipt.blockHash)) found.add(log.transactionHash);
      }
      if (found.size > 1) return undefined;
      if (found.size === 1) return [...found][0];
      if (start === floor) break;
      end = start - 1n;
    }
    return undefined;
  };
}
function same(a: unknown, b: unknown): boolean { return typeof a === "string" && typeof b === "string" && a.toLowerCase() === b.toLowerCase(); }
function hash(value: unknown): value is string { return typeof value === "string" && /^0x[0-9a-f]{64}$/i.test(value); }
