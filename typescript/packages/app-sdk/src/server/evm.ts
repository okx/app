import { AppSdkError } from "../core/errors.js";

const EVM_ADDRESS = /^0x[0-9a-fA-F]{40}$/;

/** Canonical APP/1 wire form for EVM addresses. */
export function normalizeEvmAddress(value: string, field: string): `0x${string}` {
  if (!EVM_ADDRESS.test(value)) {
    throw new AppSdkError("invalid_params", `${field} must be a 0x-prefixed 20-byte address`);
  }
  return value.toLowerCase() as `0x${string}`;
}
