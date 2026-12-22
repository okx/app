import { safePaymentResponse } from "../sa/paymentErrors.js";
import type { AppSaApiClient } from "../sa/AppSaApiClient.js";
import type { SettleRequest } from "../sa/types.js";
import { assertOffer, assertReceipt, assertResponseBinding } from "../sa/responseBinding.js";
import {
  AppSdkError,
  buildChallengeHeader,
  buildOpaque,
  computeChallengeId,
  decodeJcsB64,
  encodeJcsB64,
  errorFromReason,
  newOfferId,
  parseCredential,
  putOfferId,
  readOfferId,
  verifyChallengeId,
} from "../core/index.js";
import type { Challenge, Intent, Receipt } from "../core/types.js";
import { attachReceipt, type AppContext, type PaymentResult } from "./app.js";
import { normalizeEvmAddress } from "./evm.js";
import { pendingOffer, type OfferRecord, type ResourceBinding } from "./store.js";
import type { MethodDetails } from "../schemas/common.js";
import { subscriptionPayloadSchema, subscriptionRequestSchema, subscriptionSignedRequestFieldsSchema } from "../schemas/subscription.js";
import { buildSubscriptionTermsTypedData, subscriptionDomain } from "../core/eip712/subscription.js";
import { scheduledChangeContext, type SubscriptionChangeContext } from "../sa/subscriptionChange.js";
import { hashTypedData, type Address, type Hex } from "viem";
import type { SubscriptionCreateBinding } from "./store.js";

/**
 * Capabilities commonly use EIP-55 checksum addresses, while the APP/1
 * Facilitator wire contract requires lowercase hex. Canonicalize at the
 * Seller boundary so Buyers sign the exact form that settlement accepts.
 */
function normalizeMethodDetails(details: MethodDetails): MethodDetails {
  if (!details.permit2) return { ...details };

  const permit2Address = normalizeEvmAddress(
    details.permit2.permit2Address,
    "methodDetails.permit2.permit2Address",
  );
  const domain = { ...details.permit2.eip712Domain };
  if (typeof domain.verifyingContract === "string") {
    domain.verifyingContract = normalizeEvmAddress(
      domain.verifyingContract,
      "methodDetails.permit2.eip712Domain.verifyingContract",
    );
  }

  return {
    ...details,
    permit2: {
      ...details.permit2,
      permit2Address,
      spender: normalizeEvmAddress(details.permit2.spender, "methodDetails.permit2.spender"),
      eip712Domain: domain,
      ...(details.permit2.facilitator
        ? {
            facilitator: normalizeEvmAddress(
              details.permit2.facilitator,
              "methodDetails.permit2.facilitator",
            ),
          }
        : {}),
    },
  };
}

export interface ChallengeOptions {
  expiresInSec?: number;
  opaque?: Record<string, string>;
  offerId?: string;
  /** Replace terms only for a protocol lifecycle update that reuses an offer id. */
  replaceOffered?: boolean;
  resourceBinding?: ResourceBinding;
  resourceScope?: string;
}

/** Build methodDetails from the Facilitator's advertised capabilities. */
export async function resolveMethodDetails(
  client: AppSaApiClient,
  intent: "charge" | "upto" | "session" | "subscription",
  chainId: number,
  supplied?: MethodDetails,
): Promise<MethodDetails> {
  if (supplied) return normalizeMethodDetails(supplied);
  const capabilities = await client.capabilities();
  if (capabilities.protocol !== "app/1" || !capabilities.methods.evm.chains.includes(chainId)) {
    throw new AppSdkError("unsupported_chain");
  }
  const acceptedTypes = capabilities.intents[intent]?.evm;
  if (!acceptedTypes?.length) throw new AppSdkError("unsupported_intent");
  const evm = capabilities.methods.evm;
  const details: MethodDetails = {
    chainId,
    feePayer: evm.feePayer,
    acceptedTypes: acceptedTypes as MethodDetails["acceptedTypes"],
  };
  const spender = intent === "charge" ? evm.exactPermit2Proxy : intent === "upto" ? evm.uptoPermit2Proxy : undefined;
  if (spender) {
    const permit2Address = normalizeEvmAddress(evm.permit2Address, "capabilities.methods.evm.permit2Address");
    const spenderField = intent === "charge" ? "exactPermit2Proxy" : "uptoPermit2Proxy";
    details.permit2 = {
      permit2Address,
      spender: normalizeEvmAddress(spender, `capabilities.methods.evm.${spenderField}`),
      eip712Domain: {
        name: "Permit2",
        chainId,
        verifyingContract: permit2Address,
      },
    };
    if (intent === "upto" && evm.facilitator) {
      details.permit2.facilitator = normalizeEvmAddress(
        evm.facilitator,
        "capabilities.methods.evm.facilitator",
      );
    }
  }
  return normalizeMethodDetails(details);
}

