//! APP/1 **subscription** seller server (recurring, one signature many periods).
//!
//! Run: `cargo run --example subscription_server --features signer`
//! Env: same as charge_server.
//!
//! No seller signer needed: the buyer signs one Permit2 AllowanceTransfer
//! (PermitSingle); the seller forwards to /settle to create the subscription.
//! Two plans (basic tier 1 / pro tier 2) + full lifecycle, each a separate
//! buyer-callable URL:
//!   - `GET  /basic`               subscribe to basic (402 → sign → replay)
//!   - `GET  /pro`                 subscribe to pro
//!   - `GET  /change/:offerId/:toPlan`  change plan (fromSubId ← APP-Access proof; reuses offerId, subId migrates)
//!   - `POST /cancel`              relay buyer-signed cancelAuthorization
//!   - `POST /cancel-pending`      relay buyer-signed revoke of a scheduled downgrade
//!   - `POST /admin/charge/:offerId`  seller-driven per-period charge (cron in prod)

use std::sync::Arc;

use app_examples::{expires_in, facilitator, offer_id, Merchant};
use app_facilitator::{
    CancelResult, FacilitatorClient, ReqwestFacilitator, SubCancelBody, SubCancelPendingBody,
};
use app_protocol::IntentName;
use app_seller::{ChallengeSpec, Seller};
use app_store::MemoryStore;
use app_transport_axum::{parse_credential, respond_guard, run};
use axum::extract::{Path, State};
use axum::http::{HeaderMap, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post};
use axum::{Json, Router};
use base64::Engine;
use serde_json::{json, Value};

#[derive(Clone)]
struct AppState {
    seller: Arc<Seller<ReqwestFacilitator>>,
    m: Merchant,
    /// Facilitator EOA from /capabilities; pinned into the subscription challenge
    /// so the buyer signs it into SubscriptionTerms (Mi28/NLIi §8 reuse x402 terms).
    facilitator: String,
}

