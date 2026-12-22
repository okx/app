import { z } from "zod";
import { zAddress, zHex32, zSig, zAmount, zMethodDetails } from "./common.js";

/**
 * PermitSingle uses the current on-chain uint48 nonce for the allowance.
 * `expiration` and `sigDeadline` are numeric epoch seconds.
 *
 * The Buyer signs both the PermitSingle allowance and the EIP-712 SubscriptionTerms.
 * The terms bind the permit hash, salt and deadline to the plan and billing terms.
 */
export const subscriptionPayloadSchema = z.object({
  /** The Permit2 type tag is optional for subscription allowances. */
  type: z.literal("permit2").optional(),
  from: zAddress,
  token: zAddress,
  allowance: zAmount,
  spender: zAddress,
  nonce: z.number().int().nonnegative(),
  expiration: z.number().int().positive(),
  sigDeadline: z.number().int().positive(),
  signature: zSig,
  /** Buyer's EIP-712 signature over `SubscriptionTerms` (dual-signature). */
  termsSignature: zSig,
});
export type SubscriptionPayload = z.infer<typeof subscriptionPayloadSchema>;

/** One-time prepayment covering the first `periods` billing periods. */
export const initialChargeSchema = z.object({
  periods: z.number().int().positive(),
  amount: zAmount,
});
export type InitialCharge = z.infer<typeof initialChargeSchema>;

/** Subscription request timestamps use numeric epoch seconds. */
const zEpochSecsNumber = z.number().int().nonnegative();

/** The signed plan uses a bytes32 ID and a required uint8 tier. */
const planSchema = z.object({ id: zHex32, tier: z.number().int().min(0).max(255) });

/** Required only on the Buyer's signed echo, never on the Seller's unsigned quote. */
export const subscriptionSignedRequestFieldsSchema = z.object({
  termsDeadline: z.number().int().positive(),
  salt: zHex32,
  permitHash: zHex32,
});

export const subscriptionRequestSchema = z.object({
  amount: zAmount,
  currency: zAddress,
  recipient: zAddress,
  subscriptionContract: zAddress,
  maxPeriods: z.number().int().positive(),
  periodMode: z.enum(["fixed_seconds", "calendar_month"]),
  /** Zero for calendar months, positive for fixed-length periods. */
  periodSec: z.number().int().nonnegative(),
  billingAnchor: zEpochSecsNumber.optional(),
  /** Required on the wire. Zero starts at the current block time. Other values must be in the future. */
  startAt: zEpochSecsNumber,
  plan: planSchema,
  initialCharge: initialChargeSchema.optional(),
  changeFrom: z
    .object({ fromSubId: z.string(), effectiveAt: z.enum(["immediate", "period_end"]) })
    .optional(),
  /** The Buyer signs the exact Facilitator address selected by the Seller for this quote. */
  facilitator: zAddress,
  /** The Buyer adds these three required signed fields when echoing the Seller's quote. */
  termsDeadline: subscriptionSignedRequestFieldsSchema.shape.termsDeadline.optional(),
  salt: subscriptionSignedRequestFieldsSchema.shape.salt.optional(),
  permitHash: subscriptionSignedRequestFieldsSchema.shape.permitHash.optional(),
  methodDetails: zMethodDetails,
}).superRefine((request, ctx) => {
  if (request.periodMode === "calendar_month" && request.periodSec !== 0) {
    ctx.addIssue({ code: z.ZodIssueCode.custom, path: ["periodSec"], message: "must be 0 for calendar_month" });
  }
  if (request.periodMode === "fixed_seconds" && request.periodSec <= 0) {
    ctx.addIssue({ code: z.ZodIssueCode.custom, path: ["periodSec"], message: "must be positive for fixed_seconds" });
  }
  if (request.initialCharge && request.initialCharge.periods > request.maxPeriods) {
    ctx.addIssue({
      code: z.ZodIssueCode.custom,
      path: ["initialCharge", "periods"],
      message: "cannot exceed maxPeriods",
    });
  }
});
export type SubscriptionRequest = z.infer<typeof subscriptionRequestSchema>;