export async function issueChallenge(
  ctx: AppContext,
  intent: Exclude<Intent, "refund">,
  request: unknown,
  options: ChallengeOptions = {},
): Promise<PaymentResult> {
  const offerId = options.offerId ?? newOfferId();
  const withoutId: Omit<Challenge, "id"> = {
    realm: ctx.realm,
    protocol: "app/1",
    method: "evm",
    intent,
    expires: new Date(Date.now() + (options.expiresInSec ?? 30_000) * 1000).toISOString(),
    opaque: buildOpaque(putOfferId(options.opaque ?? {}, offerId)),
    request: encodeJcsB64(request),
  };
  const id = ctx.secretKey ? await computeChallengeId(ctx.secretKey, withoutId) : offerId;
  const challenge: Challenge = { id, ...withoutId };
  await ctx.store.update(offerId, (current) => {
    if (!current) return { ...pendingOffer(offerId, intent, request),
      ...(options.resourceBinding ? { resourceBinding: options.resourceBinding } : {}),
      ...(options.resourceScope ? { resourceScope: options.resourceScope } : {}) };
    if (current.intent !== intent) throw new AppSdkError("invalid_params", "offer intent cannot change");
    if (options.resourceScope !== undefined && current.resourceScope !== options.resourceScope) {
      throw new AppSdkError("invalid_params", "lifecycle quote cannot change resource scope");
    }
    return options.replaceOffered ? { ...current, offered: request } : current;
  });
  const response = new Response(JSON.stringify({ offerId, challenge }), {
    status: 402,
    headers: {
      "cache-control": "no-store",
      "content-type": "application/json",
      "WWW-Authenticate": buildChallengeHeader(challenge),
    },
  });
  return { status: 402, challenge: response };
}

