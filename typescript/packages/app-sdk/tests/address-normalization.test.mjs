import test from "node:test";
import assert from "node:assert/strict";
import {
  MemoryOfferStore,
  charge,
  decodeJcsB64,
  resolveMethodDetails,
  session,
  subscription,
  upto,
} from "../dist/index.js";

const CHAIN_ID = 196;
// Distinct synthetic addresses; the test only exercises case normalization.
const TOKEN = "0xAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaA1";
const RECIPIENT = "0xAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaA2";
const PERMIT2 = "0xAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaA3";
const EXACT_SPENDER = "0xAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaA4";
const UPTO_SPENDER = "0xAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaA5";
const FACILITATOR = "0xAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaA6";
const CHANNEL_CONTRACT = "0xAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaA7";
const SUBSCRIPTION_CONTRACT = "0xAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaAaA8";

const lower = (value) => value.toLowerCase();

function fakeSaClient() {
  return {
    async capabilities() {
      return {
        protocol: "app/1",
        methods: {
          evm: {
            chains: [CHAIN_ID],
            permit2Address: PERMIT2,
            exactPermit2Proxy: EXACT_SPENDER,
            uptoPermit2Proxy: UPTO_SPENDER,
            facilitator: FACILITATOR,
            feePayer: true,
          },
        },
        intents: {
          charge: { evm: ["permit2", "authorization", "hash"] },
          upto: { evm: ["permit2"] },
          session: { evm: ["authorization", "hash"] },
          subscription: { evm: ["permit2"] },
        },
      };
    },
  };
}

function context() {
  return {
    realm: "test.merchant",
    store: new MemoryOfferStore(),
    pollPending: false,
    pollIntervalMs: 1,
    pollMaxAttempts: 1,
  };
}

async function challengeRequest(handler, method = "GET") {
  const result = await handler(new Request("http://test/resource", { method }));
  assert.equal(result.status, 402);
  const { challenge } = await result.challenge.json();
  return decodeJcsB64(challenge.request);
}

test("capability and seller EVM addresses are lowercase in every APP/1 challenge", async () => {
  const client = fakeSaClient();

  const chargeRequest = await challengeRequest(charge({ saClient: client }).bind(context())({
    amount: "1",
    currency: TOKEN,
    recipient: RECIPIENT,
    chainId: CHAIN_ID,
  }));
  assert.equal(chargeRequest.currency, lower(TOKEN));
  assert.equal(chargeRequest.recipient, lower(RECIPIENT));
  assert.equal(chargeRequest.methodDetails.permit2.permit2Address, lower(PERMIT2));
  assert.equal(chargeRequest.methodDetails.permit2.spender, lower(EXACT_SPENDER));
  assert.equal(chargeRequest.methodDetails.permit2.eip712Domain.verifyingContract, lower(PERMIT2));

  const uptoRequest = await challengeRequest(upto({ saClient: client }).bind(context())({
    amount: "2",
    currency: TOKEN,
    recipient: RECIPIENT,
    chainId: CHAIN_ID,
    measure: () => "1",
  }));
  assert.equal(uptoRequest.currency, lower(TOKEN));
  assert.equal(uptoRequest.recipient, lower(RECIPIENT));
  assert.equal(uptoRequest.methodDetails.permit2.permit2Address, lower(PERMIT2));
  assert.equal(uptoRequest.methodDetails.permit2.spender, lower(UPTO_SPENDER));
  assert.equal(uptoRequest.methodDetails.permit2.facilitator, lower(FACILITATOR));

  const sessionRequest = await challengeRequest(session({ saClient: client }).bind(context()).handle({
    amount: "1",
    currency: TOKEN,
    recipient: RECIPIENT,
    channelContract: CHANNEL_CONTRACT,
    chainId: CHAIN_ID,
  }), "POST");
  assert.equal(sessionRequest.currency, lower(TOKEN));
  assert.equal(sessionRequest.recipient, lower(RECIPIENT));
  assert.equal(sessionRequest.channelContract, lower(CHANNEL_CONTRACT));
  assert.equal(sessionRequest.methodDetails.escrowContract, lower(CHANNEL_CONTRACT));

  const subscriptionRequest = await challengeRequest(subscription({ saClient: client }).bind(context()).handle({
    amount: "1",
    currency: TOKEN,
    recipient: RECIPIENT,
    subscriptionContract: SUBSCRIPTION_CONTRACT,
    chainId: CHAIN_ID,
    periodMode: "fixed_seconds",
    periodSec: 60,
    maxPeriods: 3,
    plan: { id: `0x${"a".repeat(64)}`, tier: 1 },
  }), "POST");
  assert.equal(subscriptionRequest.currency, lower(TOKEN));
  assert.equal(subscriptionRequest.recipient, lower(RECIPIENT));
  assert.equal(subscriptionRequest.subscriptionContract, lower(SUBSCRIPTION_CONTRACT));
  assert.equal(subscriptionRequest.facilitator, lower(FACILITATOR));
});

test("supplied Permit2 method details are canonicalized without dropping extensions", async () => {
  const details = await resolveMethodDetails({}, "charge", CHAIN_ID, {
    chainId: CHAIN_ID,
    acceptedTypes: ["permit2"],
    extension: "preserved",
    permit2: {
      permit2Address: PERMIT2,
      spender: EXACT_SPENDER,
      facilitator: FACILITATOR,
      extension: "preserved",
      eip712Domain: { name: "Permit2", chainId: CHAIN_ID, verifyingContract: PERMIT2 },
    },
  });

  assert.equal(details.extension, "preserved");
  assert.equal(details.permit2.extension, "preserved");
  assert.equal(details.permit2.permit2Address, lower(PERMIT2));
  assert.equal(details.permit2.spender, lower(EXACT_SPENDER));
  assert.equal(details.permit2.facilitator, lower(FACILITATOR));
  assert.equal(details.permit2.eip712Domain.verifyingContract, lower(PERMIT2));
});
