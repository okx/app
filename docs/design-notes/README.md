# Design Notes (archived / non-normative)

This directory holds **historical** design documents — explorations, comparisons, and research notes that informed APP/1 but are **not** the authoritative spec. The current spec lives in [`../../specs/`](../../specs/).

When the design conflicts between something here and `specs/`, the spec wins.

## Files

| File | What it is | Why it's here, not in specs/ |
|---|---|---|
| [constraint-model.md](./constraint-model.md) | An alternative design framing APP around per-resource constraints | Not adopted — Intent Model won out for clearer business mapping |
| [hybrid-model.md](./hybrid-model.md) | A hybrid of Intent + Constraint models | Not adopted — combined complexity exceeded the benefit |
| [x402-mpp-comparison.md](./x402-mpp-comparison.md) | Side-by-side analysis against x402 V2 and MPP | Comparative, not normative |
| [crypto-card-bridge-research.md](./crypto-card-bridge-research.md) | Research on bridging crypto wallets to card networks | Background for card-token credential design |
| [mastercard-payment-research.md](./mastercard-payment-research.md) | Research on Mastercard MIT (merchant-initiated transactions) | Background for card-token credential design |

## Why keep them?

Three reasons:

1. **Provenance** — implementers reading the spec sometimes ask "why this shape and not the obvious alternative?" The notes are the answer.
2. **Re-use** — if APP/2 ever revisits a rejected option, the prior analysis is here.
3. **Honesty** — the spec presents a finished idea, but the design was contested. Showing rejected options is more useful than pretending the final shape was inevitable.

## What changes here

Almost nothing. These documents are frozen at the point they stopped being live design work. Light edits are OK (typos, broken links); structural rewrites are not — open a new file instead.