export async function settleCredential(input: {
  ctx: AppContext;
  saClient: AppSaApiClient;
  authorization: string;
  intent: Exclude<Intent, "refund">;
  authoritativeRequest: unknown;
  actualAmount?: string | (() => string | Promise<string>);
  verifyFirst?: boolean;
  syncSettle?: boolean;
  /** Only for lifecycle operations which intentionally reuse a successful offer. */
  allowDuplicateOffer?: boolean;
  /** Use the current lifecycle operation terms after an intentional offer update. */
  useAuthoritativeOffer?: boolean;
  /** Stable business key. Replays must additionally match the original credential identity. */
  attemptId?: string;
  resourceBinding?: ResourceBinding;
  resourceScope?: string;
  beforeSubmit?: (record: OfferRecord | undefined) => void;
  /** Runs under the offer lock, alongside attempt persistence; no external I/O. */
  applyReceipt?: (record: OfferRecord, receipt: Receipt, firstAcceptance: boolean) => OfferRecord;
}): Promise<PaymentResult> {
  const { ctx, saClient, intent } = input;
  const credential = parseCredential(input.authorization);
  const challenge = credential.challenge;
  if (
    challenge.protocol !== "app/1" ||
    challenge.method !== "evm" ||
    challenge.intent !== intent ||
    challenge.realm !== ctx.realm
  ) {
    throw new AppSdkError("invalid_params", "credential challenge does not match this seller");
  }
  const expires = Date.parse(challenge.expires);
  if (!Number.isFinite(expires)) throw new AppSdkError("invalid_params", "invalid challenge expiry");
  if (ctx.secretKey) {
    const challengeForVerification = challengeForIdVerification(challenge);
    const keys = [ctx.secretKey, ...(ctx.previousSecretKeys ?? [])];
    const verified = (await Promise.all(
      keys.map((key) => verifyChallengeId(key, challengeForVerification)),
    )).some(Boolean);
    if (!verified) throw new AppSdkError("signature_invalid", "challenge id binding failed");
  }

  const offerId = readOfferId(challenge.opaque);
  // The business key prevents a second mutation; a separate canonical identity
  // prevents another authorization from borrowing that mutation's receipt.
  const credentialDigest = await credentialFingerprint(encodeJcsB64({
    ...credential,
    challenge: { ...challenge, request: decodeJcsB64(challenge.request) },
  }));
  const attemptId = input.attemptId ?? (intent === "subscription" ? "subscription:create" :
    intent === "charge" || intent === "upto" ? `${intent}:pay` : credentialDigest);
  const payer = credentialPayer(credential.payload, credential.source);
  return ctx.store.executeAtomically(offerId, async () => {
    const record = await ctx.store.get(offerId);
    if (input.resourceScope !== record?.resourceScope && (input.resourceScope !== undefined || record?.resourceScope !== undefined)) {
      throw new AppSdkError("invalid_params", "credential does not belong to this resource scope");
    }
    if (input.resourceBinding && (!record?.resourceBinding ||
        record.resourceBinding.method !== input.resourceBinding.method ||
        record.resourceBinding.url !== input.resourceBinding.url)) {
      throw new AppSdkError("invalid_params", "credential does not belong to this HTTP resource");
    }
    // Immutable terms and route policy apply to terminal/pending replay too.
    const echoedRequest = decodeJcsB64(challenge.request);
    const offered = input.useAuthoritativeOffer ? input.authoritativeRequest : record?.offered ?? input.authoritativeRequest;
    if (!isSuperset(echoedRequest, offered) || !isSuperset(echoedRequest, input.authoritativeRequest)) {
      throw new AppSdkError("invalid_params", "settle request does not match offered terms");
    }
    let createBinding = record?.subscriptionCreateBindings?.[attemptId];
    const changeBinding = scheduledChangeContext({ challenge, payload: credential.payload });
    const persist = async (receipt: Receipt, firstAcceptance: boolean) => {
      let applicationError: unknown;
      const updated = await ctx.store.update(offerId, (current) => {
        const next: OfferRecord = { ...(current ?? pendingOffer(offerId, intent, offered)), status: receipt.status,
          settledAmount: receipt.settledAmount ?? current?.settledAmount ?? "", receipt,
          attempts: { ...(current?.attempts ?? {}), [attemptId]: receipt },
          ...(firstAcceptance && createBinding ? { subscriptionCreateBindings: {
            ...current?.subscriptionCreateBindings, [attemptId]: createBinding,
          } } : {}),
          ...(firstAcceptance ? { attemptDetails: { ...current?.attemptDetails, [attemptId]: {
            payload: credential.payload, source: credential.source, credentialDigest, payer,
          } } } : {}) };
        try {
          const applied = input.applyReceipt ? input.applyReceipt(next, receipt, firstAcceptance) : next;
          return { ...applied, applicationErrors: { ...applied.applicationErrors, [attemptId]: false } };
        } catch (error) {
          applicationError = error;
          return { ...next, applicationErrors: { ...next.applicationErrors, [attemptId]: true } };
        }
      });
      if (applicationError) throw new AppSdkError("internal_error", "accepted payment requires local state reconciliation; do not resubmit");
      return updated;
    };
    const priorAttempt = record?.attempts?.[attemptId];
    if (priorAttempt) {
      const original = record?.attemptDetails?.[attemptId];
      if (!isObject(original) || typeof original.credentialDigest !== "string") {
        throw new AppSdkError("invalid_params", "recorded payment has no credential identity; trusted read-only reconciliation is required");
      }
      if (original.credentialDigest !== credentialDigest || original.payer !== payer) {
        throw new AppSdkError("invalid_params", "credential does not match the original payment attempt");
      }
      if (priorAttempt.status === "success" || priorAttempt.status === "failed") {
        if (record?.applicationErrors?.[attemptId]) {
          if (!input.applyReceipt) throw new AppSdkError("internal_error", "accepted payment requires local state reconciliation");
          await persist(priorAttempt, false);
        }
        return paymentResult(priorAttempt);
      }
      // A pending/timeout receipt means the original mutating request was
      // already accepted. Replays are status recovery only: never submit the
      // credential to /settle again, even when the caller reuses the exact
      // same Authorization header after the offer itself has expired.
      const resumed = await reconcilePendingReceipt(
        saClient,
        offerId,
        priorAttempt,
        ctx.pollIntervalMs,
        ctx.pollPending ? ctx.pollMaxAttempts : 1,
        createBinding,
        changeBinding,
      );
      await persist(resumed, false);
      if (resumed.status !== priorAttempt.status) {
        await ctx.hooks?.afterSettle?.(credential, resumed);
        if (resumed.status === "failed") await ctx.hooks?.onSettleFailure?.(credential, resumed);
        if (resumed.status === "timeout") await ctx.hooks?.onSettlementTimeout?.(credential, resumed);
      }
      return paymentResult(resumed);
    }
    // Challenge expiry prevents a NEW mutation. It must not make an already
    // submitted pending/timeout attempt unrecoverable: those replays only
    // query authoritative status and never resubmit the payment.
    if (expires < Date.now()) throw new AppSdkError("expired");
    if (
      ["charge", "upto", "subscription"].includes(intent) &&
      (record?.status === "success" || record?.receipt || Object.keys(record?.attempts ?? {}).length > 0) &&
      !input.allowDuplicateOffer
    ) {
      // Legacy/unbound receipts are not authorization evidence. Never create
      // another payment, nor grant access merely because this offer succeeded.
      throw new AppSdkError("duplicate_offer");
    }
    input.beforeSubmit?.(record);
    if (intent === "subscription") {
      const signedFields = subscriptionSignedRequestFieldsSchema.safeParse(echoedRequest);
      if (!signedFields.success) {
        const field = signedFields.error.issues[0]?.path.join(".") || "request";
        throw new AppSdkError(
          "invalid_params",
          `subscription credential challenge.request missing or invalid field: ${field}; ` +
          "Buyer signing must echo the actual signed termsDeadline, salt and permitHash",
        );
      }
      // Validate only. Never substitute expires/sigDeadline, invent a salt, or
      // replace the PermitSingle hash: these values belong to the Buyer's terms signature.
      createBinding = initialSubscriptionBinding(echoedRequest, credential.payload);
    }

    const settleRequest: SettleRequest = {
      challenge,
      payload: credential.payload,
      syncSettle: input.syncSettle ?? false,
    };
    if (credential.source !== undefined) settleRequest.source = credential.source;

    if (ctx.hooks?.beforeVerify && (await ctx.hooks.beforeVerify(credential)) === false) {
      throw new AppSdkError("invalid_params", "beforeVerify rejected credential");
    }
    if (input.verifyFirst) {
      const verified = safePaymentResponse(await saClient.verify(settleRequest));
      if (!verified.valid) {
        throw errorFromReason(verified.errorReason ?? "invalid_params");
      }
    }
    if (input.actualAmount !== undefined) {
      settleRequest.actualAmount =
        typeof input.actualAmount === "function" ? await input.actualAmount() : input.actualAmount;
    }
    if (ctx.hooks?.beforeSettle && (await ctx.hooks.beforeSettle(credential, offered)) === false) {
      throw new AppSdkError("invalid_params", "beforeSettle rejected credential");
    }

    let receipt = await saClient.settle(settleRequest);
    assertReceipt(receipt, { offerId, intent });
    receipt = { ...receipt, intent, offerId: receipt.offerId ?? offerId };
    // Accepted evidence must survive any subsequent status-query failure.
    await persist(receipt, true);
    if (ctx.pollPending && receipt.status === "pending") {
      receipt = await reconcilePendingReceipt(saClient, offerId, receipt, ctx.pollIntervalMs, ctx.pollMaxAttempts, createBinding, changeBinding);
      await persist(receipt, false);
    }
    await ctx.hooks?.afterSettle?.(credential, receipt);
    if (receipt.status === "failed") await ctx.hooks?.onSettleFailure?.(credential, receipt);
    if (receipt.status === "timeout") await ctx.hooks?.onSettlementTimeout?.(credential, receipt);
    return paymentResult(receipt);
  });
}