#[tokio::main]
async fn main() {
    // `RUST_LOG=debug` surfaces the SDK's facilitator request/response logs.
    env_logger::init();
    let m = Merchant::from_env();
    let fac = Arc::new(facilitator());
    // Pin the facilitator EOA for the subscription terms (like x402 sources it from
    // /supported; here from /capabilities methods.evm.facilitator).
    let caps = fac.capabilities().await.expect("GET /capabilities failed");
    let facilitator_eoa = caps
        .facilitator()
        .expect("capabilities missing methods.evm.facilitator")
        .to_string();
    let mut builder = Seller::new(
        "api.merchant.com",
        m.pay_to.clone(),
        m.chain_id,
        fac.clone(),
        Arc::new(MemoryStore::new()),
    )
    .with_default_methods();
    // Optional seller signer for `/admin/refund` (signs the seller-eip3009 refund).
    // Only wired when SELLER_PRIVATE_KEY is set (its address MUST equal PAY_TO);
    // absent → refund returns "requires a SellerSigner". Subscribe/change don't use it.
    #[cfg(feature = "signer")]
    if std::env::var("SELLER_PRIVATE_KEY").is_ok() {
        builder = builder.with_signer(Arc::new(app_examples::signer::ExampleSigner::from_env()));
    }
    let seller = Arc::new(builder);

    // Implementation detail.
    // Implementation detail.
    // Implementation detail.
    {
        let sched = seller.clone();
        tokio::spawn(async move {
            let mut tick = tokio::time::interval(std::time::Duration::from_secs(3600));
            loop {
                tick.tick().await;
                let now = chrono::Utc::now().timestamp().max(0) as u64;
                for (oid, res) in sched.run_due_charges(now).await {
                    match res {
                        Ok(r) if r.success => log::info!("scheduler: charged subscription {oid}"),
                        Ok(r) => {
                            log::warn!("scheduler: {oid} charge non-success: {:?}", r.status)
                        }
                        Err(e) => log::warn!("scheduler: {oid} charge failed: {e}"),
                    }
                }
            }
        });
    }

    let app = Router::new()
        // Unified resource gateways — ONE URL each, dispatched by header:
        // no header → 402 subscribe offer; `APP-Access` → content (no /settle);
        // `Authorization: Payment` → settle the subscribe/upgrade credential.
        .route("/basic", get(basic_resource))
        .route("/pro", get(pro_resource))
        // Discoverable plan catalog (out-of-band menu; a single-plan 402 can't list plans).
        .route("/plans", get(plans))
        // Plan change (bidirectional): `:toPlan` = basic|pro picks target + direction.
        // `fromSubId` is NOT a path param — it's recovered from the `APP-Access` proof
        // (the buyer's current subscription), mirroring the x402 reference's
        // proof-driven change (`GET /subscription/change`).
        .route("/change/:offer_id/:to_plan", get(change_plan))
        .route("/cancel", post(cancel))
        .route("/cancel-pending", post(cancel_pending))
        .route("/admin/charge/:offer_id", post(charge_period))
        // Admin/facilitator ops (§4.4/§4.5/§4.6): inspect an offer, its tx history,
        // and issue a refund. Read-only offer queries need no signer; refund does.
        .route("/admin/offer/:offer_id", get(offer_view))
        .route("/admin/offer/:offer_id/transactions", get(offer_txs))
        .route("/admin/refund/:origin_offer_id", post(refund))
        .with_state(AppState {
            seller,
            m,
            facilitator: facilitator_eoa,
        });

    let listener = tokio::net::TcpListener::bind("0.0.0.0:4034").await.unwrap();
    println!("subscription server on http://localhost:4034");
    #[cfg(not(feature = "signer"))]
    println!(
        "  ⚠️  APP-Access verification DISABLED — every content GET will 403. \
         Restart with `--features signer` to serve subscribers."
    );
    #[cfg(feature = "signer")]
    println!("  ✅ APP-Access verification enabled (ecrecover)");
    println!("  basic resource:  GET  /basic   (tier 1, $0.005/period) — unified gateway:");
    println!("  pro resource:    GET  /pro     (tier 2, $0.02/period)  — unified gateway:");
    println!("     · no header              → 402 subscribe offer");
    println!("     · APP-Access proof       → 200 content (no /settle; needs --features signer)");
    println!("     · Authorization: Payment → settle the subscribe/upgrade credential");
    println!(
        "  change plan:     GET  /change/:offerId/:toPlan  (+ APP-Access proof → fromSubId; \
         toPlan=basic|pro; pro=upgrade/immediate, basic=downgrade/period_end)"
    );
    println!(
        "  cancel:          POST /cancel              (body: {{offer_id, cancelAuthorization}})"
    );
    println!("  cancel-pending:  POST /cancel-pending      (body: {{offer_id, authorization}})");
    println!(
        "  charge period:   POST /admin/charge/:offerId               (§4.8 subscription charge)"
    );
    println!("  offer status:    GET  /admin/offer/:offerId                 (§4.5 offer + sub/session block)");
    println!("  offer txs:       GET  /admin/offer/:offerId/transactions    (§4.6 money-movement history)");
    println!("  refund:          POST /admin/refund/:originOfferId          (§4.4 body {{to,value,reason?}}; needs SELLER_PRIVATE_KEY + TOKEN_NAME/VERSION)");
    axum::serve(listener, app).await.unwrap();
}

/// A subscription plan the seller offers. `tier` must be unique across plans —
/// the contract derives upgrade/downgrade direction from it (same-tier change is
/// rejected). Amounts are atomic (token base units, 6 decimals here).
struct Plan {
    plan_id: &'static str,
    tier: u64,
    per_period: u64,
    max_periods: u64,
    period_mode: &'static str,
}

const BASIC: Plan = Plan {
    plan_id: "basic_monthly",
    tier: 1,
    per_period: 5_000, // $0.005
    max_periods: 12,
    period_mode: "calendar_month",
};
const PRO: Plan = Plan {
    plan_id: "pro_monthly",
    tier: 2,
    per_period: 20_000, // $0.02
    max_periods: 12,
    period_mode: "calendar_month",
};

/// The plan catalog — the single source of truth for `/plans`, the change
/// endpoint's target lookup, and (implicitly) direction. Add a plan here and it's
/// discoverable + changeable without editing `change_plan`.
const PLANS: &[Plan] = &[BASIC, PRO];

/// Look up a plan by `plan_id` or its short alias (the segment before `_`, e.g.
/// `pro` → `pro_monthly`). Returns None for an unknown name.
fn plan_by_name(name: &str) -> Option<&'static Plan> {
    PLANS
        .iter()
        .find(|p| p.plan_id == name || p.plan_id.split('_').next() == Some(name))
}

/// A plan-change context for the challenge's `changeFrom`. `direction` is
/// `"upgrade"` (→ `effectiveAt: "immediate"`, proration on activation) or
/// `"downgrade"` (→ `effectiveAt: "period_end"`, deferred + no initial charge).
/// The seller derives it by comparing the source vs. target plan tier — like the
/// x402 `build_change_accepts` (upgrade when moving to a higher tier).
struct ChangeCtx<'a> {
    from_sub_id: &'a str,
    direction: &'a str,
}

