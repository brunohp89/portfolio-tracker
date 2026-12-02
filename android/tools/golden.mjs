// Runs tracker.js's own KPI functions on the synthetic snapshot and writes the expected results
// for the Kotlin port's golden test (MetricsGoldenTest).
// Usage (from android/): node tools/golden.mjs > app/src/test/resources/golden/expected.json
import fs from 'node:fs';
import vm from 'node:vm';

const src = fs.readFileSync(new URL('../../tracker.js', import.meta.url), 'utf8');
const snap = JSON.parse(fs.readFileSync(new URL('../app/src/test/resources/golden/snapshot.json', import.meta.url), 'utf8'));

/** Source text of a top-level `function name(...) {...}` in tracker.js. */
function fn(name) {
  const start = src.indexOf(`\nfunction ${name}(`);
  if (start < 0) throw new Error(`missing ${name}`);
  let i = src.indexOf('{', src.indexOf(')', start));
  let depth = 0;
  for (; i < src.length; i++) {
    if (src[i] === '{') depth++;
    else if (src[i] === '}' && --depth === 0) break;
  }
  return src.slice(start, i + 1);
}

const NOW = Date.UTC(2026, 11, 1, 15, 30); // fixed "now" shared with the Kotlin test
const prices = { AAA: 103.25, BBB: 247.1, FNDX: 15.35, BTC: 92500 };
const dayRefs = { AAA: 101.0, BBB: 249.0, FNDX: 15.2, BTC: 91800 };
const benchLive = { AOA: { price: 81.2 }, AOK: { price: 40.4 } };

const code = [
  'const DAY_MS = 86400000; const YEAR_DAYS = 365.25;',
  "const isoDayMs = (iso) => Date.parse(String(iso).slice(0, 10) + 'T00:00:00Z');",
  ...['xirr', 'scopeFlows', 'irrStats', 'scopeHistoryValues', 'firstOnOrAfter', 'buildTwrBase', 'twrStats', 'benchStats', 'pnlParts', 'scopeClosed', 'scopeRealized', 'aggregate'].map(fn),
  'function twrBase() { return buildTwrBase(); }',
].join('\n');

