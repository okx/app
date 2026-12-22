import type { Receipt } from "./types.js";
import { encodeJcsB64, decodeJcsB64 } from "./jcs.js";

/**
 * Encode a {@link Receipt} as the base64url(JCS) value for the
 * `Payment-Receipt` header (without the header name).
 */
export function encodeReceipt(r: Receipt): string {
  return encodeJcsB64(r);
}

/** Decode a `Payment-Receipt` header value (with or without the header name). */
export function decodeReceipt(header: string): Receipt {
  let h = header.trim();
  if (/^Payment-Receipt:/i.test(h)) h = h.slice(h.indexOf(":") + 1).trim();
  return decodeJcsB64<Receipt>(h);
}