function paymentResult(original: Receipt): PaymentResult {
  const receipt = safePaymentResponse(original);
  return {
    status: 200,
    receipt,
    // Only terminal success unlocks the protected resource. Stable replay of
    // failed receipts therefore remains a 402 without repeating settlement.
    withReceipt: (response) => {
      const wireResponse = receipt.status === "success"
        ? response
        : new Response(JSON.stringify({ status: receipt.status, receipt }), {
            status: 402,
            statusText: "Payment Required",
            headers: { "content-type": "application/json", "cache-control": "no-store" },
          });
      return attachReceipt(wireResponse, receipt);
    },
  };
}

async function credentialFingerprint(authorization: string): Promise<string> {
  const digest = new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(authorization)));
  return Array.from(digest, (value) => value.toString(16).padStart(2, "0")).join("");
}

function credentialPayer(payload: unknown, source: string | undefined): string | undefined {
  if (isObject(payload)) {
    if (typeof payload.from === "string") return payload.from;
    if (isObject(payload.authorization) && typeof payload.authorization.from === "string") {
      return payload.authorization.from;
    }
  }
  return source?.match(/^did:pkh:eip155:\d+:(0x[0-9a-fA-F]{40})$/)?.[1];
}

/**
 * Subscription signing adds three buyer-derived fields to the echoed request. They are validated
 * by the Facilitator and by the seller-term superset check, but cannot be known when the Seller
 * signs the original challenge id. Exclude only those additive fields from id verification.
 */
