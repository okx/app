//! Protocol and implementation documentation.
//!
//! Protocol and implementation documentation.
//! Protocol and implementation documentation.
//! Protocol and implementation documentation.

use std::collections::HashMap;

use async_trait::async_trait;
use serde::{de::DeserializeOwned, Deserialize, Serialize};
use serde_json::Value;

use app_protocol::intents::RefundRequest;
use app_protocol::{Challenge, IntentName, Receipt};

/// Protocol field and behavior documentation.
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SettleBody {
    pub challenge: Challenge,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub source: Option<String>,
    pub payload: Value,
    /// Protocol field and behavior documentation.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub actual_amount: Option<String>,
    /// Protocol field and behavior documentation.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub sync_settle: Option<bool>,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct VerifyResult {
    pub valid: bool,
    #[serde(default)]
    pub payer: Option<String>,
    #[serde(default)]
    pub error_reason: Option<String>,
    #[serde(default)]
    pub error_message: Option<String>,
}

/// Protocol field and behavior documentation.
#[derive(Clone, Debug, Deserialize)]
pub struct Capabilities {
    pub protocol: String,
    pub methods: Value,
    pub intents: Value,
}

impl Capabilities {
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    ///
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    pub fn permit2_spender(&self, intent: IntentName) -> Option<&str> {
        let key = match intent {
            IntentName::Upto => "uptoPermit2Proxy",
            IntentName::Charge => "exactPermit2Proxy",
            _ => return None,
        };
        self.methods.get("evm")?.get(key)?.as_str()
    }

    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    pub fn permit2_address(&self) -> Option<&str> {
        self.methods.get("evm")?.get("permit2Address")?.as_str()
    }

    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    /// Protocol field and behavior documentation.
    pub fn facilitator(&self) -> Option<&str> {
        self.methods.get("evm")?.get("facilitator")?.as_str()
    }
}

/// Protocol field and behavior documentation.
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct OfferView {
    pub offer_id: String,
    pub intent: IntentName,
    pub status: String,
    #[serde(default)]
    pub settled_amount: Option<String>,
    #[serde(default)]
    pub refunded_total: Option<String>,
    #[serde(flatten)]
    pub extra: HashMap<String, Value>,
}

/// Protocol field and behavior documentation.
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Transactions {
    pub offer_id: String,
    #[serde(default)]
    pub settled_amount: Option<String>,
    #[serde(default)]
    pub refunded_total: Option<String>,
    #[serde(default)]
    pub transactions: Vec<Value>,
}

/// Protocol field and behavior documentation.
#[derive(Clone, Copy, Debug)]
pub enum TxType {
    Charge,
    Refund,
}

impl TxType {
    fn as_str(self) -> &'static str {
        match self {
            TxType::Charge => "charge",
            TxType::Refund => "refund",
        }
    }
}

/// Protocol field and behavior documentation.
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SessionCloseBody {
    pub offer_id: String,
    pub channel_id: String,
    pub cumulative_amount: String,
    /// Protocol field and behavior documentation.
    pub voucher_signature: String,
    pub payee_signature: String,
    pub nonce: String,
    pub deadline: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub sync_settle: Option<bool>,
}

/// Protocol field and behavior documentation.
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SubCancelBody {
    pub offer_id: String,
    pub cancel_authorization: Value,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub sync_settle: Option<bool>,
}

/// Protocol field and behavior documentation.
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SubCancelPendingBody {
    pub offer_id: String,
    pub authorization: Value,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub sync_settle: Option<bool>,
}

