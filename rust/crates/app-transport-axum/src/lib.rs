//! Protocol and implementation documentation.
//!
//! Protocol and implementation documentation.
//! Protocol and implementation documentation.
//!
//! Protocol and implementation documentation.
//! Protocol and implementation documentation.
//! Protocol and implementation documentation.

use axum::http::header::{HeaderName, HeaderValue, AUTHORIZATION, CACHE_CONTROL, WWW_AUTHENTICATE};
use axum::http::{HeaderMap, StatusCode};
use axum::response::{IntoResponse, Response};
use base64::Engine;
use serde_json::Value;

use app_facilitator::FacilitatorClient;
use app_protocol::{AppPayError, Challenge, Credential, Receipt, PAYMENT_SCHEME};
use app_seller::{HandleOutcome, ResourceBinding, Seller};

/// Protocol field and behavior documentation.
pub enum GuardOutcome {
    /// Protocol field and behavior documentation.
    Challenge(Box<Challenge>),
    /// Protocol field and behavior documentation.
    Settled {
        receipt: Box<Receipt>,
        management: Option<Value>,
    },
    /// Protocol field and behavior documentation.
    Rejected { reason: String },
}

/// Protocol field and behavior documentation.
pub async fn run<F: FacilitatorClient>(
    seller: &Seller<F>,
    headers: &HeaderMap,
    make_challenge: impl FnOnce() -> Result<Challenge, AppPayError>,
) -> Result<GuardOutcome, AppPayError> {
    if seller.requires_bound_transport() {
        return Err(AppPayError::InvalidParams(
            "production HTTP handlers must use run_bound".into(),
        ));
    }
    match parse_credential(headers)? {
        None => {
            // Implementation detail.
            let ch = make_challenge()?;
            seller.record_challenge(&ch).await?;
            Ok(GuardOutcome::Challenge(Box::new(ch)))
        }
        Some(cred) => {
            seller.check_route_policy(&cred, &make_challenge()?).await?;
            match seller.handle(cred).await? {
                HandleOutcome::Settled {
                    receipt,
                    management,
                } => Ok(GuardOutcome::Settled {
                    receipt,
                    management,
                }),
                HandleOutcome::Rejected { reason } => Ok(GuardOutcome::Rejected { reason }),
            }
        }
    }
}

/// Protocol field and behavior documentation.
/// Protocol field and behavior documentation.
pub async fn run_metered<F, Fut>(
    seller: &Seller<F>,
    headers: &HeaderMap,
    make_challenge: impl FnOnce() -> Result<Challenge, AppPayError>,
    measure: impl FnOnce() -> Fut,
) -> Result<GuardOutcome, AppPayError>
where
    F: FacilitatorClient,
    Fut: std::future::Future<Output = String>,
{
    if seller.requires_bound_transport() {
        return Err(AppPayError::InvalidParams(
            "production HTTP handlers must use run_metered_bound".into(),
        ));
    }
    match parse_credential(headers)? {
        None => {
            let ch = make_challenge()?;
            seller.record_challenge(&ch).await?;
            Ok(GuardOutcome::Challenge(Box::new(ch)))
        }
        Some(cred) => {
            seller.check_route_policy(&cred, &make_challenge()?).await?;
            match seller.handle_metered(cred, measure).await? {
                HandleOutcome::Settled {
                    receipt,
                    management,
                } => Ok(GuardOutcome::Settled {
                    receipt,
                    management,
                }),
                HandleOutcome::Rejected { reason } => Ok(GuardOutcome::Rejected { reason }),
            }
        }
    }
}

/// Route-aware entry point. Bind the actual trusted request method and absolute
/// URL before returning a quote; all paid replays must present the same binding.
pub async fn run_bound<F: FacilitatorClient>(
    seller: &Seller<F>,
    headers: &HeaderMap,
    binding: &ResourceBinding,
    make_challenge: impl FnOnce() -> Result<Challenge, AppPayError>,
) -> Result<GuardOutcome, AppPayError> {
    let current = make_challenge()?;
    match parse_credential(headers)? {
        None => {
            seller
                .record_bound_challenge(&current, binding.clone())
                .await?;
            Ok(GuardOutcome::Challenge(Box::new(current)))
        }
        Some(cred) => {
            seller.check_route_policy(&cred, &current).await?;
            Ok(to_guard(seller.handle_bound(cred, binding).await?))
        }
    }
}

pub async fn run_metered_bound<F, Fut>(
    seller: &Seller<F>,
    headers: &HeaderMap,
    binding: &ResourceBinding,
    make_challenge: impl FnOnce() -> Result<Challenge, AppPayError>,
    measure: impl FnOnce() -> Fut,
) -> Result<GuardOutcome, AppPayError>
where
    F: FacilitatorClient,
    Fut: std::future::Future<Output = String>,
{
    let current = make_challenge()?;
    match parse_credential(headers)? {
        None => {
            seller
                .record_bound_challenge(&current, binding.clone())
                .await?;
            Ok(GuardOutcome::Challenge(Box::new(current)))
        }
        Some(cred) => {
            seller.check_route_policy(&cred, &current).await?;
            Ok(to_guard(
                seller.handle_metered_bound(cred, binding, measure).await?,
            ))
        }
    }
}

