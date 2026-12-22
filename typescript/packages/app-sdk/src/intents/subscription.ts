import type { Address } from "viem";
import { AppSdkError, addCalendarMonths, elapsedCalendarMonths, decodeJcsB64, parseCredential, readOfferId } from "../core/index.js";
import type { Receipt } from "../core/types.js";
import {
  subscriptionPayloadSchema,
  subscriptionRequestSchema,
  type InitialCharge,
  type MethodDetails,
  type SubscriptionRequest,
} from "../schemas/index.js";
import type { AppSaApiClient } from "../sa/AppSaApiClient.js";
import type {
  BuyerSubscriptionItem,
  SubscriptionCancelApiRequest,
  SubscriptionCancelPendingChangeApiRequest,
} from "../sa/types.js";
import type { AppContext, PaymentHandler, PaymentMethod } from "../server/app.js";
import { normalizeEvmAddress } from "../server/evm.js";
import { issueChallenge, resolveMethodDetails, settleCredential } from "../server/protocol.js";
import { pendingOffer, type OfferRecord } from "../server/store.js";

export interface SubscriptionDeps { saClient: AppSaApiClient; resourceScope?: string }

export interface SubscriptionConfig {
  amount: string;
  currency: Address;
  recipient: Address;
  subscriptionContract: Address;
  chainId: number;
  periodMode: "fixed_seconds" | "calendar_month";
  /** ISO 8601 timestamp encoded as numeric epoch seconds on the wire. */
  billingAnchor?: string;
  maxPeriods: number;
  /**
   * Supply a future ISO 8601 start time or omit it to start at the current block time.
   * The SDK encodes an omitted start as zero so the value stays stable between the
   * quote and settlement, including while the Buyer reviews the signature.
   */
  startAt?: string;
  /** A bytes32 plan ID and its numeric uint8 tier. */
  plan: { id: string; tier: number };
  /** One-time prepay covering the first N periods (e.g. an annual discount). */
  initialCharge?: InitialCharge;
  /** A plan change must reuse the original subscription offerId. */
  changeFrom?: { offerId: string; fromSubId: string; effectiveAt: "immediate" | "period_end" };
  methodDetails?: MethodDetails;
  expiresInSec?: number;
  /**
   * Fixed-length periods default to 30 days. Calendar months use zero on the wire.
   */
  periodSec?: number;
}

interface SubscriptionState {
  /** false means placeholder counts, not authoritative paid=0. Legacy snapshots omit this. */
  progressConfirmed?: boolean;
  /** Complete start/anchor timing is needed for local post-charge advancement. */
  scheduleConfirmed?: boolean;
  subId?: string;
  payer?: string;
  planId: string;
  periodMode: "fixed_seconds" | "calendar_month";
  /** Unix seconds. */
  startAt: number;
  /** Unix seconds; 0 when unset (falls back to `startAt` as the anchor). */
  billingAnchorAt: number;
  nextChargeAt: number;
  periodsCharged: number;
  maxPeriods: number;
  periodSec: number;
  lastChargedPeriod: number;
  elapsedPeriods: number;
  updatedAt: number;
  changedToSubId?: string;
  retiredSubIds?: string[];
  status: "active" | "completed" | "cancelled" | "reconciling";
  pendingChange?: Pick<SubscriptionState, "planId" | "periodMode" | "maxPeriods" | "periodSec">;
}

export interface SubscriptionAccessor {
  handle(config: SubscriptionConfig): PaymentHandler;
  charge(offerId: string, syncSettle?: boolean): ReturnType<AppSaApiClient["subscriptionCharge"]>;
  /** Accepted success is preserved even if the local projection needs read-only reconciliation. */
  cancel(request: SubscriptionCancelApiRequest): ReturnType<AppSaApiClient["subscriptionCancel"]>;
  /** Accepted success is preserved even if the local projection needs read-only reconciliation. */
  cancelPendingChange(request: SubscriptionCancelPendingChangeApiRequest): ReturnType<AppSaApiClient["subscriptionCancelPendingChange"]>;
  /** Rehydrate authoritative buyer subscriptions after process/store restart. */
  reconcile(buyer: string, pageSize?: number): Promise<number>;
  due(nowEpochSec?: number): Promise<string[]>;
  runDueCharges(nowEpochSec?: number): Promise<Array<{ offerId: string; result: Awaited<ReturnType<AppSaApiClient["subscriptionCharge"]>> | Error }>>;
}

