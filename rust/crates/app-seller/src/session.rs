//! Established-channel guards, Voucher verification, and idempotent close.
use super::*;
use app_store::PaymentAttempt;

pub(super) fn amount(s: &str) -> Result<u128, AppPayError> {
    s.parse()
        .map_err(|_| AppPayError::InvalidParams("amount must be a uint128 decimal".into()))
}

/// Management deadlines are Solidity uint256 values, not host timestamps.
pub(super) fn validate_deadline(value: &str) -> Result<(), AppPayError> {
    const MAX: &str =
        "115792089237316195423570985008687907853269984665640564039457584007913129639935";
    if value.is_empty() || !value.bytes().all(|b| b.is_ascii_digit()) {
        return Err(AppPayError::InvalidParams(
            "deadline must be a uint256 decimal".into(),
        ));
    }
    let normalized = value.trim_start_matches('0');
    let now = chrono::Utc::now().timestamp().max(0).to_string();
    if normalized.len() > MAX.len()
        || (normalized.len() == MAX.len() && normalized > MAX)
        || normalized.len() < now.len()
        || (normalized.len() == now.len() && normalized <= now.as_str())
    {
        return Err(AppPayError::InvalidParams(
            "deadline must be a future uint256 value".into(),
        ));
    }
    Ok(())
}

#[cfg(feature = "signer")]
pub(super) fn verify_voucher(
    state: &ChannelState,
    cumulative: &str,
    signature: &str,
) -> Result<(), AppPayError> {
    use alloy::primitives::{Address, Signature};
    let td: alloy::dyn_abi::TypedData = serde_json::from_value(serde_json::json!({
        "domain": {"name":"EVM Payment Channel", "version":"1", "chainId":state.chain_id,
            "verifyingContract":state.channel_contract},
        "types": {
            "EIP712Domain": [{"name":"name","type":"string"},{"name":"version","type":"string"},
                {"name":"chainId","type":"uint256"},{"name":"verifyingContract","type":"address"}],
            "Voucher":[{"name":"channelId","type":"bytes32"},{"name":"cumulativeAmount","type":"uint128"}]},
        "primaryType":"Voucher", "message":{"channelId":state.channel_id,"cumulativeAmount":cumulative}
    })).map_err(|_| AppPayError::SignatureInvalid)?;
    let hash = td
        .eip712_signing_hash()
        .map_err(|_| AppPayError::SignatureInvalid)?;
    let sig: Signature = signature
        .parse()
        .map_err(|_| AppPayError::SignatureInvalid)?;
    let expected: Address = state
        .voucher_signer
        .parse()
        .map_err(|_| AppPayError::SignatureInvalid)?;
    if sig
        .recover_address_from_prehash(&hash)
        .map_err(|_| AppPayError::SignatureInvalid)?
        != expected
    {
        return Err(AppPayError::SignatureInvalid);
    }
    Ok(())
}

#[cfg(not(feature = "signer"))]
pub(super) fn verify_voucher(
    _state: &ChannelState,
    _cumulative: &str,
    _signature: &str,
) -> Result<(), AppPayError> {
    Err(AppPayError::InvalidParams(
        "Voucher verification requires the signer feature".into(),
    ))
}

