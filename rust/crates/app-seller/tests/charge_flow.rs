//! Protocol and implementation documentation.

#[path = "support/regressions.rs"]
mod regressions;
#[path = "support/subscription_recovery.rs"]
mod subscription_recovery;

use std::sync::Arc;

use async_trait::async_trait;
use serde_json::json;

use app_facilitator::{
    CancelResult, Capabilities, FacilitatorClient, FacilitatorError, OfferView, SessionCloseBody,
    SettleBody, SubCancelBody, SubCancelPendingBody, Transactions, TxType, VerifyResult,
};
use app_protocol::intents::RefundRequest;
use app_protocol::{
    Base64UrlJson, ChallengeEcho, Credential, IntentName, MethodName, Receipt, ReceiptStatus,
};
use app_seller::{ChallengeSpec, ChannelState, HandleOutcome, Seller, SubState};
use app_store::{MemoryStore, OfferStatus, OfferStore};
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};

/// Protocol field and behavior documentation.
#[derive(Default)]
struct MockFac {
    captured: std::sync::Mutex<Option<serde_json::Value>>,
    calls: AtomicUsize,
    pending: AtomicBool,
    transport_error: AtomicBool,
    stale_status: AtomicBool,
    last_intent: std::sync::Mutex<Option<IntentName>>,
    subscriptions: std::sync::Mutex<Option<serde_json::Value>>,
    actual_amount: std::sync::Mutex<Option<String>>,
    omit_reference: AtomicBool,
    omit_settled_amount: AtomicBool,
    close_failure: AtomicBool,
    period_timeout: AtomicBool,
    period_calls: AtomicUsize,
    refund_calls: AtomicUsize,
    history: std::sync::Mutex<Vec<serde_json::Value>>,
    offer_override: std::sync::Mutex<Option<OfferView>>,
}

#[async_trait]
impl FacilitatorClient for MockFac {
    async fn subscription_list(
        &self,
        _buyer: &str,
        _offset: usize,
    ) -> Result<serde_json::Value, FacilitatorError> {
        self.subscriptions
            .lock()
            .unwrap()
            .clone()
            .ok_or_else(|| FacilitatorError::Transport("status unavailable".into()))
    }
    async fn settle(&self, body: &SettleBody) -> Result<Receipt, FacilitatorError> {
        if body.challenge.intent == IntentName::Session
            && body.payload["type"] == "hash"
            && body.payload["action"] == "topup"
        {
            // Match the real Facilitator's required registration field.
            let salt = body.payload["topUpSalt"]
                .as_str()
                .expect("missing payload.topUpSalt");
            assert_eq!(salt.len(), 66);
            assert!(salt.starts_with("0x"));
        }
        self.calls.fetch_add(1, Ordering::SeqCst);
        // Let a simultaneous replay observe the in-flight store reservation.
        tokio::task::yield_now().await;
        if self.transport_error.load(Ordering::SeqCst) {
            return Err(FacilitatorError::Transport(
                "connection lost after submit".into(),
            ));
        }
        *self.last_intent.lock().unwrap() = Some(body.challenge.intent);
        *self.actual_amount.lock().unwrap() = body.actual_amount.clone();
        *self.captured.lock().unwrap() = Some(body.payload.clone());
        let opaque = body.challenge.opaque.decode_value().unwrap();
        let offer_id = opaque["offerId"].as_str().unwrap().to_string();
        Ok(Receipt {
            success: true,
            status: if self.pending.load(Ordering::SeqCst) {
                ReceiptStatus::Pending
            } else {
                ReceiptStatus::Success
            },
            protocol: "app/1".into(),
            method: MethodName("evm".into()),
            intent: Some(body.challenge.intent),
            offer_id: Some(offer_id),
            payer: body
                .source
                .as_deref()
                .and_then(|s| s.rsplit(':').next())
                .map(str::to_owned),
            reference: if self.omit_reference.load(Ordering::SeqCst) {
                None
            } else {
                Some(format!("0xtxhash{}", self.calls.load(Ordering::SeqCst)))
            },
            settled_amount: if self.omit_settled_amount.load(Ordering::SeqCst) {
                None
            } else {
                Some("1000000".into())
            },
            period: None,
            plan_change_triggered: None,
            new_sub_id: None,
            fee: Some("0".into()),
            timestamp: "2026-07-10T12:00:05Z".into(),
            error_reason: None,
            error_message: None,
        })
    }

