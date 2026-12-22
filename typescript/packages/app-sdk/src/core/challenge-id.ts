import type { Challenge } from "./types.js";

/** APP/1 challenge binding using HMAC-SHA256 and unpadded base64url. */
export async function computeChallengeId(
  secret: string | Uint8Array,
  challenge: Omit<Challenge, "id"> | Challenge,
): Promise<string> {
  const input = [
    challenge.protocol,
    challenge.realm,
    challenge.method,
    challenge.intent,
    challenge.request,
    challenge.expires,
    challenge.opaque,
  ].join("|");
  const bytes = typeof secret === "string" ? new TextEncoder().encode(secret) : secret;
  const key = await crypto.subtle.importKey(
    "raw",
    bytes,
    { name: "HMAC", hash: "SHA-256" },
    false,
    ["sign"],
  );
  const tag = new Uint8Array(await crypto.subtle.sign("HMAC", key, new TextEncoder().encode(input)));
  let binary = "";
  for (const byte of tag) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

export async function verifyChallengeId(
  secret: string | Uint8Array,
  challenge: Challenge,
): Promise<boolean> {
  const expected = await computeChallengeId(secret, challenge);
  if (expected.length !== challenge.id.length) return false;
  let difference = 0;
  for (let i = 0; i < expected.length; i++) {
    difference |= expected.charCodeAt(i) ^ challenge.id.charCodeAt(i);
  }
  return difference === 0;
}

/** Kept for callers that need an independent business id. Challenges use offerId by default. */
export function newChallengeId(): string {
  return crypto.randomUUID();
}
