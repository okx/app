import { encodeAbiParameters, keccak256, type Address, type Hex, type LocalAccount, type TypedDataDefinition } from "viem";
import { EIP712_DOMAIN_TYPE, EIP712_DOMAIN_TYPE_NO_VERSION, type Eip712Domain } from "./domain.js";

/** The subscription contract fixes the EIP-712 domain name and version. */
export function subscriptionDomain(chainId: number, subscriptionContract: Address): Eip712Domain {
  return { name: "A2APaySubscription", version: "1", chainId, verifyingContract: subscriptionContract };
}

/** Permit2 AllowanceTransfer domain (no `version` field, unlike SignatureTransfer's Permit2 domain — same contract, same shape). */
export interface Permit2AllowanceDomain {
  name: "Permit2";
  chainId: number;
  verifyingContract: Address;
}

export function permit2AllowanceDomain(chainId: number, permit2Address: Address): Permit2AllowanceDomain {
  return { name: "Permit2", chainId, verifyingContract: permit2Address };
}

const PERMIT2_ALLOWANCE_TYPES = {
  EIP712Domain: EIP712_DOMAIN_TYPE_NO_VERSION,
  PermitSingle: [
    { name: "details", type: "PermitDetails" },
    { name: "spender", type: "address" },
    { name: "sigDeadline", type: "uint256" },
  ],
  PermitDetails: [
    { name: "token", type: "address" },
    { name: "amount", type: "uint160" },
    { name: "expiration", type: "uint48" },
    { name: "nonce", type: "uint48" },
  ],
} as const;

export interface PermitSingleMessage {
  token: Address;
  /** uint160 decimal — covers the entire remaining subscription commitment. */
  amount: bigint | string;
  /** uint48 unix seconds — Permit2 allowance expiration. */
  expiration: number;
  /** uint48 — current on-chain nonce from `/subscription/allowance-status`, NOT +1. */
  nonce: number;
  /** Subscription contract address. */
  spender: Address;
  /** uint256 decimal — outer signature expiry. */
  sigDeadline: bigint | string;
}

/**
 * Build the Permit2 `PermitSingle` (AllowanceTransfer) typed data the Buyer
 * signs to authorize the subscription contract to pull tokens every period.
 */
export function buildPermit2AllowanceTypedData(
  domain: Permit2AllowanceDomain,
  m: PermitSingleMessage,
): TypedDataDefinition {
  return {
    domain,
    types: PERMIT2_ALLOWANCE_TYPES,
    primaryType: "PermitSingle",
    message: {
      details: {
        token: m.token,
        amount: BigInt(m.amount),
        expiration: m.expiration,
        nonce: m.nonce,
      },
      spender: m.spender,
      sigDeadline: BigInt(m.sigDeadline),
    },
  };
}

export function signPermit2Allowance(
  account: LocalAccount,
  domain: Permit2AllowanceDomain,
  m: PermitSingleMessage,
): Promise<Hex> {
  return account.signTypedData(buildPermit2AllowanceTypedData(domain, m));
}

/**
 * Struct hash of a `PermitSingle` message — what `SubscriptionTerms.permitHash`
 * must equal byte-for-byte, binding the terms signature to this exact permit
 * so that each terms signature matches exactly one permit.
 */
export function computePermitSingleStructHash(m: PermitSingleMessage): Hex {
  const PERMIT_DETAILS_TYPEHASH = keccak256(
    new TextEncoder().encode("PermitDetails(address token,uint160 amount,uint48 expiration,uint48 nonce)"),
  );
  const detailsHash = keccak256(
    encodeAbiParameters(
      [{ type: "bytes32" }, { type: "address" }, { type: "uint160" }, { type: "uint48" }, { type: "uint48" }],
      [PERMIT_DETAILS_TYPEHASH, m.token, BigInt(m.amount), m.expiration, m.nonce],
    ),
  );
  const PERMIT_SINGLE_TYPEHASH = keccak256(
    new TextEncoder().encode(
      "PermitSingle(PermitDetails details,address spender,uint256 sigDeadline)" +
        "PermitDetails(address token,uint160 amount,uint48 expiration,uint48 nonce)",
    ),
  );
  return keccak256(
    encodeAbiParameters(
      [{ type: "bytes32" }, { type: "bytes32" }, { type: "address" }, { type: "uint256" }],
      [PERMIT_SINGLE_TYPEHASH, detailsHash, m.spender, BigInt(m.sigDeadline)],
    ),
  );
}

