import test from "node:test";
import assert from "node:assert/strict";
import { encodePacked, keccak256 } from "viem";
import { privateKeyToAccount } from "viem/accounts";
import {
  authorizeAccessProof,
  createCachedAccessResolver,
  encodeJcsB64,
  verifyAccessProof,
} from "../dist/index.js";

const payer = privateKeyToAccount(`0x${"1".repeat(64)}`);
const subId = `0x${"a".repeat(64)}`;
const merchant = `0x${"b".repeat(40)}`;

async function proofAt(timestamp) {
  const inner = keccak256(encodePacked(
    ["bytes32", "address", "uint256"],
    [subId, payer.address.toLowerCase(), BigInt(timestamp)],
  ));
  const signature = await payer.signMessage({ message: { raw: inner } });
  return encodeJcsB64({ subId, payer: payer.address.toLowerCase(), timestamp, signature });
}

test("access proof rejects timestamps too far in the future as well as the past", async () => {
  const now = 2_000_000_000;
  await assert.rejects(verifyAccessProof(await proofAt(now + 301), 300, now), (error) => error.reason === "expired");
  await assert.rejects(verifyAccessProof(await proofAt(now - 301), 300, now), (error) => error.reason === "expired");
});

test("access authorization uses paid-period state rather than active alone", async () => {
  const now = 2_000_000_000;
  const header = await proofAt(now);
  await assert.rejects(
    authorizeAccessProof(header, {
      expectedMerchant: merchant,
      nowEpochSec: now,
      resolve: async (proof) => ({ ...proof, active: true, lastChargedPeriod: 1, elapsedPeriods: 2 }),
    }),
    (error) => error.reason === "invalid_params" && /unpaid/.test(error.message),
  );
  const entitled = await authorizeAccessProof(header, {
    expectedMerchant: merchant,
    nowEpochSec: now,
    expectedPayer: payer.address.toLowerCase(),
    expectedSubId: subId,
    // A cancelled subscription remains entitled until its already-paid period
    // boundary; active=false must not revoke that paid service prematurely.
    resolve: async (proof) => ({ ...proof, merchant, active: false, lastChargedPeriod: 2, elapsedPeriods: 2 }),
  });
  assert.equal(entitled.active, false);
});

test("cached access refreshes stale/unpaid rows and fails closed on authoritative outage", async () => {
  let time = 100;
  let calls = 0;
  let latest = { active: true, lastChargedPeriod: 1, elapsedPeriods: 1 };
  const resolver = createCachedAccessResolver(async (proof) => {
    calls++;
    if (latest === null) throw new Error("facilitator unavailable");
    return { ...proof, ...latest, periodMode: 0, startAt: 100, billingAnchorAt: 100, periodSec: 10 };
  }, { ttlSecs: 10, nowEpochSec: () => time });
  const proof = { payer: payer.address.toLowerCase(), subId };

  assert.equal((await resolver(proof)).lastChargedPeriod, 1);
  assert.equal((await resolver(proof)).lastChargedPeriod, 1);
  assert.equal(calls, 1, "fresh paid state should use the bounded fast path");

  time = 111;
  latest = { active: true, lastChargedPeriod: 2, elapsedPeriods: 2 };
  assert.equal((await resolver(proof)).lastChargedPeriod, 2);
  assert.equal(calls, 2);

  time = 122;
  latest = null;
  assert.equal(await resolver(proof), undefined, "outage must fail closed, never return stale access");
});

test("fresh access keeps authoritative unpaid period even when the Seller clock is behind", async () => {
  const now = 2_000_000_000;
  let calls = 0;
  const resolve = createCachedAccessResolver(async (proof) => {
    calls++;
    return { ...proof, active: true, lastChargedPeriod: 1, elapsedPeriods: 2,
      periodMode: 0, startAt: now, billingAnchorAt: now, periodSec: 60 };
  }, { ttlSecs: 0, nowEpochSec: () => now });
  const proof = { payer: payer.address, subId };
  assert.equal((await resolve(proof)).elapsedPeriods, 2);
  await assert.rejects(authorizeAccessProof(await proofAt(now), { expectedMerchant: merchant, nowEpochSec: now, resolve }), /unpaid/);
  assert.equal(calls, 2, "disabled caching must retain remote judgment on every read");
});

test("fresh access keeps authoritative paid period when the Seller clock is ahead", async () => {
  const now = 2_000_000_000;
  const resolve = createCachedAccessResolver(async (proof) => ({ ...proof, merchant, active: false,
    lastChargedPeriod: 1, elapsedPeriods: 1,
    periodMode: 0, startAt: now - 60, billingAnchorAt: now - 60, periodSec: 60,
  }), { ttlSecs: 30, nowEpochSec: () => now });
  const entitled = await authorizeAccessProof(await proofAt(now), { expectedMerchant: merchant, nowEpochSec: now, resolve });
  assert.equal(entitled.elapsedPeriods, 1);
  assert.equal(entitled.active, false, "a canceled but paid window remains available");
});

test("expired access cache uses fresh remote period rather than overwriting it with local math", async () => {
  let now = 100;
  let calls = 0;
  const resolve = createCachedAccessResolver(async (proof) => ({ ...proof, active: true,
    lastChargedPeriod: 1, elapsedPeriods: ++calls,
    periodMode: 0, startAt: 100, billingAnchorAt: 100, periodSec: 60,
  }), { ttlSecs: 1, nowEpochSec: () => now });
  const proof = { payer: payer.address, subId };
  assert.equal((await resolve(proof)).elapsedPeriods, 1);
  now = 102;
  assert.equal((await resolve(proof)).elapsedPeriods, 2);
  assert.equal(calls, 2);
});
