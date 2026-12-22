import type { Challenge } from "../core/types.js";
import { encodeJcsB64 } from "../core/jcs.js";

/**
 * Validate the Buyer echo against Seller-authoritative terms without rewriting
 * the challenge. Rewriting `request` would invalidate the challenge HMAC.
 * Full realm/expiry/replay checks are performed by `settleCredential`.
 */
export function toChallengeEcho(clientChallenge: Challenge, authoritativeRequest: unknown): Challenge {
  if (clientChallenge.request !== encodeJcsB64(authoritativeRequest)) {
    throw new Error("settle request does not match the offered terms");
  }
  return clientChallenge;
}
