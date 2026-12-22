import type { Address, Hex, LocalAccount } from "viem";
import {
  AppSdkError,
  decodeJcsB64,
  parseCredential,
  readOfferId,
  signChannelAuthorization,
  verifyChallengeId,
  verifyVoucher,
} from "../core/index.js";
import {
  sessionPayloadSchema,
  sessionRequestSchema,
  type MethodDetails,
  type SessionPayload,
  type SessionRequest,
} from "../schemas/index.js";
import type { AppSaApiClient } from "../sa/AppSaApiClient.js";
import type { OfferResponse, SessionCloseApiRequest } from "../sa/types.js";
import { assertOffer, assertReceipt } from "../sa/responseBinding.js";
import type { AppContext, PaymentHandler, PaymentMethod } from "../server/app.js";
import { normalizeEvmAddress } from "../server/evm.js";
import {
  issueChallenge,
  reconcilePendingReceipt,
  resolveMethodDetails,
  settleCredential,
} from "../server/protocol.js";
import { pendingOffer, type OfferRecord } from "../server/store.js";

const ZERO_ADDRESS = "0x0000000000000000000000000000000000000000";
const DID_PKH_RE = /^did:pkh:eip155:\d+:(0x[0-9a-fA-F]{40})$/;
const SESSION_CLOSE_ATTEMPT = "session:close";

/**
 * Resolve the voucher signer in order of priority: a nonzero `authorizedSigner`,
 * the payer who signed the open authorization, then the Buyer DID.
 */
function resolveVoucherSigner(payload: SessionPayload, source: string | undefined): Address {
  if (payload.action !== "open") {
    throw new AppSdkError("invalid_params", "resolveVoucherSigner requires an open payload");
  }
  const authorizedSigner = payload.authorizedSigner?.toLowerCase();
  if (authorizedSigner && authorizedSigner !== ZERO_ADDRESS) return authorizedSigner as Address;
  const fromAuth = payload.authorization?.from;
  if (fromAuth) return fromAuth.toLowerCase() as Address;
  const didMatch = source?.match(DID_PKH_RE);
  if (didMatch) return didMatch[1]!.toLowerCase() as Address;
  throw new AppSdkError("invalid_params", "missing signer in open payload");
}

export interface SessionDeps {
  saClient: AppSaApiClient;
  signer?: LocalAccount;
  /** Minimum increment for a new voucher. Cached voucher reuse still debits per access. */
  minVoucherDelta?: string;
  /** Common business scope for the session accessor's open/topup/voucher/management endpoints. */
  resourceScope?: string;
}

export interface SessionConfig {
  amount: string;
  currency: Address;
  recipient: Address;
  channelContract: Address;
  chainId: number;
  methodDetails?: MethodDetails;
  expiresInSec?: number;
}

export interface MeterOutcome {
  spent: string;
  units: number;
  cumulative: string;
  remaining: string;
  /** Successful Seller-local debit for this access, not a new on-chain settlement. */
  receipt: import("../core/types.js").Receipt;
}

interface ChannelState {
  channelId: string;
  /** Captured from `open`; used to verify every later voucher signature. */
  channelContract: Address;
  chainId: number;
  /** Expected voucher signer: `authorizedSigner` if set at open, else the payer. */
  signer: Address;
  /** Authoritative locked deposit, from the `open`/`topup` receipt's `settledAmount`. */
  deposit: string;
  cumulative: string;
  voucher: string;
  spent: string;
  units: number;
  lifecycle?: "OPEN" | "CLOSING" | "CLOSED";
  settledOnChain?: string;
}

function requireOpen(state: ChannelState | null | undefined): asserts state is ChannelState {
  if (!state) throw new AppSdkError("offer_not_found", "channel not opened");
  if (state.lifecycle && state.lifecycle !== "OPEN") throw new AppSdkError("invalid_params", "channel is closing or closed");
}

function requireNoPendingMutation(record: OfferRecord | undefined): void {
  if (Object.entries(record?.attempts ?? {}).some(([key, receipt]) => key.startsWith("session:") &&
      (receipt.status === "pending" || receipt.status === "timeout")) ||
      Object.values(record?.mutations ?? {}).some((mutation) => mutation.status !== "accepted" ||
        mutation.receipt?.status === "pending" || mutation.receipt?.status === "timeout")) {
    throw new AppSdkError("invalid_params", "previous channel mutation requires read-only reconciliation");
  }
}

