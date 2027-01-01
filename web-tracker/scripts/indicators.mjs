// Strictly causal technical indicator library (zero lookahead bias)
// Matches QuantPulse Android Kotlin engines using closed candles only.

export function ema(values, period) {
  if (!values.length) return [];
  const k = 2 / (period + 1);
  const out = new Array(values.length);
  let prev = values[0];
  out[0] = prev;
  for (let i = 1; i < values.length; i++) {
    prev = values[i] * k + prev * (1 - k);
    out[i] = prev;
  }
  return out;
}

export function atr(candles, period = 14) {
  const n = candles.length;
  if (!n) return [];
  const tr = new Array(n);
  tr[0] = candles[0].high - candles[0].low;
  for (let i = 1; i < n; i++) {
    const c = candles[i];
    const pc = candles[i - 1].close;
    tr[i] = Math.max(c.high - c.low, Math.abs(c.high - pc), Math.abs(c.low - pc));
  }
  const out = new Array(n);
  let sum = 0;
  for (let i = 0; i < n; i++) {
    if (i < period) {
      sum += tr[i];
      out[i] = sum / (i + 1);
    } else {
      out[i] = (out[i - 1] * (period - 1) + tr[i]) / period;
    }
  }
  return out;
}

export function rsi(closes, period = 14) {
  const n = closes.length;
  const out = new Array(n).fill(50);
  if (n < 2) return out;
  let avgGain = 0;
  let avgLoss = 0;
  for (let i = 1; i < n; i++) {
    const diff = closes[i] - closes[i - 1];
    const gain = diff > 0 ? diff : 0;
    const loss = diff < 0 ? -diff : 0;
    if (i <= period) {
      avgGain += gain;
      avgLoss += loss;
      if (i === period) {
        avgGain /= period;
        avgLoss /= period;
      } else {
        out[i] = 50;
        continue;
      }
    } else {
      avgGain = (avgGain * (period - 1) + gain) / period;
      avgLoss = (avgLoss * (period - 1) + loss) / period;
    }
    const rs = avgLoss === 0 ? 100 : avgGain / avgLoss;
    out[i] = avgLoss === 0 ? 100 : 100 - 100 / (1 + rs);
  }
  return out;
}

export function macdHistogram(closes, fast = 12, slow = 26, signal = 9) {
  const ef = ema(closes, fast);
  const es = ema(closes, slow);
  const line = closes.map((_, i) => ef[i] - es[i]);
  const sig = ema(line, signal);
  return line.map((v, i) => v - sig[i]);
}

export function adx(candles, period = 14) {
  const n = candles.length;
  const adxOut = new Array(n).fill(0);
  const plusDi = new Array(n).fill(0);
  const minusDi = new Array(n).fill(0);
  if (n < period + 2) return { adx: adxOut, plusDi, minusDi };

  const tr = new Array(n).fill(0);
  const pdm = new Array(n).fill(0);
  const mdm = new Array(n).fill(0);
  for (let i = 1; i < n; i++) {
    const up = candles[i].high - candles[i - 1].high;
    const dn = candles[i - 1].low - candles[i].low;
    pdm[i] = up > dn && up > 0 ? up : 0;
    mdm[i] = dn > up && dn > 0 ? dn : 0;
    tr[i] = Math.max(
      candles[i].high - candles[i].low,
      Math.abs(candles[i].high - candles[i - 1].close),
      Math.abs(candles[i].low - candles[i - 1].close)
    );
  }

  let sTr = 0, sP = 0, sM = 0;
  const dx = new Array(n).fill(0);
  for (let i = 1; i < n; i++) {
    if (i <= period) {
      sTr += tr[i];
      sP += pdm[i];
      sM += mdm[i];
    } else {
      sTr = sTr - sTr / period + tr[i];
      sP = sP - sP / period + pdm[i];
      sM = sM - sM / period + mdm[i];
    }
    if (i >= period && sTr > 1e-12) {
      plusDi[i] = (100 * sP) / sTr;
      minusDi[i] = (100 * sM) / sTr;
      const denom = plusDi[i] + minusDi[i];
      dx[i] = denom > 1e-12 ? (100 * Math.abs(plusDi[i] - minusDi[i])) / denom : 0;
    }
  }

  let prev = 0;
  let count = 0;
  for (let i = period; i < n; i++) {
    if (count < period) {
      prev += dx[i];
      count++;
      adxOut[i] = prev / count;
    } else {
      prev = (prev * (period - 1) + dx[i]) / period;
      adxOut[i] = prev;
    }
  }
  return { adx: adxOut, plusDi, minusDi };
}

