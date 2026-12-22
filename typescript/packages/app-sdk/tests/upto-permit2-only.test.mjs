import test from "node:test";
import assert from "node:assert/strict";
import { uptoPayloadSchema, uptoRequestSchema } from "../dist/index.js";

const address = (digit) => `0x${digit.repeat(40)}`;

test("upto rejects EIP-3009 authorization payloads", () => {
  assert.throws(() => uptoPayloadSchema.parse({
    type: "authorization",
    from: address("1"),
    to: address("2"),
    value: "1",
    validAfter: "0",
    validBefore: "9999999999",
    nonce: `0x${"a".repeat(64)}`,
    signature: `0x${"b".repeat(130)}`,
  }));
});

test("upto request requires exactly Permit2 and a facilitator binding", () => {
  const base = { amount: "10", currency: address("1"), recipient: address("2") };
  assert.throws(() => uptoRequestSchema.parse({
    ...base,
    methodDetails: { chainId: 196, acceptedTypes: ["permit2"] },
  }));
  assert.doesNotThrow(() => uptoRequestSchema.parse({
    ...base,
    methodDetails: {
      chainId: 196,
      acceptedTypes: ["permit2"],
      permit2: {
        permit2Address: address("3"),
        spender: address("4"),
        facilitator: address("5"),
        eip712Domain: {},
      },
    },
  }));
});
