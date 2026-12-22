//! Envelope types, encoding, and stateless identity binding.

use serde::{Deserialize, Serialize};

use crate::error::AppPayError;

/// Payment rail name (lowercase), fixed to `"evm"` for this version.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(transparent)]
pub struct MethodName(pub String);

impl MethodName {
    pub fn as_str(&self) -> &str {
        &self.0
    }
}

impl From<&str> for MethodName {
    fn from(s: &str) -> Self {
        MethodName(s.to_ascii_lowercase())
    }
}

/// Values for `challenge.intent`; `refund` bypasses 402 and only appears in receipts / settlement responses.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum IntentName {
    Charge,
    Upto,
    Session,
    Subscription,
    Refund,
}

impl IntentName {
    pub fn as_str(&self) -> &str {
        match self {
            IntentName::Charge => "charge",
            IntentName::Upto => "upto",
            IntentName::Session => "session",
            IntentName::Subscription => "subscription",
            IntentName::Refund => "refund",
        }
    }
}

/// JCS-canonicalized JSON + base64url (no padding). The original string is authoritative.
/// `from_value` uses RFC 8785 JCS (`serde_jcs`, matching Buyer/Facilitator),
/// ensuring opaque/request bytes match the `challenge.id` HMAC byte-for-byte.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(transparent)]
pub struct Base64UrlJson(String);

impl Base64UrlJson {
    /// Construct from a raw base64url string (Buyer echo scenario).
    pub fn from_raw(s: impl Into<String>) -> Self {
        Base64UrlJson(s.into())
    }

    /// Raw base64url string.
    pub fn raw(&self) -> &str {
        &self.0
    }

    pub fn as_str(&self) -> &str {
        &self.0
    }

    /// Base64url (no padding) after JCS canonicalization (RFC 8785). Matching Buyer/Facilitator
    /// ensures byte-for-byte consistency required by challenge.id HMAC / offerId derivation.
    pub fn from_value(v: &serde_json::Value) -> Result<Self, AppPayError> {
        use base64::Engine;
        let json =
            serde_jcs::to_string(v).map_err(|e| AppPayError::InvalidParams(e.to_string()))?;
        Ok(Base64UrlJson(
            base64::engine::general_purpose::URL_SAFE_NO_PAD.encode(json.as_bytes()),
        ))
    }

    /// Decode base64url into a JSON value.
    pub fn decode_value(&self) -> Result<serde_json::Value, AppPayError> {
        self.decode()
    }

    /// Decode base64url into a concrete type.
    pub fn decode<T: serde::de::DeserializeOwned>(&self) -> Result<T, AppPayError> {
        use base64::Engine;
        let bytes = base64::engine::general_purpose::URL_SAFE_NO_PAD
            .decode(&self.0)
            .map_err(|e| AppPayError::InvalidParams(e.to_string()))?;
        serde_json::from_slice(&bytes).map_err(|e| AppPayError::InvalidParams(e.to_string()))
    }
}

/// APP/1 challenge — sent by Seller in a 402 response and echoed unchanged by Buyer.
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Challenge {
    pub id: String,
    pub realm: String,
    /// Fixed to `"app/1"`.
    pub protocol: String,
    pub method: MethodName,
    pub intent: IntentName,
    /// ISO-8601 expiration time.
    pub expires: String,
    pub request: Base64UrlJson,
    /// base64url(JCS) flat map containing `offerId`.
    pub opaque: Base64UrlJson,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub description: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub digest: Option<String>,
}

/// Echoed field subset (excluding description/digest).
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ChallengeEcho {
    pub id: String,
    pub realm: String,
    pub protocol: String,
    pub method: MethodName,
    pub intent: IntentName,
    pub expires: String,
    pub request: Base64UrlJson,
    pub opaque: Base64UrlJson,
}

/// Buyer echo envelope: `Authorization: Payment <base64url(JSON)>`.
#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Credential {
    pub challenge: ChallengeEcho,
    /// Buyer DID: `did:pkh:eip155:<chainId>:<addr>`。
    #[serde(skip_serializing_if = "Option::is_none")]
    pub source: Option<String>,
    /// Polymorphic payload (see [`crate::payload`]); the envelope does not interpret it.
    /// IntentMethod interprets it by type (and action).
    pub payload: serde_json::Value,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum ReceiptStatus {
    Success,
    Pending,
    Failed,
    Timeout,
}

/// Settlement response object. Seller can base64url-encode it directly into `Payment-Receipt`.
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Receipt {
    pub success: bool,
    pub status: ReceiptStatus,
    pub protocol: String,
    pub method: MethodName,
    // intent/offerId/payer are required in successful settlement bodies; failed bodies
    // (status=failed) return null from the backend, so Option covers both forms.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub intent: Option<IntentName>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub offer_id: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub payer: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub reference: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub settled_amount: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub fee: Option<String>,
    pub timestamp: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error_reason: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error_message: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub period: Option<u64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub plan_change_triggered: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub new_sub_id: Option<String>,
}

/// Three HTTP headers (following the MPP message shape and reusing x402 names).
pub const WWW_AUTHENTICATE_HEADER: &str = "www-authenticate";
pub const AUTHORIZATION_HEADER: &str = "authorization";
pub const PAYMENT_RECEIPT_HEADER: &str = "payment-receipt";
pub const PAYMENT_SCHEME: &str = "Payment";

/// Stateless `challenge.id` (optional provenance).
///
/// HMAC input tuple = `protocol | realm | method | intent | request | expires | opaque`.
/// Join with pipes, then apply HMAC-SHA256 → base64url (no padding). Changing any field changes the ID.
pub fn compute_challenge_id(secret: &[u8], c: &Challenge) -> String {
    use base64::Engine;
    use hmac::{Hmac, Mac};
    use sha2::Sha256;

    let input = [
        c.protocol.as_str(),
        c.realm.as_str(),
        c.method.as_str(),
        c.intent.as_str(),
        c.request.raw(),
        c.expires.as_str(),
        c.opaque.raw(),
    ]
    .join("|");

    // HMAC accepts keys of any length; new_from_slice is infallible for this use.
    let mut mac = Hmac::<Sha256>::new_from_slice(secret).expect("HMAC accepts any key length");
    mac.update(input.as_bytes());
    let tag = mac.finalize().into_bytes();
    base64::engine::general_purpose::URL_SAFE_NO_PAD.encode(tag)
}

/// Constant-time comparison of the echoed `challenge.id` with the recomputed value,
/// confirming it was not modified and was issued by this Seller.
pub fn verify_challenge_id(secret: &[u8], c: &Challenge) -> bool {
    let expected = compute_challenge_id(secret, c);
    constant_time_eq(c.id.as_bytes(), expected.as_bytes())
}

fn constant_time_eq(a: &[u8], b: &[u8]) -> bool {
    if a.len() != b.len() {
        return false;
    }
    let mut diff = 0u8;
    for (x, y) in a.iter().zip(b.iter()) {
        diff |= x ^ y;
    }
    diff == 0
}
