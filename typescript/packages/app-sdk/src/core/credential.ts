import type { Challenge } from "./types.js";
import { encodeJcsB64, decodeJcsB64 } from "./jcs.js";

export interface CredentialParts {
  challenge: Challenge;
  source?: string;
  payload: unknown;
}

/**
 * Serialize to the `Authorization: Payment <b64url(JCS)>` header value (without
 * the header name). Embeds the supplied challenge verbatim. Subscription callers
 * must first add their actual signed termsDeadline/salt/permitHash to request;
 * this serializer does not derive, guess, or add those Buyer-owned values.
 */
export function serializeCredential(input: CredentialParts): string {
  const body: Record<string, unknown> = { challenge: input.challenge, payload: input.payload };
  if (input.source !== undefined) body.source = input.source;
  return "Payment " + encodeJcsB64(body);
}

/** Parse an `Authorization: Payment <b64url>` header value back into parts. */
export function parseCredential(header: string): CredentialParts {
  let h = header.trim();
  if (/^Authorization:/i.test(h)) h = h.slice(h.indexOf(":") + 1).trim();
  if (!/^Payment\s/i.test(h)) throw new Error("Invalid Payment credential");
  const b64 = h.slice("Payment".length).trim();
  let body: CredentialParts;
  try {
    body = decodeJcsB64<CredentialParts>(b64);
  } catch {
    // Decoder errors may include fragments of the Authorization header.
    throw new Error("Invalid Payment credential");
  }
  const parts: CredentialParts = { challenge: body.challenge, payload: body.payload };
  if (body.source !== undefined) parts.source = body.source;
  return parts;
}
