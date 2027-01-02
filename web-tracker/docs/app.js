'use strict';

(() => {
  const SYSTEM_META = {
    S1_INST: { color: '#F5C542', pill: 'pill-gold', defaultLabel: 'S1 Inst' },
    S2_VWAP: { color: '#38BDF8', pill: 'pill-sky', defaultLabel: 'S2 Inv' },
    S3_TREND: { color: '#10B981', pill: 'pill-emerald', defaultLabel: 'S3 RSI2' },
    S4_SCORE: { color: '#C084FC', pill: 'pill-orchid', defaultLabel: 'S4 Score' }
  };

  const SYSTEM_ORDER = ['S1_INST', 'S2_VWAP', 'S3_TREND', 'S4_SCORE'];
  const WIN_STATUSES = new Set(['HIT_TP1', 'HIT_TP2', 'HIT_TRAIL_PROFIT']);
  const RT_COST_PCT = 0.30; // 2 * (0.10% fee + 0.05% slippage) matching scan.mjs
  const STALE_SCAN_MS = 35 * 60_000;

  const EXIT_REASON_LABELS = {
    RUNNER_TRAIL_SL: '10% runner hit tiered Chandelier trailing stop',
    RUNNER_EMA20_EXIT: '10% runner exited on 15m close against EMA20',
    TP1_TRAIL_SL: 'Remainder stopped on post-TP1 trailing stop',
    TRAIL_PROFIT_SL: 'Stopped in profit on trailing stop-loss',
    BREAKEVEN_STOP: 'Stopped near breakeven after fee protection',
    INITIAL_SL_HIT: 'Initial stop-loss hit',
    MAX_HOLD_48H: 'Closed at 48-hour max hold timer',
    RSI2_SMA5_EXIT: 'Daily close crossed SMA(5) mean-reversion exit'
  };

  const REGIME_LABELS = {
    BULL_TREND: 'Bull Trend',
    BEAR_TREND: 'Bear Trend',
    CHOP_RANGE: 'Chop / Range',
    LEGACY: 'Pre-v5 (untagged)'
  };

  const MACRO_FALLBACK = [
    { id: 'CPI_2027_01', type: 'CPI', label: 'US CPI (Dec 2026)', utcIso: '2027-01-13T13:30:00Z', note: '8:30 AM ET' },
    { id: 'FOMC_2027_01', type: 'FOMC', label: 'FOMC Rate Decision', utcIso: '2027-01-27T19:00:00Z', note: '2:00 PM ET' },
    { id: 'CPI_2027_02', type: 'CPI', label: 'US CPI (Jan 2027)', utcIso: '2027-02-11T13:30:00Z', note: '8:30 AM ET' },
    { id: 'CPI_2027_03', type: 'CPI', label: 'US CPI (Feb 2027)', utcIso: '2027-03-10T13:30:00Z', note: '8:30 AM ET' },
    { id: 'FOMC_2027_03', type: 'FOMC', label: 'FOMC Decision + Dot Plot', utcIso: '2027-03-17T18:00:00Z', note: '2:00 PM ET (SEP)' },
    { id: 'CPI_2027_04', type: 'CPI', label: 'US CPI (Mar 2027)', utcIso: '2027-04-13T12:30:00Z', note: '8:30 AM ET' },
    { id: 'FOMC_2027_04', type: 'FOMC', label: 'FOMC Rate Decision', utcIso: '2027-04-28T18:00:00Z', note: '2:00 PM ET' },
    { id: 'CPI_2027_05', type: 'CPI', label: 'US CPI (Apr 2027)', utcIso: '2027-05-12T12:30:00Z', note: '8:30 AM ET' },
    { id: 'FOMC_2027_06', type: 'FOMC', label: 'FOMC Decision + Dot Plot', utcIso: '2027-06-09T18:00:00Z', note: '2:00 PM ET (SEP)' },
    { id: 'CPI_2027_06', type: 'CPI', label: 'US CPI (May 2027)', utcIso: '2027-06-10T12:30:00Z', note: '8:30 AM ET' },
    { id: 'CPI_2027_07', type: 'CPI', label: 'US CPI (Jun 2027)', utcIso: '2027-07-14T12:30:00Z', note: '8:30 AM ET' },
    { id: 'FOMC_2027_07', type: 'FOMC', label: 'FOMC Rate Decision', utcIso: '2027-07-28T18:00:00Z', note: '2:00 PM ET' },
    { id: 'CPI_2027_08', type: 'CPI', label: 'US CPI (Jul 2027)', utcIso: '2027-08-11T12:30:00Z', note: '8:30 AM ET' },
    { id: 'CPI_2027_09', type: 'CPI', label: 'US CPI (Aug 2027)', utcIso: '2027-09-14T12:30:00Z', note: '8:30 AM ET' },
    { id: 'FOMC_2027_09', type: 'FOMC', label: 'FOMC Decision + Dot Plot', utcIso: '2027-09-15T18:00:00Z', note: '2:00 PM ET (SEP)' },
    { id: 'CPI_2027_10', type: 'CPI', label: 'US CPI (Sep 2027)', utcIso: '2027-10-14T12:30:00Z', note: '8:30 AM ET' },
    { id: 'CPI_2027_11', type: 'CPI', label: 'US CPI (Oct 2027)', utcIso: '2027-11-10T13:30:00Z', note: '8:30 AM ET' },
    { id: 'FOMC_2027_11', type: 'FOMC', label: 'FOMC Rate Decision', utcIso: '2027-11-17T19:00:00Z', note: '2:00 PM ET' },
    { id: 'CPI_2027_12', type: 'CPI', label: 'US CPI (Nov 2027)', utcIso: '2027-12-10T13:30:00Z', note: '8:30 AM ET' },
    { id: 'FOMC_2028_01', type: 'FOMC', label: 'FOMC Rate Decision', utcIso: '2028-01-26T19:00:00Z', note: '2:00 PM ET' }
  ].map((e) => ({ ...e, timestampMs: Date.parse(e.utcIso) }));

  const NEWS_TAG_META = {
    SECURITY: ['pill-rose', 'SECURITY'],
    MACRO: ['pill-amber', 'MACRO'],
    REGULATORY: ['pill-orchid', 'REG'],
    EARNINGS: ['pill-sky', 'EARNINGS'],
    EARNINGS_SOON: ['pill-amber', 'EARNINGS ≤3D'],
    EXCHANGE: ['pill-muted', 'EXCHANGE'],
    MACRO_CPI: ['pill-rose', 'CPI WINDOW'],
    MACRO_FOMC: ['pill-rose', 'FOMC WINDOW'],
    CROWDED_LONG: ['pill-amber', 'CROWDED L'],
    CROWDED_SHORT: ['pill-emerald', 'CROWDED S']
  };

  let savedView = 'performance';
  let savedTradesLayout = 'matrix';
  try {
    const v = localStorage.getItem('qp_view');
    if (v === 'performance' || v === 'trades' || v === 'signals' || v === 'news') savedView = v;
    const tl = localStorage.getItem('qp_trades_layout');
    if (tl === 'matrix' || tl === 'strategy' || tl === 'counter') savedTradesLayout = tl;
  } catch {}

  const ui = {
    state: null,
    view: savedView,       // 'performance' | 'trades' | 'signals' | 'news'
    market: 'ALL',
    system: 'ALL',
    statusFilter: 'OPEN',  // 'ALL' | 'OPEN' | 'RUNNERS' | 'CONFLICTS' | 'RESOLVED'
    tradesLayout: savedTradesLayout, // 'matrix' | 'strategy' | 'counter'
    tradesSort: 'worst',   // 'worst' | 'best' | 'newest' | 'symbol'
    breakdown: 'direction',// 'direction' | 'symbol' | 'combo' | 'regime' | 'news'
    comboWindow: 'day',    // 'day' | 'week' | 'month' | 'all'
    comboMetric: 'net',    // 'net' | 'closed'
    newsFilter: 'ALL',     // 'ALL' | 'OPEN' | 'HIGH' | 'MACRO' | 'EARNINGS' | 'SEC'
    search: '',
    expandedTrades: new Set(),
    collapsedStrategies: new Set(),
    selectedMatrixTradeId: null,
    inspectedSignal: null, // { symbol, code }
    livePrices: new Map(),
    feedMode: 'OFF',
    ws: null,
    wsKey: '',
    pollTimer: null,
    uiDirty: false,
    renderTimer: null,
    watchlistSaved: { crypto: [], stocks: [] },
    watchlistDraft: { crypto: [], stocks: [] },
    watchlistLoaded: false,
    settingsOpen: false
  };

  const $ = (id) => document.getElementById(id);

  function el(tag, attrs = {}, children = []) {
    const node = document.createElement(tag);
    for (const [k, v] of Object.entries(attrs)) {
      if (v == null || v === false) continue;
      if (k === 'className') node.className = v;
      else if (k === 'text') node.textContent = String(v);
      else if (k === 'style' && typeof v === 'object') Object.assign(node.style, v);
      else if (k.startsWith('on') && typeof v === 'function') node.addEventListener(k.slice(2).toLowerCase(), v);
      else node.setAttribute(k, String(v));
    }
    for (const child of Array.isArray(children) ? children : [children]) {
      if (child == null || child === false) continue;
      node.appendChild(typeof child === 'string' || typeof child === 'number'
        ? document.createTextNode(String(child))
        : child);
    }
    return node;
  }

  function clear(node) {
    while (node.firstChild) node.removeChild(node.firstChild);
  }

  function fmtPrice(p) {
    const n = Number(p);
    if (!Number.isFinite(n) || n <= 0) return '—';
    if (n >= 1000) return n.toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 });
    if (n >= 1) return n.toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 4 });
    return n.toFixed(6);
  }

  function fmtPct(p, showSign = true) {
    const n = Number(p);
    if (!Number.isFinite(n)) return '—';
    return `${showSign && n > 0 ? '+' : ''}${n.toFixed(2)}%`;
  }

  function fmtR(r) {
    const n = Number(r);
    if (!Number.isFinite(n)) return '';
    return `${n > 0 ? '+' : ''}${n.toFixed(2)}R`;
  }

  function pnlClass(p) {
    const n = Number(p);
    if (!Number.isFinite(n) || Math.abs(n) < 0.005) return 'neu';
    return n > 0 ? 'pos' : 'neg';
  }

  function fmtUtc(ms) {
    if (!ms || ms <= 0) return '—';
    return new Date(ms).toISOString().replace('T', ' ').slice(0, 16) + ' UTC';
  }

  function fmtDuration(ms) {
    if (!ms || ms <= 0) return '—';
    const mins = Math.max(0, Math.floor(ms / 60_000));
    if (mins < 60) return `${mins}m`;
    const hrs = Math.floor(mins / 60);
    if (hrs < 48) return `${hrs}h ${mins % 60}m`;
    return `${Math.floor(hrs / 24)}d ${hrs % 24}h`;
  }

  function fmtRelative(ms) {
    if (!ms || ms <= 0) return '';
    const diffSec = Math.max(0, Math.floor((Date.now() - ms) / 1000));
    if (diffSec < 60) return `${diffSec}s ago`;
    const diffMin = Math.floor(diffSec / 60);
    if (diffMin < 60) return `${diffMin}m ago`;
    const diffHr = Math.floor(diffMin / 60);
    if (diffHr < 48) return `${diffHr}h ${diffMin % 60}m ago`;
    return `${Math.floor(diffHr / 24)}d ago`;
  }

  function getSystems() {
    return Array.isArray(ui.state?.systems) && ui.state.systems.length
      ? ui.state.systems
      : SYSTEM_ORDER.map((code) => ({ code, label: SYSTEM_META[code].defaultLabel, fullName: code, tfs: '' }));
  }

  function systemLabel(code) {
    const found = getSystems().find((s) => s.code === code);
    return found?.label ?? SYSTEM_META[code]?.defaultLabel ?? code;
  }

  function getAssetPrice(symbol, fallbackPrice) {
    const live = ui.livePrices.get(symbol);
    if (live && Number.isFinite(live.price) && live.price > 0) return live.price;
    return Number(fallbackPrice ?? 0);
  }

  function getLivePriceMap() {
    const map = new Map();
    for (const a of (ui.state?.assets ?? [])) map.set(a.symbol, getAssetPrice(a.symbol, a.price));
    for (const [sym, info] of ui.livePrices.entries()) {
      if (info?.price > 0) map.set(sym, info.price);
    }
    return map;
  }

  function netReturnPct(isLong, entry, exit) {
    const gross = isLong ? ((exit - entry) / entry) * 100 : ((entry - exit) / entry) * 100;
    return gross - RT_COST_PCT;
  }

  function isTp1HitOnOpen(t, livePrice = null) {
    if (t.status !== 'OPEN' || t.exitMode === 'RSI2_SMA5') return false;
    const isLong = t.direction === 'LONG_BIAS';
    const refBest = livePrice != null && livePrice > 0
      ? (isLong ? Math.max(Number(t.bestPriceSeen), livePrice) : Math.min(Number(t.bestPriceSeen), livePrice))
      : Number(t.bestPriceSeen);
    return isLong ? refBest >= Number(t.target1Price) - 1e-9 : refBest <= Number(t.target1Price) + 1e-9;
  }

  function isTp2HitOnOpen(t, livePrice = null) {
    if (t.status !== 'OPEN' || t.exitMode === 'RSI2_SMA5') return false;
    const isLong = t.direction === 'LONG_BIAS';
    const refBest = livePrice != null && livePrice > 0
      ? (isLong ? Math.max(Number(t.bestPriceSeen), livePrice) : Math.min(Number(t.bestPriceSeen), livePrice))
      : Number(t.bestPriceSeen);
    return isLong ? refBest >= Number(t.target2Price) - 1e-9 : refBest <= Number(t.target2Price) + 1e-9;
  }

  function getRunnerTier(t, livePrice = null) {
    const isLong = t.direction === 'LONG_BIAS';
    const entry = Number(t.entryPrice);
    const tp1 = Number(t.target1Price);
    const tp2 = Number(t.target2Price);
    const tp1Dist = Math.abs(tp1 - entry);
    const extraRaw = Math.abs(tp2 - tp1);
    const extra = extraRaw > 1e-9 ? extraRaw : tp1Dist * 0.6;
    const best = livePrice != null && livePrice > 0
      ? (isLong ? Math.max(Number(t.bestPriceSeen), livePrice) : Math.min(Number(t.bestPriceSeen), livePrice))
      : Number(t.bestPriceSeen);
    const fav = Math.max(0, isLong ? best - entry : entry - best);
    const ext = extra > 1e-9 ? Math.max(0, (fav - (tp1Dist + extraRaw)) / extra) : 0;
    const mult = ext >= 2.0 ? 0.35 : ext >= 1.0 ? 0.50 : 0.65;
    const floor = isLong ? tp1 + 0.5 * extra : tp1 - 0.5 * extra;
    const trail = isLong ? best - mult * extra : best + mult * extra;
    const estSl = isLong ? Math.max(Number(t.stopLossPrice), Math.max(floor, trail)) : Math.min(Number(t.stopLossPrice), Math.min(floor, trail));
    return { ext, mult, tierLabel: `${mult.toFixed(2)}×`, estSl };
  }

  function getLiveCrossState(t, livePrice) {
    if (t.status !== 'OPEN' || !Number.isFinite(livePrice) || livePrice <= 0) return 'NONE';
    const isLong = t.direction === 'LONG_BIAS';
    if (t.exitMode === 'RSI2_SMA5') {
      const hitSl = isLong ? livePrice <= Number(t.stopLossPrice) : livePrice >= Number(t.stopLossPrice);
      return hitSl ? 'PENDING_SL' : 'NONE';
    }
    if (isTp2HitOnOpen(t, livePrice)) {
      const rInfo = getRunnerTier(t, livePrice);
      const hitSl = isLong ? livePrice <= rInfo.estSl : livePrice >= rInfo.estSl;
      return hitSl ? 'PENDING_TP2' : 'TP2_RUNNER';
    }
    const hitSl = isLong ? livePrice <= Number(t.stopLossPrice) : livePrice >= Number(t.stopLossPrice);
    if (hitSl) return 'PENDING_SL';
    if (isTp1HitOnOpen(t, livePrice)) return 'TP1_RUNNER';
    return 'NONE';
  }

  function getTradePnl(t, priceMap = null) {
    if (t.status !== 'OPEN') return Number(t.realizedPnlPct ?? 0);
    const live = priceMap ? priceMap.get(t.symbol) : ui.livePrices.get(t.symbol)?.price;
    if (Number.isFinite(live) && live > 0 && Number(t.entryPrice) > 0) {
      const isLong = t.direction === 'LONG_BIAS';
      const entry = Number(t.entryPrice);
      if (t.exitMode === 'RSI2_SMA5') {
        return netReturnPct(isLong, entry, live);
      }
      const tp1 = Number(t.target1Price);
      const tp2 = Number(t.target2Price);
      if (isTp2HitOnOpen(t, live)) {
        return 0.5 * netReturnPct(isLong, entry, tp1)
          + 0.4 * netReturnPct(isLong, entry, tp2)
          + 0.1 * netReturnPct(isLong, entry, live);
      }
      if (isTp1HitOnOpen(t, live)) {
        return 0.5 * netReturnPct(isLong, entry, tp1)
          + 0.5 * netReturnPct(isLong, entry, live);
      }
      return netReturnPct(isLong, entry, live);
    }
    return Number(t.unrealizedPnlPct ?? 0);
  }

  function getTradeR(t, refPrice) {
    const entry = Number(t.entryPrice);
    const slBase = Number(t.initialStopLossPrice ?? t.stopLossPrice);
    const risk = Math.abs(entry - slBase);
    if (!Number.isFinite(risk) || risk <= 1e-9 || !Number.isFinite(refPrice) || refPrice <= 0) return null;
    const isLong = t.direction === 'LONG_BIAS';
    return isLong ? (refPrice - entry) / risk : (entry - refPrice) / risk;
  }

  function getBtcBenchmark(priceMap) {
    const allTrades = Array.isArray(ui.state?.trades) ? ui.state.trades : [];
    const saved = ui.state?.btcBenchmark;
    const earliestBtc = allTrades
      .filter((t) => t.symbol === 'BTCUSDT' && Number(t.entryPrice) > 0)
      .sort((a, b) => a.openedAtMs - b.openedAtMs)[0];

    const startPrice = Number(saved?.startPrice || earliestBtc?.entryPrice || 0);
    const startAtMs = Number(saved?.startAtMs || earliestBtc?.openedAtMs || 0);
    const curPrice = Number(priceMap.get('BTCUSDT') || 0);
    if (!(startPrice > 0) || !(curPrice > 0)) return null;

    const history = Array.isArray(saved?.history) && saved.history.length
      ? [...saved.history]
      : [{ t: startAtMs, p: startPrice }];
    const last = history[history.length - 1];
    const now = Date.now();
    if (!last || now - last.t > 10_000) history.push({ t: now, p: curPrice });
    else last.p = curPrice;

    const curve = history.map((pt) => ({ t: pt.t, v: (Number(pt.p) / startPrice) * 100 }));
    const retPct = ((curPrice - startPrice) / startPrice) * 100;
    return { startPrice, startAtMs, curPrice, retPct, curve };
  }

  function filterByMarket(items) {
    if (ui.market === 'ALL') return items;
    return items.filter((item) => item.assetClass === ui.market);
  }

  function computeMetrics(trades, priceMap = null) {
    const pm = priceMap || getLivePriceMap();
    const closed = trades
      .filter((t) => t.status !== 'OPEN' && Number.isFinite(Number(t.realizedPnlPct)))
      .sort((a, b) => (a.closedAtMs ?? a.openedAtMs) - (b.closedAtMs ?? b.openedAtMs));
    const open = trades.filter((t) => t.status === 'OPEN');

    let wins = 0, losses = 0, grossWin = 0, grossLoss = 0, eq = 100;
    const curve = [];

    for (const t of closed) {
      const r = Number(t.realizedPnlPct);
      if (WIN_STATUSES.has(t.status) || r > 0) {
        wins++;
        if (r > 0) grossWin += r;
      } else if (r < 0) {
        losses++;
        grossLoss += Math.abs(r);
      }
      eq *= Math.max(0.05, 1 + r / 100);
      curve.push({ t: t.closedAtMs ?? t.openedAtMs, v: eq });
    }

    let openPnlSum = 0, openGreen = 0, openRed = 0, pendingTp = 0, pendingSl = 0, tp1Runners = 0, tp2Runners = 0;
    for (const t of open) {
      const liveP = pm.get(t.symbol);
      const pnl = getTradePnl(t, pm);
      openPnlSum += pnl;
      if (pnl >= 0) openGreen++; else openRed++;
      const cross = getLiveCrossState(t, liveP);
      if (cross === 'TP2_RUNNER') { pendingTp++; tp2Runners++; }
      else if (cross === 'PENDING_TP2') pendingTp++;
      else if (cross === 'PENDING_SL') pendingSl++;
      else if (cross === 'TP1_RUNNER') tp1Runners++;
    }

    const totalClosed = closed.length;
    const avgPnl = totalClosed > 0 ? closed.reduce((s, t) => s + Number(t.realizedPnlPct), 0) / totalClosed : 0;
    const wr = totalClosed > 0 ? (wins / totalClosed) * 100 : 0;
    const pf = grossLoss > 1e-6 ? grossWin / grossLoss : grossWin > 0 ? Infinity : 0;
    return {
      total: trades.length, closedCount: totalClosed, openCount: open.length,
      wins, losses, wr, pf, avgPnl, compoundedPct: eq - 100,
      openPnlSum, openGreen, openRed, pendingTp, pendingSl, tp1Runners, tp2Runners, curve
    };
  }

  function renderHeader() {
    const s = ui.state;
    const updated = Number(s?.updatedAtMs ?? 0);
    const staleBanner = $('bannerStale');

    if (updated > 0) {
      const ageMs = Date.now() - updated;
      $('lastScanText').textContent = `Last scan: ${fmtUtc(updated)} (${fmtRelative(updated)})`;
      $('bannerEmpty').classList.add('hidden');
      if (ageMs > STALE_SCAN_MS) {
        staleBanner.classList.remove('hidden');
        $('staleText').textContent = `Cloud scan is ${fmtDuration(ageMs)} behind — tap Run Scan to refresh trades & trailing stops now.`;
      } else {
        staleBanner.classList.add('hidden');
      }
    } else {
      $('lastScanText').textContent = 'Waiting for first cloud scan…';
      $('bannerEmpty').classList.remove('hidden');
      staleBanner.classList.add('hidden');
    }

    const inv = Boolean(s?.invertS2);
    $('s2ModeBadge').classList.toggle('hidden', !inv);
    $('thS2').textContent = inv ? 'S2 Inv' : 'S2';
    $('clearSystemBtn').classList.toggle('hidden', ui.system === 'ALL');

    const sysBar = $('activeSystemFilterBar');
    if (ui.system !== 'ALL') {
      sysBar.classList.remove('hidden');
      $('activeSystemFilterText').textContent = `System: ${systemLabel(ui.system)}`;
    } else {
      sysBar.classList.add('hidden');
    }

    const liveBadge = $('liveBadge');
    const liveText = $('liveBadgeText');
    if (ui.feedMode === 'WS') {
      liveBadge.className = 'pill pill-live';
      liveText.textContent = 'LIVE CRYPTO';
    } else if (ui.feedMode === 'POLL') {
      liveBadge.className = 'pill pill-live';
      liveText.textContent = 'LIVE POLL';
    } else {
      liveBadge.className = 'pill pill-muted hidden';
    }

    // Live macro event pause banner (±30m window around official CPI/FOMC)
    const macro = getLiveMacroStatus();
    const macroBanner = $('bannerMacroPause');
    if (macro.inPauseWindow && macro.activeEvent) {
      macroBanner.classList.remove('hidden');
      $('macroPauseText').textContent = `⚠ ${macro.activeEvent.type} Event Window: ${macro.activeEvent.label} (${macro.activeEvent.note}) — elevated volatility expected. Logging remains on so S1–S4 tests stay unbiased.`;
    } else {
      macroBanner.classList.add('hidden');
    }

    // View tabs
    document.querySelectorAll('.view-tab').forEach((btn) => {
      const act = btn.dataset.view === ui.view;
      btn.classList.toggle('active', act);
      btn.setAttribute('aria-selected', String(act));
    });
    $('viewPerformance').classList.toggle('hidden', ui.view !== 'performance');
    $('viewTrades').classList.toggle('hidden', ui.view !== 'trades');
    $('viewSignals').classList.toggle('hidden', ui.view !== 'signals');
    $('viewNews').classList.toggle('hidden', ui.view !== 'news');

    const newsList = Array.isArray(s?.news) ? s.news : [];
    const openHitCount = newsList.filter((n) => n.affectsOpen).length;
    const badge = $('newsTabCount');
    if (openHitCount > 0) {
      badge.textContent = String(openHitCount);
      badge.classList.remove('hidden');
    } else {
      badge.classList.add('hidden');
    }

    renderEventCountdownStrip(macro);

    // Market tabs
    const assets = Array.isArray(s?.assets) ? s.assets : [];
    const cCount = assets.filter((a) => a.assetClass === 'CRYPTO').length;
    const sCount = assets.filter((a) => a.assetClass === 'US_STOCK').length;
    document.querySelectorAll('.tab').forEach((btn) => {
      const m = btn.dataset.market;
      const isAct = m === ui.market;
      btn.classList.toggle('active', isAct);
      btn.setAttribute('aria-selected', String(isAct));
      if (m === 'CRYPTO') btn.textContent = cCount ? `Crypto (${cCount})` : 'Crypto';
      if (m === 'US_STOCK') btn.textContent = sCount ? `US Stocks (${sCount})` : 'US Stocks';
    });
  }

  function renderHero(marketTrades, priceMap, btc) {
    const m = computeMetrics(marketTrades, priceMap);
    const root = $('heroStrip');
    clear(root);

    const alpha = btc ? (m.compoundedPct - btc.retPct) : null;
    const cards = [
      {
        label: 'Closed Return',
        value: m.closedCount ? fmtPct(m.compoundedPct) : '0.00%',
        sub: m.closedCount ? `${m.wins}W / ${m.losses}L (${m.wr.toFixed(0)}% WR)` : 'Awaiting first close',
        cls: m.closedCount ? pnlClass(m.compoundedPct) : 'neu',
        accent: true
      },
      {
        label: 'BTC B&H Benchmark',
        value: btc ? fmtPct(btc.retPct) : '—',
        sub: alpha != null ? `Alpha: ${fmtPct(alpha)} vs BTC` : 'No BTC anchor yet',
        cls: btc ? pnlClass(btc.retPct) : 'neu',
        accent: false
      },
      {
        label: 'Live Open PnL',
        value: m.openCount ? fmtPct(m.openPnlSum) : '0.00%',
        sub: m.openCount ? `${m.openGreen}G / ${m.openRed}R • ${m.tp2Runners} runner` : 'No open positions',
        cls: m.openCount ? pnlClass(m.openPnlSum) : 'neu',
        accent: false
      },
      {
        label: 'Profit Factor',
        value: m.closedCount ? (m.pf === Infinity ? '∞' : m.pf.toFixed(2)) : '—',
        sub: `${m.openCount} open • ${m.closedCount} resolved`,
        cls: m.pf >= 1.2 ? 'pos' : (m.closedCount && m.pf < 1 ? 'neg' : 'neu'),
        accent: false
      }
    ];

    for (const c of cards) {
      root.appendChild(el('div', { className: `hero-card${c.accent ? ' accent-gold' : ''}` }, [
        el('div', { className: 'hero-label', text: c.label }),
        el('div', { className: `hero-val mono ${c.cls}`, text: c.value }),
        el('div', { className: 'hero-sub', text: c.sub })
      ]));
    }
  }

  function renderLeaderboard(marketTrades, priceMap) {
    const root = $('leaderboardBody');
    clear(root);

    const rows = getSystems().map((sys) => {
      return { sys, metrics: computeMetrics(marketTrades.filter((t) => t.systemCode === sys.code), priceMap) };
    }).sort((a, b) => {
      const ac = a.metrics.closedCount > 0, bc = b.metrics.closedCount > 0;
      if (ac && !bc) return -1;
      if (bc && !ac) return 1;
      if (ac && bc) return b.metrics.compoundedPct - a.metrics.compoundedPct;
      if (b.metrics.openCount === 0 && a.metrics.openCount > 0) return -1;
      if (a.metrics.openCount === 0 && b.metrics.openCount > 0) return 1;
      return b.metrics.openPnlSum - a.metrics.openPnlSum;
    });

    const maxAbs = Math.max(1, ...rows.map((r) => Math.abs(r.metrics.closedCount > 0 ? r.metrics.compoundedPct : r.metrics.openPnlSum)));

    rows.forEach(({ sys, metrics }, idx) => {
      const meta = SYSTEM_META[sys.code] ?? { color: '#F5C542' };
      const isActive = ui.system === sys.code;
      const hasClosed = metrics.closedCount > 0;
      const primaryVal = hasClosed ? metrics.compoundedPct : metrics.openPnlSum;
      const primaryTag = hasClosed ? 'Closed Net' : (metrics.openCount ? 'Live Open' : 'No Trades');
      const primaryActive = hasClosed || metrics.openCount > 0;
      const barPct = primaryActive ? Math.min(100, Math.max(4, (Math.abs(primaryVal) / maxAbs) * 100)) : 0;
      const pfText = metrics.pf === Infinity ? '∞' : metrics.closedCount ? metrics.pf.toFixed(2) : '—';

      const pendingRow = (metrics.tp2Runners > 0 || metrics.tp1Runners > 0 || metrics.pendingSl > 0)
        ? el('div', { className: 'lb-pending-row' }, [
            metrics.tp2Runners > 0 && el('span', { className: 'pill pill-emerald mono', text: `${metrics.tp2Runners} RUN 10%` }),
            metrics.tp1Runners > 0 && el('span', { className: 'pill pill-amber mono', text: `${metrics.tp1Runners} TP1` }),
            metrics.pendingSl > 0 && el('span', { className: 'pill pill-rose mono', text: `${metrics.pendingSl} SL*` })
          ])
        : null;

      root.appendChild(el('button', {
        type: 'button',
        className: `lb-card${isActive ? ' active' : ''}`,
        style: { '--accent': meta.color },
        onClick: () => {
          ui.system = ui.system === sys.code ? 'ALL' : sys.code;
          renderAll();
        }
      }, [
        el('div', { className: 'lb-top' }, [
          el('div', { className: 'lb-title' }, [
            el('span', { className: `lb-rank mono${idx === 0 && primaryActive ? ' rank-1' : ''}`, text: `#${idx + 1}` }),
            el('span', { className: 'lb-dot', style: { background: meta.color } }),
            el('div', {}, [
              el('div', { className: 'lb-name', text: sys.label }),
              el('div', { className: 'lb-tfs', text: sys.tfs || 'Multi-TF' })
            ])
          ]),
          metrics.openCount > 0
            ? el('span', { className: 'pill pill-amber mono', text: `${metrics.openCount} OPEN` })
            : el('span', { className: 'pill pill-muted mono', text: `${metrics.closedCount} CLD` })
        ]),
        el('div', { className: 'lb-return-row' }, [
          el('div', { className: `lb-return mono ${primaryActive ? pnlClass(primaryVal) : 'neu'}`, text: primaryActive ? fmtPct(primaryVal) : '0.00%' }),
          el('span', { className: 'lb-return-tag', text: primaryTag })
        ]),
        el('div', { className: 'lb-bar-track' }, [
          barPct > 0 && el('div', { className: 'lb-bar-fill', style: { width: `${barPct.toFixed(1)}%`, background: primaryVal >= 0 ? meta.color : '#F43F5E' } })
        ]),
        pendingRow,
        el('div', { className: 'lb-meta' }, [
          el('div', {}, [
            el('span', { className: 'lb-meta-label', text: 'W/L (WR)' }),
            el('span', { className: 'lb-meta-val mono', text: metrics.closedCount ? `${metrics.wins}/${metrics.losses} (${metrics.wr.toFixed(0)}%)` : (metrics.openCount ? `${metrics.openGreen}G/${metrics.openRed}R` : '—') })
          ]),
          el('div', {}, [
            el('span', { className: 'lb-meta-label', text: 'PF' }),
            el('span', { className: 'lb-meta-val mono', text: pfText })
          ]),
          el('div', {}, [
            el('span', { className: 'lb-meta-label', text: 'Open PnL' }),
            el('span', { className: `lb-meta-val mono ${metrics.openCount ? pnlClass(metrics.openPnlSum) : 'neu'}`, text: metrics.openCount ? fmtPct(metrics.openPnlSum) : '—' })
          ])
        ])
      ]));
    });
  }

  function renderEquityChart(marketTrades, priceMap, btc) {
    const canvas = $('equityCanvas');
    const previewWrap = $('openPreviewWrap');
    const legend = $('equityLegend');
    clear(legend);

    const series = getSystems().map((sys) => {
      const m = computeMetrics(marketTrades.filter((t) => t.systemCode === sys.code), priceMap);
      const meta = SYSTEM_META[sys.code] ?? { color: '#F5C542' };
      return { sys, color: meta.color, curve: m.curve, ret: m.compoundedPct, openPnl: m.openPnlSum, openCount: m.openCount };
    });

    const hasPoints = series.some((s) => s.curve.length > 0);
    $('equitySubLabel').textContent = hasPoints
      ? 'Indexed from 100.0 (closed trades vs BTC buy-and-hold)'
      : 'Live Open PnL by system (switches to equity curve after first close)';

    series.forEach((s) => {
      const dimmed = ui.system !== 'ALL' && ui.system !== s.sys.code;
      legend.appendChild(el('span', { className: 'legend-item', style: { opacity: dimmed ? 0.35 : 1 } }, [
        el('span', { className: 'legend-swatch', style: { background: s.color } }),
        el('span', { text: `${s.sys.label} (${fmtPct(hasPoints ? s.ret : s.openPnl)})` })
      ]));
    });
    if (btc) {
      legend.appendChild(el('span', { className: 'legend-item' }, [
        el('span', { className: 'legend-swatch dashed' }),
        el('span', { text: `BTC B&H (${fmtPct(btc.retPct)})` })
      ]));
    }

    if (!hasPoints) {
      canvas.style.opacity = '0';
      previewWrap.classList.remove('hidden');
      clear(previewWrap);
      previewWrap.appendChild(el('div', { className: 'op-caption', text: '0 closed trades yet — live open PnL vs 0.00%' }));
      const maxAbs = Math.max(2, ...series.map((s) => Math.abs(s.openPnl)), btc ? Math.abs(btc.retPct) : 0);
      for (const s of series) {
        const halfPct = Math.min(50, (Math.abs(s.openPnl) / maxAbs) * 50);
        const leftPct = s.openPnl >= 0 ? 50 : 50 - halfPct;
        const barColor = s.openCount === 0 ? 'rgba(255,255,255,0.1)' : (s.openPnl >= 0 ? '#10B981' : '#F43F5E');
        previewWrap.appendChild(el('div', { className: 'op-row' }, [
          el('div', { className: 'op-label' }, [
            el('span', { className: 'lb-dot', style: { background: s.color } }),
            el('span', { text: s.sys.label })
          ]),
          el('div', { className: 'op-track' }, [
            el('div', { className: 'op-zero' }),
            el('div', { className: 'op-bar', style: { left: `${leftPct.toFixed(1)}%`, width: `${halfPct.toFixed(1)}%`, background: barColor } })
          ]),
          el('div', { className: `op-val mono ${s.openCount ? pnlClass(s.openPnl) : 'neu'}`, text: s.openCount ? fmtPct(s.openPnl) : '—' })
        ]));
      }
      return;
    }

    canvas.style.opacity = '1';
    previewWrap.classList.add('hidden');

    const rect = canvas.getBoundingClientRect();
    if (rect.width < 20 || rect.height < 20) return;
    const width = rect.width;
    const height = rect.height;
    const dpr = window.devicePixelRatio || 1;
    canvas.width = Math.round(width * dpr);
    canvas.height = Math.round(height * dpr);

    const ctx = canvas.getContext('2d');
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, width, height);

    const padL = 48, padR = 14, padT = 16, padB = 24;
    const plotW = width - padL - padR;
    const plotH = height - padT - padB;

    const allVals = [100];
    const allTs = [];
    for (const s of series) {
      for (const p of s.curve) { allVals.push(p.v); allTs.push(p.t); }
    }
    if (btc?.curve?.length) {
      for (const p of btc.curve) { allVals.push(p.v); allTs.push(p.t); }
    }

    const minV = Math.min(...allVals);
    const maxV = Math.max(...allVals);
    const spanV = Math.max(2, maxV - minV);
    const loV = minV - spanV * 0.1;
    const hiV = maxV + spanV * 0.1;
    const minT = Math.min(...allTs);
    const maxT = Math.max(...allTs);
    const spanT = Math.max(1, maxT - minT);

    const xOf = (t) => padL + ((t - minT) / spanT) * plotW;
    const yOf = (v) => padT + (1 - (v - loV) / (hiV - loV)) * plotH;

    ctx.strokeStyle = 'rgba(255,255,255,0.06)';
    ctx.lineWidth = 1;
    ctx.font = '10px ui-monospace, SFMono-Regular, monospace';
    ctx.fillStyle = '#6B7487';
    ctx.textAlign = 'right';
    ctx.textBaseline = 'middle';

    for (let i = 0; i <= 4; i++) {
      const val = loV + (i / 4) * (hiV - loV);
      const y = yOf(val);
      ctx.beginPath();
      ctx.moveTo(padL, y);
      ctx.lineTo(width - padR, y);
      ctx.stroke();
      ctx.fillText(val.toFixed(1), padL - 6, y);
    }

    const yBase = yOf(100);
    ctx.save();
    ctx.setLineDash([4, 4]);
    ctx.strokeStyle = 'rgba(245, 197, 66, 0.35)';
    ctx.beginPath();
    ctx.moveTo(padL, yBase);
    ctx.lineTo(width - padR, yBase);
    ctx.stroke();
    ctx.restore();

    // BTC Buy-and-Hold dashed benchmark curve
    if (btc?.curve?.length) {
      ctx.save();
      ctx.setLineDash([5, 4]);
      ctx.strokeStyle = 'rgba(203, 213, 225, 0.72)';
      ctx.lineWidth = 1.75;
      ctx.beginPath();
      ctx.moveTo(padL, yBase);
      for (const p of btc.curve) ctx.lineTo(spanT === 1 ? padL + plotW : xOf(p.t), yOf(p.v));
      ctx.stroke();
      ctx.restore();
    }

    for (const s of series) {
      if (!s.curve.length) continue;
      const focused = ui.system === 'ALL' || ui.system === s.sys.code;
      ctx.save();
      ctx.strokeStyle = s.color;
      ctx.globalAlpha = focused ? 1 : 0.2;
      ctx.lineWidth = ui.system === s.sys.code ? 2.8 : 2;
      ctx.lineJoin = 'round';
      ctx.lineCap = 'round';
      ctx.beginPath();
      ctx.moveTo(padL, yBase);
      for (const p of s.curve) ctx.lineTo(spanT === 1 ? padL + plotW : xOf(p.t), yOf(p.v));
      ctx.stroke();

      const last = s.curve[s.curve.length - 1];
      ctx.fillStyle = s.color;
      ctx.beginPath();
      ctx.arc(spanT === 1 ? padL + plotW : xOf(last.t), yOf(last.v), focused ? 3.5 : 2.2, 0, Math.PI * 2);
      ctx.fill();
      ctx.restore();
    }

    ctx.fillStyle = '#6B7487';
    ctx.textBaseline = 'top';
    ctx.textAlign = 'left';
    ctx.fillText(new Date(minT).toISOString().slice(5, 10), padL, height - 16);
    ctx.textAlign = 'right';
    ctx.fillText(new Date(maxT).toISOString().slice(5, 10), width - padR, height - 16);
  }

  function renderAudit(scopedTrades, priceMap, btc) {
    const m = computeMetrics(scopedTrades, priceMap);
    const mLabel = ui.market === 'ALL' ? 'All Markets' : ui.market === 'CRYPTO' ? 'Crypto' : 'US Stocks';
    const sLabel = ui.system === 'ALL' ? 'All Systems' : systemLabel(ui.system);
    $('auditScopeLabel').textContent = `${sLabel} • ${mLabel}`;

    const pfVal = m.pf === Infinity ? '∞' : m.closedCount ? m.pf.toFixed(2) : '—';
    const alpha = btc ? (m.compoundedPct - btc.retPct) : null;

    const cards = [
      { label: 'Tracked Trades', value: `${m.total}`, sub: `${m.openCount} open • ${m.closedCount} resolved`, cls: '' },
      { label: 'Win / Loss', value: m.closedCount ? `${m.wins}W / ${m.losses}L` : '—', sub: m.closedCount ? `${m.wr.toFixed(1)}% win rate` : 'No resolved trades yet', cls: '' },
      { label: 'Compounded Return', value: m.closedCount ? fmtPct(m.compoundedPct) : '0.00%', sub: 'Net of 0.30% RT cost', cls: m.closedCount ? pnlClass(m.compoundedPct) : 'neu' },
      { label: 'Alpha vs BTC B&H', value: alpha != null ? fmtPct(alpha) : '—', sub: btc ? `BTC B&H: ${fmtPct(btc.retPct)}` : 'Benchmark unavailable', cls: alpha != null ? pnlClass(alpha) : 'neu' },
      { label: 'Avg Trade PnL', value: m.closedCount ? fmtPct(m.avgPnl) : '—', sub: `Open PnL: ${m.openCount ? fmtPct(m.openPnlSum) : '—'}`, cls: m.closedCount ? pnlClass(m.avgPnl) : 'neu' },
      { label: 'Profit Factor', value: pfVal, sub: 'Gross wins ÷ gross losses', cls: m.pf >= 1.2 ? 'pos' : (m.closedCount && m.pf < 1 ? 'neg' : 'neu') }
    ];

    const root = $('statsGrid');
    clear(root);
    for (const c of cards) {
      root.appendChild(el('div', { className: 'stat-card' }, [
        el('div', { className: 'stat-label', text: c.label }),
        el('div', { className: `stat-value mono ${c.cls}`, text: c.value }),
        el('div', { className: 'stat-sub', text: c.sub })
      ]));
    }
  }

  const COMBO_WINDOW_MS = {
    day: 24 * 3600_000,
    week: 7 * 24 * 3600_000,
    month: 30 * 24 * 3600_000,
    all: Infinity
  };

  function computeComboLeaderboard(trades, windowKey, metricKey, priceMap, nowMs = Date.now()) {
    const span = COMBO_WINDOW_MS[windowKey] ?? Infinity;
    const cutoff = Number.isFinite(span) ? nowMs - span : -Infinity;
    const groups = new Map();

    for (const t of trades) {
      const isOpen = t.status === 'OPEN';
      if (isOpen && metricKey === 'closed') continue;
      if (!isOpen && Number(t.closedAtMs ?? t.openedAtMs ?? 0) < cutoff) continue;

      const key = `${t.systemCode}|${t.symbol}`;
      if (!groups.has(key)) {
        groups.set(key, {
          key,
          systemCode: t.systemCode,
          symbol: t.symbol,
          assetClass: t.assetClass,
          trades: []
        });
      }
      groups.get(key).trades.push(t);
    }

    const rows = [];
    for (const g of groups.values()) {
      const m = computeMetrics(g.trades, priceMap);
      const closedSum = g.trades
        .filter((t) => t.status !== 'OPEN' && Number.isFinite(Number(t.realizedPnlPct)))
        .reduce((s, t) => s + Number(t.realizedPnlPct), 0);
      const netTotal = closedSum + m.openPnlSum;
      const score = metricKey === 'closed' ? closedSum : netTotal;
      rows.push({ ...g, m, closedSum, netTotal, score });
    }

    rows.sort((a, b) => {
      if (Math.abs(b.score - a.score) > 1e-9) return b.score - a.score;
      return b.m.total - a.m.total;
    });
    return rows;
  }

  function renderComboWinnersStrip(scopedTrades, priceMap) {
    const strip = $('comboWinnersStrip');
    if (!strip) return;
    clear(strip);

    const nowMs = Date.now();
    const specs = [
      { key: 'day', title: 'Best Combo • Day (24h)' },
      { key: 'week', title: 'Best Combo • Week (7d)' },
      { key: 'month', title: 'Best Combo • Month (30d)' }
    ];

    for (const sp of specs) {
      const list = computeComboLeaderboard(scopedTrades, sp.key, ui.comboMetric, priceMap, nowMs);
      const top = list[0] ?? null;
      const isSelected = ui.breakdown === 'combo' && ui.comboWindow === sp.key;
      const card = el('button', {
        type: 'button',
        className: `combo-win-card${isSelected ? ' is-active' : ''}`,
        onClick: () => {
          ui.breakdown = 'combo';
          ui.comboWindow = sp.key;
          document.querySelectorAll('[data-breakdown]').forEach((c) => c.classList.toggle('active', c.dataset.breakdown === 'combo'));
          if (ui.state) {
            const pm = getLivePriceMap();
            const mt = filterByMarket(Array.isArray(ui.state.trades) ? ui.state.trades : []);
            renderBreakdowns(ui.system === 'ALL' ? mt : mt.filter((t) => t.systemCode === ui.system), pm, getBtcBenchmark(pm));
          }
        }
      });

      if (!top) {
        card.appendChild(el('div', { className: 'combo-win-head' }, [
          el('span', { className: 'combo-win-period', text: sp.title }),
          el('span', { className: 'pill pill-muted', text: ui.comboMetric === 'closed' ? 'CLOSED' : 'NET' })
        ]));
        card.appendChild(el('div', { className: 'combo-win-main' }, [
          el('span', { className: 'combo-win-title neu', text: 'No trades in window' }),
          el('span', { className: 'combo-win-pnl mono neu', text: '—' })
        ]));
        card.appendChild(el('div', { className: 'combo-win-sub', text: 'Tap to inspect Strategy × Pair table' }));
      } else {
        const sysMeta = SYSTEM_META[top.systemCode] ?? { pill: 'pill-muted' };
        const metricVal = ui.comboMetric === 'closed' ? top.closedSum : top.netTotal;
        const splitTxt = ui.comboMetric === 'closed'
          ? `${top.m.closedCount} closed • ${top.m.wins}W/${top.m.losses}L`
          : `Closed ${fmtPct(top.closedSum)} • Open ${fmtPct(top.m.openPnlSum)} (${top.m.openCount}o)`;
        card.appendChild(el('div', { className: 'combo-win-head' }, [
          el('span', { className: 'combo-win-period', text: sp.title }),
          el('span', { className: 'pill pill-muted', text: top.assetClass === 'CRYPTO' ? 'CRYPTO' : 'STOCK' })
        ]));
        card.appendChild(el('div', { className: 'combo-win-main' }, [
          el('div', { className: 'combo-win-title' }, [
            el('span', { className: `pill ${sysMeta.pill}`, text: systemLabel(top.systemCode) }),
            el('span', { text: top.symbol })
          ]),
          el('span', { className: `combo-win-pnl mono ${pnlClass(metricVal)}`, text: fmtPct(metricVal) })
        ]));
        card.appendChild(el('div', { className: 'combo-win-sub mono', text: `${splitTxt} • ${list.length} combos` }));
      }
      strip.appendChild(card);
    }
  }

  function renderBreakdowns(scopedTrades, priceMap, btc) {
    renderComboWinnersStrip(scopedTrades, priceMap);

    const toolbar = $('comboToolbar');
    if (toolbar) toolbar.classList.toggle('hidden', ui.breakdown !== 'combo');
    document.querySelectorAll('[data-combo-window]').forEach((c) => c.classList.toggle('active', c.dataset.comboWindow === ui.comboWindow));
    document.querySelectorAll('[data-combo-metric]').forEach((c) => c.classList.toggle('active', c.dataset.comboMetric === ui.comboMetric));

    const head = $('breakdownHead');
    const body = $('breakdownBody');
    clear(head);
    clear(body);

    if (ui.breakdown === 'combo') {
      const winLabel = ui.comboWindow === 'day' ? 'Last 24 Hours'
        : ui.comboWindow === 'week' ? 'Last 7 Days'
          : ui.comboWindow === 'month' ? 'Last 30 Days'
            : 'All Time';
      const metricLabel = ui.comboMetric === 'closed' ? 'Closed realized profit only' : 'Closed realized + live open PnL';
      $('breakdownSub').textContent = `Strategy × Pair Leaderboard • ${winLabel} • ${metricLabel}`;

      head.appendChild(el('tr', {}, [
        el('th', { className: 'sticky-col', text: 'Strategy × Pair' }),
        el('th', { text: 'Market' }),
        el('th', { className: 'num', text: 'Trades' }),
        el('th', { className: 'num', text: 'W / L' }),
        el('th', { className: 'num', text: 'WR%' }),
        el('th', { className: 'num', text: 'Closed %' }),
        el('th', { className: 'num', text: 'Open %' }),
        el('th', { className: 'num', text: 'Net Profit %' }),
        el('th', { className: 'num', text: 'PF' })
      ]));

      const rows = computeComboLeaderboard(scopedTrades, ui.comboWindow, ui.comboMetric, priceMap);
      if (!rows.length) {
        body.appendChild(el('tr', {}, el('td', { colspan: '9', className: 'neu', style: { textAlign: 'center', padding: '18px' }, text: 'No matching Strategy × Pair trades in this timeframe yet.' })));
        return;
      }

      rows.forEach((r, idx) => {
        const { m } = r;
        const sysMeta = SYSTEM_META[r.systemCode] ?? { pill: 'pill-muted' };
        const pf = m.closedCount ? (m.pf === Infinity ? '∞' : m.pf.toFixed(2)) : '—';
        body.appendChild(el('tr', {}, [
          el('td', { className: 'sticky-col' }, el('div', { className: 'combo-cell-stack' }, [
            el('span', { className: `combo-rank mono${idx < 3 ? ' top' : ''}`, text: `#${idx + 1}` }),
            el('span', { className: `pill ${sysMeta.pill}`, text: systemLabel(r.systemCode) }),
            el('span', { className: 'asset-sym', text: r.symbol })
          ])),
          el('td', {}, el('span', { className: 'pill pill-muted', text: r.assetClass === 'CRYPTO' ? 'CRYPTO' : 'STOCK' })),
          el('td', { className: 'num mono', text: `${m.total} (${m.openCount}o)` }),
          el('td', { className: 'num mono', text: m.closedCount ? `${m.wins}/${m.losses}` : '—' }),
          el('td', { className: 'num mono', text: m.closedCount ? `${m.wr.toFixed(0)}%` : '—' }),
          el('td', { className: `num mono ${m.closedCount ? pnlClass(r.closedSum) : 'neu'}`, text: m.closedCount ? fmtPct(r.closedSum) : '—' }),
          el('td', { className: `num mono ${m.openCount ? pnlClass(m.openPnlSum) : 'neu'}`, text: m.openCount ? fmtPct(m.openPnlSum) : '—' }),
          el('td', { className: `num mono ${pnlClass(r.score)}`, style: { fontWeight: '800' }, text: fmtPct(r.score) }),
          el('td', { className: 'num mono', text: pf })
        ]));
      });
      return;
    }

    const colTitle = ui.breakdown === 'direction' ? 'Direction'
      : ui.breakdown === 'symbol' ? 'Symbol'
        : ui.breakdown === 'news' ? 'News / Event Context'
          : 'Market Regime';
    $('breakdownSub').textContent = btc
      ? `Benchmark BTC Buy-and-Hold: ${fmtPct(btc.retPct)} (from ${fmtPrice(btc.startPrice)})`
      : 'Long/Short, Symbol, Strategy × Pair, Market Regime, and News/Event stats';

    head.appendChild(el('tr', {}, [
      el('th', { className: 'sticky-col', text: colTitle }),
      el('th', { className: 'num', text: 'Trades' }),
      el('th', { className: 'num', text: 'W / L' }),
      el('th', { className: 'num', text: 'WR%' }),
      el('th', { className: 'num', text: 'Closed %' }),
      el('th', { className: 'num', text: 'Open %' }),
      el('th', { className: 'num', text: 'PF' }),
      el('th', { className: 'num', text: 'vs BTC' })
    ]));

    const groups = new Map();
    const keyOf = (t) => {
      if (ui.breakdown === 'direction') return t.direction === 'LONG_BIAS' ? 'LONG' : 'SHORT';
      if (ui.breakdown === 'symbol') return t.symbol;
      if (ui.breakdown === 'news') {
        const tags = Array.isArray(t.entryNewsTags) ? t.entryNewsTags : [];
        if (t.entryMacroPause) return 'CPI / FOMC Window';
        if (tags.some((x) => x === 'EARNINGS' || x === 'EARNINGS_SOON')) return 'Earnings Context';
        if (tags.some((x) => x === 'SECURITY' || x === 'REGULATORY' || x === 'MACRO')) return 'High-Impact News';
        if (tags.some((x) => x === 'CROWDED_LONG' || x === 'CROWDED_SHORT')) return 'Crowded Funding';
        return 'Normal / Unflagged';
      }
      return t.entryRegime || 'LEGACY';
    };

    for (const t of scopedTrades) {
      const k = keyOf(t);
      if (!groups.has(k)) groups.set(k, []);
      groups.get(k).push(t);
    }

    const rows = [...groups.entries()].map(([key, list]) => {
      const m = computeMetrics(list, priceMap);
      return { key, label: ui.breakdown === 'regime' ? (REGIME_LABELS[key] || key) : key, m };
    }).sort((a, b) => (b.m.compoundedPct + b.m.openPnlSum) - (a.m.compoundedPct + a.m.openPnlSum));

    if (!rows.length) {
      body.appendChild(el('tr', {}, el('td', { colspan: '8', className: 'neu', style: { textAlign: 'center', padding: '18px' }, text: 'No trades in this filter yet.' })));
      return;
    }

    for (const r of rows) {
      const { m } = r;
      const pf = m.closedCount ? (m.pf === Infinity ? '∞' : m.pf.toFixed(2)) : '—';
      const vsBtc = btc && m.closedCount ? (m.compoundedPct - btc.retPct) : null;
      body.appendChild(el('tr', {}, [
        el('td', { className: 'sticky-col' }, [
          r.key === 'LONG' ? el('span', { className: 'pill pill-emerald', text: 'LONG' })
            : r.key === 'SHORT' ? el('span', { className: 'pill pill-rose', text: 'SHORT' })
              : el('span', { className: 'asset-sym', text: r.label })
        ]),
        el('td', { className: 'num mono', text: `${m.total} (${m.openCount}o)` }),
        el('td', { className: 'num mono', text: m.closedCount ? `${m.wins}/${m.losses}` : '—' }),
        el('td', { className: 'num mono', text: m.closedCount ? `${m.wr.toFixed(0)}%` : '—' }),
        el('td', { className: `num mono ${m.closedCount ? pnlClass(m.compoundedPct) : 'neu'}`, text: m.closedCount ? fmtPct(m.compoundedPct) : '—' }),
        el('td', { className: `num mono ${m.openCount ? pnlClass(m.openPnlSum) : 'neu'}`, text: m.openCount ? fmtPct(m.openPnlSum) : '—' }),
        el('td', { className: 'num mono', text: pf }),
        el('td', { className: `num mono ${vsBtc != null ? pnlClass(vsBtc) : 'neu'}`, text: vsBtc != null ? fmtPct(vsBtc) : '—' })
      ]));
    }
  }

  function statusBadge(t, livePrice = null) {
    if (t.status === 'OPEN') {
      const cross = getLiveCrossState(t, livePrice);
      if (cross === 'TP2_RUNNER') return el('span', { className: 'pill pill-emerald', text: 'TP2 • RUN 10%' });
      if (cross === 'PENDING_TP2') return el('span', { className: 'pill pill-emerald', text: 'TP2 DONE*' });
      if (cross === 'PENDING_SL') return el('span', { className: 'pill pill-rose', text: 'SL HIT*' });
      if (cross === 'TP1_RUNNER') return el('span', { className: 'pill pill-amber', text: 'TP1 • RUN TP2' });
      return el('span', { className: 'pill pill-sky', text: 'OPEN' });
    }
    const map = {
      HIT_TP2: ['pill-emerald', 'HIT TP2'],
      HIT_TP1: ['pill-emerald', 'HIT TP1'],
      HIT_TRAIL_PROFIT: ['pill-emerald', 'TRAIL WIN'],
      SMA5_EXIT: [Number(t.realizedPnlPct) > 0 ? 'pill-emerald' : 'pill-rose', 'SMA5 EXIT'],
      BREAKEVEN: ['pill-muted', 'BREAKEVEN'],
      HIT_SL: ['pill-rose', 'HIT SL'],
      EXPIRED: ['pill-muted', 'EXPIRED']
    };
    const [cls, text] = map[t.status] ?? ['pill-muted', t.status];
    return el('span', { className: `pill ${cls}`, text });
  }

  function buildTpProgressStrip(t, refPrice) {
    const isLong = t.direction === 'LONG_BIAS';
    const sl = Number(t.stopLossPrice);
    const entry = Number(t.entryPrice);
    const price = Number(refPrice);

    if (t.exitMode === 'RSI2_SMA5') {
      const sma5 = Number(t.sma5Price);
      const dir = isLong ? 1 : -1;
      const target = Number.isFinite(sma5) && sma5 > 0 && (sma5 - sl) * dir > 1e-9 ? sma5 : entry + dir * Math.abs(entry - sl);
      const totalSpan = (target - sl) * dir;
      if (!Number.isFinite(totalSpan) || totalSpan <= 1e-9 || !Number.isFinite(price)) return null;
      const posOf = (p) => Math.max(0, Math.min(100, (((p - sl) * dir) / totalSpan) * 100));
      const entryPct = posOf(entry);
      const rawCurPct = (((price - sl) * dir) / totalSpan) * 100;
      const curPct = Math.max(0, Math.min(100, rawCurPct));
      const fillLeft = Math.min(entryPct, curPct);
      const fillWidth = Math.abs(curPct - entryPct);
      const hasValidSma = Number.isFinite(sma5) && sma5 > 0;
      const crossed = hasValidSma && (isLong ? price > sma5 : price < sma5);
      let stageText = 'Waiting for 1D SMA(5) cross', fillClass = 'fill-gain', markerClass = 'm-gain';
      if (rawCurPct <= 0) {
        stageText = 'At / Past 5% Stop Loss'; fillClass = 'fill-loss'; markerClass = 'm-loss';
      } else if (crossed) {
        stageText = `${isLong ? 'Above' : 'Below'} SMA(5) — exits on 1D close`; fillClass = 'fill-runner'; markerClass = 'm-tp2';
      } else if (curPct < entryPct) {
        stageText = 'In drawdown (5% SL active)'; fillClass = 'fill-loss'; markerClass = 'm-loss';
      }
      return el('div', { className: 'tp-strip' }, [
        el('div', { className: 'tp-strip-head' }, [
          el('span', { text: 'SL (5%) → Entry → 1D SMA(5) Exit' }),
          el('span', { className: `mono ${crossed ? 'pos' : curPct < entryPct ? 'neg' : ''}`, text: stageText })
        ]),
        el('div', { className: 'tp-bar-outer' }, [
          el('div', { className: 'tp-seg-sl', style: { width: `${entryPct.toFixed(1)}%` } }),
          el('div', { className: 'tp-seg-tp', style: { left: `${entryPct.toFixed(1)}%`, width: `${(100 - entryPct).toFixed(1)}%` } }),
          el('div', { className: `tp-fill ${fillClass}`, style: { left: `${fillLeft.toFixed(1)}%`, width: `${Math.max(fillWidth, 0.8).toFixed(1)}%` } }),
          el('div', { className: 'tp-tick tp-tick-entry', style: { left: `${entryPct.toFixed(1)}%` } }),
          el('div', { className: `tp-marker ${markerClass}`, style: { left: `${curPct.toFixed(1)}%` } })
        ]),
        el('div', { className: 'tp-labels mono' }, [
          el('span', { text: `SL ${fmtPrice(sl)}` }),
          el('span', { text: `EN ${fmtPrice(entry)}` }),
          el('span', { text: `SMA5 ${hasValidSma ? fmtPrice(sma5) : '—'}` })
        ])
      ]);
    }

    const tp1 = Number(t.target1Price);
    const tp2 = Number(t.target2Price);

    const dir = isLong ? 1 : -1;
    const totalSpan = (tp2 - sl) * dir;
    if (!Number.isFinite(totalSpan) || totalSpan <= 1e-9 || !Number.isFinite(price)) return null;

    const posOf = (p) => Math.max(0, Math.min(100, (((p - sl) * dir) / totalSpan) * 100));
    const entryPct = posOf(entry);
    const tp1Pct = posOf(tp1);
    const rawCurPct = (((price - sl) * dir) / totalSpan) * 100;
    const curPct = Math.max(0, Math.min(100, rawCurPct));
    const fillLeft = Math.min(entryPct, curPct);
    const fillWidth = Math.abs(curPct - entryPct);

    const tp1Span = (tp1 - entry) * dir;
    const tp2Span = (tp2 - entry) * dir;
    const toTp1 = tp1Span > 1e-9 ? (((price - entry) * dir) / tp1Span) * 100 : 0;
    const toTp2 = tp2Span > 1e-9 ? (((price - entry) * dir) / tp2Span) * 100 : 0;

    let stageText = 'Near Entry', fillClass = 'fill-gain', markerClass = 'm-gain';
    if (isTp2HitOnOpen(t, price) || rawCurPct >= 100) {
      const rInfo = getRunnerTier(t, price);
      stageText = `10% Run (${toTp2.toFixed(0)}%) • Trail ${rInfo.tierLabel}`;
      fillClass = 'fill-runner'; markerClass = 'm-tp2';
    } else if (curPct >= tp1Pct) {
      stageText = `Runner → TP2 (${toTp2.toFixed(0)}%)`;
      fillClass = 'fill-runner'; markerClass = 'm-tp1';
    } else if (curPct >= entryPct) {
      stageText = `Heading TP1 (${Math.max(0, toTp1).toFixed(0)}%)`;
      fillClass = 'fill-gain'; markerClass = 'm-gain';
    } else {
      const slSpan = (sl - entry) * dir;
      const ddPct = slSpan < -1e-9 ? (((price - entry) * dir) / slSpan) * 100 : 0;
      stageText = rawCurPct <= 0 ? 'At / Past Stop Loss' : `Drawdown (${Math.min(100, Math.max(0, ddPct)).toFixed(0)}% to SL)`;
      fillClass = 'fill-loss'; markerClass = 'm-loss';
    }

    return el('div', { className: 'tp-strip' }, [
      el('div', { className: 'tp-strip-head' }, [
        el('span', { text: 'SL → Entry → TP1 (50%) → TP2 (40%) → 10% Run' }),
        el('span', { className: `mono ${rawCurPct >= tp1Pct ? 'pos' : rawCurPct < entryPct ? 'neg' : ''}`, text: stageText })
      ]),
      el('div', { className: 'tp-bar-outer' }, [
        el('div', { className: 'tp-seg-sl', style: { width: `${entryPct.toFixed(1)}%` } }),
        el('div', { className: 'tp-seg-tp', style: { left: `${entryPct.toFixed(1)}%`, width: `${(100 - entryPct).toFixed(1)}%` } }),
        el('div', { className: `tp-fill ${fillClass}`, style: { left: `${fillLeft.toFixed(1)}%`, width: `${Math.max(fillWidth, 0.8).toFixed(1)}%` } }),
        el('div', { className: 'tp-tick tp-tick-entry', style: { left: `${entryPct.toFixed(1)}%` } }),
        el('div', { className: 'tp-tick tp-tick-tp1', style: { left: `${tp1Pct.toFixed(1)}%` } }),
        el('div', { className: `tp-marker ${markerClass}`, style: { left: `${curPct.toFixed(1)}%` } })
      ]),
      el('div', { className: 'tp-labels mono' }, [
        el('span', { text: `SL ${fmtPrice(sl)}` }),
        el('span', { text: `TP1 ${fmtPrice(tp1)}` }),
        el('span', { text: `TP2 ${fmtPrice(tp2)}` })
      ])
    ]);
  }

  function drawMiniTradeChart(canvas, t, refPrice) {
    const rect = canvas.getBoundingClientRect();
    const width = Math.max(180, rect.width || 280);
    const height = Math.max(88, rect.height || 110);
    const dpr = window.devicePixelRatio || 1;
    canvas.width = Math.round(width * dpr);
    canvas.height = Math.round(height * dpr);
    const ctx = canvas.getContext('2d');
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, width, height);

    const pts = Array.isArray(t.sparkline) && t.sparkline.length >= 2
      ? t.sparkline.map(Number).filter((v) => Number.isFinite(v) && v > 0)
      : [Number(t.entryPrice), Number(t.worstPriceSeen), Number(t.bestPriceSeen), Number(refPrice)].filter((v) => Number.isFinite(v) && v > 0);

    const initSl = Number(t.initialStopLossPrice ?? t.stopLossPrice);
    const refs = (t.exitMode === 'RSI2_SMA5'
      ? [
          { label: 'SMA5', val: Number(t.sma5Price), color: 'rgba(245,158,11,0.8)' },
          { label: 'EN', val: Number(t.entryPrice), color: 'rgba(244,245,247,0.5)' },
          { label: 'SL', val: initSl, color: 'rgba(244,63,94,0.75)' }
        ]
      : [
          { label: 'TP2', val: Number(t.target2Price), color: 'rgba(16,185,129,0.7)' },
          { label: 'TP1', val: Number(t.target1Price), color: 'rgba(245,158,11,0.7)' },
          { label: 'EN', val: Number(t.entryPrice), color: 'rgba(244,245,247,0.5)' },
          { label: 'SL', val: initSl, color: 'rgba(244,63,94,0.75)' }
        ]
    ).filter((r) => Number.isFinite(r.val) && r.val > 0);

    const allVals = [...pts, ...refs.map((r) => r.val)];
    const minV = Math.min(...allVals);
    const maxV = Math.max(...allVals);
    const span = Math.max(maxV * 0.002, maxV - minV);
    const lo = minV - span * 0.12;
    const hi = maxV + span * 0.12;

    const padL = 8, padR = 46, padT = 10, padB = 10;
    const plotW = width - padL - padR;
    const plotH = height - padT - padB;
    const yOf = (v) => padT + (1 - (v - lo) / (hi - lo)) * plotH;

    ctx.font = '9px ui-monospace, SFMono-Regular, monospace';
    ctx.textBaseline = 'middle';
    ctx.textAlign = 'left';

    for (const r of refs) {
      const y = yOf(r.val);
      ctx.save();
      ctx.setLineDash([3, 3]);
      ctx.strokeStyle = r.color;
      ctx.lineWidth = 1;
      ctx.beginPath();
      ctx.moveTo(padL, y);
      ctx.lineTo(width - padR, y);
      ctx.stroke();
      ctx.restore();
      ctx.fillStyle = r.color;
      ctx.fillText(r.label, width - padR + 5, y);
    }

    if (pts.length >= 2) {
      const last = pts[pts.length - 1];
      const isLong = t.direction === 'LONG_BIAS';
      const inProfit = isLong ? last >= Number(t.entryPrice) : last <= Number(t.entryPrice);
      ctx.strokeStyle = inProfit ? '#10B981' : '#F43F5E';
      ctx.lineWidth = 2;
      ctx.lineJoin = 'round';
      ctx.beginPath();
      pts.forEach((p, idx) => {
        const x = padL + (idx / (pts.length - 1)) * plotW;
        const y = yOf(p);
        if (idx === 0) ctx.moveTo(x, y); else ctx.lineTo(x, y);
      });
      ctx.stroke();

      const lx = padL + plotW;
      const ly = yOf(last);
      ctx.fillStyle = inProfit ? '#10B981' : '#F43F5E';
      ctx.beginPath();
      ctx.arc(lx, ly, 3, 0, Math.PI * 2);
      ctx.fill();
    }
  }

  function buildTradeDrawer(t, refPrice) {
    const isOpen = t.status === 'OPEN';
    const hasInitSl = Number.isFinite(Number(t.initialStopLossPrice)) && Number(t.initialStopLossPrice) > 0;
    const initSlText = hasInitSl ? fmtPrice(t.initialStopLossPrice) : 'Pre-v5 (trailed)';
    const curSlLabel = isOpen ? 'Current / Trail SL' : 'Final Exit / SL';
    const curSlVal = fmtPrice(t.stopLossPrice);
    const runnerInfo = isOpen && isTp2HitOnOpen(t, Number(refPrice)) ? getRunnerTier(t, Number(refPrice)) : null;

    const canvas = el('canvas', { className: 'mini-chart-canvas', 'aria-label': `${t.symbol} trade price chart` });
    const wrap = el('div', { className: 'mini-chart-wrap' }, canvas);
    requestAnimationFrame(() => drawMiniTradeChart(canvas, t, Number(refPrice)));

    const factors = Array.isArray(t.triggerFactors) && t.triggerFactors.length
      ? el('div', { className: 'factor-row' }, t.triggerFactors.map((f) =>
          el('span', { className: `pill ${f.pass ? 'pill-emerald' : 'pill-muted'}`, text: `${f.name} ${f.pass ? '✓' : '✕'}` })
        ))
      : null;

    const isRsi2 = t.exitMode === 'RSI2_SMA5';
    const exitDesc = t.exitReason
      ? (EXIT_REASON_LABELS[t.exitReason] ?? t.exitReason)
      : (isOpen ? (isRsi2
          ? `5% hard SL (${fmtPrice(t.initialStopLossPrice ?? t.stopLossPrice)}) + 1D close ${t.direction === 'LONG_BIAS' ? '>' : '<'} SMA(5) (${t.sma5Price ? fmtPrice(t.sma5Price) : '—'}). No fixed TP, no opposite-signal close, no 48h timer.`
          : runnerInfo
            ? `Active 10% Runner Exit: Tiered Chandelier ${runnerInfo.tierLabel} trailing SL @ ${fmtPrice(runnerInfo.estSl)} (tightens 0.65× → 0.50× → 0.35×) + 15m close against EMA20 exit.`
            : 'Active 50% TP1 / 40% TP2 / 10% Runner trailing strategy (48h max hold).')
        : 'Legacy exit recorded before v5 reason tags.');

    const assetCtx = (ui.state?.assets || []).find((a) => a.symbol === t.symbol);
    const liveDeriv = assetCtx?.derivatives;
    const fundingVal = t.entryFundingPct != null ? Number(t.entryFundingPct) : (liveDeriv?.fundingRatePct ?? null);
    const oiVal = t.entryOiChange24hPct != null ? Number(t.entryOiChange24hPct) : (liveDeriv?.oiChange24hPct ?? null);
    const derivLine = (fundingVal != null || oiVal != null)
      ? el('div', { className: 'detail-note mono' }, [
          el('strong', { text: 'Positioning (Crypto Perp): ' }),
          el('span', { text: `Funding ${fundingVal != null ? `${fundingVal > 0 ? '+' : ''}${fundingVal.toFixed(4)}%` : '—'} • 24h OI Δ ${oiVal != null ? `${oiVal > 0 ? '+' : ''}${oiVal.toFixed(2)}%` : '—'}${liveDeriv?.source ? ` (${liveDeriv.source})` : ''}` })
        ])
      : null;

    const tagPills = Array.isArray(t.entryNewsTags) && t.entryNewsTags.length
      ? el('div', { className: 'factor-row' }, t.entryNewsTags.slice(0, 6).map((tg) => {
          const [cls, label] = NEWS_TAG_META[tg] ?? ['pill-muted', tg];
          return el('span', { className: `pill ${cls}`, text: label });
        }))
      : null;

    // Matching headlines: trade-recorded headlines, or live watchlist news for that symbol
    const headlines = (Array.isArray(t.relatedNews) && t.relatedNews.length)
      ? t.relatedNews
      : (Array.isArray(ui.state?.news) ? ui.state.news.filter((n) => Array.isArray(n.symbols) && n.symbols.includes(t.symbol)).slice(0, 2) : []);
    const newsBox = headlines.length
      ? el('div', { className: 'headline-mini-list' }, [
          el('div', { className: 'headline-mini-title', text: 'Related Headlines (Context Only)' }),
          ...headlines.map((h) => {
            const safeUrl = sanitizeUrl(h.url);
            return safeUrl
              ? el('a', { className: 'headline-mini-link', href: safeUrl, target: '_blank', rel: 'noopener noreferrer', text: `• ${h.title} (${h.source || 'News'}) ↗` })
              : el('span', { className: 'headline-mini-link', text: `• ${h.title} (${h.source || 'News'})` });
          })
        ])
      : null;

    return el('div', { className: 'trade-drawer' }, [
      wrap,
      el('div', { className: 'detail-grid mono' }, [
        el('div', { className: 'detail-cell' }, [el('span', { className: 'kv-label', text: 'Initial SL' }), el('span', { text: initSlText })]),
        el('div', { className: 'detail-cell' }, [el('span', { className: 'kv-label', text: curSlLabel }), el('span', { text: curSlVal })]),
        el('div', { className: 'detail-cell' }, [el('span', { className: 'kv-label', text: 'Regime' }), el('span', { text: REGIME_LABELS[t.entryRegime || 'LEGACY'] })]),
        el('div', { className: 'detail-cell' }, [el('span', { className: 'kv-label', text: isRsi2 ? 'Exit Rule' : 'Entry Score / R:R' }), el('span', { text: isRsi2 ? '1D SMA(5) / 5% SL' : (t.entryScorePct != null ? `${Math.round(t.entryScorePct)}% / ${t.entryRr ?? '—'}` : 'Pre-v5') })])
      ]),
      derivLine,
      tagPills,
      newsBox,
      el('div', { className: 'detail-note' }, [
        el('strong', { text: 'Why it triggered: ' }),
        el('span', { text: t.triggerReason || 'Signal met all system rules & R:R ≥ 1.5 (opened prior to v5 detailed logging).' })
      ]),
      factors,
      el('div', { className: 'detail-note' }, [
        el('strong', { text: isOpen ? 'Exit / Runner Strategy: ' : 'How it closed: ' }),
        el('span', { text: exitDesc })
      ])
    ]);
  }

  function getConflictSymbols(trades) {
    const bySym = new Map();
    for (const t of trades) {
      if (t.status !== 'OPEN') continue;
      if (!bySym.has(t.symbol)) bySym.set(t.symbol, { long: 0, short: 0 });
      const st = bySym.get(t.symbol);
      if (t.direction === 'LONG_BIAS') st.long++;
      else st.short++;
    }
    const conflicts = new Set();
    for (const [sym, st] of bySym.entries()) {
      if (st.long > 0 && st.short > 0) conflicts.add(sym);
    }
    return conflicts;
  }

  function getSlProximityPct(t, refPrice) {
    if (t.status !== 'OPEN') return null;
    const entry = Number(t.entryPrice);
    const sl = Number(t.stopLossPrice);
    const price = Number(refPrice);
    if (!Number.isFinite(entry) || !Number.isFinite(sl) || !Number.isFinite(price) || entry <= 0 || price <= 0) return null;
    const dir = t.direction === 'LONG_BIAS' ? 1 : -1;
    if ((price - entry) * dir >= 0) return null; // Not in drawdown
    const slSpan = (sl - entry) * dir;
    if (slSpan >= -1e-9) return null; // SL already trailed past entry
    const ddPct = ((price - entry) * dir) / slSpan * 100;
    return Math.min(100, Math.max(0, ddPct));
  }

  function sortTrades(list, priceMap) {
    const copy = [...list];
    copy.sort((a, b) => {
      if (ui.tradesSort === 'worst') return getTradePnl(a, priceMap) - getTradePnl(b, priceMap);
      if (ui.tradesSort === 'best') return getTradePnl(b, priceMap) - getTradePnl(a, priceMap);
      if (ui.tradesSort === 'symbol') {
        const sc = a.symbol.localeCompare(b.symbol);
        if (sc !== 0) return sc;
        return SYSTEM_ORDER.indexOf(a.systemCode) - SYSTEM_ORDER.indexOf(b.systemCode);
      }
      // newest
      if (a.status === 'OPEN' && b.status !== 'OPEN') return -1;
      if (b.status === 'OPEN' && a.status !== 'OPEN') return 1;
      return (b.closedAtMs ?? b.openedAtMs) - (a.closedAtMs ?? a.openedAtMs);
    });
    return copy;
  }

  function buildTradeCard(t, priceMap, rerender) {
    const now = Date.now();
    const isOpen = t.status === 'OPEN';
    const isLong = t.direction === 'LONG_BIAS';
    const liveRef = priceMap.get(t.symbol);
    const refPrice = isOpen ? liveRef : t.exitPrice;
    const pnl = getTradePnl(t, priceMap);
    const rMult = getTradeR(t, Number(refPrice));
    const sysMeta = SYSTEM_META[t.systemCode] ?? { pill: 'pill-muted' };
    const liveTick = isOpen && ui.livePrices.has(t.symbol);
    const cross = getLiveCrossState(t, liveRef);
    const expanded = ui.expandedTrades.has(t.id);

    let cardBorder = '';
    if (cross === 'TP2_RUNNER' || cross === 'PENDING_TP2' || (!isOpen && pnl > 0.1)) cardBorder = ' border-win';
    else if (cross === 'PENDING_SL' || (!isOpen && pnl < -0.1)) cardBorder = ' border-loss';
    else if (cross === 'TP1_RUNNER') cardBorder = ' border-tp1';

    const durationText = isOpen
      ? `Open ${fmtDuration(now - t.openedAtMs)}`
      : `Held ${fmtDuration((t.closedAtMs ?? now) - t.openedAtMs)}`;

    return el('article', { className: `trade-card${cardBorder}` }, [
      el('div', { className: 'trade-top' }, [
        el('div', { className: 'trade-id-block' }, [
          el('div', { className: 'trade-id-row' }, [
            el('span', { className: 'trade-symbol', text: t.symbol }),
            ui.market === 'ALL' && el('span', { className: 'pill pill-muted', text: t.assetClass === 'CRYPTO' ? 'CRYPTO' : 'STOCK' }),
            el('span', { className: `pill ${isLong ? 'pill-emerald' : 'pill-rose'}`, text: isLong ? 'LONG' : 'SHORT' }),
            el('span', { className: `pill ${sysMeta.pill}`, text: systemLabel(t.systemCode) }),
            statusBadge(t, liveRef),
            t.entryMacroPause && el('span', { className: 'pill pill-rose', text: 'EVENT' }),
            Array.isArray(t.entryNewsTags) && t.entryNewsTags.includes('EARNINGS_SOON') && el('span', { className: 'pill pill-amber', text: 'EARN' }),
            Array.isArray(ui.state?.news) && ui.state.news.some((n) => Array.isArray(n.symbols) && n.symbols.includes(t.symbol)) && el('span', { className: 'pill pill-sky', text: 'NEWS' })
          ]),
          el('div', { className: 'subtitle mono', text: `Entry ${fmtPrice(t.entryPrice)} → ${isOpen ? `${liveTick ? 'Live*' : 'Scan'} ${fmtPrice(refPrice)}` : `Exit ${fmtPrice(refPrice)}`}` })
        ]),
        el('div', { className: 'trade-pnl-col' }, [
          el('div', { className: `trade-pnl mono ${pnlClass(pnl)}`, text: fmtPct(pnl) }),
          rMult != null && el('div', { className: `trade-r mono ${pnlClass(rMult)}`, text: fmtR(rMult) })
        ])
      ]),
      isOpen
        ? buildTpProgressStrip(t, refPrice)
        : el('div', { className: 'closed-meta-row mono' }, [
            el('div', {}, [el('span', { className: 'kv-label', text: 'Init SL' }), el('span', { text: t.initialStopLossPrice ? fmtPrice(t.initialStopLossPrice) : 'Pre-v5' })]),
            t.exitMode === 'RSI2_SMA5'
              ? el('div', {}, [el('span', { className: 'kv-label', text: 'Exit Target' }), el('span', { text: t.sma5Price ? `SMA5 ${fmtPrice(t.sma5Price)}` : 'SMA(5) Exit' })])
              : el('div', {}, [el('span', { className: 'kv-label', text: 'TP1 / TP2' }), el('span', { text: `${fmtPrice(t.target1Price)} / ${fmtPrice(t.target2Price)}` })]),
            el('div', {}, [el('span', { className: 'kv-label', text: 'Exit' }), el('span', { text: fmtPrice(t.exitPrice) })])
          ]),
      el('div', { className: 'trade-foot mono' }, [
        el('span', { text: `Peak ${fmtPrice(t.bestPriceSeen)} • ${durationText}` }),
        el('button', {
          type: 'button',
          className: 'btn-detail',
          text: expanded ? 'Hide Details ▴' : 'Details ▾',
          onClick: () => {
            if (expanded) ui.expandedTrades.delete(t.id); else ui.expandedTrades.add(t.id);
            rerender();
          }
        })
      ]),
      expanded && buildTradeDrawer(t, refPrice)
    ]);
  }

  function renderTradesMatrix(root, filtered, conflictSyms, priceMap, rerender) {
    root.className = 'trades-list mode-stack';
    const systems = getSystems();

    // Group trades by symbol -> systemCode (prefer OPEN trade, else newest)
    const rowMap = new Map();
    for (const t of filtered) {
      if (!rowMap.has(t.symbol)) {
        rowMap.set(t.symbol, { symbol: t.symbol, assetClass: t.assetClass, cells: new Map(), worstPnl: Infinity, bestPnl: -Infinity, newestTs: 0 });
      }
      const row = rowMap.get(t.symbol);
      const pnl = getTradePnl(t, priceMap);
      row.worstPnl = Math.min(row.worstPnl, pnl);
      row.bestPnl = Math.max(row.bestPnl, pnl);
      row.newestTs = Math.max(row.newestTs, t.closedAtMs ?? t.openedAtMs);

      const prev = row.cells.get(t.systemCode);
      if (!prev) {
        row.cells.set(t.systemCode, { trade: t, count: 1, wins: pnl > 0 ? 1 : 0, losses: pnl < 0 ? 1 : 0, sumPnl: pnl });
      } else {
        prev.count++;
        if (pnl > 0) prev.wins++; else if (pnl < 0) prev.losses++;
        prev.sumPnl += pnl;
        const prevOpen = prev.trade.status === 'OPEN';
        const curOpen = t.status === 'OPEN';
        if ((curOpen && !prevOpen) || (curOpen === prevOpen && (t.closedAtMs ?? t.openedAtMs) > (prev.trade.closedAtMs ?? prev.trade.openedAtMs))) {
          prev.trade = t;
        }
      }
    }

    const rows = [...rowMap.values()].sort((a, b) => {
      if (ui.tradesSort === 'worst') return a.worstPnl - b.worstPnl;
      if (ui.tradesSort === 'best') return b.bestPnl - a.bestPnl;
      if (ui.tradesSort === 'symbol') return a.symbol.localeCompare(b.symbol);
      return b.newestTs - a.newestTs;
    });

    const theadRow = el('tr', {}, [
      el('th', { className: 'sticky-col', text: 'Counter' }),
      el('th', { className: 'num', text: 'Price' }),
      ...systems.map((sys) => {
        const sysTrades = filtered.filter((t) => t.systemCode === sys.code);
        const avg = sysTrades.length ? sysTrades.reduce((s, t) => s + getTradePnl(t, priceMap), 0) / sysTrades.length : null;
        return el('th', {}, [
          el('span', { text: sys.label }),
          el('span', {
            className: `matrix-th-sub mono ${avg == null ? 'neu' : pnlClass(avg)}`,
            text: sysTrades.length ? `${sysTrades.length} · Avg ${fmtPct(avg)}` : '0'
          })
        ]);
      })
    ]);

    const tbody = el('tbody');
    const colSpan = 2 + systems.length;

    for (const row of rows) {
      const price = priceMap.get(row.symbol) ?? 0;
      const isConflict = conflictSyms.has(row.symbol);
      const hasNews = Array.isArray(ui.state?.news) && ui.state.news.some((n) => Array.isArray(n.symbols) && n.symbols.includes(row.symbol));

      let selectedInRow = null;
      const tr = el('tr', { className: 'matrix-row' }, [
        el('td', { className: 'sticky-col' }, [
          el('div', { className: 'matrix-sym-wrap' }, [
            el('span', { className: 'matrix-sym', text: row.symbol }),
            isConflict && el('span', { className: 'pill pill-amber', text: 'SPLIT' }),
            hasNews && el('span', { className: 'pill pill-sky', text: 'NEWS' })
          ]),
          ui.market === 'ALL' && el('span', { className: 'matrix-sub', text: row.assetClass === 'CRYPTO' ? 'Crypto' : 'US Stock' })
        ]),
        el('td', { className: 'num mono', text: fmtPrice(price) }),
        ...systems.map((sys) => {
          const cell = row.cells.get(sys.code);
          if (!cell) return el('td', { className: 'matrix-cell-empty', text: '—' });
          const t = cell.trade;
          const isOpen = t.status === 'OPEN';
          const isLong = t.direction === 'LONG_BIAS';
          const refP = isOpen ? price : t.exitPrice;
          const pnl = ui.statusFilter === 'RESOLVED' && cell.count > 1 ? cell.sumPnl : getTradePnl(t, priceMap);
          const rMult = getTradeR(t, Number(refP));
          const slProx = getSlProximityPct(t, refP);
          const isRunner = isOpen && isTp2HitOnOpen(t, price);
          const isSelected = ui.selectedMatrixTradeId === t.id;
          if (isSelected) selectedInRow = { trade: t, refPrice: refP, cell };

          let cellCls = 'matrix-cell-neu';
          if (isRunner) cellCls = 'matrix-cell-runner';
          else if (pnl >= 0.05) cellCls = 'matrix-cell-win';
          else if (slProx != null && slProx >= 75) cellCls = 'matrix-cell-risk';
          else if (pnl <= -0.05) cellCls = 'matrix-cell-loss';
          if (isSelected) cellCls += ' matrix-cell-selected';

          const metaText = ui.statusFilter === 'RESOLVED' && cell.count > 1
            ? `${cell.wins}W/${cell.losses}L`
            : isRunner
              ? '10% RUN'
              : (slProx != null && slProx >= 60 ? `${Math.round(slProx)}% SL` : (rMult != null ? fmtR(rMult) : (isOpen ? 'OPEN' : t.status)));

          return el('td', {}, el('button', {
            type: 'button',
            className: `matrix-cell-btn ${cellCls}`,
            'aria-expanded': isSelected ? 'true' : 'false',
            onClick: () => {
              ui.selectedMatrixTradeId = isSelected ? null : t.id;
              rerender();
            }
          }, [
            el('div', { className: 'matrix-cell-top' }, [
              el('span', { className: isLong ? 'pos' : 'neg', text: isLong ? 'LONG' : 'SHORT' }),
              cell.count > 1 && el('span', { className: 'neu mono', text: `×${cell.count}` })
            ]),
            el('div', { className: `matrix-cell-pnl mono ${pnlClass(pnl)}`, text: fmtPct(pnl) }),
            el('div', { className: 'matrix-cell-meta mono' }, [
              el('span', { text: metaText }),
              el('span', { text: isSelected ? '▴' : '▾' })
            ])
          ]));
        })
      ]);
      tbody.appendChild(tr);

      if (selectedInRow) {
        const t = selectedInRow.trade;
        const refP = selectedInRow.refPrice;
        const isOpen = t.status === 'OPEN';
        const isLong = t.direction === 'LONG_BIAS';
        const pnl = getTradePnl(t, priceMap);
        const sysMeta = SYSTEM_META[t.systemCode] ?? { pill: 'pill-muted' };

        tbody.appendChild(el('tr', { className: 'matrix-drawer-row' }, el('td', { colSpan }, el('div', { className: 'matrix-drawer-inner' }, [
          el('div', { className: 'matrix-drawer-head' }, [
            el('div', { className: 'matrix-drawer-id' }, [
              el('span', { className: 'trade-symbol', text: t.symbol }),
              el('span', { className: `pill ${isLong ? 'pill-emerald' : 'pill-rose'}`, text: isLong ? 'LONG' : 'SHORT' }),
              el('span', { className: `pill ${sysMeta.pill}`, text: systemLabel(t.systemCode) }),
              statusBadge(t, refP),
              el('span', { className: `mono ${pnlClass(pnl)}`, style: { fontWeight: '800' }, text: fmtPct(pnl) }),
              el('span', { className: 'subtitle mono', text: `Entry ${fmtPrice(t.entryPrice)} → ${isOpen ? `Live ${fmtPrice(refP)}` : `Exit ${fmtPrice(refP)}`}` })
            ]),
            el('button', {
              type: 'button',
              className: 'btn-detail',
              text: 'Close ✕',
              onClick: () => { ui.selectedMatrixTradeId = null; rerender(); }
            })
          ]),
          isOpen
            ? buildTpProgressStrip(t, refP)
            : el('div', { className: 'closed-meta-row mono' }, [
                el('div', {}, [el('span', { className: 'kv-label', text: 'Init SL' }), el('span', { text: t.initialStopLossPrice ? fmtPrice(t.initialStopLossPrice) : 'Pre-v5' })]),
                t.exitMode === 'RSI2_SMA5'
                  ? el('div', {}, [el('span', { className: 'kv-label', text: 'Exit Target' }), el('span', { text: t.sma5Price ? `SMA5 ${fmtPrice(t.sma5Price)}` : 'SMA(5) Exit' })])
                  : el('div', {}, [el('span', { className: 'kv-label', text: 'TP1 / TP2' }), el('span', { text: `${fmtPrice(t.target1Price)} / ${fmtPrice(t.target2Price)}` })]),
                el('div', {}, [el('span', { className: 'kv-label', text: 'Exit' }), el('span', { text: fmtPrice(t.exitPrice) })])
              ]),
          buildTradeDrawer(t, refP)
        ]))));
      }
    }

    root.appendChild(el('div', { className: 'table-scroll' }, el('table', { className: 'matrix-table' }, [
      el('thead', {}, theadRow),
      tbody
    ])));
    root.appendChild(el('div', {
      className: 'matrix-drawer-hint',
      text: 'Tap any colored cell to expand the live SL → TP1 → TP2 progress bar, mini chart, SL history & news context.'
    }));
  }

  function renderTradesByStrategy(root, filtered, priceMap, rerender) {
    root.className = 'trades-list mode-stack';
    const systems = getSystems();
    for (const sys of systems) {
      if (ui.system !== 'ALL' && ui.system !== sys.code) continue;
      const list = sortTrades(filtered.filter((t) => t.systemCode === sys.code), priceMap);
      const sysMeta = SYSTEM_META[sys.code] ?? { pill: 'pill-muted' };
      const avg = list.length ? list.reduce((s, t) => s + getTradePnl(t, priceMap), 0) / list.length : null;
      const openCount = list.filter((t) => t.status === 'OPEN').length;
      const collapsed = ui.collapsedStrategies.has(sys.code) || list.length === 0;

      const body = !collapsed && list.length
        ? el('div', { className: 'strat-group-body' }, list.map((t) => buildTradeCard(t, priceMap, rerender)))
        : null;

      root.appendChild(el('section', { className: 'strat-group' }, [
        el('button', {
          type: 'button',
          className: 'strat-group-head',
          onClick: () => {
            if (!list.length) return;
            if (ui.collapsedStrategies.has(sys.code)) ui.collapsedStrategies.delete(sys.code);
            else ui.collapsedStrategies.add(sys.code);
            rerender();
          }
        }, [
          el('div', { className: 'strat-group-title' }, [
            el('span', { className: `pill ${sysMeta.pill}`, text: sys.label }),
            el('span', { text: sys.fullName || sys.label }),
            el('span', { className: 'strat-group-sub', text: `${openCount} open • ${list.length} total` })
          ]),
          el('div', { className: 'strat-group-meta mono' }, [
            avg != null && el('span', { className: pnlClass(avg), text: `Avg ${fmtPct(avg)}` }),
            el('span', { className: 'neu', text: list.length ? (collapsed ? '▾' : '▴') : '—' })
          ])
        ]),
        body
      ]));
    }
  }

  function renderTradesByCounter(root, filtered, conflictSyms, priceMap, rerender) {
    root.className = 'trades-list mode-stack';
    const bySym = new Map();
    for (const t of filtered) {
      if (!bySym.has(t.symbol)) bySym.set(t.symbol, []);
      bySym.get(t.symbol).push(t);
    }

    const groups = [...bySym.entries()].map(([symbol, list]) => {
      const sorted = list.sort((a, b) => SYSTEM_ORDER.indexOf(a.systemCode) - SYSTEM_ORDER.indexOf(b.systemCode));
      const net = sorted.reduce((s, t) => s + getTradePnl(t, priceMap), 0);
      const worst = Math.min(...sorted.map((t) => getTradePnl(t, priceMap)));
      const best = Math.max(...sorted.map((t) => getTradePnl(t, priceMap)));
      const newest = Math.max(...sorted.map((t) => t.closedAtMs ?? t.openedAtMs));
      const openLongs = sorted.filter((t) => t.status === 'OPEN' && t.direction === 'LONG_BIAS').length;
      const openShorts = sorted.filter((t) => t.status === 'OPEN' && t.direction === 'SHORT_BIAS').length;
      return { symbol, assetClass: sorted[0].assetClass, list: sorted, net, worst, best, newest, openLongs, openShorts };
    }).sort((a, b) => {
      if (ui.tradesSort === 'worst') return a.worst - b.worst;
      if (ui.tradesSort === 'best') return b.best - a.best;
      if (ui.tradesSort === 'symbol') return a.symbol.localeCompare(b.symbol);
      return b.newest - a.newest;
    });

    const grid = el('div', { className: 'counter-grid' });
    const now = Date.now();
    for (const g of groups) {
      const isConflict = conflictSyms.has(g.symbol);
      const price = priceMap.get(g.symbol) ?? 0;
      const hasNews = Array.isArray(ui.state?.news) && ui.state.news.some((n) => Array.isArray(n.symbols) && n.symbols.includes(g.symbol));

      grid.appendChild(el('article', { className: `counter-card${isConflict ? ' is-conflict' : ''}` }, [
        el('div', { className: 'counter-card-head' }, [
          el('div', { className: 'counter-card-id' }, [
            el('span', { className: 'trade-symbol', text: g.symbol }),
            el('span', { className: 'subtitle mono', text: fmtPrice(price) }),
            isConflict && el('span', { className: 'pill pill-amber', text: `CONFLICT ${g.openLongs}L/${g.openShorts}S` }),
            hasNews && el('span', { className: 'pill pill-sky', text: 'NEWS' })
          ]),
          el('div', { className: 'counter-card-net mono' }, [
            el('div', { className: pnlClass(g.net), style: { fontWeight: '800', fontSize: '13.5px' }, text: `Net ${fmtPct(g.net)}` }),
            el('div', { className: 'matrix-sub', text: `${g.list.length} trade${g.list.length === 1 ? '' : 's'}` })
          ])
        ]),
        ...g.list.map((t) => {
          const isOpen = t.status === 'OPEN';
          const isLong = t.direction === 'LONG_BIAS';
          const refP = isOpen ? price : t.exitPrice;
          const pnl = getTradePnl(t, priceMap);
          const rMult = getTradeR(t, Number(refP));
          const sysMeta = SYSTEM_META[t.systemCode] ?? { pill: 'pill-muted' };
          const expanded = ui.expandedTrades.has(t.id);
          return el('div', { className: 'counter-row' }, [
            el('div', { className: 'counter-row-top' }, [
              el('div', { className: 'counter-row-badges' }, [
                el('span', { className: `pill ${sysMeta.pill}`, text: systemLabel(t.systemCode) }),
                el('span', { className: `pill ${isLong ? 'pill-emerald' : 'pill-rose'}`, text: isLong ? 'LONG' : 'SHORT' }),
                statusBadge(t, refP)
              ]),
              el('div', { className: 'counter-row-pnl mono' }, [
                rMult != null && el('span', { className: `trade-r ${pnlClass(rMult)}`, text: fmtR(rMult) }),
                el('span', { className: pnlClass(pnl), style: { fontWeight: '800', fontSize: '13px' }, text: fmtPct(pnl) })
              ])
            ]),
            isOpen ? buildTpProgressStrip(t, refP) : el('div', { className: 'subtitle mono', text: `Entry ${fmtPrice(t.entryPrice)} → Exit ${fmtPrice(t.exitPrice)}` }),
            el('div', { className: 'trade-foot mono' }, [
              el('span', { text: isOpen ? `Open ${fmtDuration(now - t.openedAtMs)}` : `Held ${fmtDuration((t.closedAtMs ?? now) - t.openedAtMs)}` }),
              el('button', {
                type: 'button',
                className: 'btn-detail',
                text: expanded ? 'Hide ▴' : 'Details ▾',
                onClick: () => {
                  if (expanded) ui.expandedTrades.delete(t.id); else ui.expandedTrades.add(t.id);
                  rerender();
                }
              })
            ]),
            expanded && buildTradeDrawer(t, refP)
          ]);
        })
      ]));
    }
    root.appendChild(grid);
  }

  function renderTrades(scopedTrades, priceMap) {
    // Sync active chips, layout segmented toggle, and sort select
    document.querySelectorAll('[data-status]').forEach((c) => c.classList.toggle('active', c.dataset.status === ui.statusFilter));
    document.querySelectorAll('[data-layout]').forEach((c) => c.classList.toggle('active', c.dataset.layout === ui.tradesLayout));
    const sortEl = $('tradesSortSelect');
    if (sortEl && sortEl.value !== ui.tradesSort) sortEl.value = ui.tradesSort;

    const conflictSyms = getConflictSymbols(scopedTrades);
    const conflictBadge = $('conflictsChipCount');
    if (conflictBadge) {
      conflictBadge.textContent = `${conflictSyms.size}`;
      conflictBadge.classList.toggle('hidden', conflictSyms.size === 0);
    }

    const filtered = scopedTrades.filter((t) => {
      if (ui.statusFilter === 'ALL') return true;
      if (ui.statusFilter === 'OPEN') return t.status === 'OPEN';
      if (ui.statusFilter === 'RUNNERS') return t.status === 'OPEN' && isTp2HitOnOpen(t, priceMap.get(t.symbol));
      if (ui.statusFilter === 'CONFLICTS') return t.status === 'OPEN' && conflictSyms.has(t.symbol);
      return t.status !== 'OPEN';
    });

    const uniqueSyms = new Set(filtered.map((t) => t.symbol)).size;
    $('tradesCountLabel').textContent = `${filtered.length} trade${filtered.length === 1 ? '' : 's'} across ${uniqueSyms} counter${uniqueSyms === 1 ? '' : 's'}${conflictSyms.size ? ` • ${conflictSyms.size} split` : ''}`;

    const root = $('tradesList');
    clear(root);
    if (!filtered.length) {
      root.className = 'trades-list mode-stack';
      root.appendChild(el('div', { className: 'empty-state', text: 'No matching paper trades in this filter yet.' }));
      return;
    }

    const rerender = () => renderTrades(scopedTrades, priceMap);
    if (ui.tradesLayout === 'matrix') {
      renderTradesMatrix(root, filtered, conflictSyms, priceMap, rerender);
    } else if (ui.tradesLayout === 'strategy') {
      renderTradesByStrategy(root, filtered, priceMap, rerender);
    } else {
      renderTradesByCounter(root, filtered, conflictSyms, priceMap, rerender);
    }
  }

  function trendPill(dir) {
    const d = String(dir || 'NEUTRAL').toUpperCase();
    if (d.includes('BULL') || d === 'UP') return el('span', { className: 'pill pill-emerald', text: 'BULL' });
    if (d.includes('BEAR') || d === 'DOWN') return el('span', { className: 'pill pill-rose', text: 'BEAR' });
    return el('span', { className: 'pill pill-muted', text: 'FLAT' });
  }

  function regimePill(r) {
    if (r === 'BULL_TREND') return el('span', { className: 'pill pill-emerald', text: 'BULL' });
    if (r === 'BEAR_TREND') return el('span', { className: 'pill pill-rose', text: 'BEAR' });
    return el('span', { className: 'pill pill-muted', text: 'CHOP' });
  }

  function renderSignalsSummary(assets) {
    const root = $('signalsSummaryStrip');
    clear(root);
    let longs = 0, shorts = 0, waits = 0, bullReg = 0, bearReg = 0, chopReg = 0;
    for (const a of assets) {
      if (a.regime === 'BULL_TREND') bullReg++;
      else if (a.regime === 'BEAR_TREND') bearReg++;
      else chopReg++;
      for (const s of (a.systems ?? [])) {
        if (s.bias === 'LONG_BIAS') longs++;
        else if (s.bias === 'SHORT_BIAS') shorts++;
        else waits++;
      }
    }
    const cards = [
      { label: 'Active Longs', value: `${longs}`, sub: 'Triggered across S1–S4', cls: longs ? 'pos' : 'neu' },
      { label: 'Active Shorts', value: `${shorts}`, sub: 'Triggered across S1–S4', cls: shorts ? 'neg' : 'neu' },
      { label: 'Neutral / Wait', value: `${waits}`, sub: 'Blocked by gate rules', cls: 'neu' },
      { label: 'Market Regime', value: `${bullReg}B / ${bearReg}S`, sub: `${chopReg} ranging / chop`, cls: '' }
    ];
    for (const c of cards) {
      root.appendChild(el('div', { className: 'hero-card' }, [
        el('div', { className: 'hero-label', text: c.label }),
        el('div', { className: `hero-val mono ${c.cls}`, text: c.value }),
        el('div', { className: 'hero-sub', text: c.sub })
      ]));
    }
  }

  function sysSignalButton(symbol, entry) {
    if (!entry) return el('td', { className: 'neu', text: '—' });
    const score = `${Math.round(Number(entry.scorePct ?? 0))}%`;
    const isLong = entry.bias === 'LONG_BIAS';
    const isShort = entry.bias === 'SHORT_BIAS';
    const pillCls = isLong ? 'pill-emerald' : isShort ? 'pill-rose' : 'pill-muted';
    const txt = isLong ? `L ${score}` : isShort ? `S ${score}` : score;

    return el('td', {}, el('button', {
      type: 'button',
      className: 'pill-btn',
      title: 'Tap to see why this triggered or stayed neutral',
      onClick: () => {
        const cur = ui.inspectedSignal;
        ui.inspectedSignal = (cur && cur.symbol === symbol && cur.code === entry.code)
          ? null
          : { symbol, code: entry.code };
        renderScanner(getLivePriceMap());
      }
    }, el('span', { className: `pill ${pillCls} mono`, text: txt })));
  }

  function renderScanner(priceMap) {
    const marketAssets = filterByMarket(Array.isArray(ui.state?.assets) ? ui.state.assets : []);
    renderSignalsSummary(marketAssets);

    const q = ui.search.trim().toLowerCase();
    const assets = marketAssets.filter((a) => !q || a.symbol.toLowerCase().includes(q) || String(a.name || '').toLowerCase().includes(q));

    $('scannerCountLabel').textContent = `${assets.length} asset${assets.length === 1 ? '' : 's'} • Tap any S1–S4 pill to see trigger / block reason`;
    const body = $('scannerBody');
    clear(body);

    if (!assets.length) {
      body.appendChild(el('tr', {}, el('td', { colspan: '12', className: 'neu', style: { textAlign: 'center', padding: '20px' }, text: 'No scanner rows to display yet.' })));
      return;
    }

    for (const a of assets) {
      const byCode = new Map((a.systems ?? []).map((s) => [s.code, s]));
      const hasLive = ui.livePrices.has(a.symbol);
      const deriv = a.derivatives;
      const fr = deriv?.fundingRatePct;
      const oiChg = deriv?.oiChange24hPct;
      const frCls = fr == null ? 'neu' : fr >= 0.03 ? 'warn' : fr <= -0.02 ? 'pos' : 'neu';
      const oiCls = oiChg == null ? 'neu' : oiChg >= 5 ? 'pos' : oiChg <= -5 ? 'neg' : 'neu';
      body.appendChild(el('tr', {}, [
        el('td', { className: 'sticky-col' }, [
          el('div', { className: 'asset-sym-row' }, [
            el('span', { className: 'asset-sym', text: a.symbol }),
            hasLive && el('span', { className: 'asset-live-dot', title: 'Live price ticking' })
          ]),
          el('span', { className: 'asset-name', text: `${a.name} • ${a.assetClass === 'CRYPTO' ? 'Crypto' : 'US Stock'}` })
        ]),
        el('td', { className: 'num mono', text: fmtPrice(priceMap.get(a.symbol) ?? a.price) }),
        el('td', { className: `num mono ${frCls}`, text: fr != null ? `${fr > 0 ? '+' : ''}${fr.toFixed(4)}%` : '—' }),
        el('td', { className: `num mono ${oiCls}`, text: oiChg != null ? `${oiChg > 0 ? '+' : ''}${oiChg.toFixed(2)}%` : '—' }),
        el('td', {}, regimePill(a.regime)),
        el('td', {}, trendPill(a.trend1d)),
        el('td', {}, trendPill(a.trend4h)),
        el('td', {}, trendPill(a.trend1h)),
        sysSignalButton(a.symbol, byCode.get('S1_INST')),
        sysSignalButton(a.symbol, byCode.get('S2_VWAP')),
        sysSignalButton(a.symbol, byCode.get('S3_TREND')),
        sysSignalButton(a.symbol, byCode.get('S4_SCORE'))
      ]));

      if (ui.inspectedSignal && ui.inspectedSignal.symbol === a.symbol) {
        const entry = byCode.get(ui.inspectedSignal.code);
        if (entry) {
          const isWait = entry.bias === 'WAIT';
          const detailText = isWait
            ? (entry.blockReason || 'Failed one or more mandatory entry gates (trigger, trend, orderflow, or R:R ≥ 1.5). Will populate exact gate reason on next scan.')
            : (entry.reason || 'All mandatory gates passed and R:R ≥ 1.5.');
          body.appendChild(el('tr', { className: 'scanner-explain-row' }, [
            el('td', { colspan: '12' }, [
              el('strong', { text: `${a.symbol} • ${systemLabel(entry.code)} (${Math.round(Number(entry.scorePct ?? 0))}% — ${isWait ? 'NEUTRAL / BLOCKED' : entry.bias.replace('_BIAS', '')}): ` }),
              el('span', { text: detailText })
            ])
          ]));
        }
      }
    }
  }

  function sanitizeUrl(url) {
    if (typeof url !== 'string') return '';
    return /^https?:\/\//i.test(url.trim()) ? url.trim() : '';
  }

  function getLiveMacroStatus() {
    const now = Date.now();
    const events = Array.isArray(ui.state?.macro?.upcomingEvents) && ui.state.macro.upcomingEvents.length
      ? ui.state.macro.upcomingEvents
      : MACRO_FALLBACK;
    const HALF = 30 * 60_000;
    const activeEvent = events.find((e) => Math.abs(now - Number(e.timestampMs)) <= HALF) || null;
    const upcomingEvents = events
      .filter((e) => Number(e.timestampMs) + HALF >= now)
      .slice(0, 6)
      .map((e) => ({ ...e, hoursAway: (Number(e.timestampMs) - now) / 3600_000 }));
    return { inPauseWindow: Boolean(activeEvent), activeEvent, nextEvent: upcomingEvents[0] || null, upcomingEvents };
  }

  function fmtCountdown(ms) {
    const diff = Number(ms) - Date.now();
    if (Math.abs(diff) <= 30 * 60_000) return 'NOW (±30m)';
    if (diff < 0) return 'Passed';
    const hrs = Math.floor(diff / 3600_000);
    if (hrs < 24) return `in ${hrs}h ${Math.floor((diff % 3600_000) / 60_000)}m`;
    const days = Math.floor(hrs / 24);
    return `in ${days}d ${hrs % 24}h`;
  }

  function renderEventCountdownStrip(macro) {
    const strip = $('eventCountdownStrip');
    if (!strip) return;
    clear(strip);

    if (macro.nextEvent) {
      const ev = macro.nextEvent;
      const urgent = ev.hoursAway <= 24;
      strip.appendChild(el('div', { className: `event-chip${urgent ? ' urgent' : ''}` }, [
        el('span', { className: `pill ${ev.type === 'FOMC' ? 'pill-orchid' : 'pill-amber'}`, text: ev.type }),
        el('strong', { text: ev.label }),
        el('span', { className: 'mono', text: fmtCountdown(ev.timestampMs) })
      ]));
    }

    const earnings = Array.isArray(ui.state?.upcomingEarnings) ? ui.state.upcomingEarnings : [];
    const topEarn = earnings
      .filter((e) => e.daysAway >= -0.5)
      .sort((a, b) => (a.affectsOpen === b.affectsOpen ? a.timestampMs - b.timestampMs : (a.affectsOpen ? -1 : 1)))
      .slice(0, 3);
    for (const e of topEarn) {
      strip.appendChild(el('div', { className: `event-chip${e.affectsOpen ? ' open-hit' : ''}` }, [
        el('span', { className: `pill ${e.affectsOpen ? 'pill-sky' : 'pill-muted'}`, text: e.affectsOpen ? 'OPEN EARN' : 'EARN' }),
        el('strong', { text: e.symbol }),
        el('span', { className: 'mono', text: `${e.utcDate} (${fmtCountdown(e.timestampMs)})` })
      ]));
    }
    if (!strip.childNodes.length) {
      strip.appendChild(el('div', { className: 'event-chip', text: 'No upcoming scheduled macro/earnings alerts' }));
    }
  }

  function renderNews() {
    const macro = getLiveMacroStatus();
    const allNews = Array.isArray(ui.state?.news) ? ui.state.news : [];
    const earnings = Array.isArray(ui.state?.upcomingEarnings) ? ui.state.upcomingEarnings : [];
    const openSymbols = new Set((ui.state?.trades || []).filter((t) => t.status === 'OPEN').map((t) => t.symbol));
    const marketSymbols = new Set(filterByMarket(ui.state?.assets || []).map((a) => a.symbol));

    // Summary KPI strip
    const sumRoot = $('newsSummaryStrip');
    clear(sumRoot);
    const highCount = allNews.filter((n) => n.severity === 'HIGH').length;
    const openHits = allNews.filter((n) => n.affectsOpen).length;
    const openEarn = earnings.filter((e) => e.affectsOpen).length;
    const cards = [
      { label: 'High-Impact News', value: `${highCount}`, sub: `${allNews.length} total tracked headlines`, cls: highCount ? 'warn' : 'neu' },
      { label: 'Open Position Hits', value: `${openHits}`, sub: `${openSymbols.size} symbols currently open`, cls: openHits ? 'pos' : 'neu' },
      { label: 'Next Macro Event', value: macro.nextEvent ? macro.nextEvent.type : '—', sub: macro.nextEvent ? fmtCountdown(macro.nextEvent.timestampMs) : 'Schedule pending', cls: macro.inPauseWindow ? 'neg' : '' },
      { label: 'Upcoming Earnings', value: `${earnings.length}`, sub: openEarn ? `${openEarn} affect open stock trades` : 'Tracked US stocks', cls: openEarn ? 'warn' : 'neu' }
    ];
    for (const c of cards) {
      sumRoot.appendChild(el('div', { className: 'hero-card' }, [
        el('div', { className: 'hero-label', text: c.label }),
        el('div', { className: `hero-val mono ${c.cls}`, text: c.value }),
        el('div', { className: 'hero-sub', text: c.sub })
      ]));
    }

    // Macro Schedule List
    const macroList = $('macroScheduleList');
    clear(macroList);
    for (const ev of macro.upcomingEvents.slice(0, 6)) {
      macroList.appendChild(el('div', { className: 'event-row' }, [
        el('div', { className: 'event-row-left' }, [
          el('span', { className: `pill ${ev.type === 'FOMC' ? 'pill-orchid' : 'pill-amber'}`, text: ev.type }),
          el('div', {}, [
            el('span', { className: 'event-row-label', text: ev.label }),
            el('span', { className: 'event-row-meta mono', text: `${ev.utcIso.slice(0, 16).replace('T', ' ')} UTC • ${ev.note || ''}` })
          ])
        ]),
        el('div', { className: `event-row-right mono ${ev.hoursAway <= 24 ? 'warn' : 'neu'}`, text: fmtCountdown(ev.timestampMs) })
      ]));
    }

    // Earnings Schedule List
    const earnList = $('earningsScheduleList');
    clear(earnList);
    const shownEarn = earnings.slice(0, 6);
    if (!shownEarn.length) {
      earnList.appendChild(el('div', { className: 'neu', style: { fontSize: '12px', padding: '8px' }, text: 'Earnings dates load automatically on the next cloud scan.' }));
    } else {
      for (const e of shownEarn) {
        earnList.appendChild(el('div', { className: 'event-row' }, [
          el('div', { className: 'event-row-left' }, [
            el('span', { className: `pill ${e.affectsOpen ? 'pill-sky' : 'pill-muted'}`, text: e.affectsOpen ? 'OPEN' : 'STOCK' }),
            el('div', {}, [
              el('span', { className: 'event-row-label', text: `${e.symbol}${e.exchange ? ` (${e.exchange})` : ''}` }),
              el('span', { className: 'event-row-meta mono', text: e.utcDate })
            ])
          ]),
          el('div', { className: `event-row-right mono ${e.daysAway <= 7 ? 'warn' : 'neu'}`, text: fmtCountdown(e.timestampMs) })
        ]));
      }
    }

    // Filtered News Feed
    const filtered = allNews.filter((n) => {
      if (ui.market !== 'ALL') {
        const syms = Array.isArray(n.symbols) ? n.symbols : [];
        const isMacro = Array.isArray(n.tags) && n.tags.includes('MACRO');
        if (!isMacro && syms.length && !syms.some((s) => marketSymbols.has(s))) return false;
      }
      if (ui.newsFilter === 'OPEN') return Boolean(n.affectsOpen);
      if (ui.newsFilter === 'HIGH') return n.severity === 'HIGH';
      if (ui.newsFilter === 'MACRO') return Array.isArray(n.tags) && n.tags.includes('MACRO');
      if (ui.newsFilter === 'EARNINGS') return Array.isArray(n.tags) && n.tags.includes('EARNINGS');
      if (ui.newsFilter === 'SEC') return Array.isArray(n.tags) && (n.tags.includes('SECURITY') || n.tags.includes('REGULATORY'));
      return true;
    });

    $('newsCountLabel').textContent = `${filtered.length} headline${filtered.length === 1 ? '' : 's'} shown • Observe & tag only (never blocks S1–S4)`;
    const feed = $('newsFeedList');
    clear(feed);
    if (!filtered.length) {
      feed.appendChild(el('div', { className: 'empty-state', text: allNews.length ? 'No headlines match this filter.' : 'Free RSS headlines populate on the next cloud scan (tap Refresh after Actions runs).' }));
      return;
    }

    for (const n of filtered) {
      const safeUrl = sanitizeUrl(n.url);
      const badges = [];
      if (n.affectsOpen) badges.push(el('span', { className: 'pill pill-sky', text: 'OPEN POS' }));
      if (n.severity === 'HIGH') badges.push(el('span', { className: 'pill pill-amber', text: 'HIGH' }));
      for (const tg of (n.tags || []).slice(0, 3)) {
        const [cls, lbl] = NEWS_TAG_META[tg] ?? ['pill-muted', tg];
        badges.push(el('span', { className: `pill ${cls}`, text: lbl }));
      }
      for (const sym of (n.symbols || []).slice(0, 3)) {
        badges.push(el('span', { className: 'pill pill-gold mono', text: sym }));
      }
      feed.appendChild(el('article', { className: `news-card${n.affectsOpen ? ' is-open-pos' : n.severity === 'HIGH' ? ' is-high' : ''}` }, [
        el('div', { className: 'news-card-badges' }, badges),
        safeUrl
          ? el('a', { className: 'news-title-link', href: safeUrl, target: '_blank', rel: 'noopener noreferrer', text: `${n.title} ↗` })
          : el('div', { className: 'news-title-link', text: n.title }),
        el('div', { className: 'news-foot mono' }, [
          el('span', { text: n.source || 'News Feed' }),
          el('span', { text: fmtRelative(n.publishedAtMs) })
        ])
      ]));
    }
  }

  function renderAll() {
    if (!ui.state) return;
    renderHeader();
    const priceMap = getLivePriceMap();
    const btc = getBtcBenchmark(priceMap);
    const marketTrades = filterByMarket(Array.isArray(ui.state.trades) ? ui.state.trades : []);
    const scopedTrades = ui.system === 'ALL' ? marketTrades : marketTrades.filter((t) => t.systemCode === ui.system);

    if (ui.view === 'performance') {
      renderHero(marketTrades, priceMap, btc);
      renderLeaderboard(marketTrades, priceMap);
      renderEquityChart(marketTrades, priceMap, btc);
      renderAudit(scopedTrades, priceMap, btc);
      renderBreakdowns(scopedTrades, priceMap, btc);
    } else if (ui.view === 'trades') {
      renderTrades(scopedTrades, priceMap);
    } else if (ui.view === 'signals') {
      renderScanner(priceMap);
    } else {
      renderNews();
    }
  }

  function scheduleLiveRender() {
    ui.uiDirty = true;
    if (ui.renderTimer) return;
    ui.renderTimer = setTimeout(() => {
      ui.renderTimer = null;
      if (ui.uiDirty) { ui.uiDirty = false; renderAll(); }
    }, 1000);
  }

  function setFeedMode(mode) {
    if (ui.feedMode !== mode) { ui.feedMode = mode; renderHeader(); }
  }

  function stopRestPolling() {
    if (ui.pollTimer) { clearInterval(ui.pollTimer); ui.pollTimer = null; }
  }

  async function pollCryptoRest(symbols) {
    if (!symbols.length) return;
    const param = encodeURIComponent(JSON.stringify(symbols));
    for (const base of ['https://api.binance.com', 'https://api.binance.us']) {
      try {
        const res = await fetch(`${base}/api/v3/ticker/price?symbols=${param}`);
        if (!res.ok) continue;
        const rows = await res.json();
        if (Array.isArray(rows) && rows.length) {
          const now = Date.now();
          for (const r of rows) {
            const p = Number(r.price);
            if (r.symbol && Number.isFinite(p) && p > 0) ui.livePrices.set(r.symbol, { price: p, ts: now });
          }
          setFeedMode('POLL');
          scheduleLiveRender();
          return;
        }
      } catch {}
    }
  }

  function startRestPolling(symbols) {
    if (ui.pollTimer) return;
    pollCryptoRest(symbols);
    ui.pollTimer = setInterval(() => { if (!document.hidden) pollCryptoRest(symbols); }, 5000);
  }

  function connectLiveCryptoFeed() {
    const symbols = (Array.isArray(ui.state?.assets) ? ui.state.assets : [])
      .filter((a) => a.assetClass === 'CRYPTO' && typeof a.symbol === 'string')
      .map((a) => a.symbol.toUpperCase()).sort();
    if (!symbols.length) return;
    const key = symbols.join(',');
    if (ui.ws && ui.wsKey === key && (ui.ws.readyState === WebSocket.OPEN || ui.ws.readyState === WebSocket.CONNECTING)) return;
    if (ui.ws) { try { ui.ws.close(); } catch {} ui.ws = null; }
    ui.wsKey = key;

    const streams = symbols.map((s) => `${s.toLowerCase()}@miniTicker`).join('/');
    const wsUrls = [`wss://stream.binance.com:9443/stream?streams=${streams}`, `wss://stream.binance.us:9443/stream?streams=${streams}`];
    let idx = 0;
    const tryConnect = () => {
      if (idx >= wsUrls.length) { startRestPolling(symbols); return; }
      let opened = false;
      try {
        const ws = new WebSocket(wsUrls[idx++]);
        ui.ws = ws;
        ws.addEventListener('open', () => { opened = true; stopRestPolling(); setFeedMode('WS'); });
        ws.addEventListener('message', (evt) => {
          try {
            const msg = JSON.parse(evt.data);
            const d = msg?.data ?? msg;
            const sym = d?.s, price = Number(d?.c);
            if (sym && Number.isFinite(price) && price > 0) {
              ui.livePrices.set(sym, { price, ts: Date.now() });
              if (!document.hidden) scheduleLiveRender();
            }
          } catch {}
        });
        ws.addEventListener('close', () => {
          if (ui.ws !== ws) return;
          if (!opened) tryConnect();
          else { setFeedMode('OFF'); startRestPolling(symbols); setTimeout(() => connectLiveCryptoFeed(), 15_000); }
        });
        ws.addEventListener('error', () => { try { ws.close(); } catch {} });
      } catch { tryConnect(); }
    };
    tryConnect();
  }

  async function loadState() {
    const btn = $('refreshBtn');
    const errEl = $('bannerError');
    btn.disabled = true;
    btn.textContent = 'Loading…';
    errEl.classList.add('hidden');
    try {
      const res = await fetch(`./data/state.json?t=${Date.now()}`, { cache: 'no-store' });
      if (!res.ok) throw new Error(`HTTP ${res.status}`);
      const json = await res.json();
      if (!json || typeof json !== 'object') throw new Error('Invalid JSON state');
      ui.state = json;
      renderAll();
      connectLiveCryptoFeed();
    } catch (err) {
      errEl.textContent = `Could not load ./data/state.json (${err.message}).`;
      errEl.classList.remove('hidden');
    } finally {
      btn.disabled = false;
      btn.textContent = 'Refresh';
    }
  }

  // Event bindings
  $('refreshBtn').addEventListener('click', loadState);
  const clearSys = () => { ui.system = 'ALL'; renderAll(); };
  $('clearSystemBtn').addEventListener('click', clearSys);
  $('clearSystemBtnTrades').addEventListener('click', clearSys);

  document.querySelectorAll('.view-tab').forEach((btn) => {
    btn.addEventListener('click', () => {
      ui.view = btn.dataset.view;
      try { localStorage.setItem('qp_view', ui.view); } catch {}
      renderAll();
    });
  });

  document.querySelectorAll('.tab').forEach((btn) => {
    btn.addEventListener('click', () => { ui.market = btn.dataset.market; renderAll(); });
  });

  document.querySelectorAll('[data-status]').forEach((btn) => {
    btn.addEventListener('click', () => {
      ui.statusFilter = btn.dataset.status;
      if (ui.state) {
        const pm = getLivePriceMap();
        const mt = filterByMarket(Array.isArray(ui.state.trades) ? ui.state.trades : []);
        renderTrades(ui.system === 'ALL' ? mt : mt.filter((t) => t.systemCode === ui.system), pm);
      }
    });
  });

  document.querySelectorAll('[data-layout]').forEach((btn) => {
    btn.addEventListener('click', () => {
      ui.tradesLayout = btn.dataset.layout;
      try { localStorage.setItem('qp_trades_layout', ui.tradesLayout); } catch {}
      if (ui.state) {
        const pm = getLivePriceMap();
        const mt = filterByMarket(Array.isArray(ui.state.trades) ? ui.state.trades : []);
        renderTrades(ui.system === 'ALL' ? mt : mt.filter((t) => t.systemCode === ui.system), pm);
      }
    });
  });

  const sortSelect = $('tradesSortSelect');
  if (sortSelect) {
    sortSelect.addEventListener('change', (e) => {
      ui.tradesSort = e.target.value;
      if (ui.state) {
        const pm = getLivePriceMap();
        const mt = filterByMarket(Array.isArray(ui.state.trades) ? ui.state.trades : []);
        renderTrades(ui.system === 'ALL' ? mt : mt.filter((t) => t.systemCode === ui.system), pm);
      }
    });
  }

  document.querySelectorAll('[data-breakdown]').forEach((btn) => {
    btn.addEventListener('click', () => {
      ui.breakdown = btn.dataset.breakdown;
      document.querySelectorAll('[data-breakdown]').forEach((c) => c.classList.toggle('active', c === btn));
      if (ui.state) {
        const pm = getLivePriceMap();
        const mt = filterByMarket(Array.isArray(ui.state.trades) ? ui.state.trades : []);
        renderBreakdowns(ui.system === 'ALL' ? mt : mt.filter((t) => t.systemCode === ui.system), pm, getBtcBenchmark(pm));
      }
    });
  });

  document.querySelectorAll('[data-combo-window]').forEach((btn) => {
    btn.addEventListener('click', () => {
      ui.comboWindow = btn.dataset.comboWindow;
      if (ui.state) {
        const pm = getLivePriceMap();
        const mt = filterByMarket(Array.isArray(ui.state.trades) ? ui.state.trades : []);
        renderBreakdowns(ui.system === 'ALL' ? mt : mt.filter((t) => t.systemCode === ui.system), pm, getBtcBenchmark(pm));
      }
    });
  });

  document.querySelectorAll('[data-combo-metric]').forEach((btn) => {
    btn.addEventListener('click', () => {
      ui.comboMetric = btn.dataset.comboMetric;
      if (ui.state) {
        const pm = getLivePriceMap();
        const mt = filterByMarket(Array.isArray(ui.state.trades) ? ui.state.trades : []);
        renderBreakdowns(ui.system === 'ALL' ? mt : mt.filter((t) => t.systemCode === ui.system), pm, getBtcBenchmark(pm));
      }
    });
  });

  document.querySelectorAll('[data-news]').forEach((btn) => {
    btn.addEventListener('click', () => {
      ui.newsFilter = btn.dataset.news;
      document.querySelectorAll('[data-news]').forEach((c) => c.classList.toggle('active', c === btn));
      if (ui.state) renderNews();
    });
  });

  $('searchInput').addEventListener('input', (e) => {
    ui.search = e.target.value;
    renderScanner(getLivePriceMap());
  });

  // ===== WATCHLIST SETTINGS MODAL =====
  const GH_OWNER = 'askari2222';
  const GH_REPO = 'Quantpulse';
  const GH_BRANCH = 'main';
  const GH_WATCHLIST_PATH = 'web-tracker/docs/data/watchlist.json';
  const GH_TOKEN_STORAGE_KEY = 'qp_gh_token';

  function cloneWatchlist(wl) {
    return {
      crypto: (Array.isArray(wl?.crypto) ? wl.crypto : []).map((x) => ({ symbol: x.symbol, name: x.name })),
      stocks: (Array.isArray(wl?.stocks) ? wl.stocks : []).map((x) => ({ symbol: x.symbol, name: x.name }))
    };
  }

  function serializeWatchlist(wl) {
    return JSON.stringify({
      crypto: wl.crypto.map((x) => ({ symbol: x.symbol, name: x.name })),
      stocks: wl.stocks.map((x) => ({ symbol: x.symbol, name: x.name }))
    }, null, 2) + '\n';
  }

  function normalizeCryptoSymbol(raw) {
    const cleaned = String(raw || '').trim().toUpperCase().replace(/[^A-Z0-9]/g, '');
    if (!cleaned || cleaned.length < 2 || cleaned.length > 20) return null;
    if (/(USDT|USDC|BUSD|USD)$/.test(cleaned)) return cleaned;
    return `${cleaned}USDT`;
  }

  function normalizeStockSymbol(raw) {
    const cleaned = String(raw || '').trim().toUpperCase().replace(/[^A-Z0-9.\-]/g, '');
    if (!cleaned || !/^[A-Z][A-Z0-9.\-]{0,9}$/.test(cleaned)) return null;
    return cleaned;
  }

  function isWatchlistDirty() {
    return serializeWatchlist(ui.watchlistDraft) !== serializeWatchlist(ui.watchlistSaved);
  }

  function showSettingsStatus(message, kind = 'info') {
    const box = $('settingsStatus');
    if (!box) return;
    box.className = `settings-status is-${kind}`;
    box.textContent = message;
  }

  function clearSettingsStatus() {
    const box = $('settingsStatus');
    if (!box) return;
    box.className = 'settings-status hidden';
    box.textContent = '';
  }

  function buildWatchlistFallbackFromState() {
    const assets = Array.isArray(ui.state?.assets) ? ui.state.assets : [];
    const crypto = [];
    const stocks = [];
    for (const a of assets) {
      if (a.assetClass === 'CRYPTO') crypto.push({ symbol: a.symbol, name: a.name || a.symbol });
      else stocks.push({ symbol: a.symbol, name: a.name || a.symbol });
    }
    return { crypto, stocks };
  }

  async function loadWatchlist() {
    try {
      const res = await fetch(`./data/watchlist.json?t=${Date.now()}`, { cache: 'no-store' });
      if (!res.ok) throw new Error(`HTTP ${res.status}`);
      const json = await res.json();
      const parsed = {
        crypto: Array.isArray(json?.crypto)
          ? json.crypto.map((x) => ({
              symbol: normalizeCryptoSymbol(typeof x === 'string' ? x : x?.symbol),
              name: (typeof x === 'object' && x?.name ? String(x.name).trim() : '')
            })).filter((x) => x.symbol).map((x) => ({ symbol: x.symbol, name: x.name || x.symbol.replace(/(USDT|USDC|BUSD|USD)$/, '') }))
          : [],
        stocks: Array.isArray(json?.stocks)
          ? json.stocks.map((x) => ({
              symbol: normalizeStockSymbol(typeof x === 'string' ? x : x?.symbol),
              name: (typeof x === 'object' && x?.name ? String(x.name).trim() : '')
            })).filter((x) => x.symbol).map((x) => ({ symbol: x.symbol, name: x.name || x.symbol }))
          : []
      };
      if (!parsed.crypto.length && !parsed.stocks.length) throw new Error('Empty watchlist');
      ui.watchlistSaved = cloneWatchlist(parsed);
      ui.watchlistDraft = cloneWatchlist(parsed);
      ui.watchlistLoaded = true;
    } catch {
      const fb = buildWatchlistFallbackFromState();
      ui.watchlistSaved = cloneWatchlist(fb);
      ui.watchlistDraft = cloneWatchlist(fb);
      ui.watchlistLoaded = fb.crypto.length > 0 || fb.stocks.length > 0;
    }
  }

  function renderWatchlistGroup(containerId, countId, list, savedList, kind) {
    const root = $(containerId);
    const badge = $(countId);
    if (!root || !badge) return;
    badge.textContent = String(list.length);
    const savedSyms = new Set(savedList.map((x) => x.symbol));
    root.textContent = '';

    if (!list.length) {
      root.appendChild(el('span', { className: 'settings-hint', text: 'None added yet.' }));
      return;
    }

    for (const item of list) {
      const isNew = !savedSyms.has(item.symbol);
      root.appendChild(el('span', {
        className: `watchlist-chip${isNew ? ' is-new' : ''}`,
        title: item.name && item.name !== item.symbol ? `${item.symbol} — ${item.name}` : item.symbol
      }, [
        el('span', { className: 'watchlist-chip-sym mono', text: item.symbol }),
        item.name && item.name !== item.symbol && el('span', { className: 'watchlist-chip-name', text: item.name }),
        el('button', {
          type: 'button',
          className: 'watchlist-chip-del',
          'aria-label': `Remove ${item.symbol}`,
          text: '×',
          onClick: () => {
            if (list.length <= 1) {
              showSettingsStatus(`Keep at least 1 ${kind === 'crypto' ? 'crypto pair' : 'US stock'} in the watchlist.`, 'err');
              return;
            }
            ui.watchlistDraft[kind] = ui.watchlistDraft[kind].filter((x) => x.symbol !== item.symbol);
            clearSettingsStatus();
            renderSettingsModal();
          }
        })
      ]));
    }
  }

  function renderSettingsModal() {
    renderWatchlistGroup('cryptoWatchlistChips', 'cryptoCountBadge', ui.watchlistDraft.crypto, ui.watchlistSaved.crypto, 'crypto');
    renderWatchlistGroup('stockWatchlistChips', 'stockCountBadge', ui.watchlistDraft.stocks, ui.watchlistSaved.stocks, 'stocks');
    const dirtyBadge = $('watchlistDirtyBadge');
    if (dirtyBadge) dirtyBadge.classList.toggle('hidden', !isWatchlistDirty());
    const clearBtn = $('clearTokenBtn');
    const tokenInput = $('ghTokenInput');
    let savedToken = '';
    try { savedToken = localStorage.getItem(GH_TOKEN_STORAGE_KEY) || ''; } catch {}
    if (clearBtn) clearBtn.classList.toggle('hidden', !savedToken && !(tokenInput?.value || '').trim());
  }

  async function openSettingsModal() {
    const modal = $('settingsModal');
    if (!modal) return;
    ui.settingsOpen = true;
    modal.classList.remove('hidden');
    clearSettingsStatus();

    const tokenInput = $('ghTokenInput');
    if (tokenInput) {
      try { tokenInput.value = localStorage.getItem(GH_TOKEN_STORAGE_KEY) || ''; } catch {}
    }

    if (!ui.watchlistLoaded || !isWatchlistDirty()) {
      await loadWatchlist();
    }
    renderSettingsModal();
    $('cryptoSymbolInput')?.focus();
  }

  function closeSettingsModal() {
    const modal = $('settingsModal');
    if (!modal) return;
    ui.settingsOpen = false;
    modal.classList.add('hidden');
    $('settingsBtn')?.focus();
  }

  function utf8ToBase64(str) {
    const bytes = new TextEncoder().encode(str);
    let binary = '';
    for (let i = 0; i < bytes.length; i++) binary += String.fromCharCode(bytes[i]);
    return btoa(binary);
  }

  async function saveWatchlistToGitHub() {
    const tokenInput = $('ghTokenInput');
    const saveBtn = $('saveToGithubBtn');
    const token = (tokenInput?.value || '').trim();
    if (!token) {
      showSettingsStatus('Paste a GitHub Fine-Grained Token (Contents: Read and write on Quantpulse) first, or use "Copy watchlist.json" + "Open on GitHub ↗".', 'err');
      tokenInput?.focus();
      return;
    }
    if (!ui.watchlistDraft.crypto.length || !ui.watchlistDraft.stocks.length) {
      showSettingsStatus('Both Crypto and US Stocks lists must have at least 1 symbol.', 'err');
      return;
    }

    try { localStorage.setItem(GH_TOKEN_STORAGE_KEY, token); } catch {}
    if (saveBtn) { saveBtn.disabled = true; saveBtn.textContent = 'Saving…'; }
    showSettingsStatus('Updating web-tracker/docs/data/watchlist.json on GitHub…', 'info');

    const apiUrl = `https://api.github.com/repos/${GH_OWNER}/${GH_REPO}/contents/${GH_WATCHLIST_PATH}`;
    const headers = {
      Accept: 'application/vnd.github+json',
      Authorization: `Bearer ${token}`,
      'X-GitHub-Api-Version': '2022-11-28',
      'Content-Type': 'application/json'
    };

    try {
      let existingSha = undefined;
      const getRes = await fetch(`${apiUrl}?ref=${encodeURIComponent(GH_BRANCH)}&t=${Date.now()}`, {
        method: 'GET',
        headers,
        cache: 'no-store'
      });
      if (getRes.ok) {
        const meta = await getRes.json();
        existingSha = meta?.sha;
      } else if (getRes.status === 401 || getRes.status === 403) {
        throw new Error(`Token rejected (HTTP ${getRes.status}). Make sure it has "Contents: Read and write" access to ${GH_OWNER}/${GH_REPO}.`);
      } else if (getRes.status !== 404) {
        throw new Error(`Could not read existing watchlist (HTTP ${getRes.status}).`);
      }

      const content = serializeWatchlist(ui.watchlistDraft);
      const body = {
        message: `chore: update QuantPulse watchlist (${ui.watchlistDraft.crypto.length} crypto, ${ui.watchlistDraft.stocks.length} stocks)`,
        content: utf8ToBase64(content),
        branch: GH_BRANCH
      };
      if (existingSha) body.sha = existingSha;

      const putRes = await fetch(apiUrl, {
        method: 'PUT',
        headers,
        body: JSON.stringify(body)
      });

      if (!putRes.ok) {
        let detail = '';
        try {
          const errJson = await putRes.json();
          if (errJson?.message) detail = ` — ${errJson.message}`;
        } catch {}
        throw new Error(`Save failed (HTTP ${putRes.status})${detail}`);
      }

      ui.watchlistSaved = cloneWatchlist(ui.watchlistDraft);
      ui.watchlistLoaded = true;
      renderSettingsModal();
      showSettingsStatus('Saved to GitHub! A fresh scan & page deploy will start automatically in ~1–2 minutes.', 'ok');
    } catch (err) {
      showSettingsStatus(err?.message || 'Failed to save watchlist to GitHub.', 'err');
    } finally {
      if (saveBtn) { saveBtn.disabled = false; saveBtn.textContent = 'Save to GitHub'; }
    }
  }

  async function copyWatchlistJson() {
    const text = serializeWatchlist(ui.watchlistDraft);
    try {
      if (navigator.clipboard && navigator.clipboard.writeText) {
        await navigator.clipboard.writeText(text);
        showSettingsStatus('Copied watchlist.json to clipboard. Click "Open on GitHub ↗", paste, and commit.', 'ok');
        return;
      }
      throw new Error('Clipboard unavailable');
    } catch {
      const ta = document.createElement('textarea');
      ta.value = text;
      ta.style.position = 'fixed';
      ta.style.opacity = '0';
      document.body.appendChild(ta);
      ta.select();
      try {
        document.execCommand('copy');
        showSettingsStatus('Copied watchlist.json to clipboard. Click "Open on GitHub ↗", paste, and commit.', 'ok');
      } catch {
        showSettingsStatus('Could not copy automatically. Please check browser clipboard permissions.', 'err');
      } finally {
        document.body.removeChild(ta);
      }
    }
  }

  $('settingsBtn')?.addEventListener('click', openSettingsModal);
  $('settingsCloseBtn')?.addEventListener('click', closeSettingsModal);
  $('settingsModal')?.addEventListener('click', (e) => {
    if (e.target === $('settingsModal')) closeSettingsModal();
  });
  document.addEventListener('keydown', (e) => {
    if (e.key === 'Escape' && ui.settingsOpen) closeSettingsModal();
  });

  $('addCryptoForm')?.addEventListener('submit', (e) => {
    e.preventDefault();
    const symEl = $('cryptoSymbolInput');
    const nameEl = $('cryptoNameInput');
    const symbol = normalizeCryptoSymbol(symEl?.value);
    if (!symbol) {
      showSettingsStatus('Enter a valid crypto symbol (e.g. DOGE, SUI, or AVAXUSDT).', 'err');
      return;
    }
    if (ui.watchlistDraft.crypto.some((x) => x.symbol === symbol)) {
      showSettingsStatus(`${symbol} is already in your crypto watchlist.`, 'err');
      return;
    }
    const name = (nameEl?.value || '').trim().slice(0, 40) || symbol.replace(/(USDT|USDC|BUSD|USD)$/, '');
    ui.watchlistDraft.crypto.push({ symbol, name });
    if (symEl) symEl.value = '';
    if (nameEl) nameEl.value = '';
    showSettingsStatus(`Added ${symbol} to draft. Save to GitHub or copy JSON to apply.`, 'info');
    renderSettingsModal();
  });

  $('addStockForm')?.addEventListener('submit', (e) => {
    e.preventDefault();
    const symEl = $('stockSymbolInput');
    const nameEl = $('stockNameInput');
    const symbol = normalizeStockSymbol(symEl?.value);
    if (!symbol) {
      showSettingsStatus('Enter a valid US stock ticker (e.g. GOOGL, META, or BRK.B).', 'err');
      return;
    }
    if (ui.watchlistDraft.stocks.some((x) => x.symbol === symbol)) {
      showSettingsStatus(`${symbol} is already in your US stocks watchlist.`, 'err');
      return;
    }
    const name = (nameEl?.value || '').trim().slice(0, 40) || symbol;
    ui.watchlistDraft.stocks.push({ symbol, name });
    if (symEl) symEl.value = '';
    if (nameEl) nameEl.value = '';
    showSettingsStatus(`Added ${symbol} to draft. Save to GitHub or copy JSON to apply.`, 'info');
    renderSettingsModal();
  });

  $('saveToGithubBtn')?.addEventListener('click', saveWatchlistToGitHub);
  $('copyWatchlistBtn')?.addEventListener('click', copyWatchlistJson);
  $('resetWatchlistBtn')?.addEventListener('click', () => {
    ui.watchlistDraft = cloneWatchlist(ui.watchlistSaved);
    showSettingsStatus('Draft reset to the currently saved watchlist.', 'info');
    renderSettingsModal();
  });
  $('clearTokenBtn')?.addEventListener('click', () => {
    try { localStorage.removeItem(GH_TOKEN_STORAGE_KEY); } catch {}
    const tokenInput = $('ghTokenInput');
    if (tokenInput) tokenInput.value = '';
    showSettingsStatus('Cleared saved GitHub token from this browser.', 'info');
    renderSettingsModal();
  });
  $('ghTokenInput')?.addEventListener('input', () => {
    const clearBtn = $('clearTokenBtn');
    const val = ($('ghTokenInput')?.value || '').trim();
    let hasSaved = false;
    try { hasSaved = !!localStorage.getItem(GH_TOKEN_STORAGE_KEY); } catch {}
    if (clearBtn) clearBtn.classList.toggle('hidden', !val && !hasSaved);
  });

  if (typeof ResizeObserver !== 'undefined') {
    new ResizeObserver(() => {
      if (ui.state && ui.view === 'performance') {
        const pm = getLivePriceMap();
        renderEquityChart(filterByMarket(Array.isArray(ui.state.trades) ? ui.state.trades : []), pm, getBtcBenchmark(pm));
      }
    }).observe($('equityCanvas'));
  }

  loadState();
})();