export function subscription(
  deps: SubscriptionDeps,
): PaymentMethod<"subscription", SubscriptionAccessor> {
  return {
    intent: "subscription",
    bind(ctx: AppContext) {
      const accessor: SubscriptionAccessor = {
        handle(config) {
          // Validate the bytes32 plan ID before requesting a quote.
          if (!/^0x[0-9a-fA-F]{64}$/.test(config.plan.id)) {
            throw new AppSdkError(
              "invalid_params",
              `subscription plan.id must be 0x + 64 hex chars (bytes32), got: ${config.plan.id}`,
            );
          }
          if (!Number.isInteger(config.plan.tier) || config.plan.tier < 0 || config.plan.tier > 255) {
            throw new AppSdkError("invalid_params", "subscription plan.tier must be an integer between 0 and 255");
          }
          if (!Number.isInteger(config.maxPeriods) || config.maxPeriods <= 0) {
            throw new AppSdkError("invalid_params", "subscription maxPeriods must be a positive integer");
          }
          const wirePeriodSec = config.periodMode === "calendar_month" ? 0 : config.periodSec ?? 30 * 24 * 60 * 60;
          if (config.periodMode === "fixed_seconds" && (!Number.isInteger(wirePeriodSec) || wirePeriodSec <= 0)) {
            throw new AppSdkError("invalid_params", "subscription periodSec must be positive for fixed_seconds");
          }
          // Wire value: 0 sentinel ("start now", resolved by the contract via
          // block.timestamp) unless the caller asked for a specific future
          // start. Never Date.now() here — see SubscriptionConfig.startAt.
          let startAtWireValue = 0;
          if (config.startAt !== undefined) {
            startAtWireValue = Math.floor(Date.parse(config.startAt) / 1000);
            if (!Number.isFinite(startAtWireValue)) {
              throw new AppSdkError("invalid_params", `subscription startAt is not a valid ISO 8601 date: ${config.startAt}`);
            }
          }
          let billingAnchorWireValue: number | undefined;
          if (config.billingAnchor !== undefined) {
            billingAnchorWireValue = Math.floor(Date.parse(config.billingAnchor) / 1000);
            if (!Number.isFinite(billingAnchorWireValue)) {
              throw new AppSdkError(
                "invalid_params",
                `subscription billingAnchor is not a valid ISO 8601 date: ${config.billingAnchor}`,
              );
            }
          }
          const requestPromise: Promise<SubscriptionRequest> = Promise.all([
            resolveMethodDetails(deps.saClient, "subscription", config.chainId, config.methodDetails),
            deps.saClient.capabilities(),
          ]).then(([methodDetails, capabilities]) => {
            // The Facilitator relayer EOA the Buyer must sign into
            // SubscriptionTerms.facilitator — picked HERE, at challenge-issue
            // time, and echoed verbatim in the request so the Buyer's terms
            // signature references the same address the Seller committed to.
            // tooling/prepare must read this from the challenge, not
            // independently re-derive it from a later capabilities() call
            // (which could return a different pool member).
            const facilitator = capabilities.methods.evm.facilitator;
            if (!facilitator) {
              throw new AppSdkError("unsupported_intent", "facilitator did not advertise an address for subscription");
            }
            const subscriptionRequest: SubscriptionRequest = {
              amount: config.amount,
              currency: normalizeEvmAddress(config.currency, "subscription.currency"),
              recipient: normalizeEvmAddress(config.recipient, "subscription.recipient"),
              subscriptionContract: normalizeEvmAddress(
                config.subscriptionContract,
                "subscription.subscriptionContract",
              ),
              periodMode: config.periodMode,
              periodSec: wirePeriodSec,
              maxPeriods: config.maxPeriods,
              plan: config.plan,
              facilitator: normalizeEvmAddress(facilitator, "capabilities.methods.evm.facilitator"),
              methodDetails,
              startAt: startAtWireValue,
              ...(billingAnchorWireValue !== undefined ? { billingAnchor: billingAnchorWireValue } : {}),
              ...(config.initialCharge !== undefined ? { initialCharge: config.initialCharge } : {}),
              ...(config.changeFrom !== undefined
                ? { changeFrom: { fromSubId: config.changeFrom.fromSubId, effectiveAt: config.changeFrom.effectiveAt } }
                : {}),
            };
            return subscriptionRequestSchema.parse(subscriptionRequest);
          });

          return async (request) => {
            const authoritativeRequest = await requestPromise;
            const authorization = request.headers.get("authorization");
            if (!authorization) {
              return issueChallenge(ctx, "subscription", authoritativeRequest, {
                ...(deps.resourceScope !== undefined ? { resourceScope: deps.resourceScope } : {}),
                ...(config.expiresInSec !== undefined ? { expiresInSec: config.expiresInSec } : {}),
                ...(config.changeFrom !== undefined
                  ? { offerId: config.changeFrom.offerId, replaceOffered: true }
                  : {}),
              });
            }
            const credential = parseCredential(authorization);
            subscriptionPayloadSchema.parse(credential.payload);
            let attemptId = "subscription:create";
            if (config.changeFrom !== undefined) {
              const echoedRequest = subscriptionRequestSchema.parse(decodeJcsB64(credential.challenge.request));
              if (!echoedRequest.salt) {
                throw new AppSdkError("invalid_params", "subscription change requires a signed salt");
              }
              // A subscription may be changed more than once from the same
              // original subId. The buyer-signed salt identifies one change;
              // replaying that change is idempotent while a new salt executes.
              attemptId = `subscription:change:${config.changeFrom.fromSubId.toLowerCase()}:${echoedRequest.salt.toLowerCase()}`;
            }
            const result = await settleCredential({
              ctx,
              saClient: deps.saClient,
              authorization,
              intent: "subscription",
              ...(deps.resourceScope !== undefined ? { resourceScope: deps.resourceScope } : {}),
              authoritativeRequest,
              attemptId,
              allowDuplicateOffer: config.changeFrom !== undefined,
              useAuthoritativeOffer: config.changeFrom !== undefined,
              applyReceipt(record, receipt) {
                return receipt.status === "success" && !record.appliedAttempts?.[attemptId]
                  ? applySubscriptionSuccess(record, receipt, config, startAtWireValue, billingAnchorWireValue ?? 0, wirePeriodSec, attemptId)
                  : record;
              },
            });
            // Start the scheduler only after the first charge reaches terminal success.
            if (result.status === 200 && result.receipt.status === "success") {
              const offerId = result.receipt.offerId ?? readOfferId(parseCredential(authorization).challenge.opaque);
              // An accepted CREATE is not proof of a paid period. Only an
              // authoritative snapshot can activate the local schedule.
              await reconcileSubscription(ctx, deps.saClient, offerId).catch(() => false);
            }
            return result;
          };
        },

        async charge(offerId, syncSettle = false) {
          try {
            return await deps.saClient.subscriptionCharge({ offerId, syncSettle });
          } finally {
            await reconcileSubscription(ctx, deps.saClient, offerId).catch(() => false);
          }
        },

        async cancel(request) {
          const result = await deps.saClient.subscriptionCancel(request);
          if (result.status === "success") {
            try {
              if (await ctx.store.get(request.offerId)) {
                await ctx.store.update(request.offerId, (record) => {
                  if (!record) throw new AppSdkError("offer_not_found");
                  const state = record.detail as SubscriptionState;
                  return { ...record, detail: { ...state, status: "cancelled", updatedAt: nowSec() } };
                });
              }
            } catch {
              // The cancellation has already succeeded. Preserve its Receipt;
              // recover a missing/stale projection via reconcile(), never POST again.
            }
          }
          return result;
        },

        async cancelPendingChange(request) {
          const result = await deps.saClient.subscriptionCancelPendingChange(request);
          if (result.status === "success") {
            try {
              if (await ctx.store.get(request.offerId)) {
                await ctx.store.update(request.offerId, (record) => {
                  if (!record) throw new AppSdkError("offer_not_found");
                  const state = record.detail as SubscriptionState;
                  const { pendingChange: _removed, ...withoutPending } = state;
                  return { ...record, detail: { ...withoutPending, updatedAt: nowSec() } };
                });
              }
            } catch {
              // Projection failure cannot turn an accepted cancellation into
              // payment failure or justify a second cancel-pending-change POST.
            }
          }
          return result;
        },

        async reconcile(buyer, pageSize = 100) {
          if (!Number.isSafeInteger(pageSize) || pageSize <= 0) {
            throw new AppSdkError("invalid_params", "pageSize must be a positive integer");
          }
          let reconciled = 0;
          for (let offset = 0, page = 0; page < 100; page++, offset += pageSize) {
            const response = await deps.saClient.subscriptionList({ buyer, limit: pageSize, offset });
            for (const item of response.subscriptions) {
              await reconcileListItem(ctx, item);
              reconciled++;
            }
            if (response.subscriptions.length < pageSize) break;
          }
          return reconciled;
        },

        async due(nowEpochSec = Math.floor(Date.now() / 1000)) {
          const records = await ctx.store.list();
          return records.flatMap((record) => {
            if (record.intent !== "subscription") return [];
            const state = record.detail as SubscriptionState | null;
            return state?.status === "active" &&
              state.nextChargeAt <= nowEpochSec &&
              state.maxPeriods > 0 &&
              state.periodsCharged < state.maxPeriods
              ? [record.offerId]
              : [];
          });
        },

        async runDueCharges(nowEpochSec = Math.floor(Date.now() / 1000)) {
          const output: Array<{ offerId: string; result: Awaited<ReturnType<AppSaApiClient["subscriptionCharge"]>> | Error }> = [];
          for (const offerId of await accessor.due(nowEpochSec)) {
            const before = await ctx.store.get(offerId);
            const previousPeriod = (before?.detail as SubscriptionState | null | undefined)?.lastChargedPeriod ?? 0;
            try {
              const result = await deps.saClient.subscriptionCharge({ offerId, syncSettle: true });
              // A synchronous charge can time out. Advance only after confirmed settlement.
              if (result.status === "success") {
                const synced = await reconcileSubscription(ctx, deps.saClient, offerId).catch(() => false);
                const after = await ctx.store.get(offerId);
                const authoritativePeriod =
                  (after?.detail as SubscriptionState | null | undefined)?.lastChargedPeriod ?? previousPeriod;
                if ((!synced || authoritativePeriod <= previousPeriod) &&
                    Number.isSafeInteger(result.period) && result.period > previousPeriod && result.period <= (before?.detail as SubscriptionState).maxPeriods &&
                    (before?.detail as SubscriptionState).scheduleConfirmed !== false &&
                    result.planChangeTriggered !== true && !result.newSubId) {
                  await advanceLocal(ctx, offerId, result.period);
                }
                await failClosedIfStillAmbiguous(ctx, offerId, previousPeriod, nowEpochSec);
              } else {
                await reconcileSubscription(ctx, deps.saClient, offerId).catch(() => false);
                await failClosedIfStillAmbiguous(ctx, offerId, previousPeriod, nowEpochSec);
              }
              output.push({ offerId, result });
            } catch (error) {
              // period_not_due / charge_in_flight / all_periods_charged and
              // ambiguous transport outcomes self-heal from authoritative
              // status instead of blindly advancing or immediately retrying.
              await reconcileSubscription(ctx, deps.saClient, offerId).catch(() => false);
              await failClosedIfStillAmbiguous(ctx, offerId, previousPeriod, nowEpochSec);
              output.push({ offerId, result: error instanceof Error ? error : new Error(String(error)) });
            }
          }
          return output;
        },
      };
      return accessor;
    },
  };
}

