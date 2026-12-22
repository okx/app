import test from "node:test";
import assert from "node:assert/strict";
import { session, MemoryOfferStore } from "../dist/index.js";

const offerId = "close-status-fixture";
const channelId = `0x${"a".repeat(64)}`;
const closeHash = `0x${"b".repeat(64)}`;
const oldHash = `0x${"c".repeat(64)}`;
const payer = `0x${"1".repeat(40)}`;
const token = `0x${"2".repeat(40)}`;
const payee = `0x${"3".repeat(40)}`;
const escrow = `0x${"4".repeat(40)}`;

async function fixture(initialStatus = "pending") {
  const store = new MemoryOfferStore();
  await store.update(offerId, () => ({ offerId, intent: "session", status: "success",
    settledAmount: "3", refundedTotal: "0", offered: { currency: token, recipient: payee },
    detail: { channelId, channelContract: escrow, chainId: 196, signer: payer,
      deposit: "3", cumulative: "2", voucher: "", spent: "2", units: 2,
      lifecycle: "OPEN", settledOnChain: "0" } }));
  const calls = { signatures: 0, mutations: 0, reads: 0, history: 0 };
  const view = { offerId, intent: "session", status: "success", payer, token,
    recipient: payee, chainId: 196, settledAmount: "0", reference: closeHash,
    session: { channelId, deposit: "3", cumulativeAmount: "0", settledOnChain: "0", sessionStatus: "CLOSING" } };
  const accepted = { protocol: "app/1", method: "evm", intent: "session", offerId,
    success: initialStatus !== "failed", status: initialStatus, payer,
    reference: closeHash, settledAmount: "2", timestamp: new Date().toISOString() };
  const history = { offerId, transactions: [] };
  const client = {
    async sessionClose() { calls.mutations++; return { ...accepted }; },
    async getOffer() { calls.reads++; return structuredClone(view); },
    async getOfferTransactions() { calls.history++; return structuredClone(history); },
  };
  const signer = { address: payee, async signTypedData() {
    calls.signatures++; return `0x${"0".repeat(130)}`; // Stub only: no real signature or key.
  } };
  const ctx = { realm: "offline.example", store, pollPending: false, pollIntervalMs: 0, pollMaxAttempts: 1 };
  const accessor = session({ saClient: client, signer }).bind(ctx);
  const close = () => accessor.close({ offerId, channelId, channelContract: escrow, chainId: 196,
    // Trusted Seller helper fixture: explicit stub, not an empty increment voucher.
    cumulativeAmount: "2", voucherSignature: `0x${"0".repeat(130)}`,
    nonce: "1", deadline: "9999999999", syncSettle: true });
  return { store, ctx, client, signer, accessor, close, calls, view, accepted, history };
}

test("close success advances the local settlement watermark without changing consumption", async () => {
  const f = await fixture("success");
  await f.close();
  const state = (await f.store.get(offerId)).detail;
  assert.equal(state.lifecycle, "CLOSED");
  assert.equal(state.settledOnChain, "2");
  assert.equal(state.deposit, "3");
  assert.equal(state.spent, "2");
  assert.equal(state.units, 2);
});

test("status alone recovers the exact close despite stale upstream CLOSING/0", async () => {
  const f = await fixture();
  assert.equal((await f.close()).status, "pending");
  const status = await f.accessor.status(offerId, channelId);
  assert.equal(status.state, "CLOSED");
  assert.equal(status.settledOnChain, "2");
  assert.equal(status.receipt.status, "success");
  assert.equal(status.receipt.settledAmount, "2");
  assert.equal(status.receipt.reference, closeHash);
  assert.equal(status.upstreamState, "CLOSING");
  assert.equal(status.upstreamSettledOnChain, "0");
  assert.equal(status.projectionLagging, true);
  f.view.session.sessionStatus = "OPEN";
  assert.equal((await f.accessor.status(offerId)).state, "CLOSED");
  assert.equal(f.calls.mutations, 1);
  assert.equal(f.calls.signatures, 1);
});

test("status repairs an older persisted success watermark and survives handler recreation", async () => {
  const f = await fixture("success"); await f.close();
  await f.store.update(offerId, r => ({ ...r, detail: { ...r.detail, settledOnChain: "0" } }));
  const recreated = session({ saClient: f.client }).bind(f.ctx); // No signer or Buyer credential.
  assert.equal((await recreated.status(offerId)).settledOnChain, "2");
  assert.equal(f.calls.mutations, 1);
  assert.equal(f.calls.signatures, 1);
});

