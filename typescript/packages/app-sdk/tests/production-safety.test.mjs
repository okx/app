import test from "node:test";
import assert from "node:assert/strict";
import { App, AppSaApiClient, MemoryOfferStore } from "../dist/index.js";

test("production mode requires an explicit store and signed challenges", () => {
  assert.throws(() => App.create({ methods: [], realm: "merchant.test", mode: "production" }), /OfferStore/);
  assert.throws(
    () => App.create({
      methods: [], realm: "merchant.test", mode: "production",
      store: new MemoryOfferStore(), secretKey: "test-only-challenge-key",
    }),
    /durable OfferStore/,
  );
  const explicitStore = {
    get: async () => undefined,
    update: async (_id, fn) => fn(undefined),
    list: async () => [],
    remove: async () => {},
    executeAtomically: async (_id, fn) => fn(),
  };
  assert.throws(
    () => App.create({ methods: [], realm: "merchant.test", mode: "production", store: explicitStore }),
    /secretKey/,
  );
  assert.doesNotThrow(() => App.create({
    methods: [],
    realm: "merchant.test",
    mode: "production",
    store: explicitStore,
    secretKey: "test-only-challenge-key",
  }));
});

const configurationStore = {
  get: async () => undefined,
  update: async (_id, fn) => fn(undefined),
  list: async () => [],
  remove: async () => {},
  executeAtomically: async (_id, fn) => fn(),
};
// Public, synthetic unit-test data only. Never a Seller or API credential.
const fixtureKey = "test-only-challenge-binding";

test("explicit empty or malformed active challenge keys fail before method binding in both modes", () => {
  for (const mode of ["development", "production"]) {
    for (const secretKey of ["", " \t\n", new Uint8Array(), null, 42, {}, []]) {
      let bound = false;
      assert.throws(() => App.create({
        mode, realm: "merchant.test", store: configurationStore, secretKey,
        methods: [{ intent: "probe", bind() { bound = true; } }],
      }), /secretKey must be a non-empty/);
      assert.equal(bound, false);
    }
  }
});

test("rotation keys reject empty entries and malformed collections before binding", () => {
  for (const mode of ["development", "production"]) {
    for (const previousSecretKeys of [[""], [" \n"], [new Uint8Array()], [null], [42], null, fixtureKey]) {
      let bound = false;
      assert.throws(() => App.create({
        mode, realm: "merchant.test", store: configurationStore, secretKey: fixtureKey,
        previousSecretKeys, methods: [{ intent: "probe", bind() { bound = true; } }],
      }), /previousSecretKeys/);
      assert.equal(bound, false);
    }
  }
});

test("rotation still requires an active key; unsigned development remains explicit", () => {
  assert.throws(() => App.create({
    methods: [], realm: "merchant.test", previousSecretKeys: [fixtureKey],
  }), /requires an active secretKey/);
  assert.doesNotThrow(() => App.create({ methods: [], realm: "merchant.test" }));
  assert.doesNotThrow(() => App.create({ methods: [], realm: "merchant.test", previousSecretKeys: [] }));
});

test("valid string and byte challenge keys retain their exact bytes and rotation order", () => {
  const bytes = new TextEncoder().encode(fixtureKey);
  for (const mode of ["development", "production"]) {
    for (const secretKey of [fixtureKey, ` ${fixtureKey} `, bytes]) {
      const previousSecretKeys = [bytes, fixtureKey];
      const app = App.create({
        mode, realm: "merchant.test", store: configurationStore, secretKey, previousSecretKeys,
        methods: [{ intent: "probe", bind: (ctx) => ctx }],
      });
      assert.strictEqual(app.probe.secretKey, secretKey);
      assert.strictEqual(app.probe.previousSecretKeys, previousSecretKeys);
    }
  }
});

test("Facilitator onError bodies are redacted by default", async () => {
  const originalFetch = globalThis.fetch;
  const seen = [];
  globalThis.fetch = async () => new Response('{"signature":"sensitive"}', { status: 400 });
  try {
    const client = new AppSaApiClient({
      apiKey: "test-key",
      secretKey: "test-secret",
      passphrase: "test-passphrase",
      onError: (info) => seen.push(info),
    });
    await assert.rejects(client.verify({ challenge: {}, payload: { signature: "sensitive" } }));
    assert.equal(seen[0].requestBody, "[REDACTED]");
    assert.equal(seen[0].responseBody, "[REDACTED]");
  } finally {
    globalThis.fetch = originalFetch;
  }
});