/// Deterministic bytes32 salt derived from the offerId. The buyer echoes this
/// salt verbatim into the signed SubscriptionTerms, and the facilitator binds
/// `terms.salt == challenge.request.salt` (backend-required; not in
/// Mi28/NLIi/LHdD — same doc-vs-backend gap as `termsDeadline`/`plan.id`).
/// Deriving from the offerId keeps it stable across the challenge→sign→settle
/// roundtrip and identical when a plan change reuses the offerId.
fn salt_from_offer_id(oid: &str) -> String {
    app_signer::bytes32_left_pad(oid.as_bytes())
}

/// Each new plan-change quote gets a fresh business salt. Replays preserve
/// the issued salt, while a new change from the same subId remains distinct.
fn salt_for_change() -> String {
    // Fresh per issued change, including a second downgrade from the same subId.
    // Replays keep the salt in their immutable issued Challenge snapshot.
    app_signer::bytes32_left_pad(uuid::Uuid::new_v4().as_bytes())
}

/// Pack a short plan identifier into a bytes32 (Solidity `bytes32("...")`
/// convention: UTF-8 bytes left-aligned, zero-padded). The APP/1 facilitator
/// stores planId as bytes32 and rejects a human string ("invalid_bytes32:
/// planId"); GET /offer returns the unpacked human name, so the encoding must be
/// reversible (ASCII-packed), not a keccak hash. Name must be ≤ 32 bytes.
fn plan_id_bytes32(name: &str) -> String {
    app_signer::bytes32_left_pad(name.as_bytes())
}

/// Build the subscription challenge `request` for a plan. `change_from` present
/// = upgrade/downgrade of an existing sub (adds `changeFrom`); absent = a fresh
/// subscribe. Buyer signs the same Permit2 AllowanceTransfer either way. `oid`
/// seeds the terms `salt` the facilitator binds against.
fn plan_request(
    m: &Merchant,
    facilitator: &str,
    plan: &Plan,
    change: Option<&ChangeCtx>,
    oid: &str,
) -> Value {
    let now = chrono::Utc::now().timestamp() as u64;
    let allowance = (plan.per_period * plan.max_periods).to_string(); // ≈ maxPeriods × perPeriod
                                                                      // About 13 months of authorization validity.
    let expiration = now + 400 * 24 * 3600;
    // calendar_month has no fixed period length (contract advances by month);
    // fixed_seconds would carry a real value. periodSec is a signed term, so
    // emit it explicitly for the facilitator's cross-check.
    let period_sec: u64 = if plan.period_mode == "calendar_month" {
        0
    } else {
        30 * 24 * 3600
    };
    // Create uses an offerId-derived salt. Each issued change uses a fresh salt;
    // a replay keeps the original salt in its recorded Challenge snapshot.
    let salt = match change {
        Some(_) => salt_for_change(),
        None => salt_from_offer_id(oid),
    };
    let mut req = json!({
        // Per-period charge. Mi28 §4.3 ex.7 names it `amountPerPeriod` in the
        // (decoded) subscription challenge.request — the facilitator reconstructs
        // SubscriptionTerms from here (payload is now flat, no terms object), so
        // the name must match. `amount` kept for GET /offer / §4.5 parity.
        "amountPerPeriod": plan.per_period.to_string(),
        "amount": plan.per_period.to_string(),
        // fixed per-period (Mi28 §8 / LHdD §9.4); the only mode this backend supports.
        "amountMode": "fixed",
        "currency": m.token,
        "recipient": m.pay_to,
        // Seller-computed inputs the buyer signs into the PermitSingle
        // (allowance ≈ maxPeriods × amount + buffer):
        "allowance": allowance,
        "expiration": expiration,
        // Deadline for accepting these subscription terms (epoch s). Backend-required
        // (not in Mi28/NLIi/LHdD); must outlast the challenge window so the buyer can
        // sign in time — 10 min here vs the 5-min challenge expiry.
        "termsDeadline": now + 600,
        // Terms salt (bytes32) — signed into SubscriptionTerms by the buyer;
        // facilitator binds it to challenge.request. Backend-required, undocumented.
        "salt": salt,
        // plan = { id, tier }. The facilitator reads `plan.id` as the bytes32
        // planId (it stores planId on-chain as bytes32), so pack the human plan
        // name into bytes32 — a raw string yields "invalid_bytes32: planId".
        // `tier` is the only signed part.
        "plan": { "id": plan_id_bytes32(plan.plan_id), "tier": plan.tier },
        // Facilitator EOA — signed into SubscriptionTerms by the buyer (from
        // /capabilities; x402 sources it from /supported the same way).
        "facilitator": facilitator,
        "maxPeriods": plan.max_periods,
        "periodMode": plan.period_mode,
        // Explicit periodSec (signed term #6): calendar_month ⇒ 0. The buyer
        // derives the same from periodMode; sending it lets the facilitator's
        // terms↔request cross-check pass without relying on its own derivation.
        "periodSec": period_sec,
        // Subscription start (signed term #8). 0 = contract uses block.timestamp
        // at create; emit it so the facilitator can validate terms.startAt.
        "startAt": 0,
        // Upfront charge at create (signed terms #9/#10). No initial charge for
        // these plans. Mi28 §4.3 ex.7 sub-keys are `periods`/`amount`; the
        // facilitator reconstructs terms.initialCharge{Periods,Amount} from here.
        "initialCharge": { "periods": 0, "amount": "0" },
        "methodDetails": {
            "chainId": m.chain_id,
            "acceptedTypes": ["permit2"],
            // AllowanceTransfer mode (Mi28 §2.2.3); spender/nonce/permit2Address are
            // read live by the buyer from GET /subscription/allowance-status (§4.11).
            "permit2": { "mode": "allowance" }
        },
    });
    if let Some(c) = change {
        // Mirror the x402 change offer (x402-axum subscription.rs): `changeFrom`
        // carries BOTH `direction` and `effectiveAt`. The facilitator REQUIRES
        // `effectiveAt` (immediate | period_end); the buyer's change_effective_at_from
        // reads it (immediate → 1, period_end → 2). upgrade → immediate;
        // downgrade → period_end.
        let effective_at = if c.direction == "downgrade" {
            "period_end"
        } else {
            "immediate"
        };
        req["changeFrom"] = json!({
            "fromSubId": c.from_sub_id,
            "direction": c.direction,
            "effectiveAt": effective_at,
        });
        // A downgrade must not carry an upfront charge — the contract rejects
        // scheduleDowngrade with a nonzero initialCharge. These plans already
        // bill 0 initial, so this just makes the intent explicit.
        if c.direction == "downgrade" {
            req["initialCharge"] = json!({ "periods": 0, "amount": "0" });
        }
    }
    req
}

