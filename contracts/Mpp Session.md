# EVM Payment Channel Integration Guide

## 1. Overview

The `EvmPaymentChannel` contract lets integrators run escrow-backed EVM
streaming payment channels for the `session` intent of the MPP
Multi-method Payment HTTP authentication scheme.

A payer deposits ERC-20 tokens into a channel. During the session, the payer
or an authorized signer issues off-chain EIP-712 vouchers that authorize a
cumulative gross settlement amount. The payee can settle the latest voucher
during the session, or close the channel with an optional final voucher.

The key integration guarantee is that payee-side payouts are bounded by valid
channel vouchers. Unspent escrow balance is refundable only to the payer,
either when the payee cooperatively closes the channel or after the payer's
unilateral close grace period.

## 2. Reference Model and Local Extensions

This contract package is based on Tempo's `TempoStreamChannel` reference
model and extended for the MPP session flow.

This implementation adds:

- Ratio-based split recipients, enforced on-chain at settle and close time.
- EIP-3009 `openWithAuthorization` and `topUpWithAuthorization` flows so a
  server or relayer can submit payer-funded deposits.
- Deterministic EIP-3009 nonce derivation to prevent relayers from mutating
  signed open or top-up parameters.
- EOA and ERC-1271 signatures for vouchers and payee relayer authorizations
  through OpenZeppelin `SignatureChecker`.
- Canonical low-s ECDSA enforcement on all EOA signature paths.
- `authorizedSigner` restrictions: it cannot equal payer, payee, token, or
  escrow.
- Relayer-submittable payee flows through `settleWithAuthorization` and
  `closeWithAuthorization`.
- EIP-712 domain name: `EVM Payment Channel`.

Unless explicitly noted, this guide describes the contract interface exposed
by this package.

## 3. Which Entry Point to Use

Use `open` when the payer submits the channel creation transaction.

- Funding method: ERC-20 `transferFrom`
- Required token action: payer must approve the escrow before calling
- Caller: payer
- Payer recorded in channel: `msg.sender`

Use `openWithAuthorization` when a server or relayer submits the channel
creation transaction.

- Funding method: EIP-3009 `receiveWithAuthorization`
- Required token action: payer signs a token authorization for the escrow
- Caller: any address
- Payer recorded in channel: `from`

Use `settle` when the payee submits settlement directly.

- Caller: channel payee
- Signature required: voucher from payer or authorized signer
- Settlement amount: `cumulativeAmount - channel.settled`, before split
  deductions

Use `settleWithAuthorization` when a relayer submits settlement for the
payee.

- Caller: any address
- Signatures required: payee authorization and voucher
- Replay protection: `(payee, channelId, nonce)`

Use `close` when the payee submits cooperative channel close directly.

- Caller: channel payee
- Signature required: voucher only if `cumulativeAmount > channel.settled`
- Result: final payout plus refund to payer

Use `closeWithAuthorization` when a relayer submits cooperative close for
the payee.

- Caller: any address
- Signatures required: payee authorization, and voucher only when advancing
  the settled amount
- Replay protection: `(payee, channelId, nonce)`

Use `requestClose` and `withdraw` when the payer needs unilateral exit.

- Caller: payer
- Grace period: `CLOSE_GRACE_PERIOD`, currently 15 minutes
- Result: refund of `deposit - settled` after the grace period

## 4. Contract Addresses

Use the deployed `EvmPaymentChannel` address for the target chain.

| Chain | `EvmPaymentChannel` |
| --- | --- |
| X Layer | `0x5E550002e64FaF79B41D89fE8439eEb1be66CE3b` |

The EIP-712 `verifyingContract` must be the escrow address on the target
chain.

State-changing calls use OpenZeppelin `ReentrancyGuardTransient`, so the
target chain must support EIP-1153 transient storage.

## 5. Supported Features

The escrow supports:

- ERC-20 escrow deposits through `transferFrom`.
- EIP-3009 deposits through USDC v2.2-style
  `receiveWithAuthorization(..., bytes signature)`.
- Cumulative voucher settlement.
- EOA and ERC-1271 voucher signatures.
- EOA and ERC-1271 payee authorization signatures for relayed settlement and
  close.
