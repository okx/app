import { z } from "zod";
import { zAddress, zHex32, zSig, zAmount, zEpochSecs, zMethodDetails } from "./common.js";

const eip3009Auth = z.object({
  from: zAddress,
  to: zAddress,
  value: zAmount,
  validAfter: zEpochSecs,
  validBefore: zEpochSecs,
  nonce: zHex32,
});

const openPayload = z.object({
  action: z.literal("open"),
  type: z.enum(["authorization", "hash"]),
  channelId: zHex32,
  authorization: eip3009Auth.optional(),
  signature: zSig.optional(),
  hash: zHex32.optional(),
  salt: zHex32,
  authorizedSigner: zAddress.optional(),
});

const topupPayload = z.object({
  action: z.literal("topup"),
  type: z.enum(["authorization", "hash"]),
  channelId: zHex32,
  authorization: eip3009Auth.optional(),
  signature: zSig.optional(),
  hash: zHex32.optional(),
  additionalDeposit: zAmount,
  topUpSalt: zHex32,
});

const voucherPayload = z.object({
  action: z.literal("voucher"),
  channelId: zHex32,
  cumulativeAmount: zAmount,
  voucherSignature: zSig,
  payeeSignature: zSig.optional(),
  nonce: zAmount.optional(),
  deadline: zEpochSecs.optional(),
});

const closePayload = z.object({
  action: z.literal("close"),
  channelId: zHex32,
  cumulativeAmount: zAmount,
  signature: z.union([zSig, z.literal("")]).default(""),
});

export const sessionPayloadSchema = z.discriminatedUnion("action", [
  openPayload,
  topupPayload,
  voucherPayload,
  closePayload,
]);
export type SessionPayload = z.infer<typeof sessionPayloadSchema>;

/** session request: deposit + escrow contract + token/recipient. */
export const sessionRequestSchema = z.object({
  amount: zAmount,
  currency: zAddress,
  recipient: zAddress,
  channelContract: zAddress,
  methodDetails: zMethodDetails,
});
export type SessionRequest = z.infer<typeof sessionRequestSchema>;
