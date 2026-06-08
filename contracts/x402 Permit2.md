# x402 Permit2 Proxy Integration Guide

## 1. Overview

The x402 Permit2 Proxy contracts let integrators settle x402 ERC20 payments through Uniswap Permit2 without taking custody of user funds.

A payer signs a Permit2 payment authorization. The proxy verifies the signed witness data, then asks Permit2 to transfer tokens directly from the payer to the payment recipient.

The key integration guarantee is that the payment recipient is part of the payer's signed data. A facilitator or relayer can submit the transaction, but cannot redirect funds to another address.

## 2. Reference Implementation and Integration Extensions

The proxy design is based on the x402 Foundation implementation:

- Source repository: https://github.com/x402-foundation/x402

The integration model follows the x402 EVM Permit2 payment flow:

- `exact`: the payer authorizes a fixed amount, and settlement transfers that exact amount.
- `upto`: the payer authorizes a maximum amount, and the facilitator settles the final amount up to that cap.

This implementation keeps the same Permit2 witness-based settlement model, while `x402UptoPermit2Proxy` adds relayer-oriented functionality for integrations where the facilitator signs the final settlement decision and another address submits the transaction.

`x402UptoPermit2Proxy` extensions:

- Adds `settleWithFacilitatorSignature`.
- Adds `settleWithPermitAndFacilitatorSignature`.
- Adds `FacilitatorAuthorization`, containing `amount`, `relayer`, and `deadline`.
- Allows `relayer` to be `address(0)`, meaning any relayer may submit the facilitator authorization.
- Binds the facilitator authorization to the payer authorization, witness hash, payer signature hash, amount, relayer, and deadline.
- Uses EOA secp256k1 recovery for the facilitator signature. EIP-1271 contract signatures are not supported for this facilitator authorization path.

Unless explicitly noted, this guide describes the contract interface exposed by these deployed proxies, not the upstream x402 Foundation ABI.

## 3. Which Contract to Use

Use `x402ExactPermit2Proxy` when the payer authorizes one fixed amount.

- Standard call: `settle`
- With optional EIP-2612 Permit2 approval: `settleWithPermit`
- Settlement amount: always `permit.permitted.amount`
- Caller: any address can submit a valid payer authorization

Use `x402UptoPermit2Proxy` when the payer authorizes a maximum amount and the facilitator chooses the final amount.

- Standard call: `settle`
- With optional EIP-2612 Permit2 approval: `settleWithPermit`
- With relayer submission: `settleWithFacilitatorSignature`
- With relayer submission and optional EIP-2612 approval: `settleWithPermitAndFacilitatorSignature`
- Settlement amount: any non-zero amount up to `permit.permitted.amount`
- Caller: the facilitator for direct settlement, or a relayer with a facilitator signature

## 4. Contract Addresses

Use the proxy address for the chain you are integrating with.

| Chain | Contract | Address |
| --- | --- | --- |
| X Layer | `x402ExactPermit2Proxy` | `0x402085c248eea27d92e8b30b2c58ed07f9e20001` |
| X Layer | `x402UptoPermit2Proxy` | `0x4020e7393B728A3939659E5732F87fdd8e680002` |

The payer's Permit2 signature must authorize the selected proxy address as the Permit2 spender.

## 5. Supported Features

Both proxies support:

- Permit2 witness transfer
- Recipient binding through `witness.to`
- Earliest settlement time through `witness.validAfter`
- Optional EIP-2612 helper for approving Permit2
- Permit2 nonce replay protection
- Non-custodial token transfer from payer to recipient

`x402ExactPermit2Proxy` additionally provides:

- Fixed amount settlement
- Permissionless transaction submission by any caller with a valid payer signature

`x402UptoPermit2Proxy` additionally provides:

- Partial amount settlement
- Facilitator binding through `witness.facilitator`
- Relayer submission with facilitator EIP-712 authorization

## 6. Data Structures

### 6.1 Permit2 Payment Authorization

All settlement functions use Permit2 `PermitTransferFrom`:

```text
struct TokenPermissions {
    address token;
    uint256 amount;
}

struct PermitTransferFrom {
    TokenPermissions permitted;
    uint256 nonce;
    uint256 deadline;
}
```

Fields:

- `permitted.token`: ERC20 token to pay
- `permitted.amount`: exact amount for exact mode, maximum amount for up-to mode
- `nonce`: Permit2 nonce chosen by the payer
- `deadline`: last timestamp when Permit2 accepts the payer signature

