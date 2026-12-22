import type { Receipt } from "../core/types.js";
import { AppSdkError } from "../core/errors.js";
import { knownReason, safePaymentResponse } from "./paymentErrors.js";
import { readOfferId } from "../core/offer.js";
import { assertOffer, assertReceipt, assertResponseBinding } from "./responseBinding.js";
import type { CancellationReferenceContext, CancellationReferenceResolver } from "./cancellation.js";
import { scheduledChangeContext, subscriptionChangeKey, type SubscriptionChangeContext,
  type SubscriptionChangeReferenceResolver } from "./subscriptionChange.js";
import type {
  CapabilitiesResponse,
  VerifyRequest,
  VerifyResponse,
  SettleRequest,
  RefundApiRequest,
  OfferResponse,
  OfferTransactionsResponse,
  SessionCloseApiRequest,
  SubscriptionChargeApiRequest,
  SubscriptionChargeResponse,
  SubscriptionCancelApiRequest,
  SubscriptionCancelResponse,
  SubscriptionCancelPendingChangeApiRequest,
  SubscriptionAllowanceStatusQuery,
  SubscriptionAllowanceStatusResponse,
  SubscriptionListQuery,
  BuyerSubscriptionsResponse,
} from "./types.js";

const DEFAULT_BASE_URL = "https://web3.okx.com";
const API_PREFIX = "/api/v6/pay/app/v1";

export interface SaApiErrorInfo {
  method: "GET" | "POST";
  path: string;
  requestBody?: string | undefined;
  httpStatus: number;
  responseBody?: string | undefined;
  /** Safe diagnostic metadata, including failures carried by an HTTP 200 envelope. */
  errorReason?: string;
  businessCode?: number | string;
}

export interface AppSaApiClientConfig {
  /** OKX API key. */
  apiKey: string;
  /** HMAC-SHA256 signing secret. */
  secretKey: string;
  /** OKX API passphrase. */
  passphrase: string;
  /** Base URL (without trailing slash). Defaults to "https://web3.okx.com". */
  baseUrl?: string;
  /** Optional error callback; wrapped in try/catch, never affects the flow. */
  onError?: (info: SaApiErrorInfo) => void;
  /** Opt in to raw HTTP bodies in onError. They may contain signatures or credentials. */
  includeSensitiveErrorBodies?: boolean;
  /** Overall request timeout. Defaults to 30 seconds. */
  timeoutMs?: number;
  /** Opt-in trusted read-only cancellation evidence. Never causes another POST. */
  cancellationReferenceResolver?: CancellationReferenceResolver;
  /** Action-bound chain evidence; absent means keep schedules/cancel-pending pending, never borrow Offer.reference. */
  subscriptionChangeReferenceResolver?: SubscriptionChangeReferenceResolver;
}

/**
 * Authenticated client for the APP/1 Facilitator at `/api/v6/pay/app/v1`.
 *
 * Accepts both direct business objects and the deployed `{code,data,msg}`
 * envelope. HTTP 200 alone is not business success; envelope failures are
 * classified separately and reported through the redacted error callback.
 */
export class AppSaApiClient {
  private readonly baseUrl: string;
  private readonly apiKey: string;
  private readonly secretKey: string;
  private readonly passphrase: string;
  private readonly onError: ((info: SaApiErrorInfo) => void) | undefined;
  private readonly timeoutMs: number;
  private readonly includeSensitiveErrorBodies: boolean;
  private readonly cancellationResolver: CancellationReferenceResolver | undefined;
  private readonly changeResolver: SubscriptionChangeReferenceResolver | undefined;
  private readonly changeReceipts = new Map<string, { context: SubscriptionChangeContext; receipt: Receipt }>();
  private readonly cancellationContexts = new Map<string, CancellationReferenceContext>();

  constructor(config: AppSaApiClientConfig) {
    this.baseUrl = (config.baseUrl ?? DEFAULT_BASE_URL).replace(/\/+$/, "");
    this.apiKey = config.apiKey;
    this.secretKey = config.secretKey;
    this.passphrase = config.passphrase;
    this.onError = config.onError;
    this.includeSensitiveErrorBodies = config.includeSensitiveErrorBodies ?? false;
    this.timeoutMs = config.timeoutMs ?? 30_000;
    this.cancellationResolver = config.cancellationReferenceResolver;
    this.changeResolver = config.subscriptionChangeReferenceResolver;
  }

  /** GET /capabilities — capability discovery (authoritative at runtime). */
  async capabilities(): Promise<CapabilitiesResponse> {
    return this.get<CapabilitiesResponse>(`${API_PREFIX}/capabilities`);
  }

