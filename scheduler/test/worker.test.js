import test from "node:test";
import assert from "node:assert/strict";
import { webcrypto } from "node:crypto";
import worker, { parseCalendar, previousNormalSession, ALLOWED_CRONS } from "../src/index.js";


const calendar = [
  "trading_date,session_type,source_reference",
  "2026-11-13,NORMAL,NSE official calendar",
  "2026-11-16,NORMAL,NSE official calendar",
  "2026-11-17,NORMAL,NSE official calendar",
  "2026-11-18,NORMAL,NSE official calendar",
  "2026-11-19,NORMAL,NSE official calendar",
  "2026-11-20,NORMAL,NSE official calendar",
  "2026-11-25,NORMAL,NSE official calendar",
  "2026-11-26,NORMAL,NSE official calendar",
  "2026-11-27,NORMAL,NSE official calendar",
  "2026-11-30,NORMAL,NSE official calendar",
].join("\n");

async function fakeDate(iso, operation) {
  const NativeDate = globalThis.Date;
  const fixed = new NativeDate(iso).getTime();
  globalThis.Date = class extends NativeDate {
    constructor(...args) { super(...(args.length ? args : [fixed])); }
    static now() { return fixed; }
  };
  try { return await operation(); } finally { globalThis.Date = NativeDate; }
}
async function privateKeyPem() {
  const pair = await webcrypto.subtle.generateKey(
    { name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: Uint8Array.of(1, 0, 1), hash: "SHA-256" },
    true, ["sign", "verify"]
  );
  const der = new Uint8Array(await webcrypto.subtle.exportKey("pkcs8", pair.privateKey));
  let binary = "";
  for (const byte of der) binary += String.fromCharCode(byte);
  return "-----BEGIN PRIVATE KEY-----\n" + btoa(binary).match(/.{1,64}/g).join("\n") + "\n-----END PRIVATE KEY-----";
}
function encodedCalendar(text = calendar) {
  let binary = "";
  for (const byte of new TextEncoder().encode(text)) binary += String.fromCharCode(byte);
  return btoa(binary);
}
class MemoryD1 {
  constructor() { this.rows = new Map(); this.schemaReads = 0; this.invocationSchemaReads = 0; this.attemptSchemaReads = 0; }
  prepare(sql) {
    const db = this;
    return {
      async all() {
        if (sql === "SELECT session_date, run_id, status, claimed_at, updated_at FROM paper_cycle_claims LIMIT 0") {
          db.schemaReads++;
          return { results: [] };
        }
        if (sql === "SELECT invocation_id FROM scheduler_invocations LIMIT 0") {
          db.invocationSchemaReads++;
          return { results: [] };
        }
        if (sql === "SELECT session_date, slot, attempted_at, outcome FROM scheduler_attempts LIMIT 0") {
          db.attemptSchemaReads++;
          return { results: [] };
        }
        throw new Error("Unexpected read-only SQL in test fake");
      },
      bind(...args) {
        return {
          async all() {
            if (sql.startsWith("SELECT session_date FROM paper_cycle_claims WHERE session_date =")) {
              return { results: db.rows.has("claim:" + args[0]) ? [{ session_date: args[0] }] : [] };
            }
            throw new Error("Unexpected bound read-only SQL in test fake");
          },
          async run() {
            if (sql.startsWith("INSERT INTO scheduler_invocations")) {
              const key = "inv:" + args[0];
              db.rows.set(key, { id: args[0], date: args[2], slot: args[3], outcome: "STARTED", stage: "trigger", category: "received" });
              return { meta: { changes: 1 } };
            }
            if (sql.startsWith("UPDATE scheduler_invocations")) {
              const row = db.rows.get("inv:" + args[4]);
              if (!row) return { meta: { changes: 0 } };
              row.outcome = args[0]; row.stage = args[1]; row.category = args[2];
              return { meta: { changes: 1 } };
            }
            if (sql.startsWith("INSERT OR IGNORE INTO scheduler_attempts")) {
              const key = args[0] + ":" + args[1];
              if (db.rows.has("attempt:" + key)) return { meta: { changes: 0 } };
              db.rows.set("attempt:" + key, { date: args[0], slot: args[1], outcome: "DISPATCHING" });
              return { meta: { changes: 1 } };
            }
            if (sql.startsWith("UPDATE scheduler_attempts")) {
              const row = db.rows.get("attempt:" + args[1] + ":" + args[2]);
              if (!row) return { meta: { changes: 0 } };
              row.outcome = args[0];
              return { meta: { changes: 1 } };
            }
            if (sql.startsWith("INSERT OR IGNORE INTO paper_cycle_claims")) {
              const key = "claim:" + args[0];
              if (db.rows.has(key)) return { meta: { changes: 0 } };
              db.rows.set(key, { date: args[0], run: args[1], status: args[2] });
              return { meta: { changes: 1 } };
            }
            if (sql.startsWith("UPDATE paper_cycle_claims")) return { meta: { changes: 1 } };
            throw new Error("Unexpected SQL in test fake");
          },
        };
      },
    };
  }
}
function installFetchMock(options = {}) {
  const original = globalThis.fetch;
  let dispatches = 0;
  const requests = [];
  globalThis.fetch = async (url, requestOptions = {}) => {
    const target = String(url);
    requests.push(target);
    if (target.includes("/app/installations/")) {
      return options.installationResponse
        ? options.installationResponse(target, requestOptions)
        : Response.json({ token: "temporary-installation-token" });
    }
    if (target.includes("/contents/")) return Response.json({ encoding: "base64", content: encodedCalendar(options.calendar || calendar) });
    if (target.includes("/dispatches")) { dispatches++; return new Response(null, { status: 204 }); }
    throw new Error("Unexpected network request in test");
  };
  return { restore: () => { globalThis.fetch = original; }, dispatchCount: () => dispatches, requests: () => requests };
}
async function makeEnv() {
  return {
    GITHUB_APP_ID: "12345",
    GITHUB_INSTALLATION_ID: "67890",
    GITHUB_APP_PRIVATE_KEY: await privateKeyPem(),
    PAPER_SCHEDULER_CALLBACK_TOKEN: "callback-test-token",
    SCHEDULER_DRY_RUN_TOKEN: "dry-run-test-token",
    STATE_DB: new MemoryD1(),
  };
}