/**
 * `SubscriptionTerms` EIP-712 schema — 17 fields, order and integer widths
 * MUST mirror the deployed contract. TypeHash (verify against the contract's
 * `SUBSCRIPTION_TERMS_TYPEHASH()`):
 *   0xa5223de56e7694cf776c7d4f74c0323f42bf9e65655fe49affefbdfd40ec97ae
 */
const SUBSCRIPTION_TERMS_TYPES = {
  EIP712Domain: EIP712_DOMAIN_TYPE,
  SubscriptionTerms: [
    { name: "payer", type: "address" },
    { name: "merchant", type: "address" },
    { name: "facilitator", type: "address" },
    { name: "token", type: "address" },
    { name: "amountPerPeriod", type: "uint160" },
    { name: "periodSec", type: "uint64" },
    { name: "maxPeriods", type: "uint32" },
    { name: "startAt", type: "uint64" },
    { name: "initialChargePeriods", type: "uint32" },
    { name: "initialChargeAmount", type: "uint160" },
    { name: "termsDeadline", type: "uint64" },
    { name: "permitHash", type: "bytes32" },
    { name: "salt", type: "bytes32" },
    { name: "planTier", type: "uint8" },
    { name: "changeFromSubId", type: "bytes32" },
    { name: "changeEffectiveAt", type: "uint8" },
    { name: "periodMode", type: "uint8" },
  ],
} as const;

export const ZERO_BYTES32: Hex = `0x${"0".repeat(64)}`;

export interface SubscriptionTermsMessage {
  payer: Address;
  merchant: Address;
  facilitator: Address;
  token: Address;
  /** uint160 atomic units. */
  amountPerPeriod: bigint | string;
  /** uint64 seconds; MUST be 0 when periodMode=1 (calendar_month). */
  periodSec: number;
  /** uint32. */
  maxPeriods: number;
  /** uint64 unix seconds; 0 means "use block.timestamp on-chain". */
  startAt: number;
  /** uint32; 0 = no separate initial charge. */
  initialChargePeriods: number;
  /** uint160 atomic units. */
  initialChargeAmount: bigint | string;
  /** uint64 unix seconds — terms signature validity window. */
  termsDeadline: number;
  /** bytes32 — must equal `computePermitSingleStructHash(permitSingle)`. */
  permitHash: Hex;
  /** bytes32 — random anti-replay value, reused at most once. */
  salt: Hex;
  /** uint8 (>0) — plan tier, for upgrade/downgrade comparison. */
  planTier: number;
  /** bytes32 — old subId on a change offer, zero on create. */
  changeFromSubId?: Hex;
  /** uint8 — 0 none(create) / 1 immediate(upgrade) / 2 period_end(downgrade). */
  changeEffectiveAt?: number;
  /** uint8 — 0 fixed_seconds / 1 calendar_month. */
  periodMode: number;
}

/**
 * Build the `SubscriptionTerms` typed data the Buyer signs to commit to a
 * subscription (the "terms" half of the dual signature — see
 * `subscriptionPayloadSchema.termsSignature`).
 */
export function buildSubscriptionTermsTypedData(
  domain: Eip712Domain,
  m: SubscriptionTermsMessage,
): TypedDataDefinition {
  return {
    domain,
    types: SUBSCRIPTION_TERMS_TYPES,
    primaryType: "SubscriptionTerms",
    message: {
      payer: m.payer,
      merchant: m.merchant,
      facilitator: m.facilitator,
      token: m.token,
      amountPerPeriod: BigInt(m.amountPerPeriod),
      periodSec: m.periodSec,
      maxPeriods: m.maxPeriods,
      startAt: m.startAt,
      initialChargePeriods: m.initialChargePeriods,
      initialChargeAmount: BigInt(m.initialChargeAmount),
      termsDeadline: m.termsDeadline,
      permitHash: m.permitHash,
      salt: m.salt,
      planTier: m.planTier,
      changeFromSubId: m.changeFromSubId ?? ZERO_BYTES32,
      changeEffectiveAt: m.changeEffectiveAt ?? 0,
      periodMode: m.periodMode,
    },
  };
}

