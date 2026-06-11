# App Payment Protocol (APP/1) — Protocol Overview

> In one sentence: **enable AI agents and HTTP services to complete payments automatically with on-chain stablecoins.**

---

## 1. What problem does the protocol solve

A Buyer (payer) wants to call a paid API or service offered by a Seller (payee).

Current pain points:
- x402 / MPP only support "one price, paid once" — no subscriptions, channels, escrow, or metered usage
- No standard refund protocol
- No standard AccessProof for "pay once, then keep accessing for free"

Where the APP protocol fits:

```
┌──────────────────────────────────────────────────┐
│              APP Payment Protocol                 │
│                                                    │
│  5 payment intents × 5 credentials = one protocol │
│                                                    │
│  Intent layer:  exact │ metered │ channel │       │
│                 escrow │ sub                       │
│           ─────────────────────────────────────    │
│  Credential layer:  EIP-3009 │ Permit2 │          │
│           Channel-Voucher │ Permit2-Batch │ SIWx  │
│                                                    │
│  Settlement rail: on-chain ERC-20 ─ routed via    │
│                   Facilitator                      │
└──────────────────────────────────────────────────┘
```

---

## 2. Core flow (one diagram)

```
Buyer                       Seller                    Facilitator          On-chain
  │                           │                           │                    │
  │── GET /api/data ─────────►│                           │                    │
  │                           │                           │                    │
  │◄── 402 + PaymentOffer ───│                           │                    │
  │   (intent:exact/$5,       │                           │                    │
  │    accepts:eip3009/permit2)│                          │                    │
  │                           │                           │                    │
  │  Buyer picks a payment    │                           │                    │
  │  method and signs         │                           │                    │
  │                           │                           │                    │
  │── Mandate + Offer ───────►│── forward(Offer+Mandate)─►│                    │
  │  (X-APP-Mandate header)   │                           │                    │
  │  (X-APP-Offer header)     │                           │── verify offerHash │
  │                           │                           │── settle ──────────►│
  │                           │                           │◄── confirm ────────│
  │                           │◄── Receipt ──────────────│                    │
  │◄── 200 + business data ──│                           │                    │
  │   (X-APP-Receipt header)  │                           │                    │
  │                           │                           │                    │
  │   ... subsequent access (no further payment) ...      │                    │
  │── GET + AccessProof ─────►│── verify ──► allow        │                    │
  │◄── 200 + data ───────────│                           │                    │
```

**Key roles:**

| Role | Does | Does not |
|---|---|---|
| **Buyer** | Signs payment authorizations | Never touches the chain directly (the Facilitator does) |
| **Seller** | Generates offers, forwards requests, verifies access | Does not cache Offers (the Buyer echoes them back) |
| **Facilitator** | Verifies signatures, settles on-chain, charges fees | Does not judge business delivery, does not push webhooks |

---

## 3. Five payment intents

### 3.1 Exact — exact payment

**Scenario:** a single API call at a fixed price of $1.

```
Buyer → 402($1) → sign → transfer $1 on-chain → 200 + data
```

### 3.2 Metered — metered payment

**Scenario:** calling an LLM API without knowing the final cost. The Buyer signs an upper bound (ceiling); the actual usage is charged.

```
Buyer → 402(ceiling=$5) → sign → Seller executes (used $0.45) → charge $0.45 on-chain → 200
```

### 3.3 Channel — channel payment

**Scenario:** high-frequency micropayments. Open a channel with a $10 deposit. Each request carries a monotonically increasing voucher signed by the Buyer. Finally the Seller closes the channel with the latest voucher to settle.

```
Buyer → deposit $10, open channel → each request carries a voucher (cumulative $0.01, $0.02, ...) → close channel and settle
```

### 3.4 Escrow — escrow payment

**Scenario:** Agent A delegates a task to Agent B; $100 is locked in a contract. If the Evaluator approves → the full amount is released to B; if it fails → the full amount is refunded to A.

