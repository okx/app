//! APP/1 **charge** seller server (one-shot exact payment).
//!
//! Run: `cargo run --example charge_server`
//! Env: APP_FACILITATOR_URL, OKX_API_KEY/SECRET_KEY[/PASSPHRASE],
//!      PAY_TO_ADDRESS, TOKEN_ADDRESS, CHAIN_ID (default 196).
//!
//! No seller signer needed — the buyer signs (authorization/permit2/hash) and the
//! CLI replays `Authorization: Payment ...`; the seller just forwards to /settle.

use std::sync::Arc;

use app_examples::{expires_in, facilitator, offer_id, permit2_method_details, Merchant};
use app_facilitator::{FacilitatorClient, ReqwestFacilitator};
use app_protocol::IntentName;
use app_seller::{ChallengeSpec, Seller};
use app_store::MemoryStore;
use app_transport_axum::{respond_guard, run};
use axum::extract::{Path, State};
use axum::http::{HeaderMap, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post};
use axum::{Json, Router};
use serde_json::{json, Value};

#[derive(Clone)]
struct AppState {
    seller: Arc<Seller<ReqwestFacilitator>>,
    m: Merchant,
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    permit2: Value,
}

#[tokio::main]
async fn main() {
    // `RUST_LOG=debug` surfaces the SDK's facilitator request/response logs.
    env_logger::init();
    let m = Merchant::from_env();
    let fac = Arc::new(facilitator());
    // Implementation detail.
    let caps = fac.capabilities().await.expect("GET /capabilities failed");
    let permit2 = permit2_method_details(&caps, IntentName::Charge, m.chain_id);
    let builder = Seller::new(
        "api.merchant.com",
        m.pay_to.clone(),
        m.chain_id,
        fac.clone(),
        Arc::new(MemoryStore::new()),
    )
    .with_default_methods();
    // Optional seller signer for `/admin/refund` (signs the seller-eip3009 refund).
    // Only wired when SELLER_PRIVATE_KEY is set (its address MUST equal PAY_TO).
    // Charge itself needs no signer; refund returns "requires a SellerSigner" without it.
    #[cfg(feature = "signer")]
    let builder = if std::env::var("SELLER_PRIVATE_KEY").is_ok() {
        builder.with_signer(Arc::new(app_examples::signer::ExampleSigner::from_env()))
    } else {
        builder
    };
    let seller = Arc::new(builder);
    let state = AppState { seller, m, permit2 };

    let app = Router::new()
        .route("/weather", get(weather))
        // Admin/facilitator ops: §4.5 offer, §4.6 transactions, §4.4 refund.
        .route("/admin/offer/:offer_id", get(offer_view))
        .route("/admin/offer/:offer_id/transactions", get(offer_txs))
        .route("/admin/refund/:origin_offer_id", post(refund))
        .with_state(state);

    let listener = tokio::net::TcpListener::bind("0.0.0.0:4031").await.unwrap();
    println!("charge server on http://localhost:4031  — try: curl http://localhost:4031/weather");
    println!("  offer status:  GET  /admin/offer/:offerId                 (§4.5)");
    println!("  offer txs:     GET  /admin/offer/:offerId/transactions    (§4.6)");
    println!(
        "  refund:        POST /admin/refund/:originOfferId  (§4.4 body {{to,value,reason?}}; \
         needs --features signer + SELLER_PRIVATE_KEY + TOKEN_NAME/VERSION)"
    );
    axum::serve(listener, app).await.unwrap();
}