/// Shared subscribe/change flow: 402 challenge for `plan` (with optional
/// `change_from`) → buyer signs → seller forwards to /settle. `reuse_offer_id`
/// reuses an existing subscription's offerId (plan change: same offerId, subId
/// migrates — backend confirmed); `None` mints a fresh offerId (new subscribe).
async fn subscribe_plan(
    st: &AppState,
    headers: &HeaderMap,
    plan: &Plan,
    change: Option<ChangeCtx<'_>>,
    reuse_offer_id: Option<&str>,
) -> Response {
    if let Ok(Some(cred)) = parse_credential(headers) {
        let request = match cred.challenge.request.decode_value() {
            Ok(value) => value,
            Err(e) => return (StatusCode::BAD_REQUEST, e.to_string()).into_response(),
        };
        if !matches_plan_operation(&request, plan, change.is_some())
            || reuse_offer_id.is_some_and(|oid| {
                cred.challenge
                    .opaque
                    .decode_value()
                    .ok()
                    .and_then(|v| v["offerId"].as_str().map(str::to_owned))
                    .as_deref()
                    != Some(oid)
            })
        {
            return (
                StatusCode::FORBIDDEN,
                "credential does not belong to this plan/operation",
            )
                .into_response();
        }
    }
    let oid = reuse_offer_id.map(String::from).unwrap_or_else(offer_id);
    let make_challenge = || {
        st.seller.challenge(
            IntentName::Subscription,
            ChallengeSpec {
                // `request` (borrows &oid) is evaluated before `offer_id` (moves
                // oid) — literal-order matters so oid isn't used after move.
                request: plan_request(&st.m, &st.facilitator, plan, change.as_ref(), &oid),
                offer_id: oid,
                opaque_extra: None,
                expires: expires_in(5),
            },
        )
    };

    // Implementation detail.
    // Implementation detail.
    let changed = change.is_some();
    let plan_id = plan.plan_id;
    match run(&st.seller, headers, make_challenge).await {
        Ok(outcome) => respond_guard(outcome, move |_receipt| {
            let status = if changed { "changed" } else { "active" };
            Json(json!({ "plan": plan_id, "status": status })).into_response()
        }),
        Err(e) => (StatusCode::INTERNAL_SERVER_ERROR, e.to_string()).into_response(),
    }
}

