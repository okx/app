# Contributing to the APP Seller SDK

This source beta implements the TypeScript and Java Seller libraries described in the
[root profile](README.md#protocol-profile). The public source edition does not include
the broader protocol drafts or other language scaffolds.

## Changes and review

- TS Seller library: `typescript/`.
- Java Seller libraries and Jakarta transport: `java/`.
- Actual CI/tooling: `scripts/`, `.github/workflows/ci.yml` and `.gitlab-ci.yml`.
- Implemented integration reference: `specs/README.md`; keep it aligned with the code.
- Public integration documents must describe the current API, not planned package names.

Open a pull/merge request with the behavior before/after, affected entry points and tests.
A maintainer must review code changes. The hosting owner must assign real reviewers and
configure required checks; repository files do not prove that these controls are enabled.
No specific account/team or number of approvals is promised before hosting is configured.

Use stable operation identities, retain accepted Receipt evidence and never fix interoperability
by rewriting signed amounts, addresses, deadlines, salts or signatures. Keep protected business
work behind terminal success. Explain any source/API compatibility change, including exported
schema types.

## Local verification

Use maintained Node 22, pnpm 9.0.0, Java 17+ and Maven 3.8+. The crypto tests also use OpenSSL.

```bash
# Repository root; no credential file, wallet or real payment required.
node --test scripts/*.test.mjs
npm exec --yes --package=pnpm@9.0.0 -- bash scripts/ci-typescript.sh
mvn -B -f java/pom.xml verify
```

These commands build/typecheck and test the implemented TS/Java SDKs.
Node 20 is compatibility-only coverage.

## Crypto/wire compatibility

Update positive and rejection regressions in both relevant implementations for wire changes.
Current fixtures live inside the [TS tests](typescript/packages/app-sdk/tests/) and
[Java crypto tests](java/app-crypto/src/test/). An independent shared JSON corpus,
generator and full conformance runner are not part of this edition.

Discuss protocol compatibility before changing signed data or Seller policy.
Do not make one-sided wire changes based on an external draft.

## Security and real-money tests

Do not open public issues with credentials, raw signatures or exploit/customer details.
Follow [SECURITY.md](SECURITY.md). Keep all Seller management routes authenticated and private.
Offline tests must not load local credential files or submit real transactions.
Real-money E2E is a separately authorized workflow, not a requirement for every documentation fix.

## Conduct and licensing

Follow the [Code of Conduct](CODE_OF_CONDUCT.md). Contributions are licensed under the
repository's [Apache-2.0 license](LICENSE); retain applicable third-party notices.