export function supertrendDir(candles, atrPeriod = 10, mult = 3.0) {
  const n = candles.length;
  const dirs = new Array(n).fill(1);
  if (n < 2) return dirs;
  const a = atr(candles, atrPeriod);
  const upper = new Array(n);
  const lower = new Array(n);
  for (let i = 0; i < n; i++) {
    const hl2 = (candles[i].high + candles[i].low) / 2;
    upper[i] = hl2 + mult * a[i];
    lower[i] = hl2 - mult * a[i];
    if (i === 0) continue;
    if (lower[i] > lower[i - 1] || candles[i - 1].close < lower[i - 1]) {
      // keep lower[i]
    } else {
      lower[i] = lower[i - 1];
    }
    if (upper[i] < upper[i - 1] || candles[i - 1].close > upper[i - 1]) {
      // keep upper[i]
    } else {
      upper[i] = upper[i - 1];
    }
    if (dirs[i - 1] === 1) {
      dirs[i] = candles[i].close < lower[i] ? -1 : 1;
    } else {
      dirs[i] = candles[i].close > upper[i] ? 1 : -1;
    }
  }
  return dirs;
}

export function analyzeStructureCausal(candles, atrSeries, lr = 3) {
  const n = candles.length;
  if (n < lr * 2 + 3) return { bias: 'RANGING', events: [] };
  let lastHigh = null;
  let lastLow = null;
  let bias = 'RANGING';
  const events = [];

  for (let i = lr * 2; i < n; i++) {
    const pIdx = i - lr;
    let isPh = true;
    let isPl = true;
    for (let j = pIdx - lr; j <= pIdx + lr; j++) {
      if (j === pIdx) continue;
      if (candles[j].high >= candles[pIdx].high) isPh = false;
      if (candles[j].low <= candles[pIdx].low) isPl = false;
    }
    if (isPh) lastHigh = candles[pIdx].high;
    if (isPl) lastLow = candles[pIdx].low;

    const c = candles[i];
    const buf = (atrSeries[i] || 0) * 0.05;
    if (lastHigh != null && c.close > lastHigh + buf) {
      const type = bias === 'BEARISH' ? 'BULLISH_CHOCH' : 'BULLISH_BOS';
      events.push({ barIndex: i, timestampMs: c.timestampMs, type, price: lastHigh });
      bias = 'BULLISH';
      lastHigh = null;
    } else if (lastLow != null && c.close < lastLow - buf) {
      const type = bias === 'BULLISH' ? 'BEARISH_CHOCH' : 'BEARISH_BOS';
      events.push({ barIndex: i, timestampMs: c.timestampMs, type, price: lastLow });
      bias = 'BEARISH';
      lastLow = null;
    } else if (lastLow != null && c.low < lastLow && c.close > lastLow) {
      events.push({ barIndex: i, timestampMs: c.timestampMs, type: 'BULLISH_SWEEP', price: lastLow });
    } else if (lastHigh != null && c.high > lastHigh && c.close < lastHigh) {
      events.push({ barIndex: i, timestampMs: c.timestampMs, type: 'BEARISH_SWEEP', price: lastHigh });
    }
  }
  return { bias, events };
}