/// Protocol field and behavior documentation.
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CancelResult {
    pub success: bool,
    pub status: String,
    pub offer_id: String,
    #[serde(default)]
    pub reference: Option<String>,
    /// Preserve receipt metadata supplied by the facilitator for HTTP relay.
    #[serde(flatten)]
    pub extra: serde_json::Map<String, Value>,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AllowanceStatus {
    pub nonce: u64,
    pub approved_amount: String,
    pub expiration: u64,
    pub reserved_amount: String,
    #[serde(default)]
    pub reserved_expiration: Option<u64>,
    pub token_balance: String,
    pub available_amount: String,
    pub permit2_allowance: String,
    pub subscription_contract: String,
    pub permit2_contract: String,
}

#[derive(Debug, thiserror::Error)]
pub enum FacilitatorError {
    #[error("http transport error: {0}")]
    Transport(String),
    #[error("decode error: {0}")]
    Decode(String),
    #[error("facilitator returned {status}: {body}")]
    Http { status: u16, body: String },
    #[error("facilitator API {code}: {message}")]
    Api {
        code: String,
        reason: Option<String>,
        message: String,
    },
}

/// Protocol field and behavior documentation.
impl From<FacilitatorError> for app_protocol::AppPayError {
    fn from(e: FacilitatorError) -> Self {
        use app_protocol::AppPayError;
        match e {
            FacilitatorError::Api {
                code,
                reason,
                message,
            } => {
                let reason = reason.unwrap_or(code);
                let retryable = matches!(
                    reason.as_str(),
                    "insufficient_balance" | "tx_not_confirmed" | "internal_error"
                );
                AppPayError::Remote {
                    reason,
                    message,
                    retryable,
                }
            }
            FacilitatorError::Http { status, body } if status < 500 => AppPayError::Remote {
                reason: format!("http_{status}"),
                message: body,
                retryable: false,
            },
            other => AppPayError::InternalError(other.to_string()),
        }
    }
}

/// Protocol field and behavior documentation.
/// Protocol field and behavior documentation.
#[async_trait]
pub trait FacilitatorClient: Send + Sync {
    async fn subscription_allowance_status(
        &self,
        _buyer: &str,
        _token: &str,
        _chain_id: u64,
    ) -> Result<AllowanceStatus, FacilitatorError> {
        Err(FacilitatorError::Decode(
            "subscription allowance status is not implemented".into(),
        ))
    }
    /// Authoritative Buyer subscriptions; implementations without this API fail closed.
    async fn subscription_list(
        &self,
        _buyer: &str,
        _offset: usize,
    ) -> Result<Value, FacilitatorError> {
        Err(FacilitatorError::Decode(
            "subscription list is not implemented".into(),
        ))
    }
    async fn capabilities(&self) -> Result<Capabilities, FacilitatorError>;
    async fn verify(&self, body: &SettleBody) -> Result<VerifyResult, FacilitatorError>;
    async fn settle(&self, body: &SettleBody) -> Result<Receipt, FacilitatorError>;
    async fn refund(&self, req: &RefundRequest) -> Result<Receipt, FacilitatorError>;
    async fn offer(&self, offer_id: &str) -> Result<OfferView, FacilitatorError>;
    async fn offer_transactions(
        &self,
        offer_id: &str,
        ty: Option<TxType>,
    ) -> Result<Transactions, FacilitatorError>;
    async fn session_close(&self, body: &SessionCloseBody) -> Result<Receipt, FacilitatorError>;
    async fn subscription_charge(
        &self,
        offer_id: &str,
        sync: bool,
    ) -> Result<Receipt, FacilitatorError>;
    async fn subscription_cancel(
        &self,
        body: &SubCancelBody,
    ) -> Result<CancelResult, FacilitatorError>;
    async fn subscription_cancel_pending(
        &self,
        body: &SubCancelPendingBody,
    ) -> Result<CancelResult, FacilitatorError>;
}

/// Protocol field and behavior documentation.
#[derive(Clone, Debug)]
pub struct AkAuth {
    pub access_key: String,
    pub secret: String,
    pub passphrase: Option<String>,
}

/// Protocol field and behavior documentation.
/// Protocol field and behavior documentation.
const API_PREFIX: &str = "/api/v6/pay/app/v1";

/// Protocol field and behavior documentation.
/// Protocol field and behavior documentation.
#[derive(Deserialize)]
struct OkxEnvelope {
    /// Protocol field and behavior documentation.
    code: ApiCode,
    #[serde(default)]
    data: Option<Value>,
    #[serde(default)]
    msg: Option<String>,
    #[serde(default)]
    error_message: Option<String>,
    #[serde(default, rename = "errorMessage")]
    camel_message: Option<String>,
    #[serde(default, alias = "errorReason")]
    error_reason: Option<String>,
}

#[derive(Deserialize)]
#[serde(untagged)]
enum ApiCode {
    Number(i64),
    Text(String),
}

impl ApiCode {
    fn as_string(&self) -> String {
        match self {
            Self::Number(v) => v.to_string(),
            Self::Text(v) => v.clone(),
        }
    }
}

/// Protocol field and behavior documentation.
///
/// Protocol field and behavior documentation.
pub struct ReqwestFacilitator {
    base_url: String,
    ak: AkAuth,
    http: reqwest::Client,
}

impl ReqwestFacilitator {
    pub fn new(base_url: impl Into<String>, ak: AkAuth) -> Self {
        // Match the x402/MPP SDK client: connect + overall timeouts.
        let http = reqwest::Client::builder()
            .connect_timeout(std::time::Duration::from_secs(10))
            .timeout(std::time::Duration::from_secs(30))
            .build()
            .unwrap_or_else(|_| reqwest::Client::new());
        ReqwestFacilitator {
            base_url: base_url.into().trim_end_matches('/').to_string(),
            ak,
            http,
        }
    }

    /// Build OKX AK auth headers (canonical OKX v5 scheme):
    ///   prehash = timestamp + METHOD + requestPath + body
    ///   OK-ACCESS-SIGN = base64(HMAC-SHA256(secret, prehash))
    /// plus OK-ACCESS-KEY / -TIMESTAMP / -PASSPHRASE. `request_path` is the full
    /// path after the host (incl. `?query` for GET); `body` is the raw JSON
    /// (empty for GET).
    ///
    /// NOTE: the facilitator's internal `@ApiAuth` is stated to match x402/MPP
    /// (Mi28 §1). This implements the canonical OKX AK signature — confirm the
    /// timestamp format (ISO-8601 ms) and requestPath scope against the gateway
    /// before production.
    fn ak_headers(
        &self,
        method: &str,
        request_path: &str,
        body: &str,
    ) -> reqwest::header::HeaderMap {
        use base64::Engine;
        use hmac::{Hmac, Mac};
        use reqwest::header::{HeaderMap, HeaderValue};
        use sha2::Sha256;

        let mut h = HeaderMap::new();
        let ts = chrono::Utc::now()
            .format("%Y-%m-%dT%H:%M:%S%.3fZ")
            .to_string();
        let prehash = format!("{ts}{method}{request_path}{body}");
        let mut mac = Hmac::<Sha256>::new_from_slice(self.ak.secret.as_bytes())
            .expect("HMAC accepts any key length");
        mac.update(prehash.as_bytes());
        let sign = base64::engine::general_purpose::STANDARD.encode(mac.finalize().into_bytes());

        for (k, v) in [
            ("OK-ACCESS-KEY", self.ak.access_key.as_str()),
            ("OK-ACCESS-SIGN", sign.as_str()),
            ("OK-ACCESS-TIMESTAMP", ts.as_str()),
        ] {
            if let Ok(hv) = HeaderValue::from_str(v) {
                h.insert(k, hv);
            }
        }
        if let Some(p) = &self.ak.passphrase {
            if let Ok(hv) = HeaderValue::from_str(p) {
                h.insert("OK-ACCESS-PASSPHRASE", hv);
            }
        }
        h
    }

    async fn post_json<B: Serialize + ?Sized, R: DeserializeOwned>(
        &self,
        path: &str,
        body: &B,
    ) -> Result<R, FacilitatorError> {
        // Serialize once so the signed body and the sent body are byte-identical.
        let body_str =
            serde_json::to_string(body).map_err(|e| FacilitatorError::Transport(e.to_string()))?;
        let request_path = format!("{API_PREFIX}{path}"); // signed path (prefix + path, no host)
        let url = format!("{}{API_PREFIX}{path}", self.base_url); // full URL (send + log)
                                                                  // Request out-params (AK secret lives in headers and is never logged).
        log::debug!("APP/1 facilitator → POST {url} body={body_str}");
        let resp = self
            .http
            .post(&url)
            .headers(self.ak_headers("POST", &request_path, &body_str))
            .header(reqwest::header::CONTENT_TYPE, "application/json")
            .body(body_str)
            .send()
            .await
            .map_err(|e| FacilitatorError::Transport(e.to_string()))?;
        Self::parse("POST", &url, resp).await
    }

    async fn get_json<R: DeserializeOwned>(
        &self,
        path: &str,
        query: &[(&str, &str)],
    ) -> Result<R, FacilitatorError> {
        // Build the query string once and sign/send the identical requestPath.
        let (url, request_path) = Self::request_target(&self.base_url, path, query)?;
        log::debug!("APP/1 facilitator → GET {url}");
        let resp = self
            .http
            .get(url.clone())
            .headers(self.ak_headers("GET", &request_path, ""))
            .send()
            .await
            .map_err(|e| FacilitatorError::Transport(e.to_string()))?;
        Self::parse("GET", url.as_str(), resp).await
    }

    fn request_target(
        base_url: &str,
        path: &str,
        query: &[(&str, &str)],
    ) -> Result<(reqwest::Url, String), FacilitatorError> {
        let mut url = reqwest::Url::parse(&format!("{base_url}{API_PREFIX}{path}"))
            .map_err(|e| FacilitatorError::Transport(e.to_string()))?;
        if !query.is_empty() {
            url.query_pairs_mut().extend_pairs(query.iter().copied());
        }
        let request_path = match url.query() {
            Some(query) => format!("{}?{query}", url.path()),
            None => url.path().to_owned(),
        };
        Ok((url, request_path))
    }

    async fn parse<R: DeserializeOwned>(
        method: &str,
        url: &str,
        resp: reqwest::Response,
    ) -> Result<R, FacilitatorError> {
        let status = resp.status();
        let text = resp
            .text()
            .await
            .map_err(|e| FacilitatorError::Transport(e.to_string()))?;
        // Implementation detail.
        log::debug!(
            "APP/1 facilitator ← {method} {url} {} body={text}",
            status.as_u16()
        );
        // Implementation detail.
        if !status.is_success() {
            return Err(FacilitatorError::Http {
                status: status.as_u16(),
                body: text,
            });
        }
        // Implementation detail.
        // Implementation detail.
        Self::decode_body(&text)
    }

    fn decode_body<R: DeserializeOwned>(text: &str) -> Result<R, FacilitatorError> {
        let value: Value =
            serde_json::from_str(text).map_err(|e| FacilitatorError::Decode(e.to_string()))?;
        if value.get("code").is_some() {
            let env: OkxEnvelope = serde_json::from_value(value)
                .map_err(|e| FacilitatorError::Decode(e.to_string()))?;
            let code = env.code.as_string();
            if code != "0" {
                let msg = env
                    .error_message
                    .filter(|s| !s.is_empty())
                    .or_else(|| env.camel_message.filter(|s| !s.is_empty()))
                    .or_else(|| env.msg.filter(|s| !s.is_empty()))
                    .unwrap_or_else(|| format!("OKX API error code: {code}"));
                return Err(FacilitatorError::Api {
                    code,
                    reason: env.error_reason.filter(|s| !s.is_empty()),
                    message: msg,
                });
            }
            return match env.data {
                Some(Value::Null) | None => Err(FacilitatorError::Decode(
                    "OKX API returned null data".to_string(),
                )),
                Some(data) => serde_json::from_value(data)
                    .map_err(|e| FacilitatorError::Decode(e.to_string())),
            };
        }
        // Implementation detail.
        serde_json::from_value(value).map_err(|e| FacilitatorError::Decode(e.to_string()))
    }
}

#[async_trait]
impl FacilitatorClient for ReqwestFacilitator {
    async fn subscription_allowance_status(
        &self,
        buyer: &str,
        token: &str,
        chain_id: u64,
    ) -> Result<AllowanceStatus, FacilitatorError> {
        self.get_json(
            "/subscription/allowance-status",
            &[
                ("buyer", buyer),
                ("token", token),
                ("chainId", &chain_id.to_string()),
            ],
        )
        .await
    }
    async fn subscription_list(
        &self,
        buyer: &str,
        offset: usize,
    ) -> Result<Value, FacilitatorError> {
        self.get_json(
            "/subscription/list",
            &[
                ("buyer", buyer),
                ("limit", "100"),
                ("offset", &offset.to_string()),
            ],
        )
        .await
    }
    async fn capabilities(&self) -> Result<Capabilities, FacilitatorError> {
        self.get_json("/capabilities", &[]).await
    }

    async fn verify(&self, body: &SettleBody) -> Result<VerifyResult, FacilitatorError> {
        self.post_json("/verify", body).await
    }

    async fn settle(&self, body: &SettleBody) -> Result<Receipt, FacilitatorError> {
        self.post_json("/settle", body).await
    }

    async fn refund(&self, req: &RefundRequest) -> Result<Receipt, FacilitatorError> {
        self.post_json("/refund", req).await
    }

    async fn offer(&self, offer_id: &str) -> Result<OfferView, FacilitatorError> {
        self.get_json("/offer", &[("offerId", offer_id)]).await
    }

    async fn offer_transactions(
        &self,
        offer_id: &str,
        ty: Option<TxType>,
    ) -> Result<Transactions, FacilitatorError> {
        let mut q = vec![("offerId", offer_id)];
        if let Some(t) = ty {
            q.push(("type", t.as_str()));
        }
        self.get_json("/offer/transactions", &q).await
    }

    async fn session_close(&self, body: &SessionCloseBody) -> Result<Receipt, FacilitatorError> {
        self.post_json("/session/close", body).await
    }

    async fn subscription_charge(
        &self,
        offer_id: &str,
        sync: bool,
    ) -> Result<Receipt, FacilitatorError> {
        let body = serde_json::json!({ "offerId": offer_id, "syncSettle": sync });
        self.post_json("/subscription/charge", &body).await
    }

    async fn subscription_cancel(
        &self,
        body: &SubCancelBody,
    ) -> Result<CancelResult, FacilitatorError> {
        self.post_json("/subscription/cancel", body).await
    }

    async fn subscription_cancel_pending(
        &self,
        body: &SubCancelPendingBody,
    ) -> Result<CancelResult, FacilitatorError> {
        self.post_json("/subscription/cancel-pending-change", body)
            .await
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cancellation_result_preserves_backend_receipt_metadata() {
        for status in ["success", "pending", "failed", "timeout"] {
            for reference in [
                Value::Null,
                serde_json::json!(""),
                serde_json::json!("tx-reference"),
            ] {
                let original = serde_json::json!({
                    "success": status == "success", "status": status,
                    "offerId": "test-offer", "reference": reference,
                    "protocol": "app/1", "method": "evm", "intent": "subscription",
                    "payer": "0x1111111111111111111111111111111111111111",
                    "settledAmount": "0", "timestamp": "2026-01-01T00:00:00Z",
                    "errorReason": null, "futureField": {"value": "preserved"}
                });
                let result: CancelResult = ReqwestFacilitator::decode_body(
                    &serde_json::json!({"code": 0, "data": original}).to_string(),
                )
                .unwrap();
                assert_eq!(serde_json::to_value(result).unwrap(), original);
            }
        }
        let result: CancelResult = serde_json::from_value(serde_json::json!({
            "success": true, "status": "success", "offerId": "test-offer"
        }))
        .unwrap();
        assert!(result.extra.is_empty());
        assert!(result.reference.is_none());
    }

    #[test]
    fn numeric_and_string_envelopes_decode_identically() {
        for code in [serde_json::json!(0), serde_json::json!("0")] {
            let text = serde_json::json!({"code":code,"data":{"valid":true}}).to_string();
            let result: VerifyResult = ReqwestFacilitator::decode_body(&text).unwrap();
            assert!(result.valid);
        }
    }
    #[test]
    fn business_errors_keep_reason_and_retry_classification() {
        let error = ReqwestFacilitator::decode_body::<Value>(r#"{"code":"APP_PAY_INVALID_PARAMS","errorReason":"invalid_params","errorMessage":"bad request","data":{}}"#).unwrap_err();
        let error: app_protocol::AppPayError = error.into();
        assert!(!error.retryable());
        assert!(error.to_string().contains("invalid_params"));
        let error: app_protocol::AppPayError = FacilitatorError::Http {
            status: 403,
            body: "denied".into(),
        }
        .into();
        assert!(!error.retryable());
        let error: app_protocol::AppPayError = FacilitatorError::Transport("network".into()).into();
        assert!(error.retryable());
    }
    #[test]
    fn malformed_envelope_is_not_treated_as_successful_raw_data() {
        assert!(
            ReqwestFacilitator::decode_body::<Value>(r#"{"code":{},"data":{"valid":true}}"#)
                .is_err()
        );
        assert!(ReqwestFacilitator::decode_body::<Value>(r#"{"code":"0","data":null}"#).is_err());
    }

    #[test]
    fn signed_query_is_exactly_the_percent_encoded_request_target() {
        let (url, path) = ReqwestFacilitator::request_target(
            "https://merchant.example",
            "/offer",
            &[("offerId", "a&offset=99 +")],
        )
        .unwrap();
        assert_eq!(url.query_pairs().count(), 1);
        assert_eq!(url.query_pairs().next().unwrap().1, "a&offset=99 +");
        assert_eq!(path, format!("{}?{}", url.path(), url.query().unwrap()));
        assert!(path.contains("a%26offset%3D99+%2B"));
    }
}
