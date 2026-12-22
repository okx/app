//! Trusted route policy. Never construct these bindings from Buyer headers.
use super::*;

pub fn bind_resource(
    method: &str,
    address: &str,
    scope: Option<&str>,
) -> Result<ResourceBinding, AppPayError> {
    if method.is_empty()
        || !method
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b"!#$%&'*+-.^_`|~".contains(&b))
    {
        return Err(AppPayError::InvalidParams("invalid HTTP method".into()));
    }
    let mut url = url::Url::parse(address)
        .map_err(|_| AppPayError::InvalidParams("resource requires an absolute HTTP URL".into()))?;
    if !matches!(url.scheme(), "http" | "https")
        || url.host_str().is_none()
        || !url.username().is_empty()
        || url.password().is_some()
    {
        return Err(AppPayError::InvalidParams("invalid resource URL".into()));
    }
    url.set_fragment(None);
    let mut query: Vec<(String, String)> = url
        .query_pairs()
        .map(|(a, b)| (a.into_owned(), b.into_owned()))
        .collect();
    query.sort_by(|a, b| a.0.cmp(&b.0));
    url.set_query(None);
    if !query.is_empty() {
        url.query_pairs_mut().extend_pairs(query);
    }
    Ok(ResourceBinding {
        method: method.to_ascii_uppercase(),
        url: url.into(),
        scope: scope.map(str::to_owned),
    })
}

impl<F: FacilitatorClient> Seller<F> {
    /// Check current trusted economics as well as the immutable issued quote.
    /// Transient signature inputs do not turn a valid quote into a different price.
    pub async fn check_route_policy(
        &self,
        cred: &Credential,
        current: &Challenge,
    ) -> Result<(), AppPayError> {
        let issued = self.issued_request(cred).await?;
        if current.intent != cred.challenge.intent || current.realm != self.realm {
            return Err(AppPayError::InvalidParams("route intent mismatch".into()));
        }
        let policy = current.request.decode_value()?;
        for key in [
            "amount",
            "amountPerPeriod",
            "currency",
            "recipient",
            "methodDetails",
            "meter",
            "plan",
            "maxPeriods",
            "periodMode",
            "periodSec",
            "subscriptionContract",
            "resource",
            "externalId",
            "initialCharge",
            "startAt",
            "billingAnchor",
        ] {
            if !policy_value_matches(key, policy.get(key), issued.get(key)) {
                return Err(AppPayError::InvalidParams(format!(
                    "issued quote does not match current route {key}"
                )));
            }
        }
        // A payment handler may not rebuild the original fromSubId after a
        // pending plan change. The issued snapshot remains authoritative for
        // Buyer echoes; only a trusted, non-empty current reference constrains it.
        match (policy.get("changeFrom"), issued.get("changeFrom")) {
            (None, None) => {}
            (Some(current), Some(original)) => {
                if current["effectiveAt"] != original["effectiveAt"]
                    || current["fromSubId"]
                        .as_str()
                        .filter(|s| !s.is_empty())
                        .is_some_and(|id| {
                            !original["fromSubId"]
                                .as_str()
                                .is_some_and(|other| other.eq_ignore_ascii_case(id))
                        })
                {
                    return Err(AppPayError::InvalidParams(
                        "current route change policy differs from quote".into(),
                    ));
                }
            }
            _ => {
                return Err(AppPayError::InvalidParams(
                    "create/change route mismatch".into(),
                ))
            }
        }
        Ok(())
    }
}