fn matches_plan_operation(request: &Value, plan: &Plan, is_change: bool) -> bool {
    request["plan"]["id"] == plan_id_bytes32(plan.plan_id)
        && request["plan"]["tier"].as_u64() == Some(plan.tier)
        && request["amountPerPeriod"]
            .as_str()
            .and_then(|s| s.parse::<u64>().ok())
            == Some(plan.per_period)
        && request.get("changeFrom").is_some() == is_change
}

#[cfg(test)]
mod plan_policy_tests {
    use super::*;

    #[test]
    fn checks_plan_price_tier_and_create_change_boundary() {
        let mut request =
            json!({"plan":{"id":plan_id_bytes32(BASIC.plan_id),"tier":1},"amountPerPeriod":"5000"});
        assert!(matches_plan_operation(&request, &BASIC, false));
        assert!(!matches_plan_operation(&request, &PRO, false));
        assert!(!matches_plan_operation(&request, &BASIC, true));
        request["changeFrom"] = json!({"fromSubId":"test-sub","effectiveAt":"period_end"});
        assert!(matches_plan_operation(&request, &BASIC, true));
        assert!(!matches_plan_operation(&request, &BASIC, false));
        request["amountPerPeriod"] = json!("1");
        assert!(!matches_plan_operation(&request, &BASIC, true));
        request["amountPerPeriod"] = json!("5000");
        request["plan"]["tier"] = json!(2);
        assert!(!matches_plan_operation(&request, &BASIC, true));
    }

    #[test]
    fn new_changes_do_not_reuse_salts() {
        let first = salt_for_change();
        let second = salt_for_change();
        assert_eq!(first.len(), 66);
        assert!(first.starts_with("0x"));
        assert!(hex::decode(&first[2..]).is_ok());
        assert_ne!(first, second);
    }
}

/// Resource gateway shared by `/basic` and `/pro` — ONE URL per plan, dispatched
/// by header (x402 unified-gateway model), every branch delegating to existing
/// handlers (no challenge/payload assembly here):
///   - `APP-Access`             → verify the proof, serve content (NO /settle);
///   - `Authorization: Payment` → `subscribe_plan` settles the credential;
///   - no header                → `subscribe_plan` returns a 402 subscribe offer.
async fn resource(st: &AppState, headers: &HeaderMap, plan: &Plan) -> Response {
    if let Some(resp) = try_serve_access(st, plan, headers).await {
        return resp;
    }
    subscribe_plan(st, headers, plan, None, None).await
}

async fn basic_resource(State(st): State<AppState>, headers: HeaderMap) -> Response {
    resource(&st, &headers, &BASIC).await
}

async fn pro_resource(State(st): State<AppState>, headers: HeaderMap) -> Response {
    resource(&st, &headers, &PRO).await
}

/// Plan change (up OR down): `GET /change/:offerId/:toPlan` (toPlan = `basic` |
/// `pro`), authenticated by an `APP-Access` proof. Reuses the offerId so the subId
/// migrates. Direction derives from the target tier — pro (tier 2) =
/// upgrade/immediate, basic (tier 1) = downgrade/period_end (contract defers it).
///
/// `fromSubId` is recovered from the `APP-Access` proof (the buyer's current
/// subscription) instead of a path param — the same proof-driven model the x402
/// reference server uses for `GET /subscription/change`. Only the challenge phase
/// needs it: on the settle resend the buyer sends `Authorization: Payment` (no
/// `APP-Access`) and `run` never rebuilds the challenge, so `from_sub_id` is unused
/// there. APP/1's single-plan challenge can't emit a multi-plan menu (the middleware
/// feature the reference relies on), so the target plan stays an explicit `:toPlan`.
async fn change_plan(
    State(st): State<AppState>,
    Path((offer_id, to_plan)): Path<(String, String)>,
    headers: HeaderMap,
) -> Response {
    let Some(plan) = plan_by_name(&to_plan) else {
        return (
            StatusCode::BAD_REQUEST,
            format!("unknown target plan '{to_plan}' (see GET /plans)"),
        )
            .into_response();
    };
    // Direction from the catalog: the top-tier plan is the upgrade target, lower
    // tiers are downgrades. A production server derives it from the buyer's CURRENT
    // tier (target.tier vs from.tier) — that needs a subId→plan index (see
    // `Seller::gate_access` doc); the example infers from the catalog's max tier.
    let max_tier = PLANS.iter().map(|p| p.tier).max().unwrap_or(0);
    let direction = if plan.tier >= max_tier {
        "upgrade"
    } else {
        "downgrade"
    };
    // Recover `fromSubId` from the `APP-Access` proof in the challenge phase; on the
    // settle resend (payment credential present) the challenge isn't rebuilt, so an
    // empty `fromSubId` is unused.
    let from_sub_id = match parse_credential(&headers) {
        Ok(Some(_)) => String::new(),
        _ => match headers.get("APP-Access").and_then(|v| v.to_str().ok()) {
            Some(access) => match st
                .seller
                .authorize_subscription(access, Some(&offer_id), None)
                .await
            {
                Ok(row) => {
                    if row["token"]
                        .as_str()
                        .map_or(true, |token| !token.eq_ignore_ascii_case(&st.m.token))
                    {
                        return (
                            StatusCode::FORBIDDEN,
                            "subscription token differs from this resource",
                        )
                            .into_response();
                    }
                    if row["planTier"].as_u64() == Some(plan.tier) {
                        return (StatusCode::BAD_REQUEST, "already on the target plan")
                            .into_response();
                    }
                    row["subId"].as_str().unwrap_or_default().to_string()
                }
                Err(e) => {
                    return (StatusCode::FORBIDDEN, format!("access denied: {e}")).into_response()
                }
            },
            None => {
                return (
                    StatusCode::UNAUTHORIZED,
                    "APP-Access proof required to change plan (proves your current subscription)",
                )
                    .into_response()
            }
        },
    };
    let change = ChangeCtx {
        from_sub_id: &from_sub_id,
        direction,
    };
    subscribe_plan(&st, &headers, plan, Some(change), Some(&offer_id)).await
}

