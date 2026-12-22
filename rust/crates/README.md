# Rust Crates

Seller SDK crates, laid out per the Seller SDK design doc (Ay9c). Implemented bottom-up;
each crate builds + `clippy -D warnings` clean.

| Crate | Role | Status |
|---|---|---|
| `app-protocol` | Protocol primitives: core (Challenge/Credential/Receipt/Base64UrlJson/headers/HMAC ID) + intents + payload + error. Pure types and encoding; no HTTP or chain access. | ✅ Implemented |
| `app-facilitator` | Facilitator HTTP client (10 endpoints + AK signing), using reqwest. | ✅ Implemented |
| `app-signer` | SellerSigner trait + refund/session-payee EIP-712 typed-data construction (signing injected by the integrator). | ✅ Implemented |
| `app-store` | `OfferStore` (atomic RMW offer lifecycle + idempotency index, intent-independent) + MemoryStore. | ✅ Implemented |
| `app-seller` | `Seller<F>` orchestration + IntentMethod dispatch + two-tier gates + lifecycle hooks + charge/upto/session/subscription + out-of-band refund/session-close/subscription operations. | ✅ Implemented |
| `app-transport-axum` | axum transport adapter: Authorization parsing / 402 WWW-Authenticate / Payment-Receipt. | ✅ Implemented |

## Dependency graph

```
app-protocol
   ↑
   ├── app-facilitator ──┐
   ├── app-signer ───────┤
   └── app-store ────────┤
                         ↓
                     app-seller
                         ↑
                app-transport-axum
```

## Status (2026-07-21)

Completed:
- ✅ `app-protocol::Base64UrlJson::from_value`: switched to **RFC 8785 JCS (`serde_jcs`, matching Buyer/Facilitator)**; `jcs_canonical_vector` pins the byte vector.
- ✅ `app-seller` Tier 2 gate: locally validates `challenge.expires` (chrono ISO-8601 parsing) and rejects expired challenges; covered by `gate_rejects_expired_challenge`.
- ✅ `app-facilitator` AK signing: OKX-standard AK headers (prehash = ts + method + requestPath + body, HMAC-SHA256 → base64, `OK-ACCESS-*`). ⚠️ The internal `@ApiAuth` timestamp format and requestPath scope **still require gateway confirmation**.
- ✅ Seller orchestration helpers: `settle_voucher` (session settlement with an appended payee SettleAuthorization) / `close_channel` (CloseAuthorization signing) / `refund_signed` (seller-eip3009 signing); `accepted_types` (from `/capabilities`). Covered by `settle_voucher_injects_payee_signature`.

Pending:
- ⏳ Compare challenge.id / credential byte vectors with Buyer (OKOnchainOS CLI); then run an end-to-end Seller + Buyer + Facilitator test environment.
- ⏳ Align `challenge.request` field names (`allowance` / `expiration`) for subscription subscribe with backend spec §9.4 (Mi28/NLIi are not yet byte-level aligned).
- Not planned: `app-buyer` (Buyer is implemented in the OKOnchainOS CLI), `app-actix` (an alternative to axum, add as needed).
