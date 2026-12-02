// Chart page of the Android app's Tracker. The app computes the portfolio's bars (chart time,
// already shifted to the phone's wall clock) and calls render(json); live prices arrive through
// updateLast(json). Indicator math is the same as tracker.js (SMA, EMA seeded with SMA, Bollinger
// with population SD, Wilder's RSI, MACD), so values match the PWA.
'use strict';
const errors = [];
window.addEventListener('error', (e) => { errors.push(String(e.message || e)); console.error(String(e.message || e)); showError(String(e.message || e)); });
// 2D canvases backed by memory instead of the GPU: drawn into the page's own tiles, so the chart shows
// even where Android composes the WebView offscreen and drops accelerated canvases.
(() => {
  const orig = HTMLCanvasElement.prototype.getContext;
  HTMLCanvasElement.prototype.getContext = function (type, opts) {
    if (type === '2d') opts = Object.assign({}, opts || {}, { willReadFrequently: true });
    return orig.call(this, type, opts);
  };
})();
function showError(msg) {
  const el = document.getElementById('empty');
  if (!el) return;
  el.textContent = 'Errore del grafico: ' + msg;
  el.style.display = 'flex';
}
const LWC = window.LightweightCharts;
const $ = (id) => document.getElementById(id);
let theme = { bg: '#0F1115', text: '#9BA2AE', grid: '#1E222A', border: '#2A2F38', up: '#5CC197', down: '#EE8A78', accent: '#8FB0EA', fg: '#E8EAEE', legendBg: 'rgba(15,17,21,.72)' };
let chart = null, main = null, mainType = null, markersApi = null, priceLines = [], indSeries = [], overlaySeries = [];
let bars = [], payload = null, startClose = null;

const usd = (v) => (v < 0 ? '−$' : '$') + Math.abs(v).toLocaleString('it-IT', { maximumFractionDigits: Math.abs(v) < 100 ? 2 : 0 });
const pct = (v) => (v >= 0 ? '+' : '−') + Math.abs(v * 100).toFixed(2).replace('.', ',') + '%';
const usdFormat = { type: 'custom', minMove: 0.01, formatter: usd };
const oscFormat = { type: 'custom', minMove: 0.01, formatter: (v) => (Math.abs(v) >= 100 ? v.toFixed(0) : v.toFixed(2)) };

function ensureChart() {
  if (chart) return;
  chart = LWC.createChart($('chart'), {
    autoSize: true,
    layout: { background: { type: 'solid', color: theme.bg }, textColor: theme.text, fontSize: 11, fontFamily: 'Inter, system-ui, sans-serif', attributionLogo: true, panes: { separatorColor: theme.border } },
    grid: { vertLines: { color: theme.grid }, horzLines: { color: theme.grid } },
    rightPriceScale: { borderColor: theme.border, scaleMargins: { top: 0.14, bottom: 0.08 } },
    timeScale: { borderColor: theme.border, timeVisible: true, secondsVisible: false, rightOffset: 3 },
    crosshair: { mode: LWC.CrosshairMode.Normal },
    // Vertical swipes scroll the screen (the app passes them on); horizontal ones pan the chart.
    handleScroll: { vertTouchDrag: false },
    localization: { locale: 'it-IT' },
  });
  chart.subscribeCrosshairMove((param) => legend(param && param.time != null ? param.time : null));
  // Taps are detected here rather than with chart.subscribeClick: Lightweight Charts drops a second
  // tap that comes within 500 ms of the first at another point, which the ruler needs.
  const el = $('chart');
  let down = null;
  el.addEventListener('pointerdown', (e) => { down = { x: e.clientX, y: e.clientY, t: e.timeStamp }; });
  el.addEventListener('pointerup', (e) => {
    const d = down; down = null;
    if (!d || Math.hypot(e.clientX - d.x, e.clientY - d.y) > 10 || e.timeStamp - d.t > 600) return;
    const r = el.getBoundingClientRect();
    const x = e.clientX - r.left, y = e.clientY - r.top;
    if (x < 0 || x > chart.timeScale().width()) return;   // the price scale, not the plot
    onClick({ point: { x, y } });
  });
}