/// Cancel: the buyer signs a cancelAuthorization (`onchainos payment app
/// subscription cancel …`) and POSTs `{ offer_id, cancelAuthorization }`; the
/// seller relays it to `/subscription/cancel` (no 402 — a signed-auth relay).
async fn cancel(State(st): State<AppState>, Json(body): Json<Value>) -> Response {
    let Some(offer_id) = body.get("offer_id").and_then(Value::as_str) else {
        return (StatusCode::BAD_REQUEST, "offer_id required").into_response();
    };
    let Some(cancel_authorization) = body.get("cancelAuthorization").cloned() else {
        return (StatusCode::BAD_REQUEST, "cancelAuthorization required").into_response();
    };
    let req = SubCancelBody {
        offer_id: offer_id.to_string(),
        cancel_authorization,
        sync_settle: Some(true),
    };
    match st.seller.subscription_cancel(&req).await {
        Ok(r) => cancellation_response(&r),
        Err(e) => (StatusCode::BAD_GATEWAY, e.to_string()).into_response(),
    }
}

/// Cancel a not-yet-effective downgrade: the buyer signs the revoke authorization
/// (`onchainos payment app subscription cancel-pending …`) and POSTs
/// `{ offer_id, authorization }`; the seller relays it to
/// `/subscription/cancel-pending-change`.
async fn cancel_pending(State(st): State<AppState>, Json(body): Json<Value>) -> Response {
    let Some(offer_id) = body.get("offer_id").and_then(Value::as_str) else {
        return (StatusCode::BAD_REQUEST, "offer_id required").into_response();
    };
    let Some(authorization) = body.get("authorization").cloned() else {
        return (StatusCode::BAD_REQUEST, "authorization required").into_response();
    };
    let req = SubCancelPendingBody {
        offer_id: offer_id.to_string(),
        authorization,
        sync_settle: Some(true),
    };
    match st.seller.subscription_cancel_pending(&req).await {
        Ok(r) => cancellation_response(&r),
        Err(e) => (StatusCode::BAD_GATEWAY, e.to_string()).into_response(),
    }
}

/// Preserve the complete facilitator receipt for Buyer resolve, including
/// pending/failed outcomes and an absent reference. Do not synthesize fields.
fn cancellation_response(receipt: &CancelResult) -> Response {
    let response = Json(json!({
        "ok": receipt.success,
        "status": receipt.status,
        "offerId": receipt.offer_id,
        "reference": receipt.reference,
    }))
    .into_response();
    let encoded = match serde_json::to_vec(receipt) {
        Ok(json) => base64::engine::general_purpose::URL_SAFE_NO_PAD.encode(json),
        Err(error) => {
            return (StatusCode::INTERNAL_SERVER_ERROR, error.to_string()).into_response()
        }
    };
    match axum::http::HeaderValue::from_str(&encoded) {
        Ok(value) => {
            let mut response = response;
            response
                .headers_mut()
                .insert(app_protocol::PAYMENT_RECEIPT_HEADER, value);
            response
        }
        Err(error) => (StatusCode::INTERNAL_SERVER_ERROR, error.to_string()).into_response(),
    }
}

