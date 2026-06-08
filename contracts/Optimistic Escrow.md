# Optimistic Escrow Contracts Integration Guide

## 1. Overview

The Optimistic Escrow contracts provide an on-chain escrow payment layer for client-provider workflows.

A client creates an order and locks funds in escrow. A provider delivers work, can optionally redeem client-signed vouchers for incremental payment, and later submits completion. The client may confirm completion, dispute within the review window, or recover funds through timeout and termination paths. An independent arbitrator resolves disputed orders.

The key integration guarantees are:

- Funds are held by the escrow contract until released by explicit state-machine rules.
- The payment receiver is fixed at order creation. If `receiver` is zero, the provider becomes the receiver.
- Vouchers are cumulative and signed by the client, so the provider cannot settle more than the client authorized.
- Each order has independent time windows for submission, dispute, arbitration, and termination.
- Intent signatures allow relayers to submit transactions without changing the actor authorized by the signature.
- ERC-3009 support allows approve-free order creation for compatible tokens such as USDC-style tokens.

## 2. Which Entry Point to Use

Use `createOrder` when:

- The client submits the transaction directly.
- The client can pre-approve ERC-20 funds to the escrow, or the order uses the chain's native token.

Use `createOrderWithIntent` when:

- A relayer creates an ERC-20 order on behalf of the client.
- The client signs an escrow-level EIP-712 intent.
- The client has approved the escrow for the order amount.

Use `createOrderWithAuthorization` or `createOrderWithAuthorizationVRS` when:

- The token supports ERC-3009 `receiveWithAuthorization`.
- The client wants approve-free ERC-20 order creation.
- The ERC-3009 authorization uses `orderId` as the token-level nonce.

## 3. Contract Addresses

Use the deployed escrow address for the target chain.

| Chain | Contract | Address |
| --- | --- | --- |
| X Layer | `OptimisticEscrowWith3009` | `0x00E5c0051cD65f261720E0Bdcf459e136552DBf5` |

Before using any deployment, check:

```text
DOMAIN_SEPARATOR()
eip712Domain()
NATIVE_TOKEN()
```

EIP-712 signatures are bound to `chainId` and `verifyingContract`, so signatures for one deployment cannot be replayed on another deployment.

## 4. Supported Features

The deployed escrow supports:

- ERC-20 escrow through `transferFrom`.
- Native-token escrow through `NATIVE_TOKEN = 0xEeeeeEeeeEeEeeEeEeEeeEEEeeeeEeeeeeeeEEeE`.
- Client-signed EIP-712 vouchers for cumulative incremental settlement.
- EIP-1271 smart contract wallet signatures for vouchers and intents.
- Relayer-submitted EIP-712 intents for every core action.
- Optional hooks on every core action.
- Permissionless timeout refunds where the refund destination remains the client.
- Fee-on-transfer token rejection by checking actual received balance.
- `createOrderWithAuthorization` using ERC-3009 bytes signatures.
- `createOrderWithAuthorizationVRS` using legacy ERC-3009 `v,r,s` signatures.
- ERC-3009 nonce derivation from `orderId`.

Native-token orders are not supported by `createOrderWithIntent` or ERC-3009 creation functions.

## 5. Data Structures

### 5.1 CreateOrderParams

```text
struct CreateOrderParams {
    address provider;
    address receiver;
    address arbitrator;
    address token;
    uint256 amount;
    uint64 submitWindow;
    uint64 disputeWindow;
    uint64 arbitrationWindow;
    uint64 terminationWindow;
    address hook;
    bytes hookData;
    bytes32 salt;
}
```

Fields:

- `provider`: service provider. Must be non-zero and different from the client.
- `receiver`: payment recipient. If zero, the contract stores `provider` as receiver.
- `arbitrator`: independent dispute resolver. Must be non-zero and different from client, provider, and receiver.
- `token`: ERC-20 token address, or the native-token sentinel. Must not be zero.
- `amount`: total order amount. Must be greater than zero.
- `submitWindow`: provider delivery window from `createdAt`. Must be greater than zero.
- `disputeWindow`: client review window from `submittedAt`. Must be greater than zero.
- `arbitrationWindow`: arbitrator ruling window from `disputedAt`. Must be greater than zero.
- `terminationWindow`: provider grace period from `terminationRequestedAt`. Must be greater than zero.
- `hook`: optional hook contract. If non-zero, it must support `IPaymentHook` through ERC-165.
- `hookData`: opaque creation data passed to the hook.
- `salt`: caller-chosen uniqueness value. Use a fresh salt for each otherwise-identical order.

