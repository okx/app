# Go Module Layout

Modules are scaffolded but not yet implemented. This file is the source of truth for the planned module graph until the directories actually contain code.

## Module list

| Module path | Local dir | Depends on |
|---|---|---|
| `github.com/app-protocol/app/go/types` | `types/` | (none — stdlib only) |
| `github.com/app-protocol/app/go/core` | `core/` | `types`, `github.com/ethereum/go-ethereum/crypto` |
| `github.com/app-protocol/app/go/buyer` | `buyer/` | `types`, `core` |
| `github.com/app-protocol/app/go/seller` | `seller/` | `types`, `core` |
| `github.com/app-protocol/app/go/facilitatorclient` | `facilitatorclient/` | `types` |
| `github.com/app-protocol/app/go/ginmw` | `ginmw/` | `seller`, `facilitatorclient`, `github.com/gin-gonic/gin` |
| `github.com/app-protocol/app/go/echomw` | `echomw/` | `seller`, `facilitatorclient`, `github.com/labstack/echo/v4` |

## Why one module per directory?

Two reasons:

1. **Dependency isolation.** A user who only wants the types shouldn't pull in Gin. A user who only wants the Buyer SDK shouldn't pull in `go-ethereum` until they actually try to sign something — which they will, but separating the modules makes the cost explicit.
2. **Independent versioning.** The `types` module changes only when the spec changes. The middleware modules change when their host frameworks change. Coupling them via a single `go.mod` would force every change to drag every consumer.

## Releasing

Each module is tagged independently: `go/types/v1.0.0`, `go/core/v1.0.0`, etc. (Go's [module versioning rules for monorepos](https://go.dev/ref/mod#module-tags) drive this.)
