//! Protocol and implementation documentation.
//!
//! Protocol and implementation documentation.
//! Protocol and implementation documentation.
//! Protocol and implementation documentation.

use async_trait::async_trait;

use app_facilitator::{SettleBody, VerifyResult};
use app_protocol::{AppPayError, Credential, IntentName, Receipt};

use crate::{challenge_from_echo, IntentMethod, MethodCtx, SettleExtra};

pub(crate) fn settle_body(
    cred: &Credential,
    extra: &SettleExtra,
) -> Result<SettleBody, AppPayError> {
    let mut payload = cred.payload.clone();
    if cred.challenge.intent == IntentName::Session && payload["type"] == "hash" {
        // Facilitator requires an explicit payer even though APP/1 carries it
        // in source. Normalize only the outbound body, preserving the original
        // credential identity used by the retry journal.
        let source = cred
            .source
            .as_deref()
            .and_then(|s| s.strip_prefix("did:pkh:eip155:"))
            .and_then(|s| s.split_once(':'))
            .ok_or_else(|| {
                AppPayError::InvalidParams("Session hash requires an EVM source DID".into())
            })?;
        let request = cred.challenge.request.decode_value()?;
        let chain = source
            .0
            .parse::<u64>()
            .map_err(|_| AppPayError::InvalidParams("invalid source chain".into()))?;
        if Some(chain)
            != request
                .pointer("/methodDetails/chainId")
                .and_then(serde_json::Value::as_u64)
            || source.1.len() != 42
            || !source.1.starts_with("0x")
            || !source.1[2..].bytes().all(|b| b.is_ascii_hexdigit())
            || source.1[2..].bytes().all(|b| b == b'0')
        {
            return Err(AppPayError::InvalidParams(
                "Session hash source chain/address is invalid".into(),
            ));
        }
        if let Some(from) = payload.get("from") {
            if !from
                .as_str()
                .is_some_and(|s| s.eq_ignore_ascii_case(source.1))
            {
                return Err(AppPayError::InvalidParams(
                    "Session hash payload.from differs from source".into(),
                ));
            }
        }
        payload
            .as_object_mut()
            .ok_or_else(|| AppPayError::InvalidParams("payload must be an object".into()))?
            .insert(
                "from".into(),
                serde_json::Value::String(source.1.to_ascii_lowercase()),
            );
        if payload["action"] == "topup" {
            // Registration metadata only: direct topUp has no salt argument.
            // Derive once per chain/escrow/transaction, so retries and process
            // restarts cannot assign a different salt to the same transfer.
            let salt = match payload.get("topUpSalt") {
                Some(value) => {
                    let salt = value.as_str().ok_or_else(|| {
                        AppPayError::InvalidParams("invalid topUpSalt: expected bytes32".into())
                    })?;
                    if salt.len() != 66
                        || !salt.starts_with("0x")
                        || !salt[2..].bytes().all(|b| b.is_ascii_hexdigit())
                    {
                        return Err(AppPayError::InvalidParams(
                            "invalid topUpSalt: expected bytes32".into(),
                        ));
                    }
                    salt.to_owned()
                }
                None => {
                    let hash = payload["hash"].as_str().ok_or_else(|| {
                        AppPayError::InvalidParams("missing topup transaction hash".into())
                    })?;
                    if hash.len() != 66
                        || !hash.starts_with("0x")
                        || !hash[2..].bytes().all(|b| b.is_ascii_hexdigit())
                        || hash[2..].bytes().all(|b| b == b'0')
                    {
                        return Err(AppPayError::InvalidParams(
                            "invalid topup transaction hash".into(),
                        ));
                    }
                    let escrow = request
                        .pointer("/methodDetails/escrowContract")
                        .and_then(serde_json::Value::as_str)
                        .filter(|s| !s.is_empty())
                        .ok_or_else(|| {
                            AppPayError::InvalidParams("missing escrowContract".into())
                        })?;
                    format!(
                        "0x{}",
                        crate::lifecycle::fingerprint(&(
                            "app/1:session:hash-topup-salt:v1",
                            chain,
                            escrow.to_ascii_lowercase(),
                            hash.to_ascii_lowercase(),
                        ))?
                    )
                }
            };
            payload["topUpSalt"] = serde_json::Value::String(salt);
        }
    }
    Ok(SettleBody {
        challenge: challenge_from_echo(&cred.challenge),
        source: cred.source.clone(),
        payload,
        actual_amount: extra.actual_amount.clone(),
        sync_settle: Some(extra.sync_settle),
    })
}

/// Protocol field and behavior documentation.
pub struct SettleMethod {
    pub intent: IntentName,
}

#[async_trait]
impl IntentMethod for SettleMethod {
    fn intent(&self) -> IntentName {
        self.intent
    }

    async fn settle(
        &self,
        ctx: &MethodCtx<'_>,
        cred: &Credential,
        extra: SettleExtra,
    ) -> Result<Receipt, AppPayError> {
        let body = settle_body(cred, &extra)?;
        Ok(ctx.facilitator.settle(&body).await?)
    }
}

/// Protocol field and behavior documentation.
pub struct UptoMethod;

#[async_trait]
impl IntentMethod for UptoMethod {
    fn intent(&self) -> IntentName {
        IntentName::Upto
    }

    async fn verify(
        &self,
        ctx: &MethodCtx<'_>,
        cred: &Credential,
    ) -> Result<VerifyResult, AppPayError> {
        let body = settle_body(cred, &SettleExtra::default())?;
        Ok(ctx.facilitator.verify(&body).await?)
    }

