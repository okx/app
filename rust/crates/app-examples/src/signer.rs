//! Local-key EIP-712 seller signer (feature = "signer").
//!
//! Implements [`app_signer::SellerSigner`] by parsing the SDK's `Eip712TypedData`
//! into an alloy `TypedData`, computing the EIP-712 signing hash, and signing it
//! with a local private key. Used for the payee `SettleAuthorization` /
//! `CloseAuthorization` (session) and `seller-eip3009` (refund) signatures.
//!
//! Demo only — a production seller signs via a wallet/KMS, never a raw env key.

use async_trait::async_trait;

use app_signer::{Eip712TypedData, SellerSigner, SignerError};

/// EIP-712 signer backed by a local secp256k1 private key.
pub struct ExampleSigner {
    inner: alloy::signers::local::PrivateKeySigner,
}

impl ExampleSigner {
    /// Build from env `SELLER_PRIVATE_KEY` (`0x` + 64 hex). The address must equal
    /// the seller `recipient` / channel payee for the facilitator to accept it.
    pub fn from_env() -> Self {
        let pk = crate::env("SELLER_PRIVATE_KEY");
        ExampleSigner {
            inner: pk.parse().expect("SELLER_PRIVATE_KEY must be 0x + 64 hex"),
        }
    }

    /// The signer's address (lowercase `0x`).
    pub fn address_lower(&self) -> String {
        self.inner.address().to_string().to_lowercase()
    }
}

#[async_trait]
impl SellerSigner for ExampleSigner {
    fn address(&self) -> String {
        self.address_lower()
    }

    async fn sign_typed_data(&self, td: &Eip712TypedData) -> Result<String, SignerError> {
        use alloy::signers::SignerSync;

        // SDK typed-data → alloy TypedData (standard EIP-712 JSON shape).
        let v = serde_json::to_value(td).map_err(|e| SignerError::Backend(e.to_string()))?;
        let typed: alloy::dyn_abi::TypedData =
            serde_json::from_value(v).map_err(|e| SignerError::Backend(e.to_string()))?;
        let hash = typed
            .eip712_signing_hash()
            .map_err(|e| SignerError::Backend(e.to_string()))?;
        let sig = self
            .inner
            .sign_hash_sync(&hash)
            .map_err(|e| SignerError::Backend(e.to_string()))?;
        Ok(format!("0x{}", hex::encode(sig.as_bytes())))
    }
}