    async fn capabilities(&self) -> Result<Capabilities, FacilitatorError> {
        unimplemented!()
    }
    async fn verify(&self, _b: &SettleBody) -> Result<VerifyResult, FacilitatorError> {
        Ok(VerifyResult {
            valid: true,
            payer: Some("0xbuyer".into()),
            error_reason: None,
            error_message: None,
        })
    }
    async fn refund(&self, _r: &RefundRequest) -> Result<Receipt, FacilitatorError> {
        self.refund_calls.fetch_add(1, Ordering::SeqCst);
        if self.transport_error.load(Ordering::SeqCst) {
            return Err(FacilitatorError::Transport("unknown refund outcome".into()));
        }
        Ok(serde_json::from_value(json!({"success":true,"status":"success","protocol":"app/1","method":"evm",
            "intent":"refund","offerId":_r.refund_offer_id,"payer":"0xseller","reference":"0xrefund",
            "settledAmount":_r.amount,"timestamp":"2026-01-01T00:00:00Z"})).unwrap())
    }
    async fn offer(&self, id: &str) -> Result<OfferView, FacilitatorError> {
        if let Some(view) = self.offer_override.lock().unwrap().clone() {
            return Ok(view);
        }
        Ok(OfferView {
            offer_id: id.into(),
            intent: self.last_intent.lock().unwrap().unwrap(),
            status: "success".into(),
            settled_amount: Some("1000000".into()),
            refunded_total: None,
            extra: std::collections::HashMap::from([(
                "reference".into(),
                json!(if self.stale_status.load(Ordering::SeqCst) {
                    "0xold".to_string()
                } else {
                    format!("0xtxhash{}", self.calls.load(Ordering::SeqCst))
                }),
            )]),
        })
    }
    async fn offer_transactions(
        &self,
        _id: &str,
        _t: Option<TxType>,
    ) -> Result<Transactions, FacilitatorError> {
        Ok(Transactions {
            offer_id: _id.into(),
            settled_amount: None,
            refunded_total: None,
            transactions: self.history.lock().unwrap().clone(),
        })
    }
    async fn session_close(&self, _b: &SessionCloseBody) -> Result<Receipt, FacilitatorError> {
        self.calls.fetch_add(1, Ordering::SeqCst);
        if self.close_failure.load(Ordering::SeqCst) {
            return Ok(serde_json::from_value(json!({"success":false,"status":"failed","protocol":"app/1","method":"evm",
                "intent":null,"offerId":null,"payer":null,"errorReason":"invalid_params","errorMessage":"invalid close",
                "timestamp":"2026-01-01T00:00:00Z"})).unwrap());
        }
        Ok(Receipt {
            success: true,
            status: ReceiptStatus::Success,
            protocol: "app/1".into(),
            method: MethodName("evm".into()),
            intent: Some(IntentName::Session),
            offer_id: Some(_b.offer_id.clone()),
            payer: Some("0xbuyer".into()),
            reference: Some("0xclose".into()),
            settled_amount: Some(_b.cumulative_amount.clone()),
            period: None,
            plan_change_triggered: None,
            new_sub_id: None,
            fee: None,
            timestamp: "2026-11-24T00:00:00Z".into(),
            error_reason: None,
            error_message: None,
        })
    }
    async fn subscription_charge(&self, _id: &str, _s: bool) -> Result<Receipt, FacilitatorError> {
        self.period_calls.fetch_add(1, Ordering::SeqCst);
        if self.transport_error.load(Ordering::SeqCst) {
            return Err(FacilitatorError::Transport("unknown period outcome".into()));
        }
        Ok(serde_json::from_value(json!({"success":true,"status":if self.period_timeout.load(Ordering::SeqCst){"timeout"}else{"success"},
            "protocol":"app/1","method":"evm","intent":"subscription","offerId":_id,
            "payer":"0xbuyer","reference":"0xperiod","period":2,"timestamp":"2026-01-01T00:00:00Z"})).unwrap())
    }
    async fn subscription_cancel(
        &self,
        _b: &SubCancelBody,
    ) -> Result<CancelResult, FacilitatorError> {
        Ok(CancelResult {
            success: true,
            status: "success".into(),
            offer_id: _b.offer_id.clone(),
            reference: Some("0xcancel".into()),
            extra: Default::default(),
        })
    }
    async fn subscription_cancel_pending(
        &self,
        _b: &SubCancelPendingBody,
    ) -> Result<CancelResult, FacilitatorError> {
        Ok(CancelResult {
            success: true,
            status: "success".into(),
            offer_id: _b.offer_id.clone(),
            reference: Some("0xcancel-pending".into()),
            extra: Default::default(),
        })
    }
}

