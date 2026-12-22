//! Request structures for each intent — decoded contents of `challenge.request`.
//!
//! All amounts are base-unit strings; method-specific items (chainId/acceptedTypes/permit2 domain)
//! are carried in `methodDetails`.

use serde::{Deserialize, Serialize};

use crate::payload::PayloadKind;

/// Optional fields common to all intents: display / reconciliation only, not used for settlement.
#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Resource {
    pub url: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub description: Option<String>,
}

/// EVM rail details; `accepted_types` is derived from `GET /capabilities`.
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MethodDetails {
    pub chain_id: u64,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub fee_payer: Option<bool>,
    pub accepted_types: Vec<PayloadKind>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub permit2: Option<Permit2Domain>,
    /// Preserve method-specific extensions such as escrowContract and meter.
    #[serde(flatten)]
    pub extensions: serde_json::Map<String, serde_json::Value>,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Permit2Domain {
    pub permit2_address: String,
    /// Facilitator proxy。
    pub spender: String,
    pub eip712_domain: serde_json::Value,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub facilitator: Option<String>,
}

/// charge: one-time exact amount.
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ChargeRequest {
    pub amount: String,
    pub currency: String,
    pub recipient: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub external_id: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub resource: Option<Resource>,
    pub method_details: MethodDetails,
}

/// upto: metered with a ceiling. `amount` = maximum charge ceiling for one request.
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UptoRequest {
    pub amount: String,
    pub currency: String,
    pub recipient: String,
    /// Display only; not used for settlement.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub meter: Option<Meter>,
    pub method_details: MethodDetails,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Meter {
    pub unit: String,
    pub unit_price: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub description: Option<String>,
}

/// Session: on-chain deposit + off-chain voucher. `amount` is the fixed opening deposit.
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SessionRequest {
    pub amount: String,
    pub currency: String,
    pub recipient: String,
    /// Reuse an existing session contract address (no contract deployment prerequisite).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub channel_contract: Option<String>,
    pub method_details: MethodDetails,
}

/// subscription: one Permit2 AllowanceTransfer authorization for multiple periods.
/// `amount` = amount per period.
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SubscriptionRequest {
    pub amount: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub amount_per_period: Option<String>,
    pub currency: String,
    pub recipient: String,
    pub period_mode: PeriodMode,
    pub period_sec: u64,
    /// Natural-month anchor.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub billing_anchor: Option<u64>,
    pub max_periods: u32,
    #[serde(default)]
    pub start_at: u64,
    pub plan: Plan,
    pub subscription_contract: String,
    pub facilitator: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub initial_charge: Option<InitialCharge>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub terms_deadline: Option<u64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub salt: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub permit_hash: Option<String>,
    #[serde(flatten)]
    pub extensions: serde_json::Map<String, serde_json::Value>,
    pub method_details: MethodDetails,
    /// Plan changes: upgrade immediately / downgrade at period end.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub change_from: Option<ChangeFrom>,
}

#[derive(Clone, Copy, Debug, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum PeriodMode {
    FixedSeconds,
    CalendarMonth,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Plan {
    #[serde(rename = "id", alias = "planId")]
    pub plan_id: String,
    #[serde(default)]
    pub tier: u8,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct InitialCharge {
    pub periods: u32,
    pub amount: String,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ChangeFrom {
    pub from_sub_id: String,
    pub effective_at: String,
}

/// refund: `/refund` request body (bypasses 402).
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RefundRequest {
    pub origin_offer_id: String,
    /// Seller-generated UUID: idempotency key and business key for this refund.
    pub refund_offer_id: String,
    /// Refund amount (= payload.value); cumulative amount must not exceed the original settlement.
    pub amount: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub reason: Option<String>,
    pub payload: crate::payload::RefundPayload,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub sync_settle: Option<bool>,
}