/// A $0.002 paid endpoint gated by an APP/1 charge challenge.
async fn weather(State(st): State<AppState>, headers: HeaderMap) -> Response {
    let make_challenge = || {
        st.seller.challenge(
            IntentName::Charge,
            ChallengeSpec {
                offer_id: offer_id(),
                request: json!({
                    "amount": "2000", // 0.002 * 1e6 (USDC 6 decimals)
                    "currency": st.m.token,
                    "recipient": st.m.pay_to,
                    "methodDetails": {
                        "chainId": st.m.chain_id,
                        "feePayer": true,
                        "acceptedTypes": ["authorization", "permit2"],
                        // Implementation detail.
                        // Implementation detail.
                        "permit2": st.permit2
                    }
                }),
                opaque_extra: None,
                expires: expires_in(5),
            },
        )
    };

    match run(&st.seller, &headers, make_challenge).await {
        // Implementation detail.
        Ok(outcome) => respond_guard(outcome, |_receipt| {
            Json(json!({ "report": { "weather": "sunny", "temperature": 70 } })).into_response()
        }),
        Err(e) => (StatusCode::INTERNAL_SERVER_ERROR, e.to_string()).into_response(),
    }
}

/// Deterministic bytes32 EIP-3009 nonce from the refund UUID (unique per refund).
fn nonce_from_uuid(uuid: &str) -> String {
    app_signer::bytes32_left_pad(uuid.as_bytes())
}

/// §4.5 `GET /offer` — offer status + detail. Read-only. `GET /admin/offer/:offerId`.
async fn offer_view(State(st): State<AppState>, Path(offer_id): Path<String>) -> Response {
    match st.seller.offer(&offer_id).await {
        Ok(o) => Json(o).into_response(),
        Err(e) => (StatusCode::BAD_GATEWAY, e.to_string()).into_response(),
    }
}

/// §4.6 `GET /offer/transactions` — the offer's money-movement history (settlement,
/// refunds). `GET /admin/offer/:offerId/transactions`.
async fn offer_txs(State(st): State<AppState>, Path(offer_id): Path<String>) -> Response {
    match st.seller.offer_transactions(&offer_id, None).await {
        Ok(t) => Json(t).into_response(),
        Err(e) => (StatusCode::BAD_GATEWAY, e.to_string()).into_response(),
    }
}

/// §4.4 `POST /refund` — Seller-initiated refund of a settled charge. The seller
/// signs a `seller-eip3009` authorization (needs SELLER_PRIVATE_KEY = the
/// recipient, plus TOKEN_NAME / TOKEN_VERSION for the token's EIP-712 domain).
/// `POST /admin/refund/:originOfferId` body: `{ "to": "0xpayer", "value": "2000",
/// "reason"?: "…" }` (`to` = original payer, `value` ≤ the charge's settledAmount).
async fn refund(
    State(st): State<AppState>,
    Path(origin_offer_id): Path<String>,
    Json(body): Json<Value>,
) -> Response {
    let (Some(to), Some(value)) = (
        body.get("to").and_then(Value::as_str),
        body.get("value").and_then(Value::as_str),
    ) else {
        return (StatusCode::BAD_REQUEST, "body needs { to, value }").into_response();
    };
    let reason = body.get("reason").and_then(Value::as_str);
    let (Ok(token_name), Ok(token_version)) =
        (std::env::var("TOKEN_NAME"), std::env::var("TOKEN_VERSION"))
    else {
        return (
            StatusCode::BAD_REQUEST,
            "refund needs TOKEN_NAME + TOKEN_VERSION env (the token's EIP-712 domain) — \
             set them and RESTART the server",
        )
            .into_response();
    };
    let refund_offer_id = offer_id();
    let nonce = nonce_from_uuid(&refund_offer_id);
    let now = chrono::Utc::now().timestamp() as u64;
    let spec = app_seller::RefundSpec {
        origin_offer_id: &origin_offer_id,
        refund_offer_id: &refund_offer_id,
        reason,
        token: &st.m.token,
        token_name: &token_name,
        token_version: &token_version,
        chain_id: st.m.chain_id,
        to,
        value,
        nonce: &nonce,
        valid_after: 0,
        valid_before: now + 600,
        sync: true,
    };
    match st.seller.refund_signed(spec).await {
        // Implementation detail.
        Ok(receipt) => Json(json!({
            "ok": receipt.success,
            "status": receipt.status,
            "refundOfferId": refund_offer_id,
            "receipt": receipt,
        }))
        .into_response(),
        Err(e) => (StatusCode::BAD_GATEWAY, e.to_string()).into_response(),
    }
}
