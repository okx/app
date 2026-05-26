# Rust Crates

Each subdirectory here is a publishable crate. None are implemented yet — this file lists the planned shape.

| Crate | Role |
|---|---|
| `app-types` | Pure types (`serde`-derived). No HTTP, no crypto. |
| `app-core` | Canonicalization, EIP-712 hashing, `offerHash`. `no_std + alloc` where possible. |
| `app-buyer` | Buyer message construction & signing. |
| `app-seller` | Seller offer building & access verification. |
| `app-facilitator-client` | Typed `reqwest`-based Facilitator HTTP client. |
| `app-axum` | Axum middleware adapter. |
| `app-actix` | Actix Web middleware adapter. |

## Dependency graph

```
app-types
   ↑
app-core
   ↑
   ├── app-buyer
   ├── app-seller
   └── app-facilitator-client
              ↑
              ├── app-axum
              └── app-actix
```

When implementing a crate, the layout is:

```
<crate>/
├── Cargo.toml         (uses [workspace.dependencies])
├── src/
│   └── lib.rs
└── tests/
    └── *.rs           (integration tests; unit tests inside src/)
```
