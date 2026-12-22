import test from "node:test";
import assert from "node:assert/strict";
import {
  appWitness,
  permit2Domain,
  buildPermit2WitnessTransferTypedData,
  tokenDomain,
  buildEip3009TypedData,
  buildVoucherTypedData,
  buildChannelAuthorizationTypedData,
  permit2AllowanceDomain,
  buildPermit2AllowanceTypedData,
  subscriptionDomain,
  buildSubscriptionTermsTypedData,
  buildCancelAuthTypedData,
  buildPendingChangeCancelAuthTypedData,
} from "../dist/index.js";

/**
 * Regression guard: every typedData this SDK hands to an external signer
 * (Agent Wallet CLI, or any `eth_signTypedData_v4`-style backend) MUST
 * declare `types.EIP712Domain` explicitly. viem's own LocalAccount.signTypedData
 * synthesizes this internally and never needs it, so it's easy to omit and
 * still pass every unit test that signs locally via viem — but a remote
 * signing backend that expects the raw eth_signTypedData_v4 payload shape
 * has nothing telling it how to encode the domain separator without it,
 * and fails opaquely (observed live: "missing msgHash in gen-msg-hash
 * response"). See core/eip712/domain.ts for EIP712_DOMAIN_TYPE(_NO_VERSION).
 */

const WITH_VERSION_FIELDS = ["name", "version", "chainId", "verifyingContract"];
const NO_VERSION_FIELDS = ["name", "chainId", "verifyingContract"];

function assertDomainType(typedData, expectedFields, label) {
  const domainType = typedData.types.EIP712Domain;
  assert.ok(domainType, `${label}: types.EIP712Domain is missing`);
  assert.deepEqual(
    domainType.map((f) => f.name),
    expectedFields,
    `${label}: types.EIP712Domain field list mismatch`,
  );
}

test("charge/upto permit2 witness-transfer typedData declares EIP712Domain (no version)", () => {
  const domain = permit2Domain(196, "0x000000000022D473030F116dDEE9F6B43aC78BA3");
  const witness = appWitness("0x2222222222222222222222222222222222222222");
  const typedData = buildPermit2WitnessTransferTypedData(
    domain,
    { token: "0x1111111111111111111111111111111111111111", amount: "1", spender: "0x3333333333333333333333333333333333333333", nonce: "1", deadline: "1" },
    witness,
  );
  assertDomainType(typedData, NO_VERSION_FIELDS, "permit2 witness-transfer");
});

test("eip3009 TransferWithAuthorization typedData declares EIP712Domain (with version)", () => {
  const domain = tokenDomain({ name: "USDT0", version: "1", chainId: 196, token: "0x1111111111111111111111111111111111111111" });
  const typedData = buildEip3009TypedData(domain, {
    from: "0x1111111111111111111111111111111111111111",
    to: "0x2222222222222222222222222222222222222222",
    value: "1",
    validAfter: "0",
    validBefore: "1",
    nonce: `0x${"a".repeat(64)}`,
  });
  assertDomainType(typedData, WITH_VERSION_FIELDS, "eip3009");
});

test("channel Voucher typedData declares EIP712Domain (with version)", () => {
  const typedData = buildVoucherTypedData({
    channelContract: "0x4444444444444444444444444444444444444444",
    chainId: 196,
    channelId: `0x${"c".repeat(64)}`,
    cumulativeAmount: "1",
  });
  assertDomainType(typedData, WITH_VERSION_FIELDS, "channel voucher");
});

test("channel SettleAuthorization/CloseAuthorization typedData declares EIP712Domain (with version)", () => {
  const typedData = buildChannelAuthorizationTypedData({
    action: "SettleAuthorization",
    channelContract: "0x4444444444444444444444444444444444444444",
    chainId: 196,
    channelId: `0x${"c".repeat(64)}`,
    cumulativeAmount: "1",
    nonce: "1",
    deadline: "1",
  });
  assertDomainType(typedData, WITH_VERSION_FIELDS, "channel authorization");
});

test("subscription Permit2 AllowanceTransfer (PermitSingle) typedData declares EIP712Domain (no version)", () => {
  const domain = permit2AllowanceDomain(196, "0x000000000022D473030F116dDEE9F6B43aC78BA3");
  const typedData = buildPermit2AllowanceTypedData(domain, {
    token: "0x1111111111111111111111111111111111111111",
    amount: "1",
    expiration: 1,
    nonce: 1,
    spender: "0x3333333333333333333333333333333333333333",
    sigDeadline: "1",
  });
  assertDomainType(typedData, NO_VERSION_FIELDS, "subscription permit2 allowance");
});

test("SubscriptionTerms typedData declares EIP712Domain (with version)", () => {
  const domain = subscriptionDomain(196, "0x3333333333333333333333333333333333333333");
  const typedData = buildSubscriptionTermsTypedData(domain, {
    payer: "0x1111111111111111111111111111111111111111",
    merchant: "0x2222222222222222222222222222222222222222",
    facilitator: "0x3333333333333333333333333333333333333333",
    token: "0x4444444444444444444444444444444444444444",
    amountPerPeriod: "1",
    periodSec: 1,
    maxPeriods: 1,
    startAt: 1,
    initialChargePeriods: 0,
    initialChargeAmount: "0",
    termsDeadline: 1,
    permitHash: `0x${"1".repeat(64)}`,
    salt: `0x${"2".repeat(64)}`,
    planTier: 1,
    periodMode: 0,
  });
  assertDomainType(typedData, WITH_VERSION_FIELDS, "SubscriptionTerms");
});

test("CancelAuth / PendingChangeCancelAuth typedData declare EIP712Domain (with version)", () => {
  const domain = subscriptionDomain(196, "0x3333333333333333333333333333333333333333");
  const cancel = buildCancelAuthTypedData(domain, { subId: `0x${"3".repeat(64)}`, initiator: "payer", nonce: `0x${"4".repeat(64)}`, deadline: 1 });
  const pendingCancel = buildPendingChangeCancelAuthTypedData(domain, {
    subId: `0x${"3".repeat(64)}`,
    newSubId: `0x${"5".repeat(64)}`,
    nonce: `0x${"4".repeat(64)}`,
    deadline: 1,
  });
  assertDomainType(cancel, WITH_VERSION_FIELDS, "CancelAuth");
  assertDomainType(pendingCancel, WITH_VERSION_FIELDS, "PendingChangeCancelAuth");
});
