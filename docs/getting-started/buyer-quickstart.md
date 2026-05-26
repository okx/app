# Buyer Quickstart

> **Status:** outline only. SDK not yet implemented.

A **Buyer** is whoever holds the wallet (or card) and pays for the resource. Most often this is an AI Agent making programmatic calls, but it can also be a normal user-facing app.

## Five steps

1. Send the initial request without payment.
2. Receive `402 Payment Required` with a `PaymentOffer` in the body / headers.
3. Inspect `offer.intent.kind` (exact / metered / channel / escrow / subscription) and `offer.signingHint.credentialTypes` (which credentials the Seller accepts).
4. Pick a credential, sign a `PaymentMandate`, retry the request with `X-APP-Mandate` + `X-APP-Offer` headers.
5. Receive `200 OK` + body + `X-APP-Receipt`. Cache the `offerId` for subsequent `AccessProof` use.

## With fetch-style SDK (TypeScript)

```ts
import { withAppPayment } from "@app-protocol/fetch";

const fetch = withAppPayment(globalThis.fetch, {
  signer: yourEthersSigner,            // EOA wallet for on-chain credentials
  cardToken: process.env.CARD_TOKEN,   // optional, for card-token credential
  prefer: ["eip3009", "permit2", "card-token"],
});

const res = await fetch("https://api.example.com/data");
const data = await res.json();
```

The wrapper handles the 402 → sign → retry loop transparently.

## Axios variant

```ts
import axios from "axios";
import { appPaymentInterceptor } from "@app-protocol/axios";

axios.interceptors.response.use(...appPaymentInterceptor({ signer, prefer: [...] }));
```

## Manual flow (no SDK)

If you want to handle it yourself:

```ts
// 1. Initial request
let res = await fetch(url);
if (res.status !== 402) { /* normal response */ }

// 2. Parse the offer
const offer = parseOffer(res);  // from body or X-APP-Offer header

// 3. Build and sign a mandate
const mandate = await signMandate(offer, signer, { credentialKind: "eip3009" });

// 4. Retry
res = await fetch(url, {
  headers: {
    "X-APP-Offer":   base64(canonicalJson(offer)),
    "X-APP-Mandate": base64(canonicalJson(mandate)),
  },
});

// 5. Use the receipt
const receipt = parseReceipt(res.headers.get("X-APP-Receipt"));
```

## Subsequent access

For the lifetime of your access (one-shot, channel, subscription, etc.), attach an `X-APP-Access` proof to skip re-payment:

```ts
const proof = await buildAccessProof(offerId, signer, { kind: "siwx" });
const res = await fetch(url, {
  headers: { "X-APP-Access": base64(canonicalJson(proof)) },
});
```

## Next steps

- [`../concepts/credentials.md`](../concepts/credentials.md) — picking a credential
- [`../concepts/access-proof.md`](../concepts/access-proof.md) — picking an AccessProof mode
- [`../../specs/APP-1-intent-model.md`](../../specs/APP-1-intent-model.md) §3-4 — full message reference
