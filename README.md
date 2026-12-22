# APP Seller SDK — TypeScript and Java

Seller-side EVM payment libraries for fixed-price APIs, capped usage, channels and subscriptions.
This is an **Apache-2.0 source-only beta**: not a production deployment, Buyer wallet,
formal npm/Maven GA release, or full APP draft conformance certification.

## Implemented scope

| Flow | TypeScript | Java | Contract |
|---|---|---|---|
| Charge / exact | `app.charge` | `ExactIntentHandler` | Verify, settle the configured exact price, then deliver |
| Upto / metered | `app.upto` | `MeteredIntentHandler` | Verify, measure, settle within the signed ceiling |
| Session / channel | `app.session` | `ChannelIntentHandler` | Open, top-up, vouchers/resource debit, settle/close, read-only recovery |
| Subscription | `app.subscription` | `SubscriptionIntentHandler` / Seller lifecycle API | Create, paid-period access, trusted Seller renewal, cancel |
| Refund | `app.refund` | `OkxFacilitatorGateway.refund` | Seller-authorized refund bound to an original payment |

These libraries and offline regression tests are implemented. Amounts are integer atomic-unit
strings, not floats. Quote TTL defaults to **30,000 seconds**, independently of signed Permit/Terms
deadlines and subscription billing periods. Chain/token/credential combinations depend on
the selected Facilitator capabilities and contracts.

```text
Buyer / Agent Wallet
  -> Seller challenge (402)
  -> original challenge + Buyer credential
  -> SDK: parse / authenticate quote / bind current route and economics
  -> verify -> settle -> retain original operation identity and Receipt
                         +-- success -> protected resource
                         +-- pending -> read-only recovery of the SAME operation
                         +-- failed / unknown -> no protected content or blind resubmit

APP-Access -> signature -> authoritative entitlement -> current Seller + product policy
                                                    -> currently paid period -> resource
```

Charge and metered are **prepaid**. If settlement succeeds but the business handler later fails,
payment is not automatically reversed/refunded. Applications own order recovery and explicit
Seller refunds. A valid quote or Receipt cannot authorize another payer, route or operation.

## Protocol profile

The implemented HTTP exchange is `WWW-Authenticate: Payment`, `Authorization: Payment`,
`Payment-Receipt`, and `APP-Access`. Wire intents are `charge`, `upto`, `session`, `subscription`;
Java domain names include `exact`, `metered`, `channel`. The authenticated Facilitator adapter
uses `/api/v6/pay/app/v1`.

See the [implemented Seller wire reference](specs/README.md) for message shapes,
supported actions and the source of the signing definitions. This source edition
does not ship the broader APP draft, escrow/card, or full draft conformance.
Java retains deprecated `X-APP-*` migration support; new integrations use the
canonical Payment headers. Never rewrite signed payloads to fit a different profile.

## Build and test from source

Use maintained Node.js 22 / pnpm 9.0.0 and Java 17+ / Maven 3.8+.
Node 20 is tested for backward compatibility only, not a recommended runtime.
The offline crypto tests also need an `openssl` executable for test-only ephemeral keys.

```bash
# Repository root. No .env.local, wallet credentials or real payment is needed.
npm exec --yes --package=pnpm@9.0.0 -- bash scripts/ci-typescript.sh
mvn -B -f java/pom.xml verify
```

The TS verification script installs frozen lockfiles, checks production advisories, typechecks/builds the SDK,
and runs SDK tests. Java verifies its full SDK reactor. Failures propagate without
placeholder success or `|| true`. The GitHub workflow defines Node 20/22 and Java 17/21;
the GitLab SDK job definitions use Node 22 and Java 17. Confirm the jobs that actually ran
for the commit rather than inferring SDK verification from a pipeline badge.
Crypto/wire regressions live in the language test suites; there is no independent
golden-vector runner in this edition. Verification is available to contributors;
no build output is part of this source release.

## Integration and safe defaults

- [Seller quickstart](docs/getting-started/seller-quickstart.md)
- [TypeScript integration and Access](typescript/README.md)
- [Java integration and Access](java/README.md)
- [Security and operating boundaries](SECURITY.md)

Keep Seller credentials/signing keys in the server environment or a managed signer, never in
public code or Buyer requests. Production users supply durable atomic stores, stable/rotatable
challenge keys and authenticated management endpoints. Default in-memory state is for development.
Accepted pending operations are recovered read-only; a completely unknown first submission does
not permit a new signature/POST. This beta does not guarantee distributed exactly-once execution.

Renewal is trusted Seller-only: do not register a Buyer HTTP `CHARGE` route.
Plan-change combinations and buyer-wide automated reconciliation/scheduling are
outside this beta's verified support profile. This edition contains no standalone
Demo application, other language SDKs, contract implementations or Facilitator service.

See [CONTRIBUTING.md](CONTRIBUTING.md), [SECURITY.md](SECURITY.md), and [LICENSE](LICENSE).
Source availability does not imply a production service, security SLA, complete broadcast audit,
or validation of every edge/concurrency/restart scenario.
