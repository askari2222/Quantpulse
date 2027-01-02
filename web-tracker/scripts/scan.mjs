// QuantPulse 24/7 Cloud Paper-Tracker Scanner (100% Free Tier: Node 20 + GitHub Actions)
// Fetches live 1D/4H/1H/15m candles, evaluates S1-S4, updates open trades (50/50 TP1->TP2 runner),
// persists full history to docs/data/state.json, and optionally sends Telegram alerts.

import fs from 'node:fs';
import path from 'node:path';
import {
  computeSnapshot,
  computeAnchoredVwap,
  computeVolumeProfile,
  computeCvdProxy,
  computeRsiDivergence,
  computeObv,
  computeFibGoldenZone,
  detectCrtSweep,
  detectWickZone
} from './indicators.mjs';

// ===== CONFIGURATION (edit freely) =====
const INVERT_S2 = true; // Matches current Android app S2 Inv mode; set false to use raw S2 signals
const FEE_PCT_PER_SIDE = 0.10;
const SLIPPAGE_PCT_PER_SIDE = 0.05;
const RT_COST_PCT = 2 * (FEE_PCT_PER_SIDE + SLIPPAGE_PCT_PER_SIDE);
const MIN_RR = 1.5;
const MAX_HOLD_MS = 48 * 3600_000;
const COOLDOWN_MS = 4 * 3600_000;

const CRYPTO_PAIRS = [
  { symbol: 'BTCUSDT', name: 'Bitcoin', assetClass: 'CRYPTO' },
  { symbol: 'ETHUSDT', name: 'Ethereum', assetClass: 'CRYPTO' },
  { symbol: 'XRPUSDT', name: 'XRP', assetClass: 'CRYPTO' },
  { symbol: 'ADAUSDT', name: 'Cardano', assetClass: 'CRYPTO' },
  { symbol: 'LINKUSDT', name: 'Chainlink', assetClass: 'CRYPTO' },
  { symbol: 'SOLUSDT', name: 'Solana', assetClass: 'CRYPTO' },
  { symbol: 'LTCUSDT', name: 'Litecoin', assetClass: 'CRYPTO' },
  { symbol: 'XLMUSDT', name: 'Stellar', assetClass: 'CRYPTO' },
  { symbol: 'ZECUSDT', name: 'Zcash', assetClass: 'CRYPTO' }
];

const STOCK_PAIRS = [
  { symbol: 'AAPL', name: 'Apple Inc.', assetClass: 'US_STOCK' },
  { symbol: 'TSLA', name: 'Tesla Inc.', assetClass: 'US_STOCK' },
  { symbol: 'TSM', name: 'TSMC (ADR)', assetClass: 'US_STOCK' },
  { symbol: 'SPCX', name: 'SpaceX', assetClass: 'US_STOCK' },
  { symbol: 'MSTZ', name: 'T-Rex 2X Inv MSTR', assetClass: 'US_STOCK' },
  { symbol: 'CRCL', name: 'Circle Internet', assetClass: 'US_STOCK' },
  { symbol: 'CBRS', name: 'Cerebras Systems', assetClass: 'US_STOCK' },
  { symbol: 'AMAT', name: 'Applied Materials', assetClass: 'US_STOCK' },
  { symbol: 'SMCI', name: 'Super Micro Computer', assetClass: 'US_STOCK' },
  { symbol: 'BE', name: 'Bloom Energy', assetClass: 'US_STOCK' },
  { symbol: 'APLD', name: 'Applied Digital', assetClass: 'US_STOCK' },
  { symbol: 'ASML', name: 'ASML Holding', assetClass: 'US_STOCK' },
  { symbol: 'AMD', name: 'AMD', assetClass: 'US_STOCK' },
  { symbol: 'MRVL', name: 'Marvell Technology', assetClass: 'US_STOCK' },
  { symbol: 'AVGO', name: 'Broadcom Inc.', assetClass: 'US_STOCK' },
  { symbol: 'KLAC', name: 'KLA Corp.', assetClass: 'US_STOCK' },
  { symbol: 'LRCX', name: 'Lam Research', assetClass: 'US_STOCK' },
  { symbol: 'MSFT', name: 'Microsoft Corp.', assetClass: 'US_STOCK' },
  { symbol: 'NFLX', name: 'Netflix Inc.', assetClass: 'US_STOCK' },
  { symbol: 'NOW', name: 'ServiceNow Inc.', assetClass: 'US_STOCK' },
  { symbol: 'NVDA', name: 'NVIDIA Corp.', assetClass: 'US_STOCK' },
  { symbol: 'PLTR', name: 'Palantir Tech', assetClass: 'US_STOCK' },
  { symbol: 'POET', name: 'POET Technologies', assetClass: 'US_STOCK' },
  { symbol: 'QCOM', name: 'Qualcomm Inc.', assetClass: 'US_STOCK' },
  { symbol: 'ARM', name: 'Arm Holdings', assetClass: 'US_STOCK' },
  { symbol: 'RTX', name: 'RTX Corp.', assetClass: 'US_STOCK' },
  { symbol: 'INTC', name: 'Intel Corp.', assetClass: 'US_STOCK' },
  { symbol: 'ZM', name: 'Zoom Comm.', assetClass: 'US_STOCK' },
  { symbol: 'MU', name: 'Micron Technology', assetClass: 'US_STOCK' },
  { symbol: 'ANT', name: 'Anthropic, PBC', assetClass: 'US_STOCK' }
];

