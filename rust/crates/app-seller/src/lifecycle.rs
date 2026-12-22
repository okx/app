//! Issued quote snapshots and atomic, credential-bound mutation journals.
use super::*;
use app_store::PaymentAttempt;
use sha2::{Digest, Sha256};

pub(super) fn fingerprint(value: &impl Serialize) -> Result<String, AppPayError> {
    let value =
        serde_json::to_value(value).map_err(|e| AppPayError::InvalidParams(e.to_string()))?;
    Ok(hex::encode(Sha256::digest(
        Base64UrlJson::from_value(&value)?.raw().as_bytes(),
    )))
}

/// The request is checked against the immutable snapshot separately, allowing only
/// Buyer-added signing fields. Identity still binds every echoed envelope field.
pub(super) fn quote_key(c: &ChallengeEcho) -> Result<String, AppPayError> {
    fingerprint(&(
        &c.id,
        &c.realm,
        &c.protocol,
        &c.method,
        c.intent,
        &c.expires,
        &c.opaque,
    ))
}

pub(super) fn payer(cred: &Credential) -> Result<String, AppPayError> {
    let source = cred.source.as_deref().and_then(|s| s.rsplit(':').next());
    let from = cred
        .payload
        .get("from")
        .and_then(Value::as_str)
        .or_else(|| {
            cred.payload
                .pointer("/authorization/from")
                .and_then(Value::as_str)
        });
    if let (Some(a), Some(b)) = (source, from) {
        if !a.eq_ignore_ascii_case(b) {
            return Err(AppPayError::InvalidParams(
                "payer differs from source".into(),
            ));
        }
    }
    source
        .or(from)
        .filter(|s| !s.is_empty())
        .map(|s| s.to_ascii_lowercase())
        .ok_or_else(|| AppPayError::InvalidParams("credential missing payer".into()))
}

fn required<'a>(v: &'a Value, key: &str) -> Result<&'a str, AppPayError> {
    v.get(key)
        .and_then(Value::as_str)
        .filter(|s| !s.is_empty())
        .ok_or_else(|| AppPayError::InvalidParams(format!("missing {key}")))
}

fn attempt_key(cred: &Credential, offered: &Value) -> Result<String, AppPayError> {
    match cred.challenge.intent {
        IntentName::Charge => Ok("charge:pay".into()),
        IntentName::Upto => Ok("upto:pay".into()),
        IntentName::Subscription => {
            if let Some(change) = offered.get("changeFrom") {
                let request = cred.challenge.request.decode_value()?;
                Ok(format!(
                    "subscription:change:{}:{}",
                    required(change, "fromSubId")?.to_ascii_lowercase(),
                    required(&request, "salt")?.to_ascii_lowercase()
                ))
            } else {
                Ok("subscription:create".into())
            }
        }
        IntentName::Session => match required(&cred.payload, "action")? {
            "open" => Ok("session:open".into()),
            "topup" if cred.payload["type"] == "hash" => {
                // Direct topUp has no authorization nonce. The confirmed
                // transaction, not optional Buyer metadata, identifies it.
                let hash = required(&cred.payload, "hash")?;
                let bytes = hash.strip_prefix("0x").ok_or_else(|| {
                    AppPayError::InvalidParams("invalid topup transaction hash".into())
                })?;
                if bytes.len() != 64
                    || !bytes.bytes().all(|b| b.is_ascii_hexdigit())
                    || bytes.bytes().all(|b| b == b'0')
                {
                    return Err(AppPayError::InvalidParams(
                        "invalid topup transaction hash".into(),
                    ));
                }
                Ok(format!("session:topup:hash:{}", hash.to_ascii_lowercase()))
            }
            "topup" => Ok(format!(
                "session:topup:{}",
                required(&cred.payload, "topUpSalt")?.to_ascii_lowercase()
            )),
            _ => Err(AppPayError::InvalidParams(
                "use the voucher/close APIs for this action".into(),
            )),
        },
        _ => Err(AppPayError::UnsupportedIntent),
    }
}

impl<F: FacilitatorClient> Seller<F> {
    /// Missing storage is never treated as permission to accept Buyer-supplied terms.
    pub(super) async fn issued_request(&self, cred: &Credential) -> Result<Value, AppPayError> {
        self.validate_configuration()?;
        if cred.challenge.protocol != "app/1" {
            return Err(AppPayError::UnsupportedProtocol);
        }
        if cred.challenge.realm != self.realm || cred.challenge.method.as_str() != "evm" {
            return Err(AppPayError::InvalidParams(
                "credential belongs to another seller or method".into(),
            ));
        }
        // Malformed expiry must fail even on read-only recovery or close.
        chrono::DateTime::parse_from_rfc3339(&cred.challenge.expires)
            .map_err(|_| AppPayError::InvalidParams("invalid challenge expiry".into()))?;
        let rec = self
            .store
            .get(&offer_id_of(cred)?)
            .await
            .map_err(map_store_err)?
            .ok_or(AppPayError::OfferNotFound)?;
        if rec.intent != cred.challenge.intent {
            return Err(AppPayError::UnsupportedIntent);
        }
        let snapshot = rec
            .challenges
            .get(&quote_key(&cred.challenge)?)
            .ok_or_else(|| {
                AppPayError::InvalidParams("unknown issued challenge; obtain a Seller quote".into())
            })?;
        if let Some(key) = &self.secret_key {
            if !std::iter::once(key)
                .chain(self.previous_secret_keys.iter())
                .any(|key| verify_challenge_id(key, snapshot))
            {
                return Err(AppPayError::SignatureInvalid);
            }
        }
        let offered = snapshot.request.decode_value()?;
        let echoed = cred.challenge.request.decode_value()?;
        self.check_terms_match(cred, Some(&offered))?;
        // A create quote cannot acquire Buyer-injected lifecycle instructions.
        if echoed.get("changeFrom") != offered.get("changeFrom") {
            return Err(AppPayError::InvalidParams(
                "changeFrom differs from issued quote".into(),
            ));
        }
        if offered
            .pointer("/methodDetails/chainId")
            .and_then(Value::as_u64)
            != Some(self.chain_id)
            || !offered
                .get("recipient")
                .and_then(Value::as_str)
                .is_some_and(|s| s.eq_ignore_ascii_case(&self.recipient))
        {
            return Err(AppPayError::InvalidParams(
                "quote chain or recipient differs from seller configuration".into(),
            ));
        }
        Ok(offered)
    }