export interface SessionAccessor {
  handle(config: SessionConfig): PaymentHandler;
  meterVoucher(authorization: string, unitPrice: string): Promise<MeterOutcome>;
  settleVoucher(input: VoucherSettlement): Promise<import("../core/types.js").Receipt>;
  settleStoredVoucher(input: StoredVoucherSettlement): Promise<import("../core/types.js").Receipt>;
  close(input: CloseChannelInput): Promise<import("../core/types.js").Receipt>;
  closeFromCredential(authorization: string, input: CloseSigningInput): Promise<import("../core/types.js").Receipt>;
  closeFromStoredVoucher(input: StoredVoucherSettlement): Promise<import("../core/types.js").Receipt>;
  /** Read-only recovery of an accepted close; never signs or submits a transaction. */
  status(offerId: string, channelId?: string): Promise<SessionStatus>;
}

/** Seller-local state and the unmodified upstream projection are deliberately separate. */
export interface SessionStatus {
  offerId: string;
  channelId: string;
  deposit: string;
  lastAccepted: string;
  settledOnChain: string;
  spent: string;
  units: number;
  state: "OPEN" | "CLOSING" | "CLOSED";
  receipt?: import("../core/types.js").Receipt;
  upstreamState?: string;
  upstreamSettledOnChain?: string;
  upstreamReference?: string;
  upstreamAvailable: boolean;
  projectionLagging: boolean;
}

export interface CloseSigningInput {
  channelContract: Address;
  chainId: number;
  nonce: string;
  deadline: string;
  syncSettle?: boolean;
}
export interface VoucherSettlement extends CloseSigningInput { authorization: string }
export interface StoredVoucherSettlement extends CloseSigningInput { offerId: string }
export interface CloseChannelInput extends CloseSigningInput {
  offerId: string;
  channelId: Hex;
  cumulativeAmount: string;
  /** Omit to reuse the cached voucher for this exact cumulative amount. */
  voucherSignature?: Hex | "";
}