export function computeSnapshot(code, intervalMs, rawCandles) {
  const closed = rawCandles.filter((c) => c.isClosed).sort((a, b) => a.timestampMs - b.timestampMs);
  if (closed.length < 15) return null;
  const closes = closed.map((c) => c.close);
  const ema20 = ema(closes, 20);
  const ema50 = ema(closes, 50);
  const ema200 = ema(closes, 200);
  const atrArr = atr(closed, 14);
  const rsiArr = rsi(closes, 14);
  const macdArr = macdHistogram(closes);
  const adxRes = adx(closed, 14);
  const stDirs = supertrendDir(closed);
  const struct = analyzeStructureCausal(closed, atrArr, 3);

  const last = closed.length - 1;
  const vols = closed.slice(Math.max(0, last - 19), last + 1).map((c) => c.volume);
  const volAvg = vols.reduce((s, v) => s + v, 0) / Math.max(1, vols.length);
  const rvol = volAvg > 0 ? closed[last].volume / volAvg : 1;

  let score = 0;
  score += closes[last] > ema20[last] ? 15 : -15;
  score += ema20[last] > ema50[last] ? 20 : -20;
  score += ema50[last] > ema200[last] ? 15 : -15;
  score += stDirs[last] > 0 ? 20 : -20;
  score += macdArr[last] > 0 ? 10 : -10;
  if (rsiArr[last] >= 53) score += 10;
  else if (rsiArr[last] <= 47) score -= 10;
  if (struct.bias === 'BULLISH') score += 10;
  else if (struct.bias === 'BEARISH') score -= 10;
  const trendDirection = score >= 22 ? 'BULLISH' : score <= -22 ? 'BEARISH' : 'NEUTRAL';
  const latestPrice = closes[last];
  const currentAtr = atrArr[last] || latestPrice * 0.01;

  return {
    code,
    intervalMs,
    closedCandles: closed,
    latestPrice,
    currentEma20: ema20[last],
    currentEma50: ema50[last],
    currentEma200: ema200[last],
    currentAtr,
    currentAtrPct: latestPrice > 0 ? (currentAtr / latestPrice) * 100 : 0,
    currentRsi: rsiArr[last],
    rsi14: rsiArr,
    currentMacdHist: macdArr[last],
    currentAdx: adxRes.adx[last],
    currentPlusDi: adxRes.plusDi[last],
    currentMinusDi: adxRes.minusDi[last],
    currentSupertrendDir: stDirs[last],
    currentRvol: rvol,
    structure: struct,
    trendDirection,
    trendStrengthScore: Math.max(-100, Math.min(100, score))
  };
}

export function computeAnchoredVwap(candles, lookback = 60) {
  const start = Math.max(0, candles.length - lookback);
  const win = candles.slice(start);
  let lowIdx = 0, highIdx = 0;
  for (let i = 1; i < win.length; i++) {
    if (win[i].low < win[lowIdx].low) lowIdx = i;
    if (win[i].high > win[highIdx].high) highIdx = i;
  }
  const latest = Math.max(lowIdx, highIdx);
  const anchor = latest >= win.length - 2 && Math.min(lowIdx, highIdx) < win.length - 3
    ? Math.min(lowIdx, highIdx)
    : latest;
  let pv = 0, vol = 0;
  for (let i = anchor; i < win.length; i++) {
    const c = win[i];
    const typ = (c.high + c.low + c.close) / 3;
    const v = Math.max(1e-6, c.volume);
    pv += typ * v;
    vol += v;
  }
  const value = vol > 0 ? pv / vol : win[win.length - 1].close;
  return { value, priceAboveVwap: win[win.length - 1].close >= value };
}

export function computeVolumeProfile(candles, lookback = 96, bins = 24, currentPrice, atrVal) {
  const win = candles.slice(-Math.min(lookback, candles.length));
  const minLow = Math.min(...win.map((c) => c.low));
  const maxHigh = Math.max(...win.map((c) => c.high));
  const span = Math.max(maxHigh - minLow, currentPrice * 0.005);
  const step = span / bins;
  const bucketVol = new Array(bins).fill(0);
  for (const c of win) {
    const typ = (c.high + c.low + c.close) / 3;
    const idx = Math.max(0, Math.min(bins - 1, Math.floor((typ - minLow) / step)));
    bucketVol[idx] += Math.max(0, c.volume);
  }
  let pocIdx = 0;
  for (let i = 1; i < bins; i++) if (bucketVol[i] > bucketVol[pocIdx]) pocIdx = i;
  const pocPrice = minLow + (pocIdx + 0.5) * step;
  const totalVol = Math.max(1e-9, bucketVol.reduce((s, v) => s + v, 0));

  let lo = pocIdx, hi = pocIdx, acc = bucketVol[pocIdx];
  while (acc / totalVol < 0.7 && (lo > 0 || hi < bins - 1)) {
    const dn = lo > 0 ? bucketVol[lo - 1] : -1;
    const up = hi < bins - 1 ? bucketVol[hi + 1] : -1;
    if (up >= dn && hi < bins - 1) acc += bucketVol[++hi];
    else if (lo > 0) acc += bucketVol[--lo];
    else break;
  }
  const avgVol = totalVol / bins;
  const hvns = [], lvns = [];
  for (let i = 0; i < bins; i++) {
    const p = minLow + (i + 0.5) * step;
    if (bucketVol[i] >= avgVol * 1.35) hvns.push(p);
    if (bucketVol[i] <= avgVol * 0.55) lvns.push(p);
  }
  const nearest = (arr) => arr.length ? arr.reduce((a, b) => Math.abs(b - currentPrice) < Math.abs(a - currentPrice) ? b : a) : pocPrice;
  const nearestHvn = nearest(hvns);
  const nearestLvn = nearest(lvns);
  const tol = Math.max(atrVal * 0.65, currentPrice * 0.004);
  return {
    pocPrice,
    valueAreaLow: minLow + lo * step,
    valueAreaHigh: minLow + (hi + 1) * step,
    nearHvn: Math.abs(currentPrice - nearestHvn) <= tol,
    nearLvn: Math.abs(currentPrice - nearestLvn) <= tol
  };
}