function challengeForIdVerification(challenge: Challenge): Challenge {
  if (challenge.intent !== "subscription") return challenge;
  const request = decodeJcsB64<unknown>(challenge.request);
  if (!isObject(request)) return challenge;
  const normalized = { ...request };
  delete normalized.termsDeadline;
  delete normalized.salt;
  delete normalized.permitHash;
  return { ...challenge, request: encodeJcsB64(normalized) };
}

export async function reconcilePendingReceipt(
  client: AppSaApiClient,
  offerId: string,
  receipt: Receipt,
  intervalMs: number,
  maxAttempts: number,
  /** Only the persisted, original CREATE identity; never a new retry's signed salt. */
  createBinding?: SubscriptionCreateBinding,
  changeBinding?: SubscriptionChangeContext,
): Promise<Receipt> {
  if (changeBinding) {
    for (let attempt = 0; attempt < maxAttempts; attempt++) {
      try {
        const current = await client.subscriptionChangeReceipt(changeBinding);
        if (current.status === "success" || current.status === "failed") return current;
      } catch { return receipt; }
      if (attempt + 1 < maxAttempts) await new Promise((resolve) => setTimeout(resolve, intervalMs));
    }
    return receipt;
  }
  for (let attempt = 0; attempt < maxAttempts; attempt++) {
    let view;
    try { view = await client.getOffer(offerId); } catch { return receipt; }
    assertOffer(view, { offerId, intent: receipt.intent, payer: receipt.payer });
    // A multi-action offer's latest transaction is not necessarily this operation.
    const intent = receipt.intent ?? view.intent;
    if (intent === "subscription" && createBinding) {
      const matches = view.offerId === offerId && view.intent === "subscription" &&
        view.subscription?.subId?.toLowerCase() === createBinding.subId.toLowerCase() &&
        view.payer?.toLowerCase() === createBinding.payer.toLowerCase() &&
        view.chainId === createBinding.chainId &&
        view.token?.toLowerCase() === createBinding.token.toLowerCase() &&
        view.recipient?.toLowerCase() === createBinding.recipient.toLowerCase() &&
        view.subscription?.planId?.toLowerCase() === createBinding.planId.toLowerCase();
      // CREATE can be pending before its callback has populated subId/reference.
      // A later change must never turn this original CREATE into a false success.
      if (!matches || (view.status === "success" && !view.reference)) {
        if (attempt + 1 < maxAttempts) await new Promise((resolve) => setTimeout(resolve, intervalMs));
        continue;
      }
      if (receipt.reference && view.reference?.toLowerCase() !== receipt.reference.toLowerCase()) return receipt;
    } else if (intent !== "charge" && intent !== "upto" && intent !== "refund") {
      if (!receipt.reference) return receipt;
      if (!view.reference || view.reference.toLowerCase() !== receipt.reference.toLowerCase()) {
        if (!client.getOfferTransactions) return receipt;
        let history;
        try { history = await client.getOfferTransactions(offerId); } catch { return receipt; }
        assertResponseBinding(history, { offerId });
        if (!Array.isArray(history.transactions)) return receipt;
        const operation = history.transactions.find((tx) => tx.reference?.toLowerCase() === receipt.reference!.toLowerCase());
        if (!operation || !["success", "failed", "timeout"].includes(operation.status.toLowerCase())) return receipt;
        view = { ...view, status: operation.status.toLowerCase() as typeof view.status, reference: operation.reference };
      }
    }
    if (["success", "failed", "timeout"].includes(view.status)) {
      const status = view.status as Receipt["status"];
      return {
        ...receipt,
        success: status === "success",
        status,
        ...(!receipt.reference && view.reference ? { reference: view.reference } : {}),
        ...((receipt.settledAmount ?? view.settledAmount) !== undefined
          ? { settledAmount: receipt.settledAmount ?? view.settledAmount }
          : {}),
      };
    }
    if (attempt + 1 < maxAttempts) await new Promise((resolve) => setTimeout(resolve, intervalMs));
  }
  return receipt;
}

