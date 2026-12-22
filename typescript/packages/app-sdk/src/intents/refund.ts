import type { Address, Hex, LocalAccount } from "viem";
import type { Receipt } from "../core/types.js";
import { AppSdkError } from "../core/errors.js";
import { canonicalize } from "../core/jcs.js";
import { assertOffer, assertReceipt } from "../sa/responseBinding.js";
import { pendingOffer } from "../server/store.js";
import { newOfferId } from "../core/offer.js";
import { signEip3009, tokenDomain } from "../core/eip712/index.js";
import type { AppSaApiClient } from "../sa/AppSaApiClient.js";
import type { RefundApiRequest } from "../sa/types.js";
import type { AppContext, PaymentMethod } from "../server/app.js";

export interface RefundDeps {
  saClient: AppSaApiClient;
  /** Seller signer (funds the refund; signs the EIP-3009 authorization). */
  signer: LocalAccount;
}

export interface RefundInput {
  /** Original payment offerId being refunded. */
  originOfferId: string;
  /** Original payer (refund recipient), lowercase 0x. */
  to: Address;
  /** Token to refund in (lowercase 0x). */
  token: Address;
  /** Refund amount in base units. */
  amount: string;
  /** EVM chain id. */
  chainId: number;
  /** Token EIP-712 domain name (e.g. the deployed USDT0 `name()`). */
  tokenName: string;
  /** Token EIP-712 domain version (e.g. "1"). */
  tokenVersion: string;
  reason?: string;
  /** Stable idempotency ID. Supply this or businessKey before the first call. */
  refundOfferId?: string;
  /** Seller order/refund identity, scoped to originOfferId; never derived from amount. */
  businessKey?: string;
  /** EIP-3009 validity window; defaults to 3600s. */
  validForSec?: number;
  syncSettle?: boolean;
}

/**
 * The `refund` intent (Seller-initiated, no buyer, no 402). Register with
 * {@link App.create} and call `app.refund(input)`. The Seller signs an EIP-3009
 * `TransferWithAuthorization` (Seller → original payer) under the token's domain
 * and forwards it to `POST /refund`.
 */
export function refund(
  deps: RefundDeps,
): PaymentMethod<"refund", (input: RefundInput) => Promise<Receipt>> {
  return {
    intent: "refund",
    bind(ctx: AppContext) {
      return async (input: RefundInput): Promise<Receipt> => {
        if (!input.refundOfferId && !input.businessKey?.trim()) throw new AppSdkError("invalid_params", "refund requires a stable refundOfferId or businessKey");
        if (!/^[1-9][0-9]*$/.test(input.amount)) throw new AppSdkError("invalid_params", "refund amount must be a positive canonical integer");
        const storeKey = `refund:${input.originOfferId}:${input.refundOfferId ?? input.businessKey}`;
        const terms = canonicalize({ originOfferId: input.originOfferId, amount: input.amount, to: input.to.toLowerCase(),
          token: input.token.toLowerCase(), chainId: input.chainId, tokenName: input.tokenName, tokenVersion: input.tokenVersion,
          reason: input.reason ?? null, refundOfferId: input.refundOfferId ?? null, businessKey: input.businessKey ?? null });
        return ctx.store.executeAtomically(storeKey, async () => {
          const previous = await ctx.store.get(storeKey);
          const prior = previous?.mutations?.refund;
          if (prior) {
            if (prior.terms !== terms) throw new AppSdkError("invalid_params", "refund retry cannot change original business terms");
            if (prior.receipt?.status === "success" || prior.receipt?.status === "failed") return prior.receipt;
            const request = prior.request as RefundApiRequest;
            let view;
            try { view = await deps.saClient.getOffer(request.refundOfferId); }
            catch {
              if (prior.receipt) return prior.receipt;
              throw new AppSdkError("internal_error", "refund outcome unknown; read-only reconciliation required");
            }
            assertOffer(view, { offerId: request.refundOfferId, intent: "refund" });
            if (view.originOfferId && view.originOfferId !== input.originOfferId) throw new AppSdkError("invalid_params", "refund origin binding mismatch");
            const status = view.status === "settling" ? "pending" : view.status;
            const receipt: Receipt = { ...prior.receipt, success: status === "success", status,
              protocol: "app/1", method: "evm", intent: "refund", offerId: request.refundOfferId,
              settledAmount: prior.receipt?.settledAmount ?? view.settledAmount ?? input.amount,
              ...(prior.receipt?.reference || view.reference ? { reference: prior.receipt?.reference ?? view.reference! } : {}),
              timestamp: prior.receipt?.timestamp ?? new Date().toISOString() };
            await ctx.store.update(storeKey, (current) => ({ ...current!, receipt, status,
              mutations: { refund: { ...prior, status: "accepted", receipt } } }));
            return receipt;
          }
          const refundOfferId = input.refundOfferId ?? newOfferId();
          const from = deps.signer.address.toLowerCase() as Address;
          const to = input.to.toLowerCase() as Address;
          const nonce = randomBytes32();
          const validAfter = "0";
          const validBefore = String(Math.floor(Date.now() / 1000) + (input.validForSec ?? 3600));

          const domain = tokenDomain({
            name: input.tokenName,
            version: input.tokenVersion,
            chainId: input.chainId,
            token: input.token,
          });
          const signature = await signEip3009(deps.signer, domain, {
            from,
            to,
            value: input.amount,
            validAfter,
            validBefore,
            nonce,
          });

          const payload = {
            type: "seller-eip3009" as const,
            from,
            to,
            value: input.amount,
            nonce,
            validAfter,
            validBefore,
            signature,
          };

          const req: RefundApiRequest = {
            originOfferId: input.originOfferId,
            refundOfferId,
            amount: input.amount,
            payload,
            syncSettle: input.syncSettle ?? true,
          };
          if (input.reason !== undefined) req.reason = input.reason;
          await ctx.store.update(storeKey, () => ({ ...pendingOffer(storeKey, "refund", null),
            mutations: { refund: { status: "submitting", request: req, terms } } }));
          try {
            const receipt = await deps.saClient.refund(req);
            assertReceipt(receipt, { offerId: refundOfferId, intent: "refund" });
            await ctx.store.update(storeKey, (current) => ({ ...current!, status: receipt.status, receipt,
              mutations: { refund: { status: "accepted", request: req, terms, receipt } } }));
            return receipt;
          } catch (error) {
            await ctx.store.update(storeKey, (current) => ({ ...current!, mutations: {
              refund: { status: "unknown", request: req, terms } } }));
            throw error;
          }
        });
      };
    },
  };
}

/** Cryptographically-secure random bytes32 as a 0x hex string. */
function randomBytes32(): Hex {
  const b = new Uint8Array(32);
  crypto.getRandomValues(b);
  return ("0x" + Array.from(b, (x) => x.toString(16).padStart(2, "0")).join("")) as Hex;
}