test("calendar rejects unknown schema and duplicate sessions", () => {
  assert.throws(() => parseCalendar("wrong-header\n"), /schema is unsupported/);
  assert.throws(() => parseCalendar(calendar + "\n2026-11-18,NORMAL,duplicate"), /invalid or duplicate/);
});
test("session selector chooses the previous completed NORMAL session", () => {
  const sessions = parseCalendar(calendar);
  assert.equal(previousNormalSession(sessions, "2026-11-18"), "2026-11-17");
  assert.equal(previousNormalSession(sessions, "2026-11-25"), "2026-11-20");
  assert.equal(previousNormalSession(sessions, "2026-11-24"), null);
});
test("only the three independent weekday slots are accepted", () => {
  assert.deepEqual([...ALLOWED_CRONS.entries()], [
    ["10 2 * * 2-6", "0740"],
    ["40 2 * * 2-6", "0810"],
    ["10 3 * * 2-6", "0840"],
  ]);
});
test("three trigger slots dispatch independently while duplicate slot delivery is suppressed", async () => {
  const mock = installFetchMock();
  try {
    const env = await makeEnv();
    await fakeDate("2026-11-18T02:10:00Z", async () => worker.scheduled({ cron: "10 2 * * 2-6" }, env));
    await fakeDate("2026-11-18T02:10:00Z", async () => worker.scheduled({ cron: "10 2 * * 2-6" }, env));
    await fakeDate("2026-11-18T02:40:00Z", async () => worker.scheduled({ cron: "40 2 * * 2-6" }, env));
    await fakeDate("2026-11-18T03:10:00Z", async () => worker.scheduled({ cron: "10 3 * * 2-6" }, env));
    assert.equal(mock.dispatchCount(), 3);
    const repoRequests = mock.requests().filter((url) => url.includes("/repos/"));
    assert.equal(repoRequests.length, 7);
    assert.ok(repoRequests.every((url) => url.startsWith("https://api.github.com/repos/sreerajrajeevan/swing-engine/")));
  } finally { mock.restore(); }
});
test("Monday through Friday trigger on the configured Cloudflare weekday range", async () => {
  const mock = installFetchMock();
  try {
    const env = await makeEnv();
    for (const day of ["16", "17", "18", "19", "20"]) {
      await fakeDate(`2026-11-${day}T02:10:00Z`, async () => worker.scheduled({ cron: "10 2 * * 2-6" }, env));
    }
    await fakeDate("2026-11-24T02:10:00Z", async () => worker.scheduled({ cron: "10 2 * * 2-6" }, env));
    assert.equal(mock.dispatchCount(), 5);
    assert.equal([...env.STATE_DB.rows.keys()].filter((key) => key.startsWith("attempt:")).length, 5);
    assert.equal([...env.STATE_DB.rows.values()].filter((row) => row.outcome === "DISPATCHED").length, 5);
  } finally { mock.restore(); }
});