    pub(super) async fn handle_operation<M, Fut>(
        &self,
        cred: Credential,
        binding: Option<&ResourceBinding>,
        measure: M,
    ) -> Result<HandleOutcome, AppPayError>
    where
        M: FnOnce() -> Fut,
        Fut: std::future::Future<Output = Option<String>>,
    {
        let offered = self.issued_request(&cred).await?;
        let offer_id = offer_id_of(&cred)?;
        let record = self
            .store
            .get(&offer_id)
            .await
            .map_err(map_store_err)?
            .ok_or(AppPayError::OfferNotFound)?;
        let normalized = binding
            .map(|b| bind_resource(&b.method, &b.url, b.scope.as_deref()))
            .transpose()?;
        let binding = normalized.as_ref();
        match (
            record.resource_bindings.get(&quote_key(&cred.challenge)?),
            binding,
        ) {
            (None, None) => {}
            (Some(issued), Some(current)) => {
                let lifecycle = matches!(
                    cred.challenge.intent,
                    IntentName::Session | IntentName::Subscription
                );
                let same_scope = lifecycle
                    && issued.scope.as_deref().filter(|s| !s.is_empty())
                        == current.scope.as_deref()
                    && issued.scope.as_deref().is_some_and(|s| !s.is_empty());
                let same_origin = url::Url::parse(&issued.url)
                    .ok()
                    .zip(url::Url::parse(&current.url).ok())
                    .is_some_and(|(a, b)| a.origin() == b.origin());
                if !(same_scope && same_origin)
                    && (issued.method != current.method || issued.url != current.url)
                {
                    return Err(AppPayError::InvalidParams(
                        "credential belongs to another HTTP resource".into(),
                    ));
                }
            }
            _ => {
                return Err(AppPayError::InvalidParams(
                    "HTTP binding required; obtain a bound quote".into(),
                ))
            }
        }
        let key = attempt_key(&cred, &offered)?;
        payer(&cred)?;
        // Validate outbound Hash normalization before reserving a mutation.
        // A local parameter error must not leave an "unknown submission" journal.
        methods::settle_body(&cred, &SettleExtra::default())?;
        if cred.challenge.intent == IntentName::Session {
            let n = if key == "session:open" {
                offered["amount"].as_str()
            } else {
                cred.payload["additionalDeposit"].as_str()
            };
            if n.and_then(|s| s.parse::<u128>().ok())
                .filter(|n| *n > 0)
                .is_none()
            {
                return Err(AppPayError::InvalidParams(
                    "deposit must be positive uint128".into(),
                ));
            }
        }
        let digest = fingerprint(&cred)?;
        let method = self.dispatch(&cred).ok_or(AppPayError::UnsupportedIntent)?;
        if matches!(
            cred.challenge.intent,
            IntentName::Session | IntentName::Subscription
        ) {
            // Resolve an earlier accepted OPEN/CREATE before considering a new
            // operation. An upstream success must be operation-bound in recovery.
            if let Err(error) = self.reconcile_offer(&offer_id).await {
                log::warn!(
                    "offer {offer_id}: preceding operation reconciliation incomplete: {error}"
                );
            }
        }
        let rec = self
            .store
            .get(&offer_id)
            .await
            .map_err(map_store_err)?
            .ok_or(AppPayError::OfferNotFound)?;
        if let Some(prior) = rec.attempts.get(&key) {
            if prior.credential_digest != digest {
                return Err(AppPayError::InvalidParams(
                    "credential differs from the original operation".into(),
                ));
            }
            let mut receipt = prior.receipt.clone().ok_or_else(|| AppPayError::InternalError(
                "operation is submitting or outcome unknown; reconcile before retrying, do not resubmit".into()))?;
            self.recover_receipt(&cred, &mut receipt).await?;
            self.persist_attempt(&offer_id, &key, &receipt, &offered)
                .await?;
            if cred.challenge.intent == IntentName::Subscription {
                let _ = self.refresh_subscription(&offer_id).await;
            }
            return Ok(HandleOutcome::Settled {
                management: method.respond(&cred, &receipt).await,
                receipt: Box::new(receipt),
            });
        }
        self.gate(&cred)?;
        let ctx = MethodCtx {
            facilitator: &*self.facilitator,
            signer: self.signer.as_deref(),
            store: &*self.store,
        };
        if let Some(h) = &self.hooks {
            if let HookOutcome::Abort { reason } = h.before_verify(&cred).await {
                return Ok(HandleOutcome::Rejected { reason });
            }
        }
        let vr = method.verify(&ctx, &cred).await?;
        if !vr.valid {
            return Ok(HandleOutcome::Rejected {
                reason: vr
                    .error_message
                    .or(vr.error_reason)
                    .unwrap_or_else(|| "verification failed".into()),
            });
        }
        if let Some(h) = &self.hooks {
            if let HookOutcome::Abort { reason } = h.before_settle(&cred, Some(&offered)).await {
                return Ok(HandleOutcome::Rejected { reason });
            }
        }
        // Atomic reservation precedes service delivery and any fund-moving I/O.
        // Other Seller instances sharing this store cannot submit the same mutation.
        let entry = PaymentAttempt {
            credential_digest: digest,
            credential: cred.clone(),
            receipt: None,
            applied: false,
        };
        let claim_key = key.clone();
        let request = offered.clone();
        self.store
            .update(
                &offer_id,
                Box::new(move |cur| {
                    let mut rec =
                        cur.ok_or_else(|| StoreError::Backend("offer disappeared".into()))?;
                    if rec.attempts.contains_key(&claim_key) {
                        return Err(StoreError::Duplicate);
                    }
                    if rec.attempts.values().any(|a| {
                        a.receipt.as_ref().map_or(true, |r| {
                            matches!(r.status, ReceiptStatus::Pending | ReceiptStatus::Timeout)
                        })
                    }) {
                        return Err(StoreError::Backend(
                            "previous operation needs read-only reconciliation".into(),
                        ));
                    }
                    let is_change = rec.intent == IntentName::Subscription
                        && request.get("changeFrom").is_some();
                    if matches!(
                        rec.intent,
                        IntentName::Charge | IntentName::Upto | IntentName::Subscription
                    ) && !is_change
                        && (rec.status == OfferStatus::Success || !rec.attempts.is_empty())
                    {
                        return Err(StoreError::Duplicate);
                    }
                    if rec.intent == IntentName::Session && claim_key != "session:open" {
                        let state: ChannelState = rec.detail_as()?;
                        if state.lifecycle != "OPEN"
                            || state.channel_id
                                != entry.credential.payload["channelId"].as_str().unwrap_or("")
                            || !state.payer.eq_ignore_ascii_case(
                                &payer(&entry.credential)
                                    .map_err(|e| StoreError::Backend(e.to_string()))?,
                            )
                        {
                            return Err(StoreError::Backend(
                                "topup does not match an open channel".into(),
                            ));
                        }
                        let deposit = state
                            .deposit
                            .parse::<u128>()
                            .map_err(|e| StoreError::Backend(e.to_string()))?;
                        let additional = entry.credential.payload["additionalDeposit"]
                            .as_str()
                            .and_then(|s| s.parse::<u128>().ok())
                            .ok_or_else(|| StoreError::Backend("invalid topup amount".into()))?;
                        if deposit.checked_add(additional).is_none() {
                            return Err(StoreError::Backend("deposit overflow".into()));
                        }
                    }
                    if rec.intent == IntentName::Session
                        && claim_key == "session:open"
                        && !rec.detail.is_null()
                    {
                        return Err(StoreError::Duplicate);
                    }
                    rec.current_attempt = Some(claim_key.clone());
                    rec.attempts.insert(claim_key, entry);
                    Ok(rec)
                }),
            )
            .await
            .map_err(map_store_err)?;
        let actual_amount = measure().await;
        // Errors leave the reservation in place: transport failure does not prove no transaction.
        let mut receipt = method
            .settle(
                &ctx,
                &cred,
                SettleExtra {
                    actual_amount,
                    sync_settle: false,
                },
            )
            .await?;
        validate_receipt(&cred, &receipt)?;
        self.persist_attempt(&offer_id, &key, &receipt, &offered)
            .await?;
        if cred.challenge.intent == IntentName::Subscription {
            let _ = self.refresh_subscription(&offer_id).await;
        }
        if self.poll_pending {
            self.recover_receipt(&cred, &mut receipt).await?;
        }
        self.persist_attempt(&offer_id, &key, &receipt, &offered)
            .await?;
        if cred.challenge.intent == IntentName::Subscription {
            let _ = self.refresh_subscription(&offer_id).await;
        }
        self.run_settle_hooks(&cred, &receipt).await;
        Ok(HandleOutcome::Settled {
            management: method.respond(&cred, &receipt).await,
            receipt: Box::new(receipt),
        })
    }