impl<F: FacilitatorClient> Seller<F> {
    /// Operator-controlled retry preparation. Never clears pending/unknown work,
    /// never broadcasts, and retains the known failure in the journal.
    pub async fn prepare_failed_close_retry(&self, offer_id: &str) -> Result<(), AppPayError> {
        self.store
            .update(
                offer_id,
                Box::new(|current| {
                    let mut record =
                        current.ok_or_else(|| StoreError::Backend("channel not found".into()))?;
                    if record.intent != IntentName::Session {
                        return Err(StoreError::Backend("not a session".into()));
                    }
                    let attempt = record
                        .attempts
                        .get("session:close")
                        .ok_or(StoreError::Duplicate)?;
                    if !attempt
                        .receipt
                        .as_ref()
                        .is_some_and(|r| r.status == ReceiptStatus::Failed)
                        || record.attempts.values().any(|a| {
                            a.receipt.as_ref().map_or(true, |r| {
                                matches!(r.status, ReceiptStatus::Pending | ReceiptStatus::Timeout)
                            })
                        })
                    {
                        return Err(StoreError::Backend(
                            "only a known failed close can be retried".into(),
                        ));
                    }
                    let state: ChannelState = record.detail_as()?;
                    if state.lifecycle != "OPEN" {
                        return Err(StoreError::Backend("channel is not open".into()));
                    }
                    let mut index = record.attempts.len();
                    let archived = loop {
                        let key = format!("session:close:failed:{index}");
                        if !record.attempts.contains_key(&key) {
                            break key;
                        }
                        index = index.checked_add(1).ok_or(StoreError::Duplicate)?;
                    };
                    let previous = record
                        .attempts
                        .remove("session:close")
                        .ok_or(StoreError::Duplicate)?;
                    record.attempts.insert(archived, previous);
                    if record.current_attempt.as_deref() == Some("session:close") {
                        record.current_attempt = None;
                    }
                    Ok(record)
                }),
            )
            .await
            .map_err(map_store_err)?;
        Ok(())
    }

    pub(super) async fn settle_voucher_operation(
        &self,
        cred: &Credential,
        contract: &str,
        chain_id: u64,
        nonce: &str,
        deadline: &str,
        sync: bool,
    ) -> Result<Receipt, AppPayError> {
        let offered = self.issued_request(cred).await?;
        if cred.challenge.intent != IntentName::Session || cred.payload["action"] != "voucher" {
            return Err(AppPayError::InvalidParams(
                "expected Session voucher".into(),
            ));
        }
        let oid = offer_id_of(cred)?;
        let channel = cred.payload["channelId"]
            .as_str()
            .ok_or_else(|| AppPayError::InvalidParams("missing channelId".into()))?;
        let cumulative = cred.payload["cumulativeAmount"]
            .as_str()
            .ok_or_else(|| AppPayError::InvalidParams("missing cumulativeAmount".into()))?;
        let value = amount(cumulative)?;
        let key = format!("session:settle:{}:{value}", channel.to_ascii_lowercase());
        let digest = lifecycle::fingerprint(cred)?;
        let record = self
            .store
            .get(&oid)
            .await
            .map_err(map_store_err)?
            .ok_or(AppPayError::OfferNotFound)?;
        if let Some(prior) = record.attempts.get(&key) {
            if prior.credential_digest != digest {
                return Err(AppPayError::InvalidParams(
                    "settlement replay changed the original voucher".into(),
                ));
            }
            let mut receipt = prior.receipt.clone().ok_or_else(|| {
                AppPayError::InternalError(
                    "settlement outcome unknown; read-only reconciliation required".into(),
                )
            })?;
            self.recover_receipt(&prior.credential, &mut receipt)
                .await?;
            self.persist_attempt(&oid, &key, &receipt, &offered).await?;
            return Ok(receipt);
        }
        // A saved voucher authorizes collection after quote expiry; it does not
        // authorize new service, a new deposit, or a new Voucher signature.
        self.check_voucher(cred, "voucher", false).await?;
        let state = self.open_channel_state(&oid).await?;
        if state.chain_id != chain_id || !state.channel_contract.eq_ignore_ascii_case(contract) {
            return Err(AppPayError::InvalidParams(
                "settlement domain mismatch".into(),
            ));
        }
        if value <= amount(&state.settled_on_chain)? {
            return Err(AppPayError::InvalidParams(
                "voucher is already settled".into(),
            ));
        }
        validate_deadline(deadline)?;
        let signer = self
            .signer
            .as_ref()
            .ok_or_else(|| AppPayError::InvalidParams("settlement requires SellerSigner".into()))?;
        if !signer.address().eq_ignore_ascii_case(&self.recipient) {
            return Err(AppPayError::SignatureInvalid);
        }
        let signature = signer
            .sign_typed_data(&app_signer::seller_auth::settle_authorization(
                contract, chain_id, channel, cumulative, nonce, deadline,
            ))
            .await
            .map_err(|e| AppPayError::InternalError(e.to_string()))?;
        let entry = PaymentAttempt {
            credential_digest: digest,
            credential: cred.clone(),
            receipt: None,
            applied: false,
        };
        let claim_key = key.clone();
        self.store
            .update(
                &oid,
                Box::new(move |cur| {
                    let mut rec =
                        cur.ok_or_else(|| StoreError::Backend("channel disappeared".into()))?;
                    let state: ChannelState = rec.detail_as()?;
                    if state.lifecycle != "OPEN"
                        || rec.attempts.contains_key(&claim_key)
                        || rec.attempts.values().any(|a| {
                            a.receipt.as_ref().map_or(true, |r| {
                                matches!(r.status, ReceiptStatus::Pending | ReceiptStatus::Timeout)
                            })
                        })
                    {
                        return Err(StoreError::Duplicate);
                    }
                    let parse = |s: &str| amount(s).map_err(|e| StoreError::Backend(e.to_string()));
                    if value < parse(&state.spent)?
                        || value < parse(&state.cumulative)?
                        || value > parse(&state.deposit)?
                        || value <= parse(&state.settled_on_chain)?
                    {
                        return Err(StoreError::Backend("settlement consumption changed".into()));
                    }
                    rec.current_attempt = Some(claim_key.clone());
                    rec.attempts.insert(claim_key, entry);
                    Ok(rec)
                }),
            )
            .await
            .map_err(map_store_err)?;
        let mut payload = cred.payload.clone();
        payload["payeeSignature"] = Value::String(signature);
        payload["nonce"] = Value::String(nonce.into());
        payload["deadline"] = Value::String(deadline.into());
        let mut receipt = self
            .facilitator
            .settle(&SettleBody {
                challenge: challenge_from_echo(&cred.challenge),
                source: cred.source.clone(),
                payload,
                actual_amount: None,
                sync_settle: Some(sync),
            })
            .await?;
        lifecycle::validate_receipt(cred, &receipt)?;
        self.persist_attempt(&oid, &key, &receipt, &offered).await?;
        if self.poll_pending {
            self.recover_receipt(cred, &mut receipt).await?;
        }
        self.persist_attempt(&oid, &key, &receipt, &offered).await?;
        Ok(receipt)
    }

