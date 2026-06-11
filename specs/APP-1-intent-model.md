# App Payment Protocol — Intent Model (APP/1)

> Version: 1.0.0-draft
> Date: 2026-05-12
> Status: Design Proposal
> Author: AI Payment Research Group

---
## Table of Contents

1. Design Philosophy & Motivation
2. Protocol Architecture
3. Core Data Structures
   - 3.0 Base Type Definitions
   - 3.1 PaymentOffer
   - 3.2 PaymentIntent — Five Intents
   - 3.3 SigningHint
   - 3.4 PaymentMandate + PaymentCredential
   - 3.5 PaymentReceipt
4. AccessProof — Proof of Access
5. Refund Protocol
   - 5.1 RefundCredential — Refund Credential Types
   - 5.2 PaymentRefund — Seller-Initiated Refund
   - 5.3 RefundReceipt — Refund Receipt
   - 5.4 Cross-Intent Refund Matrix
   - 5.5 Refund Design Constraints
6. Scenario Walkthroughs
   - 6.1 ExactIntent — Exact Payment Scenario
   - 6.2 MeteredIntent — Metered Payment Scenario
   - 6.3 ChannelIntent — Channel Payment Scenario
   - 6.4 EscrowIntent — Escrow Payment Scenario
   - 6.5 SubscriptionIntent — Subscription Payment Scenario
   - 6.6 Subscription Charge-by-Seller Flow
   - 6.7 Refund Flow Examples
7. Facilitator Unified API
8. Comparison with x402 / MPP
9. Security Model
10. Strengths & Limitations
11. Appendix

---
## 1. Design Philosophy & Motivation

### 1.1 Why an Intent Model?

In the Agent-to-Agent (A2A) economy, a payment is no longer just "transferring some money". An AI agent may need to:

- Call an API on a per-request basis and pay instantly (exact payment)
- Call an API whose per-request price is unknown upfront and pay by actual usage (metered payment)
- Open a state channel for high-frequency micropayments (channel payment)
- Delegate a task and release funds only after the deliverable passes evaluation (escrow payment)
- Subscribe to a recurring service (subscription payment)

Traditional protocols (such as x402 V1) compress all of these scenarios into a single flat
`PaymentPayload`, resulting in ambiguous field semantics, missing type safety, and validation
logic scattered everywhere. The core thesis of the **Intent Model** is:

> **Promote the "business intent" to a first-class protocol object.**

Each intent is a tagged union with its own independent and complete field set. This means:

1. **Compile-time type safety** — Languages such as TypeScript / Rust / Go can catch illegal field combinations at compile time.
2. **Self-describing** — The protocol message itself tells you "what kind of business this is", with no need to consult documentation to guess field meanings.
3. **Independent evolution** — Adding a new intent type never pollutes the field space of existing intents.
4. **Legal/financial mapping** — Each intent maps to a well-defined class of commercial contract, simplifying compliance audits.

### 1.2 Relationship to x402 V2 and MPP

This protocol adopts the following designs from x402 V2 and MPP (Micropayments Protocol):

| Source            | Designs retained                                                          | Improvements                                                              |
|-------------------|---------------------------------------------------------------------------|---------------------------------------------------------------------------|
| x402 V2           | HTTP 402 trigger flow, EIP-3009 / Permit2 credential scheme, Facilitator role | Refactors the flat payload into a tagged-union intent; adds refund primitives |
| MPP               | Metered payment concept, state-channel micropayment approach               | Unifies meter semantics into MeteredIntent; adds a ceiling cap             |
| General improvements | —                                                                       | Adds EscrowIntent / SubscriptionIntent; transport-agnostic design          |

### 1.3 Target Scenarios

1. **HTTP service monetization** — A Web API returns 402 with an attached PaymentOffer, and the client completes payment automatically.
2. **Agent-to-Agent payments** — AI agents exchange PaymentOffer / Mandate via MCP tool calls or IM messages.
3. **Usage-based billing** — LLM token billing, image generation, and other scenarios where the per-call price is not known upfront.
4. **Task delegation with escrow** — Agent A delegates a job to Agent B; funds are released in full once the deliverable passes evaluation.
5. **Recurring subscriptions** — SaaS services, data-feed subscriptions, and other periodic-charge scenarios.

---
## 2. Protocol Architecture

### 2.1 Data Flow Overview

```
                      PaymentOffer
  ┌──────────┐  ──────────────────────>  ┌──────────┐
  │          │                           │          │
  │  Seller  │                           │  Buyer   │
  │ (payee)  │  <──────────────────────  │ (payer)  │
  └────┬─────┘      PaymentReceipt       └────┬─────┘
       │                                      │
       │                                      │
       │    PaymentMandate + PaymentOffer     │
       │  <────────────────────────────────   │
       │  (Buyer returns Offer + Mandate)     │
       │                                      │
       │  ── forward (Offer + Mandate) ──>    │
       │                                      │
  ┌────▼─────────────────────────────────┐    │
  │            Facilitator               │    │
  │        (facilitator / relay)         │    │
  │                                      │ ◄──┘
  │  1. Verify offerHash match           │  PaymentMandate
  │  2. Submit on-chain tx / channel op  │
  │  3. Return PaymentReceipt            │
  └──────────────────────────────────────┘
```

**Stateless Seller design**: The Seller generates the Offer upon receiving the initial request and returns 402. The Seller does not cache the Offer.
When the Buyer returns the Mandate + Offer, the Seller simply forwards both to the Facilitator without looking up any local state.

### 2.2 Complete Message Flow (Including the Refund Path)

```
  Buyer                    Seller                  Facilitator              Contract
    │                        │                         │                       │
    │── GET /resource ──────►│                         │                       │
    │                        │                         │                       │
    │◄── 402 + PaymentOffer ─│                         │                       │
    │    (Seller creates     │                         │                       │
    │     Offer)             │                         │                       │
    │                        │                         │                       │
    │  [Buyer signs Mandate] │                         │                       │
    │                        │                         │                       │
    │── Offer + Mandate ────►│                         │                       │
    │  (Buyer returns the    │                         │                       │
    │   original Offer +     │                         │                       │
    │   signed Mandate)      │                         │                       │
    │                        │── forward ─────────────►│                       │
    │                        │  (Offer + Mandate)      │                       │
    │                        │                         │── verify offerHash    │
    │                        │                         │── submit tx ─────────►│
    │                        │                         │◄── confirmed ─────────│
    │                        │◄── PaymentReceipt ──────│                       │
    │◄── 200 + data ────────│  + accessToken           │                       │
    │    + Receipt           │                         │                       │
    │                        │                         │                       │
    │      ... normal access period (X-APP-Access) ... │                       │
    │                        │                         │                       │
    │                        │── PaymentRefund ───────►│  (Seller initiates    │
    │                        │                         │   refund)             │
    │                        │                         │── execute refund ────►│
    │                        │                         │◄── confirmed ─────────│
    │                        │◄── RefundReceipt ──────│                       │
    │◄── RefundReceipt ─────│                         │                       │
    │                        │                         │                       │
```

**Key path notes**:

1. **Buyer → Seller → Facilitator**: The Buyer never talks to the Facilitator directly. The Buyer sends the Offer + Mandate to the Seller, and the Seller forwards them to the Facilitator.
2. **Stateless Seller**: The Seller does not cache the Offer; the Buyer attaches the original Offer when returning the Mandate.
3. **offerHash binding**: The Facilitator verifies `keccak256(canonical(offer)) == mandate.offerRef.offerHash`, ensuring the Offer has not been tampered with.

### 2.3 Role Definitions

| Role        | Name        | Responsibilities                                                                                  |
|-------------|-------------|----------------------------------------------------------------------------------------------------|
| Payer       | Buyer       | Holds the funds, signs credentials, issues the Mandate                                               |
| Payee       | Seller      | Provides the service/resource, generates the PaymentOffer, verifies the AccessProof, may initiate refunds |
| Facilitator | Facilitator | Relays/executes payment operations: submits on-chain transactions, manages channel state, caches credentials, generates Receipts |

**Facilitator optionality**: For simple EIP-3009 direct-transfer scenarios, the Buyer can submit the
on-chain transaction itself, in which case the Buyer plays the Facilitator role. However, for
Permit2-batch, channel payments, and escrow payments, an independent Facilitator is required.

### 2.4 Transport-Agnostic Design

The protocol messages (PaymentOffer / PaymentMandate / PaymentReceipt / AccessProof / PaymentRefund / RefundReceipt)
are pure JSON objects and are not bound to any particular transport layer.

| Transport               | Offer delivery                  | Mandate delivery                          | Receipt delivery               |
|-------------------------|--------------------------------|--------------------------------------------|-------------------------------|
| HTTP 402 flow           | Response body / `X-APP-Offer` header | `X-APP-Mandate` + `X-APP-Offer` request headers | `X-APP-Receipt` response header |
| IM message (Lark/Feishu)| JSON message card               | JSON message card                          | JSON message card             |
| MCP Tool Call           | Tool return value               | Tool argument                              | Tool return value             |
| WebSocket               | JSON frame                      | JSON frame                                 | JSON frame                    |

**HTTP header notes**:

| Header              | Direction       | Description                                                              |
|---------------------|----------------|---------------------------------------------------------------------------|
| `X-APP-Offer`       | Buyer → Seller | The Buyer returns the Seller's original Offer (base64). The Seller does not cache the Offer; it takes the Offer from the Buyer's return and forwards it to the Facilitator. The Facilitator verifies `keccak256(canonical(offer)) == mandate.offerRef.offerHash`. |
| `X-APP-Mandate`     | Buyer → Seller | The payment authorization signed by the Buyer (base64)                     |
| `X-APP-Receipt`     | Seller → Buyer | The payment receipt generated by the Facilitator (base64)                  |
| `X-APP-Access`      | Buyer → Seller | The access token issued after a successful payment, used for subsequent resource requests |

---
## 3. Core Data Structures

### 3.0 Base Type Definitions

The following base types are used throughout the protocol:

```typescript
/**
 * Chain reference — follows the CAIP-2 format
 * Examples: "eip155:1" (Ethereum mainnet), "eip155:137" (Polygon), "eip155:42161" (Arbitrum)
 */
type ChainRef = string;

/**
 * Asset reference — contract address (0x...)
 * The chain is already determined by the top-level network: ChainRef, so it is not repeated here
 * Native assets use a conventional address (e.g. 0xEEEE...)
 */
type AssetRef = string;

/**
 * Party reference — on-chain address (0x...)
 * The chain is already determined by the top-level network: ChainRef, so it is not repeated here
 */
type PartyRef = string;

/**
 * Facilitator reference — contains the endpoint and an optional public key
 */
interface FacilitatorRef {
  /** The Facilitator's on-chain address */
  address: PartyRef;
  /** The Facilitator's API endpoint */
  endpoint: string;
  /** The Facilitator's public key (used to encrypt the Mandate), hex-encoded */
  publicKey?: string;
  /** List of credential kinds supported by the Facilitator */
  supportedCredentials?: CredentialKind[];
}

/**
 * Resource description — identifies the payment-protected resource
 */
interface ResourceDesc {
  /** Resource URL */
  url: string;
  /** HTTP method for the resource (only meaningful for HTTP transport) */
  method?: string;
  /** Human-readable description of the resource */
  description?: string;
  /** MIME type of the resource */
  contentType?: string;
}

/**
 * Credential kind enumeration
 */
type CredentialKind =
  | 'eip3009'
  | 'permit2'
  | 'permit2-batch'
  | 'channel-voucher'
  | 'siwx';

/**
 * ISO 8601 timestamp string
 */
type Timestamp = string;

/**
 * Amount represented as a decimal string (avoids floating-point precision issues)
 * Example: "1000000" represents 1 USDC (6 decimals)
 */
type Amount = string;

/**
 * Hex-encoded byte string, with 0x prefix
 */
type HexString = string;

/**
 * UUID v4 string
 */
type UUID = string;

/**
 * EIP-712 domain definition
 */
interface EIP712Domain {
  name: string;
  version: string;
  chainId: number;
  verifyingContract: string;
  salt?: HexString;
}
```

### 3.1 PaymentOffer (Seller → Buyer)

PaymentOffer is the opening message of the protocol, generated by the Seller and sent to the Buyer.
It fully describes "what needs to be paid, to whom, and by what means".

```typescript
interface PaymentOffer {
  /** Protocol identifier and version */
  protocol: 'app/1';

  /** Unique identifier of this Offer (UUID v4) */
  offerId: UUID;

  /** Target chain (CAIP-2) */
  network: ChainRef;

  /** Payment asset */
  asset: AssetRef;

  /** Payee address */
  payee: PartyRef;

  /** Payment intent — a tagged union describing the concrete business semantics */
  intent: PaymentIntent;

  /**
   * Offer mode:
   * - 'instant': one-time quote, invalidated once paid
   * - 'persistent': persistent quote, may be used multiple times (e.g. an API pricing page)
   */
  mode: 'instant' | 'persistent';

  /** Access control spec — how to obtain resource access after a successful payment */
  access?: AccessSpec;

  /** Recommended/designated Facilitator */
  facilitator?: FacilitatorRef;

  /** Expiry time of the Offer (ISO 8601); it should not be accepted after expiry */
  validBefore: Timestamp;

  /** Description of the protected resource */
  resource?: ResourceDesc;

  /** Signing hint — tells the Buyer which credential signing scheme to use */
  signingHint: SigningHint;
}
```

#### AccessSpec Definition

```typescript
interface AccessSpec {
  /** Kind of access proof */
  kind: 'subscription-token' | 'channel-token' | 'siwx-session';

  /**
   * Access validity period (seconds)
   * Only meaningful for siwx-session
   */
  ttlSec?: number;

  /**
   * Access scope description
   */
  scope?: string[];

  /**
   * Whether renewal is supported
   */
  renewable?: boolean;
}
```

### 3.2 PaymentIntent — Five Intents (Tagged Union)

PaymentIntent is the protocol's core innovation: it encodes the different payment business semantics
as a tagged union. Each intent has its own independent, complete field set, with no cross-intent
field pollution.

```typescript
type PaymentIntent =
  | ExactIntent
  | MeteredIntent
  | ChannelIntent
  | EscrowIntent
  | SubscriptionIntent;
```

#### 3.2.1 ExactIntent — Exact Payment

The simplest intent: pay an exact amount. Suitable for single API calls, file downloads, one-off services, and similar scenarios.

```typescript
interface ExactIntent {
  /** Intent tag */
  kind: 'exact';

  /** Exact payment amount (decimal string in atomic units) */
  amount: Amount;

  /** Payment memo/description (human-readable) */
  memo?: string;
}
```

#### 3.2.2 MeteredIntent — Metered Payment

A usage-based billing intent. Suitable for LLM token billing, per-API-call billing, data-transfer billing, and similar scenarios.
A MeteredIntent describes a **single HTTP request** whose price is unknown before the request.
The Buyer authorizes a cap (ceiling), the Seller reports the actual usage (actualAmount) after execution,
and the Facilitator charges min(actualAmount, ceiling).

Flow: single request → Seller executes → Seller reports actualAmount → Facilitator charges min(actual, ceiling) → done.

```typescript
interface MeteredIntent {
  /** Intent tag */
  kind: 'metered';

  /** Maximum charge cap for a single call (atomic units) */
  ceiling: Amount;

  /** Metering information */
  meter: MeterDef;

  /** Payment memo */
  memo?: string;
}

interface MeterDef {
  /** Metering unit name, e.g. "token", "request", "byte", "second" */
  unit: string;

  /** Price per unit (decimal string in atomic units) */
  unitPrice: Amount;

  /** Metering precision — the smallest metering granularity, default 1 */
  precision?: number;

  /** Human-readable description of the metering unit */
  description?: string;
}
```

#### 3.2.3 ChannelIntent — Channel Payment

A state-channel-based intent for high-frequency micropayments. Suitable for real-time data streams, in-game transactions, continuous compute-resource consumption, and similar scenarios.
The Buyer locks a deposit on-chain, then progressively releases it through off-chain signed vouchers.

```typescript
interface ChannelIntent {
  /** Intent tag */
  kind: 'channel';

  /** State-channel contract address */
  contract: PartyRef;

  /** Initial deposit amount */
  deposit: Amount;

  /** Minimum increment per voucher — prevents excessively frequent tiny increments */
  minVoucherDelta: Amount;

  /** Optional meter — associates voucher increments with usage units */
  meter?: MeterDef;

  /** Channel lifetime (seconds) — the channel automatically enters the closing flow upon expiry */
  lifetime: number;

  /** Channel dispute period (seconds) — the on-chain challenge window during closing */
  disputePeriod?: number;

  /** Whether unilateral deposit top-ups are allowed */
  topUpAllowed?: boolean;

  /** Payment memo */
  memo?: string;
}
```

#### 3.2.4 EscrowIntent — Escrow Payment

A fund-escrow intent, suitable for task delegation, dispute arbitration, and similar scenarios.
The Buyer locks the full amount into an escrow contract; after the Seller delivers, an evaluator decides pass/fail:
on pass the full amount is released to the Seller, on fail the full amount is returned to the Buyer.

```typescript
interface EscrowIntent {
  /** Intent tag */
  kind: 'escrow';

  /** Total escrowed amount */
  amount: Amount;

  /** Escrow contract address */
  contract: PartyRef;

  /** Evaluator/arbitrator address — authorized to rule the delivery as passed or failed */
  evaluator: PartyRef;

  /** Timeline constraints */
  timeline: {
    /** Overall deadline (Unix timestamp) — if not completed by this time, funds are automatically returned to the Buyer */
    deadline: number;

    /** Dispute window (seconds) — after the Seller declares completion, the Buyer may raise a dispute within this window */
    disputeWindowSec: number;
  };

  /** External reference identifier (e.g. task ID, contract number) */
  externalRef?: string;

  /** Callback hook — used to notify escrow state changes */
  hook?: {
    /** Callback URL */
    url: string;

    /** Authentication header attached to callbacks */
    authHeader?: string;

    /** Event types of interest */
    events: ('escrow-completed' | 'escrow-disputed' | 'escrow-released' | 'escrow-refunded')[];
  };

  /** Escrow salt — used for deterministic escrow contract address generation (CREATE2) */
  salt?: HexString;

  /** Payment memo */
  memo?: string;
}
```

#### 3.2.5 SubscriptionIntent — Subscription Payment

A recurring-charge intent, suitable for SaaS subscriptions, data-feed subscriptions, API-quota subscriptions, and similar scenarios.
Supports an upfront initial charge (initialCharge) and a refund policy (refundPolicy).

```typescript
interface SubscriptionIntent {
  /** Intent tag */
  kind: 'subscription';

  /** Payment amount per period */
  amountPerPeriod: Amount;

  /**
   * Amount mode:
   * - 'fixed': fixed amount per period
   * - 'max': amountPerPeriod is the per-period cap; the actual amount is decided by the Seller
   */
  amountMode: 'fixed' | 'max';

  /** Subscription period length (seconds), e.g. 2592000 = 30 days */
  periodSec: number;

  /** Maximum number of periods — the subscription terminates automatically when reached; 0 means unlimited */
  maxPeriods: number;

  /** Subscription start time (ISO 8601) */
  startAt: Timestamp;

  /** Subscription contract address — the on-chain contract managing the subscription state */
  contract: PartyRef;

  /** Optional metered component — allows usage fees on top of the fixed subscription fee */
  metered?: {
    /** Meter definition */
    meter: MeterDef;

    /** Metering cap amount (per period) */
    ceilingPerPeriod: Amount;
  };

  /** Subscription plan metadata — human-readable plan information */
  plan?: SubscriptionPlan;

  /**
   * Initial charge configuration — supports charging multiple periods upfront in one payment
   * Suitable for scenarios such as "annual-payment discounts"
   */
  initialCharge?: InitialCharge;

  /**
   * Refund policy:
   * - 'no_prorate': pro-rated refunds are not supported; after cancellation the service continues until the end of the current period
   * - 'pro_rated': pro-rated refunds are supported; after cancellation the refund is based on the remaining days
   */
  refundPolicy: 'no_prorate' | 'pro_rated';

  /** Payment memo */
  memo?: string;
}

interface InitialCharge {
  /** Number of prepaid periods */
  periodCount: number;

  /** Total prepaid amount (may include a discount, so it does not necessarily equal amountPerPeriod * periodCount) */
  totalAmount: Amount;

  /** Whether this prepayment covers the first N periods (always true) */
  coversFirstPeriods: true;
}

interface SubscriptionPlan {
  /** Plan ID */
  planId: string;

  /** Plan name */
  name: string;

  /** Plan description */
  description?: string;

  /** Plan tier (used for upgrade/downgrade decisions) */
  tier?: number;

  /** Feature list */
  features?: string[];
}
```

### 3.3 SigningHint

SigningHint tells the Buyer which credential mechanism to use to sign the payment authorization.
Different credential kinds map to different on-chain settlement mechanisms (ERC-20 / Permit2, etc.).

```typescript
interface SigningHint {
  /** Recommended credential kinds (in priority order) */
  credentialTypes: CredentialKind[];

  /** EIP-712 signing domain definition — used for eip3009 and permit2-style credentials */
  eip712Domain?: EIP712Domain;

  /** EIP-712 domain of the channel contract — used for channel-voucher credentials */
  channelDomain?: EIP712Domain;

  /** SIWX configuration — used for siwx credentials */
  siwxConfig?: SiwxConfig;

  /** Permit2 contract address (if credentialTypes contains permit2 / permit2-batch) */
  permit2Address?: PartyRef;
}

interface SiwxConfig {
  /** SIWX domain */
  domain: string;

  /** SIWX version */
  version: string;

  /** Chain ID */
  chainId: string;

  /** Declared URI */
  uri: string;

  /** Nonce retrieval endpoint */
  nonceEndpoint?: string;
}
```