```
Buyer → lock $100 → Seller delivers → Evaluator passes → $100 to Seller
                                      Evaluator fails  → $100 refunded to Buyer
```

### 3.5 Subscription — subscription payment

**Scenario:** a $10/month Pro API, 12 periods total. The Buyer signs a single Permit2 authorization; the Seller charges via the Facilitator each month.

```
Buyer → sign Permit2 (12 periods × $10) → create subscription → charge $10 for the first period
Month 2: Seller → Facilitator → charge $10
...
Month 12: final period → subscription complete
```

---

## 4. Settlement path (on-chain)

All settlement happens on-chain via ERC-20. **Intents and credentials are decoupled** — for the same Offer, the Buyer can authorize with different on-chain credentials, transparently to the Seller.

```
PaymentOffer (intent: exact, $5)
  │
  ├── Buyer picks eip3009  → transferWithAuthorization → onchain receipt
  │
  └── Buyer picks permit2  → Permit2 transferFrom      → onchain receipt
```

The Seller never needs to know which credential the Buyer used.

| Dimension | On-chain (ERC-20) |
|---|---|
| Supported assets | USDC / USDT / any ERC-20 |
| Settlement speed | Seconds (on-chain confirmation) |
| Micropayments | ✅ L2 gas is negligible |
| Wallet required | ✅ |
| Refunds | Refunded on-chain |

---

## 5. Refunds

Refunds are initiated by the Seller (this version does not support Buyer-requested refunds).

Four refund intents:

| Intent | Description | Example |
|---|---|---|
| **full** | Full refund | Service completely unavailable |
| **partial** | Partial refund | Quality issue — refund half |
| **prorated** | Pro-rata refund | Subscription used for 3 months, refund the remaining 9 |
| **compensation** | Compensation (may exceed the original amount) | Seller voluntarily refunds extra as redress |

Refunds also go through the unified Facilitator interface:

```
Seller → POST /offers/{offerId}/refund → Facilitator → refund on-chain → RefundReceipt
```

---

## 6. Accessing after payment (AccessProof)

After a successful payment, subsequent Buyer requests do not pay again — an **AccessProof** demonstrates "I already paid."

Three mechanisms:

| Mechanism | How it works | Applies to |
|---|---|---|
| **subscription-id** | Buyer signature + Seller checks on-chain subscription state | Subscription |
| **channel-id** | Buyer signs a voucher + Seller verifies the signature | Channel |
| **siwx** | Buyer signs a CAIP-122 message + Seller checks its local DB | Exact / metered / escrow |

Key point: **AccessProofs are generated by the Buyer's wallet signature and never pass through the Facilitator.**

```
Buyer, on each request:
  X-APP-Access: base64({ kind: "siwx", proof: { message, signature } })

Seller verification:
  1. ecrecover → recover the Buyer address
  2. check local DB / on-chain → confirm payment
  3. allow
```

---

## 7. Facilitator API (single entry point)

Every operation is keyed by a single offerId.

```
POST /api/v1/pay/settle                          ← generic settlement (Seller submits Offer + Mandate)

GET  /api/v1/pay/offers/{offerId}                ← query status
POST /api/v1/pay/offers/{offerId}/charge         ← subscription period charge
POST /api/v1/pay/offers/{offerId}/cancel         ← cancel (subscription/channel/escrow)
POST /api/v1/pay/offers/{offerId}/close          ← close channel
POST /api/v1/pay/offers/{offerId}/release        ← release escrow
POST /api/v1/pay/offers/{offerId}/refund         ← refund
GET  /api/v1/pay/offers/{offerId}/charges        ← charge history
GET  /api/v1/pay/offers/{offerId}/refunds        ← refund history
```

The settle endpoint routes internally on `offer.intent.kind`:

