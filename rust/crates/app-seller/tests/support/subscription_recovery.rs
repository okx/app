use super::*;

const PAYER: &str = "0x1111111111111111111111111111111111111111";
const MERCHANT: &str = "0x2222222222222222222222222222222222222222";
const TOKEN: &str = "0x3333333333333333333333333333333333333333";
const CONTRACT: &str = "0x4444444444444444444444444444444444444444";
const FACILITATOR: &str = "0x5555555555555555555555555555555555555555";
const OLD: &str = "0xaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
const TRANSACTION: &str = "0xbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";

fn request(tier: u8, from: Option<&str>, salt: u8) -> serde_json::Value {
    let price = if tier == 1 { "5000" } else { "20000" };
    let mut request = json!({"amount":price,"amountPerPeriod":price,"currency":TOKEN,"recipient":MERCHANT,
        "subscriptionContract":CONTRACT,"facilitator":FACILITATOR,
        "methodDetails":{"chainId":196,"acceptedTypes":["permit2"],"permit2":{"mode":"allowance"}},
        "plan":{"id":format!("plan{tier}"),"tier":tier},"maxPeriods":12,
        "periodSec":0,"periodMode":"calendar_month","startAt":0,
        "initialCharge":{"periods":0,"amount":"0"},"termsDeadline":4102444800u64,
        "salt":format!("0x{}",hex::encode([salt;32])),"permitHash":format!("0x{}","cc".repeat(32))});
    if let Some(from) = from {
        request["changeFrom"] =
            json!({"fromSubId":from,"effectiveAt":if tier == 1 {"period_end"} else {"immediate"}});
    }
    request
}

async fn credential(seller: &Seller<MockFac>, request: serde_json::Value) -> Credential {
    let challenge = seller
        .challenge(
            IntentName::Subscription,
            ChallengeSpec {
                offer_id: "recovery-subscription".into(),
                request,
                opaque_extra: None,
                expires: "2099-01-01T00:00:00Z".into(),
            },
        )
        .unwrap();
    seller.record_challenge(&challenge).await.unwrap();
    let mut cred = charge_credential("recovery-subscription");
    cred.challenge = ChallengeEcho {
        id: challenge.id,
        realm: challenge.realm,
        protocol: challenge.protocol,
        method: challenge.method,
        intent: challenge.intent,
        expires: challenge.expires,
        request: challenge.request,
        opaque: challenge.opaque,
    };
    cred.source = Some(format!("did:pkh:eip155:196:{PAYER}"));
    cred.payload = json!({"type":"permit2","from":PAYER,"token":TOKEN,"spender":CONTRACT});
    cred
}

fn view(sub_id: &str, plan: &str) -> OfferView {
    serde_json::from_value(
        json!({"offerId":"recovery-subscription","intent":"subscription","status":"success",
        "chainId":196,"payer":PAYER,"recipient":MERCHANT,"token":TOKEN,"reference":TRANSACTION,
        "subscription":{"subId":sub_id,"planId":plan}}),
    )
    .unwrap()
}

fn row(sub_id: &str, tier: u8) -> serde_json::Value {
    let mut row = authoritative_subscription();
    row["offerId"] = json!("recovery-subscription");
    row["subId"] = json!(sub_id);
    row["payer"] = json!(PAYER);
    row["token"] = json!(TOKEN);
    row["planId"] = json!(format!("plan{tier}"));
    row["planTier"] = json!(tier);
    row["amountPerPeriod"] = json!(if tier == 1 { "5000" } else { "20000" });
    row
}

// Public EIP-712 test vector; this ID is checked independently by a typed-data
// implementation in the module unit tests. No private key or live wallet is used.
const PRO: &str = "0x7d4427804ca9b9382bccc1f08717450f883c15666c9b6daca3fe62407bab0f30";
const BASIC: &str = "0x951eb5b1b982178788707d155aea69ce96dcb7387ec86976eabddcd752fe2e07";

