import type { Challenge, Receipt, Intent, Method } from "../core/types.js";

/** GET /capabilities response. SDK must treat this as authoritative. */
export interface CapabilitiesResponse {
  protocol: "app/1";
  methods: {
    evm: {
      chains: number[];
      permit2Address: string;
      feePayer: boolean;
      exactPermit2Proxy?: string;
      uptoPermit2Proxy?: string;
      facilitator?: string;
      [key: string]: unknown;
    };
  };
  /** `intents[intent][method]` = usable signature types; missing = unsupported. */
  intents: Record<string, Record<string, string[]>>;
}

export interface VerifyRequest {
  challenge: Challenge;
  source?: string;
  payload: unknown;
}
export interface VerifyResponse {
  valid: boolean;
  payer?: string;
  errorReason?: string;
  errorMessage?: string;
}

export interface SettleRequest {
  challenge: Challenge;
  source?: string;
  payload: unknown;
  /** Only for intent=upto: settle min(actualAmount, ceiling). */
  actualAmount?: string;
  /** true = block until on-chain terminal state or timeout. */
  syncSettle?: boolean;
}

export interface RefundApiRequest {
  originOfferId: string;
  refundOfferId: string;
  amount: string;
  reason?: string;
  payload: unknown;
  syncSettle?: boolean;
}

export interface OfferSessionBlock {
  channelId: string;
  deposit: string;
  cumulativeAmount: string;
  settledOnChain: string;
  sessionStatus: "OPEN" | "CLOSING" | "CLOSED";
}
export interface OfferSubscriptionBlock {
  subId: string;
  planId: string;
  currentPeriod: number;
  lastChargedPeriod: number;
  nextChargeAt: string;
  pendingChange?: unknown | null;
}
export interface OfferResponse {
  offerId: string;
  intent: Intent | "refund";
  method: Method;
  status: "pending" | "settling" | "success" | "failed" | "timeout";
  chainId: number;
  token: string;
  amount: string;
  settledAmount?: string;
  refundedTotal: string;
  payer: string;
  recipient: string;
  reference?: string;
  externalId?: string;
  resource?: { url?: string; description?: string };
  originOfferId?: string;
  createTime: string;
  updateTime: string;
  session?: OfferSessionBlock;
  subscription?: OfferSubscriptionBlock;
}

export interface OfferTransaction {
  type: "charge" | "refund";
  refundOfferId?: string;
  amount: string;
  status: string;
  reference?: string;
  reason?: string;
  timestamp: string;
}
export interface OfferTransactionsResponse {
  offerId: string;
  settledAmount?: string;
  refundedTotal: string;
  transactions: OfferTransaction[];
}

export interface SessionCloseApiRequest {
  offerId: string;
  channelId: string;
  cumulativeAmount: string;
  /** Empty string = waiver branch (cumulativeAmount <= settledOnChain). */
  voucherSignature: string;
  payeeSignature: string;
  nonce: string;
  deadline: string;
  syncSettle?: boolean;
}

export interface SubscriptionChargeApiRequest {
  offerId: string;
  syncSettle?: boolean;
}
export interface SubscriptionChargeResponse extends Receipt {
  period: number;
  planChangeTriggered?: boolean;
  newSubId?: string;
}

export interface CancelAuthorization {
  action: number;
  initiator: number;
  subId: string;
  nonce: string;
  deadline: number;
  signature: string;
}
export interface SubscriptionCancelApiRequest {
  offerId: string;
  cancelAuthorization: CancelAuthorization;
  syncSettle?: boolean;
}
export interface SubscriptionCancelResponse {
  success: boolean;
  status: string;
  offerId: string;
  reference?: string;
}

export interface PendingChangeCancelAuthorization {
  subId: string;
  newSubId: string;
  nonce: string;
  deadline: number;
  signature: string;
}
export interface SubscriptionCancelPendingChangeApiRequest {
  offerId: string;
  authorization: PendingChangeCancelAuthorization;
  syncSettle?: boolean;
}

export interface SubscriptionAllowanceStatusQuery {
  buyer: string;
  token: string;
  chainId: number;
}

/**
 * Before signing `PermitSingle`, read the current uint48 nonce for the
 * owner, token and spender. A stale nonce invalidates the signature.
 */
export interface SubscriptionAllowanceStatusResponse {
  nonce: number;
  approvedAmount: string;
  expiration: number;
  reservedAmount: string;
  reservedExpiration?: number;
  tokenBalance: string;
  availableAmount: string;
  permit2Allowance: string;
  subscriptionContract: string;
  permit2Contract: string;
}

export interface SubscriptionListQuery {
  buyer: string;
  /** Page size accepted by the Facilitator. */
  limit?: number;
  offset?: number;
}

export interface BuyerSubscriptionItem {
  offerId: string;
  subId: string;
  chainIndex: number;
  state: number;
  payer: string;
  token: string;
  amountPerPeriod: string;
  periodSec: number;
  /** 0=fixed_seconds, 1=calendar_month. */
  periodMode: number;
  maxPeriods: number;
  startAt: number;
  billingAnchorAt: number;
  initialChargePeriods: number;
  initialChargeAmount: string;
  lastChargedPeriod: number;
  totalPulled: string;
  planId: string;
  planTier: number;
  changedToSubId?: string | null;
  isActive: boolean;
  serviceEnded: boolean;
  currentPeriod: number;
  elapsedPeriods: number;
  nextChargeableAt?: number | null;
}

export interface BuyerSubscriptionsResponse {
  subscriptions: BuyerSubscriptionItem[];
}
