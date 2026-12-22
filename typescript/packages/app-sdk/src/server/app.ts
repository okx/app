import { safePaymentResponse } from "../sa/paymentErrors.js";
import type { Receipt } from "../core/types.js";
import { encodeReceipt } from "../core/receipt.js";
import type { CredentialParts } from "../core/credential.js";
import { MemoryOfferStore, type OfferStore } from "./store.js";

/** App-level context handed to each registered method at bind time. */
export interface AppContext {
  /** Seller domain identifier placed in every challenge (e.g. "api.merchant.com"). */
  realm: string;
  secretKey?: string | Uint8Array;
  previousSecretKeys?: readonly (string | Uint8Array)[];
  store: OfferStore;
  pollPending: boolean;
  pollIntervalMs: number;
  pollMaxAttempts: number;
  hooks?: SellerHooks;
}

export interface SellerHooks {
  beforeVerify?(credential: CredentialParts): boolean | Promise<boolean>;
  beforeSettle?(credential: CredentialParts, offered: unknown): boolean | Promise<boolean>;
  afterSettle?(credential: CredentialParts, receipt: Receipt): void | Promise<void>;
  onSettleFailure?(credential: CredentialParts, receipt: Receipt): void | Promise<void>;
  onSettlementTimeout?(credential: CredentialParts, receipt: Receipt): void | Promise<void>;
}

/**
 * A payment handler returns a 402 challenge or a payment result. Use
 * `withReceipt` to attach the Payment-Receipt header to the Seller's response.
 */
export type PaymentResult =
  | { status: 402; challenge: Response }
  | { status: 200; receipt: Receipt; withReceipt: (res: Response) => Response };

/** A 402-driven request handler: `(request) => result`. */
export type PaymentHandler = (request: Request) => Promise<PaymentResult>;

/**
 * A payment method plugged into {@link App.create}. `bind` receives the app
 * context and returns the method's public accessor (e.g. charge returns
 * `(cfg) => handler`; refund returns `(input) => Promise<Receipt>`).
 */
export interface PaymentMethod<TIntent extends string, TAccessor> {
  readonly intent: TIntent;
  bind(ctx: AppContext): TAccessor;
}

export interface AppConfig<M extends readonly PaymentMethod<string, unknown>[]> {
  methods: M;
  realm: string;
  /** Binds challenge ids with HMAC. Explicit keys must be non-empty; required in production. */
  secretKey?: string | Uint8Array;
  /** Previous HMAC verification keys accepted during bounded key rotation. */
  previousSecretKeys?: readonly (string | Uint8Array)[];
  store?: OfferStore;
  /** Production mode requires an explicit durable store and challenge signing key. */
  mode?: "development" | "production";
  hooks?: SellerHooks;
  pollPending?: boolean;
  pollIntervalMs?: number;
  pollMaxAttempts?: number;
}

/** Map the registered methods to `{ [intent]: accessor }`. */
type Accessors<M extends readonly PaymentMethod<string, unknown>[]> = {
  [K in M[number] as K["intent"]]: ReturnType<K["bind"]>;
};

/**
 * Register the Seller's supported payment methods to get an accessor for each intent.
 *
 * ```ts
 * const app = App.create({ methods: [charge({ saClient }), refund({ saClient, signer })], realm });
 * const result = await app.charge(cfg)(request);   // 402-driven
 * const receipt = await app.refund(input);          // Seller-initiated
 * ```
 */
export const App = {
  create<const M extends readonly PaymentMethod<string, unknown>[]>(
    config: AppConfig<M>,
  ): Accessors<M> {
    if (config.mode === "production" && (!config.store || config.store instanceof MemoryOfferStore)) {
      throw new Error("App.create production mode requires an explicit durable OfferStore");
    }
    if (config.mode === "production" && config.secretKey === undefined) {
      throw new Error("App.create production mode requires secretKey for challenge binding");
    }
    if (config.secretKey !== undefined) requireChallengeKey(config.secretKey, "secretKey");
    if (config.previousSecretKeys !== undefined) {
      if (!Array.isArray(config.previousSecretKeys)) {
        throw new Error("App.create previousSecretKeys must be an array");
      }
      for (const key of config.previousSecretKeys) requireChallengeKey(key, "previousSecretKeys entry");
    }
    if ((config.previousSecretKeys?.length ?? 0) > 0 && config.secretKey === undefined) {
      throw new Error("App.create previousSecretKeys requires an active secretKey");
    }
    const ctx: AppContext = {
      realm: config.realm,
      store: config.store ?? new MemoryOfferStore(),
      pollPending: config.pollPending ?? false,
      pollIntervalMs: config.pollIntervalMs ?? 1_000,
      pollMaxAttempts: config.pollMaxAttempts ?? 5,
    };
    if (config.secretKey !== undefined) ctx.secretKey = config.secretKey;
    if (config.previousSecretKeys !== undefined) ctx.previousSecretKeys = config.previousSecretKeys;
    if (config.hooks !== undefined) ctx.hooks = config.hooks;
    const app: Record<string, unknown> = {};
    for (const m of config.methods) app[m.intent] = m.bind(ctx);
    return app as Accessors<M>;
  },
};

function requireChallengeKey(value: unknown, field: string): asserts value is string | Uint8Array {
  if (typeof value === "string" ? value.trim().length === 0
    : !(value instanceof Uint8Array) || value.byteLength === 0) {
    throw new Error(`App.create ${field} must be a non-empty string or Uint8Array`);
  }
}

/** Clone a Response with the `Payment-Receipt` header added. */
export function attachReceipt(res: Response, receipt: Receipt): Response {
  const headers = new Headers(res.headers);
  headers.set("Payment-Receipt", encodeReceipt(safePaymentResponse(receipt)));
  return new Response(res.body, { status: res.status, statusText: res.statusText, headers });
}
