# Implemented APP/1 Seller wire reference

This is the integration profile implemented by this TS/Java source edition,
not the complete APP protocol specification. Use the published SDK codecs and
contract-specific typed-data builders, not a hand-assembled mandate or signature.
The Facilitator client is included; the Facilitator service and deployed
contracts are not supplied by this repository.

| Exchange | What the Seller does |
|---|---|
| Request without a payment credential | On a payment route, the SDK issues HTTP `402` with `WWW-Authenticate: Payment`. The challenge carries `id`, `realm`, `protocol=app/1`, `method=evm`, `intent`, `expires`, `opaque` and an encoded `request` with Seller terms. |
| Request with a payment credential | The Buyer sends the SDK-compatible `Authorization: Payment` envelope to the original resource. The Seller verifies the original quote, credential, route and operation. Do not alter the signed amount, domain, nonce, terms or authorization header. |
| Receipt | `Payment-Receipt` describes a specific operation. Treat only terminal `success` as settled; pending outcomes require read-only reconciliation of the same operation. HTTP success or a different operation's hash is not settlement evidence. |
| Subscription access | Verify `APP-Access` separately from payment. Bind the proof to the actual Seller, Buyer, current product policy and authoritative paid window. An invalid/missing proof or unavailable status does not authorize another charge. |

Wire intents are `charge`, `upto`, `session` and `subscription`. Refund is a
Seller-only operation tied to an original order, not a new Buyer purchase.
The TS and Java adapters call the authenticated Facilitator API under
`/api/v6/pay/app/v1`; do not copy Seller credentials to clients.

- **Charge:** charge the exact Seller price, then deliver. Signing variants
  depend on the SDK and Facilitator capability response. Do not treat the amount as
  a spend cap or accept a different value as an exact payment.
- **Upto:** verify the signed ceiling before measuring work and settle the actual
  amount, subject to that ceiling. Charge and upto are prepaid; fulfillment failure
  after settlement does not itself refund the payment.
- **Session:** retain the original channel identity across open, top-up, voucher,
  settlement and close. A voucher is a cumulative off-chain authorization, not a
  fresh transfer on every resource call. Use the appropriate close operation.
- **Subscription:** signed terms bind the plan economics and their Permit2 allowance
  authorization. Due renewal is a trusted Seller operation, not a Buyer route.

## Facilitator errors

Both SDKs use recognized APP/1 reason codes as the public message for failed
verification and settlement. For example, a verification failure with reason
`signature_invalid` exposes `signature_invalid` even if the upstream response
includes a detailed explanation. A rejected verification without a recognized
reason falls back to `invalid_params`. Failed receipts without a recognized
reason use `internal_error`. Use the reason to choose a localized message.

The Java HTTP adapter also retains registered Java codes alongside `reason`
and `retriable`. A retry hint never authorizes repeating a payment whose
outcome is unknown. Reconcile that operation with a read-only query.

## Signing and encoding

The actual codecs and type definitions are in the
[TS schemas](../typescript/packages/app-sdk/src/schemas/),
[TS EIP-712 helpers](../typescript/packages/app-sdk/src/core/eip712/),
[Java canonical HTTP codec](../java/app-transport-jakarta/src/main/java/com/okx/app/transport/jakarta/CanonicalAppCodec.java)
and [Java crypto module](../java/app-crypto/src/main/java/com/okx/app/crypto/).
Read these with the [Seller quickstart](../docs/getting-started/seller-quickstart.md).
Java's deprecated `X-APP-*` headers are migration compatibility only.
