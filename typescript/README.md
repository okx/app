# TypeScript Seller SDK

The implemented ESM package is `@okxweb3/app-sdk` in `packages/app-sdk`.
It exposes Seller charge/upto/session/subscription/refund, canonical Payment HTTP transport,
Facilitator adapters, EIP-712 utilities, Access authorization and state-store interfaces.
Future Buyer/framework/package splits in draft documents are not published packages.

## Build and test

Use maintained Node.js 22 and pnpm 9.0.0. Node 20 is compatibility-tested only.
From the repository root:

```bash
npm exec --yes --package=pnpm@9.0.0 -- bash scripts/ci-typescript.sh
```

The gate uses the frozen SDK lockfile, production dependency advisories, typecheck and SDK
build/tests. No credential file or wallet is loaded. For a manual
SDK-only iteration inside `typescript`, use `pnpm install --frozen-lockfile --ignore-scripts`,
`pnpm --filter @okxweb3/app-sdk typecheck`, and `pnpm --filter @okxweb3/app-sdk test`.

## Payment integration

Import the actual package from source/workspace builds, not draft `@app-protocol/*` names.
Inject your authenticated `AppSaApiClient`, stable challenge key and durable atomic OfferStore.
Explicit active/rotation keys must be non-empty strings or byte arrays; blank strings and
empty byte arrays fail at startup. Valid keys are not trimmed or rewritten.
The following assumes those application-owned dependencies are already initialized:

```ts
import { App, charge } from "@okxweb3/app-sdk";

const app = App.create({
  realm: sellerRealm,
  methods: [charge({ saClient })],
  secretKey: challengeSecret,
  store: durableOfferStore,
});
const paidResource = app.charge({
  amount: "1", currency: token, recipient: trustedMerchant, chainId,
});

async function handle(request: Request): Promise<Response> {
  const result = await paidResource(request);
  if (result.status === 402) return result.challenge;
  if (result.receipt.status !== "success") return result.withReceipt(new Response(null));
  return result.withReceipt(Response.json({ data: "protected resource" }));
}
```

Choose an application price in atomic units; the example's `1` is not a product default.
Protected business work must start only after Receipt success. Charge/upto are prepaid:
a later business failure does not undo the payment or automatically refund it. Upto rejects
nonpositive actual amounts and settles a positive actual amount within the signed ceiling.
Quote TTL defaults to 30,000 seconds; it does not extend any signed deadline.

## Subscription Access

Both merchant arguments below are **required**. They must come from trusted Seller/route
configuration, not the proof, request body, resolved entitlement or buyer-list data.
`getOffer` is required because payer/subId/paid state alone do not establish Seller ownership.

```ts
import { authorizeAccessProof, createFacilitatorAccessResolver } from "@okxweb3/app-sdk";

const resolve = createFacilitatorAccessResolver({
  client: saClient, merchant: trustedMerchant, chainId, currency: token,
});

async function subscriptionResource(request: Request): Promise<Response> {
  const proof = request.headers.get("APP-Access");
  if (!proof) return Response.json({ error: "access_required" }, { status: 401 });
  try {
    const entitlement = await authorizeAccessProof(proof, {
      resolve, expectedMerchant: trustedMerchant,
      expectedPlanId: configuredPlanId, expectedTier: configuredTier,
    });
    return Response.json({ data: "protected resource", subId: entitlement.subId });
  } catch {
    // No business content or purchase challenge on a rejected/unavailable entitlement.
    return Response.json({ error: "access_denied" }, { status: 403 });
  }
}
```

Custom resolvers must return actual ownership and authoritative paid-period facts. Copying
`trustedMerchant` into a row without first checking the real offer is not ownership verification.
A canceled-but-paid current period can still authorize; `active=true` alone cannot.

## Release boundaries

- The [root profile](../README.md#protocol-profile) describes implemented wire behavior;
  draft specs are not full conformance claims. Zod schemas use Zod 4; consumers of exported
  schema types must use its compatible APIs. Unknown fields remain closed where declared.
- Keep original attempts, operation IDs, hashes, watermarks and schedules in durable atomic
  stores. Accepted pending recovery is read-only. First-response-loss and multi-instance
  exactly-once execution are not fully implemented by the default in-memory store.
- Subscription renewal/cancel/refund are trusted Seller operations. Do not expose a Buyer
  HTTP CHARGE route. CHANGE combinations and buyer-wide automatic scheduling are experimental,
  outside this beta's verified support profile; no new certification is implied.
- [Crypto/wire regression tests](packages/app-sdk/tests/) are present. The
  [implemented Seller wire reference](../specs/README.md) identifies the source codecs;
  this edition does not supply a separate golden-vector corpus.

See [SECURITY.md](../SECURITY.md) for safe integration and private-reporting boundaries.
