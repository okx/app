import type { Address, Hex, LocalAccount, TypedDataDefinition } from "viem";
import { EIP712_DOMAIN_TYPE_NO_VERSION } from "./domain.js";

/** Permit2 canonical domain (no `version` field). */
export interface Permit2Domain {
  name: "Permit2";
  chainId: number;
  verifyingContract: Address;
}

export function permit2Domain(chainId: number, permit2Address: Address): Permit2Domain {
  return { name: "Permit2", chainId, verifyingContract: permit2Address };
}

/**
 * Witness type names and field definitions must match the verifier byte for byte.
 */
export interface WitnessSpec {
  typeName: string;
  fields: ReadonlyArray<{ name: string; type: string }>;
  message: Record<string, unknown>;
}

/**
 * The `charge` witness binds the recipient and the earliest valid transfer time.
 * `validAfter` defaults to zero. Use {@link meteredWitness} for `upto`.
 */
export function appWitness(to: Address, validAfter: string | bigint = "0"): WitnessSpec {
  return {
    typeName: "Witness",
    fields: [
      { name: "to", type: "address" },
      { name: "validAfter", type: "uint256" },
    ],
    message: { to, validAfter: BigInt(validAfter) },
  };
}

/**
 * The `upto` witness also binds the Facilitator authorized to settle the measured amount.
 * Use the address from `methodDetails.permit2.facilitator` in the quote.
 */
export function meteredWitness(to: Address, facilitator: Address, validAfter: string | bigint = "0"): WitnessSpec {
  return {
    typeName: "Witness",
    fields: [
      { name: "to", type: "address" },
      { name: "facilitator", type: "address" },
      { name: "validAfter", type: "uint256" },
    ],
    message: { to, facilitator, validAfter: BigInt(validAfter) },
  };
}

export interface Permit2TransferMessage {
  token: Address;
  amount: bigint | string;
  spender: Address;
  nonce: bigint | string;
  deadline: bigint | string;
}

/**
 * Build a Permit2 `PermitWitnessTransferFrom` (SignatureTransfer) typed data
 * with a caller-supplied witness struct. Used by `permit2` credentials
 * (charge/upto, and `seller-permit2` refunds).
 */
export function buildPermit2WitnessTransferTypedData(
  domain: Permit2Domain,
  m: Permit2TransferMessage,
  witness: WitnessSpec,
): TypedDataDefinition {
  const types: Record<string, ReadonlyArray<{ name: string; type: string }>> = {
    EIP712Domain: EIP712_DOMAIN_TYPE_NO_VERSION,
    PermitWitnessTransferFrom: [
      { name: "permitted", type: "TokenPermissions" },
      { name: "spender", type: "address" },
      { name: "nonce", type: "uint256" },
      { name: "deadline", type: "uint256" },
      { name: "witness", type: witness.typeName },
    ],
    TokenPermissions: [
      { name: "token", type: "address" },
      { name: "amount", type: "uint256" },
    ],
    [witness.typeName]: witness.fields,
  };
  const typedData = {
    domain,
    types,
    primaryType: "PermitWitnessTransferFrom",
    message: {
      permitted: { token: m.token, amount: BigInt(m.amount) },
      spender: m.spender,
      nonce: BigInt(m.nonce),
      deadline: BigInt(m.deadline),
      witness: witness.message,
    },
  };
  // Witness struct is caller-supplied (dynamic type name), so viem's strict
  // `TypedData` index-signature types cannot be satisfied statically.
  return typedData as unknown as TypedDataDefinition;
}

/** Sign a Permit2 witness-transfer with a viem account. Returns the 65-byte sig. */
export async function signPermit2WitnessTransfer(
  account: LocalAccount,
  domain: Permit2Domain,
  m: Permit2TransferMessage,
  witness: WitnessSpec,
): Promise<Hex> {
  return account.signTypedData(buildPermit2WitnessTransferTypedData(domain, m, witness));
}
