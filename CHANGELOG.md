# Changelog

All notable changes to the APP protocol and reference implementations are documented here.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/). Protocol-level changes follow [semantic versioning at the wire-format boundary](./docs/governance/versioning.md): MAJOR.MINOR.PATCH on the **spec**, independent of SDK/library versions.

## [Unreleased]

### Protocol (APP/1 draft)
- **Removed** the optional Seller signature on `PaymentOffer` — Buyer-side tampering is prevented by the `offerHash` binding, Seller-side config validation of the returned Offer, and credential-level payee/amount locks; Offer authenticity for the Buyer relies on transport security (HTTPS)
- **Removed** the optional Buyer `mandateSignature` on `PaymentMandate` — the wallet signature inside `credential` is the sole authorization; the `MandateBinding` witness (or EIP-3009 nonce derivation from `offerHash`) is now **mandatory**
- Initial draft of the 5-intent model (exact / metered / channel / escrow / subscription)
- Initial draft of 5-credential model (eip3009 / permit2 / permit2-batch / channel-voucher / siwx)
- Refund protocol (4 refund intents × 2 refund credentials)
- AccessProof (3 proof modes: subscription-id / channel-id / siwx)
- Facilitator unified API keyed by `offerId`

### Repository
- Monorepo scaffolding established (specs / docs / typescript / go / rust / contracts / facilitator / examples)
- Migrated design docs:
  - `specs/APP-1-overview.md` — protocol overview
  - `specs/APP-1-intent-model.md` — normative spec (draft)

### Not yet implemented
- JSON Schemas under `specs/schemas/`
- EIP-712 type definitions under `specs/eip712/`
- Test vectors under `specs/test-vectors/`
- Any SDK code
- Reference contracts
- Reference Facilitator

---

> Versioning starts at the first tagged release. Until then, everything is `Unreleased`.