const results = {};
for (const scope of ['all', 'broker', 'crypto']) {
  const state = { snap, scope, custom: new Set() };
  const positions = () => snap.positions;
  const ctx = {
    state, BK: 'brk', BROKER: 'Brk', benchLive, Math, Number, String, Object, Array, Set, Map, isFinite, Infinity, NaN,
    Date: class extends Date { static now() { return NOW; } },
    positions,
    bySym: (s) => positions().find((p) => p.symbol === s),
    isMarketPos: (p) => p.kind !== 'static',
    priceOf: (p) => prices[p.symbol] ?? p.price,
    staticIncluded: () => scope !== 'crypto',
    scopePositions: () => scope === 'broker' ? positions().filter((p) => p.account === 'Brk') : scope === 'crypto' ? positions().filter((p) => p.kind === 'crypto') : positions(),
    tzParts: (t) => ({ y: new globalThis.Date(t * 1000).getUTCFullYear() }),
    bucketStart: (t, sec) => Math.floor(t / sec) * sec,
  };
  vm.createContext(ctx);
  vm.runInContext(code, ctx);
  const irr = vm.runInContext('irrStats()', ctx);
  const twr = vm.runInContext('twrStats()', ctx);
  const bench = twr.why ? { why: twr.why } : vm.runInContext('benchStats(twrStats())', ctx);
  const pnl = vm.runInContext('pnlParts()', ctx);
  // KPIs as updateKpis computes them (inline in tracker.js, which writes the DOM).
  let value = 0, day = 0, pnlV = 0, prevVal = 0;
  for (const p of ctx.scopePositions()) {
    if (p.kind === 'static') { if (scope === 'crypto') continue; value += p.value; pnlV += p.value - p.cost; prevVal += p.value; continue; }
    const px = ctx.priceOf(p), pv = dayRefs[p.symbol] ?? p.prev;
    value += p.qty * px; pnlV += p.qty * px - p.cost;
    if (pv) { day += p.qty * (px - pv); prevVal += p.qty * pv; } else prevVal += p.qty * px;
  }
  results[scope] = {
    kpis: { value, day, dayPct: prevVal ? day / prevVal : 0, pnl: pnlV },
    irr: irr.why ? null : { r: irr.r, first: irr.first, years: irr.years, net: irr.net, n: irr.n, value: irr.value },
    twr: twr.why ? null : { total: twr.total, ann: twr.ann, ytd: twr.ytd, y1: twr.y1, step: twr.step, first: twr.first, lastDate: twr.lastDate },
    bench: bench.why ? null : { total: bench.total, ann: bench.ann, ytd: bench.ytd, y1: bench.y1, step: bench.step },
    pnl: { total: pnl.total, complete: pnl.complete, invested: pnl.invested, parts: pnl.parts.map((x) => [x.k, x.v == null || !isFinite(x.v) ? null : x.v]) },
  };
}
// aggregate(): two symbols with uneven timestamps, hourly buckets resampled to 4 hours.
{
  const ctx = { Math, bucketStart: (t, sec) => Math.floor(t / sec) * sec };
  vm.createContext(ctx);
  vm.runInContext(fn('aggregate'), ctx);
  const s1 = { q: 2, bars: [[0, 10, 11, 9, 10.5], [3600, 10.5, 12, 10, 11], [7200, 11, 11.5, 10.5, 11.2], [18000, 11.2, 13, 11, 12.5]].map(([t, o, h, l, c]) => ({ t, o, h, l, c })) };
  const s2 = { q: 0.5, bars: [[3600, 100, 101, 99, 100.5], [10800, 100.5, 104, 100, 103], [18000, 103, 103, 98, 99]].map(([t, o, h, l, c]) => ({ t, o, h, l, c })) };
  results.aggregate = vm.runInContext(`aggregate(${JSON.stringify([s1, s2])}, 500, 0, 14400)`, ctx);
}
// Expected shortfall (esReturns, esStats): deterministic closes, stocks on weekdays, BTC every day.
{
  const closes = new Map();
  const day0 = Date.UTC(2025, 8, 1);
  let seed = 7;
  const rnd = () => { seed = (seed * 1103515245 + 12345) % 2147483648; return seed / 2147483648 - 0.5; };
  for (const [sym, base, vol, weekdays] of [['AAA', 100, 0.012, true], ['BBB', 250, 0.02, true], ['FNDX', 15, 0.008, true], ['BTC', 90000, 0.035, false]]) {
    const m = new Map(); let px = base;
    for (let i = 0; i < 460; i++) {
      const d = new Date(day0 + i * 86400000);
      if (weekdays && (d.getUTCDay() === 0 || d.getUTCDay() === 6)) continue;
      px *= 1 + vol * rnd() * 2;
      m.set(d.toISOString().slice(0, 10), Math.round(px * 100) / 100);
    }
    closes.set(sym, m);
  }
  results.esCloses = Object.fromEntries([...closes].map(([k, m]) => [k, Object.fromEntries(m)]));
  for (const scope of ['all', 'crypto']) {
    const state = { snap, scope, custom: new Set() };
    const ctx = {
      state, Math, Number, String, Object, Array, Set, Map, isFinite, Infinity, NaN,
      risk: { closes, cutNy: '2026-12-01', cutUtc: '2026-12-01' },
      esCache: { key: null, closes: null, snap: null, base: null },
      ES_LOOKBACK: 250, ES_ALPHA: 0.05, ES_MIN_DAYS: 60,
      isMarketPos: (p) => p.kind !== 'static',
      priceOf: (p) => prices[p.symbol] ?? p.price,
      prevOf: (p) => dayRefs[p.symbol] ?? p.prev,
      scopePositions: () => scope === 'crypto' ? snap.positions.filter((p) => p.kind === 'crypto') : snap.positions,
    };
    vm.createContext(ctx);
    vm.runInContext(['quantileSorted', 'esReturns', 'esStats'].map(fn).join('\n'), ctx);
    const st = vm.runInContext('esStats()', ctx);
    results['es_' + scope] = st ? { es: st.es, var: st.var, n: st.n, from: st.from, to: st.to, base: st.base } : null;
  }
}
results.now = NOW;
results.prices = prices;
results.dayRefs = dayRefs;
results.benchLive = Object.fromEntries(Object.entries(benchLive).map(([k, v]) => [k, v.price]));
process.stdout.write(JSON.stringify(results, null, 1) + '\n');