fn charge_credential(offer_id: &str) -> Credential {
    Credential {
        challenge: ChallengeEcho {
            id: "cid".into(),
            realm: "api.merchant.com".into(),
            protocol: "app/1".into(),
            method: MethodName("evm".into()),
            intent: IntentName::Charge,
            // Far-future so the gate's Tier2 expiry check passes regardless of test date.
            expires: "2099-01-01T00:00:00Z".into(),
            request: Base64UrlJson::from_value(&json!({
                "amount": "1000000", "currency": "0xtoken", "recipient": "0xseller",
                "methodDetails": {"chainId": 196, "acceptedTypes": ["authorization"]}
            }))
            .unwrap(),
            opaque: Base64UrlJson::from_value(&json!({"offerId": offer_id})).unwrap(),
        },
        source: Some("did:pkh:eip155:196:0xbuyer".into()),
        payload: json!({
            "type": "authorization", "from": "0xbuyer", "to": "0xseller",
            "value": "1000000", "validAfter": "0", "validBefore": "1783946700",
            "nonce": "0x7f", "signature": "0xsig"
        }),
    }
}

#[tokio::test]
async fn charge_end_to_end() {
    let store = Arc::new(MemoryStore::new());
    let seller = Seller::new(
        "api.merchant.com",
        "0xseller",
        196,
        Arc::new(MockFac::default()),
        store.clone(),
    )
    .with_default_methods();

    let cred = charge_credential("550e8400");
    register(&seller, &cred).await;
    let out = seller.handle(cred).await.expect("handle ok");

    match out {
        HandleOutcome::Settled { receipt, .. } => {
            assert!(receipt.success);
            assert_eq!(receipt.offer_id.as_deref(), Some("550e8400"));
            assert_eq!(receipt.settled_amount.as_deref(), Some("1000000"));
        }
        HandleOutcome::Rejected { reason } => panic!("unexpected reject: {reason}"),
    }

    // Implementation detail.
    let rec = store
        .get("550e8400")
        .await
        .unwrap()
        .expect("offer recorded");
    assert_eq!(rec.status, OfferStatus::Success);
    assert_eq!(rec.settled_amount, "1000000");
}

/// Protocol field and behavior documentation.
struct MockSigner;

#[async_trait]
impl app_signer::SellerSigner for MockSigner {
    fn address(&self) -> String {
        "0xseller".into()
    }
    async fn sign_typed_data(
        &self,
        _td: &app_signer::Eip712TypedData,
    ) -> Result<String, app_signer::SignerError> {
        Ok("0xpayeesig".into())
    }
}

/// Protocol field and behavior documentation.
#[tokio::test]
async fn gate_rejects_expired_challenge() {
    let seller = Seller::new(
        "api.merchant.com",
        "0xseller",
        196,
        Arc::new(MockFac::default()),
        Arc::new(MemoryStore::new()),
    )
    .with_default_methods();

    let mut cred = charge_credential("exp1");
    cred.challenge.expires = "2000-01-01T00:00:00Z".into(); // In the past.
    register(&seller, &cred).await;
    // Implementation detail.
    let res = seller.handle(cred).await;
    assert!(
        matches!(res, Err(app_protocol::AppPayError::Expired)),
        "expired challenge must be rejected with Expired"
    );
}

/// Protocol field and behavior documentation.
/// Protocol field and behavior documentation.
#[tokio::test]
async fn settle_voucher_rejects_unknown_channel_before_payee_signing() {
    let fac = Arc::new(MockFac::default());
    let seller = Seller::new(
        "api.merchant.com",
        "0xseller",
        196,
        fac.clone(),
        Arc::new(MemoryStore::new()),
    )
    .with_signer(Arc::new(MockSigner));

    let voucher = Credential {
        challenge: ChallengeEcho {
            id: "cid".into(),
            realm: "api.merchant.com".into(),
            protocol: "app/1".into(),
            method: MethodName("evm".into()),
            intent: IntentName::Session,
            expires: "2099-01-01T00:00:00Z".into(),
            request: Base64UrlJson::from_value(&json!({"amount": "0"})).unwrap(),
            opaque: Base64UrlJson::from_value(&json!({"offerId": "sess1"})).unwrap(),
        },
        source: Some("did:pkh:eip155:196:0xbuyer".into()),
        payload: json!({
            "action": "voucher", "channelId": "0xchan",
            "cumulativeAmount": "450000", "voucherSignature": "0xvsig"
        }),
    };

    let result = seller
        .settle_voucher(&voucher, "0xchannelcontract", 196, "42", "1999999999", true)
        .await;
    assert!(result.is_err());
    assert!(fac.captured.lock().unwrap().is_none());
}

