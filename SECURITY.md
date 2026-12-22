# Security and integration policy

## Private reporting

A dedicated public security email and response SLA have **not** been designated for this
source-only beta. No placeholder address is a monitored channel. Maintainers must configure
and publish a private reporting channel when setting up public hosting. This repository does
not claim that a host's private-vulnerability feature is enabled.

Do not post keys, API credentials, Authorization headers, signatures, exploit details or customer
data in public issues. Use the host's private/confidential reporting mechanism **if available and
enabled**; otherwise ask maintainers to establish a private channel using a non-sensitive message.
Once a private channel exists, include the affected commit, component and sanitized impact.
No fixed acknowledgement or remediation deadline is promised.

## Supported release boundary

This is a TS/Java Seller SDK source beta, not a production deployment or full APP draft
conformance claim. Other language SDKs, Facilitator/contract implementations and Buyer
wallet software are not shipped. Follow the [implemented profile](README.md#protocol-profile).

## APP-Access is an authorization decision

A valid EIP-191 signature proves payer control, not entitlement to the current Seller's product.
Resolve paid state and actual ownership from trusted authoritative data. Do not fill an
entitlement's merchant from configuration **unless actual offer ownership was first checked**.

- TS requires trusted `expectedMerchant` in `authorizeAccessProof` and trusted `merchant` in
  `createFacilitatorAccessResolver`. Missing/malformed values fail closed. The helper obtains
  the actual recipient from `getOffer`, not the buyer-list row or client input.
- Java `SubscriptionAccessAuthorizer` always binds the resolved merchant to the current
  `ProtectedRoute.offer().payee()`. Even a permissive custom policy cannot disable this;
  a missing route or missing owner fails closed.
- Apply plan/tier/resource restrictions too. A paid cheaper plan does not authorize a more
  privileged resource. Java's mandatory `EntitlementPolicy` handles these product restrictions.
- Check original payer/subId, proof timestamp/signature, and
  `lastChargedPeriod >= elapsedPeriods > 0`. A canceled subscription keeps its already-paid
  window. Invalid proof/authority outages must not issue a new purchase quote.

Integration examples: [TS](typescript/README.md#subscription-access),
[Java](java/README.md#subscription-access).

## Payment and operator boundaries

Exact and metered are prepaid: a successful payment is not automatically reversed if the
business handler fails. Applications own fulfillment recovery and explicit refunds.
Persist original operation/credential binding, accepted Receipt/hash, channel watermarks and
subscription schedules. Use stable/rotatable challenge keys and durable atomic stores.
TS startup rejects missing production keys and explicitly empty/malformed active or rotation
keys in either mode. Valid keys retain their exact bytes; only development permits omitting
the active key. Java challenge signers also require non-empty keys.
In-memory implementations and local locks do not provide cross-instance safety or complete
first-response-loss recovery.

Pending/timeout recovery queries the same operation, never a new signature, nonce or payment
POST. An unknown first submission requires trusted read-only reconciliation, not a blind retry.
Renewal/cancel/refund/channel management require trusted Seller authorization. Never publicly
expose unauthenticated management endpoints or a Buyer subscription `CHARGE` route.
CHANGE combinations and buyer-wide automatic scheduling remain outside the verified profile.

## Dependencies and logs

Install frozen lockfiles and keep advisory data current. `scripts/ci-typescript.sh` checks
production npm advisories and fails on High/Critical findings; registry unavailability is not
success. Maven users can inventory resolved dependencies with
`org.cyclonedx:cyclonedx-maven-plugin:2.9.1:makeAggregateBom` and apply their vulnerability/license
policy to actual versions and scopes. A metadata match is not exploitability proof; an unavailable
scanner is not a clean result.

The 2026-11-24 resolved Java inventory still matches upstream advisories
[CVE-2026-47890](https://spring.io/security/cve-2026-47890) and
[CVE-2026-47884](https://spring.io/security/cve-2026-47884) in Spring MVC 6.2.19.
Spring MVC is a provided dependency of the Jakarta adapter. The SDK does not use the affected SSE view-fragment
rendering or XsltView features; this is not a claim that the dependency is patched. Consumer
applications using those features must follow the upstream mitigation/upgrade guidance.
Moving the adapter to Spring 7 is a separate compatibility migration, not an implicit
requirement to change payment behavior in this source beta.

Never log raw credentials, signatures, typed data or complete request/config objects. Prefer
sanitized operation IDs, status, amount and hashes. Source/dependency checks are not an independent
financial audit or a blanket security certification.