  /** POST /verify — pre-settlement checks (no on-chain), repeatable. */
  async verify(req: VerifyRequest): Promise<VerifyResponse> {
    return this.post<VerifyResponse>(`${API_PREFIX}/verify`, req);
  }

  /** POST /settle — unified settlement entry (routes on challenge.intent). */
  async settle(req: SettleRequest): Promise<Receipt> {
    const change = scheduledChangeContext(req);
    if (change) this.rememberChange(change);
    const receipt = await this.post<Receipt>(`${API_PREFIX}/settle`, req);
    const payload = req.payload as { from?: string; authorization?: { from?: string } };
    const payer = payload?.authorization?.from ?? payload?.from ?? req.source?.match(/:(0x[0-9a-fA-F]{40})$/)?.[1];
    assertReceipt(receipt, { offerId: readOfferId(req.challenge.opaque), intent: req.challenge.intent, payer });
    if (change) return this.acceptChange(change, receipt);
    return receipt;
  }

  private rememberChange(context: SubscriptionChangeContext): void {
    const key = subscriptionChangeKey(context);
    if (!this.changeReceipts.has(key)) this.changeReceipts.set(key, { context, receipt: {
      protocol: "app/1", method: "evm", intent: "subscription", offerId: context.offerId,
      success: false, status: "pending", settledAmount: "0", timestamp: new Date().toISOString(),
    } });
  }

  private async acceptChange(context: SubscriptionChangeContext, raw: Partial<Receipt>): Promise<Receipt> {
    this.rememberChange(context);
    const { reference: _unboundHash, ...safe } = raw;
    const entry = this.changeReceipts.get(subscriptionChangeKey(context))!;
    entry.receipt = { ...entry.receipt, ...safe, settledAmount: "0", success: false,
      status: raw.status === "failed" ? "failed" : "pending" };
    return this.subscriptionChangeReceipt(context);
  }

  /** Read-only recovery for this exact action. Never resubmits settle/cancel-pending. */
  async subscriptionChangeReceipt(context: SubscriptionChangeContext): Promise<Receipt> {
    this.rememberChange(context);
    const entry = this.changeReceipts.get(subscriptionChangeKey(context))!;
    if (entry.receipt.status === "failed" || entry.receipt.status === "success") return entry.receipt;
    if (!this.changeResolver) return entry.receipt;
    try {
      const reference = await this.changeResolver(entry.context);
      if (reference && /^0x[0-9a-f]{64}$/i.test(reference)) entry.receipt = {
        ...entry.receipt, reference, success: true, status: "success", settledAmount: "0",
      };
    } catch { /* Preserve pending on read failure. Never adopt the offer's unrelated transaction. */ }
    return entry.receipt;
  }

  /** POST /refund — Seller-initiated refund (not a challenge flow). */
  async refund(req: RefundApiRequest): Promise<Receipt> {
    const receipt = await this.post<Receipt>(`${API_PREFIX}/refund`, req);
    assertReceipt(receipt, { offerId: req.refundOfferId, intent: "refund" });
    return receipt;
  }

  /** GET /offer — single offer status + polymorphic detail. */
  async getOffer(offerId: string): Promise<OfferResponse> {
    const view = await this.get<OfferResponse>(`${API_PREFIX}/offer?offerId=${encodeURIComponent(offerId)}`);
    assertOffer(view, { offerId });
    return view;
  }

  /** GET /offer/transactions — unified money-movement history for an offer. */
  async getOfferTransactions(
    offerId: string,
    type?: "charge" | "refund",
  ): Promise<OfferTransactionsResponse> {
    let path = `${API_PREFIX}/offer/transactions?offerId=${encodeURIComponent(offerId)}`;
    if (type) path += `&type=${type}`;
    const view = await this.get<OfferTransactionsResponse>(path);
    assertResponseBinding(view, { offerId });
    if (!Array.isArray(view.transactions)) throw new AppSdkError("invalid_params", "invalid Facilitator transaction history");
    return view;
  }

  /** POST /session/close — close a channel with final settlement + refund. */
  async sessionClose(req: SessionCloseApiRequest): Promise<Receipt> {
    const receipt = await this.post<Receipt>(`${API_PREFIX}/session/close`, req);
    assertReceipt(receipt, { offerId: req.offerId, intent: "session" });
    return receipt;
  }

  /** POST /subscription/charge — Seller-initiated per-period charge. */
  async subscriptionCharge(req: SubscriptionChargeApiRequest): Promise<SubscriptionChargeResponse> {
    const receipt = await this.post<SubscriptionChargeResponse>(`${API_PREFIX}/subscription/charge`, req);
    assertReceipt(receipt, { offerId: req.offerId, intent: "subscription" });
    if (receipt.period != null && (!Number.isSafeInteger(receipt.period) || receipt.period < 1)) {
      throw new AppSdkError("invalid_params", "invalid subscription charge period");
    }
    return receipt;
  }

