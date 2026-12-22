import type { Challenge } from "./types.js";

const PARAM_ORDER = [
  "id",
  "realm",
  "protocol",
  "method",
  "intent",
  "expires",
  "opaque",
  "request",
] as const;

/**
 * Build the `WWW-Authenticate: Payment ...` header value (without the header
 * name). Params are emitted in a fixed order, each value double-quoted.
 */
export function buildChallengeHeader(c: Challenge): string {
  const parts = PARAM_ORDER.map((k) => `${k}="${escapeQuoted(String(c[k]))}"`);
  return "Payment " + parts.join(", ");
}

/**
 * Parse a `Payment ...` header value (with or without a `WWW-Authenticate:`
 * prefix) back into a {@link Challenge}.
 */
export function parseChallengeHeader(header: string): Challenge {
  let h = header.trim();
  if (/^WWW-Authenticate:/i.test(h)) h = h.slice(h.indexOf(":") + 1).trim();
  if (!/^Payment\b/.test(h)) throw new Error(`not a Payment challenge: ${h.slice(0, 16)}`);
  h = h.slice("Payment".length).trim();

  const params: Record<string, string> = {};
  const re = /(\w+)="((?:[^"\\]|\\.)*)"/g;
  let m: RegExpExecArray | null;
  while ((m = re.exec(h)) !== null) params[m[1]!] = unescapeQuoted(m[2]!);

  for (const k of PARAM_ORDER) {
    if (params[k] === undefined) throw new Error(`challenge missing auth-param: ${k}`);
  }
  if (params.protocol !== "app/1") throw new Error(`unsupported protocol: ${params.protocol}`);
  if (params.method !== "evm") throw new Error(`unsupported method: ${params.method}`);
  if (!["charge", "upto", "session", "subscription"].includes(params.intent!)) {
    throw new Error(`unsupported intent: ${params.intent}`);
  }

  return {
    id: params.id!,
    realm: params.realm!,
    protocol: "app/1",
    method: params.method as Challenge["method"],
    intent: params.intent as Challenge["intent"],
    expires: params.expires!,
    opaque: params.opaque!,
    request: params.request!,
  };
}

function escapeQuoted(s: string): string {
  return s.replace(/\\/g, "\\\\").replace(/"/g, '\\"');
}

function unescapeQuoted(s: string): string {
  return s.replace(/\\(.)/g, "$1");
}
