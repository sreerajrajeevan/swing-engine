const API = "https://api.github.com";
const OWNER = "sreerajrajeevan";
const REPOSITORY = "swing-engine";
const WORKFLOW = "paper-cycle.yml";
const CALENDAR_PATH = "backend/src/main/resources/market-data/nse-equity-sessions-2022-2026.csv";
const ALLOWED_CRONS = new Map([
  ["10 2 * * 2-6", "0740"],
  ["40 2 * * 2-6", "0810"],
  ["10 3 * * 2-6", "0840"],
]);
const ZONE = "Asia/Kolkata";
const OPEN_CUTOFF_MINUTES = 9 * 60 + 15;

function base64Url(bytes) {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/=/g, "").replace(/\+/g, "-").replace(/\//g, "_");
}
function encodeJson(value) {
  return base64Url(new TextEncoder().encode(JSON.stringify(value)));
}
function derLength(length) {
  if (length < 128) return Uint8Array.of(length);
  const out = [];
  while (length > 0) { out.unshift(length & 255); length >>>= 8; }
  return Uint8Array.of(0x80 | out.length, ...out);
}
function der(tag, bytes) {
  return Uint8Array.of(tag, ...derLength(bytes.length), ...bytes);
}
function concat(...parts) {
  const output = new Uint8Array(parts.reduce((size, item) => size + item.length, 0));
  let offset = 0;
  for (const part of parts) { output.set(part, offset); offset += part.length; }
  return output;
}
function pemPkcs8(pem) {
  const body = pem.replace(/-----BEGIN [^-]+-----/g, "").replace(/-----END [^-]+-----/g, "").replace(/\s/g, "");
  const raw = Uint8Array.from(atob(body), (char) => char.charCodeAt(0));
  if (pem.includes("BEGIN PRIVATE KEY")) return raw;
  if (!pem.includes("BEGIN RSA PRIVATE KEY")) throw new Error("Unsupported GitHub App key format");
  const algorithm = Uint8Array.of(0x30, 0x0d, 0x06, 0x09, 0x2a, 0x86, 0x48, 0x86, 0xf7, 0x0d, 0x01, 0x01, 0x01, 0x05, 0x00);
  return der(0x30, concat(Uint8Array.of(0x02, 0x01, 0x00), algorithm, der(0x04, raw)));
}
class SafeAppAuthError extends Error {
  constructor(category, status = null) {
    super("GitHub App authentication failed");
    this.category = category;
    this.status = status;
  }
}
async function createAppToken(env) {
  if (!env.GITHUB_APP_ID || !env.GITHUB_INSTALLATION_ID || !env.GITHUB_APP_PRIVATE_KEY) {
    throw new SafeAppAuthError("credentials_missing");
  }
  const now = Math.floor(Date.now() / 1000);
  const unsigned = encodeJson({ alg: "RS256", typ: "JWT" }) + "." +
    encodeJson({ iat: now - 30, exp: now + 8 * 60, iss: env.GITHUB_APP_ID });
  let key;
  try {
    key = await crypto.subtle.importKey(
      "pkcs8", pemPkcs8(env.GITHUB_APP_PRIVATE_KEY),
      { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"]
    );
  } catch {
    throw new SafeAppAuthError("private_key_unusable");
  }
  let signature;
  try {
    signature = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, new TextEncoder().encode(unsigned));
  } catch {
    throw new SafeAppAuthError("private_key_sign_failed");
  }
  const jwt = unsigned + "." + base64Url(new Uint8Array(signature));
  let tokenResponse;
  try {
    tokenResponse = await fetch(API + "/app/installations/" + encodeURIComponent(env.GITHUB_INSTALLATION_ID) + "/access_tokens", {
      method: "POST",
      headers: { Authorization: "Bearer " + jwt, Accept: "application/vnd.github+json", "X-GitHub-Api-Version": "2022-11-28", "User-Agent": "swing-engine-paper-scheduler" },
    });
  } catch {
    throw new SafeAppAuthError("github_api_unreachable");
  }
  if (!tokenResponse.ok) throw new SafeAppAuthError("installation_token_http_error", tokenResponse.status);
  let body;
  try {
    body = await tokenResponse.json();
  } catch {
    throw new SafeAppAuthError("installation_token_invalid_response");
  }
  if (!body.token || typeof body.token !== "string") throw new SafeAppAuthError("installation_token_missing");
  return body.token;
}
async function gh(token, path, options = {}) {
  const response = await fetch(API + path, {
    ...options,
    headers: {
      Authorization: "Bearer " + token,
      Accept: "application/vnd.github+json",
      "X-GitHub-Api-Version": "2022-11-28",
      "User-Agent": "swing-engine-paper-scheduler",
      ...(options.headers || {}),
    },
  });
  if (!response.ok) throw new Error("GitHub API request failed with HTTP " + response.status);
  if (response.status === 204) return null;
  return response.json();
}
function istParts(instant) {
  const parts = new Intl.DateTimeFormat("en-CA", {
    timeZone: ZONE, year: "numeric", month: "2-digit", day: "2-digit", weekday: "short",
    hour: "2-digit", minute: "2-digit", hourCycle: "h23",
  }).formatToParts(instant);
  return Object.fromEntries(parts.map((part) => [part.type, part.value]));
}
function parseCalendar(text) {
  const lines = text.trim().split(/\r?\n/);
  if (lines.shift() !== "trading_date,session_type,source_reference") throw new Error("NSE calendar schema is unsupported");
  const sessions = new Map();
  for (const line of lines) {
    if (!line) continue;
    const match = line.match(/^(\d{4}-\d{2}-\d{2}),(NORMAL|SPECIAL),.+$/);
    if (!match || sessions.has(match[1])) throw new Error("NSE calendar has an invalid or duplicate row");
    sessions.set(match[1], match[2]);
  }
  if (!sessions.size) throw new Error("NSE calendar is empty");
  return sessions;
}
async function loadCalendar(token) {
  const path = "/repos/" + OWNER + "/" + REPOSITORY + "/contents/" + CALENDAR_PATH + "?ref=643ef5994a948f73b636fa864721d5ad474c2806";
  const file = await gh(token, path);
  if (!file.content || file.encoding !== "base64") throw new Error("Pinned NSE calendar is unavailable");
  const binary = atob(file.content.replace(/\n/g, ""));
  const bytes = Uint8Array.from(binary, (char) => char.charCodeAt(0));
  return parseCalendar(new TextDecoder().decode(bytes));
}
function previousNormalSession(sessions, today) {
  if (sessions.get(today) !== "NORMAL") return null;
  const prior = [...sessions.keys()].filter((day) => day < today).sort().reverse();
  if (!prior.length || sessions.get(prior[0]) !== "NORMAL") return null;
  return prior[0];
}
function response(body, status = 200) {
  return new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json", "cache-control": "no-store" } });
}
async function dispatch(token, operation, session, slot) {
  await gh(token, "/repos/" + OWNER + "/" + REPOSITORY + "/actions/workflows/" + WORKFLOW + "/dispatches", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ ref: "main", inputs: { operation, evaluation_session: session, attempt_slot: slot } }),
  });
}
async function claimCheck(request, env) {
  if (!await authorized(request, env.PAPER_SCHEDULER_CALLBACK_TOKEN)) {
    console.log("claim_check blocked stage=callback_authorization");
    return response({ ok: false, stage: "callback_authorization", writes: "NONE" }, 401);
  }
  let token;
  try {
    token = await createAppToken(env);
  } catch (error) {
    const category = error instanceof SafeAppAuthError ? error.category : "unexpected";
    const status = error instanceof SafeAppAuthError ? error.status : null;
    console.log("claim_check blocked stage=github_app_auth category=" + category +
      (status === null ? "" : " http_status=" + status));
    return response({
      ok: false,
      stage: "github_app_auth",
      category,
      http_status: status,
      writes: "NONE",
    }, 503);
  }
  let sessions;
  try {
    sessions = await loadCalendar(token);
  } catch {
    console.log("claim_check blocked stage=pinned_calendar");
    return response({ ok: false, stage: "pinned_calendar", writes: "NONE" }, 503);
  }
  try {
    await env.STATE_DB.prepare(
      "SELECT session_date, run_id, status, claimed_at, updated_at FROM paper_cycle_claims LIMIT 0"
    ).all();
    await env.STATE_DB.prepare("SELECT invocation_id FROM scheduler_invocations LIMIT 0").all();
  } catch {
    console.log("claim_check blocked stage=d1_claim_schema_read");
    return response({ ok: false, stage: "d1_claim_schema_read", writes: "NONE" }, 503);
  }
  console.log("claim_check callback=ok github_app=ok calendar=ok d1_schema_read=ok writes=none");
  return response({
    ok: true,
    callback_authorization: "PASS",
    github_app: "PASS",
    pinned_calendar: "PASS",
    d1_claim_schema_read: "PASS",
    calendar_session_count: sessions.size,
    writes: "NONE",
  });
}

