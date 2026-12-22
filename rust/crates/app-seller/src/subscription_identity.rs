//! Bind asynchronous subscription recovery to the original signed terms.
use alloy_primitives::{keccak256, Address, B256, U256};
use app_protocol::intents::{ChangeFrom, InitialCharge, PeriodMode, Plan};
use serde::Deserialize;
use serde_json::Value;

// Decode only fields that participate in the signed identity. In particular,
// subscription Permit2 hints can be just {mode:"allowance"}; they are not the
// SignatureTransfer domain object used by other payment intents.
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct SignedTerms {
    amount: String,
    amount_per_period: Option<String>,
    currency: String,
    recipient: String,
    facilitator: String,
    subscription_contract: String,
    period_mode: PeriodMode,
    period_sec: u64,
    max_periods: u32,
    #[serde(default)]
    start_at: u64,
    plan: Plan,
    initial_charge: Option<InitialCharge>,
    terms_deadline: Option<u64>,
    permit_hash: Option<String>,
    salt: Option<String>,
    change_from: Option<ChangeFrom>,
    method_details: Network,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Network {
    chain_id: u64,
}

pub(super) struct SubscriptionIdentity {
    pub sub_id: String,
    pub payer: String,
    pub recipient: String,
    pub token: String,
    pub chain_id: u64,
    pub plan_id: String,
    pub scheduled_from: Option<String>,
}

impl SubscriptionIdentity {
    /// Incomplete legacy credentials cannot use the hashless recovery exception.
    /// Never substitute a fresh nonce/salt, quote expiry, or a later permit hash.
    pub fn from_request(request: &Value, payer: &str) -> Option<Self> {
        let terms: SignedTerms = serde_json::from_value(request.clone()).ok()?;
        if terms
            .amount_per_period
            .as_ref()
            .is_some_and(|n| n != &terms.amount)
        {
            return None;
        }
        let chain_id = terms.method_details.chain_id;
        let (from, effective) = match terms.change_from.as_ref() {
            None => (B256::ZERO, 0),
            Some(change) => {
                let from = change.from_sub_id.parse::<B256>().ok()?;
                if from.is_zero() {
                    return None;
                }
                let effective = match change.effective_at.as_str() {
                    "immediate" => 1,
                    "period_end" => 2,
                    _ => return None,
                };
                (from, effective)
            }
        };
        let (initial_periods, initial_amount) = terms
            .initial_charge
            .as_ref()
            .map(|i| (i.periods, i.amount.as_str()))
            .unwrap_or((0, "0"));
        let mut encoded = Vec::new();
        encoded.extend_from_slice(
            keccak256(concat!(
            "SubscriptionTerms(address payer,address merchant,address facilitator,address token,",
            "uint160 amountPerPeriod,uint64 periodSec,uint32 maxPeriods,uint64 startAt,",
            "uint32 initialChargePeriods,uint160 initialChargeAmount,uint64 termsDeadline,",
            "bytes32 permitHash,bytes32 salt,uint8 planTier,bytes32 changeFromSubId,",
            "uint8 changeEffectiveAt,uint8 periodMode)"
        ))
            .as_slice(),
        );
        for address in [payer, &terms.recipient, &terms.facilitator, &terms.currency] {
            encoded.extend_from_slice(&address_word(address)?);
        }
        encoded.extend_from_slice(&uint160(&terms.amount)?);
        for n in [
            terms.period_sec,
            u64::from(terms.max_periods),
            terms.start_at,
            u64::from(initial_periods),
        ] {
            encoded.extend_from_slice(&word(n));
        }
        encoded.extend_from_slice(&uint160(initial_amount)?);
        encoded.extend_from_slice(&word(terms.terms_deadline?));
        encoded.extend_from_slice(terms.permit_hash.as_ref()?.parse::<B256>().ok()?.as_slice());
        encoded.extend_from_slice(terms.salt.as_ref()?.parse::<B256>().ok()?.as_slice());
        encoded.extend_from_slice(&word(u64::from(terms.plan.tier)));
        encoded.extend_from_slice(from.as_slice());
        encoded.extend_from_slice(&word(effective));
        encoded.extend_from_slice(&word(match terms.period_mode {
            PeriodMode::FixedSeconds => 0,
            PeriodMode::CalendarMonth => 1,
        }));
        let mut domain = Vec::new();
        for hash in [
            keccak256("EIP712Domain(string name,string version,uint256 chainId,address verifyingContract)"),
            keccak256("A2APaySubscription"), keccak256("1"),
        ] {
            domain.extend_from_slice(hash.as_slice());
        }
        domain.extend_from_slice(&word(chain_id));
        domain.extend_from_slice(&address_word(&terms.subscription_contract)?);
        let mut digest = vec![0x19, 0x01];
        digest.extend_from_slice(keccak256(domain).as_slice());
        digest.extend_from_slice(keccak256(encoded).as_slice());
        Some(Self {
            sub_id: keccak256(digest).to_string(),
            payer: payer.to_owned(),
            recipient: terms.recipient,
            token: terms.currency,
            chain_id,
            plan_id: terms.plan.plan_id,
            scheduled_from: (effective == 2).then(|| from.to_string()),
        })
    }

    pub fn matches_offer(&self, extra: &std::collections::HashMap<String, Value>) -> bool {
        if extra.get("chainId").and_then(Value::as_u64) != Some(self.chain_id)
            || !same(extra.get("payer"), &self.payer)
            || !same(extra.get("recipient"), &self.recipient)
            || !same(extra.get("token"), &self.token)
        {
            return false;
        }
        let Some(subscription) = extra.get("subscription") else {
            return false;
        };
        if same(subscription.get("subId"), &self.sub_id)
            && subscription
                .get("planId")
                .and_then(Value::as_str)
                .is_some_and(|p| super::lifecycle::same_plan(p, &self.plan_id))
        {
            return true;
        }
        // A scheduled downgrade is accepted before the current subscription switches.
        self.scheduled_from.as_ref().is_some_and(|from| {
            same(subscription.get("subId"), from)
                && same(
                    subscription.pointer("/pendingChange/newSubId"),
                    &self.sub_id,
                )
        })
    }
}

fn same(value: Option<&Value>, expected: &str) -> bool {
    value
        .and_then(Value::as_str)
        .is_some_and(|v| v.eq_ignore_ascii_case(expected))
}

fn word(value: u64) -> [u8; 32] {
    U256::from(value).to_be_bytes()
}

fn uint160(value: &str) -> Option<[u8; 32]> {
    if value.is_empty() || !value.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    let n = U256::from_str_radix(value, 10).ok()?;
    (n.bit_len() <= 160).then(|| n.to_be_bytes())
}

fn address_word(value: &str) -> Option<[u8; 32]> {
    let address = value.parse::<Address>().ok()?;
    let mut word = [0; 32];
    word[12..].copy_from_slice(address.as_slice());
    Some(word)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn request() -> Value {
        json!({"amount":"20000","currency":format!("0x{}","33".repeat(20)),
            "recipient":format!("0x{}","22".repeat(20)),"facilitator":format!("0x{}","55".repeat(20)),
            "subscriptionContract":format!("0x{}","44".repeat(20)),
            "periodMode":"calendar_month","periodSec":0,"maxPeriods":12,"startAt":0,
            "plan":{"id":"plan2","tier":2},"initialCharge":{"periods":0,"amount":"0"},
            "termsDeadline":4102444800u64,"permitHash":format!("0x{}","cc".repeat(32)),
            "salt":format!("0x{}","01".repeat(32)),
            "changeFrom":{"fromSubId":format!("0x{}","aa".repeat(32)),"effectiveAt":"immediate"},
            "methodDetails":{"chainId":196,"acceptedTypes":["permit2"],"permit2":{"mode":"allowance"}}})
    }

    #[test]
    fn incomplete_or_out_of_range_signed_identity_cannot_recover() {
        let payer = format!("0x{}", "11".repeat(20));
        let original = request();
        let expected = SubscriptionIdentity::from_request(&original, &payer)
            .unwrap()
            .sub_id;
        for field in [
            "salt",
            "permitHash",
            "termsDeadline",
            "subscriptionContract",
            "facilitator",
        ] {
            let mut incomplete = original.clone();
            incomplete.as_object_mut().unwrap().remove(field);
            assert!(
                SubscriptionIdentity::from_request(&incomplete, &payer).is_none(),
                "{field}"
            );
        }
        for (key, value) in [
            ("salt", json!(format!("0x{}", "02".repeat(32)))),
            ("permitHash", json!(format!("0x{}", "dd".repeat(32)))),
        ] {
            let mut other = original.clone();
            other[key] = value;
            assert_ne!(
                SubscriptionIdentity::from_request(&other, &payer)
                    .unwrap()
                    .sub_id,
                expected
            );
        }
        let mut invalid = original;
        invalid["amount"] = json!("1461501637330902918203684832716283019655932542976");
        assert!(SubscriptionIdentity::from_request(&invalid, &payer).is_none());
        assert!(uint160("-1").is_none());
    }

    #[cfg(feature = "signer")]
    #[test]
    fn derives_subscription_identity_matching_typed_data_encoder() {
        let payer = format!("0x{}", "11".repeat(20));
        let mut request = request();
        for scheduled in [false, true] {
            if scheduled {
                let pro = SubscriptionIdentity::from_request(&request, &payer)
                    .unwrap()
                    .sub_id;
                request["changeFrom"] = json!({"fromSubId":pro,"effectiveAt":"period_end"});
                request["amount"] = json!("5000");
                request["plan"] = json!({"id":"plan1","tier":1});
                request["salt"] = json!(format!("0x{}", "02".repeat(32)));
            }
            let fields = [
                ("payer", "address"),
                ("merchant", "address"),
                ("facilitator", "address"),
                ("token", "address"),
                ("amountPerPeriod", "uint160"),
                ("periodSec", "uint64"),
                ("maxPeriods", "uint32"),
                ("startAt", "uint64"),
                ("initialChargePeriods", "uint32"),
                ("initialChargeAmount", "uint160"),
                ("termsDeadline", "uint64"),
                ("permitHash", "bytes32"),
                ("salt", "bytes32"),
                ("planTier", "uint8"),
                ("changeFromSubId", "bytes32"),
                ("changeEffectiveAt", "uint8"),
                ("periodMode", "uint8"),
            ];
            let typed: alloy::dyn_abi::TypedData = serde_json::from_value(json!({
                "domain":{"name":"A2APaySubscription","version":"1","chainId":196,"verifyingContract":request["subscriptionContract"]},
                "types":{"EIP712Domain":[{"name":"name","type":"string"},{"name":"version","type":"string"},
                    {"name":"chainId","type":"uint256"},{"name":"verifyingContract","type":"address"}],
                    "SubscriptionTerms":fields.iter().map(|(name,ty)|json!({"name":name,"type":ty})).collect::<Vec<_>>()},
                "primaryType":"SubscriptionTerms","message":{"payer":payer,"merchant":request["recipient"],
                    "facilitator":request["facilitator"],"token":request["currency"],"amountPerPeriod":request["amount"],
                    "periodSec":0,"maxPeriods":12,"startAt":0,"initialChargePeriods":0,"initialChargeAmount":"0",
                    "termsDeadline":4102444800u64,"permitHash":request["permitHash"],"salt":request["salt"],
                    "planTier":request["plan"]["tier"],"changeFromSubId":request["changeFrom"]["fromSubId"],
                    "changeEffectiveAt":if scheduled {2} else {1},"periodMode":1}
            })).unwrap();
            let expected = typed.eip712_signing_hash().unwrap().to_string();
            assert_eq!(
                SubscriptionIdentity::from_request(&request, &payer)
                    .unwrap()
                    .sub_id,
                expected
            );
            assert_eq!(
                expected,
                if scheduled {
                    "0x951eb5b1b982178788707d155aea69ce96dcb7387ec86976eabddcd752fe2e07"
                } else {
                    "0x7d4427804ca9b9382bccc1f08717450f883c15666c9b6daca3fe62407bab0f30"
                }
            );
        }
    }
}
