import { z } from "zod";
import { zAddress, zHex32, zSig, zAmount, zEpochSecs } from "./common.js";

const sellerEip3009 = z.object({
  type: z.literal("seller-eip3009"),
  from: zAddress,
  to: zAddress,
  value: zAmount,
  nonce: zHex32,
  validAfter: zEpochSecs,
  validBefore: zEpochSecs,
  signature: zSig,
});

const sellerPermit2 = z.object({
  type: z.literal("seller-permit2"),
  from: zAddress,
  to: zAddress,
  value: zAmount,
  nonce: zAmount,
  signature: zSig,
});

export const refundPayloadSchema = z.discriminatedUnion("type", [sellerEip3009, sellerPermit2]);
export type RefundPayload = z.infer<typeof refundPayloadSchema>;

/** POST /refund request envelope (refund is not a challenge flow). */
export const refundRequestSchema = z.object({
  originOfferId: z.string(),
  refundOfferId: z.string(),
  amount: zAmount,
  reason: z.string().optional(),
  syncSettle: z.boolean().optional(),
});
export type RefundRequest = z.infer<typeof refundRequestSchema>;
