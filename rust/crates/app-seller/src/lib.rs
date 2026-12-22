//! Protocol and implementation documentation.
//!
//! Protocol and implementation documentation.
//! Protocol and implementation documentation.
//! Protocol and implementation documentation.
//!
//! Protocol and implementation documentation.
//! Protocol and implementation documentation.

use std::sync::Arc;

use async_trait::async_trait;
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};

use app_facilitator::{
    CancelResult, FacilitatorClient, OfferView, SessionCloseBody, SettleBody, SubCancelBody,
    SubCancelPendingBody, Transactions, TxType, VerifyResult,
};
use app_protocol::intents::RefundRequest;
use app_protocol::{
    compute_challenge_id, verify_challenge_id, AppPayError, Base64UrlJson, Challenge,
    ChallengeEcho, Credential, IntentName, MethodName, Receipt, ReceiptStatus,
};
use app_signer::SellerSigner;
use app_store::{OfferRecord, OfferStatus, OfferStore, StoreError};

pub mod access;
mod http;
mod lifecycle;
mod management;
pub mod methods;
mod session;
mod subscription_identity;
pub use access::{verify_access_proof, VerifiedAccess};
pub use app_store::ResourceBinding;
pub use http::bind_resource;
pub use methods::{SettleMethod, UptoMethod};

/// Protocol field and behavior documentation.
const POLL_INTERVAL_SECS: u64 = 1;
const POLL_MAX_ATTEMPTS: u32 = 5;

/// Protocol field and behavior documentation.
#[derive(Clone, Debug, Default)]
pub struct SettleExtra {
    pub actual_amount: Option<String>,
    pub sync_settle: bool,
}

/// Protocol field and behavior documentation.
/// Protocol field and behavior documentation.
pub struct RefundSpec<'a> {
    pub origin_offer_id: &'a str,
    /// Protocol field and behavior documentation.
    pub refund_offer_id: &'a str,
    pub reason: Option<&'a str>,
    /// Protocol field and behavior documentation.
    pub token: &'a str,
    pub token_name: &'a str,
    pub token_version: &'a str,
    pub chain_id: u64,
    /// Protocol field and behavior documentation.
    pub to: &'a str,
    /// Protocol field and behavior documentation.
    pub value: &'a str,
    pub nonce: &'a str,
    pub valid_after: u64,
    pub valid_before: u64,
    pub sync: bool,
}

/// Protocol field and behavior documentation.
pub type ManagementResponse = Value;

/// Protocol field and behavior documentation.
pub enum HookOutcome {
    Continue,
    Abort { reason: String },
}

/// Protocol field and behavior documentation.
#[async_trait]
pub trait SellerHooks: Send + Sync {
    async fn before_verify(&self, _cred: &Credential) -> HookOutcome {
        HookOutcome::Continue
    }
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    async fn before_settle(&self, _cred: &Credential, _offered: Option<&Value>) -> HookOutcome {
        HookOutcome::Continue
    }
    async fn after_settle(&self, _cred: &Credential, _receipt: &Receipt) {}
    /// Protocol field and behavior documentation.
    async fn on_settle_failure(&self, _cred: &Credential, _receipt: &Receipt) {}
    /// Protocol field and behavior documentation.
    async fn on_settlement_timeout(&self, _cred: &Credential, _receipt: &Receipt) {}
}

/// Protocol field and behavior documentation.
pub struct MethodCtx<'a> {
    pub facilitator: &'a dyn FacilitatorClient,
    pub signer: Option<&'a dyn SellerSigner>,
    pub store: &'a dyn OfferStore,
}

/// Protocol field and behavior documentation.
#[async_trait]
pub trait IntentMethod: Send + Sync {
    fn intent(&self) -> IntentName;

    /// Protocol field and behavior documentation.
    async fn verify(
        &self,
        _ctx: &MethodCtx<'_>,
        _cred: &Credential,
    ) -> Result<VerifyResult, AppPayError> {
        Ok(VerifyResult {
            valid: true,
            payer: None,
            error_reason: None,
            error_message: None,
        })
    }

    /// Protocol field and behavior documentation.
    async fn settle(
        &self,
        ctx: &MethodCtx<'_>,
        cred: &Credential,
        extra: SettleExtra,
    ) -> Result<Receipt, AppPayError>;

    /// Protocol field and behavior documentation.
    async fn respond(&self, _cred: &Credential, _receipt: &Receipt) -> Option<ManagementResponse> {
        None
    }
}

/// Protocol field and behavior documentation.
pub enum HandleOutcome {
    Settled {
        receipt: Box<Receipt>,
        management: Option<ManagementResponse>,
    },
    Rejected {
        reason: String,
    },
}

/// Protocol field and behavior documentation.
pub struct ChallengeSpec {
    /// Protocol field and behavior documentation.
    pub offer_id: String,
    /// Protocol field and behavior documentation.
    pub request: Value,
    /// Protocol field and behavior documentation.
    pub opaque_extra: Option<Value>,
    /// Protocol field and behavior documentation.
    pub expires: String,
}