    pub(super) async fn persist_attempt(
        &self,
        offer_id: &str,
        key: &str,
        receipt: &Receipt,
        offered: &Value,
    ) -> Result<(), AppPayError> {
        let key = key.to_string();
        let receipt = receipt.clone();
        let offered = offered.clone();
        // Persist authoritative acceptance before applying local projection. If
        // projection fails, a retry can repair it without a second submission.
        let saved_key = key.clone();
        let saved_receipt = receipt.clone();
        self.store
            .update(
                offer_id,
                Box::new(move |cur| {
                    let mut rec =
                        cur.ok_or_else(|| StoreError::Backend("offer disappeared".into()))?;
                    let attempt = rec
                        .attempts
                        .get_mut(&saved_key)
                        .ok_or(StoreError::Duplicate)?;
                    if !attempt.receipt.as_ref().is_some_and(|r| {
                        matches!(r.status, ReceiptStatus::Success | ReceiptStatus::Failed)
                    }) {
                        attempt.receipt = Some(saved_receipt);
                    }
                    Ok(rec)
                }),
            )
            .await
            .map_err(map_store_err)?;
        self.store
            .update(
                offer_id,
                Box::new(move |cur| {
                    let mut rec =
                        cur.ok_or_else(|| StoreError::Backend("offer disappeared".into()))?;
                    let attempt = rec
                        .attempts
                        .get_mut(&key)
                        .ok_or_else(|| StoreError::Backend("attempt missing".into()))?;
                    let receipt = attempt.receipt.clone().ok_or(StoreError::Duplicate)?;
                    let apply = receipt.status == ReceiptStatus::Success && !attempt.applied;
                    let cred = attempt.credential.clone();
                    if apply {
                        apply_success(&mut rec, &cred, &receipt, &offered)?;
                        rec.attempts
                            .get_mut(&key)
                            .ok_or(StoreError::Duplicate)?
                            .applied = true;
                    }
                    if rec.current_attempt.as_deref() == Some(key.as_str()) {
                        rec.status = match receipt.status {
                            ReceiptStatus::Success => OfferStatus::Success,
                            ReceiptStatus::Pending => OfferStatus::Pending,
                            ReceiptStatus::Timeout => OfferStatus::Timeout,
                            ReceiptStatus::Failed => OfferStatus::Failed,
                        };
                        if let Some(amount) = receipt.settled_amount {
                            rec.settled_amount = amount;
                        }
                    }
                    Ok(rec)
                }),
            )
            .await
            .map_err(map_store_err)?;
        Ok(())
    }

