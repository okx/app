import { z } from "zod";

/** Lowercase 0x-prefixed 20-byte address. */
export const zAddress = z.string().regex(/^0x[0-9a-f]{40}$/, "expected lowercase 0x address");
/** 0x-prefixed 32-byte hex (bytes32). */
export const zHex32 = z.string().regex(/^0x[0-9a-f]{64}$/, "expected 0x + 64 hex");
/** 0x-prefixed 65-byte signature. The Facilitator checks the low-s requirement. */
export const zSig = z.string().regex(/^0x[0-9a-fA-F]{130}$/, "expected 0x + 130 hex");
/** Non-negative decimal integer string in base units (no float, no Number()). */
export const zAmount = z.string().regex(/^(0|[1-9][0-9]*)$/, "expected decimal integer string");
/** Epoch seconds as a decimal string. */
export const zEpochSecs = z.string().regex(/^(0|[1-9][0-9]*)$/, "expected epoch seconds string");
/** ISO 8601 timestamp. */
export const zIsoTime = z.string().datetime({ offset: true });
/** Optional resource block echoed on GET /offer (display / reconciliation only). */
export const zResource = z
  .object({ url: z.string(), description: z.string().optional() })
  .optional();

export const zPayloadKind = z.enum(["authorization", "permit2", "hash"]);

export const zMethodDetails = z.object({
  chainId: z.number().int().positive(),
  feePayer: z.boolean().optional(),
  acceptedTypes: z.array(zPayloadKind),
  permit2: z
    .object({
      permit2Address: zAddress,
      spender: zAddress,
      eip712Domain: z.record(z.string(), z.unknown()),
      facilitator: zAddress.optional(),
    })
    .passthrough()
    .optional(),
}).passthrough();
type ParsedMethodDetails = z.infer<typeof zMethodDetails>;
export type Permit2MethodDetails = NonNullable<ParsedMethodDetails["permit2"]>;
/** Core APP/1 fields plus facilitator-advertised method-specific extensions. */
export type MethodDetails = ParsedMethodDetails;
