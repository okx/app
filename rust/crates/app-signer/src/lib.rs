//! Protocol and implementation documentation.
//!
//! Protocol and implementation documentation.
//! Protocol and implementation documentation.
//! Protocol and implementation documentation.

use serde::Serialize;
use serde_json::{json, Value};

/// Protocol field and behavior documentation.
pub type Address = String;

/// Protocol field and behavior documentation.
pub type Signature = String;

/// Protocol field and behavior documentation.
/// Protocol field and behavior documentation.
/// Protocol field and behavior documentation.
pub fn bytes32_left_pad(src: &[u8]) -> String {
    let mut buf = [0u8; 32];
    let n = src.len().min(32);
    buf[..n].copy_from_slice(&src[..n]);
    format!("0x{}", hex::encode(buf))
}

/// Protocol field and behavior documentation.
#[derive(Clone, Debug, Serialize)]
pub struct Eip712TypedData {
    pub domain: Value,
    pub types: Value,
    #[serde(rename = "primaryType")]
    pub primary_type: String,
    pub message: Value,
}

#[derive(Debug, thiserror::Error)]
pub enum SignerError {
    #[error("signer rejected: {0}")]
    Rejected(String),
    #[error("signer backend error: {0}")]
    Backend(String),
}

/// Protocol field and behavior documentation.
#[async_trait::async_trait]
pub trait SellerSigner: Send + Sync {
    /// Protocol field and behavior documentation.
    fn address(&self) -> Address;
    /// Protocol field and behavior documentation.
    async fn sign_typed_data(&self, td: &Eip712TypedData) -> Result<Signature, SignerError>;
}

/// Protocol field and behavior documentation.
pub mod seller_auth {
    use super::*;

    /// Protocol field and behavior documentation.
    pub struct RefundEip3009<'a> {
        pub token: &'a str,
        pub chain_id: u64,
        pub from: &'a str,
        pub to: &'a str,
        pub value: &'a str,
        pub valid_after: u64,
        pub valid_before: u64,
        pub nonce: &'a str,
        pub token_name: &'a str,
        pub token_version: &'a str,
    }

    /// refund:EIP-3009 `transferWithAuthorization` typed-data。
    pub fn refund_eip3009(p: &RefundEip3009<'_>) -> Eip712TypedData {
        Eip712TypedData {
            domain: json!({
                "name": p.token_name,
                "version": p.token_version,
                "chainId": p.chain_id,
                "verifyingContract": p.token,
            }),
            types: json!({
                "TransferWithAuthorization": [
                    {"name": "from", "type": "address"},
                    {"name": "to", "type": "address"},
                    {"name": "value", "type": "uint256"},
                    {"name": "validAfter", "type": "uint256"},
                    {"name": "validBefore", "type": "uint256"},
                    {"name": "nonce", "type": "bytes32"}
                ]
            }),
            primary_type: "TransferWithAuthorization".to_string(),
            message: json!({
                "from": p.from, "to": p.to, "value": p.value,
                "validAfter": p.valid_after.to_string(),
                "validBefore": p.valid_before.to_string(),
                "nonce": p.nonce,
            }),
        }
    }

    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    pub fn settle_authorization(
        channel_contract: &str,
        chain_id: u64,
        channel_id: &str,
        cumulative_amount: &str,
        nonce: &str,
        deadline: &str,
    ) -> Eip712TypedData {
        channel_auth(
            "SettleAuthorization",
            channel_contract,
            chain_id,
            channel_id,
            cumulative_amount,
            nonce,
            deadline,
        )
    }

    /// Protocol field and behavior documentation.
    pub fn close_authorization(
        channel_contract: &str,
        chain_id: u64,
        channel_id: &str,
        cumulative_amount: &str,
        nonce: &str,
        deadline: &str,
    ) -> Eip712TypedData {
        channel_auth(
            "CloseAuthorization",
            channel_contract,
            chain_id,
            channel_id,
            cumulative_amount,
            nonce,
            deadline,
        )
    }

    fn channel_auth(
        primary: &str,
        channel_contract: &str,
        chain_id: u64,
        channel_id: &str,
        cumulative_amount: &str,
        nonce: &str,
        deadline: &str,
    ) -> Eip712TypedData {
        // Implementation detail.
        let mut types = serde_json::Map::new();
        types.insert(
            primary.to_string(),
            json!([
                {"name": "channelId", "type": "bytes32"},
                {"name": "cumulativeAmount", "type": "uint128"},
                {"name": "nonce", "type": "uint256"},
                {"name": "deadline", "type": "uint256"}
            ]),
        );
        Eip712TypedData {
            domain: json!({
                "name": "EVM Payment Channel",
                "version": "1",
                "chainId": chain_id,
                "verifyingContract": channel_contract,
            }),
            types: Value::Object(types),
            primary_type: primary.to_string(),
            message: json!({
                "channelId": channel_id,
                "cumulativeAmount": cumulative_amount,
                "nonce": nonce,
                "deadline": deadline,
            }),
        }
    }
}
