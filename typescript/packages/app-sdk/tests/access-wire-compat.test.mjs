import test from "node:test";
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { encodePacked, keccak256 } from "viem";
import { privateKeyToAccount } from "viem/accounts";
import { verifyAccessProof, encodeJcsB64 } from "../dist/index.js";

const account = privateKeyToAccount(`0x${execFileSync("openssl", ["rand", "-hex", "32"], { encoding: "utf8" }).trim()}`);
const subId = `0x${"ab".repeat(32)}`, timestamp = 1767225600;
test("APP-Access decoding errors omit the proof and decoder input", async () => {
  for (const value of ["%", Buffer.from("not-json-input").toString("base64url")]) {
    await assert.rejects(verifyAccessProof(value), {
      reason: "invalid_params",
      message: "Invalid APP-Access proof",
    });
  }
});

async function proof() {
  const inner = keccak256(encodePacked(["bytes32", "address", "uint256"], [subId, account.address, BigInt(timestamp)]));
  return { subId, payer: account.address, timestamp, signature: await account.signMessage({ message: { raw: inner } }) };
}
test("APP-Access accepts canonical kind and normalized personal-sign recovery id", async () => {
  const p = await proof();
  const signature = p.signature.slice(0, -2) + (Number.parseInt(p.signature.slice(-2), 16) - 27).toString(16).padStart(2, "0");
  for (const kind of [undefined, "subscription-id"]) for (const sig of [p.signature, signature]) {
    const decoded = await verifyAccessProof(encodeJcsB64({ ...p, ...(kind ? { kind } : {}), signature: sig }), 300, timestamp);
    assert.equal(decoded.payer.toLowerCase(), account.address.toLowerCase());
  }
});
test("APP-Access rejects explicit wrong/null kind without relaxing paid access", async () => {
  const p = await proof();
  for (const kind of ["channel-id", null, 1]) await assert.rejects(
    verifyAccessProof(encodeJcsB64({ ...p, kind }), 300, timestamp), (e) => e.reason === "invalid_params");
});
test("APP-Access accepts standard base64 as well as base64url", async () => {
  const p = { ...await proof(), kind: "subscription-id" };
  const parsed = await verifyAccessProof(Buffer.from(JSON.stringify(p)).toString("base64"), 300, timestamp);
  assert.equal(parsed.subId, subId);
});
