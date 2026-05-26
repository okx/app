# EIP-712 Typed Data Definitions (planned)

Canonical EIP-712 type definitions for every signed object in APP/1. Implementations consuming these MUST produce byte-identical `typeHash` and `structHash` values across languages.

## Planned files

```
eip712/
├── domain.json             EIP-712 domain separator template
├── exact.json              ExactIntent signing payload
├── metered.json            MeteredIntent (ceiling + meter)
├── channel.json            ChannelIntent (open) and ChannelVoucher
├── escrow.json             EscrowIntent (lock / release / refund)
├── subscription.json       SubscriptionIntent + per-cycle charge
├── credentials/
│   ├── eip3009.json        ERC-3009 TransferWithAuthorization
│   ├── permit2.json        Uniswap Permit2 PermitTransferFrom
│   └── permit2-batch.json  Permit2 batch transfer
└── refund.json             PaymentRefund signing payload
```

## Format

Each `.json` file follows the [EIP-712 typed structured data](https://eips.ethereum.org/EIPS/eip-712) shape:

```json
{
  "types": {
    "EIP712Domain": [...],
    "PaymentOffer": [...]
  },
  "primaryType": "PaymentOffer",
  "domain": { "name": "APP", "version": "1", "chainId": "...", "verifyingContract": "..." },
  "message": { ... }
}
```

The `message` field will be a worked example; implementations should test against the matching golden vector in [`../test-vectors/`](../test-vectors/).

## Domain separator

`EIP712Domain` is fixed across APP/1:

```
name              : "APP"
version           : "1"
chainId           : uint256                (settlement chain)
verifyingContract : address                (Facilitator settlement contract)
```

Off-chain credentials that don't bind to a contract (e.g. SIWx, card-token) use a degenerate domain — see the spec for details.
