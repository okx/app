import { AppSdkError } from "../core/errors.js";
import type { Intent, Receipt } from "../core/types.js";
import type { OfferResponse } from "./types.js";

export interface ResponseBinding {
  offerId: string;
  intent?: Intent | undefined;
  payer?: string | undefined;
  channelId?: string | undefined;
}

/** Check only actual API fields. Optional fields stay optional, mismatches never do. */
export function assertResponseBinding(value: unknown, expected: ResponseBinding): void {
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    throw new AppSdkError("invalid_params", "invalid Facilitator response");
  }
  const row = value as Record<string, unknown>;
  for (const [field, wanted] of Object.entries({ protocol: "app/1", method: "evm", offerId: expected.offerId,
    intent: expected.intent, payer: expected.payer })) {
    const actual = row[field];
    if (actual != null && wanted != null &&
        (typeof actual !== "string" || actual.toLowerCase() !== wanted.toLowerCase())) {
      throw new AppSdkError("invalid_params", `Facilitator response ${field} binding mismatch`);
    }
  }
  if (expected.channelId && row.session && typeof row.session === "object") {
    const channelId = (row.session as Record<string, unknown>).channelId;
    if (typeof channelId !== "string" || channelId.toLowerCase() !== expected.channelId.toLowerCase()) {
      throw new AppSdkError("invalid_params", "Facilitator response channel binding mismatch");
    }
  }
}

export function assertReceipt(value: unknown, expected: ResponseBinding): asserts value is Receipt {
  assertResponseBinding(value, expected);
  const row = value as Record<string, unknown>;
  if (!["success", "pending", "failed", "timeout"].includes(String(row.status)) ||
      typeof row.success !== "boolean" ||
      (row.status === "success" && row.success === false) ||
      (row.settledAmount != null && (typeof row.settledAmount !== "string" || !/^(0|[1-9][0-9]*)$/.test(row.settledAmount))) ||
      (row.reference != null && typeof row.reference !== "string")) {
    throw new AppSdkError("invalid_params", "invalid Facilitator receipt");
  }
}

export function assertOffer(value: unknown, expected: ResponseBinding): asserts value is OfferResponse {
  assertResponseBinding(value, expected);
  if (!["success", "pending", "settling", "failed", "timeout"].includes(String((value as OfferResponse).status))) {
    throw new AppSdkError("invalid_params", "invalid Facilitator offer status");
  }
}