test("another action's success cannot close the channel; exact history can recover it", async () => {
  const f = await fixture(); await f.close();
  f.view.reference = oldHash;
  f.history.transactions = [{ reference: oldHash, status: "success" }, { reference: closeHash, status: "pending" }];
  assert.equal((await f.accessor.status(offerId)).state, "CLOSING");
  f.history.transactions[1].status = "success";
  const terminal = await f.accessor.status(offerId);
  assert.equal(terminal.state, "CLOSED");
  assert.equal(terminal.settledOnChain, "2");
  assert.equal(terminal.receipt.reference, closeHash);
  assert.equal(f.calls.mutations, 1);
});

test("pending without a reference cannot borrow the latest successful hash", async () => {
  const f = await fixture(); delete f.accepted.reference; await f.close();
  const status = await f.accessor.status(offerId);
  assert.equal(status.state, "CLOSING");
  assert.equal(status.settledOnChain, "0");
  assert.equal(status.receipt.status, "pending");
  assert.equal(status.receipt.reference, undefined);
});

test("transport-unknown close stays frozen and status never resubmits it", async () => {
  const f = await fixture();
  f.client.sessionClose = async () => { f.calls.mutations++; throw new Error("lost response"); };
  await assert.rejects(f.close(), /lost response/);
  const status = await f.accessor.status(offerId);
  assert.equal(status.state, "CLOSING");
  assert.equal(status.settledOnChain, "0");
  assert.equal(status.receipt, undefined);
  await assert.rejects(f.close(), /unknown/);
  assert.equal(f.calls.mutations, 1);
  assert.equal(f.calls.signatures, 1);
});

test("read outage preserves accepted close evidence and reports upstream unavailable", async () => {
  for (const terminal of ["success", "pending"]) {
    const f = await fixture(terminal); await f.close();
    f.client.getOffer = async () => { throw new Error("offline"); };
    const status = await f.accessor.status(offerId);
    assert.equal(status.state, terminal === "success" ? "CLOSED" : "CLOSING");
    assert.equal(status.receipt.reference, closeHash);
    assert.equal(status.upstreamAvailable, false);
    assert.equal(f.calls.mutations, 1);
  }
});

test("status rejects another offer, payer, channel or scope before applying success", async () => {
  for (const field of ["offerId", "payer", "channelId"]) {
    const f = await fixture(); await f.close();
    if (field === "channelId") f.view.session.channelId = oldHash;
    else f.view[field] = field === "payer" ? payee : "another-offer";
    await assert.rejects(f.accessor.status(offerId), /binding mismatch/);
    assert.equal((await f.store.get(offerId)).detail.lifecycle, "CLOSING");
  }
  const f = await fixture(); await f.close();
  await assert.rejects(f.accessor.status(offerId, oldHash), /channelId/);
  const scoped = session({ saClient: f.client, resourceScope: "another-resource" }).bind(f.ctx);
  await assert.rejects(scoped.status(offerId), /scope mismatch/);
});

test("failed close never advances settlement even when the latest offer says success", async () => {
  const f = await fixture("failed"); await f.close();
  const status = await f.accessor.status(offerId);
  assert.equal(status.state, "CLOSING");
  assert.equal(status.settledOnChain, "0");
  assert.equal(status.receipt.status, "failed");
});

test("concurrent read-only status calls apply close once without new signatures or mutations", async () => {
  const f = await fixture(); await f.close();
  const results = await Promise.all(Array.from({ length: 5 }, () => f.accessor.status(offerId)));
  assert.ok(results.every(r => r.state === "CLOSED" && r.settledOnChain === "2"));
  assert.equal(f.calls.mutations, 1);
  assert.equal(f.calls.signatures, 1);
  assert.equal((await f.store.get(offerId)).detail.units, 2);
});

test("ordinary open status remains read-through and cannot mask an authority outage", async () => {
  const f = await fixture();
  await f.store.update(offerId, record => ({ ...record, receipt: { ...f.accepted, status: "success" } }));
  f.client.getOffer = async () => { throw new Error("authority unavailable"); };
  await assert.rejects(f.accessor.status(offerId), /authority unavailable/);
  assert.equal(f.calls.mutations, 0);
});
