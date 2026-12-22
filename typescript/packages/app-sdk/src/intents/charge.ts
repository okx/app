import type { Address } from "viem";
import { parseCredential } from "../core/index.js";
import {
  chargePayloadSchema,
  chargeRequestSchema,
  type ChargeRequest,
  type MethodDetails,
} from "../schemas/index.js";
import type { AppSaApiClient } from "../sa/AppSaApiClient.js";
import {
  type AppContext,
  type PaymentHandler,
  type PaymentMethod,
} from "../server/app.js";
import { normalizeEvmAddress } from "../server/evm.js";
import { bindResource, issueChallenge, resolveMethodDetails, settleCredential } from "../server/protocol.js";

export interface ChargeDeps {
  saClient: AppSaApiClient;
}

export interface ChargeConfig {
  /** Exact price in base units. */
  amount: string;
  /** ERC-20 token address; serialized as lowercase on the APP/1 wire. */
  currency: Address;
  /** Payee address; serialized as lowercase on the APP/1 wire. */
  recipient: Address;
  /** EVM chain id (e.g. 196 for X Layer). */
  chainId: number;
  /** Override capability-derived method details (useful for offline startup). */
  methodDetails?: MethodDetails;
  /** Optional resource block echoed on GET /offer. */
  resource?: { url: string; description?: string };
  externalId?: string;
  /** Challenge TTL; defaults to 30,000 seconds. Independent of signed authorization deadlines. */
  expiresInSec?: number;
}

/**
 * The `charge` intent (exact one-time payment). Register with {@link App.create}
 * and call `app.charge(cfg)(request)`:
 *   - no `Authorization` header → returns a 402 `challenge` Response
 *   - credential present → verify+settle via Facilitator, returns a settled
 *     result whose `withReceipt` injects the `Payment-Receipt` header
 *
 * The Buyer echoes the challenge back; settlement rebuilds the authoritative
 * request from `cfg`. The store retains original attempts for safe replay/recovery.
 */
export function charge(
  deps: ChargeDeps,
): PaymentMethod<"charge", (cfg: ChargeConfig) => PaymentHandler> {
  return {
    intent: "charge",
    bind(ctx: AppContext) {
      return (cfg: ChargeConfig): PaymentHandler => {
        const buildRequest = async (): Promise<ChargeRequest> => {
          return chargeRequestSchema.parse({
            amount: cfg.amount,
            currency: normalizeEvmAddress(cfg.currency, "charge.currency"),
            recipient: normalizeEvmAddress(cfg.recipient, "charge.recipient"),
            methodDetails: await resolveMethodDetails(
              deps.saClient,
              "charge",
              cfg.chainId,
              cfg.methodDetails,
            ),
            ...(cfg.resource ? { resource: cfg.resource } : {}),
            ...(cfg.externalId !== undefined ? { externalId: cfg.externalId } : {}),
          });
        };
        const requestPromise = buildRequest();

        return async (request: Request) => {
          const auth = request.headers.get("authorization");
          const authoritativeRequest = await requestPromise;

          if (!auth) {
            return issueChallenge(ctx, "charge", authoritativeRequest, {
              resourceBinding: bindResource(request),
              ...(cfg.expiresInSec !== undefined ? { expiresInSec: cfg.expiresInSec } : {}),
            });
          }

          chargePayloadSchema.parse(parseCredential(auth).payload);
          return settleCredential({
            ctx,
            saClient: deps.saClient,
            authorization: auth,
            intent: "charge",
            authoritativeRequest,
            attemptId: "charge:pay",
            resourceBinding: bindResource(request),
            verifyFirst: true,
          });
        };
      };
    },
  };
}
