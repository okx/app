# Rust SDK (planned)

Rust reference implementation of APP, organized as a Cargo workspace.

## Planned crates

```
rust/crates/
├── app-types/                 Pure types (serde-derived) matching specs/schemas/
├── app-core/                  Canonicalization + EIP-712 + offerHash (no_std-friendly where possible)
├── app-buyer/                 Buyer-side message construction & signing
├── app-seller/                Seller-side offer building & access verification
├── app-facilitator-client/    Typed HTTP client (reqwest)
├── app-axum/                  Axum middleware
└── app-actix/                 Actix Web middleware
```

## Setup (once code exists)

```bash
cd rust
cargo build --workspace
cargo test --workspace
cargo clippy --workspace -- -D warnings
```

## Conventions

- `cargo fmt` enforced in CI
- `cargo clippy -- -D warnings` enforced
- No `unwrap()` / `expect()` outside of test code or clearly-`Infallible` cases — use `?` and proper error types
- Public API errors implement `std::error::Error` and `thiserror::Error`; `anyhow::Error` is for bins only
- `app-core` aims to be `no_std + alloc` compatible (so it can run in WASM / embedded HSM contexts); higher-level crates assume `std`

## Spec version

```rust
pub const APP_SPEC_VERSION: &str = "APP/1";
```

Declared in `app-types`; re-exported everywhere.

## MSRV

Tracks stable Rust − 2 releases. Bumps are called out in `CHANGELOG.md`.
