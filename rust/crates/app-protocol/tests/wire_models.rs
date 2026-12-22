use app_protocol::{intents::*, payload::*, Receipt};
use serde_json::json;

#[test]
fn session_authorization_keeps_signature_at_payload_level() {
    let value = json!({"action":"open","type":"authorization","channelId":"channel","salt":"salt",
        "signature":"signature","authorization":{"from":"payer","to":"escrow","value":"1000",
        "validAfter":"0","validBefore":"2000000000","nonce":"nonce"}});
    let parsed: SessionPayload = serde_json::from_value(value.clone()).unwrap();
    assert_eq!(serde_json::to_value(parsed).unwrap(), value);
}

#[test]
fn metered_witness_and_method_extensions_survive_roundtrip() {
    let value = json!({"from":"payer","token":"token","amount":"1000","spender":"spender",
        "nonce":"1","deadline":"2000000000","signature":"signature",
        "witness":{"to":"merchant","facilitator":"relayer","validAfter":"0"}});
    let parsed: Permit2SigTransfer = serde_json::from_value(value.clone()).unwrap();
    assert_eq!(serde_json::to_value(parsed).unwrap(), value);
    let details = json!({"chainId":196,"acceptedTypes":["hash"],"escrowContract":"escrow",
        "meter":{"unit":"request","unitPrice":"100"}});
    let parsed: MethodDetails = serde_json::from_value(details.clone()).unwrap();
    assert_eq!(serde_json::to_value(parsed).unwrap(), details);
}

#[test]
fn subscription_numeric_terms_and_dual_signatures_are_preserved() {
    let value = json!({"amount":"5000","amountPerPeriod":"5000","currency":"token","recipient":"merchant",
        "periodMode":"calendar_month","periodSec":0,"startAt":0,"billingAnchor":0,"maxPeriods":12,
        "plan":{"id":"plan","tier":1},"subscriptionContract":"contract","facilitator":"relayer",
        "initialCharge":{"periods":0,"amount":"0"},"salt":"salt","permitHash":"hash","termsDeadline":2000000000,
        "methodDetails":{"chainId":196,"acceptedTypes":["permit2"]}});
    let parsed: SubscriptionRequest = serde_json::from_value(value.clone()).unwrap();
    assert_eq!(serde_json::to_value(parsed).unwrap(), value);
    let permit = json!({"from":"payer","token":"token","allowance":"60000","spender":"spender",
        "nonce":0,"expiration":2000000000,"sigDeadline":2000000000,"signature":"permit","termsSignature":"terms"});
    let parsed: Permit2Allowance = serde_json::from_value(permit.clone()).unwrap();
    assert_eq!(serde_json::to_value(parsed).unwrap(), permit);
}

#[test]
fn subscription_receipt_does_not_drop_period_or_successor() {
    let value = json!({"success":true,"status":"success","protocol":"app/1","method":"evm",
        "intent":"subscription","offerId":"offer","payer":"payer","timestamp":"2026-01-01T00:00:00Z",
        "period":2,"planChangeTriggered":true,"newSubId":"successor"});
    let receipt: Receipt = serde_json::from_value(value.clone()).unwrap();
    assert_eq!(serde_json::to_value(receipt).unwrap(), value);
}