    pub(super) async fn open_channel_state(
        &self,
        offer_id: &str,
    ) -> Result<ChannelState, AppPayError> {
        let _ = self.reconcile_offer(offer_id).await;
        let record = self
            .store
            .get(offer_id)
            .await
            .map_err(map_store_err)?
            .ok_or(AppPayError::OfferNotFound)?;
        if record.intent != IntentName::Session {
            return Err(AppPayError::UnsupportedIntent);
        }
        let state: ChannelState = record.detail_as().map_err(map_store_err)?;
        if state.lifecycle != "OPEN" {
            return Err(AppPayError::InvalidParams("channel is not open".into()));
        }
        if record.attempts.values().any(|a| {
            a.receipt.as_ref().map_or(true, |r| {
                matches!(r.status, ReceiptStatus::Pending | ReceiptStatus::Timeout)
            })
        }) {
            return Err(AppPayError::InvalidParams(
                "channel mutation pending; reconcile first".into(),
            ));
        }
        Ok(state)
    }

    pub(super) async fn check_voucher(
        &self,
        cred: &Credential,
        action: &str,
        allow_closed_replay: bool,
    ) -> Result<(), AppPayError> {
        if cred.challenge.intent != IntentName::Session || cred.payload["action"] != action {
            return Err(AppPayError::InvalidParams(
                "unexpected Session action".into(),
            ));
        }
        let _ = self.reconcile_offer(&offer_id_of(cred)?).await;
        let record = self
            .store
            .get(&offer_id_of(cred)?)
            .await
            .map_err(map_store_err)?
            .ok_or(AppPayError::OfferNotFound)?;
        let state: ChannelState = record.detail_as().map_err(map_store_err)?;
        if !allow_closed_replay {
            self.open_channel_state(&record.offer_id).await?;
        }
        if !state.payer.eq_ignore_ascii_case(&lifecycle::payer(cred)?)
            || cred.payload["channelId"] != state.channel_id
        {
            return Err(AppPayError::InvalidParams(
                "payer or channel mismatch".into(),
            ));
        }
        let cumulative = cred.payload["cumulativeAmount"]
            .as_str()
            .ok_or_else(|| AppPayError::InvalidParams("missing cumulativeAmount".into()))?;
        let value = amount(cumulative)?;
        if value > amount(&state.deposit)?
            || value < amount(&state.spent)?
            || value < amount(&state.cumulative)?
        {
            return Err(AppPayError::InvalidParams(
                "voucher outside channel balance bounds".into(),
            ));
        }
        let signature = cred.payload[if action == "close" {
            "signature"
        } else {
            "voucherSignature"
        }]
        .as_str()
        .unwrap_or("");
        if action == "close" && signature.is_empty() && value == amount(&state.settled_on_chain)? {
            return Ok(());
        }
        verify_voucher(&state, cumulative, signature)
    }

