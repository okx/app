import { KNOWN_REASONS } from "../core/errors.js";

/** Only protocol values may cross the Facilitator error boundary. */
export function knownReason(value: unknown): string | undefined {
  return typeof value === "string" && KNOWN_REASONS.has(value) ? value : undefined;
}

/** Handles both direct responses and receipts replayed from an earlier SDK version. */
export function safePaymentResponse<T>(value: T): T {
  if (!value || typeof value !== "object" || Array.isArray(value)) return value;
  const row = value as Record<string, unknown>;
  const rejected = row.valid === false;
  const failed = row.status === "failed";
  const fields = ["error_reason", "error_message", "errorReason", "errorMessage", "msg", "message"];
  if (!rejected && !failed && !fields.some(field => field in row)) return value;

  const reason = knownReason(row.errorReason || row.error_reason) ??
    (rejected ? "invalid_params" : "internal_error");
  const safe = { ...row };
  for (const field of fields) delete safe[field];
  if (rejected || failed || row.errorReason || row.error_reason) {
    safe.errorReason = reason;
    safe.errorMessage = reason;
  }
  return safe as T;
}