const SYSTEMS = [
  { code: 'S1_INST', label: 'S1 Inst', fullName: '4-Factor Institutional Confluence', tfs: '4H / 1D' },
  { code: 'S2_VWAP', label: INVERT_S2 ? 'S2 Inv' : 'S2 VWAP', fullName: INVERT_S2 ? 'VWAP + Orderflow (Inverted)' : 'VWAP + Volume Profile + Orderflow', tfs: '1H / 4H' },
  { code: 'S3_TREND', label: 'S3 Trend', fullName: 'Trend Pullback + Volatility Filter', tfs: '4H / 1D' },
  { code: 'S4_SCORE', label: 'S4 Score', fullName: 'Weighted Confluence Scoring Engine', tfs: '4H / 1D' }
];

const TF_MS = { '15m': 15 * 60_000, '1H': 3600_000, '4H': 4 * 3600_000, '1D': 86_400_000 };
const STATE_PATH = path.resolve(process.cwd(), 'docs/data/state.json');

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

async function fetchJson(url, timeoutMs = 10_000) {
  const ctrl = new AbortController();
  const id = setTimeout(() => ctrl.abort(), timeoutMs);
  try {
    const res = await fetch(url, {
      signal: ctrl.signal,
      headers: { 'User-Agent': 'Mozilla/5.0 (compatible; QuantPulseTracker/1.0)' }
    });
    if (!res.ok) return null;
    return await res.json();
  } catch {
    return null;
  } finally {
    clearTimeout(id);
  }
}

// ===== DATA FETCHING (with automatic free exchange fallbacks) =====
async function fetchCryptoCandles(symbol, tf, limit = 260) {
  const now = Date.now();
  const binanceMap = { '15m': '15m', '1H': '1h', '4H': '4h', '1D': '1d' };
  const okxMap = { '15m': '15m', '1H': '1H', '4H': '4H', '1D': '1D' };

  // 1. Binance global / Binance.US
  for (const base of ['https://api.binance.com', 'https://api.binance.us']) {
    const data = await fetchJson(`${base}/api/v3/klines?symbol=${symbol}&interval=${binanceMap[tf]}&limit=${limit}`);
    if (Array.isArray(data) && data.length >= 20) {
      return data.map((r) => ({
        timestampMs: Number(r[0]),
        open: Number(r[1]),
        high: Number(r[2]),
        low: Number(r[3]),
        close: Number(r[4]),
        volume: Number(r[5]),
        isClosed: now >= Number(r[6])
      })).filter((c) => c.open > 0 && c.close > 0);
    }
  }

  // 2. OKX fallback
  const okxPair = symbol.replace(/USDT$/, '-USDT');
  const okx = await fetchJson(`https://www.okx.com/api/v5/market/candles?instId=${okxPair}&bar=${okxMap[tf]}&limit=${Math.min(limit, 300)}`);
  if (Array.isArray(okx?.data) && okx.data.length >= 20) {
    return okx.data.map((r) => ({
      timestampMs: Number(r[0]),
      open: Number(r[1]),
      high: Number(r[2]),
      low: Number(r[3]),
      close: Number(r[4]),
      volume: Number(r[5]),
      isClosed: r[8] !== '0'
    })).sort((a, b) => a.timestampMs - b.timestampMs);
  }

  // 3. Gate.io fallback
  const gatePair = symbol.replace(/USDT$/, '_USDT');
  const gate = await fetchJson(`https://api.gateio.ws/api/v4/spot/candlesticks?currency_pair=${gatePair}&interval=${binanceMap[tf]}&limit=${Math.min(limit, 300)}`);
  if (Array.isArray(gate) && gate.length >= 20) {
    return gate.map((r) => ({
      timestampMs: Number(r[0]) * 1000,
      close: Number(r[2]),
      high: Number(r[3]),
      low: Number(r[4]),
      open: Number(r[5]),
      volume: Number(r[6] ?? r[1] ?? 0),
      isClosed: r[7] === 'true' || now >= Number(r[0]) * 1000 + TF_MS[tf]
    })).sort((a, b) => a.timestampMs - b.timestampMs);
  }
  return [];
}