  /** POST /subscription/cancel — cancel a subscription. */
  async subscriptionCancel(req: SubscriptionCancelApiRequest): Promise<SubscriptionCancelResponse> {
    if (this.cancellationResolver) this.cancellationContexts.set(req.offerId, {
      offerId: req.offerId, subId: req.cancelAuthorization.subId, action: req.cancelAuthorization.action,
      initiator: req.cancelAuthorization.initiator, nonce: req.cancelAuthorization.nonce,
      deadline: req.cancelAuthorization.deadline,
    });
    const result = await this.post<SubscriptionCancelResponse>(`${API_PREFIX}/subscription/cancel`, req);
    assertResponseBinding(result, { offerId: req.offerId });
    if (!result.reference?.trim() && result.status !== "failed") {
      const reference = await this.subscriptionCancellationReference(req.offerId);
      if (reference) return { ...result, reference };
    }
    return result;
  }

  /** Read-only recovery, including pending/transport-unknown; never replays cancel. */
  async subscriptionCancellationReference(offerId: string, subId?: string): Promise<string | undefined> {
    const known = this.cancellationContexts.get(offerId);
    if (known && subId && known.subId.toLowerCase() !== subId.toLowerCase()) return undefined;
    const context = known ??
      (subId ? { offerId, subId, action: 0 } : undefined);
    if (!this.cancellationResolver || !context) return undefined;
    try {
      const reference = await this.cancellationResolver(context);
      return reference && /^0x[0-9a-fA-F]{64}$/.test(reference) ? reference : undefined;
    } catch { return undefined; } // Accepted receipt/status must survive RPC failure.
  }

  /** POST /subscription/cancel-pending-change — revoke a pending downgrade. */
  async subscriptionCancelPendingChange(
    req: SubscriptionCancelPendingChangeApiRequest,
  ): Promise<SubscriptionCancelResponse> {
    const change: SubscriptionChangeContext = { action: "cancel-pending", offerId: req.offerId,
      subId: req.authorization.subId, newSubId: req.authorization.newSubId,
      nonce: req.authorization.nonce, deadline: req.authorization.deadline };
    this.rememberChange(change);
    const result = await this.post<SubscriptionCancelResponse>(
      `${API_PREFIX}/subscription/cancel-pending-change`,
      req,
    );
    assertResponseBinding(result, { offerId: req.offerId });
    const receipt = await this.acceptChange(change, { ...result, status: result.status as Receipt["status"] });
    return { ...receipt, offerId: req.offerId };
  }

  /**
   * GET /subscription/allowance-status — the Buyer's on-chain `PermitSingle`
   * nonce plus current allowance/reservation state. Required before signing
   * a subscription permit. Signing with a stale nonce fails.
   */
  async subscriptionAllowanceStatus(
    query: SubscriptionAllowanceStatusQuery,
  ): Promise<SubscriptionAllowanceStatusResponse> {
    const params = new URLSearchParams({
      buyer: query.buyer,
      token: query.token,
      chainId: String(query.chainId),
    });
    return this.get<SubscriptionAllowanceStatusResponse>(
      `${API_PREFIX}/subscription/allowance-status?${params.toString()}`,
    );
  }

  /**
   * GET /subscription/list — authoritative buyer-side subscription rows.
   * Required for APP-Access/store rehydration after a Seller restart.
   */
  async subscriptionList(query: SubscriptionListQuery): Promise<BuyerSubscriptionsResponse> {
    const limit = query.limit ?? 100;
    const offset = query.offset ?? 0;
    if (!Number.isSafeInteger(limit) || limit <= 0 || !Number.isSafeInteger(offset) || offset < 0) {
      throw new AppSdkError("invalid_params", "subscription list requires limit > 0 and offset >= 0");
    }
    const params = new URLSearchParams({
      buyer: query.buyer,
      limit: String(limit),
      offset: String(offset),
    });
    return this.get<BuyerSubscriptionsResponse>(`${API_PREFIX}/subscription/list?${params.toString()}`);
  }

  private emitError(info: SaApiErrorInfo): void {
    if (!this.onError) return;
    try {
      this.onError({
        ...info,
        ...(info.requestBody !== undefined
          ? { requestBody: this.includeSensitiveErrorBodies ? info.requestBody : "[REDACTED]" }
          : {}),
        ...(info.responseBody !== undefined
          ? { responseBody: this.includeSensitiveErrorBodies ? info.responseBody : "[REDACTED]" }
          : {}),
      });
    } catch {
      /* swallow */
    }
  }

