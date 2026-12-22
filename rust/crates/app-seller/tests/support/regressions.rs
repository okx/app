use super::*;
use app_seller::bind_resource;

async fn open_session(seller: &Seller<MockFac>) -> Credential {
    let mut cred = charge_credential("regression-session");
    cred.challenge.intent = IntentName::Session;
    let mut request = cred.challenge.request.decode_value().unwrap();
    request["amount"] = json!("1000");
    request["methodDetails"]["escrowContract"] = json!("escrow");
    cred.challenge.request = Base64UrlJson::from_value(&request).unwrap();
    cred.payload = json!({"action":"open","channelId":"channel","salt":"salt"});
    register(seller, &cred).await;
    seller.handle(cred.clone()).await.unwrap();
    cred
}

fn quote(cred: &Credential) -> app_protocol::Challenge {
    let e = &cred.challenge;
    app_protocol::Challenge {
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

#[tokio::test]
async fn bound_quotes_cannot_cross_routes_or_bypass_binding_on_replay() {
    let fac = Arc::new(MockFac::default());
    let seller = Seller::new(
        "api.merchant.com",
        "0xseller",
        196,
        fac.clone(),
        Arc::new(MemoryStore::new()),
    )
    .with_default_methods();
    let cred = charge_credential("bound");
    let a = bind_resource("get", "https://merchant.example/a?z=2&a=1", None).unwrap();
    let canonical = bind_resource("GET", "https://merchant.example/a?a=1&z=2", None).unwrap();
    assert_eq!(a, canonical);
    seller
        .record_bound_challenge(&quote(&cred), a.clone())
        .await
        .unwrap();
    let b = bind_resource("GET", "https://merchant.example/b", None).unwrap();
    assert!(seller.handle_bound(cred.clone(), &b).await.is_err());
    assert!(seller.handle(cred.clone()).await.is_err());
    assert_eq!(fac.calls.load(Ordering::SeqCst), 0);
    seller.handle_bound(cred.clone(), &canonical).await.unwrap();
    assert!(seller.handle_bound(cred, &b).await.is_err());
    assert_eq!(fac.calls.load(Ordering::SeqCst), 1);
}

#[tokio::test]
async fn current_price_policy_cannot_be_replaced_by_an_old_cheap_quote() {
    let fac = Arc::new(MockFac::default());
    let seller = Seller::new(
        "api.merchant.com",
        "0xseller",
        196,
        fac.clone(),
        Arc::new(MemoryStore::new()),
    )
    .with_default_methods();
    let cred = charge_credential("price");
    register(&seller, &cred).await;
    let mut current = quote(&cred);
    let mut request = current.request.decode_value().unwrap();
    request["amount"] = json!("2000000");
    current.request = Base64UrlJson::from_value(&request).unwrap();
    assert!(seller.check_route_policy(&cred, &current).await.is_err());
    assert_eq!(fac.calls.load(Ordering::SeqCst), 0);
}

#[tokio::test]
async fn plan_change_policy_uses_issued_reference_without_weakening_echo_checks() {
    let fac = Arc::new(MockFac::default());
    let seller = Seller::new(
        "api.merchant.com",
        "0xseller",
        196,
        fac,
        Arc::new(MemoryStore::new()),
    )
    .with_default_methods();
    let cred = subscription_quote(
        &seller,
        "20000",
        2,
        Some("sub-basic"),
        "signed-salt",
        "2099-01-01T00:00:00Z",
    )
    .await;
    let mut current = quote(&cred);
    let mut request = current.request.decode_value().unwrap();
    request["changeFrom"]["fromSubId"] = json!("");
    request["salt"] = json!("fresh-salt");
    request["termsDeadline"] = json!(4102444800u64);
    current.request = Base64UrlJson::from_value(&request).unwrap();
    seller.check_route_policy(&cred, &current).await.unwrap();
    let mut tampered = cred;
    let mut echoed = tampered.challenge.request.decode_value().unwrap();
    echoed["changeFrom"]["fromSubId"] = json!("another-subscription");
    tampered.challenge.request = Base64UrlJson::from_value(&echoed).unwrap();
    assert!(seller
        .check_route_policy(&tampered, &current)
        .await
        .is_err());
}

#[tokio::test]
async fn challenge_rotation_accepts_only_explicit_previous_keys() {
    let fac = Arc::new(MockFac::default());
    let store = Arc::new(MemoryStore::new());
    // Public, non-secret regression inputs; never used with a real service.
    let old = vec![1; 32];
    let active = vec![2; 32];
    let issuer = Seller::new(
        "api.merchant.com",
        "0xseller",
        196,
        fac.clone(),
        store.clone(),
    )
    .with_default_methods()
    .with_secret_key(old.clone());
    let mut cred = charge_credential("rotation");
    let mut signed = quote(&cred);
    signed.id = app_protocol::compute_challenge_id(&old, &signed);
    cred.challenge.id = signed.id.clone();
    issuer.record_challenge(&signed).await.unwrap();
    let current = Seller::new(
        "api.merchant.com",
        "0xseller",
        196,
        fac.clone(),
        store.clone(),
    )
    .with_default_methods()
    .with_secret_key(active.clone());
    assert!(matches!(
        current.handle(cred.clone()).await,
        Err(app_protocol::AppPayError::SignatureInvalid)
    ));
    let rotated = Seller::new(
        "api.merchant.com",
        "0xseller",
        196,
        fac.clone(),
        store.clone(),
    )
    .with_default_methods()
    .with_secret_key(active)
    .with_previous_secret_keys(vec![old])
    .unwrap();
    rotated.handle(cred.clone()).await.unwrap();
    let empty = Seller::new(
        "api.merchant.com",
        "0xseller",
        196,
        fac.clone(),
        store.clone(),
    )
    .with_secret_key(vec![]);
    assert!(empty.record_challenge(&signed).await.is_err());
    assert!(Seller::new("api.merchant.com", "0xseller", 196, fac, store)
        .with_production_mode()
        .is_err());
}

#[tokio::test]
async fn completed_creation_does_not_require_retired_keys_for_scheduling() {
    let fac = Arc::new(MockFac::default());
    let store = Arc::new(MemoryStore::new());
    let issuer = Seller::new(
        "api.merchant.com",
        "0xseller",
        196,
        fac.clone(),
        store.clone(),
    )
    .with_default_methods()
    .with_secret_key(vec![1; 32]);
    let cred = subscription_quote(&issuer, "5000", 1, None, "create", "2099-01-01T00:00:00Z").await;
    issuer.handle(cred).await.unwrap();
    *fac.subscriptions.lock().unwrap() =
        Some(json!({"subscriptions":[authoritative_subscription()]}));
    let rotated = Seller::new("api.merchant.com", "0xseller", 196, fac, store)
        .with_default_methods()
        .with_secret_key(vec![2; 32]);
    assert_eq!(
        rotated.due_subscriptions(100000).await,
        vec!["subscription1"]
    );
}

#[tokio::test]
async fn single_charge_without_initial_hash_recovers_terminal_status() {
    let fac = Arc::new(MockFac::default());
    let seller = Seller::new(
        "api.merchant.com",
        "0xseller",
        196,
        fac.clone(),
        Arc::new(MemoryStore::new()),
    )
    .with_default_methods();
    let cred = charge_credential("pending-no-hash");
    register(&seller, &cred).await;
    fac.pending.store(true, Ordering::SeqCst);
    fac.omit_reference.store(true, Ordering::SeqCst);
    seller.handle(cred.clone()).await.unwrap();
    fac.pending.store(false, Ordering::SeqCst);
    seller.reconcile_offer("pending-no-hash").await.unwrap();
    let HandleOutcome::Settled { receipt, .. } = seller.handle(cred).await.unwrap() else {
        panic!("unexpected reject")
    };
    assert_eq!(receipt.status, ReceiptStatus::Success);
    assert_eq!(fac.calls.load(Ordering::SeqCst), 1);
}

#[tokio::test]
async fn session_recovery_does_not_replace_missing_amount_with_offer_totals() {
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
    let mut cred = open_session(&seller).await;
    cred.payload = json!({"action":"topup","channelId":"channel","topUpSalt":"topup","additionalDeposit":"1000"});
    fac.omit_settled_amount.store(true, Ordering::SeqCst);
    fac.pending.store(true, Ordering::SeqCst);
    seller.handle(cred.clone()).await.unwrap();
    let HandleOutcome::Settled { receipt, .. } = seller.handle(cred).await.unwrap() else {
        panic!("unexpected reject")
    };
    assert_eq!(receipt.status, ReceiptStatus::Success);
    assert!(receipt.settled_amount.is_none());
    let state: ChannelState = store
        .get("regression-session")
        .await
        .unwrap()
        .unwrap()
        .detail_as()
        .unwrap();
    assert_eq!(state.deposit, "2000");
    assert_eq!(fac.calls.load(Ordering::SeqCst), 2);
}

#[tokio::test]
async fn old_pending_transaction_recovers_from_history_not_latest_action() {
    let fac = Arc::new(MockFac::default());
    let store = Arc::new(MemoryStore::new());
    let seller =
        Seller::new("api.merchant.com", "0xseller", 196, fac.clone(), store).with_default_methods();
    let cred = charge_credential("history");
    register(&seller, &cred).await;
    fac.pending.store(true, Ordering::SeqCst);
    seller.handle(cred.clone()).await.unwrap();
    fac.stale_status.store(true, Ordering::SeqCst);
    *fac.history.lock().unwrap() = vec![json!({"reference":"0xtxhash1","status":"success"})];
    let HandleOutcome::Settled { receipt, .. } = seller.handle(cred).await.unwrap() else {
        panic!("unexpected reject")
    };
    assert_eq!(receipt.status, ReceiptStatus::Success);
    assert_eq!(fac.calls.load(Ordering::SeqCst), 1);
}

#[tokio::test]
async fn close_accepts_uint256_deadline_and_records_known_failure() {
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
    open_session(&seller).await;
    fac.close_failure.store(true, Ordering::SeqCst);
    let max = "115792089237316195423570985008687907853269984665640564039457584007913129639935";
    let result = seller
        .close_channel(
            "regression-session",
            "escrow",
            196,
            "channel",
            "0",
            "",
            "1",
            max,
            false,
        )
        .await
        .unwrap();
    assert_eq!(result.status, ReceiptStatus::Failed);
    let record = store.get("regression-session").await.unwrap().unwrap();
    let state: ChannelState = record.detail_as().unwrap();
    assert_eq!(state.lifecycle, "OPEN");
    assert_eq!(
        record.attempts["session:close"]
            .receipt
            .as_ref()
            .unwrap()
            .status,
        ReceiptStatus::Failed
    );
    seller
        .close_channel(
            "regression-session",
            "escrow",
            196,
            "channel",
            "0",
            "",
            "2",
            max,
            false,
        )
        .await
        .unwrap();
    assert_eq!(fac.calls.load(Ordering::SeqCst), 2);
    seller
        .prepare_failed_close_retry("regression-session")
        .await
        .unwrap();
    fac.close_failure.store(false, Ordering::SeqCst);
    seller
        .close_channel(
            "regression-session",
            "escrow",
            196,
            "channel",
            "0",
            "",
            "3",
            max,
            false,
        )
        .await
        .unwrap();
    assert_eq!(fac.calls.load(Ordering::SeqCst), 3);
    assert!(seller
        .prepare_failed_close_retry("regression-session")
        .await
        .is_err());
}

struct RejectSigner;
#[async_trait]
impl app_signer::SellerSigner for RejectSigner {
    fn address(&self) -> String {
        "0xseller".into()
    }
    async fn sign_typed_data(
        &self,
        _: &app_signer::Eip712TypedData,
    ) -> Result<String, app_signer::SignerError> {
        Err(app_signer::SignerError::Rejected("declined".into()))
    }
}

#[tokio::test]
async fn local_signer_failure_does_not_freeze_or_submit_close() {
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
    .with_signer(Arc::new(RejectSigner));
    open_session(&seller).await;
    assert!(seller
        .close_channel(
            "regression-session",
            "escrow",
            196,
            "channel",
            "0",
            "",
            "1",
            "4102444800",
            false
        )
        .await
        .is_err());
    let record = store.get("regression-session").await.unwrap().unwrap();
    assert_eq!(
        record.detail_as::<ChannelState>().unwrap().lifecycle,
        "OPEN"
    );
    assert!(!record.attempts.contains_key("session:close"));
    assert_eq!(fac.calls.load(Ordering::SeqCst), 1);
}

struct ConsumeDuringSigning(Arc<MemoryStore>);
#[async_trait]
impl app_signer::SellerSigner for ConsumeDuringSigning {
    fn address(&self) -> String {
        "0xseller".into()
    }
    async fn sign_typed_data(
        &self,
        _: &app_signer::Eip712TypedData,
    ) -> Result<String, app_signer::SignerError> {
        self.0
            .update(
                "regression-session",
                Box::new(|record| {
                    let mut record = record.unwrap();
                    let mut state: ChannelState = record.detail_as()?;
                    assert_eq!(state.lifecycle, "OPEN");
                    state.spent = "100".into();
                    state.cumulative = "100".into();
                    record.set_detail(&state)?;
                    Ok(record)
                }),
            )
            .await
            .unwrap();
        Ok("payee-signature".into())
    }
}

#[tokio::test]
async fn close_atomically_rechecks_consumption_after_signing() {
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
    .with_signer(Arc::new(ConsumeDuringSigning(store.clone())));
    open_session(&seller).await;
    assert!(seller
        .close_channel(
            "regression-session",
            "escrow",
            196,
            "channel",
            "0",
            "",
            "1",
            "4102444800",
            false
        )
        .await
        .is_err());
    let state: ChannelState = store
        .get("regression-session")
        .await
        .unwrap()
        .unwrap()
        .detail_as()
        .unwrap();
    assert_eq!(state.lifecycle, "OPEN");
    assert_eq!(state.spent, "100");
    assert_eq!(fac.calls.load(Ordering::SeqCst), 1);
}

#[tokio::test]
async fn period_timeout_is_not_posted_again_until_authority_advances() {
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
    seller.handle(cred).await.unwrap();
    *fac.subscriptions.lock().unwrap() =
        Some(json!({"subscriptions":[authoritative_subscription()]}));
    fac.period_timeout.store(true, Ordering::SeqCst);
    seller.run_due_charges(100000).await;
    seller.run_due_charges(100000).await;
    assert_eq!(fac.period_calls.load(Ordering::SeqCst), 1);
    let state: SubState = store
        .get("subscription1")
        .await
        .unwrap()
        .unwrap()
        .detail_as()
        .unwrap();
    assert_eq!(state.status, "reconciling");
    let mut row = authoritative_subscription();
    row["lastChargedPeriod"] = json!(2);
    row["nextChargeableAt"] = json!(200000);
    *fac.subscriptions.lock().unwrap() = Some(json!({"subscriptions":[row]}));
    assert!(seller.due_subscriptions(100000).await.is_empty());
    let state: SubState = store
        .get("subscription1")
        .await
        .unwrap()
        .unwrap()
        .detail_as()
        .unwrap();
    assert_eq!(state.status, "active");
    assert!(state.period_charge.is_none());
}

#[tokio::test]
async fn cancelled_subscription_is_not_reactivated_by_stale_active_row() {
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
    seller.handle(cred).await.unwrap();
    *fac.subscriptions.lock().unwrap() =
        Some(json!({"subscriptions":[authoritative_subscription()]}));
    seller.reconcile_offer("subscription1").await.unwrap();
    seller
        .subscription_cancel(&SubCancelBody {
            offer_id: "subscription1".into(),
            cancel_authorization: json!({}),
            sync_settle: Some(true),
        })
        .await
        .unwrap();
    assert!(seller.due_subscriptions(u64::MAX).await.is_empty());
    let state: SubState = store
        .get("subscription1")
        .await
        .unwrap()
        .unwrap()
        .detail_as()
        .unwrap();
    assert_eq!(state.status, "cancelled");
}

fn refund_spec<'a>(amount: &'a str) -> app_seller::RefundSpec<'a> {
    app_seller::RefundSpec {
        origin_offer_id: "original",
        refund_offer_id: "refund",
        reason: None,
        token: "token",
        token_name: "Token",
        token_version: "1",
        chain_id: 196,
        to: "0xbuyer",
        value: amount,
        nonce: "nonce",
        valid_after: 0,
        valid_before: 4102444800,
        sync: true,
    }
}

