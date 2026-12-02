// Chart page of the Android app's Tracker. The app computes the portfolio's bars (chart time,
// already shifted to the phone's wall clock) and calls render(json); live prices arrive through
// updateLast(json). Indicator math is the same as tracker.js (SMA, EMA seeded with SMA, Bollinger
// with population SD, Wilder's RSI, MACD), so values match the PWA.
'use strict';
window.addEventListener('error', (e) => console.error(String(e.message || e)));
const LWC = window.LightweightCharts;
const $ = (id) => document.getElementById(id);
let theme = { bg: '#0F1115', text: '#9BA2AE', grid: '#1E222A', border: '#2A2F38', up: '#5CC197', down: '#EE8A78', accent: '#8FB0EA', fg: '#E8EAEE', legendBg: 'rgba(15,17,21,.72)' };
let chart = null, main = null, mainType = null, markersApi = null, priceLines = [], indSeries = [];
let bars = [], payload = null, startClose = null;

const usd = (v) => (v < 0 ? '−$' : '$') + Math.abs(v).toLocaleString('it-IT', { maximumFractionDigits: Math.abs(v) < 100 ? 2 : 0 });
const pct = (v) => (v >= 0 ? '+' : '−') + Math.abs(v * 100).toFixed(2).replace('.', ',') + '%';
const usdFormat = { type: 'custom', minMove: 0.01, formatter: usd };
const oscFormat = { type: 'custom', minMove: 0.01, formatter: (v) => (Math.abs(v) >= 100 ? v.toFixed(0) : v.toFixed(2)) };

function ensureChart() {
  if (chart) return;
  chart = LWC.createChart($('chart'), {
    autoSize: true,
    layout: { background: { type: 'solid', color: theme.bg }, textColor: theme.text, fontSize: 11, fontFamily: 'Inter, system-ui, sans-serif', attributionLogo: true },
    grid: { vertLines: { color: theme.grid }, horzLines: { color: theme.grid } },
    rightPriceScale: { borderColor: theme.border, scaleMargins: { top: 0.14, bottom: 0.08 } },
    timeScale: { borderColor: theme.border, timeVisible: true, secondsVisible: false, rightOffset: 3 },
    crosshair: { mode: LWC.CrosshairMode.Normal },
    // Vertical swipes scroll the screen (the app passes them on); horizontal ones pan the chart.
    handleScroll: { vertTouchDrag: false },
    localization: { locale: 'it-IT' },
  });
  chart.subscribeCrosshairMove((param) => legend(param && param.time != null ? param.time : null));
}

function applyTheme(t) {
  theme = Object.assign(theme, t || {});
  document.body.style.background = theme.bg;
  $('legend').style.background = theme.legendBg;
  $('legend').style.color = theme.fg;
  $('empty').style.color = theme.text;
  if (!chart) return;
  chart.applyOptions({
    layout: { background: { type: 'solid', color: theme.bg }, textColor: theme.text },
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

function drawIndicators(list) {
  clearIndicators();
  const closes = bars.map((b) => b.close);
  const over = { priceLineVisible: false, lastValueVisible: false, crosshairMarkerVisible: false, autoscaleInfoProvider: () => null, priceFormat: usdFormat };
  let pane = 0;
  for (const x of list || []) {
    if (!x || !x.type) continue;
    const color = /^#[0-9a-f]{6}$/i.test(x.color) ? x.color : theme.accent;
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

/** Draws a payload: { type, bars: [[t,o,h,l,c]], from, indicators, markers, levels }. */
function render(p, keepZoom) {
  if (typeof p === 'string') p = JSON.parse(p);
  payload = p;
  ensureChart();
  bars = (p.bars || []).map((b) => ({ time: b[0], open: b[1], high: b[2], low: b[3], close: b[4] }));
  $('empty').style.display = bars.length ? 'none' : 'flex';
  const zoom = keepZoom ? chart.timeScale().getVisibleLogicalRange() : null;
  chart.applyOptions({ timeScale: { timeVisible: p.interval === '1h' || p.interval === '4h' } });
  makeMain(p.type === 'line' ? 'line' : 'candle');
  main.setData(mainData());
  drawIndicators(p.indicators);
  // Markers and levels drawn in the PWA (shared through the Worker), read-only here.
  const markers = (p.markers || []).map((m) => ({ time: m.time, position: 'aboveBar', color: '#E3B65E', shape: 'arrowDown', text: m.text || '' }));
  if (!markersApi) markersApi = LWC.createSeriesMarkers(main, markers); else markersApi.setMarkers(markers);
  for (const l of priceLines) main.removePriceLine(l);
  priceLines = (p.levels || []).map((l) => main.createPriceLine({ price: l.price, color: '#B39DDB', lineWidth: 1, lineStyle: LWC.LineStyle.Dashed, axisLabelVisible: true, title: l.text || '' }));
  if (zoom) chart.timeScale().setVisibleLogicalRange(zoom); else zoomTo(p.from);
  legend(null);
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
  if (!main || !bars.length || b == null) return;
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
}

window.render = render;
window.updateLast = updateLast;
window.applyTheme = applyTheme;