function applyTheme(t) {
  theme = Object.assign(theme, t || {});
  document.body.style.background = theme.bg;
  $('legend').style.background = theme.legendBg;
  $('legend').style.color = theme.fg;
  $('empty').style.color = theme.text;
  if (!chart) return;
  chart.applyOptions({
    layout: { background: { type: 'solid', color: theme.bg }, textColor: theme.text, panes: { separatorColor: theme.border } },
    grid: { vertLines: { color: theme.grid }, horzLines: { color: theme.grid } },
    rightPriceScale: { borderColor: theme.border },
    timeScale: { borderColor: theme.border },
  });
  if (payload) render(payload, true);
}

// ---------- indicator math (from tracker.js) ----------
function smaOf(v, n) {
  const out = new Array(v.length).fill(null);
  let sum = 0, cnt = 0;
  for (let i = 0; i < v.length; i++) {
    if (v[i] == null) { sum = 0; cnt = 0; continue; }
    sum += v[i]; cnt++;
    if (cnt > n) sum -= v[i - n];
    if (cnt >= n) out[i] = sum / n;
  }
  return out;
}
function emaOf(v, n) {
  const out = new Array(v.length).fill(null);
  const a = 2 / (n + 1);
  let prev = null, seed = 0, cnt = 0;
  for (let i = 0; i < v.length; i++) {
    if (v[i] == null) continue;
    if (prev == null) { seed += v[i]; cnt++; if (cnt === n) { prev = seed / n; out[i] = prev; } }
    else { prev = a * v[i] + (1 - a) * prev; out[i] = prev; }
  }
  return out;
}
function bollingerOf(v, n, k) {
  const mid = smaOf(v, n), up = new Array(v.length).fill(null), lo = new Array(v.length).fill(null);
  for (let i = n - 1; i < v.length; i++) {
    if (mid[i] == null) continue;
    let s = 0;
    for (let j = i - n + 1; j <= i; j++) s += (v[j] - mid[i]) ** 2;
    const sd = Math.sqrt(s / n);
    up[i] = mid[i] + k * sd; lo[i] = mid[i] - k * sd;
  }
  return { mid, up, lo };
}
function rsiOf(v, n) {
  const out = new Array(v.length).fill(null);
  let gain = 0, loss = 0;
  for (let i = 1; i < v.length; i++) {
    const d = v[i] - v[i - 1], g = Math.max(d, 0), l = Math.max(-d, 0);
    if (i <= n) { gain += g; loss += l; if (i < n) continue; gain /= n; loss /= n; }
    else { gain = (gain * (n - 1) + g) / n; loss = (loss * (n - 1) + l) / n; }
    out[i] = loss === 0 ? (gain === 0 ? 50 : 100) : 100 - 100 / (1 + gain / loss);
  }
  return out;
}
function macdOf(v, f, s, g) {
  const ef = emaOf(v, f), es = emaOf(v, s);
  const macd = v.map((_, i) => (ef[i] != null && es[i] != null ? ef[i] - es[i] : null));
  const signal = emaOf(macd, g);
  const hist = macd.map((m, i) => (m != null && signal[i] != null ? m - signal[i] : null));
  return { macd, signal, hist };
}
const lineData = (vals) => vals.map((v, i) => (v == null ? { time: bars[i].time } : { time: bars[i].time, value: v }));

function clearIndicators() {
  for (const s of indSeries) chart.removeSeries(s);
  indSeries = [];
  while (chart.panes().length > 1) chart.removePane(chart.panes().length - 1);
}

