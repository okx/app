# APP Protocol Specifications

This directory contains the **normative** documents for App Payment Protocol. Anything here is what implementations must conform to. Non-normative explanation lives under [`../docs/`](../docs/).

## Reading order

1. **[APP-1-overview.md](./APP-1-overview.md)** — 15-minute introduction. Read this first.
2. **[APP-1-intent-model.md](./APP-1-intent-model.md)** — the normative spec. ~2,600 lines covering all data structures, security model, and Facilitator API.
3. **[schemas/](./schemas/)** — machine-checkable JSON Schemas for every wire object.
4. **[eip712/](./eip712/)** — EIP-712 typed-data definitions for every Credential variant.
5. **[test-vectors/](./test-vectors/)** — golden vectors that all implementations must reproduce byte-for-byte.

## Versioning

| Version | Status | Documents |
|---|---|---|
| **APP/1** | draft | `APP-1-overview.md`, `APP-1-intent-model.md` |

Wire-format-breaking changes increment the major number (APP/2, APP/3...). Within a major version, changes are additive and backwards-compatible. See [`../docs/governance/versioning.md`](../docs/governance/versioning.md).

## What "normative" means

A document under `specs/` defines the interoperability contract. An implementation that disagrees with `specs/` is wrong — even if it matches the reference SDK in this repo. The reverse is also true: the reference SDK is expected to track `specs/`; bugs in the SDK do not retroactively change the spec.

If you discover the SDK and the spec disagree, that's a bug — please file an issue.

## Related, but non-normative

- **[../docs/concepts/](../docs/concepts/)** — explanatory deep-dives that reference this spec
- **[../docs/design-notes/](../docs/design-notes/)** — historical design explorations (constraint model, hybrid model) that informed APP/1 but are not authoritative