export function session(deps: SessionDeps): PaymentMethod<"session", SessionAccessor> {
  return {
    intent: "session",
    bind(ctx) {
      const minVoucherDelta = deps.minVoucherDelta ?? "0";
      if (!/^(0|[1-9][0-9]*)$/.test(minVoucherDelta)) throw new AppSdkError("invalid_params", "minVoucherDelta must be a canonical non-negative integer");
      const requireSigner = (): LocalAccount => {
        if (!deps.signer) throw new AppSdkError("invalid_params", "session operation requires signer");
        return deps.signer;
      };

      const persistClose = async (offerId: string, receipt: import("../core/types.js").Receipt,
        cumulativeAmount: string) => ctx.store.update(offerId, (current) => {
        if (!current?.detail) throw new AppSdkError("offer_not_found", "channel not opened");
        const state = current.detail as ChannelState;
        const settled = BigInt(state.settledOnChain ?? "0");
        const submitted = BigInt(cumulativeAmount);
        return { ...current, status: receipt.status,
          settledAmount: receipt.settledAmount ?? current.settledAmount, receipt,
          attempts: { ...current.attempts, [SESSION_CLOSE_ATTEMPT]: receipt },
          mutations: { ...current.mutations, [SESSION_CLOSE_ATTEMPT]: {
            ...current.mutations![SESSION_CLOSE_ATTEMPT]!, status: "accepted", receipt } },
          detail: { ...state,
            lifecycle: state.lifecycle === "CLOSED" || receipt.status === "success" ? "CLOSED" : "CLOSING",
            settledOnChain: receipt.status === "success" && submitted > settled ? cumulativeAmount : settled.toString(),
          } satisfies ChannelState };
      });

      const status = async (offerId: string, channelId?: string): Promise<SessionStatus> =>
        ctx.store.executeAtomically(offerId, async () => {
          let record = await ctx.store.get(offerId);
          if (!record?.detail) throw new AppSdkError("offer_not_found", "channel not opened");
          if (record.resourceScope !== deps.resourceScope) throw new AppSdkError("invalid_params", "status resource scope mismatch");
          const state = record.detail as ChannelState;
          if (channelId && channelId.toLowerCase() !== state.channelId.toLowerCase()) {
            throw new AppSdkError("invalid_params", "status channelId does not match the opened channel");
          }
          const journal = record.mutations?.[SESSION_CLOSE_ATTEMPT];
          let receipt = journal ? record.attempts?.[SESSION_CLOSE_ATTEMPT] : record.receipt;
          let view: OfferResponse | undefined;
          try { view = await deps.saClient.getOffer(offerId); } catch (error) {
            // Preserve accepted close evidence on a temporary read outage. Invalid binding is
            // not an outage and must never authorize another channel's success.
            if (journal?.status !== "accepted" || !receipt || (error instanceof AppSdkError && !error.retriable)) throw error;
          }
          if (view) {
            assertOffer(view, { offerId, intent: "session", ...(receipt?.payer ? { payer: receipt.payer } : {}) });
            const offered = record.offered as SessionRequest;
            if ((view.session && view.session.channelId.toLowerCase() !== state.channelId.toLowerCase()) ||
                (view.chainId != null && view.chainId !== state.chainId) ||
                (view.token && view.token.toLowerCase() !== offered.currency.toLowerCase()) ||
                (view.recipient && view.recipient.toLowerCase() !== offered.recipient.toLowerCase())) {
              throw new AppSdkError("invalid_params", "Facilitator channel status binding mismatch");
            }
          }
          if (journal?.status === "accepted" && receipt) {
            const original = journal.request as SessionCloseApiRequest;
            if (original.offerId !== offerId || original.channelId?.toLowerCase() !== state.channelId.toLowerCase() ||
                !/^(0|[1-9][0-9]*)$/.test(original.cumulativeAmount) ||
                BigInt(original.cumulativeAmount) < BigInt(state.spent) ||
                BigInt(original.cumulativeAmount) > BigInt(state.deposit)) {
              throw new AppSdkError("invalid_params", "stored close operation binding mismatch");
            }
            if (view && (receipt.status === "pending" || receipt.status === "timeout")) {
              receipt = await reconcilePendingReceipt(deps.saClient, offerId, receipt, 0, 1);
            }
            // Also repairs a persisted success from an older SDK whose local watermark is 0.
            record = await persistClose(offerId, receipt, original.cumulativeAmount);
            receipt = record.attempts?.[SESSION_CLOSE_ATTEMPT] ?? receipt;
          } else if (!journal && view?.status === "success" && view.session) {
            const remote = view.session;
            record = await ctx.store.update(offerId, (current) => {
              const local = current!.detail as ChannelState;
              const order = { OPEN: 0, CLOSING: 1, CLOSED: 2 };
              const before = local.lifecycle ?? "OPEN";
              const after = order[remote.sessionStatus] > order[before] ? remote.sessionStatus : before;
              const settled = BigInt(remote.settledOnChain) > BigInt(local.settledOnChain ?? "0")
                ? remote.settledOnChain : local.settledOnChain ?? "0";
              const deposit = BigInt(remote.deposit) > BigInt(local.deposit) ? remote.deposit : local.deposit;
              return { ...current!, detail: { ...local, deposit, lifecycle: after, settledOnChain: settled } satisfies ChannelState };
            });
          }
          const current = record.detail as ChannelState;
          const lifecycle = current.lifecycle ?? "OPEN";
          const upstream = view?.session;
          return { offerId, channelId: current.channelId, deposit: current.deposit,
            lastAccepted: current.cumulative, settledOnChain: current.settledOnChain ?? "0",
            spent: current.spent, units: current.units, state: lifecycle,
            ...(receipt ? { receipt } : {}),
            ...(upstream ? { upstreamState: upstream.sessionStatus, upstreamSettledOnChain: upstream.settledOnChain } : {}),
            ...(view?.reference ? { upstreamReference: view.reference } : {}), upstreamAvailable: view !== undefined,
            projectionLagging: upstream !== undefined && (upstream.sessionStatus !== lifecycle ||
              BigInt(upstream.settledOnChain) < BigInt(current.settledOnChain ?? "0")),
          };
        });

      const settleVoucher = async (input: VoucherSettlement) => {
        const credential = parseCredential(input.authorization);
        const payload = sessionPayloadSchema.parse(credential.payload);
        if (payload.action !== "voucher") throw new AppSdkError("invalid_params", "expected voucher");
        const targetCumulative = payload.cumulativeAmount;
        const offerId = readOfferId(credential.challenge.opaque);
        const key = `session:settle:${payload.channelId.toLowerCase()}:${payload.cumulativeAmount}`;
        return ctx.store.executeAtomically(offerId, async () => {
          let record = await ctx.store.get(offerId);
          if (record?.resourceScope !== deps.resourceScope) throw new AppSdkError("invalid_params", "settlement resource scope mismatch");
          const state = record?.detail as ChannelState | null | undefined;
          if (!state || payload.channelId.toLowerCase() !== state.channelId.toLowerCase() ||
              input.channelContract.toLowerCase() !== state.channelContract.toLowerCase() || input.chainId !== state.chainId) {
            throw new AppSdkError("invalid_params", "settlement does not match the opened channel");
          }
          const prior = record?.mutations?.[key];
          if (prior) {
            if (!prior.receipt) throw new AppSdkError("internal_error", "settlement outcome unknown; read-only reconciliation required");
            if (prior.receipt.status === "success" || prior.receipt.status === "failed") return prior.receipt;
            const receipt = await reconcilePendingReceipt(deps.saClient, offerId, prior.receipt,
              ctx.pollIntervalMs, ctx.pollPending ? ctx.pollMaxAttempts : 1);
            await persistSettlement(receipt);
            return receipt;
          }
          requireOpen(state);
          requireNoPendingMutation(record);
          if (credential.challenge.realm !== ctx.realm || credential.challenge.intent !== "session" ||
              credential.challenge.method !== "evm" || credential.challenge.protocol !== "app/1") {
            throw new AppSdkError("invalid_params", "settlement challenge does not match this seller");
          }
          if (ctx.secretKey && !(await Promise.all([ctx.secretKey, ...(ctx.previousSecretKeys ?? [])]
            .map((key) => verifyChallengeId(key, credential.challenge)))).some(Boolean)) {
            throw new AppSdkError("signature_invalid", "challenge id binding failed");
          }
          const offered = sessionRequestSchema.parse(decodeJcsB64(credential.challenge.request));
          if (offered.channelContract.toLowerCase() !== state.channelContract.toLowerCase() ||
              offered.methodDetails.chainId !== state.chainId) throw new AppSdkError("invalid_params", "settlement domain mismatch");
          const cumulative = BigInt(payload.cumulativeAmount);
          if (cumulative < BigInt(state.spent) || cumulative > BigInt(state.deposit) ||
              cumulative < BigInt(state.cumulative) || cumulative <= BigInt(state.settledOnChain ?? "0")) {
            throw new AppSdkError("invalid_params", "settlement cumulative amount is outside the channel balance");
          }
          if (!(await verifyVoucher({ channelContract: state.channelContract, chainId: state.chainId,
            channelId: payload.channelId as Hex, cumulativeAmount: payload.cumulativeAmount,
            signature: payload.voucherSignature as Hex, expectedSigner: state.signer }).catch(() => false))) {
            throw new AppSdkError("signature_invalid", "invalid settlement voucher signature");
          }
          const payeeSignature = await signChannelAuthorization(requireSigner(), {
            action: "SettleAuthorization",
            channelContract: input.channelContract,
            chainId: input.chainId,
            channelId: payload.channelId as Hex,
            cumulativeAmount: payload.cumulativeAmount,
            nonce: input.nonce,
            deadline: input.deadline,
          });
          const request = {
            challenge: credential.challenge,
            ...(credential.source !== undefined ? { source: credential.source } : {}),
            payload: { ...payload, payeeSignature, nonce: input.nonce, deadline: input.deadline },
            syncSettle: input.syncSettle ?? false,
          };
          const terms = `${state.channelId.toLowerCase()}:${state.chainId}:${state.channelContract.toLowerCase()}:${payload.cumulativeAmount}`;
          await ctx.store.update(offerId, (current) => ({ ...current!, mutations: { ...current?.mutations,
            [key]: { status: "submitting", request, terms } } }));
          let receipt;
          try {
            receipt = await deps.saClient.settle(request);
            assertReceipt(receipt, { offerId, intent: "session" });
            receipt = { ...receipt, intent: "session" as const, offerId: receipt.offerId ?? offerId };
          } catch (error) {
            await ctx.store.update(offerId, (current) => ({ ...current!, mutations: { ...current?.mutations,
              [key]: { ...current!.mutations![key]!, status: "unknown" } } }));
            throw error;
          }
          await persistSettlement(receipt);
          if (ctx.pollPending && receipt.status === "pending") {
            receipt = await reconcilePendingReceipt(deps.saClient, offerId, receipt, ctx.pollIntervalMs, ctx.pollMaxAttempts);
            await persistSettlement(receipt);
          }
          return receipt;

          async function persistSettlement(receipt: import("../core/types.js").Receipt) {
            record = await ctx.store.update(offerId, (current) => {
              const channel = current!.detail as ChannelState;
              return { ...current!, mutations: { ...current?.mutations,
                [key]: { ...current!.mutations![key]!, status: "accepted", receipt } },
                detail: receipt.status === "success" ? { ...channel,
                  settledOnChain: BigInt(targetCumulative) > BigInt(channel.settledOnChain ?? "0")
                    ? targetCumulative : channel.settledOnChain } : channel };
            });
          }
        });
      };

      const close = async (input: CloseChannelInput) =>
        ctx.store.executeAtomically(input.offerId, async () => {
          const record = await ctx.store.get(input.offerId);
          if (record?.resourceScope !== deps.resourceScope) throw new AppSdkError("invalid_params", "close resource scope mismatch");
          const state = record?.detail as ChannelState | undefined;
          if (!state || state.channelId.toLowerCase() !== input.channelId.toLowerCase() ||
              state.channelContract.toLowerCase() !== input.channelContract.toLowerCase() || state.chainId !== input.chainId ||
              !/^(0|[1-9][0-9]*)$/.test(input.cumulativeAmount) ||
              BigInt(input.cumulativeAmount) < BigInt(state.spent) || BigInt(input.cumulativeAmount) > BigInt(state.deposit)) {
            throw new AppSdkError("invalid_params", "close does not match the opened channel balance");
          }
          const journal = record?.mutations?.[SESSION_CLOSE_ATTEMPT];
          if (journal && journal.terms !== `${input.channelId}:${input.cumulativeAmount}`) {
            throw new AppSdkError("invalid_params", "close replay cannot change the original operation");
          }
          if (journal && journal.status !== "accepted") throw new AppSdkError("internal_error", "close outcome unknown; read-only reconciliation required");
          const prior = record?.attempts?.[SESSION_CLOSE_ATTEMPT];
          if (prior) {
            if (prior.status === "success" || prior.status === "failed") return prior;
            // close is a mutating operation. Once accepted, every replay is a
            // read-only offer-status recovery; never generate a new Seller
            // nonce/signature and never POST /session/close again.
            const resumed = await reconcilePendingReceipt(
              deps.saClient,
              input.offerId,
              prior,
              ctx.pollIntervalMs,
              ctx.pollPending ? ctx.pollMaxAttempts : 1,
            );
            await persistClose(input.offerId, resumed, input.cumulativeAmount);
            return resumed;
          }
          requireOpen(record?.detail as ChannelState | undefined);
          requireNoPendingMutation(record);
          let voucherSignature = input.voucherSignature ?? "";
          if (!voucherSignature && BigInt(input.cumulativeAmount) > BigInt(state.settledOnChain ?? "0")) {
            // Check the cached voucher against the requested amount before signing or sending.
            if (!state.voucher) throw new AppSdkError("invalid_params", "close requires a voucher for unsettled consumption");
            const cached = parseCredential(state.voucher);
            const payload = sessionPayloadSchema.parse(cached.payload);
            if (readOfferId(cached.challenge.opaque) !== input.offerId || payload.action !== "voucher" ||
                payload.channelId.toLowerCase() !== state.channelId.toLowerCase() ||
                BigInt(payload.cumulativeAmount) !== BigInt(input.cumulativeAmount)) {
              throw new AppSdkError("invalid_params", "cached close voucher does not match the requested operation");
            }
            const valid = await verifyVoucher({ channelContract: state.channelContract, chainId: state.chainId,
              channelId: input.channelId, cumulativeAmount: input.cumulativeAmount,
              signature: payload.voucherSignature as Hex, expectedSigner: state.signer }).catch(() => false);
            if (!valid) throw new AppSdkError("signature_invalid", "invalid cached close voucher signature");
            voucherSignature = payload.voucherSignature as Hex;
          }
          const payeeSignature = await signChannelAuthorization(requireSigner(), {
            action: "CloseAuthorization",
            channelContract: input.channelContract,
            chainId: input.chainId,
            channelId: input.channelId,
            cumulativeAmount: input.cumulativeAmount,
            nonce: input.nonce,
            deadline: input.deadline,
          });
          const body: SessionCloseApiRequest = {
            offerId: input.offerId,
            channelId: input.channelId,
            cumulativeAmount: input.cumulativeAmount,
            voucherSignature,
            payeeSignature,
            nonce: input.nonce,
            deadline: input.deadline,
            syncSettle: input.syncSettle ?? false,
          };
          // Freeze before external I/O. Unknown outcomes must not reopen the channel.
          await ctx.store.update(input.offerId, (current) => ({ ...current!,
            detail: { ...(current!.detail as ChannelState), lifecycle: "CLOSING" },
            mutations: { ...current?.mutations, [SESSION_CLOSE_ATTEMPT]: {
              status: "submitting", request: body, terms: `${input.channelId}:${input.cumulativeAmount}` } } }));
          let receipt;
          try {
            receipt = await deps.saClient.sessionClose(body);
            assertReceipt(receipt, { offerId: input.offerId, intent: "session" });
            receipt = { ...receipt, intent: "session" as const, offerId: receipt.offerId ?? input.offerId };
          } catch (error) {
            await ctx.store.update(input.offerId, (current) => ({ ...current!, mutations: { ...current?.mutations,
              [SESSION_CLOSE_ATTEMPT]: { ...current!.mutations![SESSION_CLOSE_ATTEMPT]!, status: "unknown" } } }));
            throw error;
          }
          await persistClose(input.offerId, receipt, input.cumulativeAmount);
          if (ctx.pollPending && receipt.status === "pending") {
            receipt = await reconcilePendingReceipt(
              deps.saClient,
              input.offerId,
              receipt,
              ctx.pollIntervalMs,
              ctx.pollMaxAttempts,
            );
          }
          await persistClose(input.offerId, receipt, input.cumulativeAmount);
          return receipt;
        });

      return {
        status,
        handle(config) {
          const requestPromise: Promise<SessionRequest> = resolveMethodDetails(
            deps.saClient,
            "session",
            config.chainId,
            config.methodDetails,
          ).then((methodDetails) => sessionRequestSchema.parse({
            amount: config.amount,
            currency: normalizeEvmAddress(config.currency, "session.currency"),
            recipient: normalizeEvmAddress(config.recipient, "session.recipient"),
            channelContract: normalizeEvmAddress(config.channelContract, "session.channelContract"),
            // Session quotes bind the escrow address to the configured channel contract.
            methodDetails: {
              ...methodDetails,
              escrowContract: normalizeEvmAddress(config.channelContract, "session.channelContract"),
            },
          }));
          return async (request) => {
            const authoritativeRequest = await requestPromise;
            const authorization = request.headers.get("authorization");
            if (!authorization) {
              return issueChallenge(ctx, "session", authoritativeRequest, {
                ...(deps.resourceScope !== undefined ? { resourceScope: deps.resourceScope } : {}),
                ...(config.expiresInSec !== undefined ? { expiresInSec: config.expiresInSec } : {}),
              });
            }
            const credential = parseCredential(authorization);
            const payload = sessionPayloadSchema.parse(credential.payload);
            // `voucher` needs the Seller's own SettleAuthorization and `close` needs
            // a CloseAuthorization + /session/close (not /settle) — both require
            // fields this generic 402 path cannot add. Use settleVoucher/close.
            if (payload.action === "voucher" || payload.action === "close") {
              throw new AppSdkError(
                "invalid_params",
                `session.handle() cannot settle a "${payload.action}" credential directly; ` +
                  `use ${payload.action === "voucher" ? "settleVoucher" : "close"}`,
              );
            }
            const result = await settleCredential({
              ctx,
              saClient: deps.saClient,
              authorization,
              intent: "session",
              ...(deps.resourceScope !== undefined ? { resourceScope: deps.resourceScope } : {}),
              authoritativeRequest,
              attemptId: payload.action === "open"
                ? "session:open"
                : `session:topup:${payload.topUpSalt.toLowerCase()}`,
              beforeSubmit(record) {
                requireNoPendingMutation(record);
                if (payload.action === "topup") requireOpen(record?.detail as ChannelState | undefined);
                else if (record?.detail) throw new AppSdkError("invalid_params", "channel already opened");
              },
              applyReceipt(record, receipt) {
                const key = payload.action === "open" ? "session:open" : `session:topup:${payload.topUpSalt.toLowerCase()}`;
                // Keep protocol.ts's accepted identity as well as its original payload.
                const details = record.attemptDetails?.[key] as
                  { payload: SessionPayload; source?: string } | undefined;
                const next = { ...record, attemptDetails: { ...record.attemptDetails, ...(details ? { [key]: details } : {}) } };
                if (receipt.status !== "success" || record.appliedAttempts?.[key]) return next;
                if (!details) throw new AppSdkError("invalid_params", "accepted channel operation binding is missing");
                const accepted = details.payload;
                const state = record.detail as ChannelState | null;
                const deposit = receipt.settledAmount ?? "0";
                if (accepted.action === "open") {
                  if (state) return { ...next, appliedAttempts: { ...record.appliedAttempts, [key]: true } };
                  return { ...next, appliedAttempts: { ...record.appliedAttempts, [key]: true }, detail: {
                    channelId: accepted.channelId, channelContract: config.channelContract, chainId: config.chainId,
                    signer: resolveVoucherSigner(accepted, details.source), deposit, cumulative: "0", voucher: "", spent: "0", units: 0,
                    lifecycle: "OPEN", settledOnChain: "0",
                  } satisfies ChannelState };
                }
                requireOpen(state);
                if (accepted.channelId.toLowerCase() !== state.channelId.toLowerCase()) throw new AppSdkError("invalid_params", "topup channel mismatch");
                return { ...next, appliedAttempts: { ...record.appliedAttempts, [key]: true },
                  detail: { ...state, deposit: BigInt(deposit) > BigInt(state.deposit) ? deposit : state.deposit } };
              },
            });
            // Only a confirmed deposit can fund subsequent vouchers.
            return result;
          };
        },

        async meterVoucher(authorization, unitPrice) {
          if (!/^[1-9][0-9]*$/.test(unitPrice)) {
            throw new AppSdkError("invalid_params", "unitPrice must be a positive decimal integer");
          }
          const credential = parseCredential(authorization);
          if (
            credential.challenge.protocol !== "app/1" ||
            credential.challenge.method !== "evm" ||
            credential.challenge.intent !== "session" ||
            credential.challenge.realm !== ctx.realm
          ) {
            throw new AppSdkError("invalid_params", "voucher challenge does not match this seller");
          }
          const expires = Date.parse(credential.challenge.expires);
          if (!Number.isFinite(expires)) throw new AppSdkError("invalid_params", "invalid challenge expiry");
          if (expires < Date.now()) throw new AppSdkError("expired");
          if (ctx.secretKey) {
            const keys = [ctx.secretKey, ...(ctx.previousSecretKeys ?? [])];
            const verified = (await Promise.all(
              keys.map((key) => verifyChallengeId(key, credential.challenge)),
            )).some(Boolean);
            if (!verified) throw new AppSdkError("signature_invalid", "challenge id binding failed");
          }
          const payload = sessionPayloadSchema.parse(credential.payload);
          if (payload.action !== "voucher") throw new AppSdkError("invalid_params", "expected voucher");
          const offerId = readOfferId(credential.challenge.opaque);
          const price = BigInt(unitPrice);
          const cumulative = BigInt(payload.cumulativeAmount);
          return ctx.store.executeAtomically(offerId, async () => {
            const record0 = await ctx.store.get(offerId);
            if (record0?.resourceScope !== deps.resourceScope) throw new AppSdkError("invalid_params", "voucher resource scope mismatch");
            const state0 = record0?.detail as ChannelState | null;
            requireOpen(state0);
            if (!state0?.signer || !state0.channelContract) {
              throw new AppSdkError("offer_not_found", "channel not opened");
            }
            if (payload.channelId.toLowerCase() !== state0.channelId.toLowerCase()) {
              throw new AppSdkError("invalid_params", "voucher channelId does not match the opened channel");
            }
            // Re-presenting the exact same already-verified voucher skips only
            // signature verification. Each resource access still deducts one
            // unit under the verified voucher's spending limit.
            const isCachedVoucher = state0.voucher !== "" && authorization === state0.voucher;
            if (!isCachedVoucher) {
              if (cumulative - BigInt(state0.cumulative) < BigInt(minVoucherDelta)) {
                throw new AppSdkError("invalid_params", "voucher increment is below minVoucherDelta");
              }
              const valid = await verifyVoucher({
                channelContract: state0.channelContract,
                chainId: state0.chainId,
                channelId: payload.channelId as Hex,
                cumulativeAmount: payload.cumulativeAmount,
                signature: payload.voucherSignature as Hex,
                expectedSigner: state0.signer,
              }).catch(() => false);
              if (!valid) throw new AppSdkError("signature_invalid", "invalid voucher signature");
              if (cumulative > BigInt(state0.deposit)) {
                throw new AppSdkError("invalid_params", "voucher exceeds channel deposit");
              }
            }
            const record = await ctx.store.update(offerId, (current) => {
              const state = (current?.detail as ChannelState | null) ?? state0;
              if (cumulative < BigInt(state.cumulative)) {
                throw new AppSdkError("invalid_params", "non-monotonic cumulative amount");
              }
              const available = cumulative - BigInt(state.spent);
              if (available < price) throw new AppSdkError("insufficient_balance", "insufficient channel balance");
              return {
                ...(current ?? pendingOffer(offerId, "session", null)),
                detail: {
                  ...state,
                  cumulative: cumulative.toString(),
                  voucher: authorization,
                  spent: (BigInt(state.spent) + price).toString(),
                  units: state.units + 1,
                } satisfies ChannelState,
              };
            });
            const state = record.detail as ChannelState;
            const payer = record.attempts?.["session:open"]?.payer ?? record.receipt?.payer;
            return {
              spent: state.spent,
              units: state.units,
              cumulative: state.cumulative,
              remaining: (BigInt(state.cumulative) - BigInt(state.spent)).toString(),
              // Do not copy an OPEN/top-up tx hash or replace its persisted receipt.
              // Like Java's voucher receipt, the amount is this access's debit.
              receipt: {
                protocol: "app/1", method: "evm", intent: "session", offerId,
                success: true, status: "success", settledAmount: price.toString(),
                ...(payer ? { payer } : {}),
                timestamp: new Date().toISOString(),
              },
            };
          });
        },

        settleVoucher,

        async settleStoredVoucher(input) {
          const record = await ctx.store.get(input.offerId);
          const state = record?.detail as ChannelState | undefined;
          if (!state?.voucher) throw new AppSdkError("offer_not_found", "no cached voucher");
          return settleVoucher({ ...input, authorization: state.voucher });
        },

        close,

        async closeFromCredential(authorization, input) {
          const credential = parseCredential(authorization);
          const challenge = credential.challenge;
          if (
            challenge.protocol !== "app/1" ||
            challenge.method !== "evm" ||
            challenge.intent !== "session" ||
            challenge.realm !== ctx.realm
          ) {
            throw new AppSdkError("invalid_params", "close challenge does not match this seller");
          }
          if (ctx.secretKey) {
            const keys = [ctx.secretKey, ...(ctx.previousSecretKeys ?? [])];
            const verified = (await Promise.all(keys.map((key) => verifyChallengeId(key, challenge)))).some(Boolean);
            if (!verified) throw new AppSdkError("signature_invalid", "challenge id binding failed");
          }
          const offered = sessionRequestSchema.parse(decodeJcsB64(challenge.request));
          if (
            offered.channelContract.toLowerCase() !== input.channelContract.toLowerCase() ||
            offered.methodDetails.chainId !== input.chainId
          ) {
            throw new AppSdkError("invalid_params", "close signing domain does not match the offered session");
          }
          const payload = sessionPayloadSchema.parse(credential.payload);
          if (payload.action !== "close") throw new AppSdkError("invalid_params", "expected close");
          const offerId = readOfferId(challenge.opaque);
          const record = await ctx.store.get(offerId);
          const state = record?.detail as ChannelState | undefined;
          if (state) {
            if (payload.channelId.toLowerCase() !== state.channelId.toLowerCase()) {
              throw new AppSdkError("invalid_params", "close channelId does not match the opened channel");
            }
            const cumulative = BigInt(payload.cumulativeAmount);
            if (cumulative > BigInt(state.deposit) || cumulative < BigInt(state.spent)) {
              throw new AppSdkError("invalid_params", "close cumulative amount is outside the channel balance");
            }
            if (payload.signature) {
              const valid = await verifyVoucher({
                channelContract: state.channelContract,
                chainId: state.chainId,
                channelId: payload.channelId as Hex,
                cumulativeAmount: payload.cumulativeAmount,
                signature: payload.signature as Hex,
                expectedSigner: state.signer,
              }).catch(() => false);
              if (!valid) throw new AppSdkError("signature_invalid", "invalid close voucher signature");
            }
          }
          return close({
            ...input,
            offerId,
            channelId: payload.channelId as Hex,
            cumulativeAmount: payload.cumulativeAmount,
            voucherSignature: payload.signature as Hex | "",
          });
        },

        async closeFromStoredVoucher(input) {
          const record = await ctx.store.get(input.offerId);
          const state = record?.detail as ChannelState | undefined;
          if (!state?.voucher) throw new AppSdkError("offer_not_found", "no cached voucher");
          const credential = parseCredential(state.voucher);
          const payload = sessionPayloadSchema.parse(credential.payload);
          if (payload.action !== "voucher") throw new AppSdkError("invalid_params", "cached value is not voucher");
          return close({
            ...input,
            channelId: payload.channelId as Hex,
            cumulativeAmount: payload.cumulativeAmount,
            voucherSignature: payload.voucherSignature as Hex,
          });
        },
      };
    },
  };
}