async fn register(seller: &Seller<MockFac>, cred: &Credential) {
    let e = &cred.challenge;
    seller
        .record_challenge(&app_protocol::Challenge {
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
        })
        .await
        .unwrap();
}

async fn subscription_quote(
    seller: &Seller<MockFac>,
    amount: &str,
    tier: u64,
    change: Option<&str>,
    salt: &str,
    expiry: &str,
) -> Credential {
    let mut request = json!({"amount":"5000", "amountPerPeriod":amount, "currency":"0xtoken", "recipient":"0xseller",
        "methodDetails":{"chainId":196,"acceptedTypes":["permit2"]}, "plan":{"id":format!("plan{tier}"),"tier":tier},
        "maxPeriods":12,"periodSec":0,"periodMode":"calendar_month","initialCharge":{"periods":0,"amount":"0"}});
    request["amount"] = json!(amount);
    if let Some(from) = change {
        request["changeFrom"] = json!({"fromSubId":from,"effectiveAt":if tier == 1 { "period_end" } else { "immediate" }});
    }
    let ch = seller
        .challenge(
            IntentName::Subscription,
            ChallengeSpec {
                offer_id: "subscription1".into(),
                request,
                opaque_extra: Some(json!({"quote":salt})),
                expires: expiry.into(),
            },
        )
        .unwrap();
    seller.record_challenge(&ch).await.unwrap();
    let mut cred = charge_credential("subscription1");
    cred.challenge = app_protocol::ChallengeEcho {
        id: ch.id,
        realm: ch.realm,
        protocol: ch.protocol,
        method: ch.method,
        intent: ch.intent,
        expires: ch.expires,
        request: ch.request,
        opaque: ch.opaque,
    };
    let mut signed = cred.challenge.request.decode_value().unwrap();
    signed["salt"] = json!(salt);
    signed["permitHash"] = json!("0xpermit");
    cred.challenge.request = Base64UrlJson::from_value(&signed).unwrap();
    cred
}

#[tokio::test]
async fn subscription_upgrade_downgrade_and_identical_replays_settle_once_each() {
    let store = Arc::new(MemoryStore::new());
    let fac = Arc::new(MockFac::default());
    let seller = Seller::new(
        "api.merchant.com",
        "0xseller",
        196,
        fac.clone(),
        store.clone(),
    )
    .with_default_methods();
    let basic =
        subscription_quote(&seller, "5000", 1, None, "create", "2099-01-01T00:00:00Z").await;
    seller.handle(basic.clone()).await.unwrap();
    let pro = subscription_quote(
        &seller,
        "20000",
        2,
        Some("sub-basic"),
        "upgrade",
        "2099-01-01T00:00:00Z",
    )
    .await;
    assert_ne!(basic.challenge.id, pro.challenge.id);
    seller.handle(pro.clone()).await.unwrap();
    seller.handle(pro.clone()).await.unwrap();
    let state: SubState = store
        .get("subscription1")
        .await
        .unwrap()
        .unwrap()
        .detail_as()
        .unwrap();
    assert_eq!(state.plan_id, "plan2");
    assert_eq!(state.status, "reconciling");
    let down = subscription_quote(
        &seller,
        "5000",
        1,
        Some("sub-pro"),
        "downgrade",
        "2099-01-01T00:00:00Z",
    )
    .await;
    seller.handle(down.clone()).await.unwrap();
    seller.handle(down).await.unwrap();
    let state: SubState = store
        .get("subscription1")
        .await
        .unwrap()
        .unwrap()
        .detail_as()
        .unwrap();
    assert_eq!(state.plan_id, "plan2");
    assert!(state.pending_change.is_some());
    assert_eq!(fac.calls.load(Ordering::SeqCst), 3);
    let mut tampered = pro;
    tampered.payload["signature"] = json!("0xother");
    assert!(seller.handle(tampered).await.is_err());
    assert_eq!(fac.calls.load(Ordering::SeqCst), 3);
}

#[tokio::test]
async fn immutable_quote_snapshots_survive_another_quote_for_same_offer() {
    let fac = Arc::new(MockFac::default());
    let seller = Seller::new(
        "api.merchant.com",
        "0xseller",
        196,
        fac.clone(),
        Arc::new(MemoryStore::new()),
    )
    .with_default_methods()
    .with_secret_key(b"public-test-hmac-fixture".to_vec());
    let basic =
        subscription_quote(&seller, "5000", 1, None, "create", "2099-01-01T00:00:00Z").await;
    let _pro = subscription_quote(
        &seller,
        "20000",
        2,
        Some("sub-basic"),
        "change",
        "2099-01-01T00:00:00Z",
    )
    .await;
    seller.handle(basic.clone()).await.unwrap();
    let mut forged = basic;
    let mut request = forged.challenge.request.decode_value().unwrap();
    request["amountPerPeriod"] = json!("1");
    forged.challenge.request = Base64UrlJson::from_value(&request).unwrap();
    assert!(seller.handle(forged).await.is_err());
    assert_eq!(fac.calls.load(Ordering::SeqCst), 1);
}