/// Protocol field and behavior documentation.
/// Protocol field and behavior documentation.
/// Protocol field and behavior documentation.
/// Protocol field and behavior documentation.
/// Protocol field and behavior documentation.
#[derive(Clone, Debug, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ChannelState {
    pub channel_id: String,
    /// Protocol field and behavior documentation.
    pub cumulative: String,
    /// Protocol field and behavior documentation.
    pub voucher: Value,
    /// Protocol field and behavior documentation.
    #[serde(default)]
    pub spent: String,
    /// Protocol field and behavior documentation.
    #[serde(default)]
    pub units: u64,
    #[serde(default)]
    pub payer: String,
    #[serde(default)]
    pub deposit: String,
    #[serde(default)]
    pub channel_contract: String,
    #[serde(default)]
    pub chain_id: u64,
    #[serde(default)]
    pub voucher_signer: String,
    #[serde(default)]
    pub lifecycle: String,
    #[serde(default)]
    pub settled_on_chain: String,
}

/// Protocol field and behavior documentation.
/// Protocol field and behavior documentation.
/// Protocol field and behavior documentation.
/// Protocol field and behavior documentation.
/// Protocol field and behavior documentation.
#[derive(Clone, Debug, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SubState {
    /// Protocol field and behavior documentation.
    pub plan_id: String,
    /// Protocol field and behavior documentation.
    pub next_charge_at: u64,
    /// Protocol field and behavior documentation.
    pub periods_charged: u64,
    /// Protocol field and behavior documentation.
    pub max_periods: u64,
    /// Protocol field and behavior documentation.
    pub period_sec: u64,
    /// Protocol field and behavior documentation.
    #[serde(default)]
    pub status: String,
    #[serde(default)]
    pub sub_id: String,
    #[serde(default)]
    pub payer: String,
    #[serde(default)]
    pub pending_change: Option<Value>,
    /// A submitted period must be reconciled before another charge is sent.
    #[serde(default)]
    pub period_charge: Option<PeriodChargeAttempt>,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PeriodChargeAttempt {
    pub previous_period: u64,
    pub receipt: Option<Receipt>,
}

/// Protocol field and behavior documentation.
pub struct MeterOutcome {
    /// Protocol field and behavior documentation.
    pub spent: String,
    /// Protocol field and behavior documentation.
    pub units: u64,
    /// Protocol field and behavior documentation.
    pub cumulative: String,
    /// Protocol field and behavior documentation.
    pub remaining: String,
}

/// Protocol field and behavior documentation.
pub struct Seller<F: FacilitatorClient> {
    pub realm: String,
    pub recipient: String,
    pub chain_id: u64,
    /// Protocol field and behavior documentation.
    pub secret_key: Option<Vec<u8>>,
    previous_secret_keys: Vec<Vec<u8>>,
    production: bool,
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    poll_pending: bool,
    facilitator: Arc<F>,
    signer: Option<Arc<dyn SellerSigner>>,
    store: Arc<dyn OfferStore>,
    hooks: Option<Arc<dyn SellerHooks>>,
    methods: Vec<Arc<dyn IntentMethod>>,
}

impl<F: FacilitatorClient> Seller<F> {
    pub fn new(
        realm: impl Into<String>,
        recipient: impl Into<String>,
        chain_id: u64,
        facilitator: Arc<F>,
        store: Arc<dyn OfferStore>,
    ) -> Self {
        Seller {
            realm: realm.into(),
            recipient: recipient.into(),
            chain_id,
            secret_key: None,
            previous_secret_keys: Vec::new(),
            production: false,
            poll_pending: false,
            facilitator,
            signer: None,
            store,
            hooks: None,
            methods: Vec::new(),
        }
    }

    pub fn with_secret_key(mut self, key: Vec<u8>) -> Self {
        self.secret_key = Some(key);
        self
    }

    pub fn with_previous_secret_keys(mut self, keys: Vec<Vec<u8>>) -> Result<Self, AppPayError> {
        if self.secret_key.as_ref().map_or(true, Vec::is_empty) || keys.iter().any(Vec::is_empty) {
            return Err(AppPayError::InvalidParams(
                "key rotation requires non-empty active and previous keys".into(),
            ));
        }
        self.previous_secret_keys = keys;
        Ok(self)
    }

    pub fn with_production_mode(mut self) -> Result<Self, AppPayError> {
        self.production = true;
        self.validate_configuration()?;
        Ok(self)
    }

    pub fn requires_bound_transport(&self) -> bool {
        self.production
    }

    fn validate_configuration(&self) -> Result<(), AppPayError> {
        if self.secret_key.as_ref().is_some_and(Vec::is_empty)
            || self.previous_secret_keys.iter().any(Vec::is_empty)
            || (!self.previous_secret_keys.is_empty() && self.secret_key.is_none())
        {
            return Err(AppPayError::InvalidParams(
                "challenge keys must be non-empty; rotation requires an active key".into(),
            ));
        }
        if self.production && (self.secret_key.is_none() || !self.store.is_durable()) {
            return Err(AppPayError::InvalidParams(
                "production requires durable storage and non-empty challenge keys".into(),
            ));
        }
        Ok(())
    }

    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    pub fn with_poll_pending(mut self) -> Self {
        self.poll_pending = true;
        self
    }

    pub fn with_signer(mut self, signer: Arc<dyn SellerSigner>) -> Self {
        self.signer = Some(signer);
        self
    }