    /// Never mistake the offer's earlier successful CREATE/OPEN for a later mutation.
    /// Only a matching transaction reference is sufficient for generic status recovery.
    pub(super) async fn recover_receipt(
        &self,
        cred: &Credential,
        receipt: &mut Receipt,
    ) -> Result<(), AppPayError> {
        if !matches!(
            receipt.status,
            ReceiptStatus::Pending | ReceiptStatus::Timeout
        ) {
            return Ok(());
        }
        let reference = receipt.reference.clone().filter(|s| !s.is_empty());
        let subscription = if cred.challenge.intent == IntentName::Subscription {
            super::subscription_identity::SubscriptionIdentity::from_request(
                &cred.challenge.request.decode_value()?,
                &payer(cred)?,
            )
        } else {
            None
        };
        let one_shot = matches!(cred.challenge.intent, IntentName::Charge | IntentName::Upto);
        if reference.is_none() && !one_shot && subscription.is_none() {
            return Ok(());
        }
        let offer_id = offer_id_of(cred)?;
        let view = if self.poll_pending {
            self.poll_until_settled(&offer_id).await
        } else {
            self.facilitator.offer(&offer_id).await.map_err(Into::into)
        };
        let Ok(view) = view else {
            return Ok(());
        };
        if view.offer_id != offer_id || view.intent != cred.challenge.intent {
            return Err(AppPayError::InvalidParams(
                "status response belongs to another operation".into(),
            ));
        }
        let expected_payer = payer(cred)?;
        if view
            .extra
            .get("payer")
            .and_then(Value::as_str)
            .is_some_and(|p| !p.eq_ignore_ascii_case(&expected_payer))
            || view
                .extra
                .get("chainId")
                .and_then(Value::as_u64)
                .is_some_and(|id| id != self.chain_id)
        {
            return Err(AppPayError::InvalidParams(
                "status identity mismatch".into(),
            ));
        }
        let mut status = receipt_status_from_str(&view.status);
        let observed_reference = view.extra.get("reference").and_then(Value::as_str);
        if reference.is_none() && !one_shot {
            // The subId is the EIP-712 digest of THIS stored credential, including
            // its change reference, salt and permit hash. Matching only plan/price
            // or an earlier success on this shared offer is not sufficient.
            let valid_reference = observed_reference
                .and_then(|s| s.strip_prefix("0x"))
                .is_some_and(|s| {
                    s.len() == 64
                        && s.bytes().all(|b| b.is_ascii_hexdigit())
                        && s.bytes().any(|b| b != b'0')
                });
            if status != Some(ReceiptStatus::Success)
                || !valid_reference
                || !subscription
                    .as_ref()
                    .is_some_and(|identity| identity.matches_offer(&view.extra))
            {
                return Ok(());
            }
            if let Some(from) = subscription
                .as_ref()
                .and_then(|identity| identity.scheduled_from.as_ref())
            {
                let current = view
                    .extra
                    .get("subscription")
                    .and_then(|s| s["subId"].as_str());
                if current.is_some_and(|id| id.eq_ignore_ascii_case(from)) {
                    // A pendingChange pointer must not borrow the predecessor's
                    // CREATE/upgrade transaction. Require its confirmed receipt
                    // identity and a distinct authoritative change transaction.
                    let record = self.store.get(&offer_id).await.map_err(map_store_err)?;
                    let predecessor = record.as_ref().and_then(|record| {
                        record.attempts.values().find_map(|attempt| {
                            let previous = attempt.receipt.as_ref()?;
                            if previous.status != ReceiptStatus::Success {
                                return None;
                            }
                            let request =
                                attempt.credential.challenge.request.decode_value().ok()?;
                            let identity =
                                super::subscription_identity::SubscriptionIdentity::from_request(
                                    &request,
                                    &expected_payer,
                                )?;
                            (identity.sub_id.eq_ignore_ascii_case(from))
                                .then_some(previous.reference.as_deref())
                                .flatten()
                                .filter(|hash| !hash.is_empty())
                        })
                    });
                    if predecessor.is_none()
                        || predecessor
                            .zip(observed_reference)
                            .is_some_and(|(old, observed)| old.eq_ignore_ascii_case(observed))
                    {
                        return Ok(());
                    }
                }
            }
        }
        if let Some(reference) = reference.as_deref() {
            if !observed_reference.is_some_and(|value| value.eq_ignore_ascii_case(reference)) {
                let history = match self.facilitator.offer_transactions(&offer_id, None).await {
                    Ok(history) => history,
                    Err(_) => return Ok(()),
                };
                if history.offer_id != offer_id {
                    return Err(AppPayError::InvalidParams(
                        "transaction history belongs to another offer".into(),
                    ));
                }
                status = history
                    .transactions
                    .iter()
                    .find(|tx| {
                        tx["reference"]
                            .as_str()
                            .is_some_and(|v| v.eq_ignore_ascii_case(reference))
                    })
                    .and_then(|tx| tx["status"].as_str())
                    .and_then(receipt_status_from_str);
            }
        }
        if let Some(status) = status {
            receipt.status = status;
            receipt.success = status == ReceiptStatus::Success;
            if status == ReceiptStatus::Success {
                receipt.intent = Some(cred.challenge.intent);
                receipt.offer_id = Some(offer_id);
                receipt.payer = Some(expected_payer);
                if reference.is_none() {
                    receipt.reference = observed_reference.map(str::to_owned);
                }
                // Offer totals are not an operation amount for Session or
                // subscriptions. Never substitute deposit/usage aggregates.
                if one_shot && receipt.settled_amount.is_none() {
                    receipt.settled_amount = view.settled_amount;
                }
            }
        }
        Ok(())
    }

