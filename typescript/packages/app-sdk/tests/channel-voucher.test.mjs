import test from "node:test";
import assert from "node:assert/strict";
import { privateKeyToAccount } from "viem/accounts";
import { buildVoucherTypedData, signVoucher, verifyVoucher } from "../dist/index.js";

const CHANNEL_CONTRACT = "0x4444444444444444444444444444444444444444";
const CHAIN_ID = 196;
const CHANNEL_ID = `0x${"c".repeat(64)}`;

test("verifyVoucher accepts a signature from the expected signer", async () => {
  const payer = privateKeyToAccount(`0x${"1".repeat(64)}`);
  const signature = await signVoucher(payer, {
    channelContract: CHANNEL_CONTRACT,
    chainId: CHAIN_ID,
    channelId: CHANNEL_ID,
    cumulativeAmount: "500000",
  });
  const ok = await verifyVoucher({
    channelContract: CHANNEL_CONTRACT,
    chainId: CHAIN_ID,
    channelId: CHANNEL_ID,
    cumulativeAmount: "500000",
    signature,
    expectedSigner: payer.address,
  });
  assert.equal(ok, true);
});

test("verifyVoucher rejects a signature from an unrelated signer", async () => {
  const payer = privateKeyToAccount(`0x${"1".repeat(64)}`);
  const attacker = privateKeyToAccount(`0x${"2".repeat(64)}`);
  const signature = await signVoucher(payer, {
    channelContract: CHANNEL_CONTRACT,
    chainId: CHAIN_ID,
    channelId: CHANNEL_ID,
    cumulativeAmount: "500000",
  });
  const ok = await verifyVoucher({
    channelContract: CHANNEL_CONTRACT,
    chainId: CHAIN_ID,
    channelId: CHANNEL_ID,
    cumulativeAmount: "500000",
    signature,
    expectedSigner: attacker.address,
  });
  assert.equal(ok, false);
});

test("verifyVoucher rejects a tampered cumulativeAmount (signature covers the amount)", async () => {
  const payer = privateKeyToAccount(`0x${"1".repeat(64)}`);
  const signature = await signVoucher(payer, {
    channelContract: CHANNEL_CONTRACT,
    chainId: CHAIN_ID,
    channelId: CHANNEL_ID,
    cumulativeAmount: "500000",
  });
  const ok = await verifyVoucher({
    channelContract: CHANNEL_CONTRACT,
    chainId: CHAIN_ID,
    channelId: CHANNEL_ID,
    cumulativeAmount: "5000000", // tampered: 10x the signed amount
    signature,
    expectedSigner: payer.address,
  });
  assert.equal(ok, false);
});

test("verifyVoucher rejects a voucher signed for a different channel contract (domain-bound)", async () => {
  const payer = privateKeyToAccount(`0x${"1".repeat(64)}`);
  const signature = await signVoucher(payer, {
    channelContract: CHANNEL_CONTRACT,
    chainId: CHAIN_ID,
    channelId: CHANNEL_ID,
    cumulativeAmount: "500000",
  });
  const ok = await verifyVoucher({
    channelContract: "0x9999999999999999999999999999999999999999",
    chainId: CHAIN_ID,
    channelId: CHANNEL_ID,
    cumulativeAmount: "500000",
    signature,
    expectedSigner: payer.address,
  });
  assert.equal(ok, false);
});

test("buildVoucherTypedData uses the documented Voucher struct and channel domain", () => {
  const typedData = buildVoucherTypedData({
    channelContract: CHANNEL_CONTRACT,
    chainId: CHAIN_ID,
    channelId: CHANNEL_ID,
    cumulativeAmount: "500000",
  });
  assert.equal(typedData.primaryType, "Voucher");
  assert.deepEqual(typedData.domain, {
    name: "EVM Payment Channel",
    version: "1",
    chainId: CHAIN_ID,
    verifyingContract: CHANNEL_CONTRACT,
  });
  assert.deepEqual(
    typedData.types.Voucher.map((f) => f.name),
    ["channelId", "cumulativeAmount"],
  );
});
