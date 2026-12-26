/**
 * Cloudflare Worker: serves the latest files written by the Portfolio Brief (the tracker's
 * positions snapshot and the brief's dashboard page) from ONE Google Drive folder.
 *
 * The Worker authenticates to Google as a service account. That identity can only see what
 * has been shared with its email address, so sharing a single folder with it (as Viewer)
 * limits the Worker to that folder, whatever this code does.
 *
 * Variables and Secrets (Worker -> Settings):
 *   TOKEN           secret    shared secret; the app sends it as "Authorization: Bearer <TOKEN>"
 *   GOOGLE_SA_KEY   secret    the whole JSON key file of the service account
 *   FOLDER_ID       text      id of the Drive folder shared with the service account
 *   ALLOWED_ORIGIN  text      optional, e.g. https://yourname.github.io (default: any origin)
 *   SNAPSHOT_NAME   text      optional, default portfolio_tracker_snapshot.json
 *   BRIEF_NAME      text      optional, default portfolio_brief.html
 *   WALLET_API_TOKEN secret   BudgetBakers Wallet REST API token (for /wallet)
 *   CREDIT_LIMITS   secret    optional JSON {"<Wallet account name>": limit}; wins over Wallet's limit
 *   PLAID_CLIENT_ID text      Plaid client id (optional: without the Plaid trio /wallet is Wallet only)
 *   PLAID_SECRET    secret    Plaid secret for PLAID_ENV
 *   PLAID_ENV       text      optional, "production" (default) or "sandbox"
 *   PLAID_COUNTRY_CODES text  comma-separated Plaid country codes for Link and the institution search
 *   PLAID_KV        KV        namespace holding the Plaid access tokens, one key per linked bank
 *
 * Endpoints:
 *   GET /            liveness check, no data
 *   GET /snapshot    newest file named SNAPSHOT_NAME in the folder, as JSON
 *   GET /brief       newest file named BRIEF_NAME in the folder, as HTML
 *   GET /check       metadata of both files (for setting things up)
 *   GET /wallet      balance of every BudgetBakers Wallet account (investments excluded),
 *                    credit card utilization and totals; cached in memory for WALLET_TTL_MS.
 *                    ?fresh=1 skips the cache if it is older than WALLET_FORCE_MIN_MS.
 *                    Accounts linked through Plaid replace their Wallet twin (same last 4
 *                    digits) with the bank's live balance, pending transactions included.
 *   GET /accounts/transactions?id=  latest transactions of one account of /wallet (detail view)
 *   POST /plaid/link-token   {itemId?, redirectUri?, androidPackageName?} -> {linkToken} to open Plaid Link
 *                            (itemId = update mode, to re-authorise a linked bank)
 *   POST /plaid/exchange     {publicToken, institutionName?} -> stores the bank's access token
 *   POST /accounts/rename    {id, name} -> custom display name for an account, kept in PLAID_KV
 *                            ("names") so every device shows it; an empty name restores the original
 *   POST /accounts/manual    {op: "upsert", account: {id, name, amount, currency}} or {op: "delete", id}
 *                            -> the full list of manual accounts, kept in PLAID_KV ("manual") so every
 *                            device shares them; /wallet returns the list as "manual"
 *   GET  /accounts/manual    the list alone (a KV read), for apps whose balances are still fresh
 *   GET  /labels             private display labels kept in PLAID_KV ("labels"), e.g. the broker's
 *                            name and the snapshot's field name for it, so the public code uses
 *                            placeholders only
 *   GET  /plaid/institutions?q=<name>  read-only search of Plaid's institution list, with the
 *                            products each one supports; links nothing and uses no Item
 *   GET  /brief/summary      newest portfolio_brief_summary.json (key figures and short text written by
 *                            the brief for the Android app); 404 until the brief writes one
 *   GET  /brief/data         newest portfolio_brief_data.json: every section of the brief as data, for the
 *                            Android app's native Brief tab; 404 until the brief writes one
 *   GET  /brief/xlsx         the newest "Portfolio_Data_*" Google Sheet of the folder, exported as .xlsx
 *   GET  /transactions/recent?days=  new transactions of every account of /wallet over the last days
 *                            (default 14, max 30), with stable ids, for the Android app's notifications
 *   POST /app/pair           {name, scope?} -> {deviceId, token}: a token of its own for one device (Android
 *                            app). Only the main TOKEN can pair. scope "full" (default) opens every other
 *                            route; scope "notify" (background checks) only GET /transactions/recent,
 *                            /wallet, /check and /brief/summary, and revoking itself. Only the tokens' SHA-256 is kept, in PLAID_KV ("devices")
 *   GET  /app/devices        paired devices (id, name, date), never their tokens
 *   POST /app/devices/revoke {id} -> removes a device; the main TOKEN can revoke any device, a device
 *                            token only itself
 *   GET  /institutions/logos  {accountId: {name, color, logo}} for the accounts of /wallet: Plaid banks
 *                            from Plaid's institution metadata, Wallet banks matched by name or chosen
 *                            by hand; kept in PLAID_KV ("logos")
 *   POST /institutions/logos  {accountId, institutionId|null} -> sets (or clears) the bank of an account
 * /snapshot and /brief send an ETag; a request carrying it in If-None-Match gets 304 when
 * nothing changed, without downloading the file from Drive.
 */

const TOKEN_URI = "https://oauth2.googleapis.com/token";
const DRIVE_FILES = "https://www.googleapis.com/drive/v3/files";
const SCOPE = "https://www.googleapis.com/auth/drive.readonly";
/** Files this Worker may serve, by route. Nothing else in the folder is reachable through it. */
const ROUTES = {
  "/snapshot": { envName: "SNAPSHOT_NAME", fallback: "portfolio_tracker_snapshot.json", type: "application/json; charset=utf-8", json: true },
  "/brief": { envName: "BRIEF_NAME", fallback: "portfolio_brief.html", type: "text/html; charset=utf-8", json: false },
  "/brief/summary": { envName: "BRIEF_SUMMARY_NAME", fallback: "portfolio_brief_summary.json", type: "application/json; charset=utf-8", json: true },
  "/brief/data": { envName: "BRIEF_DATA_NAME", fallback: "portfolio_brief_data.json", type: "application/json; charset=utf-8", json: true },
};
const MAX_BYTES = 8 * 1024 * 1024;

/** Google access token, reused across requests served by the same isolate. */
let accessCache = { token: "", expiresAt: 0, keyId: "" };

class HttpError extends Error {
  constructor(status, code, message) {
    super(message || code);
    this.status = status;
    this.code = code;
  }
}