function drawIndicators(list, scale) {
  clearIndicators();
  const closes = bars.map((b) => b.close);
  const over = { priceLineVisible: false, lastValueVisible: false, crosshairMarkerVisible: false, autoscaleInfoProvider: () => null, priceFormat: usdFormat };
  let pane = 0;
  for (const x of list || []) {
    if (!x || !x.type) continue;
    const color = /^#[0-9a-f]{6}$/i.test(x.color) ? x.color : theme.accent;
    // On the % scale each series is measured from its own first value: an average would sit away from
    // the price, so overlays are hidden there (as in the PWA).
    if (scale === 2 && (x.type === 'sma' || x.type === 'ema' || x.type === 'bb')) continue;
    if (x.type === 'sma' || x.type === 'ema') {
      const s = chart.addSeries(LWC.LineSeries, { ...over, color, lineWidth: 2 });
      s.setData(lineData(x.type === 'sma' ? smaOf(closes, x.n) : emaOf(closes, x.n)));
      indSeries.push(s);
    } else if (x.type === 'bb') {
      const b = bollingerOf(closes, x.n, x.k);
      for (const k of ['up', 'mid', 'lo']) {
        const s = chart.addSeries(LWC.LineSeries, { ...over, color, lineWidth: 1, lineStyle: k === 'mid' ? LWC.LineStyle.Dashed : LWC.LineStyle.Solid });
        s.setData(lineData(b[k]));
        indSeries.push(s);
      }
    } else if ((x.type === 'rsi' || x.type === 'macd') && pane < 2) {
      pane++;
      const osc = { priceLineVisible: false, lastValueVisible: true, priceFormat: oscFormat };
      if (x.type === 'rsi') {
        const s = chart.addSeries(LWC.LineSeries, { ...osc, color, lineWidth: 2, autoscaleInfoProvider: () => ({ priceRange: { minValue: 0, maxValue: 100 } }) }, pane);
        s.setData(lineData(rsiOf(closes, x.n)));
        for (const lvl of [70, 30]) s.createPriceLine({ price: lvl, color: theme.border, lineWidth: 1, lineStyle: LWC.LineStyle.Dashed, axisLabelVisible: false });
        indSeries.push(s);
      } else {
        const m = macdOf(closes, x.f, x.s, x.g);
        const hist = chart.addSeries(LWC.HistogramSeries, { priceLineVisible: false, lastValueVisible: false, priceFormat: oscFormat }, pane);
        hist.setData(m.hist.map((v, i) => (v == null ? { time: bars[i].time } : { time: bars[i].time, value: v, color: v >= 0 ? theme.up + '99' : theme.down + '99' })));
        const line = chart.addSeries(LWC.LineSeries, { ...osc, color, lineWidth: 2 }, pane);
        line.setData(lineData(m.macd));
        const sig = chart.addSeries(LWC.LineSeries, { ...osc, color: theme.text, lineWidth: 1 }, pane);
        sig.setData(lineData(m.signal));
        indSeries.push(hist, line, sig);
      }
      try { chart.panes()[pane].setHeight(90); } catch (e) { /* older API */ }
    }
  }
}

/** Extra lines on the price pane: the view's real value, the net contributions ({name, color, dashed, points: [[t, v]]}). */
function drawLines(list) {
  for (const s of overlaySeries) chart.removeSeries(s);
  overlaySeries = [];
  for (const l of list) {
    const pts = (l.points || []).filter((x) => Array.isArray(x) && isFinite(x[0]) && isFinite(x[1])).sort((a, b) => a[0] - b[0]);
    const data = [];
    for (const [t, v] of pts) { if (data.length && data[data.length - 1].time === t) data[data.length - 1].value = v; else data.push({ time: t, value: v }); }
    if (data.length < 2) continue;
    const opts = {
      color: /^#[0-9a-f]{6}$/i.test(l.color) ? l.color : theme.text, lineWidth: l.dashed ? 1 : 2,
      lineStyle: l.dashed ? LWC.LineStyle.Dashed : LWC.LineStyle.Solid, priceLineVisible: false, lastValueVisible: !!l.dashed,
      title: l.dashed ? (l.name || '') : '', crosshairMarkerVisible: false, priceFormat: usdFormat,
    };
    if (l.dashed) opts.autoscaleInfoProvider = () => null; // do not squash the value scale
    const s = chart.addSeries(LWC.LineSeries, opts);
    s.setData(data);
    overlaySeries.push(s);
  }
}

function makeMain(type) {
  if (main && mainType === type) return;
  if (main) { chart.removeSeries(main); main = null; markersApi = null; priceLines = []; }
  const common = { priceFormat: usdFormat, priceLineVisible: true, lastValueVisible: true };
  main = type === 'candle'
    ? chart.addSeries(LWC.CandlestickSeries, { ...common, upColor: theme.up, downColor: theme.down, borderVisible: false, wickUpColor: theme.up, wickDownColor: theme.down })
    : chart.addSeries(LWC.AreaSeries, { ...common, lineColor: theme.accent, topColor: theme.accent + '40', bottomColor: theme.accent + '00', lineWidth: 2 });
  mainType = type;
}

