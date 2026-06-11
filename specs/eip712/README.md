# EIP-712 Typed Data Definitions

Canonical EIP-712 type definitions for every signed object in APP/1. Implementations consuming these MUST produce byte-identical `typeHash` and `structHash` values across languages.

## Files

```
eip712/
├── domain.json             EIP-712 domain templates (app / token / permit2 / channel)    ✅
├── exact.json              ExactIntent — MandateBinding (amount = amount)                 ✅
├── metered.json            MeteredIntent — MandateBinding (amount = ceiling)              ✅
├── channel.json            ChannelIntent — open (MandateBinding) + voucher                ✅
├── escrow.json             EscrowIntent — lock (release/refund: see Open items)           ✅
├── subscription.json       SubscriptionIntent — activate + per-cycle charge               ✅
├── credentials/
│   ├── eip3009.json        ERC-3009 TransferWithAuthorization                             ✅
│   ├── permit2.json        Permit2 permitWitnessTransferFrom (+ MandateBinding witness)   ✅
│   └── permit2-batch.json  Permit2 permitBatchWitnessTransferFrom (+ TermsBinding witness)✅
└── refund.json             PaymentRefund — eip3009-refund + permit2-refund                ✅
```

Files that bundle more than one signed payload (`channel`, `escrow`, `subscription`, `refund`) are a JSON object keyed by payload name (e.g. `open` / `voucher`), each value a full typed-data object. Single-payload files are a bare typed-data object as shown under "Format".

## Format

Each `.json` file follows the [EIP-712 typed structured data](https://eips.ethereum.org/EIPS/eip-712) shape:

```json
{
  "types": {
    "EIP712Domain": [...],
    "MandateBinding": [...]
  },
  "primaryType": "MandateBinding",
  "domain": { "name": "APP", "version": "1", "chainId": "...", "verifyingContract": "..." },
  "message": { ... }
}
```

The `message` field will be a worked example; implementations should test against the matching golden vector in [`../test-vectors/`](../test-vectors/).

## Domains

APP/1 signatures are **not** all produced under one domain. `domain.json` holds four templates:

- **app** — `{ name: "APP", version: "1", chainId, verifyingContract }`, the Facilitator settlement contract. Used by APP-native bindings (`MandateBinding` / `SubscriptionTermsBinding` shown standalone).
- **token** — the ERC-20's own EIP-712 domain; used by EIP-3009 `TransferWithAuthorization` (verified by the token contract).
- **permit2** — `{ name: "Permit2", chainId, verifyingContract }` (no `version`); used by permit2 / permit2-batch, with the APP binding carried as the `witness`.
- **channel** — the state-channel contract domain (`SigningHint.channelDomain`); used by channel vouchers.

Off-chain credentials that don't bind to a contract (e.g. SIWx) use a degenerate domain — see the spec for details.

## Open items (not yet specified by APP/1)

- **EIP-3009 binding** — `TransferWithAuthorization` has no native witness field. Spec §9.2 therefore requires the eip3009 path to derive the authorization `nonce` from `offerHash` (e.g. `nonce = keccak256(offerHash ‖ salt)`), with the Facilitator verifying the derivation before settlement. The exact derivation formula (salt sourcing, encoding) still needs to be pinned down (see `credentials/eip3009.json`).
- **Escrow release** — the evaluator's release authorization (§7 `evaluatorSignature`) has no defined EIP-712 struct (see `escrow.json`).
- **Canonicalization** — `offerHash = keccak256(canonical(offer))` and `termsHash = keccak256(canonicalJSON(subscriptionIntent))` depend on a JSON canonicalization scheme the spec does not define. The byte-identical cross-language requirement above cannot be met until this is pinned down (recommend RFC 8785 JCS, or hashing the EIP-712 `structHash` rather than JSON).
