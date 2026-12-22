import type { Address } from "viem";

/** Standard EIP-712 domain (name + version + chainId + verifyingContract). */
export interface Eip712Domain {
  name: string;
  version: string;
  chainId: number;
  verifyingContract: Address;
}

/**
 * `types.EIP712Domain` for a domain WITH a `version` field. Required in the
 * raw `eth_signTypedData_v4` payload — viem's own `signTypedData`/
 * `hashTypedData` synthesize this internally and never require the caller to
 * supply it, but a typedData blob handed to a *different* signing backend
 * (e.g. a remote wallet's own hash-generation service) over JSON needs it
 * spelled out explicitly, or that backend has nothing telling it how to
 * encode the domain separator. Every builder in this module must include the
 * matching one of these two constants in its returned `types`.
 */
export const EIP712_DOMAIN_TYPE = [
  { name: "name", type: "string" },
  { name: "version", type: "string" },
  { name: "chainId", type: "uint256" },
  { name: "verifyingContract", type: "address" },
] as const;

/** `types.EIP712Domain` for a domain WITHOUT `version` (e.g. Permit2's own domain). */
export const EIP712_DOMAIN_TYPE_NO_VERSION = [
  { name: "name", type: "string" },
  { name: "chainId", type: "uint256" },
  { name: "verifyingContract", type: "address" },
] as const;

/**
 * Build an ERC-20 token's own EIP-712 domain, used by EIP-3009
 * `TransferWithAuthorization` (verified by the token contract, NOT the APP
 * domain). `name` / `version` are token-specific (e.g. USDT0) and must match
 * the deployed token's `DOMAIN_SEPARATOR`.
 */
export function tokenDomain(params: {
  name: string;
  version: string;
  chainId: number;
  token: Address;
}): Eip712Domain {
  return {
    name: params.name,
    version: params.version,
    chainId: params.chainId,
    verifyingContract: params.token,
  };
}
