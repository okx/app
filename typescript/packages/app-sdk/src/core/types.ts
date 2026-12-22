export type Method = "evm";
export type Intent = "charge" | "upto" | "session" | "subscription" | "refund";
export type ReceiptStatus = "success" | "pending" | "failed" | "timeout";

/**
 * Decoded challenge (the auth-params of `WWW-Authenticate: Payment`). `opaque`
 * and `request` stay base64url-encoded here; use `offer.ts` / `decodeJcsB64`
 * to read their contents.
 */
export interface Challenge {
  id: string;
  realm: string;
  protocol: "app/1";
  method: Method;
  intent: Exclude<Intent, "refund">;
  /** ISO 8601. */
  expires: string;
  /** base64url(JCS flat string->string map); must carry `offerId`. */
  opaque: string;
  /** base64url(JCS-JSON). */
  request: string;
}

/** Facilitator settlement response (also the decoded `Payment-Receipt`). */
export interface Receipt {
  success: boolean;
  status: ReceiptStatus;
  protocol: "app/1";
  method: Method;
  intent?: Intent;
  offerId?: string;
  payer?: string;
  reference?: string;
  settledAmount?: string;
  fee?: string;
  timestamp: string;
  errorReason?: string;
  errorMessage?: string;
}