function applySubscriptionSuccess(record: OfferRecord, receipt: Receipt, config: SubscriptionConfig,
  offeredStart: number, billingAnchorAt: number, periodSec: number, attemptId: string): OfferRecord {
  const existing = record.detail as SubscriptionState | null;
  let detail = existing;
  if (existing && config.changeFrom) {
    const replacement = { planId: config.plan.id, periodMode: config.periodMode, maxPeriods: config.maxPeriods, periodSec };
    detail = config.changeFrom.effectiveAt === "immediate" ? { ...existing, ...replacement }
      : { ...existing, pendingChange: replacement };
  } else if (!existing) {
    const startAt = config.startAt !== undefined ? offeredStart : nowSec();
    // Quote terms describe intent, not settled progress (future-start may pay 0,
    // initialCharge may be discounted). Never invent a paid first period.
    detail = { planId: config.plan.id, periodMode: config.periodMode, startAt, billingAnchorAt,
      nextChargeAt: Number.MAX_SAFE_INTEGER, progressConfirmed: false, scheduleConfirmed: false,
      periodsCharged: 0, maxPeriods: config.maxPeriods, periodSec, lastChargedPeriod: 0,
      elapsedPeriods: 0, updatedAt: nowSec(), ...(receipt.payer ? { payer: receipt.payer } : {}), status: "reconciling" };
  }
  return { ...record, detail, appliedAttempts: { ...record.appliedAttempts, [attemptId]: true } };
}