    pub fn with_hooks(mut self, hooks: Arc<dyn SellerHooks>) -> Self {
        self.hooks = Some(hooks);
        self
    }

    pub fn register(mut self, method: Arc<dyn IntentMethod>) -> Self {
        self.methods.push(method);
        self
    }

    /// Protocol field and behavior documentation.
    pub fn with_default_methods(self) -> Self {
        self.register(Arc::new(SettleMethod {
            intent: IntentName::Charge,
        }))
        .register(Arc::new(SettleMethod {
            intent: IntentName::Session,
        }))
        .register(Arc::new(SettleMethod {
            intent: IntentName::Subscription,
        }))
        .register(Arc::new(UptoMethod))
    }

    /// Protocol field and behavior documentation.
    pub fn challenge(
        &self,
        intent: IntentName,
        spec: ChallengeSpec,
    ) -> Result<Challenge, AppPayError> {
        self.validate_configuration()?;
        let mut opaque_map = Map::new();
        opaque_map.insert("offerId".to_string(), Value::String(spec.offer_id.clone()));
        if let Some(Value::Object(extra)) = spec.opaque_extra {
            for (k, v) in extra {
                opaque_map.insert(k, v);
            }
        }
        let request = Base64UrlJson::from_value(&spec.request)?;
        let opaque = Base64UrlJson::from_value(&Value::Object(opaque_map))?;
        let mut ch = Challenge {
            id: String::new(),
            realm: self.realm.clone(),
            protocol: "app/1".to_string(),
            method: MethodName("evm".to_string()),
            intent,
            expires: spec.expires,
            request,
            opaque,
            description: None,
            digest: None,
        };
        ch.id = match &self.secret_key {
            Some(sk) => compute_challenge_id(sk, &ch),
            // Quotes in one lifecycle share offerId but need distinct backend
            // deduplication IDs. Without HMAC, provenance comes from the quote store.
            None => lifecycle::fingerprint(&ch)?,
        };
        Ok(ch)
    }

    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    pub async fn record_challenge(&self, ch: &Challenge) -> Result<(), AppPayError> {
        self.record_challenge_internal(ch, None).await
    }

    async fn record_challenge_internal(
        &self,
        ch: &Challenge,
        binding: Option<ResourceBinding>,
    ) -> Result<(), AppPayError> {
        self.validate_configuration()?;
        let Some(offer_id) = ch
            .opaque
            .decode_value()
            .ok()
            .and_then(|v: Value| v.get("offerId").and_then(Value::as_str).map(str::to_string))
            .filter(|s| !s.is_empty())
        else {
            return Err(AppPayError::InvalidParams(
                "challenge opaque missing offerId".into(),
            ));
        };
        let offered = ch.request.decode_value()?;
        let key = lifecycle::quote_key(&challenge_echo(ch))?;
        let snapshot = ch.clone();
        let intent = ch.intent;
        let oid = offer_id.clone();
        self.store
            .update(
                &offer_id,
                Box::new(move |cur| {
                    let mut rec = cur.unwrap_or_else(|| OfferRecord::pending(oid, intent));
                    if rec.intent != intent {
                        return Err(StoreError::Backend("offer intent cannot change".into()));
                    }
                    if let Some(existing) = rec.challenges.get(&key) {
                        if existing.request != snapshot.request {
                            return Err(StoreError::Backend(
                                "challenge identity reused with different terms".into(),
                            ));
                        }
                    }
                    if let Some(binding) = binding {
                        if rec
                            .resource_bindings
                            .get(&key)
                            .is_some_and(|old| old != &binding)
                        {
                            return Err(StoreError::Backend(
                                "issued quote cannot change HTTP binding".into(),
                            ));
                        }
                        rec.resource_bindings.insert(key.clone(), binding);
                    }
                    rec.challenges.insert(key, snapshot);
                    // Implementation detail.
                    if rec.offered.is_null() {
                        rec.offered = offered;
                    }
                    Ok(rec)
                }),
            )
            .await
            .map_err(map_store_err)?;
        Ok(())
    }

    /// Protocol field and behavior documentation.
    pub async fn handle(&self, cred: Credential) -> Result<HandleOutcome, AppPayError> {
        self.handle_operation(cred, None, || async { None }).await
    }

    pub async fn handle_bound(
        &self,
        cred: Credential,
        binding: &ResourceBinding,
    ) -> Result<HandleOutcome, AppPayError> {
        self.handle_operation(cred, Some(binding), || async { None })
            .await
    }

    pub async fn record_bound_challenge(
        &self,
        ch: &Challenge,
        binding: ResourceBinding,
    ) -> Result<(), AppPayError> {
        let binding = bind_resource(&binding.method, &binding.url, binding.scope.as_deref())?;
        self.record_challenge_internal(ch, Some(binding)).await
    }

    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    pub async fn handle_metered<Fut>(
        &self,
        cred: Credential,
        measure: impl FnOnce() -> Fut,
    ) -> Result<HandleOutcome, AppPayError>
    where
        Fut: std::future::Future<Output = String>,
    {
        if cred.challenge.intent != IntentName::Upto {
            return Err(AppPayError::UnsupportedIntent);
        }
        self.handle_operation(cred, None, || async { Some(measure().await) })
            .await
    }