    pub(super) async fn subscription_rows(&self, buyer: &str) -> Result<Vec<Value>, AppPayError> {
        let mut rows = Vec::new();
        for page in 0..20 {
            let value = self
                .facilitator
                .subscription_list(buyer, page * 100)
                .await?;
            let batch = value["subscriptions"]
                .as_array()
                .ok_or_else(|| AppPayError::InvalidParams("invalid subscription list".into()))?;
            rows.extend(batch.iter().cloned());
            if batch.len() < 100 {
                return Ok(rows);
            }
        }
        Err(AppPayError::InternalError(
            "subscription list exceeds pagination limit".into(),
        ))
    }

    /// Recovery only: never signs, measures usage, or re-submits /settle.
    pub async fn reconcile_offer(&self, offer_id: &str) -> Result<(), AppPayError> {
        let record = self
            .store
            .get(offer_id)
            .await
            .map_err(map_store_err)?
            .ok_or(AppPayError::OfferNotFound)?;
        if record.intent == IntentName::Refund && record.management.is_some() {
            self.reconcile_refund(offer_id).await?;
            return Ok(());
        }
        for (key, attempt) in &record.attempts {
            let Some(mut receipt) = attempt.receipt.clone() else {
                continue;
            };
            // Completed projections no longer need an old quote verification
            // key. Pending/unknown work still requires its original binding.
            if receipt.status == ReceiptStatus::Failed
                || (receipt.status == ReceiptStatus::Success && attempt.applied)
            {
                continue;
            }
            if key == "session:close" {
                self.recover_receipt(&attempt.credential, &mut receipt)
                    .await?;
                let cumulative = required(&attempt.credential.payload, "cumulativeAmount")?;
                self.persist_close(offer_id, &receipt, cumulative).await?;
                continue;
            }
            self.recover_receipt(&attempt.credential, &mut receipt)
                .await?;
            let offered = self.issued_request(&attempt.credential).await?;
            self.persist_attempt(offer_id, key, &receipt, &offered)
                .await?;
        }
        if record.intent == IntentName::Subscription {
            self.refresh_subscription(offer_id).await?;
        }
        Ok(())
    }

