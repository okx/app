import type { Address, Hex, LocalAccount, TypedDataDefinition } from "viem";
import { verifyTypedData } from "viem";
import { EIP712_DOMAIN_TYPE } from "./domain.js";

/**
 * `Voucher(bytes32 channelId, uint128 cumulativeAmount)`, same domain as
 * {@link buildChannelAuthorizationTypedData} ("EVM Payment Channel" / "1" /
 * the channel contract). Signed by the payer (or the channel's
 * `authorizedSigner`) and verified locally by the Seller before it is
 * trusted for metering or forwarded to the Facilitator.
 */
const VOUCHER_TYPES = {
  EIP712Domain: EIP712_DOMAIN_TYPE,
  Voucher: [
    { name: "channelId", type: "bytes32" },
    { name: "cumulativeAmount", type: "uint128" },
  ],
} as const;

export interface VerifyVoucherParams {
  channelContract: Address;
  chainId: number;
  channelId: Hex;
  cumulativeAmount: string | bigint;
  signature: Hex;
  /** The payer, or the channel's `authorizedSigner` if one was set at open time. */
  expectedSigner: Address;
}

/** Verify that a channel voucher signature was produced by `expectedSigner`. */
export function verifyVoucher(params: VerifyVoucherParams): Promise<boolean> {
  // Providing types.EIP712Domain (needed for external signers, see domain.ts)
  // makes viem infer domain.chainId as bigint from the declared uint256 type;
  // every real EIP-712 domain (MetaMask et al.) uses a plain number for
  // chainId regardless, so this is a type-level-only mismatch.
  return verifyTypedData({
    domain: {
      name: "EVM Payment Channel",
      version: "1",
      chainId: params.chainId,
      verifyingContract: params.channelContract,
    },
    types: VOUCHER_TYPES,
    primaryType: "Voucher",
    message: {
      channelId: params.channelId,
      cumulativeAmount: BigInt(params.cumulativeAmount),
    },
    address: params.expectedSigner,
    signature: params.signature,
  } as Parameters<typeof verifyTypedData>[0]);
}

export interface VoucherMessage {
  channelContract: Address;
  chainId: number;
  channelId: Hex;
  cumulativeAmount: string | bigint;
}

/** Build the `Voucher` typed data the payer (or `authorizedSigner`) signs. */
export function buildVoucherTypedData(m: VoucherMessage): TypedDataDefinition {
  return {
    domain: {
      name: "EVM Payment Channel",
      version: "1",
      chainId: m.chainId,
      verifyingContract: m.channelContract,
    },
    types: VOUCHER_TYPES,
    primaryType: "Voucher",
    message: {
      channelId: m.channelId,
      cumulativeAmount: BigInt(m.cumulativeAmount),
    },
  };
}

export function signVoucher(signer: LocalAccount, m: VoucherMessage): Promise<Hex> {
  return signer.signTypedData(buildVoucherTypedData(m));
}

export function buildChannelAuthorizationTypedData(input: {
  action: "SettleAuthorization" | "CloseAuthorization";
  channelContract: Address;
  chainId: number;
  channelId: Hex;
  cumulativeAmount: string;
  nonce: string;
  deadline: string;
}): TypedDataDefinition {
  return {
    domain: {
      name: "EVM Payment Channel",
      version: "1",
      chainId: input.chainId,
      verifyingContract: input.channelContract,
    },
    types: {
      EIP712Domain: EIP712_DOMAIN_TYPE,
      [input.action]: [
        { name: "channelId", type: "bytes32" },
        { name: "cumulativeAmount", type: "uint128" },
        { name: "nonce", type: "uint256" },
        { name: "deadline", type: "uint256" },
      ],
    },
    primaryType: input.action,
    message: {
      channelId: input.channelId,
      cumulativeAmount: BigInt(input.cumulativeAmount),
      nonce: BigInt(input.nonce),
      deadline: BigInt(input.deadline),
    },
  } as unknown as TypedDataDefinition;
}

export function signChannelAuthorization(
  signer: LocalAccount,
  input: Parameters<typeof buildChannelAuthorizationTypedData>[0],
): Promise<Hex> {
  return signer.signTypedData(buildChannelAuthorizationTypedData(input));
}
