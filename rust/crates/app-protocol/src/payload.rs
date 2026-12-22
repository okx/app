//! Protocol and implementation documentation.

use serde::{Deserialize, Serialize};

/// Protocol field and behavior documentation.
///
/// Protocol field and behavior documentation.
/// Protocol field and behavior documentation.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum PayloadKind {
    Authorization,
    Permit2,
    Hash,
}

/// Protocol field and behavior documentation.
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Eip3009 {
    pub from: String,
    pub to: String,
    pub value: String,
    pub valid_after: String,
    pub valid_before: String,
    /// bytes32, 0x+64hex。
    pub nonce: String,
    /// Protocol field and behavior documentation.
    pub signature: String,
}

/// Session authorization signatures live beside this object, not inside it.
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SessionAuthorization {
    pub from: String,
    pub to: String,
    pub value: String,
    pub valid_after: String,
    pub valid_before: String,
    pub nonce: String,
}

/// Protocol field and behavior documentation.
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Witness {
    pub to: String,
    pub valid_after: String,
    /// Required by metered Permit2; absent for exact transfers.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub facilitator: Option<String>,
}

/// Permit2 SignatureTransfer + witness。
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Permit2SigTransfer {
    pub from: String,
    pub token: String,
    pub amount: String,
    /// = methodDetails.permit2.spender(Facilitator proxy)。
    pub spender: String,
    pub nonce: String,
    pub deadline: String,
    pub witness: Witness,
    pub signature: String,
}

/// Protocol field and behavior documentation.
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HashPayload {
    pub from: String,
    pub to: String,
    pub value: String,
    pub tx_hash: String,
}

/// Protocol field and behavior documentation.
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum ChargePayload {
    Authorization(Eip3009),
    Permit2(Permit2SigTransfer),
    Hash(HashPayload),
}

/// Protocol field and behavior documentation.
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Permit2Allowance {
    pub from: String,
    pub token: String,
    /// Protocol field and behavior documentation.
    pub allowance: String,
    pub spender: String,
    /// Protocol field and behavior documentation.
    pub nonce: u64,
    pub expiration: u64,
    pub sig_deadline: u64,
    pub signature: String,
    pub terms_signature: String,
}

/// Protocol field and behavior documentation.
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(tag = "action", rename_all = "camelCase")]
pub enum SessionPayload {
    Open(SessionOpen),
    Topup(SessionTopup),
    Voucher(SessionVoucher),
    Close(SessionClose),
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SessionOpen {
    /// authorization | hash。
    #[serde(rename = "type")]
    pub kind: PayloadKind,
    pub channel_id: String,
    /// Explicit Hash payer; Seller derives it from source when omitted by Buyer.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub from: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub authorization: Option<SessionAuthorization>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub signature: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub hash: Option<String>,
    pub salt: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub authorized_signer: Option<String>,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SessionTopup {
    #[serde(rename = "type")]
    pub kind: PayloadKind,
    pub channel_id: String,
    /// Explicit Hash payer; must agree with the source DID.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub from: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub authorization: Option<SessionAuthorization>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub signature: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub hash: Option<String>,
    pub additional_deposit: String,
    /// Required for authorization mode; direct Hash topups use their tx hash.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub top_up_salt: Option<String>,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SessionVoucher {
    pub channel_id: String,
    /// Protocol field and behavior documentation.
    pub cumulative_amount: String,
    /// Protocol field and behavior documentation.
    pub voucher_signature: String,
    /// Protocol field and behavior documentation.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub payee_signature: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub nonce: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub deadline: Option<String>,
}

/// Protocol field and behavior documentation.
/// Protocol field and behavior documentation.
/// Protocol field and behavior documentation.
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SessionClose {
    pub channel_id: String,
    /// Protocol field and behavior documentation.
    pub cumulative_amount: String,
    /// Protocol field and behavior documentation.
    #[serde(default)]
    pub signature: String,
}

/// Protocol field and behavior documentation.
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "kebab-case")]
pub enum RefundPayload {
    #[serde(rename = "seller-eip3009")]
    SellerEip3009 {
        from: String,
        to: String,
        value: String,
        nonce: String,
        // Implementation detail.
        #[serde(rename = "validAfter")]
        valid_after: String,
        #[serde(rename = "validBefore")]
        valid_before: String,
        signature: String,
    },
    #[serde(rename = "seller-permit2")]
    SellerPermit2 {
        from: String,
        to: String,
        value: String,
        nonce: String,
        signature: String,
    },
}