    pub(super) async fn refresh_subscription(&self, offer_id: &str) -> Result<(), AppPayError> {
        let record = self
            .store
            .get(offer_id)
            .await
            .map_err(map_store_err)?
            .ok_or(AppPayError::OfferNotFound)?;
        if record.detail.is_null() {
            return Ok(());
        }
        let known: SubState = record.detail_as().map_err(map_store_err)?;
        let rows = self.subscription_rows(&known.payer).await?;
        let listed_successor = rows
            .iter()
            .find(|row| row["subId"] == known.sub_id)
            .and_then(|row| row["changedToSubId"].as_str())
            .map(str::to_owned);
        let signed_successor = known
            .pending_change
            .as_ref()
            .filter(|request| {
                request
                    .pointer("/changeFrom/fromSubId")
                    .and_then(Value::as_str)
                    .is_some_and(|id| id.eq_ignore_ascii_case(&known.sub_id))
            })
            .and_then(|request| {
                super::subscription_identity::SubscriptionIdentity::from_request(
                    request,
                    &known.payer,
                )
            })
            .map(|identity| identity.sub_id)
            .filter(|id| {
                rows.iter().any(|row| {
                    row["subId"]
                        .as_str()
                        .is_some_and(|sub| sub.eq_ignore_ascii_case(id))
                        && row["isActive"] == true
                })
            });
        let successor = signed_successor.or(listed_successor);
        let next_plan = known
            .pending_change
            .as_ref()
            .and_then(|p| p.pointer("/plan/id"))
            .and_then(Value::as_str);
        let row = rows
            .iter()
            .find(|row| {
                row["offerId"] == offer_id
                    && row["chainIndex"].as_u64() == Some(self.chain_id)
                    && row["payer"]
                        .as_str()
                        .is_some_and(|s| s.eq_ignore_ascii_case(&known.payer))
                    && row["planId"].as_str().is_some_and(|p| {
                        (same_plan(p, &known.plan_id)
                            && (known.sub_id.is_empty() || row["subId"] == known.sub_id)
                            && (!known.sub_id.is_empty() || row["isActive"] == true)
                            && successor.is_none())
                            || (next_plan.is_some_and(|n| same_plan(p, n))
                                && row["isActive"] == true
                                && known.pending_change.as_ref().is_some_and(|pending| {
                                    subscription_matches(row, offer_id, pending, self.chain_id)
                                })
                                && successor.as_deref().is_some_and(|s| row["subId"] == s))
                    })
            })
            .cloned()
            .ok_or(AppPayError::OfferNotFound)?;
        let plan = known.plan_id.clone();
        let previous_sub = known.sub_id.clone();
        let activate_pending = successor.as_deref().is_some_and(|id| row["subId"] == id)
            && next_plan
                .is_some_and(|plan| row["planId"].as_str().is_some_and(|p| same_plan(p, plan)));
        self.store
            .update(
                offer_id,
                Box::new(move |cur| {
                    let mut rec =
                        cur.ok_or_else(|| StoreError::Backend("offer disappeared".into()))?;
                    let mut state: SubState = rec.detail_as()?;
                    // Do not apply a stale query that raced a later plan change.
                    if state.plan_id != plan || state.sub_id != previous_sub {
                        return Ok(rec);
                    }
                    let switched = row["subId"] != state.sub_id;
                    if let Some(pending) = state.pending_change.clone() {
                        if activate_pending && row["isActive"] == true {
                            state = sub_state_from_offer(&pending, 0);
                            state.payer = known.payer.clone();
                        }
                    }
                    let paid = row["lastChargedPeriod"]
                        .as_u64()
                        .ok_or_else(|| StoreError::Backend("missing paid progress".into()))?;
                    if !switched && paid < state.periods_charged {
                        return Ok(rec);
                    }
                    if paid > state.max_periods {
                        return Err(StoreError::Backend(
                            "paid progress exceeds maxPeriods".into(),
                        ));
                    }
                    state.sub_id = row["subId"]
                        .as_str()
                        .ok_or_else(|| StoreError::Backend("missing subId".into()))?
                        .into();
                    state.periods_charged = if switched {
                        paid
                    } else {
                        state.periods_charged.max(paid)
                    };
                    if state
                        .period_charge
                        .as_ref()
                        .is_some_and(|attempt| !switched && paid > attempt.previous_period)
                    {
                        state.period_charge = None;
                    }
                    state.next_charge_at = row["nextChargeableAt"].as_u64().unwrap_or(u64::MAX);
                    state.status = if !switched && state.status == "cancelled" {
                        "cancelled"
                    } else if row["serviceEnded"] == true || paid >= state.max_periods {
                        "completed"
                    } else if state.period_charge.is_some() {
                        "reconciling"
                    } else if row["isActive"] == false {
                        "cancelled"
                    } else if row["isActive"] == true && state.next_charge_at != u64::MAX {
                        "active"
                    } else {
                        "reconciling"
                    }
                    .into();
                    rec.set_detail(&state)?;
                    Ok(rec)
                }),
            )
            .await
            .map_err(map_store_err)?;
        Ok(())
    }

    /// Verify resource entitlement and return a live, merchant-bound subscription row.
    pub async fn authorize_subscription(
        &self,
        proof: &str,
        offer_id: Option<&str>,
        plan_id: Option<&str>,
    ) -> Result<Value, AppPayError> {
        let verified = self.gate_access(proof)?;
        let row = self
            .subscription_rows(&verified.payer)
            .await?
            .into_iter()
            .find(|row| {
                row["subId"]
                    .as_str()
                    .is_some_and(|id| id.eq_ignore_ascii_case(&verified.sub_id))
                    && offer_id.map_or(true, |id| row["offerId"] == id)
            })
            .ok_or(AppPayError::OfferNotFound)?;
        let oid = required(&row, "offerId")?;
        let view = self.facilitator.offer(oid).await?;
        if !authoritative_subscription_matches(
            &view,
            &row,
            &verified,
            self.chain_id,
            &self.recipient,
        ) || view.offer_id != oid
            || view.intent != IntentName::Subscription
            || row["chainIndex"].as_u64() != Some(self.chain_id)
            || row["payer"]
                .as_str()
                .map_or(true, |s| !s.eq_ignore_ascii_case(&verified.payer))
            || view
                .extra
                .get("payer")
                .and_then(Value::as_str)
                .map_or(true, |s| !s.eq_ignore_ascii_case(&verified.payer))
            || view
                .extra
                .get("recipient")
                .and_then(Value::as_str)
                .map_or(true, |s| !s.eq_ignore_ascii_case(&self.recipient))
            || view
                .extra
                .get("token")
                .and_then(Value::as_str)
                .map_or(true, |s| {
                    row["token"]
                        .as_str()
                        .map_or(true, |t| !s.eq_ignore_ascii_case(t))
                })
            || !paid_for_elapsed_period(&row)
            || plan_id.is_some_and(|id| row["planId"].as_str().map_or(true, |p| !same_plan(p, id)))
        {
            return Err(AppPayError::InvalidParams(
                "subscription is inactive, unpaid, or belongs to another plan/merchant".into(),
            ));
        }
        Ok(row)
    }
}

fn paid_for_elapsed_period(row: &Value) -> bool {
    // Cancellation stops renewal, not service already purchased. currentPeriod
    // may be capped at maxPeriods, whereas elapsedPeriods is not capped.
    match (
        row["elapsedPeriods"].as_u64(),
        row["lastChargedPeriod"].as_u64(),
    ) {
        (Some(elapsed), Some(paid)) => elapsed > 0 && paid >= elapsed,
        _ => false,
    }
}

