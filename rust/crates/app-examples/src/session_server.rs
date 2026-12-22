//! APP/1 **session** seller server (streaming channel: open → voucher → close).
//!
//! Run: `cargo run --example session_server --features signer`
//! Env: APP_FACILITATOR_URL, OKX_API_KEY/SECRET_KEY[/PASSPHRASE], TOKEN_ADDRESS,
//!      CHAIN_ID, CHANNEL_CONTRACT, SELLER_PRIVATE_KEY (payee signer; its address
//!      is used as the recipient/payee).
//!
//! Credential-carrying actions share ONE URL (dispatched by `payload.action`),
//! mirroring the old MPP SDK's `/session/manage`; close is a separate endpoint
//! (no credential envelope, seller-driven — NLIi §3.2):
//!   - `POST /session/manage`
//!     · no credential → 402 session-open challenge
//!     · action=open/topup → `handle()` (buyer single-sign → /settle)
//!     · action=voucher    → `submit_voucher()` — verify monotonic + CACHE the
//!     latest voucher; NO settle (high-frequency off-chain, Ay9c §13.3)
//!   - `POST /admin/settle/:offerId` → seller-driven request-for-funds: take the
//!     cached latest voucher + payee `SettleAuthorization` → /settle
//!   - `POST /admin/close/:offerId` → seller closes on the cached latest voucher
//!     (payee `CloseAuthorization`); buyer need not be online
//!   - `POST /admin/close` → explicit body; empty `voucher_signature` = waiver
//!     (close at the already-settled amount when no voucher was received)

use std::sync::Arc;