- Split recipient payouts in basis points.
- Payer top-ups that increase channel deposit.
- Payer unilateral close after a fixed grace period.
- Strict balance-delta checks on token transfers.
- Non-reentrant state-changing entry points.

## 6. Data Structures

### 6.1 Channel

```text
struct Channel {
    bool finalized;
    uint64 closeRequestedAt;
    address payer;
    address payee;
    address token;
    address authorizedSigner;
    uint128 deposit;
    uint128 settled;
    address[] splitRecipients;
    uint16[] splitBps;
}
```

Fields:

- `finalized`: true after cooperative close or unilateral withdraw.
- `closeRequestedAt`: timestamp when payer requested unilateral close, or
  zero when no close is pending.
- `payer`: owner of the escrowed funds and refund recipient.
- `payee`: main settlement recipient and direct settlement caller.
- `token`: ERC-20 held by the escrow.
- `authorizedSigner`: voucher signer. Use `address(0)` to make the payer the
  signer.
- `deposit`: total channel funding.
- `settled`: cumulative gross amount already settled before split deductions.
- `splitRecipients`: extra recipients paid from each settlement delta.
- `splitBps`: basis point weights parallel to `splitRecipients`.

### 6.2 Voucher

The payer or authorized signer signs this EIP-712 struct:

```text
Voucher(bytes32 channelId,uint128 cumulativeAmount)
```

Fields:

- `channelId`: target channel.
- `cumulativeAmount`: total gross amount authorized for the payee side before
  split deductions. This is cumulative, not a per-settlement delta.

### 6.3 Settle Authorization

The payee signs this EIP-712 struct for relayed settlement:

```text
SettleAuthorization(
    bytes32 channelId,
    uint128 cumulativeAmount,
    uint256 nonce,
    uint256 deadline
)
```

Fields:

- `channelId`: target channel.
- `cumulativeAmount`: cumulative gross amount the relayer may settle.
- `nonce`: payee-chosen replay protection value.
- `deadline`: last timestamp when the authorization is valid.

### 6.4 Close Authorization

The payee signs this EIP-712 struct for relayed cooperative close:

```text
CloseAuthorization(
    bytes32 channelId,
    uint128 cumulativeAmount,
    uint256 nonce,
    uint256 deadline
)
```

Fields are the same as `SettleAuthorization`.

### 6.5 Split Configuration

Splits are configured once during `open` or `openWithAuthorization`:

```text
address[] splitRecipients
uint16[] splitBps
```

Rules:

- Arrays must have the same length.
- Length must be at most `MAX_SPLIT_RECIPIENTS`, currently 10.
- Each recipient must be non-zero.
- Each bps value must be in `[1, 9999]`.
- Sum of all bps values must be less than `10_000`.
- Split recipients cannot be the payer, payee, token, or escrow.
- Splits are immutable after channel creation.

For each settlement delta, recipient `i` receives:

```text
floor(delta * splitBps[i] / 10_000)
```

The remainder goes to the payee. Rounding dust is per-settlement and is not
carried forward.

## 7. Signing Requirements

### 7.1 EIP-712 Domain

All escrow-level signatures use this domain:

```text
name: EVM Payment Channel
version: 1
chainId: current chain id
verifyingContract: EvmPaymentChannel address
```

The contract exposes:

- `domainSeparator()`
- `getVoucherDigest(channelId, cumulativeAmount)`
- `getSettleAuthorizationDigest(channelId, cumulativeAmount, nonce, deadline)`
- `getCloseAuthorizationDigest(channelId, cumulativeAmount, nonce, deadline)`

### 7.2 Voucher Signature

The expected voucher signer is:

- `channel.authorizedSigner` when it is non-zero.
- `channel.payer` when `channel.authorizedSigner == address(0)`.

Supported signer types:

- EOA: 65-byte `r || s || v` signature. Low-s is enforced.
- ERC-1271 contract: any signature accepted by
  `isValidSignature(hash, signature)`.

EIP-2098 compact 64-byte EOA signatures are not supported.

### 7.3 Payee Authorization Signature

`settleWithAuthorization` and `closeWithAuthorization` require a
`payeeSignature` that validates against `channel.payee`.

The payee may be:

- An EOA using a 65-byte low-s ECDSA signature.
- An ERC-1271 contract wallet.

On success, the contract consumes `payeeNonceUsed[payee][channelId][nonce]`.
The same nonce cannot be reused for the same payee and channel.

EIP-2098 compact 64-byte EOA signatures are not supported here either.

### 7.4 EIP-3009 Token Signature

`openWithAuthorization` and `topUpWithAuthorization` require the payer to
sign an EIP-3009 token authorization for:

- `from`: payer
- `to`: the escrow address
- `value`: deposit or additional deposit
- `validAfter`: token authorization start time
- `validBefore`: token authorization expiry time
- `nonce`: escrow-derived nonce

This is a token-level signature against the token contract's EIP-712 domain,
not the escrow's `EVM Payment Channel` domain.

This package targets the USDC v2.2 packed `bytes signature` overload.
Tokens without this overload are not supported by the `*WithAuthorization`
deposit paths.

## 8. Identifiers and Nonces

### 8.1 Channel ID

The channel id is:

```text
keccak256(
    abi.encode(payer, payee, token, salt, authorizedSigner, address(this), block.chainid)
)
```

Use `computeChannelId` to reproduce it off-chain or before opening.

### 8.2 Open Authorization Nonce

`openWithAuthorization` requires:

```text
keccak256(
    abi.encode(from, payee, token, salt, authorizedSigner, splitRecipients, splitBps)
)
```

Use `computeOpenAuthorizationNonce` to get the exact value the payer must
sign at the token level.

This binds every non-nonce open parameter, preventing a relayer from
changing the payee, token, signer, or split configuration while reusing the
payer's EIP-3009 signature.

### 8.3 Top-up Authorization Nonce

`topUpWithAuthorization` requires:

```text
keccak256(
    abi.encode(channelId, additionalDeposit, from, topUpSalt)
)
```

Use `computeTopUpAuthorizationNonce` to get the exact value.

`topUpSalt` lets the payer sign multiple top-ups with the same channel,
amount, and payer without token-level nonce collision.

## 9. Integration Flows

### 9.1 Open with ERC-20 Approval

```text
token.approve(escrow, deposit)

escrow.open(
    payee,
    token,
    deposit,
    salt,
    authorizedSigner,
    splitRecipients,
    splitBps
)
```

Rules:

- `msg.sender` becomes `payer`.
- `deposit` must be greater than zero.
- `token` must be a contract.
- `payee` must be non-zero, must not equal payer, and must not be the escrow.
- `authorizedSigner` must not equal payer, payee, token, or escrow.
- Use `address(0)` for `authorizedSigner` when payer should sign vouchers.

### 9.2 Open with EIP-3009

```text
nonce = escrow.computeOpenAuthorizationNonce(
    from,
    payee,
    token,
    salt,
    authorizedSigner,
    splitRecipients,
    splitBps
)

escrow.openWithAuthorization(
    payee,
    token,
    deposit,
    salt,
    authorizedSigner,
    from,
    validAfter,
    validBefore,
    nonce,
    signature,
    splitRecipients,
    splitBps
)
```

Rules:

- Any address can submit the transaction.
- `from` becomes the channel payer.
- The EIP-3009 token authorization must send funds to the escrow.
- `nonce` must match the escrow-derived open nonce.
- The amount actually credited to escrow must equal `deposit`.

### 9.3 Direct Settlement

```text
escrow.settle(
    channelId,
    cumulativeAmount,
    voucherSignature
)
```

Rules:

- Caller must be `channel.payee`.
- `cumulativeAmount` must be greater than `channel.settled`.
- `cumulativeAmount` must be less than or equal to `channel.deposit`.
- The voucher must be signed by payer or authorized signer.
- The paid delta is `cumulativeAmount - previousSettled`, before split
  deductions.

### 9.4 Relayed Settlement

```text
escrow.settleWithAuthorization(
    channelId,
    cumulativeAmount,
    nonce,
    deadline,
    payeeSignature,
    voucherSignature
)
```

Rules:

- Any address can submit the transaction.
- `payeeSignature` must validate against `channel.payee`.
- `voucherSignature` must validate against payer or authorized signer.
- `nonce` must be unused for `(payee, channelId)`.
- Current timestamp must be less than or equal to `deadline`.
- Settlement amount rules are the same as direct settlement.

### 9.5 Direct Top-up

```text
token.approve(escrow, additionalDeposit)

escrow.topUp(
    channelId,
    additionalDeposit
)
```

Rules:

- Caller must be channel payer.
- `additionalDeposit` must be greater than zero.
- New `deposit` must not overflow `uint128`.
- Any pending unilateral close request is cancelled.

### 9.6 EIP-3009 Top-up

```text
nonce = escrow.computeTopUpAuthorizationNonce(
    channelId,
    additionalDeposit,
    from,
    topUpSalt
)

escrow.topUpWithAuthorization(
    channelId,
    additionalDeposit,
    from,
    topUpSalt,
    validAfter,
    validBefore,
    nonce,
    signature
)
```

Rules:

- Any address can submit the transaction.
- `from` must equal channel payer.
- `nonce` must match the escrow-derived top-up nonce.
- The amount actually credited to escrow must equal `additionalDeposit`.
- Any pending unilateral close request is cancelled.

### 9.7 Direct Cooperative Close

```text
escrow.close(
    channelId,
    cumulativeAmount,
    voucherSignature
)
```

Rules:

- Caller must be `channel.payee`.
- If `cumulativeAmount > channel.settled`, a valid voucher is required.
- If `cumulativeAmount <= channel.settled`, voucher verification is skipped.
- Any unpaid final delta is distributed, before split deductions.
- `deposit - finalSettled` is refunded to payer.
- The channel is finalized.

### 9.8 Relayed Cooperative Close

```text
escrow.closeWithAuthorization(
    channelId,
    cumulativeAmount,
    nonce,
    deadline,
    payeeSignature,
    voucherSignature
)
```

Rules:

- Any address can submit the transaction.
- `payeeSignature` must validate against `channel.payee`.
- `nonce` must be unused for `(payee, channelId)`.
- Current timestamp must be less than or equal to `deadline`.
- Voucher and refund rules are the same as direct cooperative close.

### 9.9 Payer Unilateral Close

```text
escrow.requestClose(channelId)

// wait 15 minutes

escrow.withdraw(channelId)
```

Rules:

- Caller must be channel payer.
- The payee, or a relayer with valid payee authorization, can still settle or
  close during the grace period.
- `withdraw` succeeds only after `closeRequestedAt + CLOSE_GRACE_PERIOD`.
- `withdraw` refunds `deposit - settled` to payer and finalizes the channel.
- Any top-up cancels the pending close request.

## 10. Events

Channel lifecycle events:

```solidity
event ChannelOpened(
    bytes32 indexed channelId,
    address indexed payer,
    address indexed payee,
    address token,
    address authorizedSigner,
    bytes32 salt,
    uint256 deposit,
    bytes32 splitsHash
);

event TopUp(
    bytes32 indexed channelId,
    address indexed payer,
    address indexed payee,
    uint256 additionalDeposit,
    uint256 newDeposit
);

event CloseRequested(
    bytes32 indexed channelId,
    address indexed payer,
    address indexed payee,
    uint256 closeGraceEnd
);

event CloseRequestCancelled(
    bytes32 indexed channelId,
    address indexed payer,
    address indexed payee
);

event ChannelClosed(
    bytes32 indexed channelId,
    address indexed payer,
    address indexed payee,
    uint256 settledToPayee,
    uint256 refundedToPayer
);

event ChannelExpired(
    bytes32 indexed channelId,
    address indexed payer,
    address indexed payee
);
```

Payment events:

```solidity
event Settled(
    bytes32 indexed channelId,
    address indexed payer,
    address indexed payee,
    uint256 cumulativeAmount,
    uint256 deltaPaid,
    uint256 newSettled
);

event SplitPaid(
    bytes32 indexed channelId,
    address indexed recipient,
    uint16 bps,
    uint256 amount
);

event AuthorizedDeposit(
    bytes32 indexed channelId,
    address indexed submitter,
    bytes32 nonce,
    uint256 value
);
```

