use app_protocol::payload::{ChargePayload, Eip3009};
use app_protocol::{
    compute_challenge_id, verify_challenge_id, Base64UrlJson, Challenge, IntentName, MethodName,
};
use serde_json::json;

fn sample_challenge() -> Challenge {
    Challenge {
        id: String::new(),
        realm: "api.merchant.com".into(),
        protocol: "app/1".into(),
        method: MethodName("evm".into()),
        intent: IntentName::Charge,
        expires: "2026-07-10T12:05:00Z".into(),
        request: Base64UrlJson::from_value(&json!({"amount": "1000000"})).unwrap(),
        opaque: Base64UrlJson::from_value(&json!({"offerId": "o1"})).unwrap(),
        description: None,
        digest: None,
    }
}

#[test]
fn base64url_json_roundtrip() {
    let v = json!({"amount": "1000000", "offerId": "abc"});
    let b = Base64UrlJson::from_value(&v).unwrap();
    let back: serde_json::Value = b.decode_value().unwrap();
    assert_eq!(back, v);
}

/// JCS canonical vector: keys are sorted and output is compact, so the bytes are
/// independent of input key order and byte-identical to the Buyer/Facilitator
/// (all use `serde_jcs`). Guards against regressing to a non-JCS encoder.
#[test]
fn jcs_canonical_vector_key_order_independent() {
    // Input keys deliberately out of order (orderId before offerId).
    let unsorted = json!({"orderId": "order_123", "offerId": "550e8400"});
    let sorted = json!({"offerId": "550e8400", "orderId": "order_123"});
    // Pinned = base64url_nopad(JCS("{\"offerId\":\"550e8400\",\"orderId\":\"order_123\"}")).
    const EXPECTED: &str = "eyJvZmZlcklkIjoiNTUwZTg0MDAiLCJvcmRlcklkIjoib3JkZXJfMTIzIn0";
    assert_eq!(
        Base64UrlJson::from_value(&unsorted).unwrap().raw(),
        EXPECTED
    );
    assert_eq!(
        Base64UrlJson::from_value(&unsorted).unwrap().raw(),
        Base64UrlJson::from_value(&sorted).unwrap().raw(),
    );
}

#[test]
fn hmac_id_is_deterministic_and_tamper_sensitive() {
    let sk = b"seller-secret";
    let ch = sample_challenge();
    let id1 = compute_challenge_id(sk, &ch);
    assert_eq!(id1, compute_challenge_id(sk, &ch), "deterministic");

    // Implementation detail.
    let mut tampered = ch.clone();
    tampered.request = Base64UrlJson::from_value(&json!({"amount": "9999999"})).unwrap();
    assert_ne!(compute_challenge_id(sk, &tampered), id1);

    // Implementation detail.
    let mut signed = ch.clone();
    signed.id = id1;
    assert!(verify_challenge_id(sk, &signed));
    let mut forged = signed.clone();
    forged.realm = "evil.com".into();
    assert!(!verify_challenge_id(sk, &forged));
}

#[test]
fn refund_payload_seller_eip3009_camelcase() {
    // Mi28 §2.2.6: type=seller-eip3009, fields camelCase (validAfter/validBefore).
    let p = app_protocol::payload::RefundPayload::SellerEip3009 {
        from: "0xseller".into(),
        to: "0xbuyer".into(),
        value: "300000".into(),
        nonce: "0x9d".into(),
        valid_after: "0".into(),
        valid_before: "1784033100".into(),
        signature: "0xsig".into(),
    };
    let v = serde_json::to_value(&p).unwrap();
    assert_eq!(v["type"], "seller-eip3009");
    assert_eq!(v["validAfter"], "0");
    assert_eq!(v["validBefore"], "1784033100");
    assert!(v.get("valid_after").is_none(), "must not emit snake_case");
    let back: app_protocol::payload::RefundPayload = serde_json::from_value(v).unwrap();
    assert!(matches!(
        back,
        app_protocol::payload::RefundPayload::SellerEip3009 { .. }
    ));
}

#[test]
fn charge_payload_tagged_roundtrip() {
    let p = ChargePayload::Authorization(Eip3009 {
        from: "0xbuyer".into(),
        to: "0xseller".into(),
        value: "1000000".into(),
        valid_after: "0".into(),
        valid_before: "1783946700".into(),
        nonce: "0x7f".into(),
        signature: "0xsig".into(),
    });
    let v = serde_json::to_value(&p).unwrap();
    assert_eq!(v["type"], "authorization");
    assert_eq!(v["from"], "0xbuyer");
    let back: ChargePayload = serde_json::from_value(v).unwrap();
    assert!(matches!(back, ChargePayload::Authorization(_)));
}

#[test]
fn session_close_payload_action_and_camelcase() {
    use app_protocol::payload::{SessionClose, SessionPayload};
    // Buyer close credential: action=close + camelCase (channelId/cumulativeAmount).
    let p = SessionPayload::Close(SessionClose {
        channel_id: "0xchan".into(),
        cumulative_amount: "890000".into(),
        signature: "0xsig".into(),
    });
    let v = serde_json::to_value(&p).unwrap();
    assert_eq!(v["action"], "close");
    assert_eq!(v["channelId"], "0xchan");
    assert_eq!(v["cumulativeAmount"], "890000");
    assert_eq!(v["signature"], "0xsig");
    let back: SessionPayload = serde_json::from_value(v).unwrap();
    assert!(matches!(back, SessionPayload::Close(_)));
    // waiver: empty signature defaults in on decode.
    let waiver: SessionPayload = serde_json::from_value(
        serde_json::json!({"action":"close","channelId":"0xc","cumulativeAmount":"0"}),
    )
    .unwrap();
    assert!(matches!(waiver, SessionPayload::Close(c) if c.signature.is_empty()));
}

#[test]
fn challenge_serde_roundtrip_camelcase() {
    let mut ch = sample_challenge();
    ch.id = "cid".into();
    let v = serde_json::to_value(&ch).unwrap();
    // Implementation detail.
    assert_eq!(v["protocol"], "app/1");
    assert_eq!(v["intent"], "charge");
    let back: Challenge = serde_json::from_value(v).unwrap();
    assert_eq!(back.id, "cid");
    assert_eq!(back.method.as_str(), "evm");
}