async function fetchYahooCandles(symbol, interval, range, tf) {
  const now = Date.now();
  for (const host of ['query1.finance.yahoo.com', 'query2.finance.yahoo.com']) {
    const json = await fetchJson(`https://${host}/v8/finance/chart/${encodeURIComponent(symbol)}?interval=${interval}&range=${range}&includePrePost=false`);
    const res = json?.chart?.result?.[0];
    const ts = res?.timestamp;
    const q = res?.indicators?.quote?.[0];
    if (!Array.isArray(ts) || !q) continue;
    const out = [];
    for (let i = 0; i < ts.length; i++) {
      const o = q.open?.[i], h = q.high?.[i], l = q.low?.[i], c = q.close?.[i];
      if (!o || !h || !l || !c || o <= 0 || c <= 0) continue;
      const tMs = ts[i] * 1000;
      const isLast = i === ts.length - 1;
      out.push({
        timestampMs: tMs,
        open: o,
        high: Math.max(h, o, c),
        low: Math.min(l, o, c),
        close: c,
        volume: Math.max(0, q.volume?.[i] ?? 0),
        isClosed: !isLast || now >= tMs + TF_MS[tf]
      });
    }
    if (out.length) return { candles: out.sort((a, b) => a.timestampMs - b.timestampMs), meta: res.meta };
  }
  return { candles: [], meta: null };
}

function aggregate1hTo4h(bars1h) {
  const groups = new Map();
  for (const b of bars1h) {
    const d = new Date(b.timestampMs);
    const key = `${d.getUTCFullYear()}-${d.getUTCMonth()}-${d.getUTCDate()}`;
    if (!groups.has(key)) groups.set(key, []);
    groups.get(key).push(b);
  }
  const out = [];
  const entries = [...groups.values()];
  entries.forEach((dayBars, dayIdx) => {
    for (let i = 0; i < dayBars.length; i += 4) {
      const chunk = dayBars.slice(i, i + 4);
      const isLastChunk = dayIdx === entries.length - 1 && i + 4 >= dayBars.length;
      out.push({
        timestampMs: chunk[0].timestampMs,
        open: chunk[0].open,
        high: Math.max(...chunk.map((x) => x.high)),
        low: Math.min(...chunk.map((x) => x.low)),
        close: chunk[chunk.length - 1].close,
        volume: chunk.reduce((s, x) => s + x.volume, 0),
        isClosed: !isLastChunk || chunk[chunk.length - 1].isClosed
      });
    }
  });
  return out;
}

// ===== SIGNAL LEVEL BUILDER =====
function buildLevels(isLong, entry, rawStop, atrVal, suggestedTp1 = null, suggestedTp2 = null) {
  const minRisk = Math.max(atrVal * 0.75, entry * 0.008);
  const maxRisk = Math.max(minRisk, Math.min(atrVal * 2.8, entry * 0.06));
  const risk = Math.max(minRisk, Math.min(maxRisk, Math.abs(entry - rawStop)));
  const sl = isLong ? entry - risk : entry + risk;
  const tp1 = isLong
    ? (suggestedTp1 && suggestedTp1 >= entry + risk * 1.5 && suggestedTp1 <= entry + risk * 2.6 ? suggestedTp1 : entry + risk * 1.55)
    : (suggestedTp1 && suggestedTp1 <= entry - risk * 1.5 && suggestedTp1 >= entry - risk * 2.6 ? suggestedTp1 : entry - risk * 1.55);
  const tp2 = isLong
    ? (suggestedTp2 && suggestedTp2 > tp1 * 1.003 && suggestedTp2 <= entry + risk * 3.5 ? suggestedTp2 : entry + risk * 2.5)
    : (suggestedTp2 && suggestedTp2 < tp1 * 0.997 && suggestedTp2 >= entry - risk * 3.5 ? suggestedTp2 : entry - risk * 2.5);
  return { sl, tp1, tp2, rr: risk > 1e-9 ? Math.abs(tp1 - entry) / risk : 0 };
}

function hasSmcTrigger(isBull, snaps) {
  for (const s of snaps) {
    if (!s) continue;
    const cutoff = s.closedCandles[s.closedCandles.length - 1].timestampMs - s.intervalMs * 8;
    const evOk = s.structure.events.some((e) => e.timestampMs >= cutoff && (isBull
      ? e.type === 'BULLISH_CHOCH' || e.type === 'BULLISH_BOS' || e.type === 'BULLISH_SWEEP'
      : e.type === 'BEARISH_CHOCH' || e.type === 'BEARISH_BOS' || e.type === 'BEARISH_SWEEP'));
    if (evOk) return true;
    const b = s.closedCandles;
    for (let i = b.length - 1; i >= Math.max(2, b.length - 8); i--) {
      if (isBull && b[i].low - b[i - 2].high > b[i - 1].close * 0.0008 && b[i - 1].close > b[i - 1].open) return true;
      if (!isBull && b[i - 2].low - b[i].high > b[i - 1].close * 0.0008 && b[i - 1].close < b[i - 1].open) return true;
    }
  }
  return false;
}