fn to_guard(outcome: HandleOutcome) -> GuardOutcome {
    match outcome {
        HandleOutcome::Settled {
            receipt,
            management,
        } => GuardOutcome::Settled {
            receipt,
            management,
        },
        HandleOutcome::Rejected { reason } => GuardOutcome::Rejected { reason },
    }
}

/// Protocol field and behavior documentation.
pub fn parse_credential(headers: &HeaderMap) -> Result<Option<Credential>, AppPayError> {
    let Some(v) = headers.get(AUTHORIZATION) else {
        return Ok(None);
    };
    let s = v
        .to_str()
        .map_err(|e| AppPayError::InvalidParams(e.to_string()))?;
    let Some((scheme, rest)) = s.trim().split_once(char::is_whitespace) else {
        return Ok(None);
    };
    if !scheme.eq_ignore_ascii_case(PAYMENT_SCHEME) {
        return Ok(None);
    }
    let bytes = base64::engine::general_purpose::URL_SAFE_NO_PAD
        .decode(rest.trim())
        .map_err(|e| AppPayError::InvalidParams(e.to_string()))?;
    let cred =
        serde_json::from_slice(&bytes).map_err(|e| AppPayError::InvalidParams(e.to_string()))?;
    Ok(Some(cred))
}

/// Protocol field and behavior documentation.
pub fn challenge_response(challenge: &Challenge) -> Response {
    let mut resp = (
        StatusCode::PAYMENT_REQUIRED,
        r#"{"error":"Payment Required"}"#,
    )
        .into_response();
    if let Ok(v) = HeaderValue::from_str(&www_authenticate_value(challenge)) {
        resp.headers_mut().insert(WWW_AUTHENTICATE, v);
    }
    resp.headers_mut()
        .insert(CACHE_CONTROL, HeaderValue::from_static("no-store"));
    resp
}

/// Protocol field and behavior documentation.
pub fn www_authenticate_value(c: &Challenge) -> String {
    format!(
        "{} id=\"{}\", realm=\"{}\", protocol=\"{}\", method=\"{}\", intent=\"{}\", expires=\"{}\", opaque=\"{}\", request=\"{}\"",
        PAYMENT_SCHEME,
        c.id,
        c.realm,
        c.protocol,
        c.method.as_str(),
        c.intent.as_str(),
        c.expires,
        c.opaque.raw(),
        c.request.raw(),
    )
}

/// Protocol field and behavior documentation.
/// Protocol field and behavior documentation.
/// `Challenge` returns 402 + WWW-Authenticate.
/// Protocol field and behavior documentation.
/// Protocol field and behavior documentation.
/// Protocol field and behavior documentation.
/// Protocol field and behavior documentation.
///
/// Protocol field and behavior documentation.
pub fn respond_guard(
    outcome: GuardOutcome,
    success_body: impl FnOnce(&Receipt) -> Response,
) -> Response {
    match outcome {
        GuardOutcome::Challenge(ch) => challenge_response(&ch),
        GuardOutcome::Settled { receipt, .. } => {
            let resp = if receipt.success && receipt.status == app_protocol::ReceiptStatus::Success
            {
                success_body(&receipt)
            } else {
                let status =
                    serde_json::to_value(receipt.status).unwrap_or(serde_json::Value::Null);
                (
                    StatusCode::PAYMENT_REQUIRED,
                    axum::Json(serde_json::json!({ "ok": false, "status": status })),
                )
                    .into_response()
            };
            attach_receipt(resp, &receipt)
        }
        GuardOutcome::Rejected { reason } => (StatusCode::FORBIDDEN, reason).into_response(),
    }
}

/// Protocol field and behavior documentation.
pub fn attach_receipt(mut resp: Response, receipt: &Receipt) -> Response {
    if let Ok(json) = serde_json::to_vec(receipt) {
        let b64 = base64::engine::general_purpose::URL_SAFE_NO_PAD.encode(json);
        if let Ok(v) = HeaderValue::from_str(&b64) {
            resp.headers_mut()
                .insert(HeaderName::from_static("payment-receipt"), v);
        }
    }
    resp
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn accepted_pending_receipt_does_not_release_resource() {
        let receipt = Receipt {
            success: true,
            status: app_protocol::ReceiptStatus::Pending,
            protocol: "app/1".into(),
            method: app_protocol::MethodName("evm".into()),
            intent: Some(app_protocol::IntentName::Subscription),
            offer_id: Some("offer".into()),
            payer: Some("payer".into()),
            reference: None,
            settled_amount: None,
            period: None,
            plan_change_triggered: None,
            new_sub_id: None,
            fee: None,
            timestamp: "2026-11-24T00:00:00Z".into(),
            error_reason: None,
            error_message: None,
        };
        let response = respond_guard(
            GuardOutcome::Settled {
                receipt: Box::new(receipt),
                management: None,
            },
            |_| panic!("pending must not deliver the protected resource"),
        );
        assert_eq!(response.status(), StatusCode::PAYMENT_REQUIRED);
        assert!(response.headers().contains_key("payment-receipt"));
    }
}
