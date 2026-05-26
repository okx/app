# Changelog

All notable changes to the APP protocol and reference implementations are documented here.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/). Protocol-level changes follow [semantic versioning at the wire-format boundary](./docs/governance/versioning.md): MAJOR.MINOR.PATCH on the **spec**, independent of SDK/library versions.

## [Unreleased]

### Protocol (APP/1 draft)
- Initial draft of the 5-intent model (exact / metered / channel / escrow / subscription)
- Initial draft of 6-credential model (eip3009 / permit2 / permit2-batch / channel-voucher / siwx / card-token)
- Refund protocol (4 refund intents × 3 refund credentials)
- AccessProof (3 proof modes: subscription-id / channel-id / siwx)
- Facilitator unified API keyed by `offerId`

### Repository
- Monorepo scaffolding established (specs / docs / typescript / go / rust / contracts / facilitator / examples)
- Migrated design docs:
  - `specs/APP-1-overview.md` — protocol overview
  - `specs/APP-1-intent-model.md` — normative spec (draft)
  - `docs/design-notes/constraint-model.md` — archived (constraint-based design exploration)
  - `docs/design-notes/hybrid-model.md` — archived (hybrid design exploration)
  - `docs/design-notes/x402-mpp-comparison.md` — comparison with x402 / MPP
  - `docs/design-notes/crypto-card-bridge-research.md` — research notes
  - `docs/design-notes/mastercard-payment-research.md` — research notes

### Not yet implemented
- JSON Schemas under `specs/schemas/`
- EIP-712 type definitions under `specs/eip712/`
- Test vectors under `specs/test-vectors/`
- Any SDK code
- Reference contracts
- Reference Facilitator

---

> Versioning starts at the first tagged release. Until then, everything is `Unreleased`.
