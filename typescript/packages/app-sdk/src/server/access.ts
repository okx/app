import { encodePacked, keccak256, recoverMessageAddress, type Address, type Hex } from "viem";
import { AppSdkError, base64urlDecode } from "../core/index.js";
import type { AppSaApiClient } from "../sa/AppSaApiClient.js";
import { computeElapsedPeriods } from "../core/period-math.js";
import { normalizeEvmAddress } from "./evm.js";

export interface VerifiedAccess {
  payer: Address;
  subId: Hex;
}

export interface AccessEntitlement extends VerifiedAccess {
  /** Informational only; paid-period access must not rely on this flag alone. */
  active: boolean;
  /** Highest period confirmed paid by the authoritative Facilitator. */
  lastChargedPeriod: number;
  /** Uncapped period containing `now`, as derived by the authoritative Facilitator. */
  elapsedPeriods: number;
  planId?: Hex;
  tier?: number;
  merchant?: Address;
  chainId?: number;
  currency?: Address;
  /** Complete schedule required for caching; missing schedules are read-through. */
  periodMode?: number;
  startAt?: number;
  billingAnchorAt?: number;
  periodSec?: number;
}

export interface AccessAuthorizationOptions {
  windowSecs?: number;
  nowEpochSec?: number;
  resolve: (proof: VerifiedAccess) => AccessEntitlement | undefined | Promise<AccessEntitlement | undefined>;
  expectedPayer?: Address;
  expectedSubId?: Hex;
  expectedPlanId?: Hex;
  expectedTier?: number;
  /** Trusted current Seller recipient, never supplied by the Buyer or copied from the entitlement. */
  expectedMerchant: Address;
}

export interface CachedAccessResolverOptions {
  /** Bounded local fast-path lifetime. Zero disables caching. Defaults to 30 seconds. */
  ttlSecs?: number;
  nowEpochSec?: () => number;
}

export interface FacilitatorAccessResolverOptions extends CachedAccessResolverOptions {
  client: Pick<AppSaApiClient, "subscriptionList" | "getOffer">;
  /** Expected Seller recipient. This is a policy constraint, not ownership evidence. */
  merchant: Address;
  chainId?: number;
  currency?: Address;
  pageSize?: number;
  maxPages?: number;
}

/** Bind buyer-list paid state to the authoritative offer's Seller and economics. */
export function createFacilitatorAccessResolver(
  options: FacilitatorAccessResolverOptions,
): AccessAuthorizationOptions["resolve"] {
  const merchant = normalizeEvmAddress(options.merchant, "access.merchant");
  const pageSize = options.pageSize ?? 100;
  const maxPages = options.maxPages ?? 20;
  if (!Number.isSafeInteger(pageSize) || pageSize <= 0 || !Number.isSafeInteger(maxPages) || maxPages <= 0) {
    throw new AppSdkError("invalid_params", "pageSize and maxPages must be positive integers");
  }
  return createCachedAccessResolver(async (proof) => {
    for (let page = 0; page < maxPages; page++) {
      const response = await options.client.subscriptionList({
        buyer: proof.payer,
        limit: pageSize,
        offset: page * pageSize,
      });
      const item = response.subscriptions.find(
        (candidate) => candidate.subId.toLowerCase() === proof.subId.toLowerCase(),
      );
      if (item) {
        if (item.payer.toLowerCase() !== proof.payer.toLowerCase()) return undefined;
        if (!item.offerId) return undefined;
        const offer = await options.client.getOffer(item.offerId);
        if (offer.offerId !== item.offerId || offer.intent !== "subscription" || offer.method !== "evm" ||
            offer.payer?.toLowerCase() !== proof.payer.toLowerCase() ||
            offer.subscription?.subId?.toLowerCase() !== proof.subId.toLowerCase() ||
            !/^0x[0-9a-fA-F]{40}$/.test(offer.recipient ?? "") ||
            offer.chainId !== item.chainIndex || offer.token?.toLowerCase() !== item.token.toLowerCase() ||
            !item.planId || offer.subscription.planId?.toLowerCase() !== item.planId.toLowerCase() ||
            offer.recipient.toLowerCase() !== merchant ||
            (options.chainId !== undefined && offer.chainId !== options.chainId) ||
            (options.currency !== undefined && offer.token.toLowerCase() !== options.currency.toLowerCase())) {
          return undefined;
        }
        return {
          payer: item.payer as Address,
          subId: item.subId as Hex,
          active: item.isActive,
          lastChargedPeriod: item.lastChargedPeriod,
          elapsedPeriods: item.elapsedPeriods,
          periodMode: item.periodMode,
          startAt: item.startAt,
          billingAnchorAt: item.billingAnchorAt,
          periodSec: item.periodSec,
          ...(item.planId ? { planId: item.planId as Hex } : {}),
          ...(item.planTier !== undefined ? { tier: item.planTier } : {}),
          merchant: offer.recipient as Address,
          chainId: offer.chainId,
          currency: offer.token as Address,
        };
      }
      if (response.subscriptions.length < pageSize) return undefined;
    }
    return undefined;
  }, options);
}