**Multi-credential declaration example**:

A Seller may declare support for multiple on-chain credential kinds at once; the Buyer chooses one:

```json
{
  "credentialTypes": ["eip3009", "permit2"],
  "eip712Domain": { "name": "A2APay", "version": "1", "chainId": 196, ... }
}
```

### 3.4 PaymentMandate (Buyer → Facilitator)

PaymentMandate is the Buyer's response to a PaymentOffer. It contains the payment credential signed by the Buyer.
A Mandate says: "I agree to pay according to this Offer; here is my signed authorization."

**Important: the Buyer Offer-return mechanism**

When sending the Mandate, the Buyer **MUST** also return the original PaymentOffer (via the `X-APP-Offer` header or the message body).
This allows the Seller to remain stateless without caching Offers:

1. The Seller generates the Offer → returns 402 to the Buyer → **does not cache the Offer**
2. The Buyer receives the Offer → signs the Mandate → sends the Offer + Mandate back to the Seller together
3. The Seller receives the (Offer, Mandate) pair → forwards it directly to the Facilitator
4. The Facilitator verifies `keccak256(canonical(offer)) == mandate.offerRef.offerHash`
5. The offerHash binding ensures the Buyer cannot tamper with the Offer contents

```typescript
interface PaymentMandate {
  /** Protocol identifier */
  protocol: 'app/1';

  /** Reference to the corresponding Offer — offerId is the sole business correlation key */
  offerRef: OfferRef;

  /** Payer address */
  payer: PartyRef;

  /** Payment credential — a tagged union containing the on-chain signed authorization */
  credential: PaymentCredential;

  /** Mandate signing time (ISO 8601) */
  signedAt: Timestamp;
}

interface OfferRef {
  /** The corresponding Offer ID */
  offerId: UUID;

  /** Hash of the Offer contents (keccak256), used to prevent Offer tampering */
  offerHash: HexString;
}
```

#### PaymentCredential — Five Credential Kinds

```typescript
type PaymentCredential =
  | EIP3009Cred
  | Permit2Cred
  | Permit2BatchCred
  | ChannelVoucherCred
  | SiwxCred;
```

##### EIP3009Cred — Credential Based on EIP-3009 (transferWithAuthorization)

Suitable for ExactIntent: a one-time exact transfer.

```typescript
interface EIP3009Cred {
  /** Credential tag */
  kind: 'eip3009';

  /** Transfer sender (equals the payer's on-chain address) */
  from: HexString;

  /** Transfer recipient (equals the payee's on-chain address) */
  to: HexString;

  /** Transfer amount (uint256) */
  value: Amount;

  /** Authorization start time (unix timestamp) */
  validAfter: number;

  /** Authorization expiry time (unix timestamp) */
  validBefore: number;

  /** Anti-replay nonce (bytes32) */
  nonce: HexString;

  /** EIP-712 signature v */
  v: number;

  /** EIP-712 signature r */
  r: HexString;

  /** EIP-712 signature s */
  s: HexString;
}
```

##### Permit2Cred — Credential Based on Uniswap Permit2 (PermitTransferFrom)

Suitable for ExactIntent and MeteredIntent; supports flexible authorization allowances.

```typescript
interface Permit2Cred {
  /** Credential tag */
  kind: 'permit2';

  /** Permit2 contract address */
  permit2Address: HexString;

  /** PermitTransferFrom structure */
  permitted: {
    /** Token contract address */
    token: HexString;

    /** Authorized amount (uint256) — for metered intents, equals the ceiling */
    amount: Amount;
  };

  /** spender address (usually the Facilitator) */
  spender: HexString;

  /** nonce (uint256) */
  nonce: Amount;

  /** Expiry time (unix timestamp) */
  deadline: number;

  /** EIP-712 signature */
  signature: HexString;
}
```

##### Permit2BatchCred — Credential Based on Permit2 Batch Authorization

Suitable for SubscriptionIntent; allows one signature to authorize charges across multiple periods.
Key design: termsBinding binds the hash of the subscription terms into the signature, preventing terms tampering.

```typescript
interface Permit2BatchCred {
  /** Credential tag */
  kind: 'permit2-batch';

  /** Permit2 contract address */
  permit2Address: HexString;

  /** Batch authorization list */
  permitted: {
    token: HexString;
    amount: Amount;
  }[];

  /** spender address */
  spender: HexString;

  /** nonce (uint256) */
  nonce: Amount;

  /** Expiry time (unix timestamp) */
  deadline: number;

  /**
   * Subscription terms binding — encodes the hash of the business terms into the Permit2 witness
   * Prevents the Facilitator from reusing this signature under different terms
   */
  termsBinding: SubscriptionTermsBinding;

  /** EIP-712 signature (including witness) */
  signature: HexString;
}

interface SubscriptionTermsBinding {
  /** Hash of the subscription terms (keccak256 of SubscriptionIntent canonical JSON) */
  termsHash: HexString;

  /** Bound Offer ID */
  offerId: UUID;

  /** Maximum number of authorized periods */
  maxPeriods: number;

  /** Maximum amount per period */
  maxAmountPerPeriod: Amount;

  /** Subscription start time (unix timestamp) */
  startTimestamp: number;

  /** Period length (seconds) */
  periodSec: number;
}
```

##### ChannelVoucherCred — State-Channel Credential

Suitable for ChannelIntent; contains the cumulative payment voucher within the channel.

```typescript
interface ChannelVoucherCred {
  /** Credential tag */
  kind: 'channel-voucher';

  /** Channel ID (generated by the contract) */
  channelId: HexString;

  /** Cumulative payment amount — increases with every update */
  cumulativeAmount: Amount;

  /** Voucher sequence number — monotonically increasing, used for anti-replay and to determine the latest state */
  seq: number;

  /** EIP-712 signature */
  signature: HexString;
}
```

##### SiwxCred — Sign-In with X Credential

Suitable for identity-verification scenarios that involve no on-chain transfer, such as unlocking free quotas or allowlist verification.
May be combined with other credentials.

```typescript
interface SiwxCred {
  /** Credential tag */
  kind: 'siwx';

  /** Raw SIWX message */
  message: string;

  /** Signature */
  signature: HexString;

  /** Signer address */
  signer: HexString;

  /** nonce */
  nonce: string;

  /** Signing time (ISO 8601) */
  issuedAt: Timestamp;

  /** Expiry time (ISO 8601) */
  expiresAt: Timestamp;
}
```

### 3.5 PaymentReceipt

PaymentReceipt is generated by the Facilitator and confirms the result of the payment operation.

```typescript
interface PaymentReceipt {
  /** Protocol identifier */
  protocol: 'app/1';

  /** Associated Offer ID — offerId is the sole business correlation key (replaces receiptId/mandateRef) */
  offerId: UUID;

  /**
   * Payment status:
   * - 'success': payment succeeded
   * - 'pending': transaction submitted but not yet confirmed
   * - 'failed': payment failed
   */
  status: 'success' | 'pending' | 'failed';

  /** Actual settled amount */
  settledAmount?: Amount;

  /** On-chain transaction info (set for on-chain payments) */
  onchain?: OnchainInfo;

  /** Access token — the resource access credential returned after a successful payment */
  accessToken?: AccessTokenInfo;

  /** Failure info (when status is failed) */
  failure?: FailureInfo;

  /** Refund index — lists all refund records associated with this Receipt */
  refunds?: RefundIndex[];

  /** The Facilitator's signature over this Receipt */
  signature: HexString;

  /** Receipt issuing time (ISO 8601) */
  issuedAt: Timestamp;
}

interface AccessTokenInfo {
  /** Access token ID — the Buyer uses this ID to construct the AccessProof */
  id: string;
  /** Token kind */
  kind: 'subscription-id' | 'channel-id' | 'session-id';
  /** Expiry time */
  expiresAt?: Timestamp;
}

interface OnchainInfo {
  /** On-chain transaction hash */
  txHash: HexString;
  /** Block number */
  blockNumber: number;
  /** Number of confirmations */
  confirmations: number;
}

interface FailureInfo {
  /** Error code */
  code: string;
  /** Human-readable error description */
  message: string;
}

interface RefundIndex {
  /** Refund ID */
  refundId: string;
  /** Refund amount */
  amount: Amount;
  /** Refund time */
  refundedAt: Timestamp;
}
```

#### Design Highlights

- `termsBinding` is a key security feature: the hash of the subscription terms is encoded into the
  Permit2 signature, so the Facilitator cannot use the same signature to charge under different terms.
- `initialCharge` supports annual prepayment; `coversFirstPeriods: true` makes it explicit that the prepayment covers the first 12 periods.
- `refundPolicy: 'pro_rated'` allows a user to cancel mid-term and receive a pro-rated refund.
- `amountMode: 'fixed'` means the per-period amount is fixed; if set to `'max'`, the Seller may price flexibly within the cap.

---

## 4. AccessProof — Proof of Access

After a successful payment, the Buyer must prove to the Seller that it has paid before accessing the protected resource.
AccessProof is the access credential constructed by the Buyer, attached to every resource request via the `X-APP-Access` header.

**Key design: Buyer constructs, Seller verifies**

- The Facilitator returns an `accessToken` (containing id and kind) in the PaymentReceipt
- The Buyer constructs the AccessProof using `accessToken.id` + a wallet signature
- The Seller verifies the AccessProof's validity and decides whether to grant access

### 4.1 AccessProof Interface Definition

```typescript
interface AccessProof {
  kind: 'subscription-id' | 'channel-id' | 'siwx';
  offerId: string;
  proof: SubscriptionProof | ChannelProof | SiwxProof;
}

interface SubscriptionProof {
  kind: 'subscription-id';
  subId: string;
  payer: string;
  timestamp: number;
  signature: string;
}

interface ChannelProof {
  kind: 'channel-id';
  channelId: string;
  seq: number;
  cumulativeAmount: string;
  signature: string;
}

interface SiwxProof {
  kind: 'siwx';
  message: string;
  signature: string;
}
```

### 4.2 Comparison of the Three AccessProof Kinds

| kind | Buyer construction | Seller verification | Applicable Intent |
|---|---|---|---|
| `subscription-id` | `subId` + wallet signature | Check on-chain subscription state | subscription |
| `channel-id` | voucher + signature | Verify signature + compare seq | channel |
| `siwx` | CAIP-122 message + signature | Verify signature + local `hasPaid()` lookup | exact, metered, escrow |

### 4.3 Construction and Verification Flow

```
  Buyer                          Seller                    On-chain Contract
    │                              │                          │
    │  [receives                   │                          │
    │   Receipt.accessToken]       │                          │
    │  [constructs AccessProof]    │                          │
    │                              │                          │
    │── GET /resource ────────────►│                          │
    │   X-APP-Access: base64(      │                          │
    │     AccessProof JSON)        │                          │
    │                              │── verify proof ─────────►│  (subscription-id: on-chain lookup)
    │                              │◄── valid ────────────────│
    │◄── 200 + data ──────────────│                          │
    │                              │                          │
```