### 5.2 Order

```text
struct Order {
    OrderStatus status;
    address client;
    address provider;
    address receiver;
    address arbitrator;
    address hook;
    address token;
    uint256 amount;
    uint256 settledAmount;
    uint64 createdAt;
    uint64 submittedAt;
    uint64 disputedAt;
    uint64 terminationRequestedAt;
    uint64 submitWindow;
    uint64 disputeWindow;
    uint64 arbitrationWindow;
    uint64 terminationWindow;
}
```

`settledAmount` is cumulative. The remaining amount is `amount - settledAmount`.

### 5.3 Order Status

```text
enum OrderStatus {
    Created,
    Submitted,
    Disputing,
    PendingTermination,
    Completed,
    Refunded
}
```

`Completed` and `Refunded` are terminal states.

### 5.4 Voucher

Vouchers are EIP-712 signed by the order client:

```text
Voucher(bytes32 orderId,uint256 cumulativeAmount)
```

Fields:

- `orderId`: deterministic order ID.
- `cumulativeAmount`: total amount the client authorizes as settled after this voucher. It must increase monotonically and cannot exceed `order.amount`.

The provider submits the voucher to:

```text
settle(orderId, cumulativeAmount, voucherSig, actionData)
settleWithIntent(orderId, cumulativeAmount, voucherSig, actionData, signer, nonce, deadline, intentSig)
```

### 5.5 Intent Authorization

Each intent contains:

- `signer`: actor being represented by the relayer.
- `nonce`: unique `bytes32` value in the signer's nonce space.
- `deadline`: last valid timestamp.
- Action-specific fields, including `actionDataHash = keccak256(actionData)` where applicable.

Used nonces are tracked by:

```text
intentNonceUsed(address signer, bytes32 nonce) -> bool
```

## 6. Deterministic Order ID

The order ID is:

```text
orderId = keccak256(abi.encode(
    client,
    params.provider,
    params.receiver,
    params.arbitrator,
    params.token,
    params.amount,
    params.submitWindow,
    params.disputeWindow,
    params.arbitrationWindow,
    params.terminationWindow,
    params.hook,
    keccak256(params.hookData),
    params.salt,
    block.chainid,
    address(this)
))
```

Important integration details:

- `params.receiver` is hashed exactly as provided. If it is zero, the stored order receiver becomes `provider`, but the order ID still contains zero.
- `hookData` is hashed before inclusion.
- `chainId` and escrow contract address are included.
- Reusing the same parameters and salt on the same deployment will collide and revert with `OrderAlreadyExists()`.
- For ERC-3009 creation, this same `orderId` is used as the ERC-3009 authorization nonce.

Use the formula above exactly when computing `orderId` off-chain.

## 7. Signing Requirements

### 7.1 EIP-712 Domain

Both voucher and intent signatures use:

```text
EIP712Domain(
    string name,
    string version,
    uint256 chainId,
    address verifyingContract
)
```

Domain values:

- `name`: `OptimisticEscrow`
- `version`: `1`
- `chainId`: target chain ID
- `verifyingContract`: deployed escrow contract address

### 7.2 Voucher Signature

Type:

```text
Voucher(bytes32 orderId,uint256 cumulativeAmount)
```

The recovered signer must be `order.client`. EOAs and ERC-1271 contract wallets are supported through OpenZeppelin `SignatureChecker`.

### 7.3 Intent Signatures

Use the exact type strings below:

```text
CreateOrderIntent(address signer,bytes32 orderId,bytes32 nonce,uint256 deadline)
RequestTerminationIntent(address signer,bytes32 orderId,bytes32 actionDataHash,bytes32 nonce,uint256 deadline)
RefundIntent(address signer,bytes32 orderId,bytes32 actionDataHash,bytes32 nonce,uint256 deadline)
SettleIntent(address signer,bytes32 orderId,uint256 cumulativeAmount,bytes32 voucherSigHash,bytes32 actionDataHash,bytes32 nonce,uint256 deadline)
SubmitIntent(address signer,bytes32 orderId,bytes32 actionDataHash,bytes32 nonce,uint256 deadline)
CompleteIntent(address signer,bytes32 orderId,bytes32 actionDataHash,bytes32 nonce,uint256 deadline)
DisputeIntent(address signer,bytes32 orderId,bytes32 actionDataHash,bytes32 nonce,uint256 deadline)
RejectTerminationIntent(address signer,bytes32 orderId,bytes32 actionDataHash,bytes32 nonce,uint256 deadline)
```