    #[allow(clippy::too_many_arguments)]
    pub(super) async fn close_operation(
        &self,
        offer_id: &str,
        contract: &str,
        chain_id: u64,
        channel_id: &str,
        cumulative: &str,
        signature: &str,
        nonce: &str,
        deadline: &str,
        sync: bool,
    ) -> Result<Receipt, AppPayError> {
        let _ = self.reconcile_offer(offer_id).await;
        let record = self
            .store
            .get(offer_id)
            .await
            .map_err(map_store_err)?
            .ok_or(AppPayError::OfferNotFound)?;
        let state: ChannelState = record.detail_as().map_err(map_store_err)?;
        if record.intent != IntentName::Session
            || state.channel_id != channel_id
            || state.chain_id != chain_id
            || !state.channel_contract.eq_ignore_ascii_case(contract)
        {
            return Err(AppPayError::InvalidParams(
                "close domain/channel mismatch".into(),
            ));
        }
        let value = amount(cumulative)?;
        if value < amount(&state.spent)?
            || value < amount(&state.cumulative)?
            || value > amount(&state.deposit)?
        {
            return Err(AppPayError::InvalidParams(
                "close outside channel balance bounds".into(),
            ));
        }
        // A stable business identity excludes fresh Seller nonce/deadline; retries
        // return/recover the original attempt instead of signing another close.
        let identity = format!("{channel_id}:{cumulative}:{signature}");
        if let Some(prior) = record.attempts.get("session:close") {
            if prior.credential_digest != identity {
                return Err(AppPayError::InvalidParams(
                    "close replay changed terms".into(),
                ));
            }
            let mut receipt = prior.receipt.clone().ok_or_else(|| {
                AppPayError::InternalError(
                    "close outcome unknown; read-only reconciliation required".into(),
                )
            })?;
            self.recover_receipt(&prior.credential, &mut receipt)
                .await?;
            self.persist_close(offer_id, &receipt, cumulative).await?;
            return Ok(receipt);
        }
        self.open_channel_state(offer_id).await?;
        validate_deadline(deadline)?;
        if signature.is_empty() {
            if value != amount(&state.settled_on_chain)? {
                return Err(AppPayError::SignatureInvalid);
            }
        } else {
            verify_voucher(&state, cumulative, signature)?;
        }
        let signer = self
            .signer
            .as_ref()
            .ok_or_else(|| AppPayError::InvalidParams("close requires SellerSigner".into()))?;
        if !signer.address().eq_ignore_ascii_case(&self.recipient) {
            return Err(AppPayError::SignatureInvalid);
        }
        let open = record
            .attempts
            .get("session:open")
            .ok_or(AppPayError::OfferNotFound)?;
        let mut cred = open.credential.clone();
        cred.payload = serde_json::json!({"action":"close","channelId":channel_id,"cumulativeAmount":cumulative,"signature":signature});
        let receipt_credential = cred.clone();
        // Local signing rejection proves no request was submitted. Do not freeze
        // the channel until signing has succeeded.
        let td = app_signer::seller_auth::close_authorization(
            contract, chain_id, channel_id, cumulative, nonce, deadline,
        );
        let payee_signature = signer
            .sign_typed_data(&td)
            .await
            .map_err(|e| AppPayError::InternalError(e.to_string()))?;
        let expected_channel = state.channel_id.clone();
        let expected_signer = state.voucher_signer.clone();
        let waiver = signature.is_empty();
        let key = identity;
        self.store
            .update(
                offer_id,
                Box::new(move |cur| {
                    let mut rec =
                        cur.ok_or_else(|| StoreError::Backend("channel disappeared".into()))?;
                    let mut state: ChannelState = rec.detail_as()?;
                    if state.lifecycle != "OPEN"
                        || rec.attempts.contains_key("session:close")
                        || state.channel_id != expected_channel
                        || state.voucher_signer != expected_signer
                        || rec.attempts.values().any(|a| {
                            a.receipt.as_ref().map_or(true, |r| {
                                matches!(r.status, ReceiptStatus::Pending | ReceiptStatus::Timeout)
                            })
                        })
                    {
                        return Err(StoreError::Duplicate);
                    }
                    // Recheck consumption in the same atomic update that freezes
                    // metering; a read before signing can race a valid access.
                    let parse = |s: &str| amount(s).map_err(|e| StoreError::Backend(e.to_string()));
                    if value < parse(&state.spent)?
                        || value < parse(&state.cumulative)?
                        || value > parse(&state.deposit)?
                        || (waiver && value != parse(&state.settled_on_chain)?)
                    {
                        return Err(StoreError::Backend(
                            "close consumption changed; obtain the latest voucher".into(),
                        ));
                    }
                    state.lifecycle = "CLOSING".into();
                    rec.set_detail(&state)?;
                    rec.current_attempt = Some("session:close".into());
                    rec.attempts.insert(
                        "session:close".into(),
                        PaymentAttempt {
                            credential_digest: key,
                            credential: cred,
                            receipt: None,
                            applied: false,
                        },
                    );
                    Ok(rec)
                }),
            )
            .await
            .map_err(map_store_err)?;
        let receipt = self
            .facilitator
            .session_close(&SessionCloseBody {
                offer_id: offer_id.into(),
                channel_id: channel_id.into(),
                cumulative_amount: cumulative.into(),
                voucher_signature: signature.into(),
                payee_signature,
                nonce: nonce.into(),
                deadline: deadline.into(),
                sync_settle: Some(sync),
            })
            .await?;
        lifecycle::validate_receipt(&receipt_credential, &receipt)?;
        self.persist_close(offer_id, &receipt, cumulative).await?;
        Ok(receipt)
    }

