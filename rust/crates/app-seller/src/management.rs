//! Seller-initiated subscription operations and their local projections.
use super::*;

impl<F: FacilitatorClient> Seller<F> {
    /// Read-only recovery for an accepted refund; does not require a signer.
    pub async fn reconcile_refund(&self, oid: &str) -> Result<Receipt, AppPayError> {
        let record = self
            .store
            .get(oid)
            .await
            .map_err(map_store_err)?
            .ok_or(AppPayError::OfferNotFound)?;
        if record.intent != IntentName::Refund {
            return Err(AppPayError::UnsupportedIntent);
        }
        let attempt = record.management.ok_or(AppPayError::OfferNotFound)?;
        let origin = attempt.request["originOfferId"].as_str().ok_or_else(|| {
            AppPayError::InvalidParams("stored refund is missing its origin".into())
        })?;
        let mut receipt = attempt.receipt.ok_or_else(|| {
            AppPayError::InternalError(
                "refund outcome unknown; inspect authority before recovery".into(),
            )
        })?;
        self.recover_refund(oid, origin, &mut receipt).await?;
        self.save_refund_receipt(oid, &receipt).await?;
        Ok(receipt)
    }
    pub(super) async fn save_refund_receipt(
        &self,
        oid: &str,
        receipt: &Receipt,
    ) -> Result<(), AppPayError> {
        let receipt = receipt.clone();
        self.store
            .update(
                oid,
                Box::new(move |current| {
                    let mut record =
                        current.ok_or_else(|| StoreError::Backend("refund disappeared".into()))?;
                    let attempt = record.management.as_mut().ok_or(StoreError::Duplicate)?;
                    // Once terminal, a lagging status response cannot roll the refund back.
                    if !attempt.receipt.as_ref().is_some_and(|r| {
                        matches!(r.status, ReceiptStatus::Success | ReceiptStatus::Failed)
                    }) {
                        record.status = match receipt.status {
                            ReceiptStatus::Success => OfferStatus::Success,
                            ReceiptStatus::Failed => OfferStatus::Failed,
                            ReceiptStatus::Timeout => OfferStatus::Timeout,
                            ReceiptStatus::Pending => OfferStatus::Pending,
                        };
                        attempt.receipt = Some(receipt);
                    }
                    Ok(record)
                }),
            )
            .await
            .map_err(map_store_err)?;
        Ok(())
    }

    pub(super) async fn recover_refund(
        &self,
        oid: &str,
        origin: &str,
        receipt: &mut Receipt,
    ) -> Result<(), AppPayError> {
        if !matches!(
            receipt.status,
            ReceiptStatus::Pending | ReceiptStatus::Timeout
        ) {
            return Ok(());
        }
        let view = match self.facilitator.offer(oid).await {
            Ok(view) => view,
            Err(_) => return Ok(()),
        };
        if view.offer_id != oid
            || view.intent != IntentName::Refund
            || view
                .extra
                .get("originOfferId")
                .and_then(Value::as_str)
                .is_some_and(|id| id != origin)
        {
            return Err(AppPayError::InvalidParams(
                "refund status binding mismatch".into(),
            ));
        }
        let reference = view.extra.get("reference").and_then(Value::as_str);
        if receipt
            .reference
            .as_deref()
            .is_some_and(|known| !reference.is_some_and(|value| value.eq_ignore_ascii_case(known)))
        {
            return Ok(());
        }
        if let Some(status) = receipt_status_from_str(&view.status) {
            receipt.status = status;
            receipt.success = status == ReceiptStatus::Success;
            if receipt.reference.is_none() {
                receipt.reference = reference.map(str::to_owned);
            }
        }
        Ok(())
    }