#[tokio::test]
async fn pending_recovery_after_expiry_does_not_submit_again_or_trust_old_transaction() {
    let fac = Arc::new(MockFac::default());
    fac.pending.store(true, Ordering::SeqCst);
    let store = Arc::new(MemoryStore::new());
    let seller = Seller::new(
        "api.merchant.com",
        "0xseller",
        196,
        fac.clone(),
        store.clone(),
    )
    .with_default_methods();
    let mut cred = charge_credential("recover");
    cred.challenge.expires = (chrono::Utc::now() + chrono::Duration::seconds(1)).to_rfc3339();
    register(&seller, &cred).await;
    seller.handle(cred.clone()).await.unwrap();
    tokio::time::sleep(std::time::Duration::from_millis(1100)).await;
    match seller.handle(cred).await.unwrap() {
        HandleOutcome::Settled { receipt, .. } => {
            assert_eq!(receipt.status, ReceiptStatus::Success)
        }
        _ => panic!(),
    }
    assert_eq!(fac.calls.load(Ordering::SeqCst), 1);
}

#[tokio::test]
async fn concurrent_identical_requests_submit_once() {
    let fac = Arc::new(MockFac::default());
    let seller = Seller::new(
        "api.merchant.com",
        "0xseller",
        196,
        fac.clone(),
        Arc::new(MemoryStore::new()),
    )
    .with_default_methods();
    let cred = charge_credential("concurrent");
    register(&seller, &cred).await;
    let (a, b) = tokio::join!(seller.handle(cred.clone()), seller.handle(cred));
    assert!(a.is_ok() || b.is_ok());
    assert_eq!(fac.calls.load(Ordering::SeqCst), 1);
}

#[tokio::test]
async fn upto_replay_does_not_measure_twice_and_forwards_actual_unchanged() {
    let fac = Arc::new(MockFac::default());
    let seller = Seller::new(
        "api.merchant.com",
        "0xseller",
        196,
        fac.clone(),
        Arc::new(MemoryStore::new()),
    )
    .with_default_methods();
    let mut cred = charge_credential("metered");
    cred.challenge.intent = IntentName::Upto;
    register(&seller, &cred).await;
    seller
        .handle_metered(cred.clone(), || async { "5010".into() })
        .await
        .unwrap();
    seller
        .handle_metered(cred, || async {
            panic!("a replay must not deliver/measure service again")
        })
        .await
        .unwrap();
    assert_eq!(fac.actual_amount.lock().unwrap().as_deref(), Some("5010"));
    assert_eq!(fac.calls.load(Ordering::SeqCst), 1);
}

#[tokio::test]
async fn session_topup_pending_is_not_spendable_and_each_salt_applies_once() {
    let fac = Arc::new(MockFac::default());
    let store = Arc::new(MemoryStore::new());
    let seller = Seller::new(
        "api.merchant.com",
        "0xseller",
        196,
        fac.clone(),
        store.clone(),
    )
    .with_default_methods();
    let mut cred = charge_credential("funding");
    cred.challenge.intent = IntentName::Session;
    let mut req = cred.challenge.request.decode_value().unwrap();
    req["amount"] = json!("1000");
    req["methodDetails"]["escrowContract"] = json!("0xescrow");
    cred.challenge.request = Base64UrlJson::from_value(&req).unwrap();
    cred.payload = json!({"action":"open","channelId":"0xchannel","salt":"open"});
    register(&seller, &cred).await;
    seller.handle(cred.clone()).await.unwrap();
    cred.payload = json!({"action":"topup","channelId":"0xchannel","topUpSalt":"top1","additionalDeposit":"1000"});
    fac.pending.store(true, Ordering::SeqCst);
    fac.stale_status.store(true, Ordering::SeqCst);
    seller.handle(cred.clone()).await.unwrap();
    seller.handle(cred.clone()).await.unwrap();
    let state: ChannelState = store
        .get("funding")
        .await
        .unwrap()
        .unwrap()
        .detail_as()
        .unwrap();
    assert_eq!(state.deposit, "1000");
    assert_eq!(fac.calls.load(Ordering::SeqCst), 2);
    fac.stale_status.store(false, Ordering::SeqCst);
    seller.handle(cred.clone()).await.unwrap();
    seller.handle(cred).await.unwrap();
    let state: ChannelState = store
        .get("funding")
        .await
        .unwrap()
        .unwrap()
        .detail_as()
        .unwrap();
    assert_eq!(state.deposit, "2000");
    assert_eq!(fac.calls.load(Ordering::SeqCst), 2);
}