// ===== 4 CONCURRENT SYSTEMS (S1..S4) =====
function evaluateFourSystems(price, s1d, s4h, s1h, s15m) {
  const htf = s4h && s4h.closedCandles.length >= 20 ? s4h : s1h && s1h.closedCandles.length >= 20 ? s1h : null;
  const mid = s1h && s1h.closedCandles.length >= 20 ? s1h : htf;
  if (!htf || !mid || price <= 0) {
    return SYSTEMS.map((s) => ({ systemCode: s.code, bias: 'WAIT', scorePct: 0, entryPrice: price, stopLossPrice: price, target1Price: price, target2Price: price, rr: 0 }));
  }
  const macro = s1d && s1d.closedCandles.length >= 100 ? s1d : htf;
  const midAtr = Math.max(price * 0.004, Math.min(price * 0.045, mid.currentAtr));
  const htfAtr = Math.max(price * 0.004, Math.min(price * 0.05, htf.currentAtr));

  // S1: 4-Factor Institutional Confluence
  const crt = detectCrtSweep(htf, price);
  const wick = detectWickZone(mid, price);
  const emaBull1 = price >= macro.currentEma200 * 0.996;
  const emaBear1 = price <= macro.currentEma200 * 1.004;
  const smcBull = hasSmcTrigger(true, [s15m, mid, htf]) || crt.bullConfirm;
  const smcBear = hasSmcTrigger(false, [s15m, mid, htf]) || crt.bearConfirm;
  const b1 = (emaBull1 ? 25 : 0) + (wick.bullZone ? 25 : 0) + (crt.bullSweep ? 25 : 0) + (smcBull ? 25 : 0);
  const s1s = (emaBear1 ? 25 : 0) + (wick.bearZone ? 25 : 0) + (crt.bearSweep ? 25 : 0) + (smcBear ? 25 : 0);
  const lean1 = b1 >= s1s;
  const lv1 = buildLevels(lean1, price, lean1 ? (wick.sl ?? crt.invalidation ?? price - midAtr * 1.55) : (wick.sl ?? crt.invalidation ?? price + midAtr * 1.55), midAtr, crt.tp1, crt.tp2);
  const pass1 = lean1 ? [emaBull1, wick.bullZone, crt.bullSweep, smcBull].filter(Boolean).length : [emaBear1, wick.bearZone, crt.bearSweep, smcBear].filter(Boolean).length;
  const bias1 = lv1.rr >= MIN_RR && pass1 >= 3 && (lean1 ? (crt.bullSweep || wick.bullSignal) && smcBull : (crt.bearSweep || wick.bearSignal) && smcBear)
    ? (lean1 ? 'LONG_BIAS' : 'SHORT_BIAS') : 'WAIT';

  // S2: VWAP + Volume Profile + CVD Proxy + RSI Divergence (supports INVERT_S2)
  const vwap = computeAnchoredVwap(mid.closedCandles, 60);
  const vp = computeVolumeProfile(mid.closedCandles, 96, 24, price, midAtr);
  const cvd = computeCvdProxy(mid.closedCandles, 12);
  const rdiv = computeRsiDivergence(mid.closedCandles, mid.rsi14, 42);
  const nearVwap = Math.abs(price - vwap.value) <= midAtr * 1.15;
  const vb = price >= vwap.value * 0.996 && (nearVwap || vwap.priceAboveVwap);
  const vs = price <= vwap.value * 1.004 && (nearVwap || !vwap.priceAboveVwap);
  const vpb = (price >= vp.pocPrice * 0.996 && vp.nearHvn) || price <= vp.valueAreaLow + midAtr * 0.75 || (vp.nearLvn && price >= vp.pocPrice);
  const vps = (price <= vp.pocPrice * 1.004 && vp.nearHvn) || price >= vp.valueAreaHigh - midAtr * 0.75 || (vp.nearLvn && price <= vp.pocPrice);
  const cb = cvd.bullishAbsorption || (cvd.slopeBullish && price >= vwap.value * 0.995);
  const cs = cvd.bearishAbsorption || (!cvd.slopeBullish && price <= vwap.value * 1.005);
  const rb = rdiv.bullishDivergence || mid.currentRsi <= 46;
  const rs = rdiv.bearishDivergence || mid.currentRsi >= 54;
  const b2 = (vb ? 25 : 0) + (vpb ? 25 : 0) + (cb ? 25 : 0) + (rb ? 25 : 0);
  const s2s = (vs ? 25 : 0) + (vps ? 25 : 0) + (cs ? 25 : 0) + (rs ? 25 : 0);
  const lean2 = b2 >= s2s;
  const rawLv2 = buildLevels(lean2, price, lean2 ? Math.min(vp.valueAreaLow, vwap.value) - midAtr * 0.55 : Math.max(vp.valueAreaHigh, vwap.value) + midAtr * 0.55, midAtr, lean2 && vp.valueAreaHigh > price ? vp.valueAreaHigh : !lean2 && vp.valueAreaLow < price ? vp.valueAreaLow : null);
  const pass2 = lean2 ? [vb, vpb, cb, rb].filter(Boolean).length : [vs, vps, cs, rs].filter(Boolean).length;
  const htfOk = lean2 ? htf.trendStrengthScore > -55 : htf.trendStrengthScore < 55;
  const ofEdge = lean2 ? (cvd.bullishAbsorption || rdiv.bullishDivergence || (cvd.slopeBullish && price >= vwap.value)) : (cvd.bearishAbsorption || rdiv.bearishDivergence || (!cvd.slopeBullish && price <= vwap.value));
  const rawBias2 = rawLv2.rr >= MIN_RR && htfOk && pass2 >= 3 && ofEdge && (lean2 ? vb : vs)
    ? (lean2 ? 'LONG_BIAS' : 'SHORT_BIAS') : 'WAIT';
  const bias2 = !INVERT_S2 ? rawBias2 : rawBias2 === 'LONG_BIAS' ? 'SHORT_BIAS' : rawBias2 === 'SHORT_BIAS' ? 'LONG_BIAS' : 'WAIT';
  const execLong2 = INVERT_S2 ? !lean2 : lean2;
  const rDist2 = Math.abs(price - rawLv2.sl);
  const lv2 = INVERT_S2 ? buildLevels(execLong2, price, execLong2 ? price - rDist2 : price + rDist2, midAtr, execLong2 && vp.valueAreaHigh > price ? vp.valueAreaHigh : !execLong2 && vp.valueAreaLow < price ? vp.valueAreaLow : null) : rawLv2;

  // S3: Trend Pullback + Volatility Filter
  const biasBull3 = macro.currentEma50 > macro.currentEma200 && price >= macro.currentEma200 * 0.992;
  const biasBear3 = macro.currentEma50 < macro.currentEma200 && price <= macro.currentEma200 * 1.008;
  const adxStrong = htf.currentAdx >= 25;
  const fib = computeFibGoldenZone(htf.closedCandles, 55, price, htfAtr);
  const obv = computeObv(mid.closedCandles, 14);
  const b3 = (biasBull3 ? 30 : 0) + (adxStrong ? 20 : htf.currentAdx >= 20 ? 10 : 0) + (fib.inBullGoldenZone ? 25 : 0) + (obv.bullishTrend ? 25 : 0);
  const s3s = (biasBear3 ? 30 : 0) + (adxStrong ? 20 : htf.currentAdx >= 20 ? 10 : 0) + (fib.inBearGoldenZone ? 25 : 0) + (obv.bearishTrend ? 25 : 0);
  const lean3 = b3 >= s3s;
  const lv3 = buildLevels(lean3, price, lean3 ? fib.bullZoneLow - htfAtr * 0.65 : fib.bearZoneHigh + htfAtr * 0.65, htfAtr, lean3 && fib.swingHigh > price ? fib.swingHigh : !lean3 && fib.swingLow < price ? fib.swingLow : null);
  const bias3 = lv3.rr >= MIN_RR && adxStrong && (lean3 ? biasBull3 && fib.inBullGoldenZone && obv.bullishTrend : biasBear3 && fib.inBearGoldenZone && obv.bearishTrend)
    ? (lean3 ? 'LONG_BIAS' : 'SHORT_BIAS') : 'WAIT';

  // S4: Weighted Confluence Scoring Engine (CP-SCI proxy)
  const vp4 = computeVolumeProfile(htf.closedCandles, 96, 24, price, htfAtr);
  let bp = 0, sp = 0;
  if (macro.currentEma20 > macro.currentEma50) bp += 13; else sp += 13;
  if (macro.currentEma50 > macro.currentEma200) bp += 12; else sp += 12;
  if (htf.structure.bias === 'BULLISH') bp += 15; else if (htf.structure.bias === 'BEARISH') sp += 15;
  if (mid.structure.bias === 'BULLISH') bp += 10; else if (mid.structure.bias === 'BEARISH') sp += 10;
  if (htf.currentMacdHist > 0) bp += 13; else sp += 13;
  if (htf.currentRsi >= 50 && htf.currentRsi <= 70) bp += 12; else if (htf.currentRsi >= 30 && htf.currentRsi < 50) sp += 12;
  const stBull = (s15m?.currentSupertrendDir ?? mid.currentSupertrendDir) > 0;
  if (stBull) bp += 12; else sp += 12;
  if (mid.currentRvol >= 1.1) {
    const lastMid = mid.closedCandles[mid.closedCandles.length - 1];
    if (lastMid.close >= lastMid.open) bp += 8; else sp += 8;
  }
  if (htf.currentAdx >= 22) {
    if (htf.currentPlusDi > htf.currentMinusDi) bp += 5; else sp += 5;
  }
  const lean4 = bp >= sp;
  const score4 = Math.min(100, Math.max(bp, sp));
  const ema200Ok = lean4 ? price >= macro.currentEma200 : price <= macro.currentEma200;
  const vpOk = lean4 ? price >= vp4.pocPrice * 0.996 || vp4.nearHvn : price <= vp4.pocPrice * 1.004 || vp4.nearHvn;
  const slDist4 = Math.max(price * 0.008, Math.min(price * 0.06, htfAtr * 1.8));
  const lv4 = buildLevels(lean4, price, lean4 ? price - slDist4 : price + slDist4, htfAtr);
  const atrHealthy = htf.currentAtrPct >= 0.35 && htf.currentAtrPct <= 6.5;
  const bias4 = lv4.rr >= MIN_RR && atrHealthy && score4 >= 72 && ema200Ok && vpOk ? (lean4 ? 'LONG_BIAS' : 'SHORT_BIAS') : 'WAIT';

  return [
    { systemCode: 'S1_INST', bias: bias1, scorePct: Math.max(b1, s1s), entryPrice: price, stopLossPrice: lv1.sl, target1Price: lv1.tp1, target2Price: lv1.tp2, rr: lv1.rr },
    { systemCode: 'S2_VWAP', bias: bias2, scorePct: Math.max(b2, s2s), entryPrice: price, stopLossPrice: lv2.sl, target1Price: lv2.tp1, target2Price: lv2.tp2, rr: lv2.rr },
    { systemCode: 'S3_TREND', bias: bias3, scorePct: Math.max(b3, s3s), entryPrice: price, stopLossPrice: lv3.sl, target1Price: lv3.tp1, target2Price: lv3.tp2, rr: lv3.rr },
    { systemCode: 'S4_SCORE', bias: bias4, scorePct: score4, entryPrice: price, stopLossPrice: lv4.sl, target1Price: lv4.tp1, target2Price: lv4.tp2, rr: lv4.rr }
  ];
}

