# Reference Contracts (planned)

On-chain settlement contracts that the reference Facilitator drives. Sellers and Buyers do not interact with these directly — the Facilitator does, on their behalf.

## Planned contracts

```
contracts/src/
├── PaymentChannel.sol         Channel intent: open / voucher-redemption / close
├── Escrow.sol                 Escrow intent: lock / release / refund / Evaluator role
├── Subscription.sol           Subscription intent: authorize / charge / cancel
├── refund/
│   └── RefundDispatcher.sol   Routes refunds to the right credential path (3009 / Permit2 / etc.)
└── interfaces/
    ├── IPaymentChannel.sol
    ├── IEscrow.sol
    └── ISubscription.sol
```

`exact` and `metered` intents do **not** require any APP-specific contract — they settle via standard `EIP-3009 transferWithAuthorization` or `Permit2 permitTransferFrom` calls on the token contract directly.

## Why custom contracts for some intents?

| Intent | Needs custom contract? | Why |
|---|---|---|
| exact | no | Single transfer; token contract suffices |
| metered | no | Single transfer (after Seller reports actual usage); token contract suffices |
| channel | **yes** | Need on-chain voucher accumulator + dispute window |
| escrow | **yes** | Need state machine + Evaluator role |
| subscription | **yes** | Need authorization registry + per-cycle accounting |

## Build (once code exists)

```bash
cd contracts
forge build
forge test
forge fmt --check
```

## Deployments

Reference deployments will land in `script/Deploy.s.sol` with addresses recorded in `deployments/<chain-id>.json`. Until then this section is empty.

## Audit

No code yet means no audit yet. Pre-audit reviews from security researchers are welcome via [SECURITY.md](../SECURITY.md).