#[tokio::test]
async fn pending_hashless_upgrade_recovers_without_old_list_row_then_allows_downgrade() {
    let fac = Arc::new(MockFac::default());
    let store = Arc::new(MemoryStore::new());
    let seller =
        Seller::new("realm", MERCHANT, 196, fac.clone(), store.clone()).with_default_methods();
    // Do not permit the predecessor record, list lineage or an earlier offer
    // success to resolve this operation before the callback exposes its own ID.
    *fac.offer_override.lock().unwrap() = Some(view(OLD, "plan1"));
    fac.pending.store(true, Ordering::SeqCst);
    fac.omit_reference.store(true, Ordering::SeqCst);
    let pro = credential(&seller, request(2, Some(OLD), 1)).await;
    seller.handle(pro.clone()).await.unwrap();
    // Reproduce the wire's empty-string reference, not merely a missing value.
    store
        .update(
            "recovery-subscription",
            Box::new(|cur| {
                let mut rec = cur.unwrap();
                for attempt in rec.attempts.values_mut() {
                    attempt.receipt.as_mut().unwrap().reference = Some(String::new());
                }
                Ok(rec)
            }),
        )
        .await
        .unwrap();
    *fac.offer_override.lock().unwrap() = Some(view(PRO, "plan2"));
    *fac.subscriptions.lock().unwrap() = Some(json!({"subscriptions":[row(PRO,2)]}));
    seller
        .reconcile_offer("recovery-subscription")
        .await
        .unwrap();
    seller
        .reconcile_offer("recovery-subscription")
        .await
        .unwrap();
    let rec = store.get("recovery-subscription").await.unwrap().unwrap();
    let state: SubState = rec.detail_as().unwrap();
    assert_eq!(state.sub_id, PRO);
    assert_eq!(state.status, "active");
    let attempt = rec.attempts.values().next().unwrap();
    assert!(attempt.applied);
    assert_eq!(
        attempt.receipt.as_ref().unwrap().status,
        ReceiptStatus::Success
    );
    assert_eq!(
        attempt.receipt.as_ref().unwrap().reference.as_deref(),
        Some(TRANSACTION)
    );
    assert_eq!(
        fac.calls.load(Ordering::SeqCst),
        1,
        "read-only recovery must not settle again"
    );
    let down = credential(&seller, request(1, Some(PRO), 2)).await;
    let HandleOutcome::Settled { receipt, .. } = seller.handle(down.clone()).await.unwrap() else {
        panic!()
    };
    assert_eq!(receipt.status, ReceiptStatus::Pending);
    assert_eq!(fac.calls.load(Ordering::SeqCst), 2);
    // Scheduled downgrade callback retains current Pro and binds its pending ID.
    let mut scheduled = view(PRO, "plan2");
    scheduled.extra.get_mut("subscription").unwrap()["pendingChange"] = json!({"newSubId":BASIC});
    *fac.offer_override.lock().unwrap() = Some(scheduled.clone());
    seller
        .reconcile_offer("recovery-subscription")
        .await
        .unwrap();
    let rec = store.get("recovery-subscription").await.unwrap().unwrap();
    assert!(rec
        .attempts
        .values()
        .any(|attempt| attempt.receipt.as_ref().unwrap().status == ReceiptStatus::Pending));
    scheduled
        .extra
        .insert("reference".into(), json!(format!("0x{}", "dd".repeat(32))));
    *fac.offer_override.lock().unwrap() = Some(scheduled);
    seller
        .reconcile_offer("recovery-subscription")
        .await
        .unwrap();
    let state: SubState = store
        .get("recovery-subscription")
        .await
        .unwrap()
        .unwrap()
        .detail_as()
        .unwrap();
    assert_eq!(state.sub_id, PRO);
    assert!(state.pending_change.is_some());
    seller.handle(down).await.unwrap();
    assert_eq!(fac.calls.load(Ordering::SeqCst), 2);
    // At period end authority may drop the Pro row as well.
    *fac.subscriptions.lock().unwrap() = Some(json!({"subscriptions":[row(BASIC,1)]}));
    seller
        .reconcile_offer("recovery-subscription")
        .await
        .unwrap();
    let state: SubState = store
        .get("recovery-subscription")
        .await
        .unwrap()
        .unwrap()
        .detail_as()
        .unwrap();
    assert_eq!(state.sub_id, BASIC);
    assert_eq!(state.plan_id, "plan1");
    assert!(state.pending_change.is_none());
}

#[tokio::test]
async fn unrelated_success_cannot_clear_a_pending_hashless_change() {
    let fac = Arc::new(MockFac::default());
    let store = Arc::new(MemoryStore::new());
    let seller =
        Seller::new("realm", MERCHANT, 196, fac.clone(), store.clone()).with_default_methods();
    *fac.offer_override.lock().unwrap() = Some(view(OLD, "plan1"));
    fac.pending.store(true, Ordering::SeqCst);
    fac.omit_reference.store(true, Ordering::SeqCst);
    let pro = credential(&seller, request(2, Some(OLD), 1)).await;
    seller.handle(pro).await.unwrap();
    let good = view(PRO, "plan2");
    let mut cases = vec![view(OLD, "plan1"), view(OLD, "plan2")];
    for (key, value) in [
        ("recipient", json!(TOKEN)),
        ("payer", json!(MERCHANT)),
        ("token", json!(MERCHANT)),
        ("chainId", json!(1)),
        ("reference", json!("")),
        ("reference", json!("not-a-transaction")),
    ] {
        let mut bad = good.clone();
        bad.extra.insert(key.into(), value);
        cases.push(bad);
    }
    let mut bad_plan = good.clone();
    bad_plan.extra.get_mut("subscription").unwrap()["planId"] = json!("other-plan");
    cases.push(bad_plan);
    for bad in cases {
        *fac.offer_override.lock().unwrap() = Some(bad);
        let _ = seller.reconcile_offer("recovery-subscription").await;
        let rec = store.get("recovery-subscription").await.unwrap().unwrap();
        assert!(rec
            .attempts
            .values()
            .all(|a| a.receipt.as_ref().unwrap().status == ReceiptStatus::Pending && !a.applied));
    }
    let down = credential(&seller, request(1, Some(PRO), 2)).await;
    assert!(seller.handle(down).await.is_err());
    assert_eq!(
        fac.calls.load(Ordering::SeqCst),
        1,
        "unresolved changes must still block new settlement"
    );
}
