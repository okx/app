# Versioning Policy

APP versions the **wire format** independently from any SDK release. The spec version is what implementers care about; SDK versions follow ordinary semver per package.

## Spec versioning

Spec versions look like `APP/N` where N is the major number. Within a major version, every change is backwards-compatible at the wire format level.

| Change type | Bumps |
|---|---|
| New intent kind added (e.g. a 6th alongside exact/metered/channel/escrow/subscription) | minor |
| New credential kind | minor |
| New optional field on an existing message | minor |
| Bug-fix clarification of ambiguous behavior | patch |
| Removing or repurposing a field | **major** (new APP/N+1) |
| Changing the canonicalization rule | **major** |
| Changing how `offerHash` is computed | **major** |

Major-version bumps are rare and expected to be years apart, not months.

## SDK / library versioning

Each language workspace publishes its own packages on its own semver track. The spec version a package targets is encoded in:

- TypeScript packages: `appProtocolSpec` field in `package.json`
- Go modules: `const SpecVersion = "APP/1"` in the root package
- Rust crates: `APP_SPEC_VERSION` constant in the root module

An SDK MAY support multiple spec versions simultaneously, but the negotiated version per request is always the one named in the `PaymentOffer.protocol` field.

## Compatibility expectations

An APP/1 Buyer talking to an APP/1 Seller MUST interoperate even if their SDK versions differ by years, as long as both are within APP/1. This is the entire point of the wire-format / SDK separation.

When APP/2 ships, APP/1 implementations are **not** required to be wire-compatible. Migration is opt-in per Seller — Sellers may run both protocol versions side-by-side during transition windows.

## How a version is "released"

1. Open a PR against `specs/` with the version bump.
2. Update `CHANGELOG.md` with the change list.
3. Tag the repo `v<spec-version>-spec` (e.g. `v1.0.0-spec`).
4. SDK releases that target this spec version follow on their own cadence.

Pre-release spec versions (`1.0.0-draft`, `1.0.0-rc1`) are tagged the same way but explicitly marked unstable.