    /// Rehydrate authoritative subscriptions after restart. This does not invent
    /// issued quotes, import Buyer files, or authorize any new fund movement.
    pub async fn reconcile_subscriptions(&self, buyer: &str) -> Result<usize, AppPayError> {
        let rows = self.subscription_rows(buyer).await?;
        let mut count = 0;
        for row in &rows {
            if row["chainIndex"].as_u64() != Some(self.chain_id)
                || !row["payer"]
                    .as_str()
                    .is_some_and(|p| p.eq_ignore_ascii_case(buyer))
            {
                continue;
            }
            let oid = row["offerId"]
                .as_str()
                .ok_or_else(|| AppPayError::InvalidParams("missing offerId".into()))?;
            let view = self.facilitator.offer(oid).await?;
            if view.intent != IntentName::Subscription
                || view.offer_id != oid
                || !view
                    .extra
                    .get("recipient")
                    .and_then(Value::as_str)
                    .is_some_and(|p| p.eq_ignore_ascii_case(&self.recipient))
                || !view
                    .extra
                    .get("payer")
                    .and_then(Value::as_str)
                    .is_some_and(|p| p.eq_ignore_ascii_case(buyer))
                || view.extra.get("chainId").and_then(Value::as_u64) != Some(self.chain_id)
                || !view
                    .extra
                    .get("token")
                    .and_then(Value::as_str)
                    .zip(row["token"].as_str())
                    .is_some_and(|(a, b)| a.eq_ignore_ascii_case(b))
            {
                continue;
            }
            let sub_id = row["subId"]
                .as_str()
                .ok_or_else(|| AppPayError::InvalidParams("missing subId".into()))?
                .to_owned();
            let plan = row["planId"]
                .as_str()
                .ok_or_else(|| AppPayError::InvalidParams("missing planId".into()))?
                .to_owned();
            let max = row["maxPeriods"]
                .as_u64()
                .filter(|v| *v > 0)
                .ok_or_else(|| AppPayError::InvalidParams("invalid maxPeriods".into()))?;
            let paid = row["lastChargedPeriod"]
                .as_u64()
                .filter(|v| *v <= max)
                .ok_or_else(|| AppPayError::InvalidParams("invalid paid progress".into()))?;
            let known = self.store.get(oid).await.map_err(map_store_err)?;
            let previous: Option<SubState> = known
                .as_ref()
                .filter(|r| !r.detail.is_null())
                .map(|r| r.detail_as())
                .transpose()
                .map_err(map_store_err)?;
            let may_switch = previous.as_ref().is_some_and(|state| {
                rows.iter().any(|r| {
                    r["subId"]
                        .as_str()
                        .is_some_and(|id| id.eq_ignore_ascii_case(&state.sub_id))
                        && r["changedToSubId"]
                            .as_str()
                            .is_some_and(|id| id.eq_ignore_ascii_case(&sub_id))
                })
            });
            let value = row.clone();
            let original_sub = previous.as_ref().map(|s| s.sub_id.clone());
            let oid_owned = oid.to_owned();
            self.store
                .update(
                    oid,
                    Box::new(move |current| {
                        let mut record = current.unwrap_or_else(|| {
                            OfferRecord::pending(oid_owned, IntentName::Subscription)
                        });
                        if record.intent != IntentName::Subscription {
                            return Err(StoreError::Backend("offer intent mismatch".into()));
                        }
                        let mut state: SubState = if record.detail.is_null() {
                            SubState::default()
                        } else {
                            record.detail_as()?
                        };
                        if original_sub.as_deref().is_some_and(|id| id != state.sub_id) {
                            return Ok(record);
                        }
                        let switched =
                            !state.sub_id.is_empty() && !state.sub_id.eq_ignore_ascii_case(&sub_id);
                        if switched && !may_switch {
                            return Ok(record);
                        }
                        if !switched && !state.sub_id.is_empty() && paid < state.periods_charged {
                            return Ok(record);
                        }
                        if switched {
                            state = SubState::default();
                        }
                        state.sub_id = sub_id;
                        state.payer = value["payer"]
                            .as_str()
                            .unwrap_or_default()
                            .to_ascii_lowercase();
                        state.plan_id = plan;
                        state.max_periods = max;
                        state.periods_charged = paid;
                        state.period_sec = value["periodSec"].as_u64().unwrap_or(0);
                        state.next_charge_at =
                            value["nextChargeableAt"].as_u64().unwrap_or(u64::MAX);
                        if state
                            .period_charge
                            .as_ref()
                            .is_some_and(|a| paid > a.previous_period)
                        {
                            state.period_charge = None;
                        }
                        state.status = if state.status == "cancelled" {
                            "cancelled"
                        } else if value["serviceEnded"] == true || paid >= max {
                            "completed"
                        } else if state.period_charge.is_some() {
                            "reconciling"
                        } else if value["isActive"] == false {
                            "cancelled"
                        } else if value["isActive"] == true && state.next_charge_at != u64::MAX {
                            "active"
                        } else {
                            "reconciling"
                        }
                        .into();
                        record.set_detail(&state)?;
                        Ok(record)
                    }),
                )
                .await
                .map_err(map_store_err)?;
            count += 1;
        }
        Ok(count)
    }

