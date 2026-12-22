import { z } from "zod";
import { zAddress, zSig, zAmount, zEpochSecs, zMethodDetails } from "./common.js";

const permit2Payload = z.object({
  type: z.literal("permit2"),
  from: zAddress,
  token: zAddress,
  amount: zAmount,
  spender: zAddress,
  nonce: zAmount,
  deadline: zEpochSecs,
  witness: z.object({ to: zAddress, facilitator: zAddress, validAfter: zEpochSecs }),
  signature: zSig,
});

/**
 * upto has no `hash` type: a fixed one-shot amount contradicts the
 * "authorize a ceiling, settle min(actual, ceiling)" semantics.
 */
export const uptoPayloadSchema = permit2Payload;
export type UptoPayload = z.infer<typeof uptoPayloadSchema>;

/** upto request: `amount` is the ceiling. */
export const uptoRequestSchema = z.object({
  amount: zAmount,
  currency: zAddress,
  recipient: zAddress,
  meter: z
    .object({ unit: z.string(), unitPrice: zAmount, description: z.string().optional() })
    .optional(),
  methodDetails: zMethodDetails.superRefine((details, ctx) => {
    if (!details.acceptedTypes.includes("permit2") || details.acceptedTypes.length !== 1) {
      ctx.addIssue({ code: z.ZodIssueCode.custom, message: "upto supports Permit2 only" });
    }
    if (!details.permit2?.facilitator) {
      ctx.addIssue({ code: z.ZodIssueCode.custom, message: "upto requires Permit2 facilitator binding" });
    }
  }),
});
export type UptoRequest = z.infer<typeof uptoRequestSchema>;
