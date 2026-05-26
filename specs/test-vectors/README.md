# Cross-Implementation Test Vectors (planned)

Golden test vectors that every conforming APP implementation MUST reproduce byte-for-byte. This is how we keep the TypeScript / Go / Rust SDKs (and any third-party implementation) in sync.

## Planned structure

```
test-vectors/
├── exact/
│   ├── 001-usdc-x-layer.json          # Inputs + expected outputs
│   ├── 002-card-token.json
│   └── ...
├── metered/
│   ├── 001-ceiling-llm-call.json
│   └── ...
├── channel/
│   ├── 001-open-voucher-close.json
│   └── ...
├── escrow/
│   └── 001-task-with-evaluator.json
├── subscription/
│   └── 001-monthly-12-cycles.json
├── refund/
│   ├── 001-full.json
│   ├── 002-partial.json
│   ├── 003-prorated.json
│   └── 004-compensation.json
├── access-proof/
│   ├── 001-siwx.json
│   ├── 002-channel-voucher.json
│   └── 003-subscription-id.json
└── offer-hash/                         # keccak256 canonicalization vectors
    ├── 001-minimal.json
    └── 002-full-fields.json
```

## Vector format

Every vector is a JSON file with this shape:

```json
{
  "name": "exact / USDC on X Layer / happy path",
  "inputs": {
    "offer": { ... },
    "mandate": { ... },
    "privateKey": "0x..."           // test-only key for reproducibility
  },
  "expected": {
    "offerHash": "0x...",
    "mandateTypeHash": "0x...",
    "mandateStructHash": "0x...",
    "signedDigest": "0x...",
    "signature": "0x...",
    "receipt": { ... }
  },
  "notes": "Any human-readable context"
}
```

## Conformance

CI runs every SDK against this directory. A new wire-format feature is **not landable** without at least one positive vector here. A bug fix in canonicalization should ship with a regression vector.

## Generating new vectors

`../../scripts/gen-test-vectors.ts` (TBD) generates new vectors from spec examples. The reference TypeScript SDK is the canonical generator — Go and Rust SDKs verify against the generated outputs.
