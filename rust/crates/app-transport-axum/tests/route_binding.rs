use app_facilitator::*;
use app_protocol::{intents::RefundRequest, *};
use app_seller::{bind_resource, ChallengeSpec, Seller};
use app_store::MemoryStore;
use app_transport_axum::{run_bound, run_metered_bound, GuardOutcome};
use async_trait::async_trait;
use axum::http::{HeaderMap, HeaderValue};
use base64::Engine;
use serde_json::json;
use std::sync::{
    atomic::{AtomicUsize, Ordering},
    Arc,
};

#[derive(Default)]
struct OfflineFac(AtomicUsize);
#[async_trait]
impl FacilitatorClient for OfflineFac {
    async fn settle(&self, body: &SettleBody) -> Result<Receipt, FacilitatorError> {
        self.0.fetch_add(1, Ordering::SeqCst);
        Ok(serde_json::from_value(json!({"success":true,"status":"success","protocol":"app/1","method":"evm",
            "intent":body.challenge.intent,"offerId":body.challenge.opaque.decode_value().unwrap()["offerId"],
            "payer":"buyer","reference":"transaction","settledAmount":body.actual_amount.as_deref().unwrap_or("1000"),
            "timestamp":"2026-01-01T00:00:00Z"})).unwrap())
    }
    async fn verify(&self, _: &SettleBody) -> Result<VerifyResult, FacilitatorError> {
        Ok(VerifyResult {
            valid: true,
            payer: Some("buyer".into()),
            error_reason: None,
            error_message: None,
        })
    }
    async fn capabilities(&self) -> Result<Capabilities, FacilitatorError> {
        unreachable!("offline test")
    }
    async fn refund(&self, _: &RefundRequest) -> Result<Receipt, FacilitatorError> {
        unreachable!("offline test")
    }
    async fn offer(&self, _: &str) -> Result<OfferView, FacilitatorError> {
        unreachable!("offline test")
    }
    async fn offer_transactions(
        &self,
        _: &str,
        _: Option<TxType>,
    ) -> Result<Transactions, FacilitatorError> {
        unreachable!("offline test")
    }
    async fn session_close(&self, _: &SessionCloseBody) -> Result<Receipt, FacilitatorError> {
        unreachable!("offline test")
    }
    async fn subscription_charge(&self, _: &str, _: bool) -> Result<Receipt, FacilitatorError> {
        unreachable!("offline test")
    }
    async fn subscription_cancel(
        &self,
        _: &SubCancelBody,
    ) -> Result<CancelResult, FacilitatorError> {
        unreachable!("offline test")
    }
    async fn subscription_cancel_pending(
        &self,
        _: &SubCancelPendingBody,
    ) -> Result<CancelResult, FacilitatorError> {
        unreachable!("offline test")
    }
}

fn issue(seller: &Seller<OfflineFac>, intent: IntentName) -> Challenge {
    seller.challenge(intent,ChallengeSpec{offer_id:"route-offer".into(),request:json!({"amount":"1000",
        "currency":"token","recipient":"merchant","methodDetails":{"chainId":196,"acceptedTypes":["authorization"]}}),
        opaque_extra:None,expires:"2099-01-01T00:00:00Z".into()}).unwrap()
}

fn authorization(challenge: &Challenge) -> HeaderMap {
    let value = json!({"challenge":challenge,"source":"did:pkh:eip155:196:buyer",
        "payload":{"type":"authorization","from":"buyer","value":"1000"}});
    let encoded = base64::engine::general_purpose::URL_SAFE_NO_PAD
        .encode(serde_json::to_vec(&value).unwrap());
    let mut headers = HeaderMap::new();
    headers.insert(
        "authorization",
        HeaderValue::from_str(&format!("PAYMENT {encoded}")).unwrap(),
    );
    headers
}

#[tokio::test]
async fn bound_transport_rejects_cross_route_before_any_facilitator_request() {
    let fac = Arc::new(OfflineFac::default());
    let seller = Seller::new(
        "realm",
        "merchant",
        196,
        fac.clone(),
        Arc::new(MemoryStore::new()),
    )
    .with_default_methods();
    let a = bind_resource("GET", "https://merchant.example/a", None).unwrap();
    let b = bind_resource("GET", "https://merchant.example/b", None).unwrap();
    let ch = issue(&seller, IntentName::Charge);
    let result = run_bound(&seller, &HeaderMap::new(), &a, || Ok(ch.clone()))
        .await
        .unwrap();
    assert!(matches!(result, GuardOutcome::Challenge(_)));
    let headers = authorization(&ch);
    assert!(run_bound(&seller, &headers, &b, || Ok(ch.clone()))
        .await
        .is_err());
    assert_eq!(fac.0.load(Ordering::SeqCst), 0);
    assert!(matches!(
        run_bound(&seller, &headers, &a, || Ok(ch.clone()))
            .await
            .unwrap(),
        GuardOutcome::Settled { .. }
    ));
    assert_eq!(fac.0.load(Ordering::SeqCst), 1);
    assert!(run_bound(&seller, &headers, &b, || Ok(ch.clone()))
        .await
        .is_err());
    assert_eq!(fac.0.load(Ordering::SeqCst), 1);
}

#[tokio::test]
async fn bound_metering_replay_does_not_run_the_service_twice() {
    let fac = Arc::new(OfflineFac::default());
    let seller = Seller::new(
        "realm",
        "merchant",
        196,
        fac.clone(),
        Arc::new(MemoryStore::new()),
    )
    .with_default_methods();
    let binding = bind_resource("POST", "https://merchant.example/metered", None).unwrap();
    let ch = issue(&seller, IntentName::Upto);
    run_metered_bound(
        &seller,
        &HeaderMap::new(),
        &binding,
        || Ok(ch.clone()),
        || async { panic!("unpaid request must not run") },
    )
    .await
    .unwrap();
    let headers = authorization(&ch);
    let measured = AtomicUsize::new(0);
    for _ in 0..2 {
        run_metered_bound(
            &seller,
            &headers,
            &binding,
            || Ok(ch.clone()),
            || async {
                measured.fetch_add(1, Ordering::SeqCst);
                "100".into()
            },
        )
        .await
        .unwrap();
    }
    assert_eq!(measured.load(Ordering::SeqCst), 1);
    assert_eq!(fac.0.load(Ordering::SeqCst), 1);
}

#[test]
fn resource_binding_rejects_invalid_authority() {
    assert!(bind_resource("GET", "relative/path", None).is_err());
    assert!(bind_resource("GET", "file:///resource", None).is_err());
    assert!(bind_resource("bad method", "https://merchant.example/a", None).is_err());
}