/**
 * Wrap an authoritative subscription lookup with a bounded paid-period
 * fast path. A stale/unpaid/mismatched row is always refreshed; lookup failure
 * returns `undefined`, so callers fail closed without issuing a new offer.
 */
export function createCachedAccessResolver(
  authoritative: AccessAuthorizationOptions["resolve"],
  options: CachedAccessResolverOptions = {},
): AccessAuthorizationOptions["resolve"] {
  const ttlSecs = options.ttlSecs ?? 30;
  if (!Number.isSafeInteger(ttlSecs) || ttlSecs < 0) {
    throw new AppSdkError("invalid_params", "ttlSecs must be a non-negative integer");
  }
  const now = options.nowEpochSec ?? (() => Math.floor(Date.now() / 1000));
  const cache = new Map<string, { value: AccessEntitlement; updatedAt: number }>();
  return async (proof) => {
    const key = proof.subId.toLowerCase();
    const cached = cache.get(key);
    const currentTime = now();
    const age = cached ? currentTime - cached.updatedAt : -1;
    const currentPeriod = cached ? withCurrentPeriod(cached.value, currentTime) : undefined;
    if (
      ttlSecs > 0 &&
      cached &&
      age >= 0 && age <= ttlSecs &&
      cached.value.payer.toLowerCase() === proof.payer.toLowerCase() &&
      currentPeriod && paidForCurrentPeriod(currentPeriod)
    ) {
      return currentPeriod;
    }
    try {
      const fresh = await authoritative(proof);
      if (!fresh) return undefined;
      cache.set(key, { value: fresh, updatedAt: currentTime });
      // Judge a fresh response using the
      // Facilitator's period, not a possibly skewed Seller clock. Local period
      // math is only the cached fast path above.
      return fresh;
    } catch {
      return undefined;
    }
  };
}

function withCurrentPeriod(value: AccessEntitlement, now: number): AccessEntitlement | undefined {
  if (![0, 1].includes(value.periodMode ?? -1) || !Number.isSafeInteger(value.startAt) ||
      value.startAt! <= 0 || !Number.isSafeInteger(value.periodSec) ||
      (value.periodMode === 0 && value.periodSec! <= 0) ||
      (value.periodMode === 1 && value.periodSec !== 0)) return undefined;
  return { ...value, elapsedPeriods: computeElapsedPeriods(value.periodMode!, value.startAt!,
    value.billingAnchorAt ?? value.startAt!, value.periodSec!, now) };
}

/**
 * Verify an APP-Access proof encoded as
 * base64(JSON{subId,payer,timestamp,signature}), signed as an EIP-191 message
 * over keccak256(abi.encodePacked(bytes32,address,uint256)).
 */
