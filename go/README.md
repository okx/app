# Go SDK (planned)

Go reference implementation of APP, managed as a [Go workspace](https://go.dev/ref/mod#workspaces) of independently-importable modules.

## Planned modules

```
go/
├── types/               github.com/app-protocol/app/go/types
│       Plain structs matching specs/schemas/. No deps beyond stdlib.
│
├── core/                github.com/app-protocol/app/go/core
│       Canonicalization, EIP-712 hashing, offerHash. Depends only on types
│       and a crypto library.
│
├── buyer/               github.com/app-protocol/app/go/buyer
│       Buyer-side: parse Offer, sign Mandate, build AccessProof.
│
├── seller/              github.com/app-protocol/app/go/seller
│       Seller-side: build Offer, verify AccessProof. Stateless by design.
│
├── facilitatorclient/   github.com/app-protocol/app/go/facilitatorclient
│       Typed HTTP client for the Facilitator API.
│
├── ginmw/               github.com/app-protocol/app/go/ginmw
│       Gin middleware. Thin adapter over seller + facilitatorclient.
│
└── echomw/              github.com/app-protocol/app/go/echomw
        Echo middleware.
```

Each module gets its own `go.mod` so consumers don't pull middleware deps unless they want them.

## Setup (once code exists)

```bash
cd go
go work sync
go test ./...
```

## Conventions

- `gofmt` + `goimports`
- `go vet` and `staticcheck` clean
- Errors wrapped with `fmt.Errorf("...: %w", err)`
- No `panic` outside of `init()` and clearly-unrecoverable startup paths
- Public APIs documented with full godoc; godoc examples preferred over inline `// usage:` comments

## Spec version

A module-level constant in `types`:

```go
const SpecVersion = "APP/1"
```

Every other module imports this rather than hard-coding the string.