// ===== 50/40/10 TP1->TP2->RUNNER TRACKER WITH TRAILING STOP-LOSS =====
function netReturnPct(isLong, entry, exit) {
  const gross = isLong ? ((exit - entry) / entry) * 100 : ((entry - exit) / entry) * 100;
  return gross - RT_COST_PCT;
}

function blendedReturn(isLong, entry, tp1, tp2, exitOrPrice, tp1Hit, tp2Hit) {
  if (tp2Hit) {
    return 0.5 * netReturnPct(isLong, entry, tp1)
      + 0.4 * netReturnPct(isLong, entry, tp2)
      + 0.1 * netReturnPct(isLong, entry, exitOrPrice);
  }
  if (tp1Hit) {
    return 0.5 * netReturnPct(isLong, entry, tp1)
      + 0.5 * netReturnPct(isLong, entry, exitOrPrice);
  }
  return netReturnPct(isLong, entry, exitOrPrice);
}

function protectedSl(isLong, entry, sl, tp1, tp2, best) {
  const tp1Dist = Math.abs(tp1 - entry);
  if (tp1Dist <= 1e-9) return sl;
  const fav = Math.max(0, isLong ? best - entry : entry - best);
  const prog = fav / tp1Dist;
  const feeBuf = RT_COST_PCT / 100 + 0.001;
  const extraRaw = Math.abs(tp2 - tp1);
  const extra = extraRaw > 1e-9 ? extraRaw : tp1Dist * 0.6;

  // Past TP2: keep 10% runner alive with locked profit floor & trailing stop (no TP2 ceiling)
  if (fav >= tp1Dist + extraRaw - 1e-9 && extraRaw > 1e-9) {
    const floor = isLong ? tp1 + 0.5 * extra : tp1 - 0.5 * extra;
    const trail = isLong ? best - 0.65 * extra : best + 0.65 * extra;
    const cand = isLong ? Math.max(floor, trail) : Math.min(floor, trail);
    return isLong ? Math.max(sl, cand) : Math.min(sl, cand);
  }

  let cand = null;
  if (extraRaw > 1e-9 && fav >= tp1Dist + 0.5 * extraRaw) cand = tp1;
  else if (prog >= 0.78) cand = isLong ? entry + 0.45 * tp1Dist : entry - 0.45 * tp1Dist;
  else if (prog >= 0.55) cand = isLong ? entry * (1 + feeBuf) : entry * (1 - feeBuf);
  if (cand == null) return sl;
  const cap = extraRaw > 1e-9 && prog >= 1 ? (isLong ? tp2 * 0.998 : tp2 * 1.002) : (isLong ? tp1 * 0.998 : tp1 * 1.002);
  return isLong ? Math.min(cap, Math.max(sl, cand)) : Math.max(cap, Math.min(sl, cand));
}