### 6.2 Exact Payment Witness

Use this witness with `x402ExactPermit2Proxy`:

```text
struct Witness {
    address to;
    uint256 validAfter;
}
```

Fields:

- `to`: payment recipient
- `validAfter`: earliest timestamp when the payment can be settled

### 6.3 Up-to Payment Witness

Use this witness with `x402UptoPermit2Proxy`:

```text
struct Witness {
    address to;
    address facilitator;
    uint256 validAfter;
}
```

Fields:

- `to`: payment recipient
- `facilitator`: address allowed to choose the final settlement amount
- `validAfter`: earliest timestamp when the payment can be settled

### 6.4 Optional EIP-2612 Approval

Use this only with `settleWithPermit` variants:

```text
struct EIP2612Permit {
    uint256 value;
    uint256 deadline;
    bytes32 r;
    bytes32 s;
    uint8 v;
}
```

Fields:

- `value`: approval amount for Permit2. Must equal `permit.permitted.amount`
- `deadline`: EIP-2612 permit deadline
- `r`, `s`, `v`: EIP-2612 signature values

This helper is useful when the token supports EIP-2612 and the payer has not approved Permit2 yet. If the EIP-2612 call fails, the proxy emits a failure event and continues settlement. Settlement still succeeds if Permit2 already has sufficient allowance.

### 6.5 Relayer Authorization

Use this only with `x402UptoPermit2Proxy` relayer functions:

```text
struct FacilitatorAuthorization {
    uint256 amount;
    address relayer;
    uint256 deadline;
}
```

Fields:

- `amount`: final settlement amount approved by the facilitator
- `relayer`: address allowed to submit the transaction. Use `address(0)` to allow any relayer
- `deadline`: last timestamp when this facilitator authorization is valid

## 7. Signing Requirements

### 7.1 Payer Signature

The payer signs the Permit2 payment authorization with witness data.

For exact payments, the witness type is:

```text
Witness(address to,uint256 validAfter)
```

Full Permit2 witness type string:

```text
Witness witness)TokenPermissions(address token,uint256 amount)Witness(address to,uint256 validAfter)
```

For up-to payments, the witness type is:

```text
Witness(address to,address facilitator,uint256 validAfter)
```

Full Permit2 witness type string:

```text
Witness witness)TokenPermissions(address token,uint256 amount)Witness(address to,address facilitator,uint256 validAfter)
```

The payer signature must be generated for the selected proxy contract as Permit2 spender.

### 7.2 Facilitator Signature for Relayers

For relayed up-to payments, the facilitator signs this EIP-712 struct:

```text
FacilitatorAuthorization(
    address owner,
    address token,
    uint256 permittedAmount,
    uint256 permitNonce,
    uint256 permitDeadline,
    bytes32 witnessHash,
    bytes32 userSignatureHash,
    uint256 amount,
    address relayer,
    uint256 deadline
)
```

EIP-712 domain:

- `name`: `x402 Upto Permit2 Proxy`
- `version`: `1`
- `chainId`: current chain ID
- `verifyingContract`: `x402UptoPermit2Proxy` address

The facilitator signature must recover to `witness.facilitator`. Relayed facilitator signatures support EOA secp256k1 signatures and do not support EIP-1271 contract signatures.

## 8. Integration Flows

### 8.1 Exact Amount Payment

Use this flow when the final payment amount is already known.

```text
proxy.settle(
    permit,
    owner,
    witness,
    payerSignature
);
```

Rules:

- Settlement amount is always `permit.permitted.amount`
- Any caller can submit the transaction
- The caller cannot change the recipient because `witness.to` is signed by the payer

### 8.2 Exact Amount Payment with EIP-2612

Use this flow when the payer also provides an EIP-2612 permit for approving Permit2.

```text
proxy.settleWithPermit(
    permit2612,
    permit,
    owner,
    witness,
    payerSignature
);
```

Rules:

- Settlement amount is always `permit.permitted.amount`
- `permit2612.value` must equal `permit.permitted.amount`
- Settlement can still succeed if the EIP-2612 call fails and Permit2 already has sufficient allowance

### 8.3 Up-to Amount Payment

Use this flow when the payer signs a maximum amount and the facilitator chooses the final amount.

```text
proxy.settle(
    permit,
    amount,
    owner,
    witness,
    payerSignature
);
```

Rules:

