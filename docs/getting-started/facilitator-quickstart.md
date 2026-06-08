# Facilitator Quickstart

> **Status:** outline only. Reference Facilitator not yet implemented.

A **Facilitator** is the service that actually settles payments — it submits on-chain transactions, manages channel/escrow/subscription state, and returns receipts. Running one means:

- Holding hot wallets (gas funds)
- Watching the chain for confirmations
- Exposing a stable HTTP API to Sellers
- Earning per-settlement fees via the `feeBps` field on each Offer

You probably don't need to run one — you can use someone else's. But if you do:

## Architecture (planned)

```
Seller → POST /api/v1/pay/settle           ┐
       → POST /api/v1/pay/offers/{id}/...  │
                                            │
                                            ▼
                      ┌────────────────────────────┐
                      │       Facilitator          │
                      │                            │
                      │  1. verify(offer, mandate) │
                      │  2. route by intent kind   │
                      │  3. route by credential    │
                      │  4. submit settlement      │
                      │  5. return receipt         │
                      └────────────┬───────────────┘
                                   │
                  ┌────────────────┴────────────────┐
                  ▼                                 ▼
            EVM chain RPC                        DB / KV
            (Alchemy/Infura)                     (state)
```

## API surface

All routes are keyed by `offerId`:

```
POST /api/v1/pay/settle                          generic settle (intent-routed)

GET  /api/v1/pay/offers/{offerId}                read state
POST /api/v1/pay/offers/{offerId}/charge         subscription cycle charge
POST /api/v1/pay/offers/{offerId}/cancel         cancel subscription/channel/escrow
POST /api/v1/pay/offers/{offerId}/close          close channel
POST /api/v1/pay/offers/{offerId}/release        release escrow funds
POST /api/v1/pay/offers/{offerId}/refund         refund (full/partial/prorated/compensation)
GET  /api/v1/pay/offers/{offerId}/charges        charge history
GET  /api/v1/pay/offers/{offerId}/refunds        refund history
```

Full schema: see [`../../specs/APP-1-intent-model.md`](../../specs/APP-1-intent-model.md) §7.

## Reference implementation (planned)

```
facilitator/
├── cmd/facilitator/      HTTP entrypoint
└── internal/
    ├── settle/           /settle handler + intent routing
    ├── handlers/         one handler per (intent × credential) combination
    ├── chain/            on-chain settlement (EIP-3009 / Permit2)
    └── store/            offer / charge / refund persistence
```

## Operational concerns

- **Hot wallet management** — submitting EIP-3009 / Permit2 transactions requires gas. Track per-chain balances and alert when low.
- **Chain reorg handling** — receipts MUST NOT be issued until the configured confirmation depth.
- **Fee collection** — `feeBps` is taken out of each settlement. Where the fee accrues (operator wallet, treasury contract) is operator policy.

## Next steps

- [`../concepts/security-model.md`](../concepts/security-model.md) — what attacks the Facilitator must defend against
- [`../../specs/APP-1-intent-model.md`](../../specs/APP-1-intent-model.md) §9 — threat model