#[tokio::test]
async fn session_hash_topup_without_salt_applies_each_transaction_once() {
    let fac = Arc::new(MockFac::default());
    let store = Arc::new(MemoryStore::new());
    let seller = Seller::new(
        "api.merchant.com",
        "0xseller",
        196,
        fac.clone(),
        store.clone(),
    )
    .with_default_methods();
    let buyer = "0x1111111111111111111111111111111111111111";
    let mut cred = charge_credential("hash-funding");
    cred.source = Some(format!("did:pkh:eip155:196:{buyer}"));
    cred.challenge.intent = IntentName::Session;
    let mut req = cred.challenge.request.decode_value().unwrap();
    req["amount"] = json!("1000");
    req["methodDetails"]["escrowContract"] = json!("0xescrow");
    req["methodDetails"]["acceptedTypes"] = json!(["hash"]);
    req["methodDetails"]["feePayer"] = json!(false);
    cred.challenge.request = Base64UrlJson::from_value(&req).unwrap();
    cred.payload = json!({"action":"open", "type":"hash", "channelId":"0xchannel",
        "salt":"open", "hash":format!("0x{}", "a".repeat(64))});
    register(&seller, &cred).await;
    seller.handle(cred.clone()).await.unwrap();

    cred.payload = json!({"action":"topup", "type":"hash", "channelId":"0xchannel",
        "additionalDeposit":"1000", "hash":format!("0x{}", "b".repeat(64))});
    let typed: app_protocol::payload::SessionTopup =
        serde_json::from_value(cred.payload.clone()).unwrap();
    assert!(typed.top_up_salt.is_none());
    assert!(serde_json::to_value(typed)
        .unwrap()
        .get("topUpSalt")
        .is_none());

    // Invalid inputs fail before reserving a mutation or calling Facilitator.
    for hash in [
        serde_json::Value::Null,
        json!("0x1234"),
        json!(format!("0x{}", "0".repeat(64))),
    ] {
        let mut invalid = cred.clone();
        invalid.payload["hash"] = hash;
        assert!(seller.handle(invalid).await.is_err());
    }
    let mut authorization = cred.clone();
    authorization.payload["type"] = json!("authorization");
    assert!(seller.handle(authorization).await.is_err());
    assert_eq!(fac.calls.load(Ordering::SeqCst), 1);

    fac.pending.store(true, Ordering::SeqCst);
    fac.stale_status.store(true, Ordering::SeqCst);
    seller.handle(cred.clone()).await.unwrap();
    seller.handle(cred.clone()).await.unwrap();
    let state: ChannelState = store
        .get("hash-funding")
        .await
        .unwrap()
        .unwrap()
        .detail_as()
        .unwrap();
    assert_eq!(state.deposit, "1000");
    let outbound = fac.captured.lock().unwrap().clone().unwrap();
    assert_eq!(outbound["from"], buyer);
    assert_eq!(outbound["hash"], cred.payload["hash"]);
    let salt = outbound["topUpSalt"].as_str().unwrap();
    assert_eq!(salt.len(), 66);
    assert!(salt.starts_with("0x"));
    assert!(cred.payload.get("topUpSalt").is_none());

    fac.stale_status.store(false, Ordering::SeqCst);
    seller.handle(cred.clone()).await.unwrap();
    seller.handle(cred.clone()).await.unwrap();
    let state: ChannelState = store
        .get("hash-funding")
        .await
        .unwrap()
        .unwrap()
        .detail_as()
        .unwrap();
    assert_eq!(state.deposit, "2000");
    assert_eq!(fac.calls.load(Ordering::SeqCst), 2);

    // Adding a salt or changing the amount cannot make the same tx a new topup.
    for (key, value) in [
        ("topUpSalt", "another-salt"),
        ("additionalDeposit", "2000"),
        ("channelId", "another-channel"),
    ] {
        let mut altered = cred.clone();
        altered.payload[key] = json!(value);
        assert!(seller.handle(altered).await.is_err());
    }
    assert_eq!(fac.calls.load(Ordering::SeqCst), 2);
    fac.pending.store(false, Ordering::SeqCst);
    cred.payload["hash"] = json!(format!("0x{}", "c".repeat(64)));
    seller.handle(cred.clone()).await.unwrap();
    seller.handle(cred).await.unwrap();
    let state: ChannelState = store
        .get("hash-funding")
        .await
        .unwrap()
        .unwrap()
        .detail_as()
        .unwrap();
    assert_eq!(state.deposit, "3000");
    assert_eq!(fac.calls.load(Ordering::SeqCst), 3);
}