    pub(super) async fn persist_close(
        &self,
        offer_id: &str,
        receipt: &Receipt,
        cumulative: &str,
    ) -> Result<(), AppPayError> {
        let receipt = receipt.clone();
        let cumulative = cumulative.to_string();
        self.store
            .update(
                offer_id,
                Box::new(move |cur| {
                    let mut rec =
                        cur.ok_or_else(|| StoreError::Backend("channel disappeared".into()))?;
                    if rec
                        .attempts
                        .get("session:close")
                        .and_then(|a| a.receipt.as_ref())
                        .is_some_and(|r| {
                            matches!(r.status, ReceiptStatus::Success | ReceiptStatus::Failed)
                        })
                    {
                        return Ok(rec);
                    }
                    let mut state: ChannelState = rec.detail_as()?;
                    if receipt.status == ReceiptStatus::Success {
                        state.lifecycle = "CLOSED".into();
                        state.settled_on_chain = cumulative;
                    } else if receipt.status == ReceiptStatus::Failed {
                        state.lifecycle = "OPEN".into();
                    }
                    rec.set_detail(&state)?;
                    let attempt = rec
                        .attempts
                        .get_mut("session:close")
                        .ok_or(StoreError::Duplicate)?;
                    attempt.applied = receipt.status == ReceiptStatus::Success;
                    attempt.receipt = Some(receipt);
                    Ok(rec)
                }),
            )
            .await
            .map_err(map_store_err)?;
        Ok(())
    }
}
