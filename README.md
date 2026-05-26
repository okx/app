# APP — App Payment Protocol

> One line: **Let AI Agents and HTTP services settle payments automatically — on-chain stablecoins or card networks — through one unified protocol.**

[![License](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](./LICENSE)
[![Spec Status](https://img.shields.io/badge/spec-draft-orange.svg)](./specs/APP-1-intent-model.md)
[![Version](https://img.shields.io/badge/version-1.0.0--draft-lightgrey.svg)](./CHANGELOG.md)

---

## What is APP?

APP (App Payment Protocol) is an open standard that lets a **Buyer** (often an AI Agent) pay a **Seller** (an HTTP service or another Agent) over either:

- on-chain ERC-20 transfers (USDC / USDT / any token), or
- card networks (Mastercard / Visa) via a card-token credential

…through a single unified HTTP flow built on the long-dormant `402 Payment Required` status code.

```
┌──────────────────────────────────────────────────┐
│              APP Payment Protocol                 │
│                                                    │
│  5 intents × 6 credentials = unified protocol     │
│                                                    │
│  Intents:     exact │ metered │ channel │ escrow │ subscription
│  Credentials: EIP-3009 │ Permit2 │ Channel-Voucher │ Permit2-Batch │ SIWx │ Card-Token
│  Rails:       on-chain ERC-20  ─┐
│                                 ├─ Facilitator routes
│               Mastercard/Visa ─┘
└──────────────────────────────────────────────────┘
```

Read the [protocol overview](./specs/APP-1-overview.md) for the full picture, or jump to the [normative spec](./specs/APP-1-intent-model.md).

## Why APP?

APP exists to make M2M and A2A payment a first-class concept on the web, with one wire format covering:

- **Five payment intents, all first-class** — `exact`, `metered`, `channel`, `escrow`, and `subscription` are tagged unions with their own field sets. Pick the shape that matches the business; don't shoehorn everything into "pay $X."
- **Card-network rails alongside on-chain rails** — the same `PaymentOffer` can be settled in USDC on an EVM chain or as a Mastercard MIT charge. The Seller doesn't need to know which.
- **Refunds as a protocol primitive** — four refund intents (`full` / `partial` / `prorated` / `compensation`), executed through the same Facilitator that took payment, keyed by the same `offerId`.
- **Continued access after payment** — `AccessProof` lets a paid Buyer keep using the resource without re-paying. Three proof modes (`siwx` / `channel-id` / `subscription-id`) cover one-shot, channel, and subscription scenarios respectively.
- **Stateless Sellers** — the Buyer echoes the original Offer back with the signed Mandate, so the Seller never has to cache pending offers.
- **One `offerId` across the lifecycle** — settle, charge cycles, refunds, cancellations, and access proofs all key on the same identifier. No more hunting through transaction hashes to reconcile.

## The 5 Payment Intents

| Intent | Use case | Example |
|---|---|---|
| **Exact** | Fixed-price one-shot call | "Pay $1 to call this API" |
| **Metered** | Pay by usage, sign a ceiling | "Up to $5 for an LLM call, pay actual" |
| **Channel** | High-frequency micropayments | "Open a $10 channel, sign vouchers per call" |
| **Escrow** | Delegated task, evaluator-gated | "Lock $100, release on Evaluator approval" |
| **Subscription** | Recurring charges | "Pay $10/mo for 12 months via Permit2" |

## Repository layout

```
.
├── specs/                  Normative protocol specifications
│   ├── APP-1-overview.md       Protocol overview (start here)
│   ├── APP-1-intent-model.md   The normative spec (v1.0.0-draft)
│   ├── schemas/                JSON Schemas / OpenAPI
│   ├── eip712/                 EIP-712 typed-data definitions
│   └── test-vectors/           Cross-implementation golden vectors
│
├── docs/                   Non-normative documentation
│   ├── getting-started/        Quickstarts for Seller / Buyer / Facilitator
│   ├── concepts/               Deep dives (intents, credentials, AccessProof, security)
│   ├── integrations/           Framework guides (Express / Gin / Axum / MCP)
│   ├── design-notes/           Archived design explorations + research
│   └── governance/             Versioning policy, RFC process
│
├── typescript/             TypeScript packages (pnpm workspace)
│   └── packages/               @app-protocol/{types,core,buyer,seller,...}
│
├── go/                     Go modules (go.work)
│
├── rust/                   Rust crates (Cargo workspace)
│
├── contracts/              On-chain reference contracts (Channel / Escrow / Subscription)
│
├── facilitator/            Reference Facilitator implementation
│
├── examples/               End-to-end runnable examples per intent
│
└── scripts/                Cross-cutting build / test-vector tooling
```

## Quick start

The protocol is currently in **draft**; SDK packages are scaffolded but not yet implemented. To get involved today:

1. **Read the [Overview](./specs/APP-1-overview.md)** — 15-minute introduction.
2. **Read the [Intent Model spec](./specs/APP-1-intent-model.md)** — the normative reference.
3. **Browse [design-notes](./docs/design-notes/)** — context on rejected alternatives.
4. **Open an issue or RFC** — see [CONTRIBUTING.md](./CONTRIBUTING.md).

## Versioning

This repository contains version **APP/1** of the protocol. Breaking changes will produce **APP/2** — APP/1 implementations are not expected to remain wire-compatible across major versions. See [`docs/governance/versioning.md`](./docs/governance/versioning.md).

## Status

| Component | Status |
|---|---|
| Protocol spec (APP/1) | 🟡 draft — feedback wanted |
| JSON Schemas | ⚪ planned |
| EIP-712 type definitions | ⚪ planned |
| Test vectors | ⚪ planned |
| TypeScript SDK | ⚪ scaffolded |
| Go SDK | ⚪ scaffolded |
| Rust SDK | ⚪ scaffolded |
| Reference Facilitator | ⚪ scaffolded |
| Reference contracts | ⚪ scaffolded |

## Contributing

We welcome implementations, security review, and protocol feedback. See [CONTRIBUTING.md](./CONTRIBUTING.md) and [SECURITY.md](./SECURITY.md).

## License

Apache License 2.0 — see [LICENSE](./LICENSE).

The Apache 2.0 license is used to provide an explicit patent grant, which is important for an interoperable payment protocol.