fn authoritative_subscription() -> serde_json::Value {
    json!({"offerId":"subscription1","subId":"sub-basic","chainIndex":196,"payer":"0xbuyer",
        "planId":"plan1","planTier":1,"token":"0xtoken","amountPerPeriod":"5000",
        "maxPeriods":12,"periodMode":1,"periodSec":0,"initialChargePeriods":0,"initialChargeAmount":"0",
        "isActive":true,"serviceEnded":false,"currentPeriod":1,"lastChargedPeriod":1,"nextChargeableAt":100000})
}

#[tokio::test]
async fn authoritative_progress_drives_scheduler_and_read_outage_disables_it() {
    let fac = Arc::new(MockFac::default());
    let store = Arc::new(MemoryStore::new());
    let seller = Seller::new(
        "api.merchant.com",
        "0xseller",
        196,
        fac.clone(),
        store.clone(),
    )
    .with_default_methods();
    let cred = subscription_quote(&seller, "5000", 1, None, "create", "2099-01-01T00:00:00Z").await;
    seller.handle(cred.clone()).await.unwrap();
    assert!(seller.due_subscriptions(u64::MAX).await.is_empty());
    *fac.subscriptions.lock().unwrap() =
        Some(json!({"subscriptions":[authoritative_subscription()]}));
    assert_eq!(
        seller.due_subscriptions(100000).await,
        vec!["subscription1"]
    );
    let state: SubState = store
        .get("subscription1")
        .await
        .unwrap()
        .unwrap()
        .detail_as()
        .unwrap();
    assert_eq!(state.periods_charged, 1);
    assert_eq!(state.next_charge_at, 100000);
    assert_eq!(state.status, "active");
    *fac.subscriptions.lock().unwrap() = None;
    assert!(seller.due_subscriptions(100000).await.is_empty());
    assert_eq!(fac.calls.load(Ordering::SeqCst), 1);
}

#[tokio::test]
async fn period_end_change_keeps_current_plan_until_authority_links_successor() {
    let fac = Arc::new(MockFac::default());
    let store = Arc::new(MemoryStore::new());
    let seller = Seller::new(
        "api.merchant.com",
        "0xseller",
        196,
        fac.clone(),
        store.clone(),
    )
    .with_default_methods();
    let pro = subscription_quote(&seller, "20000", 2, None, "create", "2099-01-01T00:00:00Z").await;
    seller.handle(pro).await.unwrap();
    let down = subscription_quote(
        &seller,
        "5000",
        1,
        Some("sub-pro"),
        "down",
        "2099-01-01T00:00:00Z",
    )
    .await;
    seller.handle(down).await.unwrap();
    let mut pro_row = authoritative_subscription();
    pro_row["subId"] = json!("sub-pro");
    pro_row["planId"] = json!("plan2");
    pro_row["planTier"] = json!(2);
    *fac.subscriptions.lock().unwrap() = Some(json!({"subscriptions":[pro_row.clone()]}));
    seller.reconcile_offer("subscription1").await.unwrap();
    let state: SubState = store
        .get("subscription1")
        .await
        .unwrap()
        .unwrap()
        .detail_as()
        .unwrap();
    assert_eq!(state.plan_id, "plan2");
    assert!(state.pending_change.is_some());
    pro_row["isActive"] = json!(false);
    pro_row["changedToSubId"] = json!("sub-basic");
    *fac.subscriptions.lock().unwrap() =
        Some(json!({"subscriptions":[pro_row,authoritative_subscription()]}));
    seller.reconcile_offer("subscription1").await.unwrap();
    let state: SubState = store
        .get("subscription1")
        .await
        .unwrap()
        .unwrap()
        .detail_as()
        .unwrap();
    assert_eq!(state.plan_id, "plan1");
    assert_eq!(state.sub_id, "sub-basic");
    assert!(state.pending_change.is_none());
}

