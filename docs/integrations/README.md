# Framework Integration Guides

How to wire APP into common HTTP frameworks and Agent runtimes. Each guide is a working recipe; for the protocol details, see the [concepts](../concepts/) and the [spec](../../specs/APP-1-intent-model.md).

## Planned

| Guide | Language | Status |
|---|---|---|
| Express | TypeScript | planned |
| Hono | TypeScript | planned |
| Next.js (App Router) | TypeScript | planned |
| Fastify | TypeScript | planned |
| Gin | Go | planned |
| Echo | Go | planned |
| Axum | Rust | planned |
| Actix Web | Rust | planned |
| **MCP (Model Context Protocol)** | language-agnostic | planned — for AI Agents calling APP-enabled tools |
| LangChain tool wrapper | Python / TS | planned |

## Integration pattern

Every binding implements the same shape:

```
Seller-side:
  - middleware that intercepts the request
  - if no Mandate header → generate Offer → 402
  - if Mandate header → forward to Facilitator /settle → on success, hand off to user handler

Buyer-side:
  - HTTP client wrapper / interceptor
  - if response 402 → sign Mandate → retry once
  - on success → cache offerId for future AccessProof requests
```

The middleware and the client wrapper share a **core** package (`@app-protocol/core` / `app-core`) that does the message canonicalization, EIP-712 hashing, and offerHash binding. Framework bindings are thin adapters.