export function signSubscriptionTerms(
  account: LocalAccount,
  domain: Eip712Domain,
  m: SubscriptionTermsMessage,
): Promise<Hex> {
  return account.signTypedData(buildSubscriptionTermsTypedData(domain, m));
}

/**
 * `CancelAuth(uint8 action, bytes32 subId, uint8 initiator, bytes32 nonce, uint64 deadline)`,
 * subscription contract domain. `action` is locked to `0 = cancel_subscription`
 * (cancelling a *pending change* uses `PendingChangeCancelAuth` instead).
 * `initiator` identifies the payer (0) or Seller (1). Either party may cancel.
 */
const CANCEL_AUTH_TYPES = {
  EIP712Domain: EIP712_DOMAIN_TYPE,
  CancelAuth: [
    { name: "action", type: "uint8" },
    { name: "subId", type: "bytes32" },
    { name: "initiator", type: "uint8" },
    { name: "nonce", type: "bytes32" },
    { name: "deadline", type: "uint64" },
  ],
} as const;

export interface CancelAuthMessage {
  subId: Hex;
  initiator: "payer" | "merchant";
  /** bytes32 anti-replay nonce. */
  nonce: Hex;
  /** uint64 unix seconds. */
  deadline: number;
}

const CANCEL_INITIATOR_TO_ENUM = { payer: 0, merchant: 1 } as const;

export function buildCancelAuthTypedData(domain: Eip712Domain, m: CancelAuthMessage): TypedDataDefinition {
  return {
    domain,
    types: CANCEL_AUTH_TYPES,
    primaryType: "CancelAuth",
    message: {
      action: 0,
      subId: m.subId,
      initiator: CANCEL_INITIATOR_TO_ENUM[m.initiator],
      nonce: m.nonce,
      deadline: m.deadline,
    },
  };
}

export function signCancelAuth(account: LocalAccount, domain: Eip712Domain, m: CancelAuthMessage): Promise<Hex> {
  return account.signTypedData(buildCancelAuthTypedData(domain, m));
}

/**
 * `PendingChangeCancelAuth(bytes32 subId, bytes32 newSubId, bytes32 nonce, uint64 deadline)`,
 * subscription contract domain. Cancels a scheduled downgrade before it
 * activates; `newSubId` must equal the currently-pending change's target.
 */
const PENDING_CHANGE_CANCEL_AUTH_TYPES = {
  EIP712Domain: EIP712_DOMAIN_TYPE,
  PendingChangeCancelAuth: [
    { name: "subId", type: "bytes32" },
    { name: "newSubId", type: "bytes32" },
    { name: "nonce", type: "bytes32" },
    { name: "deadline", type: "uint64" },
  ],
} as const;

export interface PendingChangeCancelAuthMessage {
  subId: Hex;
  newSubId: Hex;
  nonce: Hex;
  deadline: number;
}

export function buildPendingChangeCancelAuthTypedData(
  domain: Eip712Domain,
  m: PendingChangeCancelAuthMessage,
): TypedDataDefinition {
  return {
    domain,
    types: PENDING_CHANGE_CANCEL_AUTH_TYPES,
    primaryType: "PendingChangeCancelAuth",
    message: { subId: m.subId, newSubId: m.newSubId, nonce: m.nonce, deadline: m.deadline },
  };
}

export function signPendingChangeCancelAuth(
  account: LocalAccount,
  domain: Eip712Domain,
  m: PendingChangeCancelAuthMessage,
): Promise<Hex> {
  return account.signTypedData(buildPendingChangeCancelAuthTypedData(domain, m));
}