async function reconcileSubscription(
  ctx: AppContext,
  client: Pick<AppSaApiClient, "getOffer" | "subscriptionList">,
  offerId: string,
): Promise<boolean> {
  let listSynced = false;
  let listError: unknown;
  const record = await ctx.store.get(offerId);
  const state = record?.detail as SubscriptionState | null | undefined;
  if (state?.payer) {
    try {
      const pageSize = 100;
      for (let page = 0; page < 20; page++) {
        const response = await client.subscriptionList({
          buyer: state.payer,
          limit: pageSize,
          offset: page * pageSize,
        });
        const items = response.subscriptions.filter((candidate) => candidate.offerId === offerId);
        if (items.length > 0) {
          // Apply the known row first so a successor must follow its changedTo lineage.
          items.sort((a, b) => Number(b.subId.toLowerCase() === state.subId?.toLowerCase()) -
            Number(a.subId.toLowerCase() === state.subId?.toLowerCase()));
          for (const item of items) await reconcileListItem(ctx, item);
          listSynced = true;
        }
        if (response.subscriptions.length < pageSize) break;
      }
    } catch (error) {
      listError = error;
    }
  }
  if (listSynced) return true; // Complete authority snapshot wins over the lagging offer projection.
  try {
    const offerSynced = await reconcileOffer(ctx, client, offerId);
    return offerSynced || listSynced;
  } catch (error) {
    if (listSynced) return true;
    throw listError ?? error;
  }
}