### 4.4 Details per Kind

#### subscription-id

The Buyer holds an on-chain subscription ID (returned by the Facilitator in `Receipt.accessToken.id`).
On every request, the Buyer signs `subId + timestamp` with its wallet, and the Seller verifies against the on-chain subscription contract:
1. The subscription corresponding to `subId` is still active
2. The signer (`payer`) is the payer of that subscription
3. The current time is within the subscription's validity period

#### channel-id

The Buyer attaches the latest channel voucher to every request as proof of access.
The Seller verifies:
1. The channel corresponding to `channelId` is still open
2. The voucher signature is valid (EIP-712)
3. `seq` ≥ the last seen seq (anti-replay)
4. `cumulativeAmount` covers the fee of the current request

#### siwx (Sign-In with X)

Suitable for one-time payment scenarios such as exact / metered / escrow.
The Buyer constructs the proof from a CAIP-122-format message + a wallet signature.
The Seller verifies:
1. The signature is valid
2. The signer's address returns true from the local `hasPaid(address, offerId)` lookup
3. The nonce in the message has not been used before
4. The message has not expired

### 4.5 Header Format

```
X-APP-Access: base64url(JSON.stringify(accessProof))
```

Example:

```json
{
  "kind": "siwx",
  "offerId": "f7e6d5c4-b3a2-4190-8876-543210abcdef",
  "proof": {
    "kind": "siwx",
    "message": "pay.example.com wants you to sign in...\nNonce: abc123",
    "signature": "0x1234..."
  }
}
```

---

## 5. Refund Protocol

This section defines the refund primitives of APP/1. Refunds are a protocol-level feature —
in Agent-to-Agent scenarios there is no "customer-service hotline" between two AI agents,
so refunds must be structured, verifiable, and auditable.

### 5.1 RefundCredential — Refund Credential Types

A RefundCredential is the credential used by a refund operation, mirroring PaymentCredential.
Each refund credential kind corresponds to one refund settlement channel.

```typescript
type RefundCredential =
  | Permit2RefundCred
  | EIP3009RefundCred;
```

##### EIP3009RefundCred — Refund Credential Based on EIP-3009

Suitable for on-chain ERC-20 refunds. The Seller signs a `transferWithAuthorization` that returns funds from the Seller's wallet to the Buyer.

```typescript
interface EIP3009RefundCred {
  /** Credential tag */
  kind: 'eip3009-refund';

  /** Transfer sender (the Seller's on-chain address) */
  from: HexString;

  /** Transfer recipient (the original Buyer's on-chain address) */
  to: HexString;

  /** Refund amount (uint256) */
  value: Amount;

  /** Authorization start time (unix timestamp) */
  validAfter: number;

  /** Authorization expiry time (unix timestamp) */
  validBefore: number;

  /** Anti-replay nonce (bytes32) */
  nonce: HexString;

  /** EIP-712 signature v */
  v: number;

  /** EIP-712 signature r */
  r: HexString;

  /** EIP-712 signature s */
  s: HexString;
}
```

##### Permit2RefundCred — Refund Credential Based on Permit2

Suitable when the Seller authorizes the refund via Permit2. Commonly used for subscription refunds.

```typescript
interface Permit2RefundCred {
  /** Credential tag */
  kind: 'permit2-refund';

  /** Permit2 contract address */
  permit2Address: HexString;

  /** Authorization details */
  permitted: {
    /** Token contract address */
    token: HexString;

    /** Refund amount (uint256) */
    amount: Amount;
  };

  /** spender address (usually the Facilitator) */
  spender: HexString;

  /** nonce (uint256) */
  nonce: Amount;

  /** Expiry time (unix timestamp) */
  deadline: number;

  /** EIP-712 signature */
  signature: HexString;
}
```

### 5.2 PaymentRefund — Seller-Initiated Refund

A PaymentRefund is initiated by the Seller and describes the complete refund request.
offerId is the sole correlation key between a refund and the original payment.

```typescript
interface PaymentRefund {
  protocol: 'app/1';

  /** The associated original payment (offerId is the sole correlation key) */
  offerId: string;

  /** Refund initiator (usually the Seller) */
  refunder: PartyRef;

  /** Refund recipient (usually the original Buyer) */
  refundTo: PartyRef;

  /** Refund intent */
  intent: RefundIntent;

  /** Refund credential */
  credential: RefundCredential;

  /** Signing time */
  signedAt: number;

  /** Validity deadline */
  validBefore: number;
}
```

#### RefundIntent — Four Refund Intents (Tagged Union)

```typescript
type RefundIntent =
  | { kind: 'full'; reason: RefundReason }
  | { kind: 'partial'; amount: string; reason: RefundReason }
  | { kind: 'prorated'; consumedRatio: number; computedAmount: string; reason: RefundReason }
  | { kind: 'compensation'; amount: string; allowOverpay: boolean; reason: RefundReason };

type RefundReason =
  | 'service_failure'
  | 'charge_error'
  | 'regulatory'
  | 'subscription_cancel'
  | 'escrow_rejected'
  | 'other';
```

**RefundIntent notes:**

| kind           | Scenario                                                  | Special fields                                                       |
|----------------|-----------------------------------------------------------|-----------------------------------------------------------------------|
| `full`         | Full refund (service failure, unused, etc.)                | No extra fields                                                       |
| `partial`      | Partial refund (part of the service was unavailable)       | `amount`: refund amount                                               |
| `prorated`     | Pro-rated refund (mid-term subscription cancellation)      | `consumedRatio`: consumed ratio; `computedAmount`: computed refund amount |
| `compensation` | Compensation refund (extra compensation beyond the original payment) | `amount`: compensation amount; `allowOverpay`: whether exceeding the original payment is allowed |

### 5.3 RefundReceipt — Refund Receipt

A RefundReceipt is generated by the Facilitator and confirms the result of the refund operation.

```typescript
interface RefundReceipt {
  protocol: 'app/1';

  /** Offer ID of the associated original payment */
  offerId: string;

  /** Refund status */
  status: 'success' | 'pending' | 'failed';

  /** Actual refunded amount */
  refundAmount: string;

  /** On-chain refund info (set for on-chain refunds) */
  onchain?: OnchainInfo;

  /** Failure info */
  failure?: FailureInfo;

  /** Refund completion time */
  refundedAt: number;
}
```

### 5.4 Cross-Intent Refund Matrix

| Payment Intent         | Typical RefundIntent        | Typical RefundCredential           | Source of funds            |
|------------------------|----------------------------|------------------------------------|----------------------------|
| exact                  | full / partial             | eip3009-refund                     | Seller wallet              |
| metered                | partial                    | eip3009-refund                     | Seller wallet              |
| channel (closed)       | partial                    | eip3009-refund                     | Seller wallet              |
| escrow                 | full / partial             | escrow-release                     | Contract escrow            |
| subscription           | partial / prorated         | permit2-refund                     | Seller wallet              |

### 5.5 Refund Design Constraints

- **Facilitator fee is not refunded (by default)** — Refund amounts only involve funds between the Seller and the Buyer; the Facilitator's fee does not participate in refunds by default.
- **Cumulative refunds must not exceed the original charge** — The total of all refunds for the same offerId must not exceed the original payment amount. `compensation` + `allowOverpay=true` is the sole exception, intended for Seller-initiated goodwill compensation.
- **Seller-initiated only (v1)** — This version only supports Seller-initiated refunds; Buyer-requested refunds are not supported. Future versions may add a Buyer-initiated refund request.

---

---
## 6. Scenario Walkthroughs

This section walks through the end-to-end flows of the five intents using concrete scenarios (§6.1–§6.5), followed by advanced scenarios (§6.6–§6.7).

### 6.1 ExactIntent — Exact Payment Scenario

**Scenario**: A Buyer Agent calls a weather API with a fixed fee of $1 USDC per call.

```
  Buyer Agent              Seller (Weather API)        Facilitator           Polygon
    │                        │                           │                     │
    │── GET /weather?city= ─►│                           │                     │
    │   New York             │                           │                     │
    │                        │                           │                     │
    │◄── 402 + PaymentOffer ─│                           │                     │
    │    intent:             │                           │                     │
    │      kind: exact       │                           │                     │
    │      amount: "1000000" │  (1 USDC, 6 decimals)     │                     │
    │    signingHint:        │                           │                     │
    │      [eip3009, permit2]│                           │                     │
    │                        │                           │                     │
    │  [Sign EIP-3009        │                           │                     │
    │   transferWithAuth]    │                           │                     │
    │                        │                           │                     │
    │── Offer + Mandate ────►│                           │                     │
    │   cred: eip3009        │── forward ───────────────►│                     │
    │                        │  (Offer + Mandate)        │── submit tx ───────►│
    │                        │                           │◄── confirmed ───────│
    │                        │◄── Receipt ───────────────│                     │
    │◄── 200 + weather data ─│  + accessToken            │                     │
    │                        │                           │                     │
```

### 6.2 MeteredIntent — Metered Payment Scenario

**Scenario**: A Buyer Agent calls an LLM API billed per token. The price of a single request is uncertain; the Buyer authorizes a $5 ceiling.

```
  Buyer Agent              Seller (LLM API)            Facilitator           Polygon
    │                        │                           │                     │
    │── POST /llm/chat ─────►│                           │                     │
    │   {"prompt": "..."}    │                           │                     │
    │                        │                           │                     │
    │◄── 402 + PaymentOffer ─│                           │                     │
    │    intent:             │                           │                     │
    │      kind: metered     │                           │                     │
    │      ceiling: "5000000"│  ($5 USDC ceiling)        │                     │
    │      meter:            │                           │                     │
    │        unit: "token"   │                           │                     │
    │        unitPrice: "30" │  (0.00003 USDC/token)     │                     │
    │                        │                           │                     │
    │  [Sign Permit2 with    │                           │                     │
    │   amount = ceiling]    │                           │                     │
    │                        │                           │                     │
    │── Offer + Mandate ────►│                           │                     │
    │   cred: permit2        │  [Seller runs inference]  │                     │
    │                        │  [actual: 150K tokens     │                     │
    │                        │   = $0.45 = "450000"]     │                     │
    │                        │                           │                     │
    │                        │── settle(actual=450000) ─►│                     │
    │                        │  (Offer + Mandate +       │── submit tx ───────►│
    │                        │   actualAmount)           │   (charge $0.45)    │
    │                        │                           │◄── confirmed ───────│
    │                        │◄── Receipt ───────────────│                     │
    │◄── 200 + LLM response ─│  settledAmount: "450000"  │                     │
    │                        │                           │                     │
```

**Key point**: The Facilitator deducts `min(actualAmount, ceiling)` = $0.45, not $5.

### 6.3 ChannelIntent — Channel Payment Scenario

**Scenario**: A Buyer Agent needs to consume a real-time data stream continuously. It first deposits $10 to open a channel, then pays incrementally for each subsequent request via vouchers.