fn authoritative_subscription_matches(
    view: &OfferView,
    row: &Value,
    proof: &VerifiedAccess,
    chain_id: u64,
    recipient: &str,
) -> bool {
    let subscription = view.extra.get("subscription");
    view.intent == IntentName::Subscription
        && view.extra.get("chainId").and_then(Value::as_u64) == Some(chain_id)
        && view
            .extra
            .get("recipient")
            .and_then(Value::as_str)
            .is_some_and(|s| s.eq_ignore_ascii_case(recipient))
        && view
            .extra
            .get("payer")
            .and_then(Value::as_str)
            .is_some_and(|s| s.eq_ignore_ascii_case(&proof.payer))
        && subscription
            .and_then(|s| s["subId"].as_str())
            .is_some_and(|s| s.eq_ignore_ascii_case(&proof.sub_id))
        && subscription
            .and_then(|s| s["planId"].as_str())
            .zip(row["planId"].as_str())
            .is_some_and(|(a, b)| same_plan(a, b))
}

pub(super) fn same_plan(a: &str, b: &str) -> bool {
    fn canonical(s: &str) -> Vec<u8> {
        if let Some(raw) = s.strip_prefix("0x").filter(|s| s.len() == 64) {
            if let Ok(bytes) = hex::decode(raw) {
                return bytes;
            }
        }
        let mut bytes = s.as_bytes().to_vec();
        if bytes.len() <= 32 {
            bytes.resize(32, 0);
        }
        bytes
    }
    canonical(a) == canonical(b)
}

fn subscription_matches(row: &Value, oid: &str, request: &Value, chain_id: u64) -> bool {
    let (initial_periods, initial_amount) = match request.get("initialCharge") {
        None => (0, "0"),
        Some(value) => match (value["periods"].as_u64(), value["amount"].as_str()) {
            (Some(periods), Some(amount)) => (periods, amount),
            _ => return false,
        },
    };
    row["offerId"] == oid
        && row["chainIndex"].as_u64() == Some(chain_id)
        && row["planId"].as_str().is_some_and(|s| {
            request
                .pointer("/plan/id")
                .and_then(Value::as_str)
                .is_some_and(|p| same_plan(s, p))
        })
        && row["token"].as_str().is_some_and(|s| {
            request["currency"]
                .as_str()
                .is_some_and(|p| s.eq_ignore_ascii_case(p))
        })
        && row["amountPerPeriod"].as_str().is_some_and(|amount| {
            request
                .get("amountPerPeriod")
                .or_else(|| request.get("amount"))
                .and_then(Value::as_str)
                == Some(amount)
        })
        && row["maxPeriods"] == request["maxPeriods"]
        && row["planTier"] == request["plan"]["tier"]
        && row["periodSec"] == request["periodSec"]
        && row["periodMode"].as_u64()
            == Some(if request["periodMode"] == "calendar_month" {
                1
            } else {
                0
            })
        && row["initialChargePeriods"].as_u64() == Some(initial_periods)
        && row["initialChargeAmount"].as_str() == Some(initial_amount)
}

pub(super) fn validate_receipt(cred: &Credential, receipt: &Receipt) -> Result<(), AppPayError> {
    if receipt.status == ReceiptStatus::Success
        && (!receipt.success
            || receipt.offer_id.is_none()
            || receipt.intent.is_none()
            || receipt.payer.is_none())
    {
        return Err(AppPayError::InvalidParams(
            "successful receipt is missing settlement identity".into(),
        ));
    }
    if receipt.protocol != "app/1"
        || receipt.method.as_str() != "evm"
        || receipt.intent.is_some_and(|i| i != cred.challenge.intent)
        || receipt
            .offer_id
            .as_deref()
            .is_some_and(|s| Some(s) != offer_id_of(cred).ok().as_deref())
        || receipt
            .payer
            .as_deref()
            .is_some_and(|s| payer(cred).map_or(true, |p| !p.eq_ignore_ascii_case(s)))
    {
        return Err(AppPayError::InvalidParams(
            "receipt binding mismatch".into(),
        ));
    }
    Ok(())
}