test("Saturday and Sunday cannot dispatch even if the calendar labels them NORMAL", async () => {
  const weekendCalendar = calendar + "\n2026-11-21,NORMAL,test-only adverse calendar fixture\n2026-11-22,NORMAL,test-only adverse calendar fixture";
  const mock = installFetchMock({ calendar: weekendCalendar });
  try {
    const env = await makeEnv();
    await fakeDate("2026-11-21T02:10:00Z", async () => worker.scheduled({ cron: "10 2 * * 2-6" }, env));
    await fakeDate("2026-11-22T02:10:00Z", async () => worker.scheduled({ cron: "10 2 * * 2-6" }, env));
    assert.equal(mock.dispatchCount(), 0);
    assert.equal([...env.STATE_DB.rows.keys()].filter((key) => key.startsWith("attempt:")).length, 0);
    assert.equal([...env.STATE_DB.rows.values()].filter((row) => row.outcome === "SKIPPED").length, 2);
    assert.equal(mock.requests().length, 0);
  } finally { mock.restore(); }
});

test("legacy Sunday-through-Thursday and unknown cron strings cannot trigger paper dispatch", async () => {
  const mock = installFetchMock();
  try {
    const env = await makeEnv();
    for (const cron of ["10 2 * * 1-5", "40 2 * * 1-5", "10 3 * * 1-5", "0 2 * * 2-6"]) {
      await fakeDate("2026-11-18T02:10:00Z", async () => worker.scheduled({ cron }, env));
    }
    assert.equal(mock.dispatchCount(), 0);
    assert.equal([...env.STATE_DB.rows.keys()].filter((key) => key.startsWith("attempt:")).length, 0);
    assert.equal([...env.STATE_DB.rows.values()].filter((row) => row.outcome === "SKIPPED").length, 4);
    assert.equal(mock.requests().length, 0);
  } finally { mock.restore(); }
});

test("delayed trigger outside its slot window or after 09:15 IST is rejected", async () => {
  const mock = installFetchMock();
  try {
    const env = await makeEnv();
    await fakeDate("2026-11-30T03:21:00Z", async () => worker.scheduled({ cron: "10 3 * * 2-6" }, env));
    await fakeDate("2026-11-30T03:46:00Z", async () => worker.scheduled({ cron: "10 3 * * 2-6" }, env));
    assert.equal(mock.dispatchCount(), 0);
    assert.equal([...env.STATE_DB.rows.keys()].filter((key) => key.startsWith("attempt:")).length, 0);
    assert.equal([...env.STATE_DB.rows.values()].filter((row) => row.outcome === "SKIPPED").length, 2);
    assert.equal(mock.requests().length, 0);
  } finally { mock.restore(); }
});

