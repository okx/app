# Contributing to APP

Thanks for your interest in App Payment Protocol. This document explains how to propose protocol changes, contribute code, and report issues.

## Scope of contribution

This repository contains four kinds of work, each with a different review bar:

| Area | Where | Review bar |
|---|---|---|
| **Protocol spec** (normative) | `specs/` | RFC + 2 maintainer approvals + 1 implementer who has read it end-to-end |
| **Reference implementation code** | `typescript/` `go/` `rust/` `contracts/` `facilitator/` | 1 maintainer approval, must pass CI |
| **Documentation** | `docs/` | 1 maintainer approval |
| **Examples** | `examples/` | 1 maintainer approval |

The spec is intentionally harder to change than the code. Code can iterate; wire-format changes break every existing implementation.

## Before you open a PR

1. **Search existing issues and discussions.** Your idea may already be tracked.
2. **For protocol changes**, open an issue using the *RFC* template **first**. Don't bring a finished spec PR without prior discussion — the conversation matters more than the patch.
3. **For implementation bugs**, file an issue with a minimal repro.
4. **For docs and examples**, you can usually go straight to a PR.

## Proposing a protocol change (RFC)

Wire-format and semantic changes follow a lightweight RFC process:

1. Open an issue titled `RFC: <name>` describing the problem, proposed change, and alternatives considered.
2. Discussion happens in the issue thread. Expect questions about:
   - What does this break for existing implementations?
   - Could this be solved without a wire-format change (e.g. at the credential layer)?
   - What's the security and replay-protection impact?
3. Once there's rough consensus, open a PR against `specs/` that:
   - Updates the spec text
   - Adds or updates JSON Schemas under `specs/schemas/`
   - Adds test vectors under `specs/test-vectors/` proving the new behavior
   - Bumps the spec version in `CHANGELOG.md`
4. Two maintainer approvals + sign-off from at least one independent implementer are required before merge.

See [`docs/governance/rfc-process.md`](./docs/governance/rfc-process.md) for the full process.

## Code contribution

### Local setup

```bash
# TypeScript
cd typescript
pnpm install
pnpm test

# Go
cd go
go test ./...

# Rust
cd rust
cargo test

# Contracts (Foundry)
cd contracts
forge test
```

### Style

- **TypeScript** — ESM-only, strict mode, `prettier` + `eslint` config in `typescript/`.
- **Go** — `gofmt`, `go vet`, `staticcheck`. Wrap errors with `fmt.Errorf("...: %w", err)`.
- **Rust** — `cargo fmt`, `cargo clippy -- -D warnings`. No `unwrap()` in library code.
- **Solidity** — `forge fmt`, NatSpec on every public function.

### Cross-implementation compatibility

Any new wire-format feature **must** include test vectors under `specs/test-vectors/` so independent implementations can prove interop. CI runs every SDK against the shared vectors — if your change requires only Vector X be added, that's the bar.

### Commit messages

Follow [Conventional Commits](https://www.conventionalcommits.org/):

```
feat(spec): add metered.ceiling overflow rule
fix(ts/buyer): handle Permit2 sigDeadline in past
docs(getting-started): clarify Seller stateless model
```

## Security

Found a vulnerability? **Do not open a public issue.** See [SECURITY.md](./SECURITY.md) for the private disclosure process.

## Code of Conduct

Participation in this project is governed by the [Code of Conduct](./CODE_OF_CONDUCT.md). Be respectful, assume good faith, focus on the technical content.

## License

By contributing, you agree that your contributions will be licensed under the Apache License 2.0. See [LICENSE](./LICENSE).

The Apache 2.0 license includes a patent grant — by contributing, you grant a patent license to your contribution. This is important for a protocol that needs to be safely implementable by anyone.
