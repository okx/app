# APP/1 Java SDK

Source-only beta. See the [implemented profile](../README.md#protocol-profile),
[security boundaries](../SECURITY.md), and [source verification](../README.md#build-and-test-from-source).
No external/private Review document is required to use this checkout.

Java 17 implementation of the APP/1 Seller SDK. The public model is a closed set of four
independent intent artifacts: `exact`, `metered`, `subscription`, and `channel`.

## Modules

| Artifact | Responsibility |
|---|---|
| `app-model` | APP/1 tagged-union wire model |
| `app-core` | Transport-independent validation, dispatch, and execution port |
| `app-crypto` | EVM signatures, typed-data hashes, offer hash, and channel verification |
| `app-facilitator-okx` | Existing OKX API wire behavior, HMAC authentication, retry, and response mapping |
| `app-intent-exact` | Exact payment handler |
| `app-intent-metered` | Capped usage settlement handler |
| `app-intent-subscription` | Subscription lifecycle handler |
| `app-intent-channel` | Channel lifecycle, voucher verification, and local debit state |
| `app-transport-jakarta` | Jakarta Servlet 6 HTTP binding |
| `app-testkit` | In-memory facilitator for deterministic local tests |

The public Jakarta binding uses the current APP/1
`WWW-Authenticate: Payment` / `Authorization: Payment` / `Payment-Receipt` exchange. The old
`X-APP-*` constants remain deprecated for a bounded migration window only.

## Build

```bash
mvn -B -f java/pom.xml verify
```

The four intent artifacts, subscription management/store/scheduler, canonical transport and
fail-closed access authorizer are present. No credential is bundled in the SDK.

## Execution rules

### Subscription renewal boundary

Renewals are Seller-initiated: trusted Seller backend code selects
the subscription and calls `OkxFacilitatorGateway.subscriptionCharge(offerId, syncSettle)`.
`SubscriptionScheduler` invokes its configured `ChargeClient`/`PeriodChargeClient`; wire
that adapter to the same Seller-side operation. The APP API uses an offer ID.
The Seller must resolve and authorize the target from its
own order/scheduling state, not forward an untrusted HTTP `reference` directly.

Do not register a Buyer-facing `ProtectedRoute` with `PaymentOperation.CHARGE`.
Buyer-triggered renewal through that generic HTTP route is outside this release's supported
integration profile. The enum and low-level dispatch still exist; this documentation does
not add a runtime disable switch or fix their independent `reference` target binding.
Any future public renewal route requires a separate pre-mutation target-binding review.
Creation, paid-resource access, cancellation and the existing Seller renewal API are unchanged.
CHANGE combinations and buyer-wide automatic scheduling remain experimental, outside the
verified support profile. Retaining their low-level APIs is not an acceptance of those edges.

### Subscription Access

`SubscriptionAccessAuthorizer` always checks the authoritative entitlement's merchant against
the current `ProtectedRoute.offer().payee()`. A null route, missing owner or foreign merchant
fails closed, even with a permissive custom policy. This does not change proof bytes or signing.
The required policy must additionally enforce product plan/tier/resource restrictions:

```java
// verifiedResolver is application-owned: verify real offer ownership and paid-period facts.
// expectedPlanId/expectedTier are trusted configuration, never copied from a Buyer request.
var accessVerifier = new SubscriptionAccessAuthorizer(verifiedResolver,
        (entitlement, route, request) ->
                expectedPlanId.equalsIgnoreCase(entitlement.planId())
                && java.util.Objects.equals(expectedTier, entitlement.tier()));
```

Supply this `AccessVerifier` to `AppPaymentFilter`; it supplies the current protected route.
A resolver must not simply label a buyer-list row with the configured payee. Read the actual
offer and validate payer/subId/chain/token/plan and recipient before returning an entitlement.
Valid self-signatures and paid state alone are not current-Seller authorization. Invalid proof
returns a non-quoting denial; authoritative lookup failure remains non-quoting/unavailable.

### Edge-case hardening (2026-10-12)

The Jakarta `actualAmount` hook is lazy: a new metered attempt verifies first, measures once,
then settles. Cached and pending replays never invoke the hook. Custom production gateways
must implement `verify` and `settleVerified`; unsupported verification fails closed.

Charge routes bind the actual HTTP method/URL before replay. Channel/subscription lifecycle
routes may share an explicit `ProtectedRoute.resourceScope`, or the same `OfferTemplate`
instance, to use different endpoints for the same business resource. Do not group unrelated
products merely because their prices match.

`AppRouteRegistry` normalizes both configured and
requested paths: strip query/fragment, collapse repeated slashes, and remove a non-root
trailing slash. Normalized duplicate policies are rejected. HTTP method/context-path
isolation and credential-to-real-URL binding remain unchanged. This does not add matrix,
percent-decoding, or dot-segment rules.

Quote expiry and the signed `termsDeadline` are independent. A fresh quote with
`termsDeadline > validBefore` is valid when both are still current; new CREATE/CHANGE
still enforce quote expiry, Permit2 deadlines, term binding and both signatures.
`OfferTemplate` defaults to 30,000 seconds; pass an explicit `ttl` for a shorter window.

An accepted initial CREATE retains the original signed candidate subId in its pending
Receipt. Read-only recovery may fill a missing transaction hash only after matching
that exact subId and offer/payer/chain/token/recipient/plan; candidate IDs alone grant
no entitlement. CHANGE/CHARGE/channel operations do not use this exception, and
legacy receipts without the original binding remain unresolved rather than resubmitted.

A successful subscription mutation retains its validated status, amount and transaction hash
even if the optional offer-detail lookup fails. `PaymentService` can then save and reuse that
receipt without another POST. Missing subId/access-token information is not guessed; an
explicit read-only STATUS query for the original offer can retrieve it later. Terminal cached
receipts do not automatically re-enrich themselves. Subscription access still requires an
independent proof and authoritative paid entitlement.

The entitlement cache fast path requires the complete schedule and recalculates the current,
uncapped period. A freshly fetched authoritative result keeps its remote `elapsedPeriods`;
Seller-local time does not overwrite that fresh result. Missing schedules are read-through. Invalid access proofs
do not create a new payment quote; authority outages return a non-quoting 503.

Use `SubscriptionScheduler.PeriodChargeClient` for real APP `receipt.period` metadata. A
legacy success receipt without an authoritative period no longer advances local billing.
Channel recovery can use `PaymentService.resume` or `ChannelIntentHandler.status(offerId, channelId)`
for an already submitted close. The latter needs no Buyer credential or Seller signature and only
reads the accepted close's exact transaction hash. No hash means the close stays unresolved instead
of borrowing another operation's success. Closing freezes consumption/funding and never regresses
to OPEN. A successful close advances local `settledOnChain` using its submitted cumulative amount,
even while the upstream session projection still says CLOSING/0.

Durable `ChannelStateStore` implementations must preserve `ChannelState.closeAttempt` (the original
offer, cumulative amount and accepted Receipt) alongside lifecycle/version. The old constructor is
retained; legacy records with no evidence are not automatically claimed or resubmitted. Status
returns local state separately from `upstreamState`, `upstreamSettledOnChain`, `upstreamReference`,
`upstreamAvailable` and `projectionLagging`; it does not modify the Facilitator. A completely lost
first response still requires trusted reconciliation, not another close POST.

Exact quotes no longer advertise the unimplemented hash credential. EIP-3009/Permit2 signing
domains and the successful minimum-amount workflows are unchanged.

- Exact supports EIP-3009 and Permit2 credentials.
- Metered supports Permit2. Pass the measured positive `actualAmount` unchanged to the Gateway;
  the Facilitator rejects nonpositive values and caps settlement at the signed ceiling.
  Do not use floating-point amounts or silently reject a valid above-ceiling measurement locally.
- Subscription uses the existing `SubscriptionTerms` + `PermitSingle` signature flow.
- Channel keeps the complete source lifecycle (`open`, `topUp`, voucher acceptance, Seller
  `settle`, `close`, and `status`), including deterministic funding nonce, Seller authorization
  signing, low-s voucher validation, cumulative monotonicity, authoritative deposit,
  settled-on-chain state, idempotency, and atomic local debit behavior.
- The core does not read HTTP headers. Jakarta transport owns the canonical Payment HTTP binding.
- Production transports must inject a stable `AppChallengeSigner` into `AppPaymentFilter`; it binds
  the complete canonical challenge with HMAC-SHA256 and supports an active plus previous rotation key.
- Production attempt stores must implement `PaymentAttemptStore.executeBoundAtomically`,
  retaining the receipt together with its original credential digest and payer; receipt-only
  records cannot authorize replay. The bundled in-memory implementation is for development/tests.
- `PaymentService.resume` recovers a recorded pending or timed-out operation with read-only queries.
  Bounded polling is disabled by default. Configure `PendingPaymentPolicy` on `AppPaymentFilter`
  to set the polling interval and maximum number of queries.
  A known transaction hash is retained as canonical `Payment-Receipt.reference` throughout
  recovery.
- `SubscriptionScheduler.ReconciliationSource` plus `OkxFacilitatorGateway.subscriptionList` are the
  restart/ambiguous-charge recovery path. A due charge with an unresolved result enters
  `reconciling` and cannot auto-retry until an authoritative refresh succeeds.
- APP-Access is authorized by `lastChargedPeriod >= elapsedPeriods > 0`; `active` alone never grants
  access, while cancellation does not revoke a period that was already paid.
- Facilitator credentials are supplied by the server environment and are never part of the APP
  public model.