    pub async fn handle_metered_bound<Fut>(
        &self,
        cred: Credential,
        binding: &ResourceBinding,
        measure: impl FnOnce() -> Fut,
    ) -> Result<HandleOutcome, AppPayError>
    where
        Fut: std::future::Future<Output = String>,
    {
        if cred.challenge.intent != IntentName::Upto {
            return Err(AppPayError::UnsupportedIntent);
        }
        self.handle_operation(cred, Some(binding), || async { Some(measure().await) })
            .await
    }

    // Implementation detail.

    /// Protocol field and behavior documentation.
    pub async fn refund(&self, req: &RefundRequest) -> Result<Receipt, AppPayError> {
        Ok(self.facilitator.refund(req).await?)
    }

    /// Protocol field and behavior documentation.
    pub async fn session_close(&self, body: &SessionCloseBody) -> Result<Receipt, AppPayError> {
        Ok(self.facilitator.session_close(body).await?)
    }

    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    ///
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    pub fn gate_access(&self, header: &str) -> Result<VerifiedAccess, AppPayError> {
        verify_access_proof(header, access::DEFAULT_ACCESS_WINDOW_SECS)
    }

    /// Protocol field and behavior documentation.
    pub async fn subscription_charge(
        &self,
        offer_id: &str,
        sync: bool,
    ) -> Result<Receipt, AppPayError> {
        self.charge_subscription_operation(offer_id, sync).await
    }

    /// Protocol field and behavior documentation.
    pub async fn offer(&self, offer_id: &str) -> Result<OfferView, AppPayError> {
        // Best-effort local repair; authoritative query remains usable after restart.
        if let Err(error) = self.reconcile_offer(offer_id).await {
            log::warn!("offer {offer_id}: local reconciliation incomplete: {error}");
        }
        Ok(self.facilitator.offer(offer_id).await?)
    }

    /// Protocol field and behavior documentation.
    pub async fn offer_transactions(
        &self,
        offer_id: &str,
        ty: Option<TxType>,
    ) -> Result<Transactions, AppPayError> {
        Ok(self.facilitator.offer_transactions(offer_id, ty).await?)
    }

    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    pub async fn due_subscriptions(&self, now: u64) -> Vec<String> {
        let recs = match self.store.list().await {
            Ok(r) => r,
            Err(e) => {
                log::warn!("due_subscriptions: store.list failed: {e}");
                return Vec::new();
            }
        };
        let mut confirmed = std::collections::HashSet::new();
        for rec in &recs {
            if rec.intent == IntentName::Subscription
                && self.reconcile_offer(&rec.offer_id).await.is_ok()
            {
                confirmed.insert(rec.offer_id.clone());
            }
        }
        let recs = match self.store.list().await {
            Ok(rows) => rows,
            Err(_) => return Vec::new(),
        };
        recs.into_iter()
            .filter_map(|rec| {
                if rec.intent != IntentName::Subscription || !confirmed.contains(&rec.offer_id) {
                    return None;
                }
                let st: SubState = rec.detail_as().ok()?;
                let due = st.status == "active"
                    && st.next_charge_at <= now
                    && st.max_periods > 0
                    && st.periods_charged < st.max_periods;
                due.then_some(rec.offer_id)
            })
            .collect()
    }

    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    pub async fn run_due_charges(&self, now: u64) -> Vec<(String, Result<Receipt, AppPayError>)> {
        let mut out = Vec::new();
        for oid in self.due_subscriptions(now).await {
            let res = self.subscription_charge(&oid, true).await;
            // Period and natural-month boundaries come from authority, never +30 days.
            let _ = self.reconcile_offer(&oid).await;
            out.push((oid, res));
        }
        out
    }

    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    pub async fn poll_until_settled(&self, offer_id: &str) -> Result<OfferView, AppPayError> {
        let mut view = self.facilitator.offer(offer_id).await?;
        for _ in 0..POLL_MAX_ATTEMPTS {
            if is_terminal_status(&view.status) {
                return Ok(view);
            }
            tokio::time::sleep(std::time::Duration::from_secs(POLL_INTERVAL_SECS)).await;
            view = self.facilitator.offer(offer_id).await?;
        }
        Ok(view)
    }

    /// Protocol field and behavior documentation.
    pub async fn subscription_cancel(
        &self,
        body: &SubCancelBody,
    ) -> Result<CancelResult, AppPayError> {
        let result = self.facilitator.subscription_cancel(body).await?;
        if result.offer_id != body.offer_id {
            return Err(AppPayError::InvalidParams(
                "cancellation returned another offer".into(),
            ));
        }
        if result.success && result.status == "success" {
            let _ = self
                .project_subscription_cancel(&body.offer_id, false)
                .await;
        }
        Ok(result)
    }

