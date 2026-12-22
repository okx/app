//! APP/1 **upto** seller server (variable amount up to a ceiling).
//!
//! Run: `cargo run --example upto_server`
//! Env: same as charge_server.
//!
//! No seller signer needed. The buyer signs a `permit2` SignatureTransfer for the
//! ceiling (upto only accepts permit2 per /capabilities); the seller settles the
//! actual (≤ ceiling).
//!
//! The metered gate verifies authorization, measures usage and settles the actual
//! amount. Service output is released only for a successful settlement receipt.

use std::sync::Arc;

use app_examples::{expires_in, facilitator, offer_id, permit2_method_details, Merchant};
use app_facilitator::{FacilitatorClient, ReqwestFacilitator};
use app_protocol::IntentName;
use app_seller::{ChallengeSpec, Seller};
use app_store::MemoryStore;
use app_transport_axum::{respond_guard, run_metered, GuardOutcome};
use axum::extract::State;
use axum::http::{HeaderMap, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::routing::post;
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
    let permit2 = permit2_method_details(&caps, IntentName::Upto, m.chain_id);
    let seller = Arc::new(
        Seller::new(
            "api.merchant.com",
            m.pay_to.clone(),
            m.chain_id,
            fac,
            Arc::new(MemoryStore::new()),
        )
        .with_default_methods(),
    );
    let app = Router::new()
        .route("/llm", post(llm))
        .with_state(AppState { seller, m, permit2 });

    let listener = tokio::net::TcpListener::bind("0.0.0.0:4032").await.unwrap();
    println!("upto server on http://localhost:4032  — POST /llm (metered, ceiling $0.005)");
    axum::serve(listener, app).await.unwrap();
}

/// A metered LLM endpoint: the buyer authorizes up to a $0.005 ceiling.
async fn llm(State(st): State<AppState>, headers: HeaderMap) -> Response {
    let make_challenge = || {
        st.seller.challenge(
            IntentName::Upto,
            ChallengeSpec {
                offer_id: offer_id(),
                request: json!({
                    "amount": "5000", // ceiling = 0.005 * 1e6
                    "currency": st.m.token,
                    "recipient": st.m.pay_to,
                    "meter": { "unit": "token", "unitPrice": "10", "description": "LLM output tokens" },
                    // Implementation detail.
                    // Implementation detail.
                    // Implementation detail.
                    // Implementation detail.
                    "methodDetails": {
                        "chainId": st.m.chain_id,
                        "acceptedTypes": ["permit2"],
                        "permit2": st.permit2
                    }
                }),
                opaque_extra: None,
                expires: expires_in(5),
            },
        )
    };

    // Implementation detail.
    // Implementation detail.
    // unitPrice 10 = 1370 atomic (within the 5000 ceiling).
    const TOKENS_USED: u64 = 137;
    let measure = || async move {
        // Implementation detail.
        (TOKENS_USED * 10).to_string()
    };

    match run_metered(&st.seller, &headers, make_challenge, measure).await {
        Ok(outcome) => llm_response(outcome, TOKENS_USED),
        Err(e) => (StatusCode::INTERNAL_SERVER_ERROR, e.to_string()).into_response(),
    }
}

fn llm_response(outcome: GuardOutcome, tokens_used: u64) -> Response {
    respond_guard(outcome, |_| {
        Json(json!({ "completion": "…", "tokensUsed": tokens_used })).into_response()
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn releases_output_only_after_successful_settlement() {
        for (status, success) in [
            ("success", true),
            ("success", false),
            ("pending", true),
            ("failed", false),
            ("timeout", true),
        ] {
            let receipt = serde_json::from_value(json!({
                "success":success,"status":status,"protocol":"app/1","method":"evm",
                "intent":"upto","offerId":"test-offer","timestamp":"2026-01-01T00:00:00Z"
            }))
            .unwrap();
            let response = llm_response(
                GuardOutcome::Settled {
                    receipt: Box::new(receipt),
                    management: None,
                },
                137,
            );
            let delivered = status == "success" && success;
            assert_eq!(
                response.status(),
                if delivered {
                    StatusCode::OK
                } else {
                    StatusCode::PAYMENT_REQUIRED
                }
            );
            assert!(response
                .headers()
                .contains_key(app_protocol::PAYMENT_RECEIPT_HEADER));
            let bytes = axum::body::to_bytes(response.into_body(), usize::MAX)
                .await
                .unwrap();
            let body: Value = serde_json::from_slice(&bytes).unwrap();
            assert_eq!(body.get("completion").is_some(), delivered);
            assert_eq!(body.get("tokensUsed").is_some(), delivered);
        }
    }
}