async function reconcileOffer(
  ctx: AppContext,
  client: Pick<AppSaApiClient, "getOffer">,
  offerId: string,
): Promise<boolean> {
  const view = await client.getOffer(offerId);
  const authoritative = view.subscription;
  if (view.offerId !== offerId || !authoritative || !authoritative.subId ||
      !Number.isSafeInteger(authoritative.lastChargedPeriod) || authoritative.lastChargedPeriod < 0) return false;
  const existing = await ctx.store.get(offerId);
  if (!existing || existing.intent !== "subscription" || !existing.detail) return false;
  const known = existing.detail as SubscriptionState;
  if (known.subId && known.subId.toLowerCase() !== authoritative.subId.toLowerCase()) return false;
  await ctx.store.update(offerId, (record) => {
    if (!record || record.intent !== "subscription" || !record.detail) {
      throw new AppSdkError("offer_not_found", "subscription state disappeared during reconciliation");
    }
    const state = record.detail as SubscriptionState;
    if (state.subId && state.subId.toLowerCase() !== authoritative.subId.toLowerCase()) return record;
    if (authoritative.lastChargedPeriod > state.maxPeriods) return record;
    const confirmed = state.progressConfirmed !== false;
    const lastChargedPeriod = confirmed
      ? Math.max(state.lastChargedPeriod, authoritative.lastChargedPeriod) : authoritative.lastChargedPeriod;
    const parsedNext = Date.parse(authoritative.nextChargeAt);
    const hasKnownNext = state.nextChargeAt !== Number.MAX_SAFE_INTEGER;
    const nextChargeAt = Number.isFinite(parsedNext) && (!confirmed || authoritative.lastChargedPeriod >= state.lastChargedPeriod)
      ? confirmed && hasKnownNext ? Math.max(Math.floor(parsedNext / 1000), state.nextChargeAt) : Math.floor(parsedNext / 1000)
      : state.nextChargeAt;
    const planChanged = authoritative.planId !== undefined &&
      authoritative.planId.toLowerCase() !== state.planId.toLowerCase();
    const { pendingChange: _pending, ...withoutPending } = state;
    const next: SubscriptionState = {
      ...(planChanged ? withoutPending : state),
      subId: authoritative.subId,
      ...(view.payer ? { payer: view.payer } : {}),
      planId: authoritative.planId ?? state.planId,
      periodsCharged: lastChargedPeriod,
      lastChargedPeriod,
      progressConfirmed: true,
      nextChargeAt,
      updatedAt: nowSec(),
      status: state.status === "cancelled" || state.status === "completed"
        ? state.status
        : lastChargedPeriod >= state.maxPeriods ? "completed"
          : nextChargeAt === Number.MAX_SAFE_INTEGER ? "reconciling" : "active",
    };
    return { ...record, settledAmount: view.settledAmount ?? record.settledAmount, detail: next };
  });
  return true;
}

