import { encodeJcsB64, decodeJcsB64 } from "./jcs.js";

/** Generate a v4 UUID via Web Crypto (available in Node >=20 and browsers). */
export function newOfferId(): string {
  return crypto.randomUUID();
}

export function putOfferId(map: Record<string, string>, id: string): Record<string, string> {
  return { ...map, offerId: id };
}

/**
 * Encode an opaque map as base64url(JCS). All values must be strings,
 * and the map must include `offerId`.
 */
export function buildOpaque(map: Record<string, string>): string {
  for (const [k, v] of Object.entries(map)) {
    if (typeof v !== "string") throw new Error(`opaque value for "${k}" must be a string`);
  }
  if (!map.offerId) throw new Error("opaque must contain offerId");
  return encodeJcsB64(map);
}

export function parseOpaque(opaque: string): Record<string, string> {
  const value = decodeJcsB64<unknown>(opaque);
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    throw new Error("opaque must decode to an object");
  }
  for (const [key, item] of Object.entries(value)) {
    if (typeof item !== "string") throw new Error(`opaque value for "${key}" must be a string`);
  }
  return value as Record<string, string>;
}

export function readOfferId(opaque: string): string {
  const id = parseOpaque(opaque).offerId;
  if (!id) throw new Error("opaque missing offerId");
  return id;
}