function mainData() {
  return mainType === 'candle' ? bars : bars.map((b) => ({ time: b.time, value: b.close }));
}

/**
 * Bars ready for Lightweight Charts: strictly increasing times and finite prices. Chart times are
 * wall-clock times, so when the clocks go back (DST ends) two hours share one time; such bars are
 * merged into one (first open, highest high, lowest low, last close). A repeated time makes the
 * library fail on every paint and leave the chart empty.
 */
function cleanBars(raw) {
  const out = [];
  const rows = raw.filter((b) => Array.isArray(b) && b.slice(0, 5).every((x) => typeof x === 'number' && isFinite(x)))
    .map((b, k) => ({ time: b[0], open: b[1], high: b[2], low: b[3], close: b[4], k }))
    .sort((a, b) => a.time - b.time || a.k - b.k);
  for (const r of rows) {
    const last = out[out.length - 1];
    if (last && last.time === r.time) { last.high = Math.max(last.high, r.high); last.low = Math.min(last.low, r.low); last.close = r.close; }
    else out.push({ time: r.time, open: r.open, high: r.high, low: r.low, close: r.close });
  }
  return out;
}

/** Draws a payload: { type, bars: [[t,o,h,l,c]], from, indicators, markers, levels }. */
let diagTimer = 0;
function render(p, keepZoom) {
  clearTimeout(diagTimer);
  diagTimer = setTimeout(diagnose, 1500);
  if (typeof p === 'string') p = JSON.parse(p);
  payload = p;
  ensureChart();
  bars = cleanBars(p.bars || []);
  $('empty').textContent = 'Nessun dato';
  $('empty').style.display = bars.length ? 'none' : 'flex';
  const zoom = keepZoom || p.keepZoom ? chart.timeScale().getVisibleLogicalRange() : null;
  chart.priceScale('right').applyOptions({ mode: p.scale || 0 });
  chart.applyOptions({ timeScale: { timeVisible: p.interval === '1h' || p.interval === '4h' } });
  makeMain(p.type === 'line' ? 'line' : 'candle');
  main.setData(mainData());
  drawIndicators(p.indicators, p.scale || 0);
  drawLines(p.lines || []);
  // Markers (shared with the PWA through the Worker) and the view's deposits and withdrawals.
  const kfmt = (v) => (v >= 0 ? '+' : '−') + (Math.abs(v) >= 1000 ? (Math.abs(v) / 1000).toFixed(1).replace('.', ',') + 'k' : Math.round(Math.abs(v)));
  tradesByTime = new Map();
  for (const t of p.trades || []) { const g = tradesByTime.get(t.time) || []; g.push(t); tradesByTime.set(t.time, g); }
  const markers = (p.markers || []).map((m) => ({ time: m.time, position: 'aboveBar', color: '#E3B65E', shape: 'arrowDown', text: m.text || '' }))
    .concat((p.flows || []).map((f) => ({ time: f.time, position: 'belowBar', color: f.amount >= 0 ? theme.up : theme.down, shape: f.amount >= 0 ? 'arrowUp' : 'arrowDown', text: kfmt(f.amount) })))
    .concat([...tradesByTime.keys()].map((t) => ({ time: t, position: 'belowBar', color: TRADE_COLOR, shape: 'circle', text: '' })))
    .sort((a, b) => a.time - b.time);
  if (!markersApi) markersApi = LWC.createSeriesMarkers(main, markers); else markersApi.setMarkers(markers);
  for (const l of priceLines) main.removePriceLine(l);
  priceLines = (p.levels || []).map((l) => main.createPriceLine({ price: l.price, color: '#B39DDB', lineWidth: 1, lineStyle: LWC.LineStyle.Dashed, axisLabelVisible: true, title: l.text || '' }));
  if (zoom) chart.timeScale().setVisibleLogicalRange(zoom); else zoomTo(p.from);
  legend(null);
  clearRuler();
}