- `amount` must be greater than zero
- `amount` must be less than or equal to `permit.permitted.amount`
- `msg.sender` must equal `witness.facilitator`
- Recipient is always `witness.to`

### 8.4 Up-to Amount Payment with EIP-2612

```text
proxy.settleWithPermit(
    permit2612,
    permit,
    amount,
    owner,
    witness,
    payerSignature
);
```

Rules:

- Same settlement rules as up-to amount payment
- `permit2612.value` must equal `permit.permitted.amount`
- Settlement can still succeed if the EIP-2612 call fails and Permit2 already has sufficient allowance

### 8.5 Relayed Up-to Amount Payment

Use this flow when a relayer submits the transaction, but the facilitator still controls the final amount.

```text
proxy.settleWithFacilitatorSignature(
    permit,
    amount,
    owner,
    witness,
    payerSignature,
    facilitatorAuthorization,
    facilitatorSignature
);
```

Rules:

- `amount` must be greater than zero
- `amount` must be less than or equal to `permit.permitted.amount`
- `amount` must match `facilitatorAuthorization.amount`
- `msg.sender` must match `facilitatorAuthorization.relayer`, unless it is `address(0)`
- Current timestamp must be less than or equal to `facilitatorAuthorization.deadline`
- `facilitatorSignature` must recover to `witness.facilitator`

### 8.6 Relayed Up-to Amount Payment with EIP-2612

```text
proxy.settleWithPermitAndFacilitatorSignature(
    permit2612,
    permit,
    amount,
    owner,
    witness,
    payerSignature,
    facilitatorAuthorization,
    facilitatorSignature
);
```

Rules:

- Same settlement rules as relayed up-to amount payment
- `permit2612.value` must equal `permit.permitted.amount`
- Settlement can still succeed if the EIP-2612 call fails and Permit2 already has sufficient allowance

## 9. Events

Settlement events:

- `Settled()`: emitted by `settle`
- `SettledWithPermit()`: emitted by `settleWithPermit`
- `SettledByRelayer(address relayer, address facilitator)`: emitted by `settleWithFacilitatorSignature`
- `SettledWithPermitByRelayer(address relayer, address facilitator)`: emitted by `settleWithPermitAndFacilitatorSignature`

EIP-2612 permit failure events:

- `EIP2612PermitFailedWithReason(address token, address owner, string reason)`
- `EIP2612PermitFailedWithPanic(address token, address owner, uint256 errorCode)`
- `EIP2612PermitFailedWithData(address token, address owner, bytes data)`

These events mean the optional EIP-2612 approval attempt failed. They do not necessarily mean the payment settlement failed.

## 10. Common Reverts

- `InvalidDestination()`: `witness.to` is zero
- `PaymentTooEarly()`: current timestamp is before `witness.validAfter`
- `InvalidOwner()`: `owner` is zero
- `InvalidAmount()`: settlement amount is zero
- `Permit2612AmountMismatch()`: `permit2612.value` does not equal `permit.permitted.amount`
- `UnauthorizedFacilitator()`: direct up-to settlement was not submitted by `witness.facilitator`
- `AmountExceedsPermitted()`: up-to settlement amount exceeds `permit.permitted.amount`
- `FacilitatorAmountMismatch()`: relayed amount does not match facilitator authorization
- `FacilitatorAuthorizationExpired()`: facilitator authorization deadline has passed
- `UnauthorizedRelayer()`: caller is not the authorized relayer
- `InvalidFacilitatorSignature()`: facilitator signature is invalid

## 11. Integration Checklist

1. Select exact proxy or up-to proxy based on payment semantics.
2. Build Permit2 `PermitTransferFrom` with token, amount, nonce, and deadline.
3. Build the correct witness for the selected proxy.
4. Ask the payer to sign the Permit2 witness authorization for the selected proxy address.
5. For up-to direct settlement, submit from `witness.facilitator`.
6. For relayed up-to settlement, collect facilitator EIP-712 authorization and signature.
7. If using EIP-2612, ensure `permit2612.value` equals `permit.permitted.amount`.
8. Submit the matching settlement function.

## 12. Security Notes

- Recipient address is included in the payer's signed witness.
- Exact proxy transfers the exact signed amount.
- Up-to proxy never transfers more than the signed maximum.
- Permit2 nonce consumption prevents replay of the payer authorization.
- Relayed settlement still consumes the same Permit2 nonce, so the payment can only settle once.
- Tokens transfer from payer to recipient through Permit2. The proxy does not intentionally hold tokens.

## 13. License

MIT