```
  Buyer Agent              Seller (Data Stream)        Facilitator           Channel Contract
    │                        │                           │                     │
    │── GET /stream/setup ──►│                           │                     │
    │                        │                           │                     │
    │◄── 402 + PaymentOffer ─│                           │                     │
    │    intent:             │                           │                     │
    │      kind: channel     │                           │                     │
    │      deposit: "10000000"│ ($10 USDC)               │                     │
    │      lifetime: 86400   │  (24 hours)               │                     │
    │      minVoucherDelta:  │                           │                     │
    │        "10000"         │  ($0.01)                  │                     │
    │                        │                           │                     │
    │  [Sign deposit auth]   │                           │                     │
    │                        │                           │                     │
    │── Offer + Mandate ────►│── forward ───────────────►│                     │
    │                        │                           │── openChannel ─────►│
    │                        │                           │   deposit $10       │
    │                        │                           │◄── channelId ───────│
    │                        │◄── Receipt ───────────────│                     │
    │◄── Receipt ────────────│  accessToken:             │                     │
    │    channelId: "0xCH01" │    kind: channel-id       │                     │
    │                        │    id: "0xCH01"           │                     │
    │                        │                           │                     │
    │    === Ongoing usage (off-chain vouchers) ===      │                     │
    │                        │                           │                     │
    │── GET /stream/data ───►│                           │                     │
    │   X-APP-Access:        │                           │                     │
    │     voucher(seq=1,     │                           │                     │
    │     cumAmt="100000")   │  [verify + serve]         │                     │
    │◄── data chunk 1 ───────│                           │                     │
    │                        │                           │                     │
    │── GET /stream/data ───►│                           │                     │
    │   voucher(seq=2,       │                           │                     │
    │   cumAmt="200000")     │                           │                     │
    │◄── data chunk 2 ───────│                           │                     │
    │                        │                           │                     │
    │   === Close channel ===│                           │                     │
    │                        │── closeChannel ──────────►│                     │
    │                        │   latest voucher(seq=N)   │── closeChannel ────►│
    │                        │                           │   settle cumAmt     │
    │                        │                           │◄── settled ─────────│
    │                        │                           │  (remainder → Buyer)│
    │                        │                           │                     │
```

### 6.4 EscrowIntent — Escrow Payment Scenario

**Scenario**: A Buyer Agent commissions a Seller Agent to produce a research report, locking $100 into an escrow contract. Funds are released once the evaluator approves the deliverable.

```
  Buyer Agent              Seller Agent             Facilitator        Escrow Contract    Evaluator
    │                        │                         │                    │                 │
    │── POST /task ─────────►│                         │                    │                 │
    │   "AI payments report" │                         │                    │                 │
    │                        │                         │                    │                 │
    │◄── 402 + PaymentOffer ─│                         │                    │                 │
    │    intent:             │                         │                    │                 │
    │      kind: escrow      │                         │                    │                 │
    │      amount: "100000000"│ ($100 USDC)            │                    │                 │
    │      evaluator: 0xEval │                         │                    │                 │
    │      deadline: T+7d    │                         │                    │                 │
    │                        │                         │                    │                 │
    │  [Sign Permit2 lock]   │                         │                    │                 │
    │                        │                         │                    │                 │
    │── Offer + Mandate ────►│── forward ─────────────►│                    │                 │
    │                        │                         │── createEscrow ───►│                 │
    │                        │                         │   lock $100        │                 │
    │                        │                         │◄── escrowId ───────│                 │
    │                        │◄── Receipt ─────────────│                    │                 │
    │◄── Receipt ────────────│                         │                    │                 │
    │                        │                         │                    │                 │
    │    === Seller performs task + delivers ===       │                    │                 │
    │                        │                         │                    │                 │
    │◄── deliver report ─────│                         │                    │                 │
    │                        │                         │                    │                 │
    │    === Evaluation ===  │                         │                    │                 │
    │                        │                         │                    │── evaluate ────►│
    │                        │                         │                    │◄── approved ────│
    │                        │                         │◄── release ────────│                 │
    │                        │                         │   $100 → Seller    │                 │
    │                        │◄── Release Receipt ─────│                    │                 │
    │◄── completion notice ──│                         │                    │                 │
    │                        │                         │                    │                 │
```

**Failure path**: If the Evaluator returns `rejected`, the escrow contract refunds the $100 to the Buyer.
If the `deadline` passes without delivery, funds are automatically returned to the Buyer.

### 6.5 SubscriptionIntent — Subscription Payment Scenario

**Scenario**: A Buyer Agent subscribes to a SaaS data-analytics service, paying $192 USDC annually ($16/month × 12, annual discount).

```
  Buyer Agent              Seller (SaaS)            Facilitator        Subscription       Polygon
    │                        │                         │               Contract              │
    │── GET /api/v2 ────────►│                         │                  │                   │
    │                        │                         │                  │                   │
    │◄── 402 + PaymentOffer ─│                         │                  │                   │
    │    intent:             │                         │                  │                   │
    │      kind: subscription│                         │                  │                   │
    │      amountPerPeriod:  │                         │                  │                   │
    │        "16000000"      │  ($16/month)            │                  │                   │
    │      periodSec: 2592000│  (30 days)              │                  │                   │
    │      maxPeriods: 12    │                         │                  │                   │
    │      initialCharge:    │                         │                  │                   │
    │        periodCount: 12 │                         │                  │                   │
    │        totalAmount:    │                         │                  │                   │
    │          "192000000"   │  ($192 annual)          │                  │                   │
    │                        │                         │                  │                   │
    │  [Sign Permit2-batch   │                         │                  │                   │
    │   with termsBinding]   │                         │                  │                   │
    │                        │                         │                  │                   │
    │── Offer + Mandate ────►│── forward ─────────────►│                  │                   │
    │                        │                         │── subscribe() ──►│── transferFrom ──►│
    │                        │                         │   $192 (annual)  │                   │
    │                        │                         │◄── subId ────────│◄── confirmed ─────│
    │                        │◄── Receipt ─────────────│                  │                   │
    │◄── Receipt ────────────│  accessToken:           │                  │                   │
    │    subId: "sub_001"    │    kind: subscription-id│                  │                   │
    │                        │                         │                  │                   │
    │    === Subsequent access (periods 1-12) ===      │                  │                   │
    │── GET /api/v2 ────────►│                         │                  │                   │
    │   X-APP-Access:        │── check sub status ────►│                  │                   │
    │     subscription proof │◄── active ──────────────│                  │                   │
    │◄── 200 + data ─────────│                         │                  │                   │
    │                        │                         │                  │                   │
```

See §6.6 for the detailed Seller-initiated charge flow.

### 6.6 Subscription Charge-by-Seller Flow (Seller-Initiated Charges)

For an active subscription, the Seller may initiate a charge at the start of each period without the Buyer signing again.
This flow relies on the Permit2-batch signature the Buyer authorized in the initial Mandate.

```
  Buyer                    Seller                  Facilitator        Subscription      Polygon
    │                        │                         │               Contract           │
    │                        │                         │                  │                │
    │ === Period 2 starts ===│                         │                  │                │
    │                        │── charge period 2 ─────►│                  │                │
    │                        │   (subId, period=2)     │── chargePeriod()►│── transferFrom►│
    │                        │                         │   16 USDC        │                │
    │                        │                         │◄── success ──────│◄── confirmed ──│
    │◄── charge receipt ─────│◄── Receipt ─────────────│                  │                │
    │                        │                         │                  │                │
    │ === Period 3 starts ===│                         │                  │                │
    │                        │── charge period 3 ─────►│                  │                │
    │                        │   (subId, period=3)     │── chargePeriod()►│── transferFrom►│
    │                        │                         │   16 USDC        │                │
    │                        │                         │◄── success ──────│◄── confirmed ──│
    │◄── charge receipt ─────│◄── Receipt ─────────────│                  │                │
    │                        │                         │                  │                │
```

Note: the on-chain subscription contract records the `termsBinding` terms hash, the number of periods already charged, and related state,
ensuring the Seller cannot over-charge. Every charge verifies that:
1. the current time falls within the allowed period window
2. the charge amount ≤ maxAmountPerPeriod
3. the number of periods charged < maxPeriods
4. the termsHash matches

---
### 6.7 Refund Flow Example

**Scenario: the Buyer cancels after 4 months of an annual subscription and receives a prorated refund.**

```
  Buyer                    Seller                  Facilitator           Polygon
    │                        │                         │                    │
    │── cancel subscription ►│                         │                    │
    │                        │                         │                    │
    │                        │  [refund: 192 USDC/yr,  │                    │
    │                        │   4 periods used, refund│                    │
    │                        │   8 periods = 128 USDC] │                    │
    │                        │                         │                    │
    │                        │── PaymentRefund ───────►│                    │
    │                        │   kind: prorated        │                    │
    │                        │   amount: 128 USDC      │                    │
    │                        │   + permit2-pull cred   │── transferFrom ───►│
    │                        │                         │   128 USDC to Buyer│
    │                        │                         │◄── confirmed ──────│
    │◄── RefundReceipt ──────│◄── RefundReceipt ───────│                    │
    │    (128 USDC refunded) │                         │                    │
    │                        │                         │                    │
```

---
## 7. Facilitator Unified API

This section defines the unified API the Facilitator exposes. Acting as a payment relay, the Facilitator provides Sellers with a standardized settlement interface.

### API Design Principles

1. **Single entry point `/settle`** — all payment settlement goes through one endpoint; the Facilitator routes internally to the appropriate handler based on `offer.intent.kind`.
2. **offerId as the unique correlation key** — all subsequent operations (query, charge, refund, cancel) use offerId as the correlation key in the resource path.
3. **Synchronous blocking for the result** — the settle endpoint waits synchronously for on-chain confirmation before returning; callers do not need to poll.
4. **status values** — `"success"` | `"timeout"` | `"failed"`, with clear, unambiguous semantics.

### Endpoint List

```
# Core settlement
POST /api/v1/pay/settle                          # Universal settlement entry (Seller submits Offer + Mandate)

# Query and operate by offerId
GET  /api/v1/pay/offers/{offerId}                # Query payment status
GET  /api/v1/pay/offers/{offerId}/charges        # Query charge history (subscriptions)
GET  /api/v1/pay/offers/{offerId}/refunds        # Query refund history

# Follow-up operations (depending on intent kind)
POST /api/v1/pay/offers/{offerId}/charge         # Subscription period charge (Seller-initiated)
POST /api/v1/pay/offers/{offerId}/cancel         # Cancel (subscription/channel/escrow)
POST /api/v1/pay/offers/{offerId}/close          # Close a channel
POST /api/v1/pay/offers/{offerId}/release        # Release escrow
POST /api/v1/pay/offers/{offerId}/refund         # Refund (generic)
```

### settle Endpoint Detail

```
POST /api/v1/pay/settle
Content-Type: application/json

{
  "offer": { <PaymentOffer> },
  "mandate": { <PaymentMandate> }
}
```

