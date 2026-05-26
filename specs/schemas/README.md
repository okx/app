# JSON Schemas (planned)

Machine-checkable schemas for every wire object in APP/1. These are the canonical type definitions — language-specific types (TypeScript / Go / Rust) are generated from these.

## Planned files

```
schemas/
├── PaymentOffer.json         Seller → Buyer (in 402 response)
├── PaymentMandate.json       Buyer → Seller → Facilitator
├── PaymentReceipt.json       Facilitator → Seller → Buyer
├── AccessProof.json          Buyer → Seller (post-payment access)
├── PaymentRefund.json        Seller → Facilitator
├── RefundReceipt.json        Facilitator → Seller → Buyer
├── intents/
│   ├── ExactIntent.json
│   ├── MeteredIntent.json
│   ├── ChannelIntent.json
│   ├── EscrowIntent.json
│   └── SubscriptionIntent.json
├── credentials/
│   ├── Eip3009Credential.json
│   ├── Permit2Credential.json
│   ├── Permit2BatchCredential.json
│   ├── ChannelVoucherCredential.json
│   ├── SiwxCredential.json
│   └── CardTokenCredential.json
└── facilitator-openapi.yaml  Full Facilitator HTTP API
```

## Source of truth

The TypeScript definitions in [`specs/APP-1-intent-model.md`](../APP-1-intent-model.md) sections 3.0–3.5 and 4–5 are the source of truth. When schemas are added here, they MUST be derived from those definitions and any drift is a bug against this directory, not the spec.

## Validation in CI

Once populated, CI will run schema validation against every example in `examples/` and against the test vectors in `../test-vectors/`. New schemas need to ship with at least one positive and one negative example.
