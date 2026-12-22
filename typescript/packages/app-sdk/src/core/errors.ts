/** Facilitator error reasons marked retriable by the SDK. */
export const RETRIABLE_REASONS: ReadonlySet<string> = new Set([
  "insufficient_balance",
  "tx_not_confirmed",
  "internal_error",
]);

/** APP/1 error reasons recognized by this SDK. */
export const KNOWN_REASONS: ReadonlySet<string> = new Set([
  "unsupported_protocol",
  "unsupported_intent",
  "unsupported_type",
  "unsupported_chain",
  "invalid_params",
  "signature_invalid",
  "expired",
  "nonce_used",
  "duplicate_challenge",
  "duplicate_offer",
  "payer_blocked",
  "risk_address",
  "insufficient_balance",
  "tx_not_confirmed",
  "transfer_mismatch",
  "offer_not_found",
  "offer_not_refundable",
  "refund_exceeds_settled",
  "timeout",
  "internal_error",
]);

/** SDK error carrying the Facilitator errorReason and its retriability. */
export class AppSdkError extends Error {
  readonly reason: string;
  readonly retriable: boolean;

  constructor(reason: string, message?: string) {
    super(message ?? reason);
    this.name = "AppSdkError";
    this.reason = reason;
    this.retriable = RETRIABLE_REASONS.has(reason);
  }
}

/**
 * Build an {@link AppSdkError} from a Facilitator errorReason. Unknown reasons
 * are accepted (forward-compatible) and treated as non-retriable.
 */
export function errorFromReason(reason: string, message?: string): AppSdkError {
  return new AppSdkError(reason, message);
}
