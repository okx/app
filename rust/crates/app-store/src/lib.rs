//! Protocol and implementation documentation.
//!
//! Protocol and implementation documentation.
//! Protocol and implementation documentation.
//! Protocol and implementation documentation.
//!
//! Protocol and implementation documentation.
//! Protocol and implementation documentation.

use std::collections::HashMap;
use std::sync::Mutex;

use async_trait::async_trait;
use serde::{de::DeserializeOwned, Deserialize, Serialize};
use serde_json::Value;

use app_protocol::{Challenge, Credential, IntentName, Receipt};

/// A single mutation, separate from the offer's longer business lifecycle.
/// No receipt means submission is in flight or its outcome is unknown: never resubmit.
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PaymentAttempt {
    pub credential_digest: String,
    pub credential: Credential,
    pub receipt: Option<Receipt>,
    #[serde(default)]
    pub applied: bool,
}

/// Trusted HTTP policy, supplied by the application rather than a Buyer header.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ResourceBinding {
    pub method: String,
    pub url: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub scope: Option<String>,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ManagementAttempt {
    pub identity: String,
    pub request: Value,
    pub receipt: Option<Receipt>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum OfferStatus {
    Pending,
    Settling,
    Success,
    Failed,
    /// Protocol field and behavior documentation.
    Timeout,
}

/// Protocol field and behavior documentation.
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct OfferRecord {
    pub offer_id: String,
    pub intent: IntentName,
    pub status: OfferStatus,
    #[serde(default)]
    pub settled_amount: String,
    #[serde(default)]
    pub refunded_total: String,
    /// Protocol field and behavior documentation.
    #[serde(default)]
    pub detail: Value,
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    #[serde(default)]
    pub offered: Value,
    /// Immutable issued quotes; subscription changes may share an offerId.
    #[serde(default)]
    pub challenges: HashMap<String, Challenge>,
    #[serde(default)]
    pub attempts: HashMap<String, PaymentAttempt>,
    #[serde(default)]
    pub current_attempt: Option<String>,
    #[serde(default)]
    pub resource_bindings: HashMap<String, ResourceBinding>,
    #[serde(default)]
    pub management: Option<ManagementAttempt>,
}

impl OfferRecord {
    /// Protocol field and behavior documentation.
    pub fn pending(offer_id: impl Into<String>, intent: IntentName) -> Self {
        OfferRecord {
            offer_id: offer_id.into(),
            intent,
            status: OfferStatus::Pending,
            settled_amount: String::new(),
            refunded_total: "0".to_string(),
            detail: Value::Null,
            offered: Value::Null,
            challenges: HashMap::new(),
            attempts: HashMap::new(),
            current_attempt: None,
            resource_bindings: HashMap::new(),
            management: None,
        }
    }

    /// Protocol field and behavior documentation.
    pub fn detail_as<D: DeserializeOwned>(&self) -> Result<D, StoreError> {
        serde_json::from_value(self.detail.clone()).map_err(|e| StoreError::Decode(e.to_string()))
    }

    /// Protocol field and behavior documentation.
    pub fn set_detail<D: Serialize>(&mut self, d: &D) -> Result<(), StoreError> {
        self.detail = serde_json::to_value(d).map_err(|e| StoreError::Decode(e.to_string()))?;
        Ok(())
    }
}

#[derive(Debug, thiserror::Error)]
pub enum StoreError {
    #[error("duplicate")]
    Duplicate,
    #[error("non-monotonic cumulative amount")]
    NonMonotonic,
    #[error("insufficient channel balance")]
    Insufficient,
    #[error("decode error: {0}")]
    Decode(String),
    #[error("backend error: {0}")]
    Backend(String),
}

/// Protocol field and behavior documentation.
pub type UpdateFn = Box<dyn FnOnce(Option<OfferRecord>) -> Result<OfferRecord, StoreError> + Send>;

/// Protocol field and behavior documentation.
#[async_trait]
pub trait OfferStore: Send + Sync {
    /// Production stores opt in only when updates and all journals are durable.
    fn is_durable(&self) -> bool {
        false
    }
    async fn get(&self, offer_id: &str) -> Result<Option<OfferRecord>, StoreError>;
    /// Protocol field and behavior documentation.
    async fn update(&self, offer_id: &str, f: UpdateFn) -> Result<OfferRecord, StoreError>;
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    async fn list(&self) -> Result<Vec<OfferRecord>, StoreError>;
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    async fn remove(&self, offer_id: &str) -> Result<(), StoreError>;
}

/// Protocol field and behavior documentation.
#[derive(Default)]
pub struct MemoryStore {
    offers: Mutex<HashMap<String, OfferRecord>>,
}

impl MemoryStore {
    pub fn new() -> Self {
        Self::default()
    }
}

#[async_trait]
impl OfferStore for MemoryStore {
    async fn get(&self, offer_id: &str) -> Result<Option<OfferRecord>, StoreError> {
        let map = self
            .offers
            .lock()
            .map_err(|e| StoreError::Backend(e.to_string()))?;
        Ok(map.get(offer_id).cloned())
    }

    async fn update(&self, offer_id: &str, f: UpdateFn) -> Result<OfferRecord, StoreError> {
        let mut map = self
            .offers
            .lock()
            .map_err(|e| StoreError::Backend(e.to_string()))?;
        let cur = map.get(offer_id).cloned();
        let next = f(cur)?;
        map.insert(offer_id.to_string(), next.clone());
        Ok(next)
    }

    async fn list(&self) -> Result<Vec<OfferRecord>, StoreError> {
        let map = self
            .offers
            .lock()
            .map_err(|e| StoreError::Backend(e.to_string()))?;
        Ok(map.values().cloned().collect())
    }

    async fn remove(&self, offer_id: &str) -> Result<(), StoreError> {
        self.offers
            .lock()
            .map_err(|e| StoreError::Backend(e.to_string()))?
            .remove(offer_id);
        Ok(())
    }
}