export function computeCvdProxy(candles, lookback = 12) {
  const win = candles.slice(-Math.min(lookback * 2, candles.length));
  if (win.length < 4) return { bullishAbsorption: false, bearishAbsorption: false, slopeBullish: false };
  const half = Math.floor(win.length / 2);
  const delta = (c) => {
    const range = Math.max(1e-9, c.high - c.low);
    const ratio = ((c.close - c.low) - (c.high - c.close)) / range;
    return c.volume * ratio;
  };
  const prev = win.slice(0, half);
  const rec = win.slice(half);
  const prevD = prev.reduce((s, c) => s + delta(c), 0);
  const recD = rec.reduce((s, c) => s + delta(c), 0);
  const prevClose = prev[prev.length - 1].close;
  const recClose = rec[rec.length - 1].close;
  return {
    bullishAbsorption: recClose <= prevClose * 1.003 && recD > prevD && recD > 0,
    bearishAbsorption: recClose >= prevClose * 0.997 && recD < prevD && recD < 0,
    slopeBullish: recD >= prevD
  };
}

export function computeRsiDivergence(candles, rsiArr, lookback = 42) {
  if (candles.length < 14 || rsiArr.length !== candles.length) {
    return { bullishDivergence: false, bearishDivergence: false };
  }
  const end = candles.length - 1;
  const start = Math.max(2, end - lookback);
  const mid = Math.floor((start + end) / 2);
  if (mid <= start + 2 || end <= mid + 2) return { bullishDivergence: false, bearishDivergence: false };

  let pl1 = start, pl2 = mid + 1, ph1 = start, ph2 = mid + 1;
  for (let i = start; i <= mid; i++) {
    if (candles[i].low < candles[pl1].low) pl1 = i;
    if (candles[i].high > candles[ph1].high) ph1 = i;
  }
  for (let i = mid + 1; i <= end; i++) {
    if (candles[i].low < candles[pl2].low) pl2 = i;
    if (candles[i].high > candles[ph2].high) ph2 = i;
  }
  return {
    bullishDivergence: candles[pl2].low < candles[pl1].low * 0.999 && rsiArr[pl2] > rsiArr[pl1] + 2.5 && rsiArr[pl2] <= 48,
    bearishDivergence: candles[ph2].high > candles[ph1].high * 1.001 && rsiArr[ph2] < rsiArr[ph1] - 2.5 && rsiArr[ph2] >= 52
  };
}

export function computeObv(candles, emaPeriod = 14) {
  if (candles.length < 3) return { bullishTrend: false, bearishTrend: false };
  const obv = new Array(candles.length).fill(0);
  for (let i = 1; i < candles.length; i++) {
    if (candles[i].close > candles[i - 1].close) obv[i] = obv[i - 1] + candles[i].volume;
    else if (candles[i].close < candles[i - 1].close) obv[i] = obv[i - 1] - candles[i].volume;
    else obv[i] = obv[i - 1];
  }
  const e = ema(obv, emaPeriod);
  const last = obv[obv.length - 1];
  const prev = obv[Math.max(0, obv.length - 4)];
  return {
    bullishTrend: last >= e[e.length - 1] && last >= prev,
    bearishTrend: last <= e[e.length - 1] && last <= prev
  };
}

