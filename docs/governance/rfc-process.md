# RFC Process

Protocol changes go through a lightweight RFC process. This keeps the spec stable enough that implementers can trust it, while still leaving room for the protocol to evolve.

## When you need an RFC

You need one for any change to:

- Wire format (`PaymentOffer` / `PaymentMandate` / `PaymentReceipt` / `AccessProof` / `PaymentRefund` / `RefundReceipt` shape)
- Canonicalization rules (how messages get hashed)
- EIP-712 type definitions
- Facilitator HTTP API surface
- Security-model assumptions

You **don't** need one for:

- Documentation improvements
- New examples
- SDK API ergonomics (those have their own per-package review)
- Bug fixes in reference implementations that don't change wire behavior

## The process

### 1. Issue (discussion)

Open a GitHub issue titled `RFC: <name>`. Use the RFC issue template. Include:

- **Problem** — what's broken or missing today, with a concrete scenario
- **Proposal** — your suggested change, as concretely as possible
- **Alternatives** — what else you considered, why you rejected each
- **Compatibility** — does this break existing implementations? If yes, you're proposing a major version bump

Expect questions. The conversation is the point — don't bring a finished spec PR yet.

### 2. PR (drafting)

When discussion has converged, open a PR against `specs/` that:

- Updates `APP-1-intent-model.md` (or starts `APP-2-intent-model.md` if breaking)
- Updates or adds JSON Schemas in `specs/schemas/`
- Adds at least one positive test vector in `specs/test-vectors/`
- Updates `CHANGELOG.md`
- Links back to the RFC issue

### 3. Review

Two maintainer approvals are required, plus sign-off from at least **one independent implementer** — someone who has read the change end-to-end and is willing to vouch that it's implementable.

Security-impacting changes additionally require sign-off from the security maintainer.

### 4. Merge

Once merged, the change is live on `main` but the version isn't released until a `v<n>.<n>.<n>-spec` tag is cut. Multiple RFCs can land before the next tag.

## Examples

A good RFC is small and obvious in hindsight. A few hypothetical examples:

- *RFC: allow multiple chains in a single PaymentOffer* — touches `PaymentOffer.network` field, additive (minor bump)
- *RFC: add `dispute` resolution flow* — new message type, new Facilitator endpoint, additive (minor bump)
- *RFC: switch offer canonicalization from JCS to CBOR* — wire-format break (major bump, APP/2)

## Pre-RFC: napkin sketches

If you're not sure whether something is worth an RFC, open a discussion (not an issue) first. The maintainer team will either point you at an existing thread or invite you to write up an RFC.
