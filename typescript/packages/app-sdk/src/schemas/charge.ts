import { z } from "zod";
import { zAddress, zHex32, zSig, zAmount, zEpochSecs, zResource, zMethodDetails } from "./common.js";

const authorizationPayload = z.object({
  type: z.literal("authorization"),
  from: zAddress,
  to: zAddress,
  value: zAmount,
  validAfter: zEpochSecs,
  validBefore: zEpochSecs,
  nonce: zHex32,
  signature: zSig,
});

const permit2Payload = z.object({
  type: z.literal("permit2"),
  from: zAddress,
  token: zAddress,
  amount: zAmount,
  spender: zAddress,
  nonce: zAmount,
  deadline: zEpochSecs,
  witness: z.object({ to: zAddress, validAfter: zEpochSecs }),
  signature: zSig,
});

const hashPayload = z.object({
  type: z.literal("hash"),
  from: zAddress,
  to: zAddress,
  value: zAmount,
  txHash: zHex32,
});

export const chargePayloadSchema = z.discriminatedUnion("type", [
  authorizationPayload,
  permit2Payload,
  hashPayload,
]);
export type ChargePayload = z.infer<typeof chargePayloadSchema>;

/**
 * charge request (challenge.request decoded). `recipient` / `currency` /
 * `amount` are the pricing terms; `methodDetails.permit2.spender` is the
 * Facilitator proxy the Buyer must approve.
 */
export const chargeRequestSchema = z.object({
  amount: zAmount,
  currency: zAddress,
  recipient: zAddress,
  externalId: z.string().optional(),
  methodDetails: zMethodDetails,
  resource: zResource,
});
export type ChargeRequest = z.infer<typeof chargeRequestSchema>;