#[tokio::test]
async fn rehydration_uses_authoritative_merchant_binding_without_inventing_quotes() {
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
    let row = authoritative_subscription();
    *fac.subscriptions.lock().unwrap() = Some(json!({"subscriptions":[row]}));
    *fac.offer_override.lock().unwrap() = Some(OfferView {
        offer_id: "subscription1".into(),
        intent: IntentName::Subscription,
        status: "success".into(),
        settled_amount: Some("5000".into()),
        refunded_total: None,
        extra: std::collections::HashMap::from([
            ("recipient".into(), json!("0xseller")),
            ("payer".into(), json!("0xbuyer")),
            ("token".into(), json!("0xtoken")),
            ("chainId".into(), json!(196)),
        ]),
    });
    assert_eq!(seller.reconcile_subscriptions("0xbuyer").await.unwrap(), 1);
    let record = store.get("subscription1").await.unwrap().unwrap();
    assert!(record.challenges.is_empty());
    let state: SubState = record.detail_as().unwrap();
    assert_eq!(state.sub_id, "sub-basic");
    assert_eq!(
        seller.due_subscriptions(100000).await,
        vec!["subscription1"]
    );
    let other_store = Arc::new(MemoryStore::new());
    let other = Seller::new(
        "api.merchant.com",
        "other-merchant",
        196,
        fac,
        other_store.clone(),
    )
    .with_default_methods();
    assert_eq!(other.reconcile_subscriptions("0xbuyer").await.unwrap(), 0);
    assert!(other_store.list().await.unwrap().is_empty());
}