function stopStatus(net) {
  return net > 0.12 ? 'HIT_TRAIL_PROFIT' : net >= -0.15 ? 'BREAKEVEN' : 'HIT_SL';
}

function updateOpenTrade(t, bars, livePrice, now) {
  if (t.status !== 'OPEN') return t;
  const isLong = t.direction === 'LONG_BIAS';
  let best = t.bestPriceSeen;
  let worst = t.worstPriceSeen;
  let tp1Hit = isLong ? best >= t.target1Price - 1e-9 : best <= t.target1Price + 1e-9;
  let tp2Hit = isLong ? best >= t.target2Price - 1e-9 : best <= t.target2Price + 1e-9;
  let sl = protectedSl(isLong, t.entryPrice, t.stopLossPrice, t.target1Price, t.target2Price, best);

  for (const b of bars) {
    if (b.timestampMs < t.openedAtMs) continue;
    const hitSl = isLong ? b.low <= sl : b.high >= sl;
    if (hitSl) {
      worst = isLong ? Math.min(worst, b.low) : Math.max(worst, b.high);
      const net = blendedReturn(isLong, t.entryPrice, t.target1Price, t.target2Price, sl, tp1Hit, tp2Hit);
      const status = tp2Hit ? 'HIT_TP2' : tp1Hit ? 'HIT_TP1' : stopStatus(net);
      return { ...t, status, stopLossPrice: sl, closedAtMs: Math.max(t.openedAtMs, b.timestampMs), exitPrice: sl, bestPriceSeen: best, worstPriceSeen: worst, unrealizedPnlPct: 0, realizedPnlPct: net, lastCheckedAtMs: now };
    }
    best = isLong ? Math.max(best, b.high) : Math.min(best, b.low);
    worst = isLong ? Math.min(worst, b.low) : Math.max(worst, b.high);
    if (isLong ? b.high >= t.target1Price - 1e-9 : b.low <= t.target1Price + 1e-9) tp1Hit = true;
    if (isLong ? b.high >= t.target2Price - 1e-9 : b.low <= t.target2Price + 1e-9) {
      tp1Hit = true;
      tp2Hit = true;
    }
    sl = protectedSl(isLong, t.entryPrice, sl, t.target1Price, t.target2Price, best);
  }

  if (livePrice > 0) {
    worst = isLong ? Math.min(worst, livePrice) : Math.max(worst, livePrice);
    if (isLong ? livePrice <= sl : livePrice >= sl) {
      const net = blendedReturn(isLong, t.entryPrice, t.target1Price, t.target2Price, sl, tp1Hit, tp2Hit);
      const status = tp2Hit ? 'HIT_TP2' : tp1Hit ? 'HIT_TP1' : stopStatus(net);
      return { ...t, status, stopLossPrice: sl, closedAtMs: now, exitPrice: sl, bestPriceSeen: best, worstPriceSeen: worst, unrealizedPnlPct: 0, realizedPnlPct: net, lastCheckedAtMs: now };
    }
    best = isLong ? Math.max(best, livePrice) : Math.min(best, livePrice);
    if (isLong ? livePrice >= t.target1Price - 1e-9 : livePrice <= t.target1Price + 1e-9) tp1Hit = true;
    if (isLong ? livePrice >= t.target2Price - 1e-9 : livePrice <= t.target2Price + 1e-9) {
      tp1Hit = true;
      tp2Hit = true;
    }
    sl = protectedSl(isLong, t.entryPrice, sl, t.target1Price, t.target2Price, best);
  }

  if (now - t.openedAtMs >= MAX_HOLD_MS && livePrice > 0) {
    const net = blendedReturn(isLong, t.entryPrice, t.target1Price, t.target2Price, livePrice, tp1Hit, tp2Hit);
    return { ...t, status: tp2Hit ? 'HIT_TP2' : 'EXPIRED', stopLossPrice: sl, closedAtMs: now, exitPrice: livePrice, bestPriceSeen: best, worstPriceSeen: worst, unrealizedPnlPct: 0, realizedPnlPct: net, lastCheckedAtMs: now };
  }

  const unreal = livePrice > 0 ? blendedReturn(isLong, t.entryPrice, t.target1Price, t.target2Price, livePrice, tp1Hit, tp2Hit) : t.unrealizedPnlPct;
  return { ...t, stopLossPrice: sl, bestPriceSeen: best, worstPriceSeen: worst, unrealizedPnlPct: unreal, lastCheckedAtMs: now };
}