use app_examples::signer::ExampleSigner;
use app_examples::{expires_in, facilitator, offer_id, Merchant};
use app_facilitator::ReqwestFacilitator;
use app_protocol::{AppPayError, Challenge, IntentName, Receipt, ReceiptStatus};
use app_seller::{ChallengeSpec, HandleOutcome, Seller};
use app_store::MemoryStore;
use app_transport_axum::{attach_receipt, challenge_response, parse_credential};
use axum::extract::{Path, State};
use axum::http::{HeaderMap, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::routing::post;
use axum::{Json, Router};
use serde::Deserialize;
use serde_json::json;

#[derive(Clone)]
struct AppState {
    seller: Arc<Seller<ReqwestFacilitator>>,
    m: Merchant,
    channel_contract: String,
}

/// Seller-set price per request (atomic units). The seller deducts this from the
/// channel on each voucher access (`meter_voucher`) and surfaces it to the buyer
/// via the challenge `methodDetails.meter.unitPrice` (LHdD §9.3). deposit 1000 /
/// unitPrice 100 → up to 10 accesses.
const UNIT_PRICE: &str = "100";

fn settlement_succeeded(receipt: &Receipt) -> bool {
    receipt.success && receipt.status == ReceiptStatus::Success
}

#[cfg(test)]
mod receipt_tests {
    use super::*;
    use app_store::OfferStore;

    #[tokio::test]
    async fn open_quote_is_recorded_before_returning_402() {
        let store = Arc::new(MemoryStore::new());
        let facilitator = Arc::new(ReqwestFacilitator::new(
            "http://127.0.0.1:1",
            app_facilitator::AkAuth {
                access_key: String::new(),
                secret: String::new(),
                passphrase: None,
            },
        ));
        let merchant = Merchant {
            pay_to: format!("0x{}", "11".repeat(20)),
            token: format!("0x{}", "22".repeat(20)),
            chain_id: 196,
        };
        let seller = Arc::new(
            Seller::new(
                "test-realm",
                merchant.pay_to.clone(),
                196,
                facilitator,
                store.clone(),
            )
            .with_default_methods(),
        );
        let state = AppState {
            seller,
            m: merchant,
            channel_contract: format!("0x{}", "33".repeat(20)),
        };
        let response = manage(State(state), HeaderMap::new()).await;
        assert_eq!(response.status(), StatusCode::PAYMENT_REQUIRED);
        let header = response.headers()[app_protocol::WWW_AUTHENTICATE_HEADER]
            .to_str()
            .unwrap();
        let opaque = header
            .split("opaque=\"")
            .nth(1)
            .unwrap()
            .split('"')
            .next()
            .unwrap();
        let value = app_protocol::Base64UrlJson::from_raw(opaque)
            .decode_value()
            .unwrap();
        let record = store
            .get(value["offerId"].as_str().unwrap())
            .await
            .unwrap()
            .unwrap();
        assert_eq!(record.challenges.len(), 1);
        let challenge = record.challenges.values().next().unwrap();
        assert_eq!(
            header,
            app_transport_axum::www_authenticate_value(challenge)
        );
    }

    #[test]
    fn accepted_or_failed_operations_are_not_reported_as_successful() {
        for (status, success) in [
            ("success", true),
            ("success", false),
            ("pending", true),
            ("failed", false),
            ("timeout", true),
        ] {
            let receipt: Receipt = serde_json::from_value(json!({
                "success":success,"status":status,"protocol":"app/1","method":"evm",
                "intent":"session","offerId":"test-offer","timestamp":"2026-01-01T00:00:00Z"
            }))
            .unwrap();
            assert_eq!(
                settlement_succeeded(&receipt),
                status == "success" && success
            );
        }
    }
}

fn epoch_in(secs: i64) -> String {
    (chrono::Utc::now().timestamp() + secs).to_string()
}

/// Unique-per-(payee,channel) nonce for payee SettleAuthorization/CloseAuthorization.
fn fresh_nonce() -> String {
    chrono::Utc::now().timestamp_millis().to_string()
}

#[tokio::main]
async fn main() {
    // `RUST_LOG=debug` surfaces the SDK's facilitator request/response logs.
    env_logger::init();
    let m = Merchant::from_env();
    let channel_contract = app_examples::env("CHANNEL_CONTRACT");
    let signer = Arc::new(ExampleSigner::from_env());
    // payee (recipient) MUST equal the signer address for the facilitator to accept
    // the SettleAuthorization/CloseAuthorization.
    let payee = signer.address_lower();

    let seller = Arc::new(
        Seller::new(
            "api.merchant.com",
            payee.clone(),
            m.chain_id,
            Arc::new(facilitator()),
            Arc::new(MemoryStore::new()),
        )
        .with_default_methods()
        .with_signer(signer),
    );

    let state = AppState {
        seller,
        m: Merchant { pay_to: payee, ..m },
        channel_contract,
    };

    let app = Router::new()
        .route("/session/manage", post(manage))
        .route("/admin/settle/:offer_id", post(admin_settle))
        .route("/admin/close/:offer_id", post(admin_close_cached))
        .route("/admin/close", post(close))
        .with_state(state);

    let listener = tokio::net::TcpListener::bind("0.0.0.0:4033").await.unwrap();
    println!("session server on http://localhost:4033");
    println!("  manage:  POST /session/manage        (open/topup/voucher by payload.action; no cred → 402 open)");
    println!(
        "  settle:  POST /admin/settle/:offerId  (seller requests funds on cached latest voucher)"
    );
    println!("  close:   POST /admin/close/:offerId   (seller closes on cached latest voucher)");
    println!(
        "  close*:  POST /admin/close            (explicit body; empty voucher_signature = waiver)"
    );
    axum::serve(listener, app).await.unwrap();
}

/// Build the 402 session-open challenge (deposit-only; APP/1 opens carry no
/// initial voucher). open/topup accept EIP-3009 (gasless) or hash (self-broadcast).
fn open_challenge(st: &AppState) -> Result<Challenge, AppPayError> {
    st.seller.challenge(
        IntentName::Session,
        ChallengeSpec {
            offer_id: offer_id(),
            request: json!({
                // Fixed deposit = 0.001 (1000 atomic, 6 decimals). The buyer's
                // authorization.value MUST equal this — the facilitator rejects a
                // smaller amount, so it is NOT an under-fillable cap.
                "amount": "1000",
                "currency": st.m.token,
                "recipient": st.m.pay_to,
                "methodDetails": {
                    "chainId": st.m.chain_id,
                    "feePayer": true,
                    "escrowContract": st.channel_contract,
                    "acceptedTypes": ["authorization", "hash"],
                    // Seller price per use (LHdD §9.3, display-only for the buyer;
                    // the seller enforces it in meter_voucher). deposit/unitPrice = max uses.
                    "meter": { "unit": "request", "unitPrice": UNIT_PRICE }
                }
            }),
            opaque_extra: None,
            expires: expires_in(5),
        },
    )
}

/// Unified session endpoint. No credential → 402 open challenge. With credential,
/// dispatch by `payload.action`: open/topup settle via `handle()`; voucher is
/// verified + cached (NO settle — the seller collects later via `/admin/settle`).
async fn manage(State(st): State<AppState>, headers: HeaderMap) -> Response {
    let cred = match parse_credential(&headers) {
        Ok(Some(c)) => c,
        Ok(None) => {
            return match open_challenge(&st) {
                Ok(ch) => match st.seller.record_challenge(&ch).await {
                    Ok(()) => challenge_response(&ch),
                    Err(e) => (StatusCode::INTERNAL_SERVER_ERROR, e.to_string()).into_response(),
                },
                Err(e) => (StatusCode::INTERNAL_SERVER_ERROR, e.to_string()).into_response(),
            };
        }
        Err(e) => return (StatusCode::BAD_REQUEST, e.to_string()).into_response(),
    };

    let action = cred
        .payload
        .get("action")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_string();

    match action.as_str() {
        // Buyer single-sign (deposit EIP-3009 / hash); seller forwards to /settle.
        "open" | "topup" => match st.seller.handle(cred).await {
            // `Settled` only means the facilitator ACCEPTED the request — the
            // receipt can still be failed/pending. Reflect the real receipt status
            // instead of a hardcoded "ok" (a failed open must not read as success).
            Ok(HandleOutcome::Settled { receipt, .. }) => {
                let body = Json(json!({
                    "action": action,
                    "ok": settlement_succeeded(&receipt),
                    "status": serde_json::to_value(&receipt.status).unwrap_or(serde_json::Value::Null),
                }))
                .into_response();
                attach_receipt(body, &receipt)
            }
            Ok(HandleOutcome::Rejected { reason }) => {
                (StatusCode::FORBIDDEN, reason).into_response()
            }
            Err(e) => (StatusCode::INTERNAL_SERVER_ERROR, e.to_string()).into_response(),
        },
        // High-frequency off-chain: meter one use (deduct UNIT_PRICE, cache latest
        // voucher). No on-chain settle — seller collects later via /admin/settle.
        "voucher" => match st.seller.meter_voucher(&cred, UNIT_PRICE).await {
            Ok(m) => Json(json!({
                "service": "one unit delivered",
                "action": "voucher",
                "unitPrice": UNIT_PRICE,
                "spent": m.spent,
                "units": m.units,
                "remaining": m.remaining,
            }))
            .into_response(),
            // InsufficientBalance → buyer must sign a higher voucher (top up the cap).
            Err(e) => (StatusCode::PAYMENT_REQUIRED, e.to_string()).into_response(),
        },
        // Buyer-initiated close: seller adds payee CloseAuthorization → /session/close
        // (dual-sign). Empty `signature` in the credential → waiver.
        "close" => match st
            .seller
            .close_from_credential(
                &cred,
                &st.channel_contract,
                st.m.chain_id,
                &fresh_nonce(),
                &epoch_in(600),
                true,
            )
            .await
        {
            Ok(receipt) => {
                let body = Json(json!({ "action": "close", "status": receipt.status,
                    "ok": settlement_succeeded(&receipt) }))
                .into_response();
                attach_receipt(body, &receipt)
            }
            Err(e) => (StatusCode::BAD_GATEWAY, e.to_string()).into_response(),
        },
        other => (
            StatusCode::BAD_REQUEST,
            format!("unsupported session action: {other:?}"),
        )
            .into_response(),
    }
}

/// Seller-driven request-for-funds: take the cached latest voucher for this
/// session, add the payee `SettleAuthorization`, and settle (low-frequency).
async fn admin_settle(State(st): State<AppState>, Path(offer_id): Path<String>) -> Response {
    match st
        .seller
        .settle_stored_voucher(
            &offer_id,
            &st.channel_contract,
            st.m.chain_id,
            &fresh_nonce(),
            &epoch_in(600),
            true,
        )
        .await
    {
        Ok(receipt) => Json(json!({ "ok": settlement_succeeded(&receipt), "receipt": receipt }))
            .into_response(),
        Err(e) => (StatusCode::BAD_GATEWAY, e.to_string()).into_response(),
    }
}

/// Seller-driven close on the cached latest voucher (the common case): pull the
/// buyer's highest voucher (cumulative + voucherSignature) from the store, add the
/// payee `CloseAuthorization`, and close — no body needed, buyer need not be online.
async fn admin_close_cached(State(st): State<AppState>, Path(offer_id): Path<String>) -> Response {
    match st
        .seller
        .close_from_stored_voucher(
            &offer_id,
            &st.channel_contract,
            st.m.chain_id,
            &fresh_nonce(),
            &epoch_in(600),
            true,
        )
        .await
    {
        Ok(receipt) => Json(json!({ "ok": settlement_succeeded(&receipt), "receipt": receipt }))
            .into_response(),
        Err(e) => (StatusCode::BAD_GATEWAY, e.to_string()).into_response(),
    }
}

#[derive(Deserialize)]
struct CloseReq {
    offer_id: String,
    channel_id: String,
    cumulative_amount: String,
    /// buyer's final voucher signature (empty string → waiver path).
    #[serde(default)]
    voucher_signature: String,
}

/// Close the channel: seller signs `CloseAuthorization` and settles the final
/// cumulative (can be seller-initiated even if the buyer is offline).
async fn close(State(st): State<AppState>, Json(req): Json<CloseReq>) -> Response {
    match st
        .seller
        .close_channel(
            &req.offer_id,
            &st.channel_contract,
            st.m.chain_id,
            &req.channel_id,
            &req.cumulative_amount,
            &req.voucher_signature,
            &fresh_nonce(),
            &epoch_in(600),
            true,
        )
        .await
    {
        Ok(receipt) => Json(json!({ "ok": settlement_succeeded(&receipt), "receipt": receipt }))
            .into_response(),
        Err(e) => (StatusCode::BAD_GATEWAY, e.to_string()).into_response(),
    }
}
