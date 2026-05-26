# Concepts

Deep dives into APP's protocol primitives. These reference but do not redefine the [normative spec](../../specs/APP-1-intent-model.md).

## Planned documents

- **intents.md** — When to use each intent (exact / metered / channel / escrow / subscription); decision tree.
- **credentials.md** — Choosing between eip3009 / permit2 / permit2-batch / channel-voucher / siwx / card-token; constraints of each.
- **access-proof.md** — How AccessProof works post-payment; the three proof modes (siwx / channel-id / subscription-id) and when each applies.
- **refunds.md** — Refund intents (full / partial / prorated / compensation) × refund credentials; cross-intent refund matrix.
- **security-model.md** — Threat model, replay protection, offerHash binding, fail-closed defaults.
- **canonicalization.md** — How `keccak256(canonical(offer))` is computed; why we don't use plain JSON.stringify.