#[cfg(test)]
mod cancellation_response_tests {
    use super::*;
    use base64::Engine;

    #[test]
    fn does_not_invent_missing_receipt_metadata() {
        let receipt: CancelResult = serde_json::from_value(json!({
            "success": true,
            "status": "success",
            "offerId": "test-offer"
        }))
        .unwrap();
        let response = cancellation_response(&receipt);
        let bytes = base64::engine::general_purpose::URL_SAFE_NO_PAD
            .decode(response.headers()["payment-receipt"].to_str().unwrap())
            .unwrap();
        let decoded: Value = serde_json::from_slice(&bytes).unwrap();
        assert_eq!(decoded["reference"], Value::Null);
        for field in ["payer", "protocol", "intent", "timestamp", "settledAmount"] {
            assert!(decoded.get(field).is_none(), "invented {field}");
        }
    }

    #[tokio::test]
    async fn preserves_complete_receipt_and_existing_body() {
        for status in ["success", "pending", "failed", "timeout"] {
            for reference in [json!(null), json!(""), json!("transaction-reference")] {
                let receipt: CancelResult = serde_json::from_value(json!({
                    "success": status == "success",
                    "status": status,
                    "protocol": "app/1",
                    "method": "evm",
                    "intent": "subscription",
                    "offerId": "test-offer",
                    "payer": "0xabcdefabcdefabcdefabcdefabcdefabcdefabcd",
                    "reference": reference,
                    "settledAmount": "0",
                    "fee": "0",
                    "timestamp": "2026-01-01T00:00:00Z",
                    "errorReason": "test-reason",
                    "errorMessage": "test-message"
                }))
                .unwrap();
                let response = cancellation_response(&receipt);
                assert_eq!(response.status(), StatusCode::OK);
                let header = response.headers()["payment-receipt"].to_str().unwrap();
                let decoded = base64::engine::general_purpose::URL_SAFE_NO_PAD
                    .decode(header)
                    .unwrap();
                let decoded: Value = serde_json::from_slice(&decoded).unwrap();
                assert_eq!(decoded, serde_json::to_value(&receipt).unwrap());

                let body = axum::body::to_bytes(response.into_body(), usize::MAX)
                    .await
                    .unwrap();
                let body: Value = serde_json::from_slice(&body).unwrap();
                assert_eq!(
                    body,
                    json!({
                        "ok": receipt.success,
                        "status": receipt.status,
                        "offerId": receipt.offer_id,
                        "reference": receipt.reference,
                    })
                );
            }
        }
    }
}

/// Seller-driven per-period charge (normally a cron job, not an HTTP route).
async fn charge_period(State(st): State<AppState>, Path(offer_id): Path<String>) -> Response {
    match st.seller.subscription_charge(&offer_id, true).await {
        // Implementation detail.
        Ok(receipt) => Json(json!({
            "ok": receipt.success, "status": receipt.status, "receipt": receipt,
        }))
        .into_response(),
        Err(e) => (StatusCode::BAD_GATEWAY, e.to_string()).into_response(),
    }
}

/// `GET /plans` — the discoverable plan catalog (planId/tier/price/period), so a
/// buyer/agent can pick a plan and its change target out-of-band (APP/1's single-
/// plan 402 challenge can't emit a multi-plan menu inline).
async fn plans(State(st): State<AppState>) -> Response {
    let list: Vec<Value> = PLANS
        .iter()
        .map(|p| {
            json!({
                "planId": p.plan_id,
                "tier": p.tier,
                "amountPerPeriod": p.per_period.to_string(),
                "maxPeriods": p.max_periods,
                "periodMode": p.period_mode,
                "currency": st.m.token,
                "recipient": st.m.pay_to,
            })
        })
        .collect();
    Json(json!({ "plans": list })).into_response()
}

/// §4.5 `GET /offer` — an offer's status + polymorphic detail (subscription /
/// session block lives in `extra`). Read-only. `GET /admin/offer/:offerId`.
async fn offer_view(State(st): State<AppState>, Path(offer_id): Path<String>) -> Response {
    match st.seller.offer(&offer_id).await {
        Ok(o) => Json(o).into_response(),
        Err(e) => (StatusCode::BAD_GATEWAY, e.to_string()).into_response(),
    }
}