    pub(super) async fn charge_subscription_operation(
        &self,
        offer_id: &str,
        sync: bool,
    ) -> Result<Receipt, AppPayError> {
        let reconciled = self.reconcile_offer(offer_id).await;
        let record = self
            .store
            .get(offer_id)
            .await
            .map_err(map_store_err)?
            .ok_or(AppPayError::OfferNotFound)?;
        if record.intent != IntentName::Subscription {
            return Err(AppPayError::UnsupportedIntent);
        }
        let state: SubState = record.detail_as().map_err(map_store_err)?;
        if let Some(previous) = state.period_charge {
            return previous.receipt.ok_or_else(|| {
                AppPayError::InternalError(
                    "period charge outcome unknown; read-only reconciliation required".into(),
                )
            });
        }
        reconciled?;
        let payer = state.payer.clone();
        let sub_id = state.sub_id.clone();
        let period = state.periods_charged;
        self.store
            .update(
                offer_id,
                Box::new(move |current| {
                    let mut record = current
                        .ok_or_else(|| StoreError::Backend("subscription disappeared".into()))?;
                    let mut state: SubState = record.detail_as()?;
                    if state.status != "active"
                        || state.period_charge.is_some()
                        || state.sub_id != sub_id
                        || state.periods_charged != period
                    {
                        return Err(StoreError::Duplicate);
                    }
                    state.period_charge = Some(PeriodChargeAttempt {
                        previous_period: period,
                        receipt: None,
                    });
                    state.status = "reconciling".into();
                    record.set_detail(&state)?;
                    Ok(record)
                }),
            )
            .await
            .map_err(map_store_err)?;
        let receipt = self.facilitator.subscription_charge(offer_id, sync).await?;
        if receipt.protocol != "app/1"
            || receipt.method.as_str() != "evm"
            || receipt.offer_id.as_deref().is_some_and(|id| id != offer_id)
            || receipt
                .intent
                .is_some_and(|intent| intent != IntentName::Subscription)
            || receipt
                .payer
                .as_deref()
                .is_some_and(|p| !p.eq_ignore_ascii_case(&payer))
            || (receipt.status == ReceiptStatus::Success
                && (!receipt.success
                    || receipt.offer_id.is_none()
                    || receipt.intent.is_none()
                    || receipt.payer.is_none()))
        {
            return Err(AppPayError::InvalidParams(
                "period charge receipt binding mismatch".into(),
            ));
        }
        let saved = receipt.clone();
        self.store
            .update(
                offer_id,
                Box::new(move |current| {
                    let mut record = current
                        .ok_or_else(|| StoreError::Backend("subscription disappeared".into()))?;
                    let mut state: SubState = record.detail_as()?;
                    if let Some(attempt) = state.period_charge.as_mut() {
                        if attempt.previous_period == period {
                            attempt.receipt = Some(saved);
                        }
                    }
                    record.set_detail(&state)?;
                    Ok(record)
                }),
            )
            .await
            .map_err(map_store_err)?;
        // Query failure must not erase accepted evidence or trigger another POST.
        let _ = self.refresh_subscription(offer_id).await;
        Ok(receipt)
    }

    pub(super) async fn project_subscription_cancel(
        &self,
        offer_id: &str,
        pending_only: bool,
    ) -> Result<(), AppPayError> {
        self.store
            .update(
                offer_id,
                Box::new(move |current| {
                    let Some(mut record) = current else {
                        return Err(StoreError::Backend("subscription not tracked".into()));
                    };
                    if record.intent != IntentName::Subscription {
                        return Err(StoreError::Backend("not a subscription".into()));
                    }
                    let mut state: SubState = record.detail_as()?;
                    if pending_only {
                        state.pending_change = None;
                    } else {
                        state.status = "cancelled".into();
                    }
                    record.set_detail(&state)?;
                    Ok(record)
                }),
            )
            .await
            .map_err(map_store_err)?;
        Ok(())
    }
}
