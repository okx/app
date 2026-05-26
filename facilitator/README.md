# Reference Facilitator (planned)

A runnable reference Facilitator. The Facilitator is the service that actually moves money — submits on-chain transactions, charges cards, and returns receipts. Sellers and Buyers never touch the chain directly; the Facilitator does it for them.

Operating a Facilitator is the role that **earns** the protocol fee (`feeBps` on each Offer).

## Planned layout (Go)

```
facilitator/
├── go.mod
├── cmd/
│   └── facilitator/
│       └── main.go            HTTP server entrypoint
├── internal/
│   ├── api/
│   │   └── handlers/          HTTP handlers (per route)
│   ├── settle/
│   │   ├── router.go          Routes (intent, credential) → handler
│   │   ├── exact/             Exact-intent handlers per credential
│   │   ├── metered/
│   │   ├── channel/
│   │   ├── escrow/
│   │   └── subscription/
│   ├── chain/
│   │   ├── eip3009.go         EIP-3009 transferWithAuthorization submission
│   │   ├── permit2.go         Permit2 settlement
│   │   └── reorg.go           Confirmation tracking
│   ├── card/
│   │   ├── lithic.go          Lithic adapter (card-token)
│   │   └── marqeta.go         Marqeta adapter
│   ├── store/
│   │   ├── offers.go          offerId → state
│   │   ├── charges.go         per-cycle charges
│   │   └── refunds.go
│   └── config/
└── deploy/
    ├── Dockerfile
    └── compose.yaml           Local dev stack (Postgres + anvil + facilitator)
```

## Run (once code exists)

```bash
cd facilitator
docker compose -f deploy/compose.yaml up   # postgres + anvil + facilitator
```

## API

See [`../docs/getting-started/facilitator-quickstart.md`](../docs/getting-started/facilitator-quickstart.md) and [`../specs/APP-1-intent-model.md`](../specs/APP-1-intent-model.md) §7.

## What this is not

The reference Facilitator is **not** intended for production traffic at scale. It exists to:

1. Validate that the spec is implementable as written.
2. Be a known-good peer for SDK tests.
3. Give would-be Facilitator operators a working starting point.

Production deployments will diverge — particularly around hot-wallet management, PCI scope, and high-availability storage.