    async fn settle(
        &self,
        ctx: &MethodCtx<'_>,
        cred: &Credential,
        extra: SettleExtra,
    ) -> Result<Receipt, AppPayError> {
        let body = settle_body(cred, &extra)?;
        Ok(ctx.facilitator.settle(&body).await?)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use app_protocol::{Base64UrlJson, ChallengeEcho, MethodName};
    use serde_json::json;
    const BUYER: &str = "0xabcdefabcdefabcdefabcdefabcdefabcdefabcd";
    fn credential(action: &str) -> Credential {
        Credential {
            challenge: ChallengeEcho {
                id: "quote".into(),
                realm: "merchant".into(),
                protocol: "app/1".into(),
                method: MethodName("evm".into()),
                intent: IntentName::Session,
                expires: "2099-01-01T00:00:00Z".into(),
                request: Base64UrlJson::from_value(
                    &json!({"methodDetails":{"chainId":196,"escrowContract":"0xescrow"}}),
                )
                .unwrap(),
                opaque: Base64UrlJson::from_value(&json!({"offerId":"offer"})).unwrap(),
            },
            source: Some(format!("did:pkh:eip155:196:{BUYER}")),
            payload: json!({"action":action,"type":"hash","channelId":"channel","hash":format!("0x{}", "b".repeat(64)),"salt":"salt","additionalDeposit":"1000","topUpSalt":format!("0x{}", "d".repeat(64))}),
        }
    }
    #[test]
    fn session_hash_open_and_topup_get_explicit_from_without_mutating_credential() {
        for action in ["open", "topup"] {
            let cred = credential(action);
            let body = settle_body(&cred, &SettleExtra::default()).unwrap();
            assert_eq!(body.payload["from"], BUYER);
            assert_eq!(body.payload["hash"], cred.payload["hash"]);
            assert_eq!(body.source, cred.source);
            assert_eq!(body.challenge.request, cred.challenge.request);
            assert!(cred.payload.get("from").is_none());
        }
    }
    #[test]
    fn hash_topup_salt_is_stable_transaction_metadata_and_preserves_explicit_value() {
        let mut cred = credential("topup");
        cred.payload.as_object_mut().unwrap().remove("topUpSalt");
        let first = settle_body(&cred, &SettleExtra::default()).unwrap();
        let again = settle_body(&cred, &SettleExtra::default()).unwrap();
        let salt = first.payload["topUpSalt"].as_str().unwrap();
        assert_eq!(salt.len(), 66);
        assert!(salt.starts_with("0x"));
        assert!(salt[2..].bytes().all(|b| b.is_ascii_hexdigit()));
        assert_eq!(first.payload["topUpSalt"], again.payload["topUpSalt"]);
        assert!(cred.payload.get("topUpSalt").is_none());
        // Case and unrelated credential metadata cannot change the derived salt.
        let mut equivalent = cred.clone();
        equivalent.payload["hash"] = json!(format!("0x{}", "B".repeat(64)));
        equivalent.challenge.id = "another-quote-id".into();
        assert_eq!(
            settle_body(&equivalent, &SettleExtra::default())
                .unwrap()
                .payload["topUpSalt"],
            salt
        );
        cred.payload["hash"] = json!(format!("0x{}", "c".repeat(64)));
        assert_ne!(
            settle_body(&cred, &SettleExtra::default()).unwrap().payload["topUpSalt"],
            salt
        );
        let explicit = format!("0x{}", "A".repeat(64));
        cred.payload["topUpSalt"] = json!(explicit);
        assert_eq!(
            settle_body(&cred, &SettleExtra::default()).unwrap().payload["topUpSalt"],
            explicit
        );
        for invalid in [
            json!(null),
            json!(12),
            json!(""),
            json!("0x1234"),
            json!(format!("0x{}", "g".repeat(64))),
        ] {
            cred.payload["topUpSalt"] = invalid;
            assert!(settle_body(&cred, &SettleExtra::default()).is_err());
        }
        // Open has its own on-chain salt; never add a topup salt there.
        let mut open = credential("open");
        open.payload.as_object_mut().unwrap().remove("topUpSalt");
        assert!(settle_body(&open, &SettleExtra::default())
            .unwrap()
            .payload
            .get("topUpSalt")
            .is_none());
    }

    #[test]
    fn explicit_from_must_match_source_case_insensitively() {
        let mut cred = credential("open");
        cred.payload["from"] = json!("0xABCDEFABCDEFABCDEFABCDEFABCDEFABCDEFABCD");
        assert_eq!(
            settle_body(&cred, &SettleExtra::default()).unwrap().payload["from"],
            BUYER
        );
        for from in [
            json!("0x1111111111111111111111111111111111111111"),
            json!(null),
            json!(42),
        ] {
            cred.payload["from"] = from;
            assert!(settle_body(&cred, &SettleExtra::default()).is_err());
        }
    }
    #[test]
    fn missing_or_invalid_hash_source_is_rejected() {
        let mut cred = credential("open");
        for source in [
            None,
            Some("not-a-did".into()),
            Some(format!("did:pkh:eip155:1:{BUYER}")),
            Some("did:pkh:eip155:196:0x01".into()),
            Some("did:pkh:eip155:196:0x0000000000000000000000000000000000000000".into()),
        ] {
            cred.source = source;
            assert!(settle_body(&cred, &SettleExtra::default()).is_err());
        }
    }
    #[test]
    fn non_hash_payload_is_forwarded_unchanged() {
        let mut cred = credential("open");
        cred.payload["type"] = json!("authorization");
        assert_eq!(
            settle_body(&cred, &SettleExtra::default()).unwrap().payload,
            cred.payload
        );
    }
}