```
Facilitator receives (offer, mandate):
  1. verify keccak256(offer) == mandate.offerRef.offerHash
  2. read offer.intent.kind → exact / metered / channel / escrow / subscription
  3. read mandate.credential.kind → eip3009 / permit2 / ...
  4. route the (intent, credential) pair to the matching handler
  5. execute settlement (on-chain)
  6. return receipt
```

---

## 8. Key differences vs. x402 / MPP

| Dimension | APP/1 (this protocol) | x402 V2 | MPP |
|---|---|---|---|
| Payment intents | 5-way tagged union | Flat scheme field | Flat scheme field |
| Refunds | ✅ Protocol-level primitive | ❌ None | ❌ None |
| Persistent access | ✅ 3 AccessProof mechanisms | ❌ Bearer token only | ❌ Session-based |
| Subscriptions | ✅ SubscriptionIntent | ❌ None | ❌ None |
| Channels / micropayments | ✅ ChannelIntent | ❌ None | ⚠️ Basic |
| Escrow | ✅ EscrowIntent | ❌ None | ❌ None |
| Intent–credential decoupling | ✅ Independent tagged unions | ❌ Coupled | ❌ Coupled |
| Stateless Seller | ✅ Buyer echoes the Offer | ⚠️ Must cache | ⚠️ Must cache |
| Unified business ID | ✅ offerId as the single key | ❌ txHash + nonce | ❌ None |

---

## 9. Protocol objects at a glance

```
PaymentOffer       Offer generated by the Seller (contains intent + signingHint)
PaymentMandate     Payment authorization signed by the Buyer (contains credential)
PaymentReceipt     Settlement result returned by the Facilitator
AccessProof        Access proof constructed by the Buyer (free access after payment)
PaymentRefund      Refund authorization initiated by the Seller
RefundReceipt      Refund execution result
```

All linked by **offerId**:

```
offerId (generated by Seller) ────────────────────
  │                                                │
  ├── PaymentOffer.offerId                         │
  ├── PaymentMandate.offerRef.offerId              │
  ├── PaymentReceipt.offerId                       │
  ├── AccessProof.offerId                          │
  ├── PaymentRefund.offerId                        │
  └── RefundReceipt.offerId                        │
                                                   │
  All Facilitator APIs: /offers/{offerId}/...  ────┘
```

---

## 10. HTTP header quick reference

| Header | Direction | Content |
|---|---|---|
| `X-APP-Offer` | Buyer → Seller | Buyer echoes the Seller's original Offer (base64) |
| `X-APP-Mandate` | Buyer → Seller | Buyer-signed authorization (base64) |
| `X-APP-Receipt` | Seller → Buyer | Settlement result (base64) |
| `X-APP-Access` | Buyer → Seller | Access proof (base64) |

The Seller does not cache Offers. The Buyer echoes back Offer + Mandate, and the Seller forwards them directly to the Facilitator.

---

## 11. Quick integration guide

### Seller (payee) in 5 steps

```
1. Register with a Facilitator and obtain an API Key
2. In the HTTP middleware:
   - No X-APP-Mandate → generate a PaymentOffer → return 402
   - X-APP-Mandate present → decode the Offer from X-APP-Offer → call Facilitator /settle
3. On successful settlement → run business logic → 200 + X-APP-Receipt
4. Verify X-APP-Access (AccessProof) on subsequent requests
5. To refund, call /offers/{offerId}/refund
```

### Buyer (payer) in 5 steps

```
1. Receive 402 + PaymentOffer
2. Read offer.intent.kind and offer.signingHint
3. Pick a credential type (eip3009 / permit2 / ...) and sign with the wallet
4. Build a PaymentMandate → retry the request with the original Offer attached
5. Receive 200 + Receipt → use an AccessProof for free subsequent access
```

---

> **Full specification**: for the complete TypeScript interface definitions, security model, and EIP-712 signing rules, see [APP-1-intent-model.md](./APP-1-intent-model.md).
