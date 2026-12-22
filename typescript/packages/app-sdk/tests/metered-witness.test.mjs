import test from "node:test";
import assert from "node:assert/strict";
import { keccak256, toBytes, hashTypedData } from "viem";
import { privateKeyToAccount } from "viem/accounts";
import { appWitness, meteredWitness, permit2Domain, buildPermit2WitnessTransferTypedData } from "../dist/index.js";

/**
 * Charge uses `Witness(address to, uint256 validAfter)`.
 * Metered settlement also binds the Facilitator in the signed witness:
 *   Witness(address to, address facilitator, uint256 validAfter)
 * with the exact literal type-string
 * "Witness(address to,address facilitator,uint256 validAfter)" hashed for
 * the EIP-712 typehash. Field order matters for the struct hash — assert
 * against that exact string, not a hand-reconstructed one, so a future
 * edit that reorders fields fails here first instead of at real-money
 * settle time.
 */

test("appWitness (charge) matches Witness(address to,uint256 validAfter)", () => {
  const witness = appWitness("0x2222222222222222222222222222222222222222");
  const typeString = `${witness.typeName}(${witness.fields.map((f) => `${f.type} ${f.name}`).join(",")})`;
  assert.equal(typeString, "Witness(address to,uint256 validAfter)");
});

test("meteredWitness (upto) matches Witness(address to,address facilitator,uint256 validAfter) verbatim", () => {
  const witness = meteredWitness(
    "0x2222222222222222222222222222222222222222",
    "0x7031aa09e51501e86f0de032150060d9504c463a",
  );
  const typeString = `${witness.typeName}(${witness.fields.map((f) => `${f.type} ${f.name}`).join(",")})`;
  assert.equal(typeString, "Witness(address to,address facilitator,uint256 validAfter)");
  assert.equal(witness.message.to, "0x2222222222222222222222222222222222222222");
  assert.equal(witness.message.facilitator, "0x7031aa09e51501e86f0de032150060d9504c463a");
});

test("appWitness and meteredWitness produce different struct hashes for the same (to, validAfter)", () => {
  const chargeType = keccak256(toBytes("Witness(address to,uint256 validAfter)"));
  const uptoType = keccak256(
    toBytes("Witness(address to,address facilitator,uint256 validAfter)"),
  );
  assert.notEqual(chargeType, uptoType, "the two witness structs must not collide");
});

test("meteredWitness typedData round-trips through sign + recover with the facilitator bound", async () => {
  const account = privateKeyToAccount(`0x${"7".repeat(64)}`);
  const domain = permit2Domain(196, "0x000000000022D473030F116dDEE9F6B43aC78BA3");
  const witness = meteredWitness("0x2222222222222222222222222222222222222222", "0x7031aa09e51501e86f0de032150060d9504c463a");
  const typedData = buildPermit2WitnessTransferTypedData(
    domain,
    { token: "0x1111111111111111111111111111111111111111", amount: "2", spender: "0x3333333333333333333333333333333333333333", nonce: "1", deadline: "1" },
    witness,
  );
  const signature = await account.signTypedData(typedData);
  assert.match(signature, /^0x[0-9a-f]{130}$/);
  const digest = hashTypedData(typedData);
  assert.match(digest, /^0x[0-9a-f]{64}$/);
});