#[cfg(feature = "signer")]
#[tokio::test]
async fn expired_saved_voucher_settles_once_and_allows_settled_waiver_close() {
    use alloy::primitives::Signature;
    use std::str::FromStr;
    let channel = format!("0x{}", "ab".repeat(32));
    let contract = format!("0x{}", "11".repeat(20));
    let typed:alloy::dyn_abi::TypedData=serde_json::from_value(json!({
        "domain":{"name":"EVM Payment Channel","version":"1","chainId":196,"verifyingContract":contract},
        "types":{"EIP712Domain":[{"name":"name","type":"string"},{"name":"version","type":"string"},
            {"name":"chainId","type":"uint256"},{"name":"verifyingContract","type":"address"}],
            "Voucher":[{"name":"channelId","type":"bytes32"},{"name":"cumulativeAmount","type":"uint128"}]},
        "primaryType":"Voucher","message":{"channelId":channel,"cumulativeAmount":"100"}
    })).unwrap();
    // Public recovery vector, not a private key or wallet. The recovered signer
    // is a test-only authorizedSigner for this one fixed message.
    let signature = format!(
        "0x79be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798{:064x}1b",
        1
    );
    let signer = Signature::from_str(&signature)
        .unwrap()
        .recover_address_from_prehash(&typed.eip712_signing_hash().unwrap())
        .unwrap();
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
    let mut cred = charge_credential("voucher-journal");
    cred.challenge.intent = IntentName::Session;
    let mut request = cred.challenge.request.decode_value().unwrap();
    request["amount"] = json!("1000");
    request["methodDetails"]["escrowContract"] = json!(contract);
    cred.challenge.request = Base64UrlJson::from_value(&request).unwrap();
    cred.payload = json!({"action":"open","channelId":channel,"salt":"salt","authorizedSigner":signer.to_string()});
    register(&seller, &cred).await;
    seller.handle(cred.clone()).await.unwrap();
    cred.payload = json!({"action":"voucher","channelId":channel,"cumulativeAmount":"100","voucherSignature":signature});
    seller.meter_voucher(&cred, "100").await.unwrap();
    // Register an issuer-owned expired snapshot to exercise the management-only
    // expiry exception without relying on wall-clock sleeps in a regression.
    cred.challenge.expires = "2000-01-01T00:00:00Z".into();
    register(&seller, &cred).await;
    assert!(matches!(
        seller.meter_voucher(&cred, "100").await,
        Err(app_protocol::AppPayError::Expired)
    ));
    fac.pending.store(true, Ordering::SeqCst);
    let receipt = seller
        .settle_voucher(&cred, &contract, 196, "1", "4102444800", false)
        .await
        .unwrap();
    assert_eq!(receipt.status, ReceiptStatus::Pending);
    let state: ChannelState = store
        .get("voucher-journal")
        .await
        .unwrap()
        .unwrap()
        .detail_as()
        .unwrap();
    assert_eq!(state.settled_on_chain, "0");
    let receipt = seller
        .settle_voucher(&cred, &contract, 196, "2", "4102444800", false)
        .await
        .unwrap();
    assert_eq!(receipt.status, ReceiptStatus::Success);
    seller
        .settle_voucher(&cred, &contract, 196, "3", "4102444800", false)
        .await
        .unwrap();
    assert_eq!(fac.calls.load(Ordering::SeqCst), 2);
    let state: ChannelState = store
        .get("voucher-journal")
        .await
        .unwrap()
        .unwrap()
        .detail_as()
        .unwrap();
    assert_eq!(state.settled_on_chain, "100");
    seller
        .close_channel(
            "voucher-journal",
            &contract,
            196,
            &channel,
            "100",
            "",
            "4",
            "4102444800",
            false,
        )
        .await
        .unwrap();
    assert_eq!(fac.calls.load(Ordering::SeqCst), 3);
}

#[tokio::test]
async fn refund_replay_uses_original_result_and_unknown_never_resubmits() {
    let fac = Arc::new(MockFac::default());
    let seller = Seller::new(
        "api.merchant.com",
        "0xseller",
        196,
        fac.clone(),
        Arc::new(MemoryStore::new()),
    )
    .with_signer(Arc::new(MockSigner));
    seller.refund_signed(refund_spec("100")).await.unwrap();
    seller.refund_signed(refund_spec("100")).await.unwrap();
    assert!(seller.refund_signed(refund_spec("200")).await.is_err());
    assert_eq!(fac.refund_calls.load(Ordering::SeqCst), 1);
    let fac = Arc::new(MockFac::default());
    fac.transport_error.store(true, Ordering::SeqCst);
    let seller = Seller::new(
        "api.merchant.com",
        "0xseller",
        196,
        fac.clone(),
        Arc::new(MemoryStore::new()),
    )
    .with_signer(Arc::new(MockSigner));
    assert!(seller.refund_signed(refund_spec("100")).await.is_err());
    assert!(seller.refund_signed(refund_spec("100")).await.is_err());
    assert_eq!(fac.refund_calls.load(Ordering::SeqCst), 1);
}