function stitchBars(openedAtMs, c15m, c1h, c4h) {
  const r15 = c15m.filter((c) => c.timestampMs >= openedAtMs);
  const e15 = r15.length ? r15[0].timestampMs : Infinity;
  const r1h = c1h.filter((c) => c.timestampMs >= openedAtMs && c.timestampMs < e15);
  const e1h = r1h.length ? r1h[0].timestampMs : e15;
  const r4h = c4h.filter((c) => c.timestampMs >= openedAtMs && c.timestampMs < e1h);
  return [...r4h, ...r1h, ...r15].sort((a, b) => a.timestampMs - b.timestampMs);
}

async function sendTelegram(msg) {
  const token = process.env.TELEGRAM_BOT_TOKEN;
  const chatId = process.env.TELEGRAM_CHAT_ID;
  if (!token || !chatId) return;
  try {
    await fetch(`https://api.telegram.org/bot${token}/sendMessage`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ chat_id: chatId, text: msg, disable_web_page_preview: true })
    });
  } catch {}
}

// ===== MAIN =====
async function main() {
  const now = Date.now();
  let state = { updatedAtMs: now, invertS2: INVERT_S2, systems: SYSTEMS, nextTradeId: 1, assets: [], trades: [] };
  if (fs.existsSync(STATE_PATH)) {
    try {
      const prev = JSON.parse(fs.readFileSync(STATE_PATH, 'utf8'));
      if (Array.isArray(prev.trades)) state = { ...state, ...prev, systems: SYSTEMS, invertS2: INVERT_S2 };
    } catch {}
  }

  const trades = state.trades;
  const assetsOut = [];
  const alerts = [];

  const allPairs = [...CRYPTO_PAIRS, ...STOCK_PAIRS];
  for (const pair of allPairs) {
    let c1d = [], c4h = [], c1h = [], c15m = [], price = 0;
    if (pair.assetClass === 'CRYPTO') {
      [c1d, c4h, c1h, c15m] = await Promise.all([
        fetchCryptoCandles(pair.symbol, '1D', 260),
        fetchCryptoCandles(pair.symbol, '4H', 260),
        fetchCryptoCandles(pair.symbol, '1H', 260),
        fetchCryptoCandles(pair.symbol, '15m', 260)
      ]);
      price = c15m.at(-1)?.close ?? c1h.at(-1)?.close ?? c4h.at(-1)?.close ?? 0;
      await sleep(80);
    } else {
      const [r15, r1h, r1d] = await Promise.all([
        fetchYahooCandles(pair.symbol, '15m', '1mo', '15m'),
        fetchYahooCandles(pair.symbol, '1h', '1y', '1H'),
        fetchYahooCandles(pair.symbol, '1d', '2y', '1D')
      ]);
      c15m = r15.candles;
      c1h = r1h.candles;
      c1d = r1d.candles;
      c4h = aggregate1hTo4h(c1h);
      price = r15.meta?.regularMarketPrice || r1h.meta?.regularMarketPrice || c15m.at(-1)?.close || c1h.at(-1)?.close || c1d.at(-1)?.close || 0;
      await sleep(100);
    }

    const s1d = computeSnapshot('1D', TF_MS['1D'], c1d);
    const s4h = computeSnapshot('4H', TF_MS['4H'], c4h);
    const s1h = computeSnapshot('1H', TF_MS['1H'], c1h);
    const s15m = computeSnapshot('15m', TF_MS['15m'], c15m);
    const evals = evaluateFourSystems(price, s1d, s4h, s1h, s15m);

    // Update open trades for this asset
    const justClosed = new Set();
    for (let i = 0; i < trades.length; i++) {
      const t = trades[i];
      if (t.symbol !== pair.symbol || t.status !== 'OPEN' || price <= 0) continue;
      const bars = stitchBars(t.openedAtMs, c15m, c1h, c4h);
      const upd = updateOpenTrade(t, bars, price, now);
      trades[i] = upd;
      if (upd.status !== 'OPEN') {
        justClosed.add(upd.systemCode);
        alerts.push(`CLOSED ${upd.systemCode} ${upd.symbol} (${upd.status}): ${upd.realizedPnlPct >= 0 ? '+' : ''}${upd.realizedPnlPct.toFixed(2)}%`);
      }
    }

    // Open new trades independently per (symbol, systemCode)
    if (price > 0) {
      for (const ev of evals) {
        if (ev.bias === 'WAIT' || justClosed.has(ev.systemCode)) continue;
        const blocked = trades.some((t) =>
          t.symbol === pair.symbol &&
          t.systemCode === ev.systemCode &&
          (t.status === 'OPEN' || (t.direction === ev.bias && now - (t.closedAtMs ?? t.openedAtMs) < COOLDOWN_MS))
        );
        if (!blocked) {
          const nt = {
            id: state.nextTradeId++,
            symbol: pair.symbol,
            assetClass: pair.assetClass,
            systemCode: ev.systemCode,
            direction: ev.bias,
            status: 'OPEN',
            entryPrice: ev.entryPrice,
            stopLossPrice: ev.stopLossPrice,
            target1Price: ev.target1Price,
            target2Price: ev.target2Price,
            bestPriceSeen: ev.entryPrice,
            worstPriceSeen: ev.entryPrice,
            unrealizedPnlPct: -RT_COST_PCT,
            realizedPnlPct: null,
            openedAtMs: now,
            lastCheckedAtMs: now,
            closedAtMs: null,
            exitPrice: null
          };
          trades.push(nt);
          alerts.push(`NEW ${ev.systemCode} ${pair.symbol} ${ev.bias === 'LONG_BIAS' ? 'LONG' : 'SHORT'} @ ${ev.entryPrice.toFixed(ev.entryPrice >= 1 ? 2 : 4)}`);
        }
      }
    }

    assetsOut.push({
      symbol: pair.symbol,
      name: pair.name,
      assetClass: pair.assetClass,
      price,
      trend1d: s1d?.trendDirection ?? 'NEUTRAL',
      trend4h: s4h?.trendDirection ?? 'NEUTRAL',
      trend1h: s1h?.trendDirection ?? 'NEUTRAL',
      systems: evals.map((e) => ({ code: e.systemCode, bias: e.bias, scorePct: e.scorePct }))
    });
  }

  state.updatedAtMs = now;
  state.assets = assetsOut;
  state.trades = trades;

  fs.mkdirSync(path.dirname(STATE_PATH), { recursive: true });
  fs.writeFileSync(STATE_PATH, JSON.stringify(state, null, 2));

  console.log(`Scan complete: ${assetsOut.length} assets, ${trades.length} total trades (${trades.filter((t) => t.status === 'OPEN').length} open), ${alerts.length} alert(s).`);
  if (alerts.length) {
    await sendTelegram(`QuantPulse Scan (${new Date(now).toISOString().slice(0, 16)} UTC)\n` + alerts.slice(0, 15).join('\n'));
  }
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