**Request notes**:
- After receiving the (Offer, Mandate) pair echoed back by the Buyer, the Seller forwards it directly to the Facilitator
- The Facilitator first verifies `keccak256(canonical(offer)) == mandate.offerRef.offerHash`
- It then routes to the concrete handler based on `offer.intent.kind`

**Response (success)**:

```json
{
  "code": "0",
  "data": {
    "success": true,
    "offerId": "f7e6d5c4-b3a2-4190-8876-543210abcdef",
    "status": "success",
    "transaction": "0xabc123...",
    "network": "eip155:196",
    "settledAmount": "1000000",
    "onchain": {
      "txHash": "0xabc123...",
      "blockNumber": 12345678,
      "confirmations": 1
    },
    "accessToken": "eyJhbGciOiJFZERTQSIs..."
  }
}
```

**Response (failure)**:

```json
{
  "code": "50000",
  "data": {
    "success": false,
    "offerId": "f7e6d5c4-b3a2-4190-8876-543210abcdef",
    "status": "failed",
    "failure": {
      "code": "INSUFFICIENT_FUNDS",
      "message": "Buyer balance insufficient for the requested amount"
    }
  }
}
```

### charge Endpoint (Subscription Period Charge)

The Seller calls this endpoint at the start of each subscription period to initiate the charge for the new period.
The Facilitator executes the on-chain charge using the Permit2-batch signature from the initial Mandate.

```
POST /api/v1/pay/offers/{offerId}/charge
Content-Type: application/json

{}
```

Empty body — the contract charges automatically using the preset `amountPerPeriod`.
The Facilitator internally verifies: the current time is within the allowed period window, the number of periods charged < maxPeriods, and the amount ≤ maxAmountPerPeriod.

**Response**:

```json
{
  "code": "0",
  "data": {
    "success": true,
    "offerId": "...",
    "period": 3,
    "chargedAmount": "16000000",
    "transaction": "0x..."
  }
}
```

### cancel Endpoint

Cancels an in-flight payment relationship (subscription/channel/escrow).

```
POST /api/v1/pay/offers/{offerId}/cancel
Content-Type: application/json

{
  "reason": "subscription_cancel"
}
```

- Subscription: stops future charges; the current period remains valid
- Channel: triggers the channel close flow (enters disputePeriod)
- Escrow: if delivery is not complete, triggers the refund flow

### refund Endpoint (Synchronous)

The Seller initiates a refund request. The Facilitator executes the on-chain refund transaction synchronously.

```
POST /api/v1/pay/offers/{offerId}/refund
Content-Type: application/json

{
  "refund": {
    "protocol": "app/1",
    "offerId": "f7e6d5c4-b3a2-4190-8876-543210abcdef",
    "refunder": "0xSeller...",
    "refundTo": "0xBuyer...",
    "intent": {
      "kind": "partial",
      "amount": "500000",
      "reason": "service_failure"
    },
    "credential": {
      "kind": "eip3009-refund",
      "from": "0xSeller...",
      "to": "0xBuyer...",
      "value": "500000",
      "validAfter": 0,
      "validBefore": 1718400000,
      "nonce": "0x...",
      "v": 28,
      "r": "0x...",
      "s": "0x..."
    },
    "signedAt": 1718313600,
    "validBefore": 1718400000
  }
}
```

**Response**:

```json
{
  "code": "0",
  "data": {
    "success": true,
    "offerId": "...",
    "refundAmount": "500000",
    "status": "success",
    "transaction": "0x..."
  }
}
```

### close Endpoint (Close a Channel)

```
POST /api/v1/pay/offers/{offerId}/close
Content-Type: application/json

{
  "finalVoucher": { <ChannelVoucherCred> }
}
```

### release Endpoint (Release Escrow)

```
POST /api/v1/pay/offers/{offerId}/release
Content-Type: application/json

{
  "evaluationResult": "approved",
  "evaluatorSignature": "0x..."
}
```

### Internal Routing Logic

Upon receiving a settle request, the Facilitator processes it as follows:

```
1. Verify keccak256(canonical(offer)) == mandate.offerRef.offerHash
   → on failure return OFFER_HASH_MISMATCH

2. Read offer.intent.kind
   → exact | metered | channel | escrow | subscription

3. Read mandate.credential.kind
   → eip3009 | permit2 | permit2-batch | channel-voucher | siwx

4. Route the (intent.kind, credential.kind) pair to the concrete handler:

   ┌──────────────┬──────────────┬──────────────────────────────┐
   │ intent.kind  │ cred.kind    │ handler                      │
   ├──────────────┼──────────────┼──────────────────────────────┤
   │ exact        │ eip3009      │ ExactEIP3009Handler          │
   │ exact        │ permit2      │ ExactPermit2Handler          │
   │ metered      │ permit2      │ MeteredPermit2Handler        │
   │ channel      │ eip3009      │ ChannelOpenHandler           │
   │ escrow       │ permit2      │ EscrowLockHandler            │
   │ subscription │ permit2-batch│ SubscriptionActivateHandler  │
   └──────────────┴──────────────┴──────────────────────────────┘

5. Execute settlement (on-chain transaction)

6. Await confirmation (on-chain block confirmation)

7. Build and return the PaymentReceipt
```

---
## 8. Comparison with x402 / MPP

### 8.1 Comprehensive Comparison Table

```
┌──────────────────────┬─────────────────────┬─────────────────────┬──────────────────────┐
│ Dimension            │ APP/1 (Intent Model)│ x402 V2             │ MPP                  │
├──────────────────────┼─────────────────────┼─────────────────────┼──────────────────────┤
│ Type safety          │ ✅ Tagged union     │ ⚠️ Flat fields      │ ⚠️ Partly structured │
│                      │ compile-time checks │ invalid combos only │ metered structured,  │
│                      │ of intent fields    │ caught at runtime   │ others looser        │
│                      │                     │                     │                      │
│ Field redundancy     │ ✅ Zero redundancy  │ ❌ High redundancy  │ ⚠️ Medium redundancy │
│                      │ each intent carries │ amount/maxAmount/   │ some fields shared   │
│                      │ only needed fields  │ ceiling coexist     │ across intents       │
│                      │                     │                     │                      │
│ Amount semantics     │ ✅ Clear per intent │ ❌ Context-dependent│ ⚠️ Mostly explicit   │
│                      │ exact.amount is the │ amount may be exact │ amount vs ceiling    │
│                      │ exact value;        │ value / cap /       │ distinguished but    │
│                      │ metered.ceiling=cap │ per-period value    │ incomplete           │
│                      │                     │                     │                      │
│ Persistent access    │ ✅ AccessProof      │ ⚠️ Bearer token only│ ⚠️ Session-based     │
│                      │ subscription /      │ a single access-    │ has sessions but     │
│                      │ channel / siwx      │ token model         │ weakly structured    │
│                      │                     │                     │                      │
│ Multi-intent support │ ✅ 5 intent kinds   │ ❌ Single payload   │ ⚠️ 2 (exact/metered) │
│                      │ exact/metered/      │ one structure for   │ no escrow/channel/   │
│                      │ channel/escrow/sub  │ every scenario      │ subscription         │
│                      │                     │                     │                      │
│ Transport agnostic   │ ✅ Fully decoupled  │ ⚠️ Tied to HTTP 402 │ ⚠️ HTTP-centric      │
│                      │ HTTP / IM / MCP /   │ other transports    │ carries some HTTP    │
│                      │ WebSocket           │ need adapters       │ assumptions          │
│                      │                     │                     │                      │
│ Intent-credential    │ ✅ Fully decoupled  │ ❌ Coupled          │ ⚠️ Partly decoupled  │
│ decoupling           │ any intent pairs    │ credential format & │ credentials somewhat │
│                      │ with any compatible │ payment params      │ tied to metered      │
│                      │ credential kind     │ mixed together      │                      │
│                      │                     │                     │                      │
│ Anti-hijack design   │ ✅ offerHash binding│ ⚠️ No structured    │ ⚠️ Limited protection│
│                      │ + termsBinding      │ binding; sig omits  │ nonce but no terms-  │
│                      │ + EIP-712 witness   │ full offer semantics│ level binding        │
│                      │                     │                     │                      │
│ Debuggability        │ ✅ Self-describing  │ ⚠️ Docs needed      │ ⚠️ Medium            │
│                      │ JSON; kind tag shows│ meaning depends on  │ some structure, not  │
│                      │ business semantics  │ context             │ self-describing      │
│                      │                     │                     │                      │
│ Versioning           │ ✅ protocol: app/1  │ ⚠️ Implicit version │ ⚠️ Versioning unclear│
│                      │ explicit version;   │ inferred from field │                      │
│                      │ gradual upgrades    │ presence            │                      │
│                      │                     │                     │                      │
│ Refund primitives    │ ✅ Refund protocol  │ ❌ No refund support│ ❌ No refund support │
│                      │ 4 refund intents +  │ refunds handled     │ same as x402         │
│                      │ 2 refund creds +    │ entirely off-chain/ │                      │
│                      │ cross-intent matrix │ at app layer        │                      │
└──────────────────────┴─────────────────────┴─────────────────────┴──────────────────────┘
```

### 8.2 Dimension-by-Dimension Analysis

#### Type Safety

APP/1's tagged-union design is its biggest differentiator. In TypeScript:

```typescript
// APP/1 — checked at compile time
function handleIntent(intent: PaymentIntent) {
  switch (intent.kind) {
    case 'exact':
      // TypeScript knows intent.amount exists
      console.log(intent.amount);
      break;
    case 'metered':
      // TypeScript knows intent.ceiling and intent.meter exist
      console.log(intent.ceiling, intent.meter.unitPrice);
      break;
    // the compiler warns about unhandled cases
  }
}

// x402 V2 — problems only surface at runtime
function handleX402(payload: X402Payload) {
  if (payload.amount && !payload.maxAmount) {
    // could be an exact payment... or a missing field
  }
}
```

#### Intent–Credential Decoupling

APP/1 fully separates "what to do" (Intent) from "how to authorize it" (Credential).
The same ExactIntent can be signed with EIP-3009 or Permit2, with no change to the Seller's Offer.
In x402 V2 the credential format and payment parameters are mixed in a single payload; switching signature schemes requires redesigning the payload.

#### Refund Primitives

Refunds are a protocol-level feature unique to APP/1. Both x402 and MPP assume refunds are handled off-chain or at the application layer,
which is unacceptable in Agent-to-Agent scenarios — there is no "customer-service hotline" between two AI Agents.
APP/1's refund protocol makes the refund flow equally structured, verifiable, and auditable.

---
## 9. Security Model

### 9.1 Threat Model