// ---------- drawing tools ----------
// "ruler" lives here only; "marker", "level" and "erase" taps go to the app, which saves the change
// through the Worker (shared with the PWA) and sends the chart back.
let tool = null, rulerA = null;
const bridge = () => window.AppBridge;
function setTool(t) { tool = t || null; clearRuler(); }
function clearRuler() {
  rulerA = null;
  const r = document.getElementById('ruler');
  if (r) r.remove();
}
function pointAt(param) {
  if (!param || !param.point || !main) return null;
  const logical = Math.round(chart.timeScale().coordinateToLogical(param.point.x));
  const i = Math.max(0, Math.min(bars.length - 1, logical));
  const price = main.coordinateToPrice(param.point.y);
  return { i, time: bars[i] && bars[i].time, price, x: param.point.x, y: param.point.y };
}
function hitTest(pt) {
  const p = payload || {};
  for (const m of p.markers || []) if (m.id != null && Math.abs((bars.findIndex((b) => b.time === m.time)) - pt.i) <= 1) return { kind: 'marker', id: m.id, text: m.text };
  for (const l of p.levels || []) { const y = main.priceToCoordinate(l.price); if (y != null && Math.abs(y - pt.y) <= 14) return { kind: 'level', id: l.id, text: l.text }; }
  return null;
}
function drawRuler(a, b) {
  clearRuler(); rulerA = null;
  const box = document.createElement('div');
  box.id = 'ruler';
  const left = Math.min(a.x, b.x), top = Math.min(a.y, b.y);
  Object.assign(box.style, { position: 'absolute', left: left + 'px', top: top + 'px', width: Math.abs(b.x - a.x) + 'px', height: Math.abs(b.y - a.y) + 'px',
    background: (b.price >= a.price ? theme.up : theme.down) + '22', border: '1px solid ' + (b.price >= a.price ? theme.up : theme.down), zIndex: 2, pointerEvents: 'none' });
  const lab = document.createElement('div');
  const d = b.price - a.price, pctv = a.price ? d / a.price : 0;
  lab.textContent = `${d >= 0 ? '+' : '−'}${usd(Math.abs(d))} (${pct(pctv)}) · ${Math.abs(b.i - a.i)} barre · ${fmtTime(bars[Math.min(a.i, b.i)].time)} → ${fmtTime(bars[Math.max(a.i, b.i)].time)}`;
  Object.assign(lab.style, { position: 'absolute', left: '0', top: '-20px', whiteSpace: 'nowrap', font: '11px Inter, system-ui, sans-serif', color: theme.fg, background: theme.legendBg, padding: '1px 5px', borderRadius: '4px' });
  box.appendChild(lab);
  document.body.appendChild(box);
}
function onClick(param) {
  if (!tool) return;
  const pt = pointAt(param);
  if (!pt || pt.time == null) return;
  if (tool === 'ruler') {
    if (!rulerA || document.getElementById('ruler')) { clearRuler(); rulerA = pt; }
    else drawRuler(rulerA, pt);
    return;
  }
  const msg = { type: 'tap', tool, time: pt.time, price: pt.price, hit: tool === 'erase' ? hitTest(pt) : null };
  if (bridge()) bridge().postMessage(JSON.stringify(msg));
}

function zoomTo(from) {
  if (!bars.length) return;
  let i = 0;
  if (from != null) { while (i < bars.length - 1 && bars[i].time < from) i++; }
  startClose = bars[Math.max(0, i - 1)].close;
  chart.timeScale().setVisibleLogicalRange({ from: i - 0.5, to: bars.length - 1 + 3 });
}

/** Live value: replaces or appends the last bar ({ time, close }). */
function updateLast(b) {
  if (typeof b === 'string') b = JSON.parse(b);
  if (!main || !bars.length || b == null || !isFinite(b.time) || !isFinite(b.close)) return;
  const last = bars[bars.length - 1];
  if (b.time < last.time) return;
  if (b.time === last.time) {
    last.close = b.close; last.high = Math.max(last.high, b.close); last.low = Math.min(last.low, b.close);
  } else {
    bars.push({ time: b.time, open: last.close, high: Math.max(last.close, b.close), low: Math.min(last.close, b.close), close: b.close });
  }
  const cur = bars[bars.length - 1];
  main.update(mainType === 'candle' ? cur : { time: cur.time, value: cur.close });
  legend(null);
}