export default {
  async fetch(request, env, ctx) {
    const cors = corsHeaders(request, env);
    try {
      if (request.method === "OPTIONS") return new Response(null, { status: 204, headers: cors });
      const url = new URL(request.url);
      const path = url.pathname.replace(/\/+$/, "") || "/";
      if (request.method === "POST" && path === "/accounts/manual") {
        await requireFull(request, env);
        return json(await manualAccountsOp(env, (await request.json().catch(() => ({}))) || {}), 200, cors);
      }
      if (request.method === "POST" && path === "/indicators") {
        await requireFull(request, env);
        return json(await saveIndicators(env, (await request.json().catch(() => ({}))) || {}), 200, cors);
      }
      if (request.method === "POST" && path === "/drawings") {
        await requireFull(request, env);
        return json(await drawingsOp(env, (await request.json().catch(() => ({}))) || {}), 200, cors);
      }
      if (request.method === "POST" && path === "/accounts/rename") {
        await requireFull(request, env);
        return json(await renameAccount(env, (await request.json().catch(() => ({}))) || {}), 200, cors);
      }
      if (request.method === "POST" && path === "/app/pair") {
        const caller = await requireToken(request, env);
        if (caller.kind !== "main") throw new HttpError(403, "main_token_required", "pair a device with the main TOKEN");
        return json(await pairDevice(env, (await request.json().catch(() => ({}))) || {}), 200, cors);
      }
      if (request.method === "POST" && path === "/app/devices/revoke") {
        const caller = await requireToken(request, env); // any device may revoke itself (checked inside)
        return json(await revokeDevice(env, caller, (await request.json().catch(() => ({}))) || {}), 200, cors);
      }
      if (request.method === "POST" && path === "/institutions/logos") {
        await requireFull(request, env);
        if (!plaidConfigured(env)) throw new HttpError(500, "plaid_not_configured");
        return json(await setAccountLogo(env, ctx, (await request.json().catch(() => ({}))) || {}), 200, cors);
      }
      if (request.method === "POST" && PLAID_POST_ROUTES[path]) {
        await requireFull(request, env);
        if (!plaidConfigured(env)) throw new HttpError(500, "plaid_not_configured", "set PLAID_CLIENT_ID, PLAID_SECRET and the PLAID_KV binding");
        const input = await request.json().catch(() => ({}));
        return json(await PLAID_POST_ROUTES[path](env, input || {}), 200, cors);
      }
      if (request.method !== "GET") throw new HttpError(405, "method_not_allowed");
      if (path === "/") return json({ ok: true, app: "portfolio-snapshot" }, 200, cors);
      if (!["/check", "/wallet", "/labels", "/plaid/institutions", "/accounts/transactions", "/accounts/manual", "/drawings", "/indicators", "/transactions/recent", "/brief/xlsx", "/app/devices", "/institutions/logos"].includes(path) && !ROUTES[path]) throw new HttpError(404, "not_found");

      const caller = await requireToken(request, env);
      if (caller.scope === "notify" && !NOTIFY_ROUTES.has(path)) throw new HttpError(403, "forbidden", "this token only reads what notifications need");
      if (path === "/wallet") {
        // Manual accounts are read on every call (not cached with the summary), so a change made on
        // one device shows on the others at their next read.
        const [summary, manual] = await Promise.all([walletSummary(env, url.searchParams.get("fresh") === "1", ctx), loadManual(env)]);
        return json({ ...summary, manual }, 200, cors);
      }
      if (path === "/accounts/manual") return json({ ok: true, accounts: (await loadManual(env)) || [] }, 200, cors);
      if (path === "/transactions/recent") return json(await recentTransactions(env, ctx, url.searchParams.get("days")), 200, cors);
      if (path === "/app/devices") return json({ ok: true, devices: (await loadDevices(env)).map(({ hash, ...d }) => d) }, 200, cors);
      if (path === "/brief/xlsx") return await briefXlsx(env, cors);
      if (path === "/institutions/logos") {
        if (!plaidConfigured(env)) return json({ ok: true, logos: {} }, 200, cors);
        return json(await accountLogos(env, ctx), 200, cors);
      }
      if (path === "/drawings") return json({ ok: true, drawings: await loadDrawings(env) }, 200, cors);
      if (path === "/indicators") return json({ ok: true, indicators: await loadIndicators(env) }, 200, cors);
      if (path === "/accounts/transactions") return json(await accountTransactions(env, url.searchParams.get("id")), 200, cors);
      if (path === "/labels") {
        const labels = env.PLAID_KV ? await env.PLAID_KV.get("labels", "json").catch(() => null) : null;
        return json({ ok: true, labels: labels && typeof labels === "object" ? labels : {} }, 200, cors);
      }
      if (path === "/plaid/institutions") {
        if (!plaidConfigured(env)) throw new HttpError(500, "plaid_not_configured", "set PLAID_CLIENT_ID, PLAID_SECRET and the PLAID_KV binding");
        return json(await plaidInstitutions(env, url.searchParams.get("q")), 200, cors);
      }
      const describe = (file) => ({ id: file.id, name: file.name, modifiedTime: file.modifiedTime, size: Number(file.size) || null });
      if (path === "/check") {
        const found = {};
        for (const [route, spec] of Object.entries(ROUTES)) {
          const file = await latestFile(env, fileName(env, spec), false);
          found[route.slice(1)] = file ? describe(file) : null;
        }
        return json({ ok: true, ...found }, 200, cors);
      }

      const spec = ROUTES[path];
      const file = await latestFile(env, fileName(env, spec), true);
      const etag = `"${file.id}-${file.md5Checksum || file.modifiedTime}"`;
      // Cloudflare turns the ETag weak (W/"...") when it compresses the answer and drops it from HTML
      // answers, so the same value also travels in X-File-Version, which nothing rewrites. If-None-Match
      // uses the weak comparison (RFC 9110, 13.1.2): with or without W/, the same value means 304.
      const headers = { ...cors, ETag: etag, "X-File-Version": etag, "Last-Modified": new Date(file.modifiedTime).toUTCString() };
      const known = (request.headers.get("If-None-Match") || "").split(",").map((v) => v.trim().replace(/^W\//, ""));
      if (known.includes(etag)) return new Response(null, { status: 304, headers });
      if (Number(file.size) > MAX_BYTES) throw new HttpError(502, "file_too_large");
      const body = await downloadFile(env, file.id);
      if (spec.json) {
        try {
          JSON.parse(body);
        } catch {
          throw new HttpError(502, "snapshot_not_json", "the snapshot file in Drive is not valid JSON");
        }
      }
      return new Response(body, { status: 200, headers: { ...headers, "Content-Type": spec.type } });
    } catch (err) {
      const status = err instanceof HttpError ? err.status : 500;
      const code = err instanceof HttpError ? err.code : "internal_error";
      return json({ ok: false, error: code, message: String((err && err.message) || err) }, status, cors);
    }
  },
};

// ---------- responses ----------

function corsHeaders(request, env) {
  const allowed = (env.ALLOWED_ORIGIN || "*").trim().replace(/\/+$/, "");
  return {
    "Access-Control-Allow-Origin": allowed,
    "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
    "Access-Control-Allow-Headers": "Authorization, If-None-Match, Content-Type",
    "Access-Control-Expose-Headers": "ETag, Last-Modified, X-File-Version",
    "Access-Control-Max-Age": "86400",
    "Cache-Control": "private, no-store",
    Vary: "Origin",
  };
}

function json(body, status, headers) {
  return new Response(JSON.stringify(body), { status, headers: { ...headers, "Content-Type": "application/json; charset=utf-8" } });
}

// ---------- caller authentication ----------

/**
 * Accepts the main TOKEN (PWA, brief app) or a device token issued by POST /app/pair.
 * Returns who called: { kind: "main" } or { kind: "device", deviceId }.
 */
async function requireToken(request, env) {
  if (!env.TOKEN || env.TOKEN.length < 16) throw new HttpError(500, "token_not_configured", "set the TOKEN secret (at least 16 characters)");
  const header = request.headers.get("Authorization") || "";
  const given = header.startsWith("Bearer ") ? header.slice(7).trim() : "";
  if (!given) throw new HttpError(401, "unauthorized");
  if (await sameSecret(given, env.TOKEN)) return { kind: "main", scope: "full" };
  if (given.startsWith(DEVICE_TOKEN_PREFIX) && env.PLAID_KV) {
    const hash = await sha256Hex(given);
    const device = (await loadDevices(env)).find((d) => d.hash === hash);
    if (device) return { kind: "device", deviceId: device.id, scope: device.scope === "notify" ? "notify" : "full" };
  }
  throw new HttpError(401, "unauthorized");
}

/** Like requireToken, but refuses a "notify" token (it only reads what notifications need). */
async function requireFull(request, env) {
  const caller = await requireToken(request, env);
  if (caller.scope !== "full") throw new HttpError(403, "forbidden", "this token only reads what notifications need");
  return caller;
}

// ---------- paired devices (Android app) ----------

const DEVICES_KEY = "devices";
const DEVICES_MAX = 20;
const DEVICE_TOKEN_PREFIX = "pd_";
/** GET routes a "notify" token may read (the Android app's background checks). Everything else, POSTs
 * included, refuses it. */
// /snapshot: the positions, for the daily portfolio value notification (read only, as the rest)
const NOTIFY_ROUTES = new Set(["/transactions/recent", "/wallet", "/check", "/brief/summary", "/snapshot"]);
/** Device list kept in memory briefly, so a request does not read KV every time (a revocation reaches
 * other isolates within this time). */
const DEVICES_TTL_MS = 60 * 1000;
let devicesCache = { at: 0, list: null };

async function sha256Hex(text) {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text));
  return [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

async function loadDevices(env) {
  if (devicesCache.list && Date.now() - devicesCache.at < DEVICES_TTL_MS) return devicesCache.list;
  if (!env.PLAID_KV) return [];
  const saved = await env.PLAID_KV.get(DEVICES_KEY, "json").catch(() => null);
  const list = Array.isArray(saved) ? saved.filter((d) => d && typeof d.id === "string" && typeof d.hash === "string") : [];
  devicesCache = { at: Date.now(), list };
  return list;
}

async function saveDevices(env, list) {
  await env.PLAID_KV.put(DEVICES_KEY, JSON.stringify(list));
  devicesCache = { at: Date.now(), list };
}

async function pairDevice(env, input) {
  if (!env.PLAID_KV) throw new HttpError(500, "kv_not_configured", "bind PLAID_KV to pair devices");
  const name = typeof input.name === "string" ? input.name.replace(/\s+/g, " ").trim().slice(0, 60) : "";
  // Fresh read, not the cached list: a pairing must not drop a device added by another isolate.
  devicesCache = { at: 0, list: null };
  const list = await loadDevices(env);
  if (list.length >= DEVICES_MAX) throw new HttpError(409, "too_many_devices", `revoke a device first (max ${DEVICES_MAX})`);
  const bytes = crypto.getRandomValues(new Uint8Array(32));
  const token = DEVICE_TOKEN_PREFIX + b64url(bytes);
  const id = b64url(crypto.getRandomValues(new Uint8Array(9)));
  const scope = input.scope === "notify" ? "notify" : "full";
  const device = { id, name: name || "Android", scope, createdAt: new Date().toISOString(), hash: await sha256Hex(token) };
  await saveDevices(env, [...list, device]);
  return { ok: true, deviceId: id, scope, token };
}

async function revokeDevice(env, caller, input) {
  if (!env.PLAID_KV) throw new HttpError(500, "kv_not_configured");
  const id = typeof input.id === "string" ? input.id : "";
  if (caller.kind === "device" && caller.deviceId !== id) throw new HttpError(403, "forbidden", "a device can only revoke itself");
  devicesCache = { at: 0, list: null };
  const list = await loadDevices(env);
  const kept = list.filter((d) => d.id !== id);
  if (kept.length === list.length) throw new HttpError(404, "device_not_found");
  await saveDevices(env, kept);
  return { ok: true, devices: kept.map(({ hash, ...d }) => d) };
}

/** Compares two secrets through their digests, in time independent of where they differ. */
async function sameSecret(a, b) {
  const enc = new TextEncoder();
  const [da, db] = await Promise.all([crypto.subtle.digest("SHA-256", enc.encode(a)), crypto.subtle.digest("SHA-256", enc.encode(b))]);
  const x = new Uint8Array(da);
  const y = new Uint8Array(db);
  let diff = 0;
  for (let i = 0; i < x.length; i++) diff |= x[i] ^ y[i];
  return diff === 0;
}

// ---------- Google service account ----------

function serviceAccount(env) {
  if (!env.GOOGLE_SA_KEY) throw new HttpError(500, "key_not_configured", "set the GOOGLE_SA_KEY secret to the service account JSON key");
  let key;
  try {
    key = JSON.parse(env.GOOGLE_SA_KEY);
  } catch {
    throw new HttpError(500, "key_invalid", "GOOGLE_SA_KEY is not valid JSON: paste the whole key file");
  }
  if (!key.client_email || !key.private_key) throw new HttpError(500, "key_invalid", "GOOGLE_SA_KEY lacks client_email or private_key");
  return key;
}

const b64url = (bytes) => btoa(String.fromCharCode(...new Uint8Array(bytes))).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
const b64urlText = (text) => b64url(new TextEncoder().encode(text));

async function signedAssertion(key) {
  const now = Math.floor(Date.now() / 1000);
  const header = b64urlText(JSON.stringify({ alg: "RS256", typ: "JWT", kid: key.private_key_id }));
  const claims = b64urlText(JSON.stringify({ iss: key.client_email, scope: SCOPE, aud: TOKEN_URI, iat: now, exp: now + 3600 }));
  const pem = key.private_key.replace(/-----(BEGIN|END) PRIVATE KEY-----/g, "").replace(/\s+/g, "");
  const der = Uint8Array.from(atob(pem), (c) => c.charCodeAt(0));
  let cryptoKey;
  try {
    cryptoKey = await crypto.subtle.importKey("pkcs8", der, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"]);
  } catch {
    throw new HttpError(500, "key_invalid", "the private_key in GOOGLE_SA_KEY cannot be imported");
  }
  const signature = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", cryptoKey, new TextEncoder().encode(`${header}.${claims}`));
  return `${header}.${claims}.${b64url(signature)}`;
}

async function accessToken(env) {
  const key = serviceAccount(env);
  const now = Date.now();
  if (accessCache.token && accessCache.keyId === key.private_key_id && accessCache.expiresAt - 60000 > now) return accessCache.token;
  const res = await fetch(TOKEN_URI, {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({ grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer", assertion: await signedAssertion(key) }),
  });
  const data = await res.json().catch(() => ({}));
  if (!res.ok || !data.access_token) {
    throw new HttpError(502, "google_auth_failed", `Google refused the service account (${res.status}): ${data.error_description || data.error || "no detail"}`);
  }
  accessCache = { token: data.access_token, expiresAt: now + (Number(data.expires_in) || 3600) * 1000, keyId: key.private_key_id };
  return accessCache.token;
}

async function driveFetch(env, url) {
  const res = await fetch(url, { headers: { Authorization: `Bearer ${await accessToken(env)}` } });
  if (res.status === 401) accessCache = { token: "", expiresAt: 0, keyId: "" };
  if (!res.ok) {
    const detail = await res.json().then((j) => j.error && j.error.message).catch(() => "");
    const hint = res.status === 403 ? " (is the Drive API enabled in the Google Cloud project?)" : res.status === 404 ? " (is the folder shared with the service account?)" : "";
    throw new HttpError(502, "drive_error", `Drive answered ${res.status}${detail ? ": " + detail : ""}${hint}`);
  }
  return res;
}

// ---------- file lookup ----------

function fileName(env, spec) {
  return (env[spec.envName] || spec.fallback).trim();
}

/** Newest non-trashed file with this exact name in the folder; null (or a 404 error when `required`) if none. */
async function latestFile(env, name, required) {
  const folder = (env.FOLDER_ID || "").trim();
  if (!/^[A-Za-z0-9_-]{10,}$/.test(folder)) throw new HttpError(500, "folder_not_configured", "set FOLDER_ID to the Drive folder id");
  const quoted = name.replace(/\\/g, "\\\\").replace(/'/g, "\\'");
  const params = new URLSearchParams({
    q: `'${folder}' in parents and name = '${quoted}' and trashed = false`,
    orderBy: "modifiedTime desc",
    pageSize: "1",
    fields: "files(id,name,modifiedTime,size,md5Checksum)",
    supportsAllDrives: "true",
    includeItemsFromAllDrives: "true",
  });
  const data = await (await driveFetch(env, `${DRIVE_FILES}?${params}`)).json();
  const file = data.files && data.files[0];
  if (!file && required) {
    throw new HttpError(404, "no_snapshot", `no file named ${name} is visible in the folder: either the brief has not written it yet or the folder is not shared with the service account`);
  }
  return file || null;
}

async function downloadFile(env, id) {
  const res = await driveFetch(env, `${DRIVE_FILES}/${encodeURIComponent(id)}?alt=media&supportsAllDrives=true`);
  const text = await res.text();
  if (text.length > MAX_BYTES) throw new HttpError(502, "file_too_large");
  return text;
}
// ---------- BudgetBakers Wallet balances ----------

const WALLET_API = "https://rest.budgetbakers.com/wallet/v1/api";
const WALLET_PAGE = 200;
/** Safety bound on the account pages read in one call. */
const WALLET_MAX_PAGES = 20;
const WALLET_TTL_MS = 10 * 60 * 1000;
/** Shortest gap between two forced refreshes, to stay well inside Wallet's 300 requests/hour. */
const WALLET_FORCE_MIN_MS = 60 * 1000;
/** Valued by the portfolio tracker from market prices, not from Wallet. */
const WALLET_EXCLUDED_TYPES = new Set(["Investment"]);
/** Credit limits by Wallet account name from the CREDIT_LIMITS secret (kept out of this public code). */
function creditLimitOverrides(env) {
  if (!env.CREDIT_LIMITS) return {};
  try {
    const parsed = JSON.parse(env.CREDIT_LIMITS);
    return parsed && typeof parsed === "object" ? parsed : {};
  } catch {
    throw new HttpError(500, "credit_limits_invalid", "CREDIT_LIMITS is not valid JSON");
  }
}

/** Last summary, reused across requests served by the same isolate. */
let walletCache = { at: 0, body: null };
/** After a 429, Wallet is not called again before this time (its Retry-After). */
let walletBackoffUntil = 0;

const round2 = (n) => Math.round(n * 100) / 100;

async function walletFetch(env, path, params) {
  const url = `${WALLET_API}/${path}?${new URLSearchParams(params)}`;
  const res = await fetch(url, { headers: { Authorization: `Bearer ${env.WALLET_API_TOKEN}`, Accept: "application/json" } });
  if (res.status === 409) throw new HttpError(503, "wallet_initial_sync", "Wallet is still running its first sync, retry in a few minutes");
  if (res.status === 429) {
    const retryS = Math.max(60, Number(res.headers.get("Retry-After")) || 0);
    walletBackoffUntil = Date.now() + retryS * 1000;
    throw new HttpError(503, "wallet_rate_limited", `Wallet rate limit reached, retry after ${retryS} s`);
  }
  if (res.status === 401 || res.status === 403) throw new HttpError(502, "wallet_unauthorized", "Wallet refused WALLET_API_TOKEN");
  if (!res.ok) throw new HttpError(502, "wallet_error", `Wallet answered ${res.status}`);
  return { data: await res.json(), headers: res.headers };
}

async function walletAccounts(env) {
  const accounts = [];
  let headers = null;
  for (let offset = 0, pages = 0; pages < WALLET_MAX_PAGES; pages++) {
    const page = await walletFetch(env, "accounts", { archived: "false", limit: String(WALLET_PAGE), offset: String(offset) });
    headers = headers || page.headers;
    const items = page.data.accounts || [];
    accounts.push(...items);
    const next = Number(page.data.nextOffset);
    // A nextOffset that does not move forward would loop forever (and burn Wallet's hourly quota).
    if (!items.length || page.data.nextOffset == null || !(next > offset)) break;
    offset = next;
  }
  return { accounts, headers };
}

const YAHOO_EURUSD = "https://query1.finance.yahoo.com/v8/finance/chart/EURUSD=X?interval=1d&range=5d";

/** EURUSD from Yahoo Finance, the same source the brief uses; null if Yahoo does not answer. */
async function yahooEurUsd() {
  try {
    const res = await fetch(YAHOO_EURUSD, {
      headers: {
        // Same headers as the yahoo-proxy Worker: Yahoo refuses requests without a browser agent.
        "User-Agent": "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130 Safari/537.36",
        Accept: "application/json",
      },
    });
    if (!res.ok) return null;
    const meta = (await res.json()).chart.result[0].meta;
    const rate = Number(meta.regularMarketPrice);
    if (!(rate > 0.5 && rate < 2.5)) return null; // sanity bounds for EURUSD
    const at = Number(meta.regularMarketTime) * 1000;
    const iso = new Date(at || Date.now()).toISOString();
    return { rate, asOf: iso.slice(0, 10), at: iso, source: "yahoo" };
  } catch {
    return null;
  }
}

/** EURUSD from Wallet's conversion of the latest EUR record (rate of that record's date): fallback only. */
async function walletEurUsd(env, accounts) {
  const ids = accounts.filter((a) => a.currencyCode === "EUR").map((a) => a.id).slice(0, 10);
  if (!ids.length) return null;
  const since = new Date(Date.now() - 90 * 86400000).toISOString().slice(0, 10);
  try {
    const { data } = await walletFetch(env, "records", {
      accountId: ids.join(","), convertTo: "USD", sortBy: "-recordDate", limit: "1", recordDate: `gte.${since}`,
    });
    const rec = data.records && data.records[0];
    const rate = rec && rec.convertedAmount && Number(rec.convertedAmount.ratio);
    if (!(rate > 0.5 && rate < 2.5)) return null; // same sanity bounds as the Yahoo rate
    return { rate, asOf: String(rec.recordDate || "").slice(0, 10), source: "wallet" };
  } catch {
    return null;
  }
}

function walletAccount(a, limits) {
  const bal = a.balance || {};
  // rawCurrentBalance is the signed ledger value; Wallet's display formula for bank-synced
  // cards applies -abs(), which would turn an overpayment into debt.
  const raw = Number(bal.rawCurrentBalance ?? bal.currentBalance ?? 0);
  const last = a.recordStats && a.recordStats.recordDate && a.recordStats.recordDate.max;
  const mask = /(\d{4})$/.exec(a.bankAccountNumber || "");
  const out = {
    id: a.id,
    name: a.name,
    type: a.accountType,
    currency: a.currencyCode,
    source: "wallet",
    mask: mask ? mask[1] : null,
    bankSync: !!a.isBankSync,
    balance: round2(raw),
    lastRecordDate: last ? last.slice(0, 10) : null,
    // Wallet exposes no "last bank sync" field: the account document's last change is the closest
    // proxy (it moves on each sync round). Only meaningful for bank-synced accounts.
    lastSync: a.isBankSync && a.updatedAt ? a.updatedAt : null,
    credit: null,
  };
  if (a.accountType === "CreditCard") {
    const owed = round2(Math.max(0, -raw));
    const limit = Number(limits[a.name]) || Number(bal.creditLimit) || null;
    out.credit = {
      owed,
      limit,
      available: limit ? round2(limit - owed) : null,
      utilizationPct: limit ? Math.round((1000 * owed) / limit) / 10 : null,
    };
  }
  return out;
}

const WALLET_LAST_KEY = "wallet:last";

/**
 * Last successful Wallet read, so a Wallet outage does not hide the Plaid balances: memory first,
 * then PLAID_KV (survives new isolates). Written at most once per WALLET_TTL_MS.
 */
let walletLast = { at: 0, accounts: null, meta: null };
async function saveWalletLast(env, accounts, meta) {
  walletLast = { at: Date.now(), accounts, meta };
  if (env.PLAID_KV) await env.PLAID_KV.put(WALLET_LAST_KEY, JSON.stringify(walletLast)).catch(() => {});
}
async function loadWalletLast(env) {
  if (walletLast.accounts || !env.PLAID_KV) return walletLast;
  const saved = await env.PLAID_KV.get(WALLET_LAST_KEY, "json").catch(() => null);
  if (saved && Array.isArray(saved.accounts)) walletLast = saved;
  return walletLast;
}

async function walletSummary(env, force, ctx) {
  if (!env.WALLET_API_TOKEN) throw new HttpError(500, "wallet_not_configured", "set the WALLET_API_TOKEN secret");
  // A forced read ("Aggiorna ora") always rebuilds the answer, so Plaid's part (transactions refresh,
  // new transactions) always runs; only the Wallet call keeps its WALLET_FORCE_MIN_MS floor (below).
  if (walletCache.body && !force && Date.now() - walletCache.at < WALLET_TTL_MS) return walletCache.body;
  const plaidOn = plaidConfigured(env);
  const limits = creditLimitOverrides(env);
  // Plaid and FX run alongside Wallet: the slowest source sets the response time, not their sum.
  const sidePromise = Promise.all([yahooEurUsd(), plaidSummary(env, limits, force, ctx)]);
  sidePromise.catch(() => {}); // awaited below; avoids an unhandled rejection on the early returns

  let all = null;
  let meta = null; // { dataChangedAt, syncInProgress } from Wallet's response headers
  let walletError = null;
  const recent = force ? await loadWalletLast(env) : null;
  if (recent && recent.accounts && recent.meta && Date.now() - recent.at < WALLET_FORCE_MIN_MS) {
    // Read less than a minute ago: reuse it, Wallet's data cannot have moved much (300 requests/hour).
    ({ accounts: all, meta } = recent);
  } else if (Date.now() < walletBackoffUntil) {
    // Never call Wallet again while it asked us to wait.
    walletError = { code: "wallet_rate_limited", message: `retry after ${Math.ceil((walletBackoffUntil - Date.now()) / 1000)} s` };
  } else {
    try {
      const read = await walletAccounts(env);
      all = read.accounts;
      meta = {
        dataChangedAt: read.headers ? read.headers.get("X-Last-Data-Change-At") : null,
        syncInProgress: read.headers ? read.headers.get("X-Sync-In-Progress") === "true" : null,
      };
      await saveWalletLast(env, all, meta);
    } catch (err) {
      walletError = { code: (err instanceof HttpError && err.code) || "wallet_error", message: String((err && err.message) || err) };
    }
  }
  let walletStale = null;
  if (walletError) {
    // Without Plaid there is nothing fresh to show: keep the old behaviour (last answer, else error).
    if (!plaidOn) {
      if (walletCache.body) return walletCache.body;
      throw new HttpError(walletError.code === "wallet_rate_limited" ? 503 : 502, walletError.code, walletError.message);
    }
    const last = await loadWalletLast(env);
    all = last.accounts || [];
    walletStale = last.accounts ? new Date(last.at).toISOString() : null;
  }
  const kept = all.filter((a) => !WALLET_EXCLUDED_TYPES.has(a.accountType) && !a.isInvestmentAccount);
  const [yfx, plaid] = await sidePromise;
  const fx = yfx || (walletError ? null : await walletEurUsd(env, kept));
  const accounts = mergeAccounts(kept.map((a) => walletAccount(a, limits)), plaid.accounts);
  // Custom names last, so CREDIT_LIMITS and the Wallet/Plaid matching keep using the original names.
  const names = await loadNames(env);
  for (const a of accounts) {
    const custom = ownName(names, a.id) || ownName(names, a.walletId);
    if (custom) { a.originalName = a.name; a.name = custom; }
  }

  const byCurrency = {};
  for (const a of accounts) byCurrency[a.currency] = round2((byCurrency[a.currency] || 0) + a.balance);
  let total = null;
  if (fx && Object.keys(byCurrency).every((c) => c === "USD" || c === "EUR")) {
    const usd = (byCurrency.USD || 0) + (byCurrency.EUR || 0) * fx.rate;
    total = { usd: round2(usd), eur: round2(usd / fx.rate) };
  }
  // Overall credit use in USD: a EUR card is converted at the same rate as the totals, never added as
  // dollars; a card in a currency that cannot be converted is left out of this line.
  const toUsd = (v, cur) => (cur === "USD" ? v : cur === "EUR" && fx ? v * fx.rate : null);
  let owed = 0;
  let limit = 0;
  for (const a of accounts) {
    if (!a.credit || !a.credit.limit) continue;
    const o = toUsd(a.credit.owed, a.currency);
    const l = toUsd(a.credit.limit, a.currency);
    if (o == null || l == null) continue;
    owed += o;
    limit += l;
  }

  const body = {
    ok: true,
    generatedAt: new Date().toISOString(),
    dataChangedAt: meta && meta.dataChangedAt,
    syncInProgress: meta ? meta.syncInProgress : null,
    pendingIncluded: accounts.some((a) => a.pending && a.pending.known),
    fx,
    plaid: { configured: plaid.configured, items: plaid.items, pendingDays: PLAID_PENDING_DAYS },
    // Wallet outage: Plaid accounts are fresh, Wallet-only accounts come from staleSince (or are missing).
    wallet: { ok: !walletError, error: walletError, staleSince: walletStale, accounts: kept.length },
    accounts,
    totals: { byCurrency, ...(total || {}) },
    credit: limit ? { owed: round2(owed), limit: round2(limit), utilizationPct: Math.round((1000 * owed) / limit) / 10 } : null,
  };
  walletCache = { at: Date.now(), body };
  return body;
}

// ---------- Plaid: live balances and pending transactions straight from the banks ----------

const PLAID_HOSTS = { production: "https://production.plaid.com", sandbox: "https://sandbox.plaid.com" };
const PLAID_ITEM_PREFIX = "item:";
/** Transactions are read over this window: pending items rarely stay longer, and it gives ~20 per account. */
const PLAID_PENDING_DAYS = 30;
const PLAID_POST_ROUTES = { "/plaid/link-token": plaidLinkToken, "/plaid/exchange": plaidExchange };

const plaidConfigured = (env) => !!(env.PLAID_CLIENT_ID && env.PLAID_SECRET && env.PLAID_KV);

/** Country codes for Plaid Link and the institution search, from PLAID_COUNTRY_CODES (kept out of the code). */
function plaidCountries(env) {
  const codes = String(env.PLAID_COUNTRY_CODES || "").split(",").map((c) => c.trim().toUpperCase()).filter((c) => /^[A-Z]{2}$/.test(c));
  if (!codes.length) throw new HttpError(500, "plaid_countries_not_configured", "set PLAID_COUNTRY_CODES, e.g. a comma-separated list of country codes");
  return codes;
}

async function plaidCall(env, path, body, timeoutMs) {
  const host = PLAID_HOSTS[(env.PLAID_ENV || "production").trim()] || PLAID_HOSTS.production;
  let res;
  try {
    res = await fetch(host + path, {
      method: "POST",
      headers: { "Content-Type": "application/json", "PLAID-CLIENT-ID": env.PLAID_CLIENT_ID.trim(), "PLAID-SECRET": env.PLAID_SECRET.trim() },
      body: JSON.stringify(body),
      signal: timeoutMs ? AbortSignal.timeout(timeoutMs) : undefined,
    });
  } catch (e) {
    if (!(e && (e.name === "TimeoutError" || e.name === "AbortError"))) throw e;
    const err = new HttpError(504, "plaid_timeout", `Plaid did not answer ${path} within ${timeoutMs / 1000} s`);
    err.plaidCode = "TIMEOUT";
    err.plaidMessage = err.message;
    throw err;
  }
  const data = await res.json().catch(() => ({}));
  if (!res.ok) {
    const err = new HttpError(502, "plaid_error", `${data.error_code || res.status}: ${data.error_message || "Plaid refused the request"}`);
    err.plaidCode = data.error_code || null;
    err.plaidMessage = data.display_message || data.error_message || null;
    throw err;
  }
  return data;
}

async function plaidItems(env) {
  const list = await env.PLAID_KV.list({ prefix: PLAID_ITEM_PREFIX });
  const items = await Promise.all(list.keys.map((k) => env.PLAID_KV.get(k.name, "json")));
  return items.filter(Boolean);
}

/** Link token for Plaid Link: a new bank, or update mode for an already linked one (itemId). */
async function plaidLinkToken(env, input) {
  const body = { client_name: "Portfolio Tracker", language: "en", country_codes: plaidCountries(env), user: { client_user_id: "owner" } };
  if (input.itemId) {
    const item = await env.PLAID_KV.get(PLAID_ITEM_PREFIX + String(input.itemId), "json");
    if (!item) throw new HttpError(404, "plaid_item_not_found", "no linked bank with this id");
    body.access_token = item.accessToken;
  } else {
    body.products = ["transactions"];
    body.transactions = { days_requested: 30 };
  }
  if (typeof input.redirectUri === "string" && /^https:\/\/[^\s]+$/.test(input.redirectUri)) body.redirect_uri = input.redirectUri;
  // Android app (Plaid Link Android SDK): OAuth banks return to the app by its package name.
  if (typeof input.androidPackageName === "string" && /^[a-z][a-z0-9_]*(\.[a-z0-9_]+)+$/.test(input.androidPackageName)) {
    body.android_package_name = input.androidPackageName;
    delete body.redirect_uri;
  }
  const data = await plaidCall(env, "/link/token/create", body);
  return { ok: true, linkToken: data.link_token, expiration: data.expiration };
}

/** Swaps Link's one-time public token for the bank's access token and keeps it in KV only. */
async function plaidExchange(env, input) {
  if (typeof input.publicToken !== "string" || !input.publicToken) throw new HttpError(400, "bad_request", "publicToken missing");
  const ex = await plaidCall(env, "/item/public_token/exchange", { public_token: input.publicToken });
  let institutionId = null;
  try {
    institutionId = (await plaidCall(env, "/item/get", { access_token: ex.access_token })).item.institution_id || null;
  } catch { /* the name from Link is enough */ }
  const institutionName = typeof input.institutionName === "string" ? input.institutionName.slice(0, 80) : null;
  const item = { itemId: ex.item_id, accessToken: ex.access_token, institutionId, institutionName, linkedAt: new Date().toISOString() };
  await env.PLAID_KV.put(PLAID_ITEM_PREFIX + ex.item_id, JSON.stringify(item));
  walletCache = { at: 0, body: null };
  plaidCache = { at: 0, items: null, accounts: null };
  await env.PLAID_KV.delete(PLAID_CACHE_KEY).catch(() => {});
  return { ok: true, itemId: ex.item_id, institutionName };
}

const isoDay = (ms) => new Date(ms).toISOString().slice(0, 10);

/** Plaid error codes meaning the link itself no longer works until the owner acts (log in again, renew consent). */
const PLAID_BROKEN_CODE = /LOGIN|CONSENT|EXPIRED|CREDENTIALS|INVALID_MFA|ITEM_LOCKED|ITEM_NOT_SUPPORTED|USER_SETUP_REQUIRED|PASSWORD_RESET|ACCESS_NOT_GRANTED|NO_ACCOUNTS|ITEM_NOT_FOUND|INVALID_ACCESS_TOKEN/;
/** Failed Plaid updates count as a broken link only once none has succeeded for this long (a bank can be down for a while). */
const PLAID_FAIL_GRACE_MS = 24 * 60 * 60 * 1000;
const isoOrNull = (ms) => (ms ? new Date(ms).toISOString() : null);

/**
 * Whether this bank's link is known to be broken, from Plaid's own answers rather than from how old the
 * data is (some banks go a day or more without new transactions): a call refused with a link error,
 * the Item's error in /item/get, an expired consent, or Plaid's updates failing with no success for
 * PLAID_FAIL_GRACE_MS. When /item/get did not answer and nothing else tells, the last known state stays.
 */
function plaidHealth(p, rf) {
  const { itemInfo, balance, tx, prev, today } = p;
  const refused = [balance.error, balance.liveError, tx.status === "rejected" && tx.reason, itemInfo.status === "rejected" && itemInfo.reason, rf && rf.error]
    .find((e) => e && PLAID_BROKEN_CODE.test(e.plaidCode || e.code || ""));
  if (refused) {
    return { broken: true, reason: "item_error", code: refused.plaidCode || refused.code, message: refused.plaidMessage || refused.message || null, checkedAt: today };
  }
  if (itemInfo.status !== "fulfilled") return (prev && prev.health) || null;
  const it = itemInfo.value.item || {};
  if (it.error && it.error.error_code) {
    return { broken: true, reason: "item_error", code: it.error.error_code, message: it.error.display_message || it.error.error_message || null, checkedAt: today };
  }
  const consentEnd = Date.parse(it.consent_expiration_time || "") || 0;
  if (consentEnd && consentEnd <= today) {
    return { broken: true, reason: "consent_expired", code: null, message: null, since: isoOrNull(consentEnd), checkedAt: today };
  }
  const st = (itemInfo.value.status && itemInfo.value.status.transactions) || {};
  const failed = Date.parse(st.last_failed_update || "") || 0;
  const ok = Date.parse(st.last_successful_update || "") || 0;
  if (failed && failed > ok && today - ok > PLAID_FAIL_GRACE_MS) {
    return { broken: true, reason: "update_failing", code: null, message: null, since: isoOrNull(ok), lastFailed: isoOrNull(failed), checkedAt: today };
  }
  return { broken: false, consentExpiresAt: isoOrNull(consentEnd), checkedAt: today };
}

/** Last refresh error worth showing: a TIMEOUT stored by an older version only meant "slow bank". */
/**
 * The last on-demand refresh's error, unless a Plaid read of the Item succeeded after it: the link
 * works again (e.g. after Riconnetti) and an old ITEM_LOGIN_REQUIRED must not keep it marked broken.
 * [workedAt] is the time of a successful read happening now, if any.
 */
const refreshError = (prev, workedAt = 0) => {
  const e = prev && prev.txRefreshError;
  if (!e || e.code === "TIMEOUT") return null;
  const lastOk = Math.max(workedAt, (prev.ok && prev.liveAt) || 0);
  return lastOk > (prev.txRefreshAt || 0) ? null : e;
};

/** Asks Plaid to fetch this bank's transactions now (asynchronous: new items show up on a later read). */
async function plaidTxRefresh(env, item, prev, today) {
  const at = (prev && prev.txRefreshAt) || 0;
  const blockedUntil = (prev && prev.txRefreshBlockedUntil) || 0;
  if (today < blockedUntil || today - at < PLAID_TX_REFRESH_MIN_MS) {
    return { at, blockedUntil, error: refreshError(prev), throttled: true };
  }
  try {
    await plaidCall(env, "/transactions/refresh", { access_token: item.accessToken }, PLAID_BACKGROUND_MS);
    return { at: today, blockedUntil: 0, error: null, requested: true };
  } catch (err) {
    // Plaid answers /transactions/refresh only once the bank has answered, which can take longer than
    // we wait. The request was sent and Plaid keeps working on it: count it as asked, not as an error.
    if (err.plaidCode === "TIMEOUT") return { at: today, blockedUntil: 0, error: null, requested: true, unconfirmed: true };
    const error = { code: err.plaidCode || "plaid_error", message: err.plaidMessage || String(err.message) };
    // Not enabled for this Plaid account (e.g. a plan without the add-on): stop asking for a day.
    const notEnabled = /PRODUCT|NOT_AUTHORIZED|NOT_ENABLED|NOT_ALLOWED/.test(error.code) || /not (authorized|enabled)|add-on/i.test(error.message);
    return { at: today, blockedUntil: notEnabled ? today + PLAID_TX_REFRESH_BLOCK_MS : 0, error };
  }
}

/** Raw balances kept with the Item status, so a recent real-time read can be reused without asking the bank again. */
const rawBalances = (accounts) => (accounts || []).map((a) => ({
  account_id: a.account_id, balances: a.balances, type: a.type, subtype: a.subtype, mask: a.mask, name: a.name, official_name: a.official_name,
}));

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const settle = (promise) => promise.then((value) => ({ status: "fulfilled", value }), (reason) => ({ status: "rejected", reason }));

/**
 * One linked bank: balances (real time when allowed), the last PLAID_PENDING_DAYS of transactions, the
 * time of Plaid's last transactions update and, on forced reads, an on-demand transactions refresh.
 *
 * Banks answer at very different speeds (one took over 12 s for /transactions/refresh), so the answer
 * is built at a soft deadline (PLAID_SOFT_MS): a real-time read still running then is replaced by
 * Plaid's cached balances and a refresh still running counts as requested. Neither is abandoned: with
 * ctx.waitUntil they finish after the response, and the Item is rebuilt and merged into the shared
 * cache, so the next read (the PWA reads again 90 s after "Aggiorna ora") shows them.
 */
async function plaidItemData(env, item, prev, prevAccounts, force, ctx) {
  const today = Date.now();
  // Real-time balance (/accounts/balance/get) is rate limited to 5/min and 30/hour per Item in
  // Production (BALANCE_LIMIT). Use it at most once per PLAID_LIVE_MIN_MS per Item, never while a
  // BALANCE_LIMIT block is on, and use /accounts/get (Plaid's cached balances) otherwise. A real-time
  // read younger than PLAID_LIVE_MIN_MS is reused, while the transactions are always read again.
  const lastLive = (prev && prev.liveAt) || 0;
  const reuseLive = !!(prev && prev.ok && prev.balanceLive && prev.raw && prev.raw.length && today - lastLive < PLAID_LIVE_MIN_MS);
  const tryLive = !reuseLive && today >= ((prev && prev.liveBlockedUntil) || 0) && today - lastLive >= PLAID_LIVE_MIN_MS;
  const ms = {};
  const timed = (key, promise) => {
    const t0 = Date.now();
    return promise.finally(() => { ms[key] = Date.now() - t0; });
  };
  const token = { access_token: item.accessToken };
  const liveP = tryLive ? settle(timed("live", plaidCall(env, "/accounts/balance/get", token, PLAID_BACKGROUND_MS))) : null;
  const refreshP = force ? timed("refresh", plaidTxRefresh(env, item, prev, today)) : null;
  const txP = settle(timed("tx", plaidCall(env, "/transactions/get", {
    ...token,
    start_date: isoDay(today - PLAID_PENDING_DAYS * 86400000),
    end_date: isoDay(today + 86400000),
    options: { count: PLAID_TX_COUNT },
  }, PLAID_CALL_TIMEOUT_MS)));
  const itemP = settle(timed("item", plaidCall(env, "/item/get", token, PLAID_CALL_TIMEOUT_MS)));
  const soft = sleep(PLAID_SOFT_MS).then(() => SOFT);

  let balance; // { data, live, at } or { error }
  let liveLate = false;
  if (reuseLive) {
    balance = { data: { accounts: prev.raw }, live: true, at: lastLive };
  } else {
    const first = liveP ? await Promise.race([liveP, soft]) : null;
    if (first && first !== SOFT && first.status === "fulfilled") {
      balance = { data: first.value, live: true, at: Date.now() };
    } else {
      if (first === SOFT) liveLate = true;
      const cached = await settle(timed("cached", plaidCall(env, "/accounts/get", token, PLAID_CALL_TIMEOUT_MS)));
      balance = cached.status === "fulfilled" ? { data: cached.value, live: false } : { error: cached.reason };
      if (first && first !== SOFT) balance.liveError = first.reason;
    }
  }
  const [tx, itemInfo] = await Promise.all([txP, itemP]);
  let refresh = null;
  let refreshLate = false;
  if (refreshP) {
    const r = await Promise.race([refreshP, soft]);
    if (r === SOFT) refreshLate = true;
    else refresh = r;
  }
  const parts = { balance, tx, itemInfo, refresh, refreshLate, liveLate, ms, prev, prevAccounts, today };
  const result = plaidBuild(item, parts);

  if (liveLate || refreshLate) {
    // Finish the slow calls after the response and merge the rebuilt Item into the shared cache.
    const late = (async () => {
      const [live, rf] = await Promise.all([liveLate ? liveP : null, refreshLate ? refreshP : null]);
      const next = { ...parts, liveLate: false, refreshLate: false };
      if (live && live.status === "fulfilled") next.balance = { data: live.value, live: true, at: Date.now() };
      else if (live) next.balance = { ...balance, liveError: live.reason };
      if (refreshLate) next.refresh = rf;
      const rebuilt = plaidBuild(item, next);
      rebuilt.status.background = { at: Date.now(), live: !!(live && live.status === "fulfilled"), refresh: refreshLate };
      await plaidCacheMerge(env, [rebuilt], false);
    })().catch(() => {});
    if (ctx && ctx.waitUntil) ctx.waitUntil(late);
  }
  return result;
}
const SOFT = Symbol("soft deadline");

/** Item status and accounts from the Plaid answers gathered by plaidItemData. */
function plaidBuild(item, p) {
  const { balance, tx, itemInfo, prev, today } = p;
  const txOk = tx.status === "fulfilled";
  const lastLive = (prev && prev.liveAt) || 0;
  const live = !!(balance.data && balance.live);
  const liveAt = live ? balance.at : lastLive;
  const liveError = balance.liveError || null;
  // Last time Plaid refreshed this bank's transactions (and so the pending list), whatever the balance read.
  const txStatus = itemInfo.status === "fulfilled" && itemInfo.value.status && itemInfo.value.status.transactions;
  const txUpdatedAt = (txStatus && txStatus.last_successful_update) || (prev && prev.txUpdatedAt) || null;
  const lastSync = live ? new Date(liveAt).toISOString() : txUpdatedAt || new Date(today).toISOString();
  const rf = p.refreshLate
    ? { at: today, blockedUntil: 0, error: null, requested: true, unconfirmed: true }
    : p.refresh || { at: (prev && prev.txRefreshAt) || 0, blockedUntil: (prev && prev.txRefreshBlockedUntil) || 0, error: refreshError(prev, txOk && balance.data ? today : 0) };
  const health = plaidHealth(p, rf);
  const status = {
    itemId: item.itemId,
    institution: item.institutionName,
    builtAt: Date.now(),
    ok: !!balance.data,
    error: null,
    pendingKnown: txOk,
    accounts: 0,
    lastSync,
    txUpdatedAt,
    txRefreshAt: rf.at,
    txRefreshRequested: !!rf.requested,
    txRefreshUnconfirmed: !!rf.unconfirmed,
    txRefreshThrottled: !!rf.throttled, // forced read, but this bank was asked less than 5 min ago
    txRefreshBlockedUntil: rf.blockedUntil,
    txRefreshError: rf.error,
    health,
    balanceLive: live,
    liveAt,
    liveBlockedUntil: liveError && liveError.plaidCode === "BALANCE_LIMIT" ? today + PLAID_LIVE_BLOCK_MS : (prev && prev.liveBlockedUntil) || 0,
    liveLate: !!p.liveLate, // real-time read still running when the answer was built: finishing in the background
    raw: live ? rawBalances(balance.data.accounts) : null,
    ms: p.ms, // duration of each Plaid call, for diagnosing slow banks
  };
  if (!balance.data) {
    const e = balance.error || {};
    status.error = { code: e.plaidCode || "plaid_error", message: e.plaidMessage || String(e.message || e) };
    return { status, accounts: [] };
  }
  const pending = new Map();
  const lastPosted = new Map();
  const recent = new Map();
  if (txOk) {
    const txs = tx.value.transactions || [];
    // Guard 1: a posted transaction names the pending one it replaced; never count both.
    const replaced = new Set(txs.filter((t) => !t.pending && t.pending_transaction_id).map((t) => t.pending_transaction_id));
    for (const t of txs) {
      const excluded = t.pending && replaced.has(t.transaction_id);
      const list = recent.get(t.account_id) || [];
      list.push({
        id: t.transaction_id || null,
        // A posted transaction names the pending one it replaced: the app uses it to notify once.
        pendingId: t.pending_transaction_id || null,
        date: t.date,
        name: String(t.merchant_name || t.name || "").slice(0, 80),
        amount: round2(-(Number(t.amount) || 0)), // Plaid: positive = money leaving; shown from the account's side
        status: excluded ? "excluded" : t.pending ? "pending" : "posted",
      });
      recent.set(t.account_id, list);
      if (excluded) continue;
      if (t.pending) {
        const pd = pending.get(t.account_id) || { out: 0, count: 0 };
        pd.out += Number(t.amount) || 0;
        pd.count += 1;
        pending.set(t.account_id, pd);
      } else if (!lastPosted.has(t.account_id) || t.date > lastPosted.get(t.account_id)) {
        lastPosted.set(t.account_id, t.date);
      }
    }
  }
  const accounts = (balance.data.accounts || [])
    .filter((a) => a.type !== "investment")
    .map((a) => {
      const acc = plaidAccount(a, item, pending.get(a.account_id), txOk, lastPosted.get(a.account_id));
      const prevAcc = (p.prevAccounts || []).find((x) => x.id === acc.id);
      const old = !txOk && prevAcc;
      return {
        ...acc,
        history: balanceHistory(prevAcc && prevAcc.history, acc.balance, today),
        lastSync,
        txUpdatedAt,
        health,
        balanceLive: live,
        itemId: item.itemId,
        recent: txOk ? latestTransactions(recent.get(a.account_id) || []) : (old && old.recent) || null,
      };
    });
  status.accounts = accounts.length;
  return { status, accounts };
}

/**
 * Opening balance of each New York day, the last BALANCE_HISTORY_DAYS days: the first balance seen
 * that day. It lets the app tell a transfer the bank has applied before Plaid lists the transaction
 * (the balance moved by exactly that amount). Kept in the shared Plaid cache, so no extra KV write.
 */
const BALANCE_HISTORY_DAYS = 15;
const nyDay = (ms) => new Intl.DateTimeFormat("en-CA", { timeZone: "America/New_York", year: "numeric", month: "2-digit", day: "2-digit" }).format(new Date(ms));
function balanceHistory(prev, balance, today) {
  const list = Array.isArray(prev) ? prev.filter((x) => x && typeof x.d === "string" && isFinite(x.b)) : [];
  const day = nyDay(today);
  if (!list.length || list[list.length - 1].d < day) list.push({ d: day, b: round2(balance) });
  return list.slice(-BALANCE_HISTORY_DAYS);
}

/** Newest PLAID_RECENT_TX transactions, newest first (pending before posted on the same day), plus
 * any counted pending item beyond that, since every one of them is part of the balance. */
function latestTransactions(list) {
  const rank = { pending: 0, excluded: 1, posted: 2 };
  const sorted = [...list].sort((a, b) => (a.date < b.date ? 1 : a.date > b.date ? -1 : rank[a.status] - rank[b.status]));
  const top = sorted.slice(0, PLAID_RECENT_TX);
  return top.concat(sorted.slice(PLAID_RECENT_TX).filter((t) => t.status === "pending"));
}

function plaidAccount(a, item, pend, pendingKnown, lastDate) {
  const b = a.balances || {};
  const isCredit = a.type === "credit";
  // Loans (mortgage, auto, student): Plaid's current is the principal still owed, so it is a debt too.
  const isLoan = a.type === "loan";
  const current = Number(b.current ?? b.available ?? 0);
  const posted = isCredit || isLoan ? -current : current; // credit and loans: Plaid's current is the amount owed
  const out = pend ? pend.out : 0;
  // Holds the bank counts but Plaid does not list (seen on a card whose authorisation only shows in
  // its available credit): for credit cards, what the bank holds = (limit - available) - posted debt.
  // Whatever exceeds the listed pending items, even by a cent, is counted as pending too and reported
  // apart (pending.unlisted), since it is inferred from the available credit, not from a transaction.
  let unlisted = 0;
  const held = isCredit && b.limit != null && b.available != null ? Number(b.limit) - Number(b.available) - Math.max(0, -posted) : null;
  if (held != null && pendingKnown) {
    const extra = round2(held - out);
    if (extra >= 0.01) unlisted = extra;
  }
  const computed = round2(posted - out - unlisted);
  // Guard 2 (report only): compare with the bank's own figure that should include pending items
  // (credit: posted balance minus what the bank holds on the available credit, which also holds for a
  // card in credit, whose available credit ignores the credit balance; depository: available). Balances alone cannot tell "the bank already
  // counts this pending" from "the bank's available figure ignores pending" (some card issuers do the
  // latter), so a listed pending is never removed here: a mismatch is only reported. Pending items
  // are dropped solely on hard evidence, i.e. guard 1 (pending_transaction_id).
  let implied = null;
  if (isCredit) {
    if (held != null) implied = posted - held;
  } else if (!isLoan && b.available != null) {
    implied = Number(b.available);
  }
  // Guard 3 (checking and savings only): some banks (Wells Fargo) already take pending debits off the
  // balance they give Plaid as "current", so current equals available while pending items are listed.
  // Subtracting them again counted a pending transfer twice (current 2,440, pending -9,000, shown
  // -6,560). When current and available agree and current minus the pending does not, the bank's
  // figure already holds them: the balance is current. Cards keep the rule above (issuers differ).
  const depository = !isCredit && !isLoan;
  const alreadyCounted = depository && out && implied != null && isFinite(implied) &&
    Math.abs(implied - current) < 0.005 && Math.abs(implied - computed) >= 0.005;
  // Guard 4 (checking and savings only): an available balance below what current minus the listed
  // pending gives is money the bank already holds for an outgoing item it does not list (Wells Fargo
  // does this with a Zelle sent on a holiday: available 2,039, current 10,039, no pending listed,
  // while the receiving bank already shows the 8,000). The balance is the available one and the gap
  // is reported as unlisted pending, as for cards. An available balance above it is not used: it can
  // include an overdraft line.
  if (depository && !alreadyCounted && implied != null && isFinite(implied)) {
    const gap = round2(computed - implied);
    if (gap >= 0.01) unlisted = gap;
  }
  const balance = alreadyCounted ? round2(current) : depository && unlisted ? round2(computed - unlisted) : computed;
  let check = "unverified";
  if (implied != null && isFinite(implied)) check = Math.abs(implied - balance) < 0.005 ? "ok" : "differs";
  if (alreadyCounted) check = "included";
  if (unlisted) check = "inferred";
  const acc = {
    id: "plaid:" + a.account_id,
    name: [item.institutionName, a.official_name || a.name].filter(Boolean).join(" · "),
    type: isCredit ? "CreditCard" : isLoan ? "Loan" : a.subtype === "savings" ? "Savings" : "CurrentAccount",
    currency: b.iso_currency_code || b.unofficial_currency_code || "USD",
    source: "plaid",
    institution: item.institutionName,
    mask: a.mask || null,
    bankSync: true,
    balance,
    postedBalance: round2(posted),
    pending: {
      known: pendingKnown,
      amount: round2(balance - posted),
      listed: round2(-out),
      included: alreadyCounted ? round2(-out) : 0, // listed pending the bank's balance already counts
      unlisted: round2(-unlisted), // inferred from the available credit, not a listed transaction
      count: pend ? pend.count : 0,
      check,
      bankImplied: implied != null && isFinite(implied) ? round2(implied) : null,
    },
    lastRecordDate: lastDate || null,
    credit: null,
  };
  if (isCredit) {
    const owed = round2(Math.max(0, -balance));
    const limit = Number(b.limit) || null;
    acc.credit = { owed, limit, available: limit ? round2(limit - owed) : null, utilizationPct: limit ? Math.round((1000 * owed) / limit) / 10 : null };
  }
  return acc;
}

const PLAID_CACHE_KEY = "plaid:summary";
/** At most one real-time balance read per Item in this window (Plaid allows 30 per hour). */
const PLAID_LIVE_MIN_MS = 5 * 60 * 1000;
/** After a BALANCE_LIMIT answer, no real-time read for that Item during this window. */
const PLAID_LIVE_BLOCK_MS = 60 * 60 * 1000;
/** The answer is built at this point: calls still running finish in the background (ctx.waitUntil). */
const PLAID_SOFT_MS = 8 * 1000;
/** Longest wait for a call allowed to finish in the background (real-time balance, transactions refresh). */
const PLAID_BACKGROUND_MS = 25 * 1000;
/** Longest wait for any other Plaid call. */
const PLAID_CALL_TIMEOUT_MS = 12 * 1000;
/** Transactions read per bank (newest first) over PLAID_PENDING_DAYS. */
const PLAID_TX_COUNT = 250;
/** Transactions kept per account for the detail view. */
const PLAID_RECENT_TX = 20;
/** At most one /transactions/refresh per Item in this window (Plaid allows 2/min and 120/hour). */
const PLAID_TX_REFRESH_MIN_MS = 5 * 60 * 1000;
/** When /transactions/refresh is refused as not enabled, it is not tried again for this long. */
const PLAID_TX_REFRESH_BLOCK_MS = 24 * 60 * 60 * 1000;
/** Plaid answers shared by every Worker isolate (memory first, then KV), so Plaid is called at most
 * once per WALLET_TTL_MS (WALLET_FORCE_MIN_MS when forced) whatever the number of devices. */
let plaidCache = { at: 0, items: null, accounts: null };

/** Per Item, the newest status (by builtAt) and its accounts across the given caches. */
function newestItems(caches) {
  const byId = new Map();
  for (const c of caches) {
    if (!c || !c.items) continue;
    for (const s of c.items) {
      const cur = byId.get(s.itemId);
      if (!cur || (s.builtAt || 0) > (cur.status.builtAt || 0)) {
        byId.set(s.itemId, { status: s, accounts: (c.accounts || []).filter((a) => a.itemId === s.itemId) });
      }
    }
  }
  return byId;
}

/**
 * Writes Item results into the shared cache without losing a newer result written meanwhile by another
 * request or by a background completion: the stored value is read again and, per Item, the newest
 * (builtAt) wins. full = a complete read: its time becomes the cache time and unlinked Items are dropped.
 */
async function plaidCacheMerge(env, results, full) {
  const shared = await env.PLAID_KV.get(PLAID_CACHE_KEY, "json").catch(() => null);
  const byId = newestItems([shared, plaidCache]);
  for (const r of results) {
    const cur = byId.get(r.status.itemId);
    if (!cur || (r.status.builtAt || 0) >= (cur.status.builtAt || 0)) byId.set(r.status.itemId, r);
  }
  const keep = full ? new Set(results.map((r) => r.status.itemId)) : null;
  const entries = [...byId.values()].filter((e) => !keep || keep.has(e.status.itemId));
  const base = [shared, plaidCache].filter((c) => c && c.items).sort((a, b) => b.at - a.at)[0];
  plaidCache = {
    at: full ? Date.now() : (base && base.at) || 0,
    items: entries.map((e) => e.status),
    accounts: entries.flatMap((e) => e.accounts),
  };
  await env.PLAID_KV.put(PLAID_CACHE_KEY, JSON.stringify(plaidCache)).catch(() => {});
  // A background completion makes this isolate's /wallet answer out of date.
  if (!full) walletCache = { at: 0, body: null };
  return plaidCache;
}

async function plaidFresh(env, force, ctx) {
  // Forced reads always ask Plaid: each call has its own limit (real time once per 5 min, refresh once
  // per 5 min per bank) and the app allows one forced read a minute per device.
  if (!force && plaidCache.items && Date.now() - plaidCache.at < WALLET_TTL_MS) return plaidCache;
  const shared = await env.PLAID_KV.get(PLAID_CACHE_KEY, "json").catch(() => null);
  if (!force && shared && shared.items && Date.now() - shared.at < WALLET_TTL_MS) return (plaidCache = shared);
  // The previous answer carries, per Item, the last real-time read, any block and the refresh state.
  const prev = newestItems([plaidCache, shared]);
  const results = await Promise.all((await plaidItems(env)).map((item) => {
    const p = prev.get(item.itemId);
    return plaidItemData(env, item, p && p.status, p && p.accounts, force, ctx);
  }));
  return plaidCacheMerge(env, results, true);
}

async function plaidSummary(env, limits, force, ctx) {
  if (!plaidConfigured(env)) return { configured: false, items: [], accounts: [] };
  const fresh = await plaidFresh(env, force, ctx);
  // A limit set in CREDIT_LIMITS (by the Wallet name, applied in mergeAccounts) wins; keep Plaid's otherwise.
  // The transactions stay in the cache: GET /accounts/transactions serves them one account at a time.
  const accounts = dedupePlaidAccounts(fresh.accounts).map(({ recent, ...a }) => ({ ...a, _limits: limits }));
  // Raw balances (kept for reusing a recent real-time read) stay in the Worker.
  return { configured: true, items: fresh.items.map(({ raw, ...s }) => s), accounts };
}

/**
 * A joint account visible from two logins at the same bank comes back once per login (one Item each).
 * Keep one copy, matched by bank, last 4 digits, currency and type, so it is not counted twice; the copy
 * with a real-time balance wins. Accounts of the same Item are never merged (one login lists each
 * account once, so two of its accounts with the same key are different accounts).
 */
function dedupePlaidAccounts(accounts) {
  const out = [];
  const byKey = new Map(); // key -> { itemId: first Item with it, at: [indexes in out] }
  for (const a of accounts) {
    const bank = String(a.institution || "").trim().toLowerCase();
    const key = bank && a.mask ? [bank, a.mask, a.currency, a.type].join("|") : null;
    const seen = key == null ? undefined : byKey.get(key);
    if (seen === undefined || seen.itemId === a.itemId) {
      if (key != null) {
        if (seen) seen.at.push(out.length);
        else byKey.set(key, { itemId: a.itemId, at: [out.length] });
      }
      out.push(a);
      continue;
    }
    // Another login sees the same account: one copy only (two same-key accounts in one Item stay apart).
    if (seen.at.length === 1 && a.balanceLive && !out[seen.at[0]].balanceLive) out[seen.at[0]] = a;
  }
  return out;
}

/**
 * Plaid accounts replace their Wallet twin (bank-synced, same currency, same last 4 digits) and
 * keep its name; Plaid accounts with no twin are added; everything else stays from Wallet.
 */
function mergeAccounts(walletAccounts, plaidAccounts) {
  const used = new Set();
  const merged = walletAccounts.map((w) => {
    const twin = w.bankSync && w.mask ? plaidAccounts.find((p) => !used.has(p.id) && p.mask === w.mask && p.currency === w.currency) : null;
    if (!twin) return w;
    used.add(twin.id);
    const limits = twin._limits || {};
    const acc = { ...twin, name: w.name, walletId: w.id };
    if (acc.credit) {
      const limit = Number(limits[w.name]) || acc.credit.limit || (w.credit && w.credit.limit) || null;
      acc.credit = { ...acc.credit, limit, available: limit ? round2(limit - acc.credit.owed) : null, utilizationPct: limit ? Math.round((1000 * acc.credit.owed) / limit) / 10 : null };
    }
    delete acc._limits;
    return acc;
  });
  for (const p of plaidAccounts) {
    if (used.has(p.id)) continue;
    const acc = { ...p };
    delete acc._limits;
    merged.push(acc);
  }
  return merged;
}

/** Read-only lookup in Plaid's institution list: which institutions match and what they support. */
async function plaidInstitutions(env, query) {
  const q = String(query || "").trim().slice(0, 80);
  if (q.length < 2) throw new HttpError(400, "bad_request", "q must have at least 2 characters");
  const data = await plaidCall(env, "/institutions/search", {
    query: q,
    country_codes: plaidCountries(env),
    products: null,
    options: { include_optional_metadata: false },
  });
  return {
    ok: true,
    query: q,
    institutions: (data.institutions || []).slice(0, 10).map((i) => ({
      id: i.institution_id,
      name: i.name,
      products: i.products || [],
      oauth: !!i.oauth,
    })),
  };
}

// ---------- Custom account names (shared by every device) ----------

const NAMES_KEY = "names";
const NAME_MAX = 60;

/** Custom name stored for this id: own string properties only (never Object.prototype members). */
const ownName = (names, id) => (typeof id === "string" && Object.prototype.hasOwnProperty.call(names, id) && typeof names[id] === "string" ? names[id] : null);

async function loadNames(env) {
  if (!env.PLAID_KV) return {};
  const names = await env.PLAID_KV.get(NAMES_KEY, "json").catch(() => null);
  return names && typeof names === "object" ? names : {};
}

/** Sets (or, with an empty name, clears) the display name of one account, by its /wallet id. */
async function renameAccount(env, input) {
  if (!env.PLAID_KV) throw new HttpError(500, "names_not_configured", "the PLAID_KV binding is needed to store account names");
  const id = typeof input.id === "string" ? input.id.trim().slice(0, 200) : "";
  if (!id) throw new HttpError(400, "bad_request", "id missing");
  const name = typeof input.name === "string" ? input.name.replace(/\s+/g, " ").trim().slice(0, NAME_MAX) : "";
  const names = await loadNames(env);
  if (name) names[id] = name;
  else delete names[id];
  await env.PLAID_KV.put(NAMES_KEY, JSON.stringify(names));
  walletCache = { at: 0, body: null };
  return { ok: true, id, name: name || null };
}

// ---------- manual accounts (entered in the app, shared by every device) ----------

const MANUAL_KEY = "manual";
const MANUAL_MAX = 100;

async function loadManual(env) {
  if (!env.PLAID_KV) return null;
  const list = await env.PLAID_KV.get(MANUAL_KEY, "json").catch(() => null);
  return Array.isArray(list) ? list : [];
}

/** A valid manual account, or an HttpError: { id, name, amount, currency }. */
function cleanManual(x) {
  const a = x && typeof x === "object" ? x : {};
  const id = typeof a.id === "string" ? a.id.trim() : "";
  if (!/^[A-Za-z0-9_-]{1,40}$/.test(id)) throw new HttpError(400, "bad_request", "manual account id missing or invalid");
  const amount = Number(a.amount);
  if (!isFinite(amount) || Math.abs(amount) >= 1e12) throw new HttpError(400, "bad_request", "amount must be a number");
  if (a.currency !== "USD" && a.currency !== "EUR") throw new HttpError(400, "bad_request", "currency must be USD or EUR");
  const name = typeof a.name === "string" ? a.name.replace(/\s+/g, " ").trim().slice(0, 40) : "";
  return { id, name: name || "Conto manuale", amount: round2(amount), currency: a.currency };
}

/** Adds or replaces (upsert) or removes (delete) one manual account; answers with the whole list. */
async function manualAccountsOp(env, input) {
  if (!env.PLAID_KV) throw new HttpError(500, "manual_not_configured", "the PLAID_KV binding is needed to store manual accounts");
  const list = await loadManual(env);
  if (input.op === "upsert") {
    const acc = cleanManual(input.account);
    const i = list.findIndex((x) => x.id === acc.id);
    if (i >= 0) list[i] = acc;
    else if (list.length >= MANUAL_MAX) throw new HttpError(400, "too_many", `at most ${MANUAL_MAX} manual accounts`);
    else list.push(acc);
  } else if (input.op === "delete") {
    const id = typeof input.id === "string" ? input.id : "";
    const i = list.findIndex((x) => x.id === id);
    if (i >= 0) list.splice(i, 1);
  } else {
    throw new HttpError(400, "bad_request", 'op must be "upsert" or "delete"');
  }
  await env.PLAID_KV.put(MANUAL_KEY, JSON.stringify(list));
  return { ok: true, accounts: list };
}

// ---------- chart markers and levels (drawn in the app, shared by every device) ----------

const DRAWINGS_KEY = "drawings";
const DRAWINGS_MAX_VIEWS = 100;
const DRAWINGS_MAX_MARKERS = 300;
const DRAWINGS_MAX_LEVELS = 100;
const DRAWINGS_MAX_OPS = 200;
/** A chart view: a scope, or the chosen symbols (never an Object.prototype name such as __proto__). */
const DRAWING_VIEW = /^(all|broker|crypto|custom:[\x20-\x7e]{0,290})$/;

const drawingId = (v) => (Number.isSafeInteger(v) && v > 0 ? v : null);
const drawingText = (v, max) => (typeof v === "string" ? v.replace(/\s+/g, " ").trim().slice(0, max) : "");

function cleanMarker(x) {
  const m = x && typeof x === "object" ? x : {};
  const id = drawingId(m.id);
  if (!id || !Number.isSafeInteger(m.t) || m.t < 0 || m.t > 4e9) throw new HttpError(400, "bad_request", "marker needs an id and a time in seconds");
  return { id, t: m.t, day: m.day === true, text: drawingText(m.text, 40) };
}
function cleanLevel(x) {
  const l = x && typeof x === "object" ? x : {};
  const id = drawingId(l.id);
  const price = Number(l.price);
  if (!id || typeof l.price !== "number" || !isFinite(price) || Math.abs(price) >= 1e12) throw new HttpError(400, "bad_request", "level needs an id and a price");
  return { id, price: round2(price), text: drawingText(l.text, 30) };
}

/** Stored drawings, keeping only well-formed views (an older or damaged value never reaches the app as is). */
async function loadDrawings(env) {
  if (!env.PLAID_KV) return {};
  const raw = await env.PLAID_KV.get(DRAWINGS_KEY, "json").catch(() => null);
  const out = {};
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return out;
  for (const [view, d] of Object.entries(raw)) {
    if (!DRAWING_VIEW.test(view) || !d || typeof d !== "object") continue;
    const keep = (list, clean) => (Array.isArray(list) ? list.flatMap((x) => { try { return [clean(x)]; } catch { return []; } }) : []);
    const markers = keep(d.markers, cleanMarker), levels = keep(d.levels, cleanLevel);
    if (markers.length || levels.length) out[view] = { markers, levels };
  }
  return out;
}

/**
 * Applies changes to the drawings and answers with all of them. Each change is idempotent, so the app
 * can send again the changes made offline: { op: "add", view, kind: "marker" | "level", item } adds or
 * replaces by id, { op: "remove", view, kind, id } and { op: "clear", view } remove. A single change or
 * { ops: [...] } (applied in order, all or nothing).
 */
async function drawingsOp(env, input) {
  if (!env.PLAID_KV) throw new HttpError(500, "drawings_not_configured", "the PLAID_KV binding is needed to store chart drawings");
  const ops = Array.isArray(input.ops) ? input.ops : [input];
  if (!ops.length || ops.length > DRAWINGS_MAX_OPS) throw new HttpError(400, "bad_request", `from 1 to ${DRAWINGS_MAX_OPS} changes per request`);
  const all = await loadDrawings(env);
  for (const o of ops) {
    const op = o && typeof o === "object" ? o : {};
    const view = typeof op.view === "string" ? op.view : "";
    if (!DRAWING_VIEW.test(view)) throw new HttpError(400, "bad_request", "view missing or invalid");
    if (op.op === "clear") { delete all[view]; continue; }
    if (op.kind !== "marker" && op.kind !== "level") throw new HttpError(400, "bad_request", 'kind must be "marker" or "level"');
    const listKey = op.kind === "marker" ? "markers" : "levels";
    const d = all[view] || { markers: [], levels: [] };
    if (op.op === "add") {
      const item = op.kind === "marker" ? cleanMarker(op.item) : cleanLevel(op.item);
      const list = d[listKey].filter((x) => x.id !== item.id);
      if (list.length >= (op.kind === "marker" ? DRAWINGS_MAX_MARKERS : DRAWINGS_MAX_LEVELS)) throw new HttpError(400, "too_many", `too many ${listKey} in this view`);
      d[listKey] = list.concat(item);
    } else if (op.op === "remove") {
      d[listKey] = d[listKey].filter((x) => x.id !== op.id);
    } else {
      throw new HttpError(400, "bad_request", 'op must be "add", "remove" or "clear"');
    }
    if (d.markers.length || d.levels.length) all[view] = d;
    else delete all[view];
  }
  if (Object.keys(all).length > DRAWINGS_MAX_VIEWS) throw new HttpError(400, "too_many", `drawings in at most ${DRAWINGS_MAX_VIEWS} views`);
  await env.PLAID_KV.put(DRAWINGS_KEY, JSON.stringify(all));
  return { ok: true, drawings: all };
}

// ---------- chart indicators (chosen in the app, shared by every device) ----------

const INDICATORS_KEY = "indicators";
const INDICATORS_MAX = 8;
/** Parameters of each indicator and their ranges, as in the app (IND_TYPES in tracker.js). */
const INDICATOR_PARAMS = {
  sma: { n: [2, 400, 1] },
  ema: { n: [2, 400, 1] },
  bb: { n: [2, 400, 1], k: [0.5, 5, 0.5] },
  rsi: { n: [2, 100, 1] },
  macd: { f: [2, 100, 1], s: [3, 200, 1], g: [2, 100, 1] },
};

/** A valid indicator, or an HttpError: { id, type, color, ...parameters inside their ranges }. */
function cleanIndicator(x) {
  const a = x && typeof x === "object" ? x : {};
  const spec = Object.prototype.hasOwnProperty.call(INDICATOR_PARAMS, a.type) ? INDICATOR_PARAMS[a.type] : null;
  if (!spec || !drawingId(a.id)) throw new HttpError(400, "bad_request", "indicator needs an id and a known type");
  if (typeof a.color !== "string" || !/^#[0-9a-fA-F]{6}$/.test(a.color)) throw new HttpError(400, "bad_request", "indicator color must be #rrggbb");
  const out = { id: a.id, type: a.type, color: a.color.toLowerCase() };
  for (const [k, [min, max, step]] of Object.entries(spec)) {
    const v = Number(a[k]);
    if (typeof a[k] !== "number" || !isFinite(v) || v < min || v > max || Math.abs(v / step - Math.round(v / step)) > 1e-9) {
      throw new HttpError(400, "bad_request", `indicator ${a.type}: ${k} must be from ${min} to ${max}`);
    }
    out[k] = v;
  }
  if (a.type === "macd" && out.f >= out.s) throw new HttpError(400, "bad_request", "MACD: the fast period must be shorter than the slow one");
  return out;
}

async function loadIndicators(env) {
  if (!env.PLAID_KV) return [];
  const raw = await env.PLAID_KV.get(INDICATORS_KEY, "json").catch(() => null);
  return Array.isArray(raw) ? raw.flatMap((x) => { try { return [cleanIndicator(x)]; } catch { return []; } }).slice(0, INDICATORS_MAX) : [];
}

/** Replaces the whole list ({ indicators: [...] }, at most INDICATORS_MAX) and answers with it. */
async function saveIndicators(env, input) {
  if (!env.PLAID_KV) throw new HttpError(500, "indicators_not_configured", "the PLAID_KV binding is needed to store chart indicators");
  if (!Array.isArray(input.indicators) || input.indicators.length > INDICATORS_MAX) throw new HttpError(400, "bad_request", `indicators must be a list of at most ${INDICATORS_MAX}`);
  const list = input.indicators.map(cleanIndicator);
  if (new Set(list.map((x) => x.id)).size !== list.length) throw new HttpError(400, "bad_request", "indicator ids must be unique");
  await env.PLAID_KV.put(INDICATORS_KEY, JSON.stringify(list));
  return { ok: true, indicators: list };
}

// ---------- latest transactions of one account (detail view) ----------

/** Wallet records per account, kept briefly so reopening a detail does not call Wallet again. */
const walletTxCache = new Map();
const WALLET_TX_TTL_MS = 2 * 60 * 1000;
const WALLET_RECENT_TX = 20;

/**
 * GET /accounts/transactions?id=<account id from /wallet>
 * Plaid accounts: the transactions read with the last balance (no Plaid call), marked pending (counted
 * in the balance), excluded (pending already replaced by its posted transaction) or posted (already in
 * the bank's balance). Wallet accounts: the latest records, every one of them part of the balance.
 */
async function accountTransactions(env, id) {
  if (typeof id !== "string" || !/^[A-Za-z0-9:_-]{6,120}$/.test(id)) throw new HttpError(400, "bad_request", "id missing or invalid");
  if (id.startsWith("plaid:")) {
    if (!plaidConfigured(env)) throw new HttpError(404, "account_not_found");
    // Another isolate (or a background completion) may have written a newer read than this isolate's
    // memory: per Item, the newest of the two, as the /wallet answer uses.
    const shared = await env.PLAID_KV.get(PLAID_CACHE_KEY, "json").catch(() => null);
    let acc = null;
    for (const e of newestItems([plaidCache, shared]).values()) {
      acc = e.accounts.find((a) => a.id === id);
      if (acc) break;
    }
    if (!acc) throw new HttpError(404, "account_not_found", "account not in the last Plaid read");
    return {
      ok: true,
      id,
      source: "plaid",
      currency: acc.currency,
      asOf: acc.txUpdatedAt || null,
      balance: acc.balance,
      posted: acc.postedBalance,
      pending: acc.pending ? acc.pending.amount : 0,
      unlisted: acc.pending ? acc.pending.unlisted || 0 : 0,
      windowDays: PLAID_PENDING_DAYS,
      transactions: acc.recent || null,
    };
  }
  if (!env.WALLET_API_TOKEN) throw new HttpError(500, "wallet_not_configured", "set the WALLET_API_TOKEN secret");
  const hit = walletTxCache.get(id);
  if (hit && Date.now() - hit.at < WALLET_TX_TTL_MS) return hit.body;
  if (Date.now() < walletBackoffUntil) throw new HttpError(503, "wallet_rate_limited", "Wallet asked to wait, retry later");
  const { data } = await walletFetch(env, "records", {
    accountId: id,
    sortBy: "-recordDate",
    limit: String(WALLET_RECENT_TX),
    recordDate: `gte.${isoDay(Date.now() - 365 * 86400000)}`, // without a date filter Wallet searches 3 months only
  });
  const records = data.records || [];
  const body = {
    ok: true,
    id,
    source: "wallet",
    currency: (records[0] && records[0].amount && records[0].amount.currencyCode) || null,
    transactions: records.map((r) => ({
      date: String(r.recordDate || "").slice(0, 10),
      name: String(r.note || "").slice(0, 80),
      amount: round2(Number(r.amount && r.amount.value) || 0),
      status: r.recordState === "uncleared" ? "uncleared" : "posted",
      transfer: !!r.transfer,
    })),
  };
  const now = Date.now();
  for (const [k, v] of walletTxCache) if (now - v.at >= WALLET_TX_TTL_MS) walletTxCache.delete(k);
  walletTxCache.set(id, { at: now, body });
  return body;
}

// ---------- recent transactions of every account (Android notifications) ----------

const RECENT_DAYS_DEFAULT = 14;
const RECENT_DAYS_MAX = 30;
const WALLET_RECENT_LIMIT = 100;
let walletRecentCache = { at: 0, since: "", records: null };

/**
 * GET /transactions/recent?days=N
 * Every account of /wallet: Plaid accounts from the last Plaid read (no extra Plaid call), Wallet accounts
 * from one Wallet records call (cached WALLET_TX_TTL_MS). Each item has a stable id; a posted Plaid
 * transaction also names the pending one it replaced (pendingId).
 */
async function recentTransactions(env, ctx, daysParam) {
  const days = Math.min(RECENT_DAYS_MAX, Math.max(1, Math.round(Number(daysParam)) || RECENT_DAYS_DEFAULT));
  const since = isoDay(Date.now() - days * 86400000);
  const summary = await walletSummary(env, false, ctx);
  const byId = new Map(summary.accounts.map((a) => [a.id, a]));
  const out = [];
  if (plaidConfigured(env)) {
    const shared = await env.PLAID_KV.get(PLAID_CACHE_KEY, "json").catch(() => null);
    for (const entry of newestItems([plaidCache, shared]).values()) {
      for (const acc of entry.accounts) {
        const a = byId.get(acc.id); // joint-account copies dropped by /wallet are skipped here too
        if (!a) continue;
        for (const t of acc.recent || []) {
          if (!t.date || t.date < since) continue;
          out.push({
            id: t.id ? `plaid:${t.id}` : null,
            pendingId: t.pendingId ? `plaid:${t.pendingId}` : null,
            source: "plaid",
            accountId: a.id,
            account: a.name,
            currency: a.currency,
            date: t.date,
            name: t.name,
            amount: t.amount,
            status: t.status,
          });
        }
      }
    }
  }
  let wallet = { ok: true, error: null };
  const walletIds = new Set(summary.accounts.filter((a) => a.source === "wallet").map((a) => a.id));
  if (walletIds.size && env.WALLET_API_TOKEN) {
    try {
      let records = walletRecentCache.records;
      if (!records || walletRecentCache.since !== since || Date.now() - walletRecentCache.at >= WALLET_TX_TTL_MS) {
        if (Date.now() < walletBackoffUntil) throw new HttpError(503, "wallet_rate_limited", "Wallet asked to wait, retry later");
        const { data } = await walletFetch(env, "records", { sortBy: "-recordDate", limit: String(WALLET_RECENT_LIMIT), recordDate: `gte.${since}` });
        records = data.records || [];
        walletRecentCache = { at: Date.now(), since, records };
      }
      for (const r of records) {
        const a = byId.get(r.accountId);
        if (!a || !walletIds.has(r.accountId)) continue;
        out.push({
          id: r.id ? `wallet:${r.id}` : null,
          pendingId: null,
          source: "wallet",
          accountId: a.id,
          account: a.name,
          currency: (r.amount && r.amount.currencyCode) || a.currency,
          date: String(r.recordDate || "").slice(0, 10),
          name: String(r.counterParty || r.note || (r.category && r.category.name) || "").slice(0, 80),
          amount: round2(Number(r.amount && r.amount.value) || 0),
          status: r.recordState === "uncleared" ? "uncleared" : "posted",
          transfer: !!r.transfer,
        });
      }
    } catch (err) {
      wallet = { ok: false, error: { code: (err instanceof HttpError && err.code) || "wallet_error", message: String((err && err.message) || err) } };
    }
  }
  out.sort((x, y) => (x.date < y.date ? 1 : x.date > y.date ? -1 : 0));
  return { ok: true, generatedAt: new Date().toISOString(), since, days, wallet, transactions: out };
}

// ---------- brief workbook (.xlsx) ----------

const XLSX_MIME = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
const BRIEF_SHEET_PREFIX = "Portfolio_Data_";

/** GET /brief/xlsx: the newest Portfolio_Data_* Google Sheet of the folder, exported by Drive as .xlsx. */
async function briefXlsx(env, cors) {
  const folder = (env.FOLDER_ID || "").trim();
  if (!/^[A-Za-z0-9_-]{10,}$/.test(folder)) throw new HttpError(500, "folder_not_configured", "set FOLDER_ID to the Drive folder id");
  const params = new URLSearchParams({
    q: `'${folder}' in parents and name contains '${BRIEF_SHEET_PREFIX}' and mimeType = 'application/vnd.google-apps.spreadsheet' and trashed = false`,
    orderBy: "modifiedTime desc",
    pageSize: "1",
    fields: "files(id,name,modifiedTime)",
    supportsAllDrives: "true",
    includeItemsFromAllDrives: "true",
  });
  const data = await (await driveFetch(env, `${DRIVE_FILES}?${params}`)).json();
  const file = data.files && data.files[0];
  if (!file) throw new HttpError(404, "no_workbook", "no Portfolio_Data_* sheet is visible in the folder");
  const res = await driveFetch(env, `${DRIVE_FILES}/${encodeURIComponent(file.id)}/export?mimeType=${encodeURIComponent(XLSX_MIME)}`);
  const safeName = String(file.name).replace(/[^A-Za-z0-9_.-]/g, "_");
  return new Response(res.body, {
    status: 200,
    headers: {
      ...cors,
      "Content-Type": XLSX_MIME,
      "Content-Disposition": `attachment; filename="${safeName}.xlsx"`,
      "X-File-Version": `"${file.id}-${file.modifiedTime}"`,
      "Last-Modified": new Date(file.modifiedTime).toUTCString(),
    },
  });
}

// ---------- bank logos (Android app) ----------

const LOGOS_KEY = "logos";
const LOGO_REFRESH_MS = 30 * 86400000;
const LOGO_RETRY_MS = 7 * 86400000;

async function institutionInfo(env, institutionId) {
  const data = await plaidCall(env, "/institutions/get_by_id", {
    institution_id: institutionId,
    country_codes: plaidCountries(env),
    options: { include_optional_metadata: true },
  }, PLAID_CALL_TIMEOUT_MS);
  const i = data.institution || {};
  return { institutionId, name: i.name || null, color: /^#[0-9a-f]{6}$/i.test(i.primary_color || "") ? i.primary_color : null, logo: typeof i.logo === "string" ? i.logo : null, at: Date.now() };
}

/**
 * Banks Plaid does not list (its institution search covers PLAID_COUNTRY_CODES only) or lists without
 * a logo: the logo is the bank's own site icon, fetched once and kept in PLAID_KV with the other logos. An account matches
 * when its name contains every word of the entry.
 */
const WEB_LOGOS = [
  { words: ["hype"], name: "Hype (Banca Sella)", url: "https://www.hype.it/favicon-96x96.png" },
  // Plaid has these institutions but without a logo.
  { words: ["chase"], name: "Chase", url: "https://www.chase.com/etc/designs/chase-ux/favicon-120.png" },
  { words: ["wells", "fargo"], name: "Wells Fargo", url: "https://www17.wellsfargomedia.com/assets/images/icons/apple-touch-icon_120x120.png" },
];

async function webLogo(store, entry, now) {
  store.web = store.web || {};
  const cur = store.web[entry.url];
  if (cur && (cur.logo ? now - (cur.at || 0) < LOGO_REFRESH_MS : now - (cur.at || 0) < LOGO_RETRY_MS)) {
    return { info: cur.logo ? { name: entry.name, color: null, logo: cur.logo } : null, changed: false };
  }
  let logo = null;
  try {
    const res = await fetch(entry.url, { signal: AbortSignal.timeout(PLAID_CALL_TIMEOUT_MS) });
    const type = res.headers.get("content-type") || "";
    const buf = res.ok && /^image\/png/.test(type) ? new Uint8Array(await res.arrayBuffer()) : null;
    if (buf && buf.length > 0 && buf.length <= 64 * 1024) {
      let bin = "";
      for (let i = 0; i < buf.length; i += 0x8000) bin += String.fromCharCode(...buf.subarray(i, i + 0x8000));
      logo = btoa(bin);
    }
  } catch { /* try again next week */ }
  store.web[entry.url] = logo ? { logo, at: now } : { logo: null, at: now };
  return { info: logo ? { name: entry.name, color: null, logo } : null, changed: true };
}

/** Words of an account name that are worth searching (letters only, 3+ chars). */
const nameWords = (s) => String(s || "").toLowerCase().normalize("NFD").replace(/[\u0300-\u036f]/g, "").split(/[^a-z]+/).filter((w) => w.length >= 3);

/**
 * GET /institutions/logos. Plaid banks: institution of the Item (its id from the Item record, else
 * /item/get), with Plaid's logo and colour, refreshed monthly. Wallet bank-synced accounts: an
 * institution chosen by hand, else one found by searching the account's name, accepted only when every
 * word of the institution's name appears in the account's name (retried weekly). One KV write when
 * something changed.
 */
async function accountLogos(env, ctx) {
  const store = (await env.PLAID_KV.get(LOGOS_KEY, "json").catch(() => null)) || {};
  store.byItem = store.byItem || {};
  store.byAccount = store.byAccount || {};
  let changed = false;
  const now = Date.now();
  const items = await plaidItems(env);
  await Promise.all(items.map(async (item) => {
    const cur = store.byItem[item.itemId];
    if (cur && now - (cur.at || 0) < LOGO_REFRESH_MS) return;
    try {
      let institutionId = item.institutionId;
      if (!institutionId) institutionId = (await plaidCall(env, "/item/get", { access_token: item.accessToken }, PLAID_CALL_TIMEOUT_MS)).item.institution_id;
      if (!institutionId) return;
      store.byItem[item.itemId] = await institutionInfo(env, institutionId);
      changed = true;
    } catch { /* keep what we have */ }
  }));
  const summary = await walletSummary(env, false, ctx);
  const logos = {};
  const pick = (x) => (x && (x.logo || x.color || x.name) ? { name: x.name, color: x.color, logo: x.logo } : null);
  for (const a of summary.accounts) {
    const manual = store.byAccount[a.id] || (a.walletId && store.byAccount[a.walletId]);
    if (manual && manual.manual) { const p = pick(manual); if (p) logos[a.id] = p; continue; }
    // A Plaid institution with its logo wins; one without a logo falls back to the bank's site icon.
    const plaidInfo = a.itemId && store.byItem[a.itemId] ? pick(store.byItem[a.itemId]) : null;
    if (plaidInfo && plaidInfo.logo) { logos[a.id] = plaidInfo; continue; }
    const words = new Set([...nameWords(a.originalName || a.name), ...nameWords(plaidInfo && plaidInfo.name)]);
    const web = WEB_LOGOS.find((e) => e.words.every((x) => words.has(x)));
    if (web) {
      const r = await webLogo(store, web, now);
      if (r.changed) changed = true;
      if (r.info) { logos[a.id] = { ...r.info, name: (plaidInfo && plaidInfo.name) || r.info.name, color: (plaidInfo && plaidInfo.color) || null }; continue; }
    }
    if (a.itemId && store.byItem[a.itemId]) { if (plaidInfo) logos[a.id] = plaidInfo; continue; }
    if (a.source !== "wallet" || !a.bankSync) continue;
    let found = store.byAccount[a.id];
    if (!found || (!found.institutionId && now - (found.at || 0) >= LOGO_RETRY_MS)) {
      found = { institutionId: null, at: now };
      try {
        const res = await plaidInstitutions(env, (a.originalName || a.name).slice(0, 80));
        const hit = res.institutions.find((i) => { const w = nameWords(i.name); return w.length && w.every((x) => words.has(x)); });
        if (hit) found = await institutionInfo(env, hit.id);
      } catch { /* try again next week */ }
      store.byAccount[a.id] = found;
      changed = true;
    }
    const p = pick(found);
    if (p) logos[a.id] = p;
  }
  if (changed) await env.PLAID_KV.put(LOGOS_KEY, JSON.stringify(store)).catch(() => {});
  return { ok: true, logos };
}

/** POST /institutions/logos {accountId, institutionId|null}: the bank of an account, chosen by hand. */
async function setAccountLogo(env, ctx, input) {
  const id = typeof input.accountId === "string" ? input.accountId : "";
  if (!/^[A-Za-z0-9:_-]{6,120}$/.test(id)) throw new HttpError(400, "bad_request", "accountId missing or invalid");
  const store = (await env.PLAID_KV.get(LOGOS_KEY, "json").catch(() => null)) || {};
  store.byAccount = store.byAccount || {};
  if (input.institutionId == null || input.institutionId === "") {
    delete store.byAccount[id];
  } else {
    if (typeof input.institutionId !== "string" || !/^ins_[A-Za-z0-9]{1,40}$/.test(input.institutionId)) throw new HttpError(400, "bad_request", "institutionId invalid");
    store.byAccount[id] = { ...(await institutionInfo(env, input.institutionId)), manual: true };
  }
  await env.PLAID_KV.put(LOGOS_KEY, JSON.stringify(store));
  return accountLogos(env, ctx);
}
