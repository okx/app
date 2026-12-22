//! Shared helpers for the APP/1 seller example servers.
//!
//! Each `examples/*_server.rs` is a runnable axum server for one intent. They all
//! read the facilitator + merchant config from environment variables:
//!
//! ```text
//! APP_FACILITATOR_URL   domain only, e.g. https://host (SDK appends /api/v6/pay/app/v1)
//! OKX_API_KEY / OKX_SECRET_KEY / OKX_PASSPHRASE   AK auth to the facilitator
//! PAY_TO_ADDRESS        seller recipient (0x, lowercase)
//! TOKEN_ADDRESS         settlement token (0x)
//! CHAIN_ID              eip155 chain id (default 196 = X Layer)
//! ```
//!
//! The `session_server` also needs `SELLER_PRIVATE_KEY` and the `signer` feature.

use app_facilitator::{AkAuth, Capabilities, ReqwestFacilitator};
use app_protocol::IntentName;
use serde_json::{json, Value};

/// Required env var, or panic with a clear message.
pub fn env(key: &str) -> String {
    std::env::var(key).unwrap_or_else(|_| panic!("env var {key} is required"))
}

/// Env var with a default.
pub fn env_or(key: &str, default: &str) -> String {
    std::env::var(key).unwrap_or_else(|_| default.to_string())
}

/// Real facilitator client from env (`APP_FACILITATOR_URL` + OKX AK).
pub fn facilitator() -> ReqwestFacilitator {
    ReqwestFacilitator::new(
        env("APP_FACILITATOR_URL"),
        AkAuth {
            access_key: env("OKX_API_KEY"),
            secret: env("OKX_SECRET_KEY"),
            passphrase: std::env::var("OKX_PASSPHRASE").ok(),
        },
    )
}

/// Fresh random offerId (UUID v4).
pub fn offer_id() -> String {
    uuid::Uuid::new_v4().to_string()
}

/// Build the challenge's `methodDetails.permit2` object per NLIi §4.2:
/// `{permit2Address, spender, eip712Domain{name, chainId, verifyingContract}}`.
/// `spender` is the intent-specific proxy (charge=exact, upto=upto); the Buyer
/// only reads `spender`, but the full object mirrors the doc structure.
pub fn permit2_method_details(caps: &Capabilities, intent: IntentName, chain_id: u64) -> Value {
    let spender = caps
        .permit2_spender(intent)
        .expect("capabilities missing intent permit2 proxy");
    let permit2_address = caps
        .permit2_address()
        .expect("capabilities missing permit2Address");
    let mut obj = json!({
        "permit2Address": permit2_address,
        "spender": spender,
        "eip712Domain": {
            "name": "Permit2",
            "chainId": chain_id,
            "verifyingContract": permit2_address,
        },
    });
    // Implementation detail.
    // Implementation detail.
    if intent == IntentName::Upto {
        let facilitator = caps
            .facilitator()
            .expect("capabilities missing methods.evm.facilitator");
        obj["facilitator"] = json!(facilitator);
    }
    obj
}

/// ISO-8601 expiry `mins` minutes from now.
pub fn expires_in(mins: i64) -> String {
    (chrono::Utc::now() + chrono::Duration::minutes(mins)).to_rfc3339()
}

/// Common merchant config threaded into each server's axum state.
#[derive(Clone)]
pub struct Merchant {
    pub pay_to: String,
    pub token: String,
    pub chain_id: u64,
}

impl Merchant {
    /// Load `PAY_TO_ADDRESS` / `TOKEN_ADDRESS` / `CHAIN_ID` from env.
    pub fn from_env() -> Self {
        Merchant {
            pay_to: env("PAY_TO_ADDRESS"),
            token: env("TOKEN_ADDRESS"),
            chain_id: env_or("CHAIN_ID", "196")
                .parse()
                .expect("CHAIN_ID must be a number"),
        }
    }
}

#[cfg(feature = "signer")]
pub mod signer;