function initialSubscriptionBinding(request: unknown, payload: unknown): SubscriptionCreateBinding | undefined {
  const parsed = subscriptionRequestSchema.safeParse(request);
  const signed = subscriptionSignedRequestFieldsSchema.safeParse(request);
  const payer = subscriptionPayloadSchema.safeParse(payload);
  if (!parsed.success || !signed.success || !payer.success || parsed.data.changeFrom) return undefined;
  const terms = parsed.data;
  const subId = hashTypedData(buildSubscriptionTermsTypedData(
    subscriptionDomain(terms.methodDetails.chainId, terms.subscriptionContract as Address), {
      payer: payer.data.from as Address, merchant: terms.recipient as Address, facilitator: terms.facilitator as Address,
      token: terms.currency as Address, amountPerPeriod: terms.amount, periodSec: terms.periodSec,
      maxPeriods: terms.maxPeriods, startAt: terms.startAt,
      initialChargePeriods: terms.initialCharge?.periods ?? 0,
      initialChargeAmount: terms.initialCharge?.amount ?? "0",
      termsDeadline: signed.data.termsDeadline, salt: signed.data.salt as Hex,
      permitHash: signed.data.permitHash as Hex,
      planTier: terms.plan.tier, periodMode: terms.periodMode === "calendar_month" ? 1 : 0,
    },
  ));
  return { subId, payer: payer.data.from, chainId: terms.methodDetails.chainId,
    token: terms.currency, recipient: terms.recipient, planId: terms.plan.id };
}

/** HTTP-only scope; do not lowercase paths, business identifiers or signed fields. */
export function bindResource(request: Request): ResourceBinding {
  const url = new URL(request.url);
  url.hash = "";
  url.searchParams.sort();
  return { method: request.method.toUpperCase(), url: url.toString() };
}

function isSuperset(actual: unknown, expected: unknown): boolean {
  if (Array.isArray(actual) && Array.isArray(expected)) {
    return actual.length === expected.length && actual.every((v, i) => isSuperset(v, expected[i]));
  }
  if (isObject(actual) && isObject(expected)) {
    return Object.entries(expected).every(([key, value]) =>
      Object.prototype.hasOwnProperty.call(actual, key) && isSuperset(actual[key], value),
    );
  }
  return Object.is(actual, expected);
}

function isObject(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}