export async function verifyAccessProof(
  headerValue: string,
  windowSecs = 300,
  nowEpochSec = Math.floor(Date.now() / 1000),
): Promise<VerifiedAccess> {
  if (!Number.isSafeInteger(windowSecs) || windowSecs < 0) {
    throw new AppSdkError("invalid_params", "windowSecs must be a non-negative integer");
  }
  let proof: unknown;
  try {
    // Standard base64 is accepted by the base64url decoder as a compatible superset.
    proof = JSON.parse(base64urlDecode(headerValue.trim()));
  } catch {
    throw new AppSdkError("invalid_params", "Invalid APP-Access proof");
  }
  if (!isRecord(proof)) throw new AppSdkError("invalid_params", "proof must be an object");
  if (proof.kind !== undefined && proof.kind !== "subscription-id") {
    throw new AppSdkError("invalid_params", "invalid access proof kind");
  }
  const { subId, payer, timestamp, signature } = proof;
  if (typeof subId !== "string" || !/^0x[0-9a-fA-F]{64}$/.test(subId)) {
    throw new AppSdkError("invalid_params", "proof missing valid subId");
  }
  if (typeof payer !== "string" || !/^0x[0-9a-fA-F]{40}$/.test(payer)) {
    throw new AppSdkError("invalid_params", "proof missing valid payer");
  }
  if (typeof timestamp !== "number" || !Number.isSafeInteger(timestamp) || timestamp < 0) {
    throw new AppSdkError("invalid_params", "proof missing timestamp");
  }
  if (typeof signature !== "string" || !/^0x[0-9a-fA-F]{130}$/.test(signature)) {
    throw new AppSdkError("invalid_params", "proof missing signature");
  }
  if (Math.abs(nowEpochSec - timestamp) > windowSecs) throw new AppSdkError("expired");
  const inner = keccak256(
    encodePacked(["bytes32", "address", "uint256"], [subId as Hex, payer as Address, BigInt(timestamp)]),
  );
  const recovered = await recoverMessageAddress({ message: { raw: inner }, signature: signature as Hex });
  if (recovered.toLowerCase() !== payer.toLowerCase()) throw new AppSdkError("signature_invalid");
  return { payer: payer as Address, subId: subId as Hex };
}

/**
 * Verify the proof signature and authorize it against authoritative subscription state.
 * Signature verification alone never proves that a subscription is active or belongs to
 * the expected seller/plan.
 */
export async function authorizeAccessProof(
  headerValue: string,
  options: AccessAuthorizationOptions,
): Promise<AccessEntitlement> {
  const merchant = normalizeEvmAddress(options.expectedMerchant, "access.expectedMerchant");
  const proof = await verifyAccessProof(
    headerValue,
    options.windowSecs ?? 300,
    options.nowEpochSec ?? Math.floor(Date.now() / 1000),
  );
  let entitlement: AccessEntitlement | undefined;
  try {
    entitlement = await options.resolve(proof);
  } catch {
    // Authoritative status outages are unauthorized, never a new payment offer.
    throw new AppSdkError("invalid_params", "subscription status is unavailable");
  }
  if (!entitlement) throw new AppSdkError("invalid_params", "subscription status is unavailable");
  if (
    entitlement.payer.toLowerCase() !== proof.payer.toLowerCase() ||
    entitlement.subId.toLowerCase() !== proof.subId.toLowerCase()
  ) {
    throw new AppSdkError("invalid_params", "access proof does not match subscription state");
  }
  if (!paidForCurrentPeriod(entitlement)) {
    throw new AppSdkError("invalid_params", "subscription period is unpaid");
  }
  assertAddress(options.expectedPayer, entitlement.payer, "payer");
  assertHex(options.expectedSubId, entitlement.subId, "subId");
  assertHex(options.expectedPlanId, entitlement.planId, "planId");
  if (options.expectedTier !== undefined && entitlement.tier !== options.expectedTier) {
    throw new AppSdkError("invalid_params", "access proof tier is not authorized");
  }
  assertAddress(merchant, entitlement.merchant, "merchant");
  return entitlement;
}

function paidForCurrentPeriod(entitlement: AccessEntitlement): boolean {
  return Number.isSafeInteger(entitlement.lastChargedPeriod) &&
    Number.isSafeInteger(entitlement.elapsedPeriods) &&
    entitlement.elapsedPeriods > 0 &&
    entitlement.lastChargedPeriod >= entitlement.elapsedPeriods;
}

function assertAddress(expected: Address | undefined, actual: Address | undefined, field: string): void {
  if (expected !== undefined && actual?.toLowerCase() !== expected.toLowerCase()) {
    throw new AppSdkError("invalid_params", `access proof ${field} is not authorized`);
  }
}

function assertHex(expected: Hex | undefined, actual: Hex | undefined, field: string): void {
  if (expected !== undefined && actual?.toLowerCase() !== expected.toLowerCase()) {
    throw new AppSdkError("invalid_params", `access proof ${field} is not authorized`);
  }
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}
