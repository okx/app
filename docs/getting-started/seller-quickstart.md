# Seller quickstart

This checkout contains the TypeScript and Java Seller SDKs. Start with the maintained
[root implementation profile](../../README.md#protocol-profile), then use the language guide:

- [TypeScript: source build, charge and subscription Access](../../typescript/README.md)
- [Java: modules, Jakarta binding, lifecycle and Access](../../java/README.md)
- [Source-only verification commands](../../README.md#build-and-test-from-source)
- [Security and application responsibilities](../../SECURITY.md)

The HTTP exchange uses `WWW-Authenticate: Payment`, `Authorization: Payment`,
`Payment-Receipt` and `APP-Access`. It is not the draft `X-APP-*` exchange;
legacy Java headers are deprecated compatibility, not the new integration path.

```text
resource request -> 402 challenge -> original challenge + Buyer credential
                 -> route/economics/authentication -> verify/settle
                    +-- success -> protected work -> Receipt
                    +-- pending -> persist evidence -> same-operation read-only recovery
                    +-- failure -> no protected content
```

The Seller is **stateful**: provide durable atomic stores and a stable challenge key.
An explicitly empty challenge key is invalid. Charge/upto are prepaid; a later business
failure does not automatically refund a successful payment.

Subscription Access additionally requires actual Seller ownership, payer/subId, product
policy and a currently paid period. Signature or `active=true` alone is insufficient.
Follow the language guide rather than adding a permissive proof callback.

The [Seller wire reference](../../specs/README.md) maps the implemented profile to
the actual SDK codecs. Use your own framework adapter; this source edition does not
include separate Express, Hono or Next.js packages.