    /// Protocol field and behavior documentation.
    pub async fn subscription_cancel_pending(
        &self,
        body: &SubCancelPendingBody,
    ) -> Result<CancelResult, AppPayError> {
        let result = self.facilitator.subscription_cancel_pending(body).await?;
        if result.offer_id != body.offer_id {
            return Err(AppPayError::InvalidParams(
                "cancellation returned another offer".into(),
            ));
        }
        if result.success && result.status == "success" {
            let _ = self.project_subscription_cancel(&body.offer_id, true).await;
        }
        Ok(result)
    }

    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    pub async fn settle_voucher(
        &self,
        voucher_cred: &Credential,
        channel_contract: &str,
        chain_id: u64,
        nonce: &str,
        deadline: &str,
        sync: bool,
    ) -> Result<Receipt, AppPayError> {
        self.settle_voucher_operation(
            voucher_cred,
            channel_contract,
            chain_id,
            nonce,
            deadline,
            sync,
        )
        .await
    }

    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    /// `available = highest − spent`; less than unit_price returns Insufficient.
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    ///
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    pub async fn meter_voucher(
        &self,
        cred: &Credential,
        unit_price: &str,
    ) -> Result<MeterOutcome, AppPayError> {
        self.issued_request(cred).await?;
        self.gate(cred)?;
        self.check_voucher(cred, "voucher", false).await?;
        let offer_id = offer_id_of(cred)?;
        let channel_id = cred.payload["channelId"]
            .as_str()
            .ok_or_else(|| AppPayError::InvalidParams("voucher payload missing channelId".into()))?
            .to_string();
        let new_cum: u128 = cred.payload["cumulativeAmount"]
            .as_str()
            .ok_or_else(|| {
                AppPayError::InvalidParams("voucher payload missing cumulativeAmount".into())
            })?
            .parse()
            .map_err(|_| AppPayError::InvalidParams("cumulativeAmount not a uint128".into()))?;
        let price: u128 = unit_price
            .parse()
            .map_err(|_| AppPayError::InvalidParams("unit_price not a uint128".into()))?;
        if price == 0 {
            return Err(AppPayError::InvalidParams(
                "unit_price must be positive".into(),
            ));
        }
        let voucher_val =
            serde_json::to_value(cred).map_err(|e| AppPayError::InternalError(e.to_string()))?;
        let rec = self
            .store
            .update(
                &offer_id,
                Box::new(move |cur| {
                    let mut rec =
                        cur.ok_or_else(|| StoreError::Backend("channel not opened".into()))?;
                    let mut st: ChannelState = rec.detail_as()?;
                    if st.lifecycle != "OPEN" || st.channel_id != channel_id {
                        return Err(StoreError::Backend(
                            "channel is closing, closed, or mismatched".into(),
                        ));
                    }
                    // Implementation detail.
                    let last: u128 = st.cumulative.parse().unwrap_or(0);
                    if new_cum < last {
                        return Err(StoreError::NonMonotonic);
                    }
                    let spent: u128 = st.spent.parse().unwrap_or(0);
                    // Implementation detail.
                    let available = new_cum.checked_sub(spent).ok_or_else(|| {
                        StoreError::Backend("spent exceeds highest voucher".into())
                    })?;
                    if available < price {
                        return Err(StoreError::Insufficient);
                    }
                    let spent = spent
                        .checked_add(price)
                        .ok_or_else(|| StoreError::Backend("spent overflow".into()))?;
                    let units = st
                        .units
                        .checked_add(1)
                        .ok_or_else(|| StoreError::Backend("units overflow".into()))?;
                    st.cumulative = new_cum.to_string();
                    st.voucher = voucher_val;
                    st.spent = spent.to_string();
                    st.units = units;
                    rec.set_detail(&st)?;
                    Ok(rec)
                }),
            )
            .await
            .map_err(map_store_err)?;
        let st: ChannelState = rec
            .detail_as()
            .map_err(|e| AppPayError::InternalError(e.to_string()))?;
        let highest: u128 = st.cumulative.parse().unwrap_or(0);
        let spent: u128 = st.spent.parse().unwrap_or(0);
        Ok(MeterOutcome {
            remaining: highest.saturating_sub(spent).to_string(),
            spent: st.spent,
            units: st.units,
            cumulative: st.cumulative,
        })
    }

    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    pub async fn settle_stored_voucher(
        &self,
        offer_id: &str,
        channel_contract: &str,
        chain_id: u64,
        nonce: &str,
        deadline: &str,
        sync: bool,
    ) -> Result<Receipt, AppPayError> {
        let rec = self
            .store
            .get(offer_id)
            .await
            .map_err(map_store_err)?
            .ok_or(AppPayError::OfferNotFound)?;
        let state: ChannelState = rec
            .detail_as()
            .map_err(|e| AppPayError::InternalError(e.to_string()))?;
        if state.voucher.is_null() {
            return Err(AppPayError::InvalidParams(
                "no cached voucher for this session offer".into(),
            ));
        }
        let voucher_cred: Credential = serde_json::from_value(state.voucher)
            .map_err(|e| AppPayError::InvalidParams(e.to_string()))?;
        self.settle_voucher(
            &voucher_cred,
            channel_contract,
            chain_id,
            nonce,
            deadline,
            sync,
        )
        .await
    }

    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    #[allow(clippy::too_many_arguments)]
    pub async fn close_channel(
        &self,
        offer_id: &str,
        channel_contract: &str,
        chain_id: u64,
        channel_id: &str,
        cumulative_amount: &str,
        voucher_signature: &str,
        nonce: &str,
        deadline: &str,
        sync: bool,
    ) -> Result<Receipt, AppPayError> {
        self.close_operation(
            offer_id,
            channel_contract,
            chain_id,
            channel_id,
            cumulative_amount,
            voucher_signature,
            nonce,
            deadline,
            sync,
        )
        .await
    }

    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    pub async fn close_from_credential(
        &self,
        cred: &Credential,
        channel_contract: &str,
        chain_id: u64,
        nonce: &str,
        deadline: &str,
        sync: bool,
    ) -> Result<Receipt, AppPayError> {
        self.issued_request(cred).await?;
        // Only CLOSE may outlive the original quote; established channel binding
        // and voucher verification are still mandatory before Seller signing.
        self.check_voucher(cred, "close", true).await?;
        let offer_id = offer_id_of(cred)?;
        let channel_id = cred.payload["channelId"]
            .as_str()
            .ok_or_else(|| AppPayError::InvalidParams("close payload missing channelId".into()))?;
        let cumulative = cred.payload["cumulativeAmount"].as_str().ok_or_else(|| {
            AppPayError::InvalidParams("close payload missing cumulativeAmount".into())
        })?;
        // Implementation detail.
        let voucher_sig = cred.payload["signature"].as_str().unwrap_or("");
        self.close_channel(
            &offer_id,
            channel_contract,
            chain_id,
            channel_id,
            cumulative,
            voucher_sig,
            nonce,
            deadline,
            sync,
        )
        .await
    }

    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    pub async fn close_from_stored_voucher(
        &self,
        offer_id: &str,
        channel_contract: &str,
        chain_id: u64,
        nonce: &str,
        deadline: &str,
        sync: bool,
    ) -> Result<Receipt, AppPayError> {
        let rec = self
            .store
            .get(offer_id)
            .await
            .map_err(map_store_err)?
            .ok_or(AppPayError::OfferNotFound)?;
        let state: ChannelState = rec
            .detail_as()
            .map_err(|e| AppPayError::InternalError(e.to_string()))?;
        if state.voucher.is_null() {
            return Err(AppPayError::InvalidParams(
                "no cached voucher for this session offer (buyer never sent one; use close_channel waiver)".into(),
            ));
        }
        let voucher_sig = state.voucher["payload"]["voucherSignature"]
            .as_str()
            .ok_or_else(|| {
                AppPayError::InvalidParams("cached voucher missing voucherSignature".into())
            })?;
        self.close_channel(
            offer_id,
            channel_contract,
            chain_id,
            &state.channel_id,
            &state.cumulative,
            voucher_sig,
            nonce,
            deadline,
            sync,
        )
        .await
    }

    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    pub async fn refund_signed(&self, spec: RefundSpec<'_>) -> Result<Receipt, AppPayError> {
        let signer = self.signer.as_ref().ok_or_else(|| {
            AppPayError::InvalidParams("refund_signed requires a SellerSigner".into())
        })?;
        let from = signer.address();
        if spec.refund_offer_id.is_empty() || spec.refund_offer_id == spec.origin_offer_id {
            return Err(AppPayError::InvalidParams(
                "refund requires a distinct stable refundOfferId".into(),
            ));
        }
        let identity = lifecycle::fingerprint(&serde_json::json!([
            spec.origin_offer_id,
            spec.refund_offer_id,
            spec.token.to_ascii_lowercase(),
            spec.chain_id,
            from.to_ascii_lowercase(),
            spec.to.to_ascii_lowercase(),
            spec.value,
            spec.reason,
            spec.token_name,
            spec.token_version,
        ]))?;
        if let Some(record) = self
            .store
            .get(spec.refund_offer_id)
            .await
            .map_err(map_store_err)?
        {
            let prior = record
                .management
                .filter(|_| record.intent == IntentName::Refund)
                .ok_or(AppPayError::DuplicateOffer)?;
            if prior.identity != identity {
                return Err(AppPayError::InvalidParams(
                    "refund retry changed original business terms".into(),
                ));
            }
            let mut receipt = prior.receipt.ok_or_else(|| {
                AppPayError::InternalError(
                    "refund outcome unknown; read-only reconciliation required".into(),
                )
            })?;
            self.recover_refund(spec.refund_offer_id, spec.origin_offer_id, &mut receipt)
                .await?;
            self.save_refund_receipt(spec.refund_offer_id, &receipt)
                .await?;
            return Ok(receipt);
        }
        let td = app_signer::seller_auth::refund_eip3009(&app_signer::seller_auth::RefundEip3009 {
            token: spec.token,
            chain_id: spec.chain_id,
            from: from.as_str(),
            to: spec.to,
            value: spec.value,
            valid_after: spec.valid_after,
            valid_before: spec.valid_before,
            nonce: spec.nonce,
            token_name: spec.token_name,
            token_version: spec.token_version,
        });
        let signature = signer
            .sign_typed_data(&td)
            .await
            .map_err(|e| AppPayError::InvalidParams(e.to_string()))?;
        let payload = app_protocol::payload::RefundPayload::SellerEip3009 {
            from: from.clone(),
            to: spec.to.to_string(),
            value: spec.value.to_string(),
            nonce: spec.nonce.to_string(),
            valid_after: spec.valid_after.to_string(),
            valid_before: spec.valid_before.to_string(),
            signature,
        };
        let req = RefundRequest {
            origin_offer_id: spec.origin_offer_id.to_string(),
            refund_offer_id: spec.refund_offer_id.to_string(),
            amount: spec.value.to_string(),
            reason: spec.reason.map(str::to_string),
            payload,
            sync_settle: Some(spec.sync),
        };
        let oid = spec.refund_offer_id.to_owned();
        let request =
            serde_json::to_value(&req).map_err(|e| AppPayError::InvalidParams(e.to_string()))?;
        self.store
            .update(
                spec.refund_offer_id,
                Box::new(move |current| {
                    if current.is_some() {
                        return Err(StoreError::Duplicate);
                    }
                    let mut record = OfferRecord::pending(oid, IntentName::Refund);
                    record.management = Some(app_store::ManagementAttempt {
                        identity,
                        request,
                        receipt: None,
                    });
                    Ok(record)
                }),
            )
            .await
            .map_err(map_store_err)?;
        let receipt = self.facilitator.refund(&req).await?;
        if receipt.protocol != "app/1"
            || receipt.method.as_str() != "evm"
            || receipt
                .intent
                .is_some_and(|intent| intent != IntentName::Refund)
            || receipt
                .offer_id
                .as_deref()
                .is_some_and(|id| id != spec.refund_offer_id)
            || (receipt.status == ReceiptStatus::Success
                && (!receipt.success || receipt.intent.is_none() || receipt.offer_id.is_none()))
        {
            return Err(AppPayError::InvalidParams(
                "refund receipt binding mismatch".into(),
            ));
        }
        self.save_refund_receipt(spec.refund_offer_id, &receipt)
            .await?;
        Ok(receipt)
    }

    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    pub async fn accepted_types(&self, intent: IntentName) -> Result<Vec<String>, AppPayError> {
        let caps = self.facilitator.capabilities().await?;
        let arr = caps
            .intents
            .get(intent.as_str())
            .and_then(|m| m.get("evm"))
            .and_then(|v| v.as_array())
            .ok_or(AppPayError::UnsupportedIntent)?;
        Ok(arr
            .iter()
            .filter_map(|v| v.as_str().map(str::to_string))
            .collect())
    }

