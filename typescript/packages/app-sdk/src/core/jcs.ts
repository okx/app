import { base64urlEncode, base64urlDecode } from "./base64url.js";

/**
 * RFC 8785 (JCS) canonicalization for the JSON subset used by APP/1 wire
 * objects: object / array / string / safe-integer number / boolean / null.
 *
 * Big integers (amounts, nonces) are always carried as decimal strings, so the
 * only numbers reaching this function are small safe integers (chainId, uint48
 * subscription fields), for which `JSON.stringify` already matches RFC 8785.
 * Unsupported inputs (undefined, float / unsafe number, bigint, function) throw
 * to prevent inconsistent wire encodings.
 */
export function canonicalize(value: unknown): string {
  return build(value);
}

function build(v: unknown): string {
  if (v === null) return "null";
  const t = typeof v;
  if (t === "string") return JSON.stringify(v);
  if (t === "boolean") return v ? "true" : "false";
  if (t === "number") {
    if (!Number.isFinite(v as number) || !Number.isSafeInteger(v as number)) {
      throw new Error(`canonicalize: unsupported number ${String(v)} (use a decimal string)`);
    }
    return JSON.stringify(v);
  }
  if (Array.isArray(v)) return "[" + v.map(build).join(",") + "]";
  if (t === "object") {
    const obj = v as Record<string, unknown>;
    const keys = Object.keys(obj)
      .filter((k) => obj[k] !== undefined)
      .sort(); // default JS string sort = UTF-16 code-unit order = RFC 8785
    return "{" + keys.map((k) => JSON.stringify(k) + ":" + build(obj[k])).join(",") + "}";
  }
  throw new Error(`canonicalize: unsupported type ${t}`);
}

/**
 * JCS-canonicalize then base64url (no padding). Used for challenge.request /
 * opaque and other fields that must be byte-identical across implementations.
 */
export function encodeJcsB64(value: unknown): string {
  return base64urlEncode(canonicalize(value));
}

/** Inverse of {@link encodeJcsB64}: base64url-decode then JSON.parse. */
export function decodeJcsB64<T = unknown>(s: string): T {
  return JSON.parse(base64urlDecode(s)) as T;
}
