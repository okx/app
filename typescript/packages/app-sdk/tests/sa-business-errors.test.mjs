import test from "node:test";
import assert from "node:assert/strict";
import { AppSaApiClient } from "../dist/index.js";

async function withEnvelope(envelope, run) {
  const originalFetch = globalThis.fetch;
  const seen = [];
  globalThis.fetch = async () => new Response(JSON.stringify(envelope), { status: 200 });
  const client = new AppSaApiClient({ apiKey: "", secretKey: "", passphrase: "",
    onError: (info) => seen.push(info) });
  // This is a pure HTTP-response unit test. Do not create credentials or call a real backend.
  client.createHeaders = async () => ({ "content-type": "application/json" });
  try { await run(client, seen); } finally { globalThis.fetch = originalFetch; }
}

test("HTTP 200 missing subscription terms is a non-retriable invalid_params and emits a redacted error", async () => {
  const message = "Invalid challenge.request: missing termsDeadline";
  await withEnvelope({ code: "50000", data: null, msg: message }, async (client, seen) => {
    await assert.rejects(client.settle({ challenge: {}, payload: {} }), (error) =>
      error.reason === "invalid_params" && !error.retriable && error.message === "invalid_params");
    assert.equal(seen.length, 1);
    assert.equal(seen[0].httpStatus, 200);
    assert.equal(seen[0].errorReason, "invalid_params");
    assert.equal(seen[0].businessCode, "50000");
    assert.equal(seen[0].requestBody, "[REDACTED]");
    assert.equal(seen[0].responseBody, "[REDACTED]");
  });
});

test("Facilitator explicit error reasons and recognized string business codes are preserved", async () => {
  for (const envelope of [
    { code: 42, errorReason: "signature_invalid", msg: "rejected" },
    { code: 42, error_reason: "signature_invalid", msg: "rejected" },
    { code: "invalid_params", errorReason: "signature_invalid", msg: "rejected" },
    { code: "signature_invalid", msg: "rejected" },
    { code: "APP_PAY_INVALID_PARAMS", msg: "rejected" },
  ]) {
    await withEnvelope(envelope, async (client) => {
      await assert.rejects(client.capabilities(), (error) =>
        error.reason === (envelope.code === "APP_PAY_INVALID_PARAMS" ? "invalid_params" : "signature_invalid") &&
        error.message === error.reason && !error.retriable);
    });
  }
});

test("undocumented numeric errors are not guessed, while direct and envelope successes still work", async () => {
  await withEnvelope({ code: 98765, msg: "unknown business failure" }, async (client, seen) => {
    await assert.rejects(client.capabilities(), (error) => error.reason === "internal_error");
    assert.equal(seen[0].businessCode, 98765);
  });
  for (const envelope of [{ code: 0, data: { protocol: "app/1" } },
    { code: "0", data: { protocol: "app/1" } }, { protocol: "app/1" }]) {
    await withEnvelope(envelope, async (client, seen) => {
      assert.deepEqual(await client.capabilities(), { protocol: "app/1" });
      assert.equal(seen.length, 0);
    });
  }
});

test("unknown Facilitator codes and messages stay out of exceptions and default diagnostics", async () => {
  await withEnvelope({ code: "private code", errorReason: "private reason", msg: "private details" },
    async (client, seen) => {
      await assert.rejects(client.capabilities(), {
        reason: "internal_error", message: "internal_error", retriable: true,
      });
      assert.equal(seen.length, 1);
      assert.equal(seen[0].errorReason, "internal_error");
      assert.doesNotMatch(JSON.stringify(seen), /private/);
    });
});

test("direct and wrapped verification errors expose only known protocol reasons", async () => {
  const rejection = { valid: false, error_reason: "insufficient_balance", error_message: "private details" };
  for (const input of [rejection, { code: "0", data: rejection }]) {
    await withEnvelope(input, async (client) => {
      assert.deepEqual(await client.verify({ challenge: {}, payload: {} }), {
        valid: false, errorReason: "insufficient_balance", errorMessage: "insufficient_balance",
      });
    });
  }
});
