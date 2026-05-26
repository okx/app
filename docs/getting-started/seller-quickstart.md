# Seller Quickstart

> **Status:** outline only. SDK not yet implemented. This document tracks the planned shape of the integration; once the SDK ships, code blocks will become runnable.

A **Seller** is an HTTP service (or another Agent) that wants to charge for a resource. Integration is five steps.

## 1. Register with a Facilitator

You need an API key from at least one Facilitator. The Facilitator is who actually moves the money (on-chain settlement, card-network charging, etc.); the Seller stays out of that path.

```
POST https://facilitator.example.com/api/v1/sellers
→ returns { sellerId, apiKey }
```

## 2. Wire up middleware

Pick the framework binding for your stack:

| Stack | Package |
|---|---|
| Express | `@app-protocol/express` |
| Hono | `@app-protocol/hono` |
| Next.js (App Router) | `@app-protocol/next` |
| Gin (Go) | `github.com/app-protocol/app/go/ginmw` |
| Echo (Go) | `github.com/app-protocol/app/go/echomw` |
| Axum (Rust) | `app-axum` |

Pseudo-code (Express):

```ts
import { appPayment } from "@app-protocol/express";

app.get(
  "/api/data",
  appPayment({
    facilitatorUrl: process.env.FACILITATOR_URL,
    sellerApiKey: process.env.SELLER_API_KEY,
    offer: (req) => ({
      kind: "exact",
      asset: { chain: "eip155:196", token: "0x...USDC" },
      amount: "1000000",  // $1 with 6 decimals
      payTo: "0xYourTreasury",
    }),
  }),
  (req, res) => {
    res.json({ data: "..." });
  }
);
```

## 3. The 402 → 200 lifecycle

The middleware handles this automatically:

1. Buyer requests the resource with no `X-APP-Mandate` header.
2. Middleware generates a `PaymentOffer` and returns `402 Payment Required`.
3. Buyer signs a `PaymentMandate` and retries the request with `X-APP-Mandate` + `X-APP-Offer` headers.
4. Middleware forwards `(Offer, Mandate)` to the Facilitator's `/settle` endpoint.
5. Facilitator settles, returns a `PaymentReceipt`.
6. Middleware calls your handler, attaches `X-APP-Receipt` to the response.

**The Seller is stateless** — the Buyer echoes the original Offer back, so you don't cache anything.

## 4. Subsequent (free) access via AccessProof

After paying once, the Buyer can prove future requests with an `X-APP-Access` header (no re-payment). The middleware verifies and lets the request through. Three proof kinds:

- `siwx` — Buyer signs a CAIP-122 message; Seller looks up local payment record
- `channel-id` — Buyer attaches a channel voucher
- `subscription-id` — Buyer signs against an active on-chain subscription

## 5. Refunds

```ts
import { FacilitatorClient } from "@app-protocol/facilitator-client";

await facilitator.refund(offerId, {
  kind: "partial",
  amount: "500000",  // refund $0.50 out of $1
  reason: "service-degraded",
});
```

Four refund intents exist: `full`, `partial`, `prorated`, `compensation`. See spec §5.

## Next steps

- [`../concepts/intents.md`](../concepts/intents.md) — when to use each intent
- [`../concepts/access-proof.md`](../concepts/access-proof.md) — picking the right AccessProof mode
- [`../../specs/APP-1-intent-model.md`](../../specs/APP-1-intent-model.md) §7 — full Facilitator API surface