export function computeFibGoldenZone(candles, lookback = 55, currentPrice, atrVal) {
  const win = candles.slice(-Math.min(lookback, candles.length));
  const swingLow = Math.min(...win.map((c) => c.low));
  const swingHigh = Math.max(...win.map((c) => c.high));
  const span = Math.max(swingHigh - swingLow, currentPrice * 0.005);
  const buf = atrVal * 0.15;
  const bullLow = swingHigh - span * 0.618;
  const bullHigh = swingHigh - span * 0.5;
  const bearLow = swingLow + span * 0.5;
  const bearHigh = swingLow + span * 0.618;
  return {
    swingLow,
    swingHigh,
    bullZoneLow: bullLow,
    bullZoneHigh: bullHigh,
    bearZoneLow: bearLow,
    bearZoneHigh: bearHigh,
    inBullGoldenZone: currentPrice >= bullLow - buf && currentPrice <= bullHigh + buf,
    inBearGoldenZone: currentPrice >= bearLow - buf && currentPrice <= bearHigh + buf
  };
}

export function detectCrtSweep(snap4h, currentPrice) {
  if (!snap4h || snap4h.closedCandles.length < 4) return { bullSweep: false, bearSweep: false, bullConfirm: false, bearConfirm: false, invalidation: null, tp1: null, tp2: null };
  const bars = snap4h.closedCandles;
  const c1 = bars[bars.length - 3];
  const c2 = bars[bars.length - 2];
  const c3 = bars[bars.length - 1];
  const span = Math.max(c1.high - c1.low, c1.close * 0.003);
  const minPen = span * 0.03;
  const eq = (c1.high + c1.low) / 2;

  const bullSweep = c2.low < c1.low - minPen && c2.close > c1.low && c2.close < c1.high;
  const bearSweep = c2.high > c1.high + minPen && c2.close < c1.high && c2.close > c1.low;
  const bullConfirm = bullSweep && c3.close > eq * 0.996 && c3.close > c3.open;
  const bearConfirm = bearSweep && c3.close < eq * 1.004 && c3.close < c3.open;
  return {
    bullSweep,
    bearSweep,
    bullConfirm,
    bearConfirm,
    invalidation: bullSweep ? c2.low : bearSweep ? c2.high : null,
    tp1: bullSweep && eq > currentPrice ? eq : bearSweep && eq < currentPrice ? eq : null,
    tp2: bullSweep && c1.high > currentPrice ? c1.high : bearSweep && c1.low < currentPrice ? c1.low : null
  };
}

export function detectWickZone(snap1h, currentPrice) {
  if (!snap1h || snap1h.closedCandles.length < 20) return { bullZone: false, bearZone: false, bullSignal: false, bearSignal: false, sl: null };
  const bars = snap1h.closedCandles.slice(-48);
  const atrVal = Math.max(snap1h.currentAtr, currentPrice * 0.004);
  const lowerWicks = [];
  const upperWicks = [];
  for (const b of bars.slice(0, -1)) {
    const bodyLow = Math.min(b.open, b.close);
    const bodyHigh = Math.max(b.open, b.close);
    const range = Math.max(1e-9, b.high - b.low);
    if ((bodyLow - b.low) / range >= 0.42) lowerWicks.push({ lo: b.low, hi: bodyLow });
    if ((b.high - bodyHigh) / range >= 0.42) upperWicks.push({ lo: bodyHigh, hi: b.high });
  }
  const last = bars[bars.length - 1];
  const demandHits = lowerWicks.filter((w) => currentPrice >= w.lo - atrVal * 0.5 && currentPrice <= w.hi + atrVal * 0.6);
  const supplyHits = upperWicks.filter((w) => currentPrice >= w.lo - atrVal * 0.6 && currentPrice <= w.hi + atrVal * 0.5);
  const bullZone = demandHits.length >= 2;
  const bearZone = supplyHits.length >= 2;
  const bullSignal = bullZone && last.close > last.open;
  const bearSignal = bearZone && last.close < last.open;
  return {
    bullZone,
    bearZone,
    bullSignal,
    bearSignal,
    sl: bullZone ? Math.min(...demandHits.map((w) => w.lo)) : bearZone ? Math.max(...supplyHits.map((w) => w.hi)) : null
  };
}
