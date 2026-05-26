# TypeScript SDK (planned)

pnpm-managed monorepo containing the TypeScript reference implementation of APP.

## Planned packages

```
typescript/packages/
├── app-types/              @app-protocol/types
│       Pure type definitions generated from specs/schemas/. No runtime code.
│
├── app-core/               @app-protocol/core
│       Canonicalization, EIP-712 hashing, offerHash computation. The
│       crypto/serialization primitives that every other package depends on.
│
├── app-buyer/              @app-protocol/buyer
│       Buyer-side high-level API: parse Offer → sign Mandate → build AccessProof.
│
├── app-seller/             @app-protocol/seller
│       Seller-side high-level API: build Offer → forward (Offer, Mandate) to
│       Facilitator → verify AccessProof.
│
├── app-facilitator-client/ @app-protocol/facilitator-client
│       Typed HTTP client for the Facilitator API (/settle, /charge, /refund, ...).
│
├── app-express/            @app-protocol/express
│       Express middleware. Thin wrapper over app-seller.
│
├── app-hono/               @app-protocol/hono
│       Hono middleware.
│
├── app-next/               @app-protocol/next
│       Next.js App Router middleware.
│
├── app-fetch/              @app-protocol/fetch
│       fetch() wrapper for Buyers. Handles 402 → sign → retry transparently.
│
└── app-axios/              @app-protocol/axios
        Axios response interceptor. Same job as app-fetch for axios users.
```

## Setup (once code exists)

```bash
pnpm install
pnpm -r build
pnpm -r test
```

## Conventions

- ESM-only (`"type": "module"`)
- TypeScript strict mode
- All packages publish their own types (no separate `@types/...`)
- The shared `tsconfig.base.json` is the only place compiler options live; package configs extend it.
- Test vectors live in [`../specs/test-vectors/`](../specs/test-vectors/) and are consumed by `app-core`'s test suite.

## Spec version

Every package's `package.json` carries an `appProtocolSpec` field naming the spec version it targets (e.g. `"APP/1"`). Cross-version interop within a major is required; across majors is not.