async function claim(request, env) {
  if (!await authorized(request, env.PAPER_SCHEDULER_CALLBACK_TOKEN)) return response({ error: "unauthorized" }, 401);
  const data = await request.json().catch(() => null);
  if (!data || !/^\d{4}-\d{2}-\d{2}$/.test(data.evaluation_session || "") || !/^\d+$/.test(String(data.run_id || ""))) {
    return response({ error: "invalid_request" }, 400);
  }
  const token = await createAppToken(env);
  const sessions = await loadCalendar(token);
  const now = new Date();
  const local = istParts(now);
  const minute = Number(local.hour) * 60 + Number(local.minute);
  if (minute >= OPEN_CUTOFF_MINUTES || previousNormalSession(sessions, local.year + "-" + local.month + "-" + local.day) !== data.evaluation_session) {
    return response({ allowed: false, reason: "not_current_preopen_session" }, 200);
  }
  const result = await env.STATE_DB.prepare(
    "INSERT OR IGNORE INTO paper_cycle_claims(session_date, run_id, status, claimed_at) VALUES(?, ?, 'CLAIMED', ?)"
  ).bind(data.evaluation_session, String(data.run_id), now.toISOString()).run();
  const allowed = Number(result.meta?.changes || 0) === 1;
  return response({ allowed, reason: allowed ? "unique_session_claim" : "session_already_claimed" });
}
async function authorized(request, expected) {
  if (!expected) return false;
  const supplied = request.headers.get("authorization") || "";
  const candidate = supplied.startsWith("Bearer ") ? supplied.slice(7) : "";
  const [left, right] = await Promise.all([
    crypto.subtle.digest("SHA-256", new TextEncoder().encode(candidate)),
    crypto.subtle.digest("SHA-256", new TextEncoder().encode(expected)),
  ]);
  const a = new Uint8Array(left), b = new Uint8Array(right);
  let mismatch = a.length ^ b.length;
  for (let i = 0; i < Math.min(a.length, b.length); i++) mismatch |= a[i] ^ b[i];
  return mismatch === 0;
}
async function complete(request, env) {
  if (!await authorized(request, env.PAPER_SCHEDULER_CALLBACK_TOKEN)) return response({ error: "unauthorized" }, 401);
  const data = await request.json().catch(() => null);
  if (!data || !/^\d{4}-\d{2}-\d{2}$/.test(data.evaluation_session || "") || !/^\d+$/.test(String(data.run_id || ""))) {
    return response({ error: "invalid_request" }, 400);
  }
  const status = data.status === "COMPLETED" ? "COMPLETED" : "FAILED_AFTER_CLAIM";
  const result = await env.STATE_DB.prepare(
    "UPDATE paper_cycle_claims SET status = ?, updated_at = ? WHERE session_date = ? AND run_id = ? AND status = 'CLAIMED'"
  ).bind(status, new Date().toISOString(), data.evaluation_session, String(data.run_id)).run();
  return response({ updated: Number(result.meta?.changes || 0) === 1 });
}
async function logInvocation(env, invocation) {
  await env.STATE_DB.prepare(
    "INSERT INTO scheduler_invocations(invocation_id, scheduled_at, session_date, slot, outcome, stage, category, updated_at) VALUES(?, ?, ?, ?, 'STARTED', 'trigger', 'received', ?)"
  ).bind(invocation.id, invocation.scheduledAt, invocation.sessionDate, invocation.slot, invocation.scheduledAt).run();
}
async function updateInvocation(env, invocation, outcome, stage, category) {
  await env.STATE_DB.prepare(
    "UPDATE scheduler_invocations SET outcome = ?, stage = ?, category = ?, updated_at = ? WHERE invocation_id = ?"
  ).bind(outcome, stage, category, new Date().toISOString(), invocation.id).run();
}
async function scheduled(controller, env) {
  const slot = ALLOWED_CRONS.get(controller.cron) || "unmapped";
  const now = new Date();
  const local = istParts(now);
  const localDate = local.year + "-" + local.month + "-" + local.day;
  let scheduledAt = now.toISOString();
  try {
    const candidate = new Date(Number(controller.scheduledTime));
    if (Number.isFinite(candidate.getTime())) scheduledAt = candidate.toISOString();
  } catch { /* retain the observed invocation time */ }
  const invocation = { id: crypto.randomUUID(), scheduledAt, sessionDate: localDate, slot };
  try {
    await logInvocation(env, invocation);
  } catch {
    console.error("scheduler_invocation stage=d1_invocation_insert category=unavailable slot=" + slot);
    throw new Error("Scheduler invocation could not be recorded");
  }
  const finish = async (outcome, stage, category) => {
    try { await updateInvocation(env, invocation, outcome, stage, category); }
    catch {
      console.error("scheduler_invocation stage=d1_invocation_update category=unavailable slot=" + slot);
      throw new Error("Scheduler invocation status could not be recorded");
    }
  };
  if (slot === "unmapped") {
    await finish("SKIPPED", "cron_validation", "unknown_cron");
    console.log("scheduler_invocation slot=unmapped stage=cron_validation category=unknown_cron outcome=SKIPPED");
    return;
  }
  if (!["Mon", "Tue", "Wed", "Thu", "Fri"].includes(local.weekday)) {
    await finish("SKIPPED", "weekday_check", "non_trading_weekday");
    console.log("scheduler_invocation slot=" + slot + " stage=weekday_check category=non_trading_weekday outcome=SKIPPED");
    return;
  }
  const minute = Number(local.hour) * 60 + Number(local.minute);
  const slotMinute = slot === "0740" ? 460 : slot === "0810" ? 490 : 520;
  if (minute < slotMinute || minute > slotMinute + 10 || minute >= OPEN_CUTOFF_MINUTES) {
    await finish("SKIPPED", "timing_guard", "outside_slot_or_cutoff");
    console.log("scheduler_invocation slot=" + slot + " stage=timing_guard category=outside_slot_or_cutoff outcome=SKIPPED");
    return;
  }

  let token;
  try { token = await createAppToken(env); }
  catch (error) {
    const category = error instanceof SafeAppAuthError ? error.category : "unexpected";
    await finish("FAILED", "github_app_auth", category);
    console.error("scheduler_invocation slot=" + slot + " stage=github_app_auth category=" + category + " outcome=FAILED");
    throw new Error("Scheduled dispatch blocked at GitHub App authentication");
  }

  let sessions;
  try { sessions = await loadCalendar(token); }
  catch {
    await finish("FAILED", "pinned_calendar", "unavailable_or_invalid");
    console.error("scheduler_invocation slot=" + slot + " stage=pinned_calendar category=unavailable_or_invalid outcome=FAILED");
    throw new Error("Scheduled dispatch blocked at pinned NSE calendar");
  }
  const evaluationSession = previousNormalSession(sessions, localDate);
  if (!evaluationSession) {
    await finish("SKIPPED", "nse_calendar", "not_normal_or_unsupported_session");
    console.log("scheduler_invocation slot=" + slot + " stage=nse_calendar category=not_normal_or_unsupported_session outcome=SKIPPED");
    return;
  }

  // Detect a missed prior cycle without replaying it; current session processing remains independent.
  const priorEvaluation = previousNormalSession(sessions, evaluationSession);
  if (priorEvaluation) {
    try {
      const priorClaim = await env.STATE_DB.prepare(
        "SELECT session_date FROM paper_cycle_claims WHERE session_date = ? LIMIT 1"
      ).bind(priorEvaluation).all();
      if (!(priorClaim.results || []).length) {
        console.error("scheduler_missing_paper_run session=" + priorEvaluation + " detected_on=" + localDate + " action=none_no_backfill");
      }
    } catch {
      await finish("FAILED", "d1_missing_run_check", "unavailable");
      console.error("scheduler_invocation slot=" + slot + " stage=d1_missing_run_check category=unavailable outcome=FAILED");
      throw new Error("Scheduled dispatch blocked at D1 monitoring check");
    }
  }

  let inserted;
  try {
    inserted = await env.STATE_DB.prepare(
      "INSERT OR IGNORE INTO scheduler_attempts(session_date, slot, attempted_at, outcome) VALUES(?, ?, ?, 'DISPATCHING')"
    ).bind(localDate, slot, now.toISOString()).run();
  } catch {
    await finish("FAILED", "d1_slot_claim", "unavailable");
    console.error("scheduler_invocation slot=" + slot + " stage=d1_slot_claim category=unavailable outcome=FAILED");
    throw new Error("Scheduled dispatch blocked at D1 slot claim");
  }
  if (Number(inserted.meta?.changes || 0) !== 1) {
    await finish("DUPLICATE", "d1_slot_claim", "already_recorded");
    console.log("scheduler_invocation slot=" + slot + " stage=d1_slot_claim category=already_recorded outcome=DUPLICATE");
    return;
  }
  try {
    await dispatch(token, "paper-cycle", evaluationSession, slot);
    await env.STATE_DB.prepare(
      "UPDATE scheduler_attempts SET outcome = 'DISPATCHED' WHERE session_date = ? AND slot = ?"
    ).bind(localDate, slot).run();
    await finish("DISPATCHED", "github_workflow_dispatch", "accepted");
    console.log("scheduler_invocation slot=" + slot + " session=" + localDate + " evaluation_session=" + evaluationSession + " stage=github_workflow_dispatch category=accepted outcome=DISPATCHED");
  } catch {
    try {
      await env.STATE_DB.prepare(
        "UPDATE scheduler_attempts SET outcome = 'DISPATCH_FAILED' WHERE session_date = ? AND slot = ?"
      ).bind(localDate, slot).run();
    } catch { /* the invocation log below preserves the failure category */ }
    await finish("FAILED", "github_workflow_dispatch", "request_failed");
    console.error("scheduler_invocation slot=" + slot + " stage=github_workflow_dispatch category=request_failed outcome=FAILED");
    throw new Error("Scheduled workflow dispatch failed");
  }
}
async function health(env) {
  const checks = { worker: "PASS", github_app: "NOT_CHECKED", pinned_calendar: "NOT_CHECKED", d1_schema: "NOT_CHECKED" };
  try {
    const token = await createAppToken(env);
    checks.github_app = "PASS";
    try {
      const sessions = await loadCalendar(token);
      checks.pinned_calendar = sessions.size > 0 ? "PASS" : "FAIL";
    } catch { checks.pinned_calendar = "FAIL"; }
  } catch (error) {
    checks.github_app = error instanceof SafeAppAuthError ? error.category : "unexpected";
  }
  try {
    await env.STATE_DB.prepare("SELECT invocation_id FROM scheduler_invocations LIMIT 0").all();
    await env.STATE_DB.prepare("SELECT session_date, slot, attempted_at, outcome FROM scheduler_attempts LIMIT 0").all();
    await env.STATE_DB.prepare("SELECT session_date, run_id, status, claimed_at, updated_at FROM paper_cycle_claims LIMIT 0").all();
    checks.d1_schema = "PASS";
  } catch { checks.d1_schema = "FAIL"; }
  const ok = Object.values(checks).every((check) => check === "PASS");
  return response({ status: ok ? "ok" : "blocked", trading: false, checks }, ok ? 200 : 503);
}
async function testDispatch(request, env) {
  const dryRunAuthorized = await authorized(request, env.SCHEDULER_DRY_RUN_TOKEN) ||
    await authorized(request, env.PAPER_SCHEDULER_CALLBACK_TOKEN);
  if (!dryRunAuthorized) return response({ error: "unauthorized" }, 401);
  let token;
  try { token = await createAppToken(env); }
  catch (error) {
    const category = error instanceof SafeAppAuthError ? error.category : "unexpected";
    console.log("test_dispatch blocked stage=github_app_auth category=" + category);
    return response({ error: "github_app_auth", category }, 503);
  }
  const local = istParts(new Date());
  const session = local.year + "-" + local.month + "-" + local.day;
  try {
    await dispatch(token, "dry-run", session, "dry-run");
    console.log("test_dispatch operation=dry-run accepted");
    return response({ dispatched: true, operation: "dry-run" });
  } catch {
    console.log("test_dispatch blocked stage=github_workflow_dispatch category=request_failed");
    return response({ error: "github_workflow_dispatch", category: "request_failed" }, 503);
  }
}
export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (request.method === "GET" && url.pathname === "/health") return health(env);
    if (request.method === "POST" && url.pathname === "/test-dispatch") return testDispatch(request, env);
    if (request.method === "POST" && url.pathname === "/claim-check") return claimCheck(request, env);
    if (request.method === "POST" && url.pathname === "/claim") return claim(request, env);
    if (request.method === "POST" && url.pathname === "/complete") return complete(request, env);
    return response({ error: "not_found" }, 404);
  },
  async scheduled(controller, env) {
    await scheduled(controller, env);
  },
};

export { parseCalendar, previousNormalSession, istParts, ALLOWED_CRONS };
