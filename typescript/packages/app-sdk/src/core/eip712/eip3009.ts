import type { Address, Hex, LocalAccount, TypedDataDefinition } from "viem";
import { EIP712_DOMAIN_TYPE, type Eip712Domain } from "./domain.js";

const TRANSFER_WITH_AUTHORIZATION_TYPES = {
  EIP712Domain: EIP712_DOMAIN_TYPE,
  TransferWithAuthorization: [
    { name: "from", type: "address" },
    { name: "to", type: "address" },
    { name: "value", type: "uint256" },
    { name: "validAfter", type: "uint256" },
    { name: "validBefore", type: "uint256" },
    { name: "nonce", type: "bytes32" },
  ],
} as const;

/**
 * Same field layout as `TransferWithAuthorization`, but a distinct struct
 * name — which changes the EIP-712 typehash and therefore the recovered
 * signer. The session escrow forwards funds
 * via `receiveWithAuthorization`, not `transferWithAuthorization`, so
 * verification for session open/top-up uses this typehash.
 * A `TransferWithAuthorization` signature is not interchangeable.
 */
const RECEIVE_WITH_AUTHORIZATION_TYPES = {
  EIP712Domain: EIP712_DOMAIN_TYPE,
  ReceiveWithAuthorization: [
    { name: "from", type: "address" },
    { name: "to", type: "address" },
    { name: "value", type: "uint256" },
    { name: "validAfter", type: "uint256" },
    { name: "validBefore", type: "uint256" },
    { name: "nonce", type: "bytes32" },
  ],
} as const;

export interface Eip3009Message {
  from: Address;
  to: Address;
  value: bigint | string;
  validAfter: bigint | string;
  validBefore: bigint | string;
  /** bytes32 (0x + 64 hex). */
  nonce: Hex;
}

/**
 * Build the EIP-3009 `TransferWithAuthorization` typed data signed under the
 * token's own domain. Used for `authorization` credentials on charge/upto,
 * and for `seller-eip3009` refunds (Seller as payer) — both a direct
 * transfer, not an escrow forward. NOT for session open/topUp — see
 * {@link buildReceiveWithAuthorizationTypedData}.
 */
export function buildEip3009TypedData(domain: Eip712Domain, m: Eip3009Message): TypedDataDefinition {
  return {
    domain,
    types: TRANSFER_WITH_AUTHORIZATION_TYPES,
    primaryType: "TransferWithAuthorization",
    message: {
      from: m.from,
      to: m.to,
      value: BigInt(m.value),
      validAfter: BigInt(m.validAfter),
      validBefore: BigInt(m.validBefore),
      nonce: m.nonce,
    },
  };
}

/**
 * Build the EIP-3009 `ReceiveWithAuthorization` typed data — same fields as
 * `TransferWithAuthorization`, different struct name/typehash. Required for
 * session open/topUp: the channel escrow contract forwards the deposit via
 * `receiveWithAuthorization`, and the Facilitator verifies the signature
 * against that typehash specifically.
 */
export function buildReceiveWithAuthorizationTypedData(domain: Eip712Domain, m: Eip3009Message): TypedDataDefinition {
  return {
    domain,
    types: RECEIVE_WITH_AUTHORIZATION_TYPES,
    primaryType: "ReceiveWithAuthorization",
    message: {
      from: m.from,
      to: m.to,
      value: BigInt(m.value),
      validAfter: BigInt(m.validAfter),
      validBefore: BigInt(m.validBefore),
      nonce: m.nonce,
    },
  };
}

/** Sign an EIP-3009 `TransferWithAuthorization` with a viem account. Returns the 65-byte sig. */
export async function signEip3009(
  account: LocalAccount,
  domain: Eip712Domain,
  m: Eip3009Message,
): Promise<Hex> {
  return account.signTypedData(buildEip3009TypedData(domain, m));
}

/** Sign an EIP-3009 `ReceiveWithAuthorization` with a viem account. Returns the 65-byte sig. */
export async function signReceiveWithAuthorization(
  account: LocalAccount,
  domain: Eip712Domain,
  m: Eip3009Message,
): Promise<Hex> {
  return account.signTypedData(buildReceiveWithAuthorizationTypedData(domain, m));
}
