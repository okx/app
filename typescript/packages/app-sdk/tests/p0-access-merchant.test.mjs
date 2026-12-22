import test from "node:test";
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { encodePacked, keccak256 } from "viem";
import { privateKeyToAccount } from "viem/accounts";
import { authorizeAccessProof, createFacilitatorAccessResolver, encodeJcsB64 } from "../dist/index.js";

const payer = `0x${"11".repeat(20)}`, merchant = `0x${"ab".repeat(20)}`, otherMerchant = `0x${"33".repeat(20)}`;
const token = `0x${"44".repeat(20)}`, subId = `0x${"55".repeat(32)}`, planId = `0x${"66".repeat(32)}`;
const proof = { payer, subId };
const item = { offerId: "subscription-offer", payer, subId, chainIndex: 196, token, planId, planTier: 1,
  isActive: true, lastChargedPeriod: 1, elapsedPeriods: 1, periodMode: 0, startAt: 100, billingAnchorAt: 100, periodSec: 2000 };
const offer = { offerId: item.offerId, intent: "subscription", method: "evm", payer, recipient: merchant,
  chainId: 196, token, status: "success", subscription: { subId, planId } };

function fixture(options = {}, current = item, view = offer) {
  let lists = 0, offers = 0;
  const client = {
    async subscriptionList(query) { lists++; assert.equal(query.buyer, payer); return { subscriptions: [current] }; },
    async getOffer(id) { offers++; assert.equal(id, current.offerId); if (view instanceof Error) throw view; return view; },
  };
  return { resolve: createFacilitatorAccessResolver({ client, merchant, nowEpochSec: () => 101, ...options }),
    lists: () => lists, offers: () => offers };
}

test("same Seller proof resolves actual ownership/economics and keeps the bounded cache", async () => {
  const f = fixture({ chainId: 196, currency: token });
  const entitled = await f.resolve(proof);
  assert.equal(entitled.merchant, merchant); assert.equal(entitled.chainId, 196); assert.equal(entitled.currency, token);
  assert.equal(entitled.lastChargedPeriod, 1);
  assert.deepEqual(await f.resolve(proof), entitled);
  assert.deepEqual([f.lists(), f.offers()], [1, 1]);
});

test("a paid subscription at Seller A cannot be relabeled as Seller B", async () => {
  const f = fixture({ merchant: otherMerchant });
  assert.equal(await f.resolve(proof), undefined); assert.equal(f.offers(), 1);
});

test("a missing or malformed trusted merchant is rejected before any ownership lookup", () => {
  for (const missing of [undefined, null, "", "merchant-a"]) {
    assert.throws(() => fixture({ merchant: missing }), /access.merchant/);
  }
});

for (const [name, changed] of [
  ["offer", { offerId: "another" }], ["intent", { intent: "charge" }], ["method", { method: "other" }],
  ["payer", { payer: otherMerchant }], ["subId", { subscription: { subId: planId, planId } }],
  ["plan", { subscription: { subId, planId: subId } }], ["token", { token: merchant }],
  ["chain", { chainId: 1 }], ["missing owner", { recipient: undefined }],
]) test(`offer ${name} mismatch fails closed`, async () => {
  assert.equal(await fixture({}, item, { ...offer, ...changed }).resolve(proof), undefined);
});

test("configured chain/token mismatches are policy failures, never ownership evidence", async () => {
  for (const options of [{ chainId: 1 }, { currency: merchant }]) assert.equal(await fixture(options).resolve(proof), undefined);
});

test("unavailable or incomplete offer cannot fall back to paid buyer-list state", async () => {
  for (const view of [new Error("lookup unavailable"), { ...offer, subscription: undefined }]) {
    assert.equal(await fixture({}, item, view).resolve(proof), undefined);
  }
  const resolve = createFacilitatorAccessResolver({ merchant, client: { async subscriptionList() { return { subscriptions: [item] }; } } });
  assert.equal(await resolve(proof), undefined, "old clients without getOffer must not authorize");
});

test("cancelled subscription keeps its confirmed paid window", async () => {
  const entitled = await fixture({}, { ...item, isActive: false }).resolve(proof);
  assert.equal(entitled.active, false); assert.equal(entitled.lastChargedPeriod, 1);
});

test("payer mismatch in buyer list stops before ownership lookup", async () => {
  const f = fixture({}, { ...item, payer: merchant });
  assert.equal(await f.resolve(proof), undefined); assert.equal(f.offers(), 0);
});

test("paginated lookup verifies only the matching offer and respects maxPages", async () => {
  let offers = 0;
  const client = { async subscriptionList({ offset }) { return { subscriptions: [offset === 0 ? { ...item, subId: planId } : item] }; },
    async getOffer(id) { offers++; assert.equal(id, item.offerId); return offer; } };
  const resolve = createFacilitatorAccessResolver({ client, merchant, pageSize: 1, maxPages: 2, nowEpochSec: () => 101 });
  assert.equal((await resolve(proof)).merchant, merchant); assert.equal(offers, 1);
  const bounded = createFacilitatorAccessResolver({ client, merchant, pageSize: 1, maxPages: 1 });
  assert.equal(await bounded(proof), undefined); assert.equal(offers, 1);
});

test("a genuine signed APP-Access proof authorizes only the offer's actual Seller", async () => {
  const account = privateKeyToAccount(`0x${execFileSync("openssl", ["rand", "-hex", "32"], { encoding: "utf8" }).trim()}`);
  const buyer = account.address.toLowerCase(), timestamp = 101;
  const inner = keccak256(encodePacked(["bytes32", "address", "uint256"], [subId, buyer, BigInt(timestamp)]));
  const signature = await account.signMessage({ message: { raw: inner } });
  const header = encodeJcsB64({ payer: buyer, subId, timestamp, signature });
  const resolve = createFacilitatorAccessResolver({ merchant, nowEpochSec: () => timestamp, client: {
    async subscriptionList() { return { subscriptions: [{ ...item, payer: buyer }] }; },
    async getOffer() { return { ...offer, payer: buyer }; },
  } });
  const options = { resolve, nowEpochSec: timestamp, expectedPlanId: planId, expectedTier: 1 };
  assert.equal((await authorizeAccessProof(header, { ...options, expectedMerchant: merchant })).merchant, merchant);
  await assert.rejects(authorizeAccessProof(header, { ...options, expectedMerchant: otherMerchant }), /merchant is not authorized/);
  for (const expectedMerchant of [undefined, null, "", "merchant-a"]) {
    await assert.rejects(authorizeAccessProof(header, { ...options, expectedMerchant }), /access.expectedMerchant/);
  }
  await assert.rejects(authorizeAccessProof(header, { ...options, expectedMerchant: merchant,
    resolve: async () => ({ payer: buyer, subId, planId, tier: 1, active: true, lastChargedPeriod: 1, elapsedPeriods: 1 }) }),
    /merchant is not authorized/);
  assert.equal((await authorizeAccessProof(header, { ...options,
    expectedMerchant: `0x${merchant.slice(2).toUpperCase()}` })).merchant, merchant);
});