`splitsHash` is `keccak256(abi.encode(splitRecipients, splitBps))`, or
`bytes32(0)` when there are no splits. Indexers that need the full split
configuration should call `getChannel(channelId)`.

`Settled.deltaPaid` and `ChannelClosed.settledToPayee` are gross settlement
amounts before split deductions. `SplitPaid` reports split legs; the payee
receives the remainder. `close` and `closeWithAuthorization` do not emit a
`Settled` event for the final close delta.

## 11. Common Reverts

- `InvalidPayer()`: payer or EIP-3009 `from` is zero.
- `InvalidPayee()`: payee is zero, equals payer, or equals the escrow.
- `CloseInProgress()`: payer called `requestClose` while a close is already pending.
- `InvalidToken()`: token address has no code.
- `InvalidSignature()`: voucher or payee authorization signature is invalid.
- `InvalidAuthorizedSigner()`: authorized signer is payer, payee, token, or escrow.
- `ZeroDeposit()`: deposit or top-up amount is zero.
- `ChannelAlreadyExists()`: channel id already exists or was finalized before.
- `ChannelNotFound()`: channel id was never opened.
- `ChannelFinalized()`: channel is already terminal.
- `NotPayer()`: caller is not the recorded payer.
- `NotPayee()`: caller is not the recorded payee.
- `AmountExceedsDeposit()`: cumulative amount exceeds channel deposit.
- `AmountNotIncreasing()`: settlement cumulative amount does not exceed current settled amount.
- `DepositOverflow()`: top-up would overflow `uint128`.
- `CloseNotReady()`: unilateral close grace period has not passed.
- `InvalidSplits()`: split arrays, bps values, or recipients are invalid.
- `NonceMismatch()`: supplied EIP-3009 nonce does not match the escrow-derived nonce.
- `NonceAlreadyUsed()`: payee authorization nonce was already consumed.
- `AuthorizationExpired()`: payee authorization deadline has passed.
- `TransferAmountMismatch()`: observed token balance delta does not match the expected deposit, payout, or refund amount.
- `ReentrancyGuardReentrantCall()`: reentrant call into a non-reentrant entry point.

## 12. Integration Checklist

1. Select the deployed escrow address for the target chain.
2. Confirm the target chain supports EIP-1153 transient storage.
3. Configure EIP-712 domain with name `EVM Payment Channel`, version `1`,
   chain id, and escrow address.
4. Decide whether vouchers are signed by payer or a separate authorized signer.
5. Use `address(0)` for `authorizedSigner` when payer signs vouchers.
6. Validate split recipients and bps values before opening.
7. Open the channel with `open` or `openWithAuthorization`.
8. Track `channelId`, `deposit`, `settled`, `payer`, `payee`, token, signer,
   and split configuration.
9. Have the voucher signer sign cumulative gross
   `Voucher(channelId, cumulativeAmount)` values.
10. Settle with `settle`, or have the payee sign `SettleAuthorization` for relayed submission.
11. Top up with `topUp` or `topUpWithAuthorization` when the remaining
    escrow balance is insufficient.
12. Close cooperatively with `close` or `closeWithAuthorization`.
13. Use `requestClose` and `withdraw` only for payer unilateral exit.

## 13. Security Notes

- Voucher amounts are cumulative gross settlement amounts. Clients should
  treat older vouchers as stale after a higher amount is observed.
- Settlement cannot exceed `channel.deposit`.
- Payee cannot self-sign vouchers because `authorizedSigner == payee` is rejected.
- `authorizedSigner == payer` is rejected. Use `address(0)` for the payer-signer sentinel.
- ERC-1271 signatures are evaluated at call time. Key rotation, module
  changes, or account upgrades can invalidate previously issued vouchers.
- Split payouts are atomic. A reverting or blacklisted split recipient can
  block `settle` and `close`.
- Fee-on-transfer and rebasing tokens are not supported because the escrow
  checks exact balance deltas.
- A pre-signed EIP-3009 top-up can cancel a pending unilateral close if it
  is submitted during the grace period. Payers should cancel unwanted token
  authorizations at the token contract before requesting close.
- The escrow does not intentionally retain paid funds. Successful settlement
  and cooperative close transfers tokens to split recipients and payee
  immediately.

## 14. License

MIT