    // Implementation detail.

    fn gate(&self, cred: &Credential) -> Result<(), AppPayError> {
        // Provenance is checked against the issued snapshot before Buyer additions.
        let exp = chrono::DateTime::parse_from_rfc3339(&cred.challenge.expires)
            .map_err(|_| AppPayError::InvalidParams("invalid challenge expiry".into()))?;
        if exp <= chrono::Utc::now() {
            return Err(AppPayError::Expired);
        }
        Ok(())
    }

    /// Require every Seller-issued term to be preserved in the Buyer echo.
    fn check_terms_match(
        &self,
        cred: &Credential,
        offered: Option<&Value>,
    ) -> Result<(), AppPayError> {
        let Some(offered) = offered else {
            return Ok(());
        };
        let echoed =
            cred.challenge.request.decode_value().map_err(|e| {
                AppPayError::InvalidParams(format!("echoed request undecodable: {e}"))
            })?;
        if request_is_superset(&echoed, offered) {
            Ok(())
        } else {
            Err(AppPayError::InvalidParams(
                "settle request does not match the offered terms (tampered economic terms)".into(),
            ))
        }
    }

    /// Notify hooks for the first submission result.
    async fn run_settle_hooks(&self, cred: &Credential, receipt: &Receipt) {
        let Some(h) = &self.hooks else { return };
        h.after_settle(cred, receipt).await;
        match receipt.status {
            ReceiptStatus::Failed => h.on_settle_failure(cred, receipt).await,
            ReceiptStatus::Timeout => h.on_settlement_timeout(cred, receipt).await,
            _ => {}
        }
    }