test("session claim is unique and closed after the 09:15 IST cutoff", async () => {
  const mock = installFetchMock();
  try {
    const env = await makeEnv();
    const makeRequest = (runId) => new Request("https://worker.invalid/claim", {
      method: "POST",
      headers: { authorization: "Bearer callback-test-token", "content-type": "application/json" },
      body: JSON.stringify({ evaluation_session: "2026-11-17", run_id: runId }),
    });
    const first = await fakeDate("2026-11-18T02:10:00Z", async () => worker.fetch(makeRequest("1001"), env));
    assert.equal((await first.json()).allowed, true);
    const second = await fakeDate("2026-11-18T02:11:00Z", async () => worker.fetch(makeRequest("1002"), env));
    assert.equal((await second.json()).allowed, false);
    const late = await fakeDate("2026-11-18T03:46:00Z", async () => worker.fetch(makeRequest("1003"), env));
    assert.equal((await late.json()).allowed, false);
  } finally { mock.restore(); }
});

test("read-only claim diagnostic verifies callback, app, calendar and D1 schema without writes", async () => {
  const mock = installFetchMock();
  try {
    const env = await makeEnv();
    const request = new Request("https://worker.invalid/claim-check", {
      method: "POST",
      headers: { authorization: "Bearer callback-test-token", "content-type": "application/json" },
      body: "{}",
    });
    const result = await worker.fetch(request, env);
    assert.equal(result.status, 200);
    const body = await result.json();
    assert.equal(body.ok, true);
    assert.equal(body.callback_authorization, "PASS");
    assert.equal(body.github_app, "PASS");
    assert.equal(body.pinned_calendar, "PASS");
    assert.equal(body.d1_claim_schema_read, "PASS");
    assert.equal(body.writes, "NONE");
    assert.equal(env.STATE_DB.schemaReads, 1);
    assert.equal(env.STATE_DB.invocationSchemaReads, 1);
    assert.equal(env.STATE_DB.rows.size, 0);
    assert.equal(mock.dispatchCount(), 0);
  } finally { mock.restore(); }
});

test("read-only claim diagnostic reports GitHub App HTTP status without leaking response body", async () => {
  const mock = installFetchMock({
    installationResponse: async () => new Response(JSON.stringify({ message: "sensitive provider response must not leak" }), { status: 403 }),
  });
  try {
    const env = await makeEnv();
    const request = new Request("https://worker.invalid/claim-check", {
      method: "POST",
      headers: { authorization: "Bearer callback-test-token", "content-type": "application/json" },
      body: "{}",
    });
    const result = await worker.fetch(request, env);
    assert.equal(result.status, 503);
    const body = await result.json();
    assert.equal(body.stage, "github_app_auth");
    assert.equal(body.category, "installation_token_http_error");
    assert.equal(body.http_status, 403);
    assert.equal(body.writes, "NONE");
    assert.equal(JSON.stringify(body).includes("sensitive provider response"), false);
    assert.equal(env.STATE_DB.schemaReads, 0);
    assert.equal(env.STATE_DB.rows.size, 0);
    assert.equal(mock.dispatchCount(), 0);
  } finally { mock.restore(); }
});