Rules:

- The signature must validate for `signer`.
- `block.timestamp` must be less than or equal to `deadline`.
- `nonce` must not already be used for `signer`.
- `actionDataHash` must equal `keccak256(actionData)` supplied in the relayed call.
- `SettleIntent` additionally binds `cumulativeAmount` and `keccak256(voucherSig)`.
- `CreateOrderIntent` binds the precomputed `orderId`; the relayer cannot change order parameters without invalidating the signature.
- EOAs and ERC-1271 contract wallets are supported.

### 7.4 ERC-3009 Authorization

For `OptimisticEscrowWith3009`, the client signs the token's ERC-3009 `receiveWithAuthorization` message with:

```text
from = client
to = escrow contract
value = params.amount
validAfter = chosen lower timestamp bound
validBefore = chosen upper timestamp bound
nonce = orderId
```

Call one of:

```text
createOrderWithAuthorization(params, from, validAfter, validBefore, signature)
createOrderWithAuthorizationVRS(params, from, validAfter, validBefore, v, r, s)
```

The ERC-3009 token contract performs the authorization verification and nonce consumption. The escrow contract then verifies the exact amount was received.

## 8. Integration Flows

### 8.1 Standard ERC-20 Order

Use this flow when the client can approve the escrow contract.

```text
1. Client approves escrow for params.amount.
2. Client calls createOrder(params).
3. Contract transfers params.amount from client into escrow.
4. Contract emits OrderCreated(orderId, client, provider).
```

Rules:

- `msg.sender` becomes the order client.
- `msg.value` must be zero for ERC-20 orders.
- Fee-on-transfer tokens are rejected.

### 8.2 Native-Token Order

Use the native-token sentinel as `params.token`:

```text
0xEeeeeEeeeEeEeeEeEeEeeEEEeeeeEeeeeeeeEEeE
```

Call:

```text
createOrder(params) payable
```

Rules:

- `msg.value` must equal `params.amount`.
- Native token orders cannot be created through `createOrderWithIntent` or ERC-3009 functions.
- Native-token releases use low-level `call`; receivers must be able to accept the chain's native token.

### 8.3 Relayed Order Creation

Use this flow when a relayer creates an ERC-20 order on behalf of the client.

```text
createOrderWithIntent(params, signer, nonce, deadline, sig)
```

Rules:

- `signer` becomes the order client.
- `params.token` must not be `NATIVE_TOKEN`.
- `signer` must have approved the escrow contract for `params.amount`.
- The intent signature binds `signer`, `orderId`, `nonce`, and `deadline`.

### 8.4 ERC-3009 Approve-Free Order Creation

Use this flow for compatible ERC-20 tokens.

```text
createOrderWithAuthorization(params, from, validAfter, validBefore, signature)
```

or:

```text
createOrderWithAuthorizationVRS(params, from, validAfter, validBefore, v, r, s)
```

Rules:

- `from` becomes the order client.
- `params.token` must be an ERC-3009 token and must not be `NATIVE_TOKEN`.
- ERC-3009 `nonce` must be the expected `orderId`.
- ERC-3009 `to` must be the escrow contract.

### 8.5 Voucher Incremental Settlement

Use this flow when the client wants to release partial payment before final completion.

```text
settle(orderId, cumulativeAmount, voucherSig, actionData)
```

Rules:

- Caller must be `order.provider`.
- Order status must be `Created` or `PendingTermination`.
- In `Created`, current time must not exceed `createdAt + submitWindow`.
- In `PendingTermination`, current time must not exceed `terminationRequestedAt + terminationWindow`.
- `cumulativeAmount` must be greater than `settledAmount`.
- `cumulativeAmount` must be less than or equal to `amount`.
- Voucher signer must be the order client.
- The released amount is `cumulativeAmount - settledAmount`.
- Settlement does not close the order.

For relayed settlement, the provider signs `SettleIntent` and a relayer calls:

```text
settleWithIntent(orderId, cumulativeAmount, voucherSig, actionData, provider, nonce, deadline, intentSig)
```

### 8.6 Optimistic Completion

Normal completion flow:

```text
submit(orderId, actionData)
complete(orderId, actionData)
```

Rules:

- `submit` caller must be provider.
- `submit` is allowed from `Created` before `submitWindow` expires.
- `submit` is also allowed from `PendingTermination` before both `terminationWindow` and `submitWindow` expire.
- `submit` transitions the order to `Submitted` and starts `disputeWindow`.
- The client can call `complete` immediately in `Submitted`.
- The provider can call `complete` after `submittedAt + disputeWindow`.
- `complete` releases `amount - settledAmount` to `receiver` and sets status to `Completed`.

### 8.7 Dispute and Arbitration

Client dispute flow:

```text
dispute(orderId, actionData)
```

Rules:

- Caller must be client.
- Status must be `Submitted`.
- Current time must not exceed `submittedAt + disputeWindow`.
- Status becomes `Disputing`.

Arbitrator actions during `Disputing`:

- `complete(orderId, actionData)`: arbitrator rules for provider; remaining funds go to receiver.
- `refund(orderId, actionData)`: arbitrator rules for client; remaining funds go to client.

If `disputedAt + arbitrationWindow` expires, anyone can call `refund`. Funds still go to the client.

### 8.8 Client Termination

Client requests termination:

```text
requestTermination(orderId, actionData)
```

Rules:

- Caller must be client.
- Status must be `Created`.
- If `submitWindow` has already expired, use `refund` instead.
- Status becomes `PendingTermination`.

Provider responses:

- `rejectTermination(orderId, actionData)`: provider rejects within `terminationWindow`, status returns to `Created`.
- `settle(...)`: provider may still redeem valid vouchers within `terminationWindow`.
- `submit(...)`: provider may submit completion if both `terminationWindow` and original `submitWindow` are still open.

If `terminationWindow` expires, anyone can call `refund`. Funds still go to the client.

### 8.9 Timeout Refunds and Provider Forfeit

`refund(orderId, actionData)` is allowed in these cases:

- `Created` and `createdAt + submitWindow` has expired: any caller.
- `PendingTermination` and `terminationRequestedAt + terminationWindow` has expired: any caller.
- `Disputing` and `disputedAt + arbitrationWindow` has expired: any caller.
- `Disputing` and caller is arbitrator.
- Any non-terminal status and caller is provider, as voluntary forfeit.

Refund always sends `amount - settledAmount` to the client.

## 9. Hook Integration

Hooks implement:

```text
beforeAction(bytes32 orderId, bytes4 selector, bytes data)
afterAction(bytes32 orderId, bytes4 selector, bytes data)
```

If `params.hook` is non-zero, `createOrder` checks ERC-165 support for `IPaymentHook`. Every later action calls the configured hook; hook reverts bubble up and revert the whole action.

Hook data payloads:

- `createOrder`: `abi.encode(address client, bytes hookData)`
- `requestTermination`: `abi.encode(address actor, bytes actionData)`
- `submit`: `abi.encode(address actor, bytes actionData)`
- `dispute`: `abi.encode(address actor, bytes actionData)`
- `rejectTermination`: `abi.encode(address actor, bytes actionData)`
- `settle`: `abi.encode(address provider, uint256 delta, bytes actionData)`
- `complete`: `abi.encode(address actor, uint256 remaining, bytes actionData)`
- `refund`: `abi.encode(address actor, uint256 refundAmount, bytes actionData)`

Important hook notes:

- `beforeAction` for `createOrder` runs before the `Order` struct is stored. Do not read `getOrder(orderId)` in that callback.
- Use `afterAction` for `createOrder` if the hook needs persisted order data.
- If a hook is also the receiver, funds are transferred to the hook before `afterAction` on `settle` or `complete`.
- Hooks should be immutable or tightly governed. A hook that reverts can lock all paths that depend on it.

## 10. Events

Core events:

- `OrderCreated(bytes32 indexed orderId, address indexed client, address indexed provider)`
- `TerminationRequested(bytes32 indexed orderId)`
- `Settled(bytes32 indexed orderId, uint256 cumulativeAmount, uint256 delta)`
- `Submitted(bytes32 indexed orderId)`
- `Completed(bytes32 indexed orderId, address indexed operator)`
- `Refunded(bytes32 indexed orderId, address indexed operator)`
- `Disputed(bytes32 indexed orderId)`
- `TerminationRejected(bytes32 indexed orderId)`
- `IntentExecuted(address indexed signer, bytes32 indexed nonce)`

`operator` is the actor whose role authorized the action, not necessarily the transaction sender when using intent relay.

## 11. Common Reverts

Creation:

- `InvalidClient()`: client is zero.
- `InvalidProvider()`: provider is zero.
- `ClientEqualsProvider()`: client and provider are the same.
- `InvalidReceiver()`: receiver resolves to the escrow contract.
- `InvalidArbitrator()`: arbitrator is zero or not independent from client, provider, or receiver.
- `InvalidToken()`: token is zero.
- `ZeroAmount()`: amount is zero.
- `ZeroSubmitWindow()`, `ZeroDisputeWindow()`, `ZeroArbitrationWindow()`, `ZeroTerminationWindow()`: a required window is zero.
- `InvalidHook()`: hook does not support `IPaymentHook`.
- `MsgValueMismatch()`: native value does not match token mode or amount.
- `FeeOnTransferNotSupported()`: actual received ERC-20 amount differs from `params.amount`.
- `OrderAlreadyExists()`: deterministic order ID already exists.

Role and state:

- `OnlyClient()`: caller or signer must be client.
- `OnlyProvider()`: caller or signer must be provider.
- `Unauthorized()`: caller is not authorized for the action.
- `InvalidStatus()`: action is not valid for current status.
- `OrderNotFound()`: order does not exist for refund.

Timing:

- `SubmitWindowExpired()`: provider action exceeded submit window.
- `UseRefundInstead()`: client requested termination after submit window expiry.
- `TerminationWindowExpired()`: pending termination grace period expired.
- `DisputeWindowExpired()`: client tried to dispute too late.
- `DisputeWindowNotElapsed()`: provider tried to complete before dispute window elapsed.
- `ArbitrationWindowExpired()`: arbitrator tried to complete too late.
- `SubmitWindowNotExpired()`, `TerminationWindowNotExpired()`, `ArbitrationPending()`: timeout refund is not yet available.

Settlement:

- `InvalidVoucherSignature()`: voucher is not signed by the client.
- `NoNewSettlement()`: cumulative voucher amount is not greater than current settled amount.
- `ExceedsAmount()`: cumulative voucher amount exceeds order amount.

Intent:

- `IntentExpired()`: current time exceeds intent deadline.
- `IntentNonceUsed()`: signer nonce was already consumed.
- `InvalidIntentSignature()`: signature does not validate for signer and action data.
- `NativeTokenNotSupported()`: unsupported native-token path for intent or ERC-3009 creation.

Refund and transfers:

- `RefundFromTerminalStatus()`: refund attempted after completion or refund.
- `RefundNotAllowed()`: no refund path for current state and actor.
- `NativeTransferFailed()`: native-token transfer failed.

## 12. Integration Checklist

1. Use the X Layer `OptimisticEscrowWith3009` address.
2. Confirm chain ID, `DOMAIN_SEPARATOR()`, and `eip712Domain()`.
3. Build `CreateOrderParams` and choose a fresh `salt`.
4. Compute `orderId` exactly as the contract does.
5. For ERC-20 `createOrder`, collect client approval first.
6. For native `createOrder`, set `params.token = NATIVE_TOKEN` and send `msg.value = params.amount`.
7. For `createOrderWithIntent`, collect client EIP-712 intent signature and ensure ERC-20 approval exists.
8. For ERC-3009 creation, collect token authorization with `to = escrow` and `nonce = orderId`.
9. If using vouchers, have the client sign cumulative amounts under the escrow EIP-712 domain.
10. If using hooks, verify ERC-165 support and review revert, upgrade, gas, and receiver behavior.
11. Monitor `OrderCreated`, `Settled`, `Submitted`, `Disputed`, `Completed`, `Refunded`, and `IntentExecuted`.
12. Treat timeout refunds as permissionless execution where the destination remains fixed by the order.

## 13. Security Notes

- Client and provider must agree on order parameters before funds are locked.
- The arbitrator must be independent and operational during `arbitrationWindow`.
- Long time windows increase fund-lock and token blacklist/freeze risk.
- Vouchers are cumulative, not deltas. Signing a lower cumulative amount after a higher one will not reduce settled funds.
- Settled voucher amounts are final. Disputes and refunds only apply to `amount - settledAmount`.
- Relayers cannot change signed intent fields without invalidating the signature, but they can choose whether and when to submit before deadline.
- Use unique intent nonces. A consumed nonce cannot be reused for that signer.
- Fee-on-transfer and rebasing behavior can break accounting assumptions; fee-on-transfer deposits are explicitly rejected.
- Hook contracts are part of the trust surface. A reverting hook can block settlement, completion, and refund.
- Native-token receivers must be able to accept the chain's native token.

## 14. License

MIT