async function reconcileListItem(ctx: AppContext, item: BuyerSubscriptionItem): Promise<void> {
  const periodMode: SubscriptionState["periodMode"] = item.periodMode === 1
    ? "calendar_month"
    : "fixed_seconds";
  const status: SubscriptionState["status"] = item.serviceEnded || item.lastChargedPeriod >= item.maxPeriods
    ? "completed"
    : !item.isActive ? "cancelled" : item.nextChargeableAt == null ? "reconciling" : "active";
  const nextChargeAt = item.nextChargeableAt ?? Number.MAX_SAFE_INTEGER;
  await ctx.store.update(item.offerId, (record) => {
    const current = record?.detail as SubscriptionState | null | undefined;
    if (current?.retiredSubIds?.some((id) => id.toLowerCase() === item.subId.toLowerCase())) return record!;
    const sameSub = current?.subId?.toLowerCase() === item.subId.toLowerCase();
    const confirmed = sameSub && current.progressConfirmed !== false;
    const switched = current?.subId && !sameSub;
    if (switched && current.changedToSubId?.toLowerCase() !== item.subId.toLowerCase()) return record!;
    const paid = confirmed ? Math.max(current.lastChargedPeriod, item.lastChargedPeriod) : item.lastChargedPeriod;
    const stale = confirmed && item.lastChargedPeriod < current.lastChargedPeriod;
    const state: SubscriptionState = {
      subId: item.subId,
      payer: item.payer,
      planId: item.planId,
      periodMode,
      startAt: item.startAt,
      billingAnchorAt: item.billingAnchorAt,
      nextChargeAt: stale ? current.nextChargeAt
        : confirmed && current.nextChargeAt !== Number.MAX_SAFE_INTEGER ? Math.max(current.nextChargeAt, nextChargeAt) : nextChargeAt,
      progressConfirmed: true,
      scheduleConfirmed: true,
      periodsCharged: paid,
      maxPeriods: item.maxPeriods,
      periodSec: item.periodSec,
      lastChargedPeriod: paid,
      elapsedPeriods: sameSub ? Math.max(current.elapsedPeriods, item.elapsedPeriods) : item.elapsedPeriods,
      updatedAt: nowSec(),
      ...(item.changedToSubId ? { changedToSubId: item.changedToSubId } : {}),
      ...(sameSub && current?.pendingChange !== undefined ? { pendingChange: current.pendingChange } : {}),
      ...(current?.retiredSubIds || switched ? { retiredSubIds: [...(current?.retiredSubIds ?? []), ...(switched ? [current.subId!] : [])] } : {}),
      status: sameSub && (current.status === "cancelled" || current.status === "completed") ? current.status : status,
    };
    return {
      ...(record ?? pendingOffer(item.offerId, "subscription", {
        amount: item.amountPerPeriod,
        currency: item.token,
        maxPeriods: item.maxPeriods,
        periodMode,
        periodSec: item.periodSec,
        plan: { id: item.planId, tier: item.planTier },
      })),
      status: "success",
      settledAmount: item.totalPulled,
      detail: state,
    };
  });
}

async function advanceLocal(ctx: AppContext, offerId: string, confirmedPeriod: number): Promise<void> {
  await ctx.store.update(offerId, (record) => {
    if (!record) throw new Error(`offer ${offerId} disappeared`);
    const state = record.detail as SubscriptionState;
    const periodsCharged = Math.max(state.lastChargedPeriod, confirmedPeriod);
    const effectiveState = state;
    const anchor = state.billingAnchorAt > 0 ? state.billingAnchorAt : state.startAt;
    const nextChargeAt = state.periodMode === "calendar_month"
      ? addCalendarMonths(anchor, elapsedCalendarMonths(anchor, state.startAt) + periodsCharged)
      : state.startAt + state.periodSec * periodsCharged;
    return {
      ...record,
      detail: {
        ...effectiveState,
        periodsCharged,
        lastChargedPeriod: periodsCharged,
        elapsedPeriods: Math.max(effectiveState.elapsedPeriods, periodsCharged),
        updatedAt: nowSec(),
        nextChargeAt,
        status: periodsCharged >= effectiveState.maxPeriods ? "completed" : "active",
      } satisfies SubscriptionState,
    };
  });
}

async function failClosedIfStillAmbiguous(
  ctx: AppContext,
  offerId: string,
  previousPeriod: number,
  attemptedAt: number,
): Promise<void> {
  await ctx.store.update(offerId, (record) => {
    if (!record || record.intent !== "subscription" || !record.detail) {
      throw new AppSdkError("offer_not_found");
    }
    const state = record.detail as SubscriptionState;
    if (
      state.status === "active" &&
      state.lastChargedPeriod <= previousPeriod &&
      state.nextChargeAt <= attemptedAt
    ) {
      return { ...record, detail: { ...state, status: "reconciling", updatedAt: nowSec() } };
    }
    return record;
  });
}

function nowSec(): number {
  return Math.floor(Date.now() / 1000);
}
