//! Protocol and implementation documentation.
//!
//! Protocol and implementation documentation.
//! Protocol and implementation documentation.
//! Protocol and implementation documentation.
//! Protocol and implementation documentation.
//!
//! Protocol and implementation documentation.

use app_protocol::AppPayError;

/// Protocol field and behavior documentation.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct VerifiedAccess {
    /// Protocol field and behavior documentation.
    pub payer: String,
    /// Protocol field and behavior documentation.
    pub sub_id: String,
}

/// Protocol field and behavior documentation.
pub const DEFAULT_ACCESS_WINDOW_SECS: u64 = 300;

/// Protocol field and behavior documentation.
#[cfg(feature = "signer")]
pub fn verify_access_proof(
    header_value: &str,
    window_secs: u64,
) -> Result<VerifiedAccess, AppPayError> {
    use alloy::primitives::{keccak256, Address, Signature, B256, U256};
    use base64::{engine::general_purpose::STANDARD as B64, Engine};
    use std::str::FromStr;

    let bad = |m: String| AppPayError::InvalidParams(m);

    let raw = B64
        .decode(header_value.trim())
        .map_err(|e| bad(format!("bad base64: {e}")))?;
    let proof: serde_json::Value =
        serde_json::from_slice(&raw).map_err(|e| bad(format!("bad proof JSON: {e}")))?;
    let sub_id = proof["subId"]
        .as_str()
        .ok_or_else(|| bad("proof missing subId".into()))?;
    let payer = proof["payer"]
        .as_str()
        .ok_or_else(|| bad("proof missing payer".into()))?;
    let timestamp = proof["timestamp"]
        .as_u64()
        .ok_or_else(|| bad("proof missing timestamp".into()))?;
    let sig_hex = proof["signature"]
        .as_str()
        .ok_or_else(|| bad("proof missing signature".into()))?;

    let now = chrono::Utc::now().timestamp().max(0) as u64;
    if timestamp > now.saturating_add(30) || now.saturating_sub(timestamp) > window_secs {
        return Err(AppPayError::Expired);
    }

    // inner = keccak256( subId(32B) ‖ payer(20B, packed) ‖ timestamp(32B big-endian) )
    let sub = B256::from_str(sub_id.trim()).map_err(|e| bad(format!("bad subId: {e}")))?;
    let addr = Address::from_str(payer.trim()).map_err(|e| bad(format!("bad payer: {e}")))?;
    let ts = U256::from(timestamp).to_be_bytes::<32>();
    let mut buf = Vec::with_capacity(84);
    buf.extend_from_slice(sub.as_slice());
    buf.extend_from_slice(addr.as_slice());
    buf.extend_from_slice(&ts);
    let inner = keccak256(&buf);

    let sig =
        Signature::from_str(sig_hex.trim()).map_err(|e| bad(format!("bad signature: {e}")))?;
    let recovered = sig
        .recover_address_from_msg(inner.as_slice())
        .map_err(|e| bad(format!("recover failed: {e}")))?;
    if recovered != addr {
        return Err(AppPayError::SignatureInvalid);
    }
    Ok(VerifiedAccess {
        payer: payer.to_string(),
        sub_id: sub_id.to_string(),
    })
}

/// Protocol field and behavior documentation.
#[cfg(not(feature = "signer"))]
pub fn verify_access_proof(
    _header_value: &str,
    _window_secs: u64,
) -> Result<VerifiedAccess, AppPayError> {
    Err(AppPayError::InvalidParams(
        "APP-Access verification needs ecrecover — rebuild with `--features signer`".into(),
    ))
}