fn policy_value_matches(path: &str, current: Option<&Value>, issued: Option<&Value>) -> bool {
    if current == issued {
        return true;
    }
    match (current, issued) {
        (Some(Value::Object(a)), Some(Value::Object(b))) => {
            let economic = |key: &str| {
                !matches!(
                    (path, key),
                    ("resource" | "meter" | "methodDetails.meter", "description")
                        | ("plan", "name" | "description" | "features")
                )
            };
            a.keys().filter(|key| economic(key)).count()
                == b.keys().filter(|key| economic(key)).count()
                && a.iter()
                    .filter(|(key, _)| economic(key))
                    .all(|(key, value)| {
                        policy_value_matches(&format!("{path}.{key}"), Some(value), b.get(key))
                    })
        }
        (Some(Value::Array(a)), Some(Value::Array(b))) => {
            if path == "methodDetails.acceptedTypes" {
                let a = a
                    .iter()
                    .map(Value::as_str)
                    .collect::<Option<std::collections::BTreeSet<_>>>();
                let b = b
                    .iter()
                    .map(Value::as_str)
                    .collect::<Option<std::collections::BTreeSet<_>>>();
                return a.zip(b).is_some_and(|(a, b)| a == b);
            }
            a.len() == b.len()
                && a.iter()
                    .zip(b)
                    .all(|(a, b)| policy_value_matches(path, Some(a), Some(b)))
        }
        (Some(Value::String(a)), Some(Value::String(b))) => {
            if path == "resource.url" {
                return bind_resource("GET", a, None)
                    .ok()
                    .zip(bind_resource("GET", b, None).ok())
                    .is_some_and(|(a, b)| a.url == b.url);
            }
            let address = matches!(path, "currency" | "recipient" | "subscriptionContract")
                || (path.starts_with("methodDetails.")
                    && matches!(
                        path.rsplit('.').next(),
                        Some(
                            "spender"
                                | "facilitator"
                                | "permit2Address"
                                | "verifyingContract"
                                | "escrowContract"
                        )
                    ))
                || (path.starts_with("methodDetails.splits.")
                    && matches!(path.rsplit('.').next(), Some("recipient" | "to")));
            let bytes = if path == "plan.id" {
                32
            } else if address {
                20
            } else {
                return false;
            };
            let hex = |s: &str| {
                s.len() == 2 + bytes * 2
                    && s.starts_with("0x")
                    && s[2..].bytes().all(|b| b.is_ascii_hexdigit())
            };
            hex(a) && hex(b) && a.eq_ignore_ascii_case(b)
        }
        _ => false,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    #[test]
    fn policy_normalizes_only_typed_addresses_not_business_ids_or_paths() {
        let a = json!("0xabcdefabcdefabcdefabcdefabcdefabcdefabcd");
        let b = json!("0xABCDEFABCDEFABCDEFABCDEFABCDEFABCDEFABCD");
        assert!(policy_value_matches("currency", Some(&a), Some(&b)));
        assert!(policy_value_matches(
            "methodDetails.permit2.spender",
            Some(&a),
            Some(&b)
        ));
        assert!(!policy_value_matches("externalId", Some(&a), Some(&b)));
        let a = json!("https://merchant.example/Data");
        let b = json!("https://merchant.example/data");
        assert!(!policy_value_matches("resource.url", Some(&a), Some(&b)));
        let a = json!({"url":"https://merchant.example/Data","description":"old copy"});
        let b = json!({"url":"https://MERCHANT.example/Data","description":"new copy"});
        assert!(policy_value_matches("resource", Some(&a), Some(&b)));
        let a = json!({"unit":"token","unitPrice":"10","description":"old copy"});
        let mut b = json!({"unit":"token","unitPrice":"10","description":"new copy"});
        assert!(policy_value_matches("meter", Some(&a), Some(&b)));
        b["unitPrice"] = json!("100");
        assert!(!policy_value_matches("meter", Some(&a), Some(&b)));
        let a = json!(["authorization", "hash"]);
        let b = json!(["hash", "authorization"]);
        assert!(policy_value_matches(
            "methodDetails.acceptedTypes",
            Some(&a),
            Some(&b)
        ));
        assert!(!policy_value_matches(
            "orderedBusinessSteps",
            Some(&a),
            Some(&b)
        ));
    }
}