```
┌────┬────────────────────────┬─────────────────────────────┬───────────────────────────────────┐
│ #  │ Attack vector          │ Description                 │ Defenses                          │
├────┼────────────────────────┼─────────────────────────────┼───────────────────────────────────┤
│ 1  │ Offer tampering        │ MITM modifies the Offer's   │ offerHash binding in the Mandate; │
│    │                        │ payee or amount fields      │ Seller validates echoed Offer     │
│    │                        │                             │ against local config; HTTPS       │
├────┼────────────────────────┼─────────────────────────────┼───────────────────────────────────┤
│ 2  │ Signature replay       │ An old Mandate signature is │ EIP-3009 nonce uniqueness;        │
│    │                        │ resubmitted                 │ Permit2 single-use nonce;         │
│    │                        │                             │ channel voucher seq monotonic     │
├────┼────────────────────────┼─────────────────────────────┼───────────────────────────────────┤
│ 3  │ Subscription terms     │ Facilitator charges under   │ termsBinding encodes the terms    │
│    │ tampering              │ different terms with the    │ hash into the Permit2 witness;    │
│    │                        │ same signature              │ verified by the on-chain contract │
├────┼────────────────────────┼─────────────────────────────┼───────────────────────────────────┤
│ 4  │ Over-charging          │ Facilitator deducts more    │ Permit2 permitted.amount =        │
│    │                        │ than the ceiling            │ ceiling; on-chain contract        │
│    │                        │                             │ enforces the cap                  │
├────┼────────────────────────┼─────────────────────────────┼───────────────────────────────────┤
│ 5  │ Channel state forgery  │ Seller submits a final      │ Buyer may challenge with a newer  │
│    │                        │ state unfavorable to Buyer  │ voucher within the disputePeriod  │
├────┼────────────────────────┼─────────────────────────────┼───────────────────────────────────┤
│ 6  │ Escrow fund theft      │ Evaluator colludes with     │ escrow terms immutable on-chain;  │
│    │                        │ Seller to falsely release   │ disputeWindowSec gives Buyer a    │
│    │                        │ funds                       │ challenge window; optional        │
│    │                        │                             │ multi-sig evaluator               │
├────┼────────────────────────┼─────────────────────────────┼───────────────────────────────────┤
│ 7  │ Time-lock attack       │ Mandate submission delayed  │ validBefore enforces expiry;      │
│    │                        │ until a moment unfavorable  │ Permit2 deadline as an            │
│    │                        │ to Buyer                    │ independent constraint            │
├────┼────────────────────────┼─────────────────────────────┼───────────────────────────────────┤
│ 8  │ Refund credential      │ Refund signature captured   │ RefundCredential's to field is    │
│    │ theft                  │ and used by a non-refund    │ fixed to the original Buyer;      │
│    │                        │ recipient                   │ recipient verified on-chain       │
├────┼────────────────────────┼─────────────────────────────┼───────────────────────────────────┤
│ 9  │ Expired Offer use      │ Paying with a Mandate built │ Facilitator checks                │
│    │                        │ from an expired Offer       │ Offer.validBefore; offerHash      │
│    │                        │                             │ binding ensures consistency       │
├────┼────────────────────────┼─────────────────────────────┼───────────────────────────────────┤
│ 10 │ Protocol downgrade     │ MITM modifies the protocol  │ protocol version is inside the    │
│    │                        │ field to force an old,      │ signature scope; unknown          │
│    │                        │ insecure version            │ protocol values are rejected      │
├────┼────────────────────────┼─────────────────────────────┼───────────────────────────────────┤
│ 11 │ Malicious Facilitator  │ Facilitator steals the      │ Permit2 spender restricted;       │
│    │                        │ credential for unauthorized │ credential bound to a specific    │
│    │                        │ transactions                │ offerHash; on-chain contract      │
│    │                        │                             │ validates all parameters          │
├────┼────────────────────────┼─────────────────────────────┼───────────────────────────────────┤
│ 12 │ Metadata leakage       │ Payment info leaked via     │ sensitive fields encrypted in     │
│    │                        │ HTTP headers                │ transit (HTTPS); Mandate may be   │
│    │                        │                             │ encrypted to Facilitator pubkey   │
└────┴────────────────────────┴─────────────────────────────┴───────────────────────────────────┘
```

### 9.2 EIP-712 Binding Design

#### MandateBinding — Generic Mandate Binding

Every Mandate signature includes the following EIP-712 structure, binding the business semantics into the on-chain signature:

```typescript
/**
 * EIP-712 TypeHash:
 * MandateBinding(bytes32 offerHash,address payer,address payee,uint256 amount,uint256 validBefore)
 */
interface MandateBinding {
  /** keccak256 hash of the Offer content */
  offerHash: HexString;

  /** Buyer (payer) address */
  payer: HexString;

  /** Seller (payee) address */
  payee: HexString;

  /** Amount (for exact = amount, for metered = ceiling, for channel = deposit) */
  amount: Amount;

  /** Expiry time (unix timestamp) */
  validBefore: number;
}
```

MandateBinding is encoded as the witness field of the EIP-3009 / Permit2 signature.
This means that even if the credential's `value/amount` field is tampered with, the signature becomes invalid,
because `offerHash` locks the complete business terms.

**This binding is REQUIRED (MUST)**: the Mandate has no standalone outer signature; the witness binding inside the credential is
the only cryptographic link between `offerHash` and the on-chain authorization. Credentials that do not support a custom witness
(such as native EIP-3009) MUST derive the `nonce` from `offerHash` (e.g. `nonce = keccak256(offerHash ‖ salt)`),
and the Facilitator MUST verify this derivation before settlement.

#### SubscriptionTermsBinding — Subscription Terms Binding

An enhanced binding dedicated to SubscriptionIntent, preventing terms tampering:

```
EIP-712 TypeHash:
SubscriptionTermsBinding(
  bytes32 termsHash,
  bytes16 offerId,
  uint32 maxPeriods,
  uint256 maxAmountPerPeriod,
  uint64 startTimestamp,
  uint32 periodSec
)
```

This structure is encoded as the witness of the Permit2-batch signature. The on-chain subscription contract verifies on every charge:
1. `keccak256(canonicalJSON(subscriptionIntent))` == `termsHash`
2. `currentPeriod` <= `maxPeriods`
3. `chargeAmount` <= `maxAmountPerPeriod`
4. `block.timestamp` falls within the `startTimestamp + (period-1) * periodSec` window

### 9.3 Anti-Replay Matrix

```
┌────────────────────┬──────────────────────┬─────────────────────────────────────┐
│ Credential kind    │ Anti-replay mechanism│ Notes                               │
├────────────────────┼──────────────────────┼─────────────────────────────────────┤
│ eip3009            │ nonce (bytes32)      │ on-chain contract records used      │
│                    │                      │ nonces; duplicate submission        │
│                    │                      │ reverts                             │
├────────────────────┼──────────────────────┼─────────────────────────────────────┤
│ permit2            │ nonce (uint256)      │ Permit2 contract nonce bitmap;      │
│                    │                      │ each nonce usable exactly once      │
├────────────────────┼──────────────────────┼─────────────────────────────────────┤
│ permit2-batch      │ nonce (uint256)      │ same as permit2, but one nonce      │
│                    │ + termsBinding       │ covers a batch of grants;           │
│                    │                      │ termsBinding additionally limits    │
│                    │                      │ each period to a single charge      │
├────────────────────┼──────────────────────┼─────────────────────────────────────┤
│ channel-voucher    │ seq (uint64)         │ contract accepts only strictly      │
│                    │                      │ increasing seq; channel closes      │
│                    │                      │ with the highest-seq voucher        │
├────────────────────┼──────────────────────┼─────────────────────────────────────┤
│ siwx               │ nonce + issuedAt     │ server records used nonces;         │
│                    │ + expiresAt          │ expired SIWX messages are rejected  │
└────────────────────┴──────────────────────┴─────────────────────────────────────┘
```

### 9.4 Anti-Hijack Matrix

```
┌────────────────────┬──────────────────────────┬──────────────────────────────────┐
│ Hijack scenario    │ Attack method            │ Defenses                         │
├────────────────────┼──────────────────────────┼──────────────────────────────────┤
│ Offer payee swap   │ MITM replaces payee with │ offerHash includes payee;        │
│                    │ an attacker address      │ EIP-3009 to field locks payee;   │
│                    │                          │ Permit2 spender locks contract   │
├────────────────────┼──────────────────────────┼──────────────────────────────────┤
│ Offer amount       │ MITM inflates the amount │ offerHash covers intent;         │
│ tampering          │ in the Offer             │ credential amount MUST match     │
│                    │                          │ the intent amount                │
├────────────────────┼──────────────────────────┼──────────────────────────────────┤
│ Mandate capture    │ stolen Mandate used to   │ offerRef.offerHash binds the     │
│ and replay         │ pay for another Offer    │ specific Offer; credential       │
│                    │                          │ params strictly correspond       │
├────────────────────┼──────────────────────────┼──────────────────────────────────┤
│ Subscription terms │ annual terms swapped for │ termsBinding.termsHash locks     │
│ downgrade          │ monthly to charge at a   │ the terms; on-chain contract     │
│                    │ higher rate              │ verifies field by field          │
├────────────────────┼──────────────────────────┼──────────────────────────────────┤
│ Facilitator        │ Mandate sent to a        │ Permit2 spender locked;          │
│ substitution       │ malicious Facilitator    │ EIP-3009 to field locked         │
├────────────────────┼──────────────────────────┼──────────────────────────────────┤
│ Channel state      │ close the channel with a │ seq strictly increasing; newer   │
│ rollback           │ stale voucher            │ state may be submitted within    │
│                    │                          │ the disputePeriod                │
└────────────────────┴──────────────────────────┴──────────────────────────────────┘
```

### 9.5 Fail-Closed Principle

The protocol follows a fail-closed (deny-by-default) principle:

1. **Unknown `kind` values** — if an unknown `kind` value appears in a tagged union such as PaymentIntent, PaymentCredential,
   or RefundIntent, the processor MUST reject the entire message and return an `UNKNOWN_INTENT_KIND` error.

2. **Unknown fields** — if a message contains fields not defined in the protocol specification, the processor SHOULD ignore them but log a warning.
   This rule does not apply to security-critical fields (amounts, addresses, signatures) — any unexpected security field MUST cause rejection.

3. **Version mismatch** — if the `protocol` field is not a currently supported version, the message MUST be rejected.
   Version upgrades happen through content negotiation, not silent compatibility.

4. **Signature verification failure** — any signature verification failure MUST immediately terminate processing, with no attempt to downgrade or fall back.

5. **Time constraints** — all `validBefore`, `deadline`, and `expiresAt` constraints use strict less-than (not ≤) comparison.
   When the current time exactly equals the deadline, the message is considered expired.

---
## 10. Strengths & Limitations

### 10.1 Strengths

#### 10.1.1 Developer-Friendly — a Stripe-like Mental Model

APP/1's intent model gives developers a Stripe-like experience:

- **ExactIntent** ≈ Stripe Charges — simple one-off payments
- **MeteredIntent** ≈ Stripe Usage Records — usage-based billing
- **SubscriptionIntent** ≈ Stripe Subscriptions — recurring charges
- **EscrowIntent** ≈ Stripe Connect with Escrow — escrowed payments

