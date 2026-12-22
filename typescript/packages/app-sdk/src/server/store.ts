import type { Intent, Receipt, ReceiptStatus } from "../core/types.js";

export interface ResourceBinding {
  method: string;
  url: string;
}

/** Identity of an accepted initial CREATE, derived from its original signed terms. */
export interface SubscriptionCreateBinding {
  subId: string;
  payer: string;
  chainId: number;
  token: string;
  recipient: string;
  planId: string;
}

export interface OfferRecord {
  offerId: string;
  intent: Intent;
  status: ReceiptStatus | "settling";
  settledAmount: string;
  refundedTotal: string;
  detail: unknown;
  /** Immutable economic terms captured when the 402 was issued. */
  offered: unknown;
  /** Last receipt, retained so a successful offer replay is stable and side-effect free. */
  receipt?: Receipt;
  /** Settlement attempts, including pending/timeout receipts, keyed by an operation/fingerprint id. */
  attempts?: Record<string, Receipt>;
  /** Seller-local HTTP scope. Never changes the Facilitator signing wire. */
  resourceBinding?: ResourceBinding;
  resourceScope?: string;
  /** Original payload/source and canonical credentialDigest/payer. Persist all fields;
   * legacy attempts without a digest cannot authorize cached or pending replay. */
  attemptDetails?: Record<string, unknown>;
  /** Initial CREATE recovery must not follow a later change on the same offerId. */
  subscriptionCreateBindings?: Record<string, SubscriptionCreateBinding>;
  /** Successful effects already applied to local lifecycle state. */
  appliedAttempts?: Record<string, boolean>;
  /** Accepted payment whose local effect still needs reconciliation; never resubmit it. */
  applicationErrors?: Record<string, boolean>;
  /** Write-ahead records for Seller-initiated mutations (no private keys). */
  mutations?: Record<string, { status: "submitting" | "unknown" | "accepted"; request: unknown; terms: string; receipt?: Receipt }>;
}

export interface OfferStore {
  get(offerId: string): Promise<OfferRecord | undefined>;
  update(
    offerId: string,
    fn: (current: OfferRecord | undefined) => OfferRecord,
  ): Promise<OfferRecord>;
  list(): Promise<OfferRecord[]>;
  remove(offerId: string): Promise<void>;
  /**
   * Serialize the full read → Facilitator call → persist transaction for one offer.
   * Production implementations must hold a cross-process lock for the callback.
   */
  executeAtomically<T>(offerId: string, fn: () => Promise<T>): Promise<T>;
}

/** Process-local development/test store. Production mode rejects this implicit default. */
export class MemoryOfferStore implements OfferStore {
  private readonly offers = new Map<string, OfferRecord>();
  private readonly tails = new Map<string, Promise<void>>();

  async get(offerId: string): Promise<OfferRecord | undefined> {
    return this.offers.get(offerId);
  }

  async update(
    offerId: string,
    fn: (current: OfferRecord | undefined) => OfferRecord,
  ): Promise<OfferRecord> {
    const next = fn(this.offers.get(offerId));
    this.offers.set(offerId, next);
    return next;
  }

  async list(): Promise<OfferRecord[]> {
    return [...this.offers.values()];
  }

  async remove(offerId: string): Promise<void> {
    this.offers.delete(offerId);
  }

  async executeAtomically<T>(offerId: string, fn: () => Promise<T>): Promise<T> {
    const previous = this.tails.get(offerId) ?? Promise.resolve();
    let release!: () => void;
    const gate = new Promise<void>((resolve) => { release = resolve; });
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

export function pendingOffer(
  offerId: string,
  intent: Intent,
  offered: unknown,
): OfferRecord {
  return {
    offerId,
    intent,
    status: "pending",
    settledAmount: "",
    refundedTotal: "0",
    detail: null,
    offered,
  };
}