  /**
   * Build OKX API auth headers.
   * Signature = `Base64(HMAC-SHA256(secretKey, timestamp + method + requestPath + body))`.
   */
  private async createHeaders(
    method: string,
    requestPath: string,
    body?: string,
  ): Promise<Record<string, string>> {
    const timestamp = new Date().toISOString();
    const prehash = timestamp + method + requestPath + (body ?? "");
    const enc = new TextEncoder();
    const key = await crypto.subtle.importKey(
      "raw",
      enc.encode(this.secretKey),
      { name: "HMAC", hash: "SHA-256" },
      false,
      ["sign"],
    );
    const sigBuf = await crypto.subtle.sign("HMAC", key, enc.encode(prehash));
    const sig = bytesToBase64(new Uint8Array(sigBuf));
    return {
      "OK-ACCESS-KEY": this.apiKey,
      "OK-ACCESS-SIGN": sig,
      "OK-ACCESS-TIMESTAMP": timestamp,
      "OK-ACCESS-PASSPHRASE": this.passphrase,
      "Content-Type": "application/json",
    };
  }

  private async post<T>(path: string, body: unknown): Promise<T> {
    const bodyStr = JSON.stringify(body);
    const res = await fetch(this.baseUrl + path, {
      method: "POST",
      headers: await this.createHeaders("POST", path, bodyStr),
      body: bodyStr,
      signal: AbortSignal.timeout(this.timeoutMs),
    });
    return this.handleResponse<T>("POST", path, res, bodyStr);
  }

  private async get<T>(path: string): Promise<T> {
    const res = await fetch(this.baseUrl + path, {
      method: "GET",
      headers: await this.createHeaders("GET", path),
      signal: AbortSignal.timeout(this.timeoutMs),
    });
    return this.handleResponse<T>("GET", path, res);
  }

  private async handleResponse<T>(
    method: "GET" | "POST",
    path: string,
    res: Response,
    requestBody?: string,
  ): Promise<T> {
    const text = await res.text();
    if (!res.ok) {
      this.emitError({ method, path, requestBody, httpStatus: res.status, responseBody: text });
      // 5xx transport errors are retriable; 4xx are not.
      const reason = res.status >= 500 ? "internal_error" : `http_${res.status}`;
      throw new AppSdkError(reason, `facilitator HTTP ${res.status}`);
    }
    let parsed: unknown;
    try {
      parsed = JSON.parse(text) as unknown;
    } catch {
      this.emitError({ method, path, requestBody, httpStatus: res.status, responseBody: text });
      throw new AppSdkError("internal_error", "invalid Facilitator JSON response");
    }
    if (isOkxEnvelope(parsed)) {
      if (parsed.code !== 0 && parsed.code !== "0") {
        const reason = envelopeErrorReason(parsed, parsed.errorMessage || parsed.error_message || parsed.msg);
        const code = parsed.code;
        const safeCode = typeof code === "number" || (typeof code === "string" &&
          (/^\d+$/.test(code) || knownReason(code) || code === "APP_PAY_INVALID_PARAMS"));
        this.emitError({ method, path, requestBody, httpStatus: res.status, responseBody: text,
          errorReason: reason, ...(safeCode ? { businessCode: code } : {}) });
        throw new AppSdkError(reason);
      }
      if (parsed.data == null) throw new AppSdkError("internal_error", "OKX API returned null data");
      return safePaymentResponse(parsed.data) as T;
    }
    return safePaymentResponse(parsed) as T;
  }
}

function isOkxEnvelope(value: unknown): value is {
  code: number | string;
  data?: unknown;
  msg?: string;
  errorMessage?: string;
  error_message?: string;
  errorReason?: string;
  error_reason?: string;
} {
  return typeof value === "object" && value !== null && "code" in value;
}

function envelopeErrorReason(
  envelope: { code: number | string; errorReason?: string; error_reason?: string },
  message: unknown,
): string {
  const reason = knownReason(envelope.errorReason || envelope.error_reason) ?? knownReason(envelope.code);
  if (reason) return reason;
  if (envelope.code === "APP_PAY_INVALID_PARAMS" ||
      (typeof message === "string" && message.startsWith("Invalid challenge.request:"))) {
    return "invalid_params";
  }
  // Do not guess the meaning of undocumented numeric business codes.
  return "internal_error";
}

/** Uint8Array → base64 via `btoa` (portable across runtimes). */
function bytesToBase64(bytes: Uint8Array): string {
  let binary = "";
  for (const b of bytes) binary += String.fromCharCode(b);
  return btoa(binary);
}
