import test from "node:test";
import assert from "node:assert/strict";
import { keccak256, toBytes, hashTypedData, recoverTypedDataAddress } from "viem";
import { privateKeyToAccount } from "viem/accounts";
import { buildEip3009TypedData, buildReceiveWithAuthorizationTypedData, tokenDomain } from "../dist/index.js";

/**
 * The channel escrow uses `receiveWithAuthorization`, not
 * `transferWithAuthorization`, for locked deposits. They have distinct typehashes:
 *   TransferWithAuthorization(address from,address to,uint256 value,uint256 validAfter,uint256 validBefore,bytes32 nonce)  -> charge/upto (verifyTransfer)
 *   ReceiveWithAuthorization(address from,address to,uint256 value,uint256 validAfter,uint256 validBefore,bytes32 nonce)   -> session open/topUp (verifyReceive)
 * Same field layout, different struct name -> different typehash -> ecrecover
 * on the wrong one recovers a different address regardless of how correct
 * the message fields themselves are.
 */

const MESSAGE = {
  from: "0x1111111111111111111111111111111111111111",
  to: "0x2222222222222222222222222222222222222222",
  value: "1",
  validAfter: "0",
  validBefore: "9999999999",
  nonce: `0x${"a".repeat(64)}`,
};

test("buildReceiveWithAuthorizationTypedData uses primaryType ReceiveWithAuthorization", () => {
  const domain = tokenDomain({ name: "USDT0", version: "1", chainId: 196, token: "0x3333333333333333333333333333333333333333" });
  const typedData = buildReceiveWithAuthorizationTypedData(domain, MESSAGE);
  assert.equal(typedData.primaryType, "ReceiveWithAuthorization");
  assert.ok(typedData.types.ReceiveWithAuthorization, "types.ReceiveWithAuthorization must be declared");
  assert.ok(typedData.types.EIP712Domain, "types.EIP712Domain must be declared for external signers");
});

test("Transfer and Receive typehashes are distinct", () => {
  const transferTypehash = keccak256(
    toBytes("TransferWithAuthorization(address from,address to,uint256 value,uint256 validAfter,uint256 validBefore,bytes32 nonce)"),
  );
  const receiveTypehash = keccak256(
    toBytes("ReceiveWithAuthorization(address from,address to,uint256 value,uint256 validAfter,uint256 validBefore,bytes32 nonce)"),
  );
  assert.notEqual(transferTypehash, receiveTypehash, "the two authorization structs must not collide");
});

test("signing Transfer and Receive over the identical message produces signatures that recover to the SAME signer only against their own typedData (not interchangeable)", async () => {
  const account = privateKeyToAccount(`0x${"7".repeat(64)}`);
  const domain = tokenDomain({ name: "USDT0", version: "1", chainId: 196, token: "0x3333333333333333333333333333333333333333" });

  const transferTypedData = buildEip3009TypedData(domain, MESSAGE);
  const receiveTypedData = buildReceiveWithAuthorizationTypedData(domain, MESSAGE);

  const transferSig = await account.signTypedData(transferTypedData);
  const receiveSig = await account.signTypedData(receiveTypedData);
  assert.notEqual(transferSig, receiveSig, "signing under different typehashes must yield different signatures");

  // Each signature recovers correctly against ITS OWN typed data...
  assert.equal(
    await recoverTypedDataAddress({ ...receiveTypedData, signature: receiveSig }),
    account.address,
  );
  // ...but a Transfer-signed payload does NOT recover to the signer when
  // verified against Receive's typehash (the exact failure mode observed
  // live: signature_invalid, authorization.from mismatch).
  const wronglyRecovered = await recoverTypedDataAddress({ ...receiveTypedData, signature: transferSig });
  assert.notEqual(wronglyRecovered, account.address);

  assert.match(hashTypedData(receiveTypedData), /^0x[0-9a-f]{64}$/);
});
