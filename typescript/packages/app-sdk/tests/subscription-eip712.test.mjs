import test from "node:test";
import assert from "node:assert/strict";
import { keccak256, toBytes, hashTypedData, recoverTypedDataAddress } from "viem";
import { privateKeyToAccount } from "viem/accounts";
import {
  buildSubscriptionTermsTypedData,
  buildPermit2AllowanceTypedData,
  buildCancelAuthTypedData,
  buildPendingChangeCancelAuthTypedData,
  computePermitSingleStructHash,
  subscriptionDomain,
  permit2AllowanceDomain,
  computeElapsedPeriods,
  addCalendarMonths,
  elapsedCalendarMonths,
  nextChargeAtAfter,
} from "../dist/index.js";

const domain = subscriptionDomain(196, "0x3333333333333333333333333333333333333333");

const termsMessage = {
  payer: "0x1111111111111111111111111111111111111111",
  merchant: "0x2222222222222222222222222222222222222222",
  facilitator: "0x3333333333333333333333333333333333333333",
  token: "0x4444444444444444444444444444444444444444",
  amountPerPeriod: "16000000",
  periodSec: 2592000,
  maxPeriods: 12,
  startAt: 1781000000,
  initialChargePeriods: 0,
  initialChargeAmount: "0",
  termsDeadline: 1781000000,
  permitHash: `0x${"1".repeat(64)}`,
  salt: `0x${"2".repeat(64)}`,
  planTier: 1,
  periodMode: 0,
};

test("SubscriptionTerms typehash matches the deployed A2APaySubscription contract", () => {
  const typedData = buildSubscriptionTermsTypedData(domain, termsMessage);
  const fields = typedData.types.SubscriptionTerms;
  const typeString = `SubscriptionTerms(${fields.map((f) => `${f.type} ${f.name}`).join(",")})`;
  const typeHash = keccak256(toBytes(typeString));
  // Field order and integer widths must match the contract's SUBSCRIPTION_TERMS_TYPEHASH().
  assert.equal(typeHash, "0xa5223de56e7694cf776c7d4f74c0323f42bf9e65655fe49affefbdfd40ec97ae");
});

test("SubscriptionTerms round-trips through sign + recover", async () => {
  const account = privateKeyToAccount(`0x${"7".repeat(64)}`);
  const typedData = buildSubscriptionTermsTypedData(domain, { ...termsMessage, payer: account.address });
  const signature = await account.signTypedData(typedData);
  const recovered = await recoverTypedDataAddress({ ...typedData, signature });
  assert.equal(recovered.toLowerCase(), account.address.toLowerCase());
});

test("changeFromSubId/changeEffectiveAt default to zero-hash/none when omitted", () => {
  const typedData = buildSubscriptionTermsTypedData(domain, termsMessage);
  assert.equal(typedData.message.changeFromSubId, `0x${"0".repeat(64)}`);
  assert.equal(typedData.message.changeEffectiveAt, 0);
});

test("create/immediate/period_end digests match the Java shared regression vectors", () => {
  const a = n => `0x${n.toString(16).padStart(40, "0")}`;
  const b = n => `0x${n.toString(16).padStart(64, "0")}`;
  const terms = { payer: a(1), merchant: a(2), facilitator: a(3), token: a(4), amountPerPeriod: "5000000",
    periodSec: 2592000, maxPeriods: 12, startAt: 1700000000, initialChargePeriods: 1, initialChargeAmount: "5000000",
    termsDeadline: 1700086400, permitHash: b(10), salt: b(11), planTier: 2, periodMode: 0 };
  const expected = ["0x338e25dc629d3745b5bd9132cd998efe46249382588791073d421a033a319c82",
    "0xf43b4e7b3492e8a755582369a17fee30e02181293fa902813652d3d9bb499839",
    "0xf952f287722b356642a1db7fb3493b3dd1656c96b19d3aac188799240fdd9003"];
  for (const code of [0, 1, 2]) assert.equal(hashTypedData(buildSubscriptionTermsTypedData(subscriptionDomain(196, a(9)),
    { ...terms, changeFromSubId: b(code === 0 ? 0 : 12), changeEffectiveAt: code })), expected[code]);
});

test("computePermitSingleStructHash binds to SubscriptionTerms.permitHash consistently", () => {
  const permit2Domain = permit2AllowanceDomain(196, "0x000000000022D473030F116dDEE9F6B43aC78BA3");
  const permitMessage = {
    token: "0x4444444444444444444444444444444444444444",
    amount: "192000000",
    expiration: 1788000000,
    nonce: 5,
    spender: "0x3333333333333333333333333333333333333333",
    sigDeadline: "1781000000",
  };
  const permitTypedData = buildPermit2AllowanceTypedData(permit2Domain, permitMessage);
  const permitHash = computePermitSingleStructHash(permitMessage);
  // Structural sanity: it's a bytes32 hex string, deterministic for the same input,
  // and distinct from a materially different permit.
  assert.match(permitHash, /^0x[0-9a-f]{64}$/);
  assert.equal(permitHash, computePermitSingleStructHash(permitMessage));
  assert.notEqual(permitHash, computePermitSingleStructHash({ ...permitMessage, amount: "1" }));
  const terms = buildSubscriptionTermsTypedData(domain, { ...termsMessage, permitHash });
  assert.equal(terms.message.permitHash, permitHash);
  assert.equal(permitTypedData.primaryType, "PermitSingle");
});

