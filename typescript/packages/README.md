# TypeScript Packages

Each subdirectory here is a publishable package under the `@app-protocol/*` scope. None of them are implemented yet — this file lists the planned shape so contributors know where things will go.

| Path | Package | Role |
|---|---|---|
| `app-types/` | `@app-protocol/types` | Pure types (no runtime) |
| `app-core/` | `@app-protocol/core` | Canonicalization + EIP-712 + hashing |
| `app-buyer/` | `@app-protocol/buyer` | Buyer-side message construction & signing |
| `app-seller/` | `@app-protocol/seller` | Seller-side offer building & access verification |
| `app-facilitator-client/` | `@app-protocol/facilitator-client` | Typed Facilitator HTTP client |
| `app-express/` | `@app-protocol/express` | Express middleware |
| `app-hono/` | `@app-protocol/hono` | Hono middleware |
| `app-next/` | `@app-protocol/next` | Next.js App Router middleware |
| `app-fetch/` | `@app-protocol/fetch` | `fetch()` wrapper for Buyers |
| `app-axios/` | `@app-protocol/axios` | Axios response interceptor |

Dependencies flow downward only:

```
types  ←  core  ←  buyer / seller / facilitator-client
                        ↑                ↑
                        └── fetch / axios / express / hono / next
```

When implementing a package, the file layout is:

```
<pkg>/
├── package.json
├── tsconfig.json     (extends ../../tsconfig.base.json)
├── src/
│   └── index.ts
└── test/
    └── *.test.ts
```