fn apply_success(
    rec: &mut OfferRecord,
    cred: &Credential,
    receipt: &Receipt,
    offered: &Value,
) -> Result<(), StoreError> {
    if cred.challenge.intent == IntentName::Subscription {
        let mut state: SubState = if rec.detail.is_null() {
            sub_state_from_offer(offered, 0)
        } else {
            rec.detail_as()?
        };
        if let Some(change) = offered.get("changeFrom") {
            if change["effectiveAt"] == "period_end" {
                // Preserve the submitted terms so the exact successor identity
                // remains recoverable even if authority drops the predecessor row.
                state.pending_change = Some(
                    cred.challenge
                        .request
                        .decode_value()
                        .map_err(|e| StoreError::Backend(e.to_string()))?,
                );
            } else {
                state = sub_state_from_offer(offered, 0);
                state.sub_id = String::new();
            }
        }
        state.payer = payer(cred).map_err(|e| StoreError::Backend(e.to_string()))?;
        if offered.pointer("/changeFrom/effectiveAt") != Some(&Value::String("period_end".into())) {
            if let Some(identity) = super::subscription_identity::SubscriptionIdentity::from_request(
                &cred
                    .challenge
                    .request
                    .decode_value()
                    .map_err(|e| StoreError::Backend(e.to_string()))?,
                &state.payer,
            ) {
                state.sub_id = identity.sub_id;
            }
        }
        // A receipt does not prove the paid period or calendar billing boundary.
        // Stay unscheduled until a matching authoritative subscription projection is available.
        rec.set_detail(&state)?;
    }
    if cred.challenge.intent == IntentName::Session {
        match cred.payload["action"].as_str() {
            Some("open") => {
                let payer = payer(cred).map_err(|e| StoreError::Backend(e.to_string()))?;
                let signer = cred.payload["authorizedSigner"]
                    .as_str()
                    .filter(|s| !s.is_empty() && *s != "0x0000000000000000000000000000000000000000")
                    .unwrap_or(&payer)
                    .to_string();
                let channel_id = required(&cred.payload, "channelId")
                    .map_err(|e| StoreError::Backend(e.to_string()))?;
                let deposit =
                    required(offered, "amount").map_err(|e| StoreError::Backend(e.to_string()))?;
                let contract = offered
                    .pointer("/methodDetails/escrowContract")
                    .or_else(|| offered.get("channelContract"))
                    .and_then(Value::as_str)
                    .ok_or_else(|| StoreError::Backend("missing escrow contract".into()))?;
                let state = ChannelState {
                    channel_id: channel_id.into(),
                    payer,
                    voucher_signer: signer,
                    deposit: deposit.into(),
                    channel_contract: contract.into(),
                    chain_id: offered
                        .pointer("/methodDetails/chainId")
                        .and_then(Value::as_u64)
                        .unwrap_or(0),
                    cumulative: "0".into(),
                    spent: "0".into(),
                    settled_on_chain: "0".into(),
                    lifecycle: "OPEN".into(),
                    ..Default::default()
                };
                rec.set_detail(&state)?;
            }
            Some("topup") => {
                let mut state: ChannelState = rec.detail_as()?;
                let additional = cred.payload["additionalDeposit"]
                    .as_str()
                    .and_then(|s| s.parse::<u128>().ok())
                    .filter(|n| *n > 0)
                    .ok_or_else(|| StoreError::Backend("invalid additionalDeposit".into()))?;
                let previous = state
                    .deposit
                    .parse::<u128>()
                    .map_err(|e| StoreError::Backend(e.to_string()))?;
                state.deposit = previous
                    .checked_add(additional)
                    .ok_or_else(|| StoreError::Backend("deposit overflow".into()))?
                    .to_string();
                rec.set_detail(&state)?;
            }
            Some("voucher") => {
                let mut state: ChannelState = rec.detail_as()?;
                let cumulative = session::amount(
                    required(&cred.payload, "cumulativeAmount")
                        .map_err(|e| StoreError::Backend(e.to_string()))?,
                )
                .map_err(|e| StoreError::Backend(e.to_string()))?;
                let settled = session::amount(&state.settled_on_chain)
                    .map_err(|e| StoreError::Backend(e.to_string()))?;
                state.settled_on_chain = settled.max(cumulative).to_string();
                rec.set_detail(&state)?;
            }
            _ => {}
        }
    }
    if receipt.status == ReceiptStatus::Success {
        rec.offered = offered.clone();
    }
    Ok(())
}

#[cfg(test)]
mod policy_tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn cancellation_does_not_revoke_a_paid_period_or_extend_capped_periods() {
        assert!(paid_for_elapsed_period(
            &json!({"isActive":false,"elapsedPeriods":2,"lastChargedPeriod":2})
        ));
        assert!(!paid_for_elapsed_period(
            &json!({"isActive":true,"elapsedPeriods":3,"currentPeriod":2,"lastChargedPeriod":2})
        ));
        assert!(!paid_for_elapsed_period(
            &json!({"elapsedPeriods":0,"lastChargedPeriod":1})
        ));
        assert!(!paid_for_elapsed_period(
            &json!({"currentPeriod":1,"lastChargedPeriod":1})
        ));
    }

    #[test]
    fn optional_initial_charge_uses_zero_defaults_but_malformed_terms_do_not() {
        let request = json!({"plan":{"id":"plan","tier":1},"currency":"token",
            "amountPerPeriod":"5000","maxPeriods":12,"periodSec":0,"periodMode":"calendar_month"});
        let row = json!({"offerId":"offer","chainIndex":196,"planId":"plan","planTier":1,
            "token":"token","amountPerPeriod":"5000","maxPeriods":12,"periodSec":0,"periodMode":1,
            "initialChargePeriods":0,"initialChargeAmount":"0"});
        assert!(subscription_matches(&row, "offer", &request, 196));
        let mut amount_only = request.clone();
        amount_only
            .as_object_mut()
            .unwrap()
            .remove("amountPerPeriod");
        amount_only["amount"] = json!("5000");
        assert!(subscription_matches(&row, "offer", &amount_only, 196));
        let mut malformed = request;
        malformed["initialCharge"] = json!({"periods":"bad","amount":"0"});
        assert!(!subscription_matches(&row, "offer", &malformed, 196));
    }

    #[test]
    fn paid_cancelled_access_still_requires_the_same_authoritative_subscription() {
        let proof = VerifiedAccess {
            payer: "payer".into(),
            sub_id: "sub".into(),
        };
        let row =
            json!({"planId":"plan","isActive":false,"elapsedPeriods":1,"lastChargedPeriod":1});
        let mut view: OfferView = serde_json::from_value(json!({"offerId":"offer","intent":"subscription","status":"success",
            "payer":"payer","recipient":"merchant","chainId":196,"subscription":{"subId":"sub","planId":"plan"}})).unwrap();
        assert!(paid_for_elapsed_period(&row));
        assert!(authoritative_subscription_matches(
            &view, &row, &proof, 196, "merchant"
        ));
        view.extra.insert(
            "subscription".into(),
            json!({"subId":"different","planId":"plan"}),
        );
        assert!(!authoritative_subscription_matches(
            &view, &row, &proof, 196, "merchant"
        ));
    }
}