    /// Find the registered method for this intent.
    fn dispatch(&self, cred: &Credential) -> Option<Arc<dyn IntentMethod>> {
        let intent = cred.challenge.intent;
        self.methods.iter().find(|m| m.intent() == intent).cloned()
    }
}

/// Protocol field and behavior documentation.
fn is_terminal_status(s: &str) -> bool {
    matches!(
        s.to_ascii_lowercase().as_str(),
        "success" | "failed" | "timeout"
    )
}

/// Protocol field and behavior documentation.
fn receipt_status_from_str(s: &str) -> Option<ReceiptStatus> {
    match s.to_ascii_lowercase().as_str() {
        "success" => Some(ReceiptStatus::Success),
        "failed" => Some(ReceiptStatus::Failed),
        "timeout" => Some(ReceiptStatus::Timeout),
        _ => None,
    }
}

/// Protocol field and behavior documentation.
/// Protocol field and behavior documentation.
/// Protocol field and behavior documentation.
/// Protocol field and behavior documentation.
/// Protocol field and behavior documentation.
fn request_is_superset(echoed: &Value, offered: &Value) -> bool {
    match (echoed, offered) {
        (Value::Object(e), Value::Object(o)) => o.iter().all(|(k, ov)| {
            e.get(k)
                .map(|ev| request_is_superset(ev, ov))
                .unwrap_or(false)
        }),
        (Value::Array(e), Value::Array(o)) => {
            e.len() == o.len() && e.iter().zip(o).all(|(ev, ov)| request_is_superset(ev, ov))
        }
        (e, o) => e == o,
    }
}

