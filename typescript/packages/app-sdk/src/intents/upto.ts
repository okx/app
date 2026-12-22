import type { Address } from "viem";
import { AppSdkError, parseCredential, serializeCredential } from "../core/index.js";
import {
  uptoPayloadSchema,
  uptoRequestSchema,
  type MethodDetails,
  type UptoRequest,
} from "../schemas/index.js";
import type { AppSaApiClient } from "../sa/AppSaApiClient.js";
import type { AppContext, PaymentHandler, PaymentMethod } from "../server/app.js";
import { normalizeEvmAddress } from "../server/evm.js";
import { bindResource, issueChallenge, resolveMethodDetails, settleCredential } from "../server/protocol.js";

export interface UptoDeps {
  saClient: AppSaApiClient;
}

export interface UptoConfig {
  /** Maximum amount the Buyer authorizes, in token base units. */
  amount: string;
  currency: Address;
  recipient: Address;
  chainId: number;
  methodDetails?: MethodDetails;
  meter?: { unit: string; unitPrice: string; description?: string };
  expiresInSec?: number;
  syncSettle?: boolean;
  /** Called only after Facilitator verification succeeds. */
  measure: (request: Request) => string | Promise<string>;
}

/** Metered payment: verify ceiling authorization, measure work, settle actualAmount. */
export function upto(deps: UptoDeps): PaymentMethod<"upto", (cfg: UptoConfig) => PaymentHandler> {
  return {
    intent: "upto",
    bind(ctx: AppContext) {
      return (cfg: UptoConfig): PaymentHandler => {
        const requestPromise: Promise<UptoRequest> = resolveMethodDetails(
          deps.saClient,
          "upto",
          cfg.chainId,
          cfg.methodDetails,
        ).then((methodDetails) => {
          if (!methodDetails.acceptedTypes.includes("permit2") || !methodDetails.permit2?.facilitator) {
            throw new AppSdkError("unsupported_intent", "upto requires Facilitator-bound Permit2 support");
          }
          return uptoRequestSchema.parse({
            amount: cfg.amount,
            currency: normalizeEvmAddress(cfg.currency, "upto.currency"),
            recipient: normalizeEvmAddress(cfg.recipient, "upto.recipient"),
            methodDetails: { ...methodDetails, acceptedTypes: ["permit2"] },
            ...(cfg.meter ? { meter: cfg.meter } : {}),
          });
        });

        return async (request: Request) => {
          const authoritativeRequest = await requestPromise;
          const authorization = request.headers.get("authorization");
          if (!authorization) {
            return issueChallenge(ctx, "upto", authoritativeRequest, {
              resourceBinding: bindResource(request),
              ...(cfg.expiresInSec !== undefined ? { expiresInSec: cfg.expiresInSec } : {}),
            });
          }
          const credential = parseCredential(authorization);
          const payload = uptoPayloadSchema.parse(credential.payload);
          const validatedAuthorization = serializeCredential({
            challenge: credential.challenge,
            ...(credential.source !== undefined ? { source: credential.source } : {}),
            payload,
          });
          return settleCredential({
            ctx,
            saClient: deps.saClient,
            authorization: validatedAuthorization,
            intent: "upto",
            authoritativeRequest,
            attemptId: "upto:pay",
            resourceBinding: bindResource(request),
            verifyFirst: true,
            actualAmount: () => cfg.measure(request),
            ...(cfg.syncSettle !== undefined ? { syncSettle: cfg.syncSettle } : {}),
          });
        };
      };
    },
  };
}