test("read-only claim diagnostic classifies unusable private key without a network call", async () => {
  const mock = installFetchMock();
  try {
    const env = await makeEnv();
    env.GITHUB_APP_PRIVATE_KEY = "test-only invalid key";
    const request = new Request("https://worker.invalid/claim-check", {
      method: "POST",
      headers: { authorization: "Bearer callback-test-token", "content-type": "application/json" },
      body: "{}",
    });
    const result = await worker.fetch(request, env);
    assert.equal(result.status, 503);
    const body = await result.json();
    assert.equal(body.stage, "github_app_auth");
    assert.equal(body.category, "private_key_unusable");
    assert.equal(body.writes, "NONE");
    assert.equal(env.STATE_DB.schemaReads, 0);
    assert.equal(env.STATE_DB.rows.size, 0);
    assert.equal(mock.requests().length, 0);
  } finally { mock.restore(); }
});

test("read-only claim diagnostic rejects a bad callback token before any other access", async () => {
  const mock = installFetchMock();
  try {
    const env = await makeEnv();
    const request = new Request("https://worker.invalid/claim-check", {
      method: "POST",
      headers: { authorization: "Bearer wrong-token", "content-type": "application/json" },
      body: "{}",
    });
    const result = await worker.fetch(request, env);
    assert.equal(result.status, 401);
    assert.equal((await result.json()).stage, "callback_authorization");
    assert.equal(env.STATE_DB.schemaReads, 0);
    assert.equal(env.STATE_DB.rows.size, 0);
    assert.equal(mock.requests().length, 0);
  } finally { mock.restore(); }
});


test("scheduled authentication failures are recorded before credentials are used", async () => {
  const mock = installFetchMock();
  try {
    const env = await makeEnv();
    env.GITHUB_APP_ID = "";
    await assert.rejects(
      fakeDate("2026-11-30T02:10:00Z", async () => worker.scheduled({ cron: "10 2 * * 2-6", scheduledTime: Date.parse("2026-11-30T02:10:00Z") }, env)),
      /GitHub App authentication/
    );
    const invocations = [...env.STATE_DB.rows.values()].filter((row) => row.id);
    assert.equal(invocations.length, 1);
    assert.equal(invocations[0].outcome, "FAILED");
    assert.equal(invocations[0].stage, "github_app_auth");
    assert.equal(invocations[0].category, "credentials_missing");
    assert.equal([...env.STATE_DB.rows.keys()].filter((key) => key.startsWith("attempt:")).length, 0);
    assert.equal(mock.requests().length, 0);
  } finally { mock.restore(); }
});

test("read-only production health verifies app, pinned calendar and D1 schemas without writes", async () => {
  const mock = installFetchMock();
  try {
    const env = await makeEnv();
    const result = await worker.fetch(new Request("https://worker.invalid/health"), env);
    assert.equal(result.status, 200);
    const body = await result.json();
    assert.equal(body.status, "ok");
    assert.equal(body.trading, false);
    assert.equal(body.checks.github_app, "PASS");
    assert.equal(body.checks.pinned_calendar, "PASS");
    assert.equal(body.checks.d1_schema, "PASS");
    assert.equal(env.STATE_DB.schemaReads, 1);
    assert.equal(env.STATE_DB.invocationSchemaReads, 1);
    assert.equal(env.STATE_DB.attemptSchemaReads, 1);
    assert.equal(env.STATE_DB.rows.size, 0);
    assert.equal(mock.dispatchCount(), 0);
  } finally { mock.restore(); }
});

test("callback token can request only the non-trading test dispatch", async () => {
  const mock = installFetchMock();
  try {
    const env = await makeEnv();
    const request = new Request("https://worker.invalid/test-dispatch", {
      method: "POST",
      headers: { authorization: "Bearer callback-test-token" },
    });
    const result = await worker.fetch(request, env);
    assert.equal(result.status, 200);
    assert.deepEqual(await result.json(), { dispatched: true, operation: "dry-run" });
    assert.equal(mock.dispatchCount(), 1);
    assert.equal(env.STATE_DB.rows.size, 0);
    const dispatchUrl = mock.requests().find((url) => url.includes("/dispatches"));
    assert.ok(dispatchUrl);
  } finally { mock.restore(); }
});
