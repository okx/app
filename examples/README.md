# Examples

End-to-end runnable examples, one per intent + transport combination. None are implemented yet; this file lists the planned set.

## Planned examples

| Directory | Intent | Stack | What it shows |
|---|---|---|---|
| `exact-typescript-express/` | exact | TS + Express | Simplest possible setup: $1 to call an endpoint |
| `exact-go-gin/` | exact | Go + Gin | Same, in Go |
| `metered-typescript-llm-proxy/` | metered | TS | An LLM-proxying endpoint that bills by actual tokens consumed |
| `channel-typescript-streaming/` | channel | TS | High-frequency micropayments over a channel for a streaming API |
| `escrow-typescript-task/` | escrow | TS | Two Agents: A delegates a task to B with funds escrowed; Evaluator releases |
| `subscription-typescript-saas/` | subscription | TS | $10/mo for 12 months, charged automatically by Seller via Facilitator |
| `card-payment-typescript/` | exact | TS | The same exact-payment flow, but using a card-token credential instead of on-chain |
| `mcp-tool-with-payment/` | any | language-agnostic | An MCP tool whose call requires payment; Agent client handles the 402 |

## Anatomy of an example

Each example is self-contained and runnable:

```
<example>/
├── README.md           What it demonstrates, how to run it
├── seller/             Seller HTTP server
│   └── ...
├── buyer/              Buyer client (CLI or test script)
│   └── ...
├── facilitator/        (optional) docker-compose pointing at the reference Facilitator
└── package.json or go.mod
```

Examples depend on the SDK packages from `../typescript/` or `../go/` via workspace links, so changes to the SDKs are exercised immediately.

## Running examples in CI

Each example will have a `run.sh` that CI executes against a containerized Facilitator + anvil. Examples that don't pass CI are not landed.
