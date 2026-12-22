//! `app-protocol` — APP/1 protocol primitives (aligned with Seller SDK sections §4/§5/§6).
//!
//! Pure types, encoding, and stateless identity binding; no HTTP or chain access. Mirrors Ay9c `protocol/`:
//! - [`core`]    Envelope types (Challenge/Credential/Receipt) + Base64UrlJson + headers + HMAC ID
//! - [`intents`] Request structures for each intent
//! - [`payload`] Polymorphic credential payload
//! - [`error`]   [`AppPayError`]

pub mod core;
pub mod error;
pub mod intents;
pub mod payload;

pub use crate::core::{
    compute_challenge_id, verify_challenge_id, Base64UrlJson, Challenge, ChallengeEcho, Credential,
    IntentName, MethodName, Receipt, ReceiptStatus, AUTHORIZATION_HEADER, PAYMENT_RECEIPT_HEADER,
    PAYMENT_SCHEME, WWW_AUTHENTICATE_HEADER,
};
pub use crate::error::AppPayError;

/// Protocol version identifier.
pub const APP_SPEC_VERSION: &str = "APP/1";
