# Contract Integration Guides

This directory contains integration guides for the current contract-based payment
flows. Each guide describes the intended entry points, signature model, deployed
addresses, and integration constraints for one contract family.

## Documents

| Guide | Flow | Use when |
| --- | --- | --- |
| [Mpp Session](./Mpp%20Session.md) | EVM payment channel for MPP `session` intent | A payer funds a channel and the payee settles cumulative off-chain vouchers during or after the session |
| [Optimistic Escrow](./Optimistic%20Escrow.md) | On-chain optimistic escrow order lifecycle | A client locks funds, a provider delivers work, and release/refund/dispute paths are enforced by the escrow state machine |
| [x402 Permit2](./x402%20Permit2.md) | x402 ERC-20 settlement through Uniswap Permit2 | A payer signs a Permit2 authorization and a facilitator or relayer submits non-custodial settlement |

## Quick Selection

Use `Mpp Session` for streaming or session-based payments where the receiver
should redeem cumulative vouchers against prepaid escrow.

Use `Optimistic Escrow` for order-based workflows that need submission windows,
review windows, dispute handling, arbitration, timeout refunds, and optional
incremental voucher settlement.

Use `x402 Permit2` for x402 `exact` or `upto` token payments where funds should
move directly from payer to recipient through Permit2 without the facilitator
taking custody.

## Integration Notes

- Verify the target chain contract address in the relevant guide before signing
  or submitting transactions.
- EIP-712 signatures are bound to `chainId` and `verifyingContract`; do not reuse
  signatures across deployments.
- For ERC-3009 flows, confirm the token supports the expected authorization
  method and nonce semantics.
- For Permit2 flows, the payer's Permit2 signature must authorize the selected
  proxy contract as spender.

## Security

Treat the guides as integration references. Before production use, verify the
deployed bytecode, contract address, domain separator, and token-specific
behavior for the target chain.