function fmtTime(t) {
  const d = new Date(t * 1000);
  const day = d.toLocaleDateString('it-IT', { day: 'numeric', month: 'short', year: '2-digit', timeZone: 'UTC' });
  const intraday = payload && (payload.interval === '1h' || payload.interval === '4h');
  return intraday ? day + ' ' + d.toLocaleTimeString('it-IT', { hour: '2-digit', minute: '2-digit', timeZone: 'UTC' }) : day;
}

// Trades of the view by bar time (the PWA's "Operazioni"), listed in the legend of their bar.
const TRADE_COLOR = '#f0b429';
const TRADE_LABEL = { buy: 'acquisto', sell: 'vendita', reinvest: 'reinvestimento', out: 'trasferimento in uscita', sent: 'inviate dal wallet' };
let tradesByTime = new Map();
const fmtQty = (q) => Number(q).toLocaleString('it-IT', { maximumFractionDigits: Math.abs(q) < 1 ? 6 : 4 });

function legend(time) {
  if (!bars.length) { $('legend').textContent = ''; return; }
  const b = time == null ? bars[bars.length - 1] : bars.find((x) => x.time === time) || bars[bars.length - 1];
  const chg = startClose ? b.close / startClose - 1 : null;
  const el = $('legend');
  el.textContent = '';
  const add = (text, color, bold) => { const s = document.createElement('span'); s.textContent = text; if (color) s.style.color = color; if (bold) s.style.fontWeight = '600'; el.appendChild(s); };
  add(fmtTime(b.time) + '  ');
  if (mainType === 'candle') add(`A ${usd(b.open)} M ${usd(b.high)} m ${usd(b.low)} C `);
  add(usd(b.close), null, true);
  if (chg != null) add('  ' + pct(chg) + ' nel periodo', chg >= 0 ? theme.up : theme.down);
  const trades = time == null ? null : tradesByTime.get(b.time);
  if (trades && trades.length) {
    el.appendChild(document.createElement('br'));
    add('Operazioni: ', theme.text);
    trades.slice(0, 4).forEach((t, k) => {
      if (k) add(' · ');
      add(TRADE_LABEL[t.kind] || t.kind, TRADE_COLOR);
      add(` ${t.sym} ${fmtQty(t.qty)}` + (t.amount ? ` (${usd(t.amount)})` : ''));
    });
    if (trades.length > 4) add(` e altre ${trades.length - 4}`, theme.text);
  }
}

/** What the app shows under "Diagnostica del grafico": page and chart sizes, canvases, painted or not, errors. */
function diagnose() {
  const el = $('chart');
  const r = el.getBoundingClientRect();
  const canvases = [...el.querySelectorAll('canvas')];
  let painted = 0;
  for (const c of canvases) {
    if (!c.width || !c.height) continue;
    try {
      const d = c.getContext('2d').getImageData(0, 0, c.width, c.height).data;
      for (let i = 3; i < d.length; i += 4 * 97) if (d[i]) { painted++; break; }
    } catch (e) { /* tainted or lost */ }
  }
  const msg = {
    type: 'diag',
    ua: (navigator.userAgent.match(/Chrome\/[\d.]+/) || [''])[0],
    dpr: window.devicePixelRatio, view: `${window.innerWidth}x${window.innerHeight}`, box: `${Math.round(r.width)}x${Math.round(r.height)}`,
    ro: typeof ResizeObserver === 'function', bars: bars.length,
    canvases: canvases.map((c) => `${c.width}x${c.height}@${c.style.width || '?'}x${c.style.height || '?'}`).join(' '),
    painted, errors: errors.slice(-3),
  };
  if (window.AppBridge) window.AppBridge.postMessage(JSON.stringify(msg));
  if (bars.length && canvases.length && !painted) showError('il grafico non si è disegnato (' + msg.box + ', ' + canvases.length + ' canvas)');
  return msg;
}
window.diagnose = diagnose;

window.render = render;
window.updateLast = updateLast;
window.applyTheme = applyTheme;
window.setTool = setTool;
