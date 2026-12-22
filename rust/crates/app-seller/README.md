# Seller lifecycle integration notes

## Issued quotes and storage

Custom transports must call `seller.record_challenge(&challenge).await?`
before returning a quote. The axum transport does this automatically. This
method now returns a `Result`; storage errors must not be ignored.

Each issued quote is immutable. Subscription changes can share an offer ID,
but must use a distinct issued quote for the new terms. Buyer-added signing
fields do not replace Seller-issued economic or lifecycle terms.

Persist the complete `OfferRecord`, including issued quotes, resource bindings,
attempt/management journals, and channel/subscription details. `MemoryStore` loses this context at restart;
existing credentials then fail closed. There is no automatic quote renewal or
import of untrusted Buyer-provided channel state.

## Retries and reconciliation

Create, plan changes, Session Open, Topup, and Close have separate operation
identities. Identical replays reuse the recorded result and apply local state
once. Pending, timeout, or ambiguous transport outcomes must not trigger a new
fund-moving request. `seller.reconcile_offer(offer_id)` performs read-only
recovery for recorded payment, Voucher settlement, Close, and accepted refund
receipts. `reconcile_refund` also exposes refund recovery without a signer.
Unknown submissions require operator review;
cached failures are not automatically resubmitted.

An offer's earlier success does not establish that a later mutation succeeded.
Multi-operation receipt recovery requires the same transaction reference,
falling back to matching transaction history when the latest action differs.
One-shot Charge/Upto can recover an initial receipt without a hash using their
unique, identity-bound offer. Subscription recovery without an initial transaction
hash derives the exact subId from the original submitted EIP-712 terms, including
the signed salt, permit hash and change reference. The authoritative offer must
match that subId, payer, merchant, token, chain and plan and expose a successful
transaction. It does not require the list to retain the predecessor subscription.
Scheduled changes additionally require their exact pending successor identity and
a distinct transaction from the locally confirmed predecessor; incomplete legacy
evidence remains pending rather than borrowing an unrelated offer success.
Protected resources are not delivered for merely accepted/pending receipts.

## Session funding and expiry

Hash Open and Topup forward `payload.from`, derived from the chain-bound source
DID when omitted. Conflicting identities fail before submission. Hash Topup
accepts an omitted `topUpSalt`; only the outbound copy receives a stable bytes32
derived as SHA-256 of base64url(JCS(["app/1:session:hash-topup-salt:v1", chainId,
lowercaseEscrow, lowercaseTxHash])). An explicit bytes32 salt is preserved.
Authorization Topup still requires its original salt. Hash Topup idempotency
uses the transaction hash, not optional salt metadata.

Topup increases the local deposit by the requested `additionalDeposit` exactly
once. Facilitator receipt amounts are passed through unchanged, not rewritten
to match a Buyer CLI's assumptions about totals versus deltas.

New Open, Topup, and Voucher consumption reject expired quotes. Collection of
an already-authorized Voucher and Close for an established, bound channel may
outlive the original quote; balance, domain, and signature checks still apply.
The Facilitator's independent validity rules and Buyer CLI checks still apply.
Voucher verification requires the `signer` feature and rejects unknown channels.
Collection is journaled by channel and cumulative amount. Identical retries do
not sign or submit again; confirmed collection advances `settled_on_chain` once.
Management deadlines accept the full Solidity uint256 range.

Close signs locally before reserving a mutation. Signing failure does not freeze
the channel. The atomic freeze rechecks the latest spent/cumulative/deposit
snapshot. Failed receipts can omit identity fields, but any supplied mismatch
is rejected; successful receipts require settlement identity. Known failures
are retained as failures rather than converted to unknown submissions.
After correcting a known failure, an operator may call
`prepare_failed_close_retry` and then close with a fresh Seller nonce/deadline.
The old failure is archived. Pending, timeout, unknown, and completed closes
cannot be cleared through this API; ordinary credential replay remains cached.

## Subscriptions and access

Implement `FacilitatorClient::subscription_list` when supplying a custom
Facilitator. The default fails closed. `subscription_allowance_status` exposes
the read-only allowance and nonce endpoint. Paid periods and `nextChargeableAt` come
from authoritative records, not an assumed first charge or a 30-day calendar
approximation. Scheduling stays disabled while authority is unavailable.
Period charges are atomically reserved before submission. Pending, timeout,
and unknown outcomes stay unscheduled until authoritative paid progress advances.
An outage does not replace a recorded pending receipt with a new POST.

`reconcile_subscriptions(buyer)` rehydrates merchant-, payer-, token-, and
chain-bound authoritative rows after restart. It never invents issued quotes.
Successful cancel and cancel-pending operations update local scheduling state;
a stale active row cannot restart a cancelled subscription.

Use `seller.authorize_subscription` for cryptographic proof plus paid,
merchant-bound entitlement checks. Cancellation stops renewal, not access to
an already-paid period: require `lastChargedPeriod >= elapsedPeriods > 0`, not
`isActive` or capped `currentPeriod`. Offer/subscription/plan identities remain
mandatory. `verify_access_proof` alone only proves the
signer; callers must also enforce the resource's token and plan/tier. Plan
changes require the authoritative successor record; `changedToSubId` alone is
not sufficient evidence of entitlement.
Confirmed pending-change terms are retained so a period-end switch can reconcile
the exact successor even when the list drops the old subscription. While the
successor is not active, the paid current plan remains in place. Local repair
failures are logged separately from a successful authoritative offer query.

## HTTP resource policy

Use `bind_resource` with the trusted actual HTTP method and absolute URL, then
`run_bound` / `run_metered_bound` in the axum transport. Native integrations use
`record_bound_challenge`, `handle_bound`, and `handle_metered_bound`. URL query
keys are sorted for stable identity; paths and values retain their case.
Do not build bindings from arbitrary Buyer headers or an unvalidated Host.

Bindings are immutable and apply to cached replays too. Charge/Upto cannot
cross resources. Session/subscription lifecycle endpoints can share an explicit
scope only within the same origin; scope does not replace action dispatch or
Voucher metering. Bound credentials cannot bypass routing through unbound APIs.

The legacy axum entry points check current quoted economic policy, but cannot
inspect an actual URL because their arguments do not include one. They remain
development compatibility APIs, not a multi-resource routing boundary.
`with_production_mode` requires non-empty challenge keys and a store that
explicitly implements `OfferStore::is_durable`; production HTTP handlers must
use the bound entry points. `with_previous_secret_keys` enables bounded key
rotation. Keep verification keys until outstanding operations are reconciled.

## Wire model migration

Session Open/Topup use `SessionAuthorization` without an inner signature; the
signature belongs beside the authorization object. `Witness.facilitator` is
preserved for metered Permit2. `Permit2Allowance` includes `terms_signature`.
Method-specific extensions are retained rather than silently dropped.

Subscription terms use numeric epoch fields and `plan.id`/numeric `plan.tier`.
The old `planId` spelling is accepted on input but output uses `id`.
`Receipt` retains `period`, `plan_change_triggered`, and `new_sub_id`; callers
constructing Rust struct literals must initialize these optional fields.

Refund callers must preserve a distinct stable `refund_offer_id`. The first
signed request and result are journaled; a changed amount/recipient cannot
borrow a previous receipt, and unknown submissions are never blindly retried.
This does not remove the Facilitator's refund limits or rewrite its amounts.
