# Security Policy

## Reporting a vulnerability

**Do not file public GitHub issues for security vulnerabilities.**

If you believe you have found a security vulnerability in APP — in the protocol design, the reference SDKs, the reference contracts, or the reference Facilitator — please report it privately to:

- **Email:** security@app-protocol.org *(placeholder — replace with real address before launch)*
- **PGP:** *(publish a key fingerprint here)*

Please include:

1. A description of the vulnerability and its impact
2. Steps to reproduce
3. The affected component (`specs/`, `typescript/`, `go/`, `rust/`, `contracts/`, `facilitator/`)
4. Any suggested mitigation

You should receive an acknowledgement within **3 business days**. We aim to provide a triage assessment within **7 business days** of disclosure.

## Supported versions

APP is currently in **draft (APP/1)**. Until v1.0.0 final, every implementation is considered pre-release and may carry unfixed issues. Once stabilized, the following support matrix applies:

| Spec version | Status | Security fixes |
|---|---|---|
| APP/1 (current) | draft | best-effort |

## Disclosure process

1. **Receipt** — we acknowledge your report.
2. **Triage** — we reproduce and assess severity (CVSS-aligned).
3. **Fix development** — for protocol-level issues, this includes a draft spec change and test vector. For SDK / contract issues, a patch is prepared in a private branch.
4. **Coordinated disclosure** — for issues that affect downstream implementers, we coordinate a disclosure date (typically 30-90 days from receipt depending on severity) and notify affected parties privately first.
5. **Public release** — patch + advisory published. Reporter credited unless they prefer anonymity.

## Scope

In scope:

- Cryptographic flaws in EIP-712 type hashes, canonicalization, or `offerHash` construction
- Replay attacks across the Buyer → Seller → Facilitator path
- Authorization confusion between intent kinds (e.g. a metered Mandate consumed as exact)
- Privilege escalation in reference contracts (Channel / Escrow / Subscription)
- Sensitive-data leakage in reference SDKs

Out of scope (interesting but not security):

- Theoretical attacks requiring assumptions outside the threat model (see `specs/APP-1-intent-model.md` §9)
- DoS that requires unrealistic resources to mount
- Issues in third-party dependencies that are best reported upstream

## Threat model

The full threat model is documented in [`specs/APP-1-intent-model.md`](./specs/APP-1-intent-model.md) section 9 ("安全模型" / Security Model). Reviewers and reporters should reference it when classifying the severity of a finding.
