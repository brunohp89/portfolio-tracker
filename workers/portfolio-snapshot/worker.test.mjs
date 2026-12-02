// Tests for the routes the Android app uses. Run: node --test workers/portfolio-snapshot/
// No network: fetch is replaced by a fake that answers the Wallet, Yahoo and Plaid calls.
import { test } from "node:test";
import assert from "node:assert/strict";
import worker from "./worker.js";

const TOKEN = "main-token-for-tests-0123456789";
const today = new Date().toISOString().slice(0, 10);

function memoryKv(initial = {}) {
  const store = new Map(Object.entries(initial).map(([k, v]) => [k, JSON.stringify(v)]));
  return {
    store,
    async get(key, type) {
      const v = store.get(key);
      if (v == null) return null;
      return type === "json" ? JSON.parse(v) : v;
    },
    async put(key, value) {
      store.set(key, value);
    },
    async list({ prefix }) {
      return { keys: [...store.keys()].filter((k) => k.startsWith(prefix)).map((name) => ({ name })) };
    },
  };
}

const plaidAccount = {
  id: "plaid:acc1",
  name: "Card A",
  type: "CreditCard",
  currency: "USD",
  source: "plaid",
  institution: "Bank A",
  mask: "1111",
  balance: -50,
  itemId: "item1",
  recent: [
    { id: "tx-posted", pendingId: "tx-pending", date: today, name: "Shop", amount: -20, status: "posted" },
    { id: "tx-pending", pendingId: null, date: today, name: "Shop", amount: -20, status: "excluded" },
    { id: "tx-old", pendingId: null, date: "2000-01-01", name: "Old", amount: -1, status: "posted" },
  ],
};

const env = {
  TOKEN,
  WALLET_API_TOKEN: "wallet",
  PLAID_CLIENT_ID: "client",
  PLAID_SECRET: "secret",
  PLAID_KV: memoryKv({
    "plaid:summary": { at: Date.now(), items: [{ itemId: "item1", builtAt: Date.now() }], accounts: [plaidAccount] },
  }),
};

globalThis.fetch = async (url) => {
  const u = String(url);
  if (u.includes("query1.finance.yahoo.com")) {
    return Response.json({ chart: { result: [{ meta: { regularMarketPrice: 1.1, regularMarketTime: Date.now() / 1000 } }] } });
  }
  if (u.includes("/wallet/v1/api/accounts")) {
    return Response.json({
      accounts: [{ id: "w1", name: "Cash EUR", accountType: "Cash", currencyCode: "EUR", balance: { rawCurrentBalance: 100 } }],
      nextOffset: null,
    });
  }
  if (u.includes("/wallet/v1/api/records")) {
    return Response.json({
      records: [
        { id: "r1", accountId: "w1", counterParty: "Bakery", amount: { value: -3.5, currencyCode: "EUR" }, recordDate: `${today}T10:00:00Z`, recordState: "cleared" },
        { id: "r2", accountId: "not-listed", note: "Elsewhere", amount: { value: -9, currencyCode: "USD" }, recordDate: `${today}T09:00:00Z` },
      ],
    });
  }
  throw new Error(`unexpected fetch ${u}`);
};

const call = (path, { token, method = "GET", body } = {}) =>
  worker.fetch(
    new Request(`https://worker.test${path}`, {
      method,
      headers: { ...(token ? { Authorization: `Bearer ${token}` } : {}), ...(body ? { "Content-Type": "application/json" } : {}) },
      body: body ? JSON.stringify(body) : undefined,
    }),
    env,
    { waitUntil() {} },
  );

test("routes refuse a missing or wrong token", async () => {
  assert.equal((await call("/wallet")).status, 401);
  assert.equal((await call("/wallet", { token: "pd_wrong" })).status, 401);
});

test("pairing, device access and revocation", async () => {
  const paired = await (await call("/app/pair", { token: TOKEN, method: "POST", body: { name: "Galaxy" } })).json();
  assert.equal(paired.ok, true);
  assert.match(paired.token, /^pd_[A-Za-z0-9_-]{40,}$/);
  assert.ok(!env.PLAID_KV.store.get("devices").includes(paired.token), "only the hash is stored");

  assert.equal((await call("/wallet", { token: paired.token })).status, 200);
  assert.equal((await call("/app/pair", { token: paired.token, method: "POST", body: {} })).status, 403);

  const list = await (await call("/app/devices", { token: paired.token })).json();
  assert.deepEqual(list.devices.map((d) => d.name), ["Galaxy"]);
  assert.equal(list.devices[0].hash, undefined);

  const other = await (await call("/app/pair", { token: TOKEN, method: "POST", body: { name: "Tablet" } })).json();
  assert.equal((await call("/app/devices/revoke", { token: paired.token, method: "POST", body: { id: other.deviceId } })).status, 403);
  assert.equal((await call("/app/devices/revoke", { token: paired.token, method: "POST", body: { id: paired.deviceId } })).status, 200);
  assert.equal((await call("/wallet", { token: paired.token })).status, 401);
  assert.equal((await call("/app/devices/revoke", { token: TOKEN, method: "POST", body: { id: other.deviceId } })).status, 200);
});

test("a notify token only reads what notifications need", async () => {
  const n = await (await call("/app/pair", { token: TOKEN, method: "POST", body: { name: "Galaxy bg", scope: "notify" } })).json();
  assert.equal(n.scope, "notify");
  assert.equal((await call("/transactions/recent", { token: n.token })).status, 200);
  assert.equal((await call("/wallet", { token: n.token })).status, 200);
  assert.notEqual((await call("/snapshot", { token: n.token })).status, 403);
  assert.equal((await call("/labels", { token: n.token })).status, 403);
  assert.equal((await call("/accounts/manual", { token: n.token, method: "POST", body: { op: "delete", id: "x" } })).status, 403);
  assert.equal((await call("/app/devices/revoke", { token: n.token, method: "POST", body: { id: "someone-else" } })).status, 403);
  assert.equal((await call("/app/devices/revoke", { token: n.token, method: "POST", body: { id: n.deviceId } })).status, 200);
  assert.equal((await call("/wallet", { token: n.token })).status, 401);
});

test("recent transactions merge Plaid and Wallet with stable ids", async () => {
  const res = await call("/transactions/recent?days=7", { token: TOKEN });
  assert.equal(res.status, 200);
  const body = await res.json();
  const ids = body.transactions.map((t) => t.id).sort();
  assert.deepEqual(ids, ["plaid:tx-pending", "plaid:tx-posted", "wallet:r1"]);
  const posted = body.transactions.find((t) => t.id === "plaid:tx-posted");
  assert.equal(posted.pendingId, "plaid:tx-pending");
  assert.equal(posted.account, "Card A");
  const bakery = body.transactions.find((t) => t.id === "wallet:r1");
  assert.equal(bakery.name, "Bakery");
  assert.equal(bakery.currency, "EUR");
  assert.equal(body.wallet.ok, true);
});