test("CancelAuth encodes initiator as the documented enum (payer=0, merchant=1)", () => {
  const payerAuth = buildCancelAuthTypedData(domain, {
    subId: `0x${"3".repeat(64)}`,
    initiator: "payer",
    nonce: `0x${"4".repeat(64)}`,
    deadline: 1781000000,
  });
  const merchantAuth = buildCancelAuthTypedData(domain, {
    subId: `0x${"3".repeat(64)}`,
    initiator: "merchant",
    nonce: `0x${"4".repeat(64)}`,
    deadline: 1781000000,
  });
  assert.equal(payerAuth.message.action, 0);
  assert.equal(payerAuth.message.initiator, 0);
  assert.equal(merchantAuth.message.initiator, 1);
});

test("PendingChangeCancelAuth carries subId/newSubId/nonce/deadline verbatim", () => {
  const auth = buildPendingChangeCancelAuthTypedData(domain, {
    subId: `0x${"3".repeat(64)}`,
    newSubId: `0x${"5".repeat(64)}`,
    nonce: `0x${"4".repeat(64)}`,
    deadline: 1781000000,
  });
  assert.equal(auth.message.subId, `0x${"3".repeat(64)}`);
  assert.equal(auth.message.newSubId, `0x${"5".repeat(64)}`);
});

test("computeElapsedPeriods: fixed_seconds is a plain division", () => {
  const startAt = 1_000_000;
  const periodSec = 100;
  assert.equal(computeElapsedPeriods(0, startAt, 0, periodSec, startAt - 1), 0);
  assert.equal(computeElapsedPeriods(0, startAt, 0, periodSec, startAt), 1);
  assert.equal(computeElapsedPeriods(0, startAt, 0, periodSec, startAt + 250), 3);
});

test("addCalendarMonths truncates to month-end (Jan 31 + 1mo -> Feb 28/29)", () => {
  const jan31 = Date.UTC(2027, 0, 31) / 1000; // 2027 is not a leap year
  const feb28 = addCalendarMonths(jan31, 1);
  assert.equal(new Date(feb28 * 1000).getUTCDate(), 28);
  assert.equal(new Date(feb28 * 1000).getUTCMonth(), 1);
});

test("computeElapsedPeriods: calendar_month counts month boundaries from the anchor", () => {
  const anchor = Date.UTC(2027, 0, 15) / 1000; // Jan 15, 2027
  const startAt = anchor;
  const oneMonthLater = addCalendarMonths(anchor, 1);
  const twoMonthsLater = addCalendarMonths(anchor, 2);
  assert.equal(computeElapsedPeriods(1, startAt, anchor, 0, startAt), 1);
  assert.equal(computeElapsedPeriods(1, startAt, anchor, 0, oneMonthLater), 2);
  assert.equal(computeElapsedPeriods(1, startAt, anchor, 0, twoMonthsLater - 1), 2);
  assert.equal(computeElapsedPeriods(1, startAt, anchor, 0, twoMonthsLater), 3);
});

test("nextChargeAtAfter: calendar_month steps by real month boundaries, not a fixed offset", () => {
  const anchor = Date.UTC(2027, 0, 31) / 1000; // Jan 31
  const afterJan = nextChargeAtAfter("calendar_month", anchor, 0, 0, anchor);
  assert.equal(new Date(afterJan * 1000).getUTCMonth(), 1); // Feb (28 days, truncated)
  const afterFeb = nextChargeAtAfter("calendar_month", anchor, 0, 0, afterJan);
  assert.equal(new Date(afterFeb * 1000).getUTCMonth(), 2); // Mar 31 again (no drift)
  assert.equal(new Date(afterFeb * 1000).getUTCDate(), 31);
});

test("nextChargeAtAfter: fixed_seconds is unchanged (lastChargedAt + periodSec)", () => {
  assert.equal(nextChargeAtAfter("fixed_seconds", 1000, 0, 100, 1500), 1600);
});

test("hashTypedData accepts the built typed data end-to-end (no viem shape errors)", () => {
  // Regression guard for the TypedDataDefinition shape itself, independent of
  // the manual typehash check above.
  const digest = hashTypedData(buildSubscriptionTermsTypedData(domain, termsMessage));
  assert.match(digest, /^0x[0-9a-f]{64}$/);
});