#[tokio::test]
async fn expired_session_rejects_new_funding_but_allows_bound_zero_waiver_close_once() {
    let fac = Arc::new(MockFac::default());
    let store = Arc::new(MemoryStore::new());
    let seller = Seller::new(
        "api.merchant.com",
        "0xseller",
        196,
        fac.clone(),
        store.clone(),
    )
    .with_default_methods()
    .with_signer(Arc::new(MockSigner));
    let mut cred = charge_credential("channel1");
    cred.challenge.intent = IntentName::Session;
    cred.challenge.expires = "2000-01-01T00:00:00Z".into();
    let mut request = cred.challenge.request.decode_value().unwrap();
    request["methodDetails"]["escrowContract"] = json!("0xescrow");
    request["amount"] = json!("1000");
    cred.challenge.request = Base64UrlJson::from_value(&request).unwrap();
    cred.payload = json!({"action":"open","channelId":"0xchannel","salt":"open"});
    register(&seller, &cred).await;
    let open = cred.clone();
    store
        .update(
            "channel1",
            Box::new(move |cur| {
                let mut rec = cur.unwrap();
                rec.set_detail(&ChannelState {
                    channel_id: "0xchannel".into(),
                    payer: "0xbuyer".into(),
                    voucher_signer: "0xbuyer".into(),
                    channel_contract: "0xescrow".into(),
                    chain_id: 196,
                    deposit: "1000".into(),
                    cumulative: "0".into(),
                    spent: "0".into(),
                    settled_on_chain: "0".into(),
                    lifecycle: "OPEN".into(),
                    ..Default::default()
                })?;
                rec.attempts.insert(
                    "session:open".into(),
                    app_store::PaymentAttempt {
                        credential_digest: "fixture".into(),
                        credential: open,
                        receipt: Some(Receipt {
                            success: true,
                            status: ReceiptStatus::Success,
                            protocol: "app/1".into(),
                            method: MethodName("evm".into()),
                            intent: Some(IntentName::Session),
                            offer_id: Some("channel1".into()),
                            payer: Some("0xbuyer".into()),
                            reference: None,
                            settled_amount: Some("1000".into()),
                            period: None,
                            plan_change_triggered: None,
                            new_sub_id: None,
                            fee: None,
                            timestamp: "2026-11-24T00:00:00Z".into(),
                            error_reason: None,
                            error_message: None,
                        }),
                        applied: true,
                    },
                );
                Ok(rec)
            }),
        )
        .await
        .unwrap();
    cred.payload = json!({"action":"topup","channelId":"0xchannel","topUpSalt":"top1","additionalDeposit":"1000"});
    assert!(matches!(
        seller.handle(cred.clone()).await,
        Err(app_protocol::AppPayError::Expired)
    ));
    cred.payload =
        json!({"action":"close","channelId":"0xchannel","cumulativeAmount":"0","signature":""});
    assert!(seller
        .close_from_credential(&cred, "0xwrong", 196, "1", "1999999999", true)
        .await
        .is_err());
    let mut wrong = cred.clone();
    wrong.source = Some("did:pkh:eip155:196:0xother".into());
    assert!(seller
        .close_from_credential(&wrong, "0xescrow", 196, "1", "1999999999", true)
        .await
        .is_err());
    assert_eq!(fac.calls.load(Ordering::SeqCst), 0);
    for nonce in ["1", "2"] {
        assert_eq!(
            seller
                .close_from_credential(&cred, "0xescrow", 196, nonce, "1999999999", true)
                .await
                .unwrap()
                .status,
            ReceiptStatus::Success
        );
    }
    assert_eq!(fac.calls.load(Ordering::SeqCst), 1);
    let state: ChannelState = store
        .get("channel1")
        .await
        .unwrap()
        .unwrap()
        .detail_as()
        .unwrap();
    assert_eq!(state.lifecycle, "CLOSED");
}

#[tokio::test]
async fn transport_unknown_and_pending_replays_never_resubmit() {
    for unknown in [false, true] {
        let fac = Arc::new(MockFac::default());
        fac.pending.store(true, Ordering::SeqCst);
        fac.transport_error.store(unknown, Ordering::SeqCst);
        let seller = Seller::new(
            "api.merchant.com",
            "0xseller",
            196,
            fac.clone(),
            Arc::new(MemoryStore::new()),
        )
        .with_default_methods();
        let cred = charge_credential("once");
        register(&seller, &cred).await;
        let first = seller.handle(cred.clone()).await;
        assert_eq!(first.is_err(), unknown);
        fac.stale_status.store(true, Ordering::SeqCst);
        let second = seller.handle(cred.clone()).await;
        if unknown {
            assert!(second.is_err());
        } else {
            match second.unwrap() {
                HandleOutcome::Settled { receipt, .. } => {
                    assert_eq!(receipt.status, ReceiptStatus::Pending)
                }
                _ => panic!(),
            }
        }
        fac.stale_status.store(false, Ordering::SeqCst);
        let _ = seller.handle(cred).await;
        assert_eq!(fac.calls.load(Ordering::SeqCst), 1);
    }
}