/// Protocol field and behavior documentation.
/// Protocol field and behavior documentation.
/// Protocol field and behavior documentation.
fn sub_state_from_offer(offered: &Value, _now: u64) -> SubState {
    let u64_of = |v: &Value| {
        v.as_u64()
            .or_else(|| v.as_str().and_then(|s| s.parse().ok()))
    };
    let period_sec = offered
        .get("periodSec")
        .and_then(u64_of)
        .filter(|s| *s > 0)
        .unwrap_or(0);
    let max_periods = offered.get("maxPeriods").and_then(u64_of).unwrap_or(0);
    // Implementation detail.
    let periods_charged = offered
        .get("initialCharge")
        .and_then(|ic| ic.get("periods"))
        .and_then(u64_of)
        .unwrap_or(0);
    let plan_id = offered
        .get("plan")
        .and_then(|p| p.get("id"))
        .and_then(|v| v.as_str())
        .unwrap_or_default()
        .to_string();
    SubState {
        plan_id,
        next_charge_at: u64::MAX,
        periods_charged,
        max_periods,
        period_sec,
        status: "reconciling".to_string(),
        ..Default::default()
    }
}

/// Protocol field and behavior documentation.
fn offer_id_of(cred: &Credential) -> Result<String, AppPayError> {
    cred.challenge
        .opaque
        .decode_value()
        .ok()
        .and_then(|v: Value| v.get("offerId").and_then(Value::as_str).map(str::to_string))
        .ok_or_else(|| AppPayError::InvalidParams("credential opaque missing offerId".into()))
}

/// Protocol field and behavior documentation.
fn map_store_err(e: StoreError) -> AppPayError {
    match e {
        StoreError::NonMonotonic => {
            AppPayError::InvalidParams("voucher cumulativeAmount must not decrease".into())
        }
        // Implementation detail.
        StoreError::Insufficient => AppPayError::InsufficientBalance,
        StoreError::Duplicate => AppPayError::DuplicateOffer,
        other => AppPayError::InternalError(other.to_string()),
    }
}

/// Protocol field and behavior documentation.
fn challenge_echo(c: &Challenge) -> ChallengeEcho {
    ChallengeEcho {
        id: c.id.clone(),
        realm: c.realm.clone(),
        protocol: c.protocol.clone(),
        method: c.method.clone(),
        intent: c.intent,
        expires: c.expires.clone(),
        request: c.request.clone(),
        opaque: c.opaque.clone(),
    }
}

pub(crate) fn challenge_from_echo(e: &ChallengeEcho) -> Challenge {
    Challenge {
        id: e.id.clone(),
        realm: e.realm.clone(),
        protocol: e.protocol.clone(),
        method: e.method.clone(),
        intent: e.intent,
        expires: e.expires.clone(),
        request: e.request.clone(),
        opaque: e.opaque.clone(),
        description: None,
        digest: None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    /// Protocol field and behavior documentation.
    fn offered() -> Value {
        json!({
            "amountPerPeriod": "5000",
            "maxPeriods": 12,
            "periodSec": 2592000,
            "periodMode": "calendar_month",
            "currency": "0xtoken",
            "recipient": "0xseller",
            "plan": { "id": "pro_monthly", "tier": 2 },
            "initialCharge": { "periods": 1, "amount": "5000" },
            "methodDetails": { "chainId": 196, "permit2": { "mode": "allowance" } }
        })
    }

    #[test]
    fn honest_buyer_added_fields_pass() {
        // Implementation detail.
        let mut echoed = offered();
        let o = echoed.as_object_mut().unwrap();
        o.insert("permitHash".into(), json!("0xabc"));
        o.insert("subscriptionContract".into(), json!("0xsub"));
        o["methodDetails"]["permit2"]
            .as_object_mut()
            .unwrap()
            .insert("spender".into(), json!("0xsub"));
        assert!(request_is_superset(&echoed, &offered()));
    }

    #[test]
    fn tampered_amount_is_rejected() {
        let mut echoed = offered();
        echoed["amountPerPeriod"] = json!("1000"); // Unauthorized price reduction: 5000 → 1000.
        assert!(!request_is_superset(&echoed, &offered()));
    }

    #[test]
    fn tampered_plan_and_missing_field_rejected() {
        let mut echoed = offered();
        echoed["plan"]["tier"] = json!(9); // Tampered tier.
        assert!(!request_is_superset(&echoed, &offered()));

        let mut dropped = offered();
        dropped.as_object_mut().unwrap().remove("maxPeriods"); // Remove a field already present in the offer.
        assert!(!request_is_superset(&dropped, &offered()));
    }

    #[test]
    fn sub_state_derives_next_charge_and_periods() {
        let st = sub_state_from_offer(&offered(), 1_000);
        assert_eq!(st.period_sec, 2592000);
        assert_eq!(st.max_periods, 12);
        assert_eq!(st.periods_charged, 1);
        assert_eq!(st.next_charge_at, u64::MAX);
        assert_eq!(st.status, "reconciling");
        assert_eq!(st.plan_id, "pro_monthly");
    }

    #[test]
    fn sub_state_calendar_month_has_no_thirty_day_fallback() {
        let mut o = offered();
        o.as_object_mut().unwrap().remove("periodSec");
        let st = sub_state_from_offer(&o, 0);
        assert_eq!(st.period_sec, 0);
    }
}