Developers do not need to understand the underlying EIP-3009 / Permit2 details; they simply pick the appropriate intent kind,
fill in the business parameters, and the protocol automatically matches the correct credential format and execution path.

#### 10.1.2 x402 / MPP Interoperability

APP/1 can interoperate with x402 V2 and MPP:

- **x402 compatibility layer**: a simple adapter can map x402's flat payload to an ExactIntent or MeteredIntent.
  In the other direction, APP/1's ExactIntent can be downgraded to an x402 payload.

- **MPP compatibility layer**: MPP's metered concept corresponds directly to MeteredIntent.
  APP/1 adds fields MPP lacks, such as the ceiling cap, but the core semantics match.

- **HTTP 402 flow**: APP/1 reuses x402's HTTP 402 trigger mechanism;
  existing x402 clients only need a parser upgrade to support APP/1.

#### 10.1.3 Clean Legal / Financial Mapping

Each intent kind corresponds to a well-defined class of commercial contract:

| Intent kind        | Contract pattern               | Accounting treatment                    |
|--------------------|--------------------------------|-----------------------------------------|
| ExactIntent        | Spot purchase contract         | Recognize revenue/cost immediately      |
| MeteredIntent      | Usage-based service contract   | Accrued revenue/cost                    |
| ChannelIntent      | Prepaid framework agreement    | Advance receipt → recognize on usage    |
| EscrowIntent       | Commissioned delivery contract | Recognize revenue upon acceptance       |
| SubscriptionIntent | Subscription service contract  | Deferred revenue, recognized per period |

This lets enterprise users map protocol messages directly into ERP / finance systems,
with no additional semantic translation layer.

### 10.2 Limitations

#### 10.2.1 Intent Explosion Risk

As new business scenarios emerge, new intent kinds may keep being added:

- An auction intent (AuctionIntent)?
- An installment intent (InstallmentIntent)?
- A donation intent (DonationIntent)?

Each new intent requires:
1. Defining a complete TypeScript interface
2. Implementing the corresponding Facilitator handler logic
3. Designing a compatible RefundCredential
4. Updating the cross-intent refund matrix
5. Writing a new security analysis

**Mitigation**: v1 keeps the intent set fixed; later versions can extend it by adding new `kind` values.

#### 10.2.2 Repeated Cross-Intent Constraints

Some fields recur across multiple intents (e.g. `memo`, `meter`); this is an inherent cost of the tagged-union design.
For example, `meter` appears in MeteredIntent, ChannelIntent, and SubscriptionIntent.

**Mitigation**: reduce definition duplication through shared base interfaces (e.g. `MeterDef`).
At runtime, type utility functions can extract the common fields.

#### 10.2.3 Cannot Express Arbitrary Agent Authorization Boundaries

APP/1's intents are predefined and cannot express arbitrary Agent authorization logic, for example:

- "Only allow payments on weekdays"
- "Total spend must not exceed 30% of the daily budget"
- "Only allow payments to allowlisted addresses"

These constraints must be implemented in the Agent's local policy engine; the protocol itself provides no general-purpose authorization language.

**Mitigation**: full authorization-boundary management belongs to the Agent framework above the protocol; the protocol itself focuses on payment semantics.

#### 10.2.4 Each Intent Has Its Own "Repeated Execution" Mechanism

- MeteredIntent is single-request; the Seller reports actual usage after execution
- ChannelIntent manages incremental payments via `voucher seq`
- SubscriptionIntent manages periodic charges via `periodSec` and `maxPeriods`

These three intents have distinct execution models, yet share similar needs in some scenarios.
This increases Facilitator implementation complexity — a separate state machine must be maintained for each intent.

**Mitigation**: provide a unified "repeated execution" abstraction layer in the Facilitator SDK,
while keeping intents independent at the protocol layer to preserve type safety.

---
## 11. Appendix

### 11.1 Complete Field Reference

#### PaymentOffer Fields

```
┌──────────────┬──────────────────┬──────────┬───────────────────────────────────────┐
│ Field        │ Type             │ Required │ Description                           │
├──────────────┼──────────────────┼──────────┼───────────────────────────────────────┤
│ protocol     │ 'app/1'          │ ✅       │ protocol version identifier           │
│ offerId      │ UUID             │ ✅       │ unique Offer identifier               │
│ network      │ ChainRef         │ ✅       │ target chain (CAIP-2)                 │
│ asset        │ AssetRef         │ ✅       │ payment asset                         │
│ payee        │ PartyRef         │ ✅       │ Seller (payee) address                │
│ intent       │ PaymentIntent    │ ✅       │ payment intent (tagged union)         │
│ mode         │ 'instant'|       │ ✅       │ Offer mode                            │
│              │ 'persistent'     │          │                                       │
│ access       │ AccessSpec       │ ❌       │ access-control specification          │
│ facilitator  │ FacilitatorRef   │ ❌       │ recommended Facilitator               │
│ validBefore  │ Timestamp        │ ✅       │ expiry time                           │
│ resource     │ ResourceDesc     │ ❌       │ protected-resource description        │
│ signingHint  │ SigningHint      │ ✅       │ signing hint                          │
└──────────────┴──────────────────┴──────────┴───────────────────────────────────────┘
```

#### PaymentMandate Fields

```
┌──────────────────┬──────────────────────┬──────────┬─────────────────────────────────┐
│ Field            │ Type                 │ Required │ Description                     │
├──────────────────┼──────────────────────┼──────────┼─────────────────────────────────┤
│ protocol         │ 'app/1'              │ ✅       │ protocol version identifier     │
│ offerRef         │ OfferRef             │ ✅       │ Offer ref (offerId = unique key)│
│ payer            │ PartyRef             │ ✅       │ Buyer (payer) address           │
│ credential       │ PaymentCredential    │ ✅       │ credential (tagged union)       │
│ signedAt         │ Timestamp            │ ✅       │ signing time                    │
└──────────────────┴──────────────────────┴──────────┴─────────────────────────────────┘
```

#### PaymentReceipt Fields

```
┌──────────────────┬──────────────────────┬──────────┬─────────────────────────────────┐
│ Field            │ Type                 │ Required │ Description                     │
├──────────────────┼──────────────────────┼──────────┼─────────────────────────────────┤
│ protocol         │ 'app/1'              │ ✅       │ protocol version identifier     │
│ offerId          │ UUID                 │ ✅       │ linked Offer ID (unique key)    │
│ status           │ 'success'|'pending'| │ ✅       │ payment status                  │
│                  │ 'failed'             │          │                                 │
│ settledAmount    │ Amount               │ ❌       │ actual settled amount           │
│ onchain          │ OnchainInfo          │ ❌       │ on-chain transaction info       │
│ accessToken      │ string               │ ❌       │ access token                    │
│ failure          │ FailureInfo          │ ❌       │ failure info                    │
│ refunds          │ RefundIndex[]        │ ❌       │ refund record index             │
│ signature        │ HexString            │ ✅       │ Facilitator signature           │
│ issuedAt         │ Timestamp            │ ✅       │ issuance time                   │
└──────────────────┴──────────────────────┴──────────┴─────────────────────────────────┘
```

#### PaymentRefund Fields

```
┌──────────────────┬──────────────────────┬──────────┬─────────────────────────────────┐
│ Field            │ Type                 │ Required │ Description                     │
├──────────────────┼──────────────────────┼──────────┼─────────────────────────────────┤
│ protocol         │ 'app/1'              │ ✅       │ protocol version identifier     │
│ offerId          │ UUID                 │ ✅       │ original payment Offer ID       │
│ refunder         │ PartyRef             │ ✅       │ initiator (typically Seller)    │
│ refundTo         │ PartyRef             │ ✅       │ recipient (original Buyer)      │
│ intent           │ RefundIntent         │ ✅       │ refund intent                   │
│ credential       │ RefundCredential     │ ✅       │ refund credential               │
│ signedAt         │ number               │ ✅       │ signing time                    │
│ validBefore      │ number               │ ✅       │ expiry time                     │
└──────────────────┴──────────────────────┴──────────┴─────────────────────────────────┘
```

### 11.2 Glossary

| Term               | Definition                                                                                   |
|--------------------|----------------------------------------------------------------------------------------------|
| PaymentOffer       | Payment requirement description generated by the Seller                                       |
| PaymentMandate     | Buyer-signed payment consent and on-chain authorization                                        |
| PaymentReceipt     | Facilitator-issued confirmation of the payment outcome                                         |
| AccessProof        | Credential proving resource-access rights after a successful payment                           |
| PaymentRefund      | Refund request initiated by the Seller                                                         |
| RefundReceipt      | Confirmation of the outcome of a refund operation                                              |
| PaymentIntent      | Tagged union describing the business semantics of a payment                                    |
| ExactIntent        | Intent to pay an exact amount                                                                  |
| MeteredIntent      | Single-request usage-based intent with a ceiling; the Seller reports actual usage              |
| ChannelIntent      | High-frequency micropayment intent based on state channels                                     |
| EscrowIntent       | Intent that escrows funds and releases or refunds them in full after evaluation passes/fails   |
| SubscriptionIntent | Intent for periodic recurring charges                                                          |
| Tagged Union       | Polymorphic data structure discriminated by the `kind` field                                   |
| Facilitator        | Third-party service that relays payment operations                                             |
| Buyer / Payer      | The party paying funds (may be an AI Agent)                                                    |
| Seller / Payee     | The party receiving funds (may be an AI Agent)                                                 |
| Credential         | On-chain signed authorization proving the Buyer consents to the payment                        |
| Meter              | Configuration defining the metering unit and unit price                                        |
| TermsBinding       | Security mechanism encoding the business-terms hash into the on-chain signature                |
| OfferHash          | keccak256 hash of the PaymentOffer content, used for tamper-proof binding                      |
| Dispute Period     | On-chain challenge window after a channel close or escrow delivery completes                   |

### 11.3 Referenced Standards

| Standard / Proposal | Purpose                                                                       |
|---------------------|-------------------------------------------------------------------------------|
| EIP-3009            | transferWithAuthorization — gasless authorized token transfers                 |
| EIP-2612            | ERC-20 Permit — signature-based alternative to approve                         |
| EIP-712             | Structured-data signing — basis for all on-chain signatures                    |
| Uniswap Permit2     | Universal token-authorization protocol — flexible permit and batch operations  |
| CAIP-2              | Blockchain identifier format — `namespace:reference`                           |
| RFC 7519 (JWT)      | JSON Web Token — encoding format for access tokens                             |
| RFC 9110 (HTTP)     | HTTP semantics — 402 Payment Required status code specification                |
| EIP-1271            | Contract signature validation — signature verification for smart-contract wallets |
| SIWE (EIP-4361)     | Sign-In with Ethereum — basis for SiwxCred                                     |

---

> This document is a design proposal and has not yet undergone formal review. All interface definitions are subject to change during review.
> 