/// §4.6 `GET /offer/transactions` — the offer's full money-movement history
/// (subscription charges, refunds, …). `GET /admin/offer/:offerId/transactions`.
async fn offer_txs(State(st): State<AppState>, Path(offer_id): Path<String>) -> Response {
    match st.seller.offer_transactions(&offer_id, None).await {
        Ok(t) => Json(t).into_response(),
        Err(e) => (StatusCode::BAD_GATEWAY, e.to_string()).into_response(),
    }
}

/// §4.4 `POST /refund` — Seller-initiated refund of a settled offer. The seller
/// signs a `seller-eip3009` refund authorization (needs SELLER_PRIVATE_KEY = the
/// recipient, plus the token's EIP-712 domain via TOKEN_NAME / TOKEN_VERSION).
/// `POST /admin/refund/:originOfferId` body: `{ "to": "0xpayer", "value": "5000",
/// "reason"?: "…" }` (`to` = original payer, `value` ≤ the offer's settledAmount).
async fn refund(
    State(st): State<AppState>,
    Path(origin_offer_id): Path<String>,
    Json(body): Json<Value>,
) -> Response {
    let (Some(to), Some(value)) = (
        body.get("to").and_then(Value::as_str),
        body.get("value").and_then(Value::as_str),
    ) else {
        return (StatusCode::BAD_REQUEST, "body needs { to, value }").into_response();
    };
    let reason = body.get("reason").and_then(Value::as_str);
    // The settlement token's EIP-712 domain (EIP-3009 is verified by the token
    // contract). Read gracefully — a missing env returns a clean 400, not a panic.
    let (Ok(token_name), Ok(token_version)) =
        (std::env::var("TOKEN_NAME"), std::env::var("TOKEN_VERSION"))
    else {
        return (
            StatusCode::BAD_REQUEST,
            "refund needs TOKEN_NAME + TOKEN_VERSION env (the settlement token's EIP-712 \
             domain) — set them and RESTART the server so the process picks them up",
        )
            .into_response();
    };
    // Seller-generated refund UUID (idempotency key) + a deterministic bytes32
    // EIP-3009 nonce derived from it (unique per refund → anti-replay).
    let refund_offer_id = offer_id();
    let nonce = salt_from_offer_id(&refund_offer_id);
    let now = chrono::Utc::now().timestamp() as u64;
    let spec = app_seller::RefundSpec {
        origin_offer_id: &origin_offer_id,
        refund_offer_id: &refund_offer_id,
        reason,
        token: &st.m.token,
        token_name: &token_name,
        token_version: &token_version,
        chain_id: st.m.chain_id,
        to,
        value,
        nonce: &nonce,
        valid_after: 0,
        valid_before: now + 600,
        sync: true,
    };
    match st.seller.refund_signed(spec).await {
        Ok(receipt) => Json(json!({
            "ok": receipt.success,
            "status": receipt.status,
            "refundOfferId": refund_offer_id,
            "receipt": receipt,
        }))
        .into_response(),
        Err(e) => (StatusCode::BAD_GATEWAY, e.to_string()).into_response(),
    }
}

/// If the request carries an `APP-Access` proof header, verify it and return the
/// served content (`Some(200)`), or `Some(403)` on a bad proof. Absent → `None`,
/// so the caller (`basic_resource`/`pro_resource`) falls through to the
/// subscribe/settle path. This is the "access" branch of the unified resource
/// gateway: a returning subscriber proves access here and NEVER hits `/settle`.
/// Delegates signature verification and entitlement checks to the SDK's
/// `Seller::authorize_subscription` (requires the "signer" feature).
///
/// Require both the cryptographic proof and authoritative paid plan
/// entitlement. A Basic proof cannot unlock the Pro resource.
async fn try_serve_access(st: &AppState, plan: &Plan, headers: &HeaderMap) -> Option<Response> {
    let access = headers.get("APP-Access").and_then(|v| v.to_str().ok())?;
    Some(
        match st
            .seller
            .authorize_subscription(access, None, Some(&plan_id_bytes32(plan.plan_id)))
            .await
        {
            Ok(v)
                if v["token"]
                    .as_str()
                    .is_some_and(|token| token.eq_ignore_ascii_case(&st.m.token))
                    && v["planTier"].as_u64() == Some(plan.tier) =>
            {
                Json(json!({
                        "content": format!("🔓 {} content", plan.plan_id),
                        "plan": plan.plan_id,
                        "verifiedPayer": v["payer"],
                        "subId": v["subId"],
                }))
                .into_response()
            }
            Ok(_) => (
                StatusCode::FORBIDDEN,
                "subscription token/tier differs from this resource",
            )
                .into_response(),
            Err(e) => (StatusCode::FORBIDDEN, format!("access denied: {e}")).into_response(),
        },
    )
}
