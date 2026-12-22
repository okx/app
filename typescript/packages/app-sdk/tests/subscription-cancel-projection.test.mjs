import test from "node:test";
import assert from "node:assert/strict";
import { MemoryOfferStore, subscription } from "../dist/index.js";

const offerId = "cancel-projection-fixture";
const subId = `0x${"a".repeat(64)}`;
const authorization = { subId, nonce: "1", deadline: 2_100_000_000, signature: `0x${"b".repeat(130)}` };
const ctx = (store) => ({ realm: "offline.example", store, pollPending: false, pollIntervalMs: 0, pollMaxAttempts: 1 });
const record = () => ({ offerId, intent: "subscription", status: "success", settledAmount: "2",
  refundedTotal: "0", offered: null, detail: { subId, status: "active", lastChargedPeriod: 2,
    pendingChange: { planId: "next-plan" }, updatedAt: 1 } });

for (const operation of ["cancel", "cancelPendingChange"]) {
  const method = operation === "cancel" ? "subscriptionCancel" : "subscriptionCancelPendingChange";
  const request = operation === "cancel" ? { offerId, cancelAuthorization: authorization }
    : { offerId, authorization: { ...authorization, newSubId: `0x${"c".repeat(64)}` } };

  for (const state of ["missing", "present", "read failure", "write failure", "removed during update"]) {
    test(`${operation} preserves accepted success with local projection ${state}`, async () => {
      const store = new MemoryOfferStore();
      if (state !== "missing") await store.update(offerId, record);
      if (state === "read failure") store.get = async () => { throw new Error("local read unavailable"); };
      if (state === "write failure") store.update = async () => { throw new Error("local write unavailable"); };
      if (state === "removed during update") {
        const update = store.update.bind(store);
        store.update = async (...args) => { await store.remove(offerId); return update(...args); };
      }
      let posts = 0;
      const accepted = { protocol: "app/1", method: "evm", intent: "subscription", offerId,
        success: true, status: "success", settledAmount: "0", reference: `0x${"d".repeat(64)}`,
        timestamp: new Date().toISOString() };
      const client = { async [method](body) { posts++; assert.deepEqual(body, request); return accepted; } };
      const accessor = subscription({ saClient: client }).bind(ctx(store));

      assert.strictEqual(await accessor[operation](request), accepted);
      assert.equal(posts, 1, "projection errors must never trigger a second mutation");
      if (state === "missing" || state === "removed during update") assert.equal(await store.get(offerId), undefined);
      if (state === "present") {
        const after = await store.get(offerId);
        assert.equal(after.detail.lastChargedPeriod, 2);
        if (operation === "cancel") assert.equal(after.detail.status, "cancelled");
        else { assert.equal(after.detail.status, "active"); assert.equal(after.detail.pendingChange, undefined); }
      }
    });
  }

  for (const status of ["pending", "failed"]) {
    test(`${operation} does not change the local projection on ${status}`, async () => {
      const store = new MemoryOfferStore();
      const before = await store.update(offerId, record);
      const result = { success: status !== "failed", status, offerId };
      const accessor = subscription({ saClient: { async [method]() { return result; } } }).bind(ctx(store));
      assert.strictEqual(await accessor[operation](request), result);
      assert.deepEqual(await store.get(offerId), before);
    });
  }

  test(`${operation} still propagates a Facilitator transport failure without a retry`, async () => {
    let posts = 0;
    const accessor = subscription({ saClient: { async [method]() { posts++; throw new Error("remote unavailable"); } } })
      .bind(ctx(new MemoryOfferStore()));
    await assert.rejects(accessor[operation](request), /remote unavailable/);
    assert.equal(posts, 1);
  });
}
