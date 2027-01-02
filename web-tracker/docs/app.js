'use strict';

(() => {
  const SYSTEM_META = {
    S1_INST: { color: '#F5C542', pill: 'pill-gold', defaultLabel: 'S1 Inst' },
    S2_VWAP: { color: '#38BDF8', pill: 'pill-sky', defaultLabel: 'S2 Inv' },
    S3_TREND: { color: '#10B981', pill: 'pill-emerald', defaultLabel: 'S3 Trend' },
    S4_SCORE: { color: '#C084FC', pill: 'pill-orchid', defaultLabel: 'S4 Score' }
  };

  const SYSTEM_ORDER = ['S1_INST', 'S2_VWAP', 'S3_TREND', 'S4_SCORE'];
  const WIN_STATUSES = new Set(['HIT_TP1', 'HIT_TP2', 'HIT_TRAIL_PROFIT']);
  const RT_COST_PCT = 0.30; // 2 * (0.10% fee + 0.05% slippage) matching scan.mjs
  const STALE_SCAN_MS = 35 * 60_000;

  const ui = {
    state: null,
    market: 'ALL',
    system: 'ALL',
    statusFilter: 'ALL',
    search: '',
    livePrices: new Map(), // symbol -> { price, ts }
    feedMode: 'OFF',     // 'WS' | 'POLL' | 'OFF'
    ws: null,
    wsKey: '',
    pollTimer: null,
    uiDirty: false,
    renderTimer: null
  };

  const $ = (id) => document.getElementById(id);

  // Safe DOM builder (never uses innerHTML for untrusted data)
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
    const sign = showSign && n > 0 ? '+' : '';
    return `${sign}${n.toFixed(2)}%`;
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
      : SYSTEM_ORDER.map((code) => ({
          code,
          label: SYSTEM_META[code].defaultLabel,
          fullName: code,
          tfs: ''
        }));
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
    for (const a of (ui.state?.assets ?? [])) {
      map.set(a.symbol, getAssetPrice(a.symbol, a.price));
    }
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
    if (t.status !== 'OPEN') return false;
    const isLong = t.direction === 'LONG_BIAS';
    const refBest = livePrice != null && livePrice > 0
      ? (isLong ? Math.max(Number(t.bestPriceSeen), livePrice) : Math.min(Number(t.bestPriceSeen), livePrice))
      : Number(t.bestPriceSeen);
    return isLong
      ? refBest >= Number(t.target1Price) - 1e-9
      : refBest <= Number(t.target1Price) + 1e-9;
  }

  function isTp2HitOnOpen(t, livePrice = null) {
    if (t.status !== 'OPEN') return false;
    const isLong = t.direction === 'LONG_BIAS';
    const refBest = livePrice != null && livePrice > 0
      ? (isLong ? Math.max(Number(t.bestPriceSeen), livePrice) : Math.min(Number(t.bestPriceSeen), livePrice))
      : Number(t.bestPriceSeen);
    return isLong
      ? refBest >= Number(t.target2Price) - 1e-9
      : refBest <= Number(t.target2Price) + 1e-9;
  }

  function getLiveCrossState(t, livePrice) {
    if (t.status !== 'OPEN' || !Number.isFinite(livePrice) || livePrice <= 0) return 'NONE';
    const isLong = t.direction === 'LONG_BIAS';
    const tp2Hit = isTp2HitOnOpen(t, livePrice);
    if (tp2Hit) {
      const hitSl = isLong ? livePrice <= Number(t.stopLossPrice) : livePrice >= Number(t.stopLossPrice);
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
      const tp1 = Number(t.target1Price);
      const tp2 = Number(t.target2Price);
      const tp2Hit = isTp2HitOnOpen(t, live);
      if (tp2Hit) {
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
    const sl = Number(t.stopLossPrice);
    const risk = Math.abs(entry - sl);
    if (!Number.isFinite(risk) || risk <= 1e-9 || !Number.isFinite(refPrice) || refPrice <= 0) return null;
    const isLong = t.direction === 'LONG_BIAS';
    return isLong ? (refPrice - entry) / risk : (entry - refPrice) / risk;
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

    let wins = 0;
    let losses = 0;
    let grossWin = 0;
    let grossLoss = 0;
    let eq = 100;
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

    let openPnlSum = 0;
    let openGreen = 0;
    let openRed = 0;
    let pendingTp = 0;
    let pendingSl = 0;
    let tp1Runners = 0;

    for (const t of open) {
      const liveP = pm.get(t.symbol);
      const pnl = getTradePnl(t, pm);
      openPnlSum += pnl;
      if (pnl >= 0) openGreen++; else openRed++;
      const cross = getLiveCrossState(t, liveP);
      if (cross === 'TP2_RUNNER' || cross === 'PENDING_TP2') pendingTp++;
      else if (cross === 'PENDING_SL') pendingSl++;
      else if (cross === 'TP1_RUNNER') tp1Runners++;
    }

    const totalClosed = closed.length;
    const avgPnl = totalClosed > 0
      ? closed.reduce((s, t) => s + Number(t.realizedPnlPct), 0) / totalClosed
      : 0;
    const wr = totalClosed > 0 ? (wins / totalClosed) * 100 : 0;
    const pf = grossLoss > 1e-6 ? grossWin / grossLoss : grossWin > 0 ? Infinity : 0;

    return {
      total: trades.length,
      closedCount: totalClosed,
      openCount: open.length,
      wins,
      losses,
      wr,
      pf,
      avgPnl,
      compoundedPct: eq - 100,
      openPnlSum,
      openGreen,
      openRed,
      pendingTp,
      pendingSl,
      tp1Runners,
      curve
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
        $('staleText').textContent = `Cloud scan is ${fmtDuration(ageMs)} behind — GitHub's free timer occasionally skips runs. Tap Run Scan to close pending TP/SL hits now.`;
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

  function renderHero(marketTrades, priceMap) {
    const m = computeMetrics(marketTrades, priceMap);
    const root = $('heroStrip');
    clear(root);

    const pendingTotal = m.pendingTp + m.pendingSl;
    const openSub = m.openCount
      ? `${m.openGreen} green • ${m.openRed} red${m.tp1Runners ? ` • ${m.tp1Runners} runner` : ''}`
      : 'No open positions';

    const closedSub = m.closedCount
      ? `${m.wins}W / ${m.losses}L (${m.wr.toFixed(0)}% WR)`
      : 'Awaiting first closed trade';

    const pendingSub = pendingTotal
      ? `${m.pendingTp} TP2 • ${m.pendingSl} SL crossed live`
      : m.closedCount
        ? `PF ${m.pf === Infinity ? '∞' : m.pf.toFixed(2)}`
        : 'All open within SL–TP2';

    const cards = [
      {
        label: 'Live Open PnL',
        value: m.openCount ? fmtPct(m.openPnlSum) : '0.00%',
        sub: openSub,
        cls: m.openCount ? pnlClass(m.openPnlSum) : 'neu',
        accent: true
      },
      {
        label: 'Closed Return',
        value: m.closedCount ? fmtPct(m.compoundedPct) : '0.00%',
        sub: closedSub,
        cls: m.closedCount ? pnlClass(m.compoundedPct) : 'neu',
        accent: false
      },
      {
        label: 'Active Positions',
        value: `${m.openCount}`,
        sub: `${m.closedCount} resolved • ${m.total} total`,
        cls: '',
        accent: false
      },
      {
        label: pendingTotal ? 'Crossed Live*' : 'Win Rate',
        value: pendingTotal ? `${pendingTotal}` : (m.closedCount ? `${m.wr.toFixed(1)}%` : '—'),
        sub: pendingSub,
        cls: pendingTotal ? 'pos' : (m.closedCount ? (m.wr >= 50 ? 'pos' : 'neg') : 'neu'),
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
      const sysTrades = marketTrades.filter((t) => t.systemCode === sys.code);
      return { sys, metrics: computeMetrics(sysTrades, priceMap) };
    }).sort((a, b) => {
      const aClosed = a.metrics.closedCount > 0;
      const bClosed = b.metrics.closedCount > 0;
      if (aClosed && !bClosed) return -1;
      if (bClosed && !aClosed) return 1;
      if (aClosed && bClosed) return b.metrics.compoundedPct - a.metrics.compoundedPct;
      if (b.metrics.openCount === 0 && a.metrics.openCount > 0) return -1;
      if (a.metrics.openCount === 0 && b.metrics.openCount > 0) return 1;
      return b.metrics.openPnlSum - a.metrics.openPnlSum;
    });

    const maxAbs = Math.max(
      1,
      ...rows.map((r) => Math.abs(r.metrics.closedCount > 0 ? r.metrics.compoundedPct : r.metrics.openPnlSum))
    );

    rows.forEach(({ sys, metrics }, idx) => {
      const meta = SYSTEM_META[sys.code] ?? { color: '#F5C542' };
      const isActive = ui.system === sys.code;
      const hasClosed = metrics.closedCount > 0;
      const primaryVal = hasClosed ? metrics.compoundedPct : metrics.openPnlSum;
      const primaryTag = hasClosed ? 'Closed Net' : (metrics.openCount ? 'Live Open' : 'No Trades');
      const primaryActive = hasClosed || metrics.openCount > 0;
      const barPct = primaryActive ? Math.min(100, Math.max(4, (Math.abs(primaryVal) / maxAbs) * 100)) : 0;
      const pfText = metrics.pf === Infinity ? '∞' : metrics.closedCount ? metrics.pf.toFixed(2) : '—';

      const pendingRow = (metrics.pendingTp > 0 || metrics.pendingSl > 0 || metrics.tp1Runners > 0)
        ? el('div', { className: 'lb-pending-row' }, [
            metrics.pendingTp > 0 && el('span', { className: 'pill pill-emerald mono', text: `${metrics.pendingTp} TP2*` }),
            metrics.tp1Runners > 0 && el('span', { className: 'pill pill-amber mono', text: `${metrics.tp1Runners} RUN` }),
            metrics.pendingSl > 0 && el('span', { className: 'pill pill-rose mono', text: `${metrics.pendingSl} SL*` })
          ])
        : null;

      const card = el('button', {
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
          barPct > 0 && el('div', {
            className: 'lb-bar-fill',
            style: {
              width: `${barPct.toFixed(1)}%`,
              background: primaryVal >= 0 ? meta.color : '#F43F5E'
            }
          })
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
            el('span', { className: 'lb-meta-label', text: hasClosed ? 'Open PnL' : 'Closed' }),
            el('span', {
              className: `lb-meta-val mono ${hasClosed ? (metrics.openCount ? pnlClass(metrics.openPnlSum) : 'neu') : 'neu'}`,
              text: hasClosed ? (metrics.openCount ? fmtPct(metrics.openPnlSum) : '—') : `${metrics.closedCount} trades`
            })
          ])
        ])
      ]);
      root.appendChild(card);
    });
  }

  function renderEquityChart(marketTrades, priceMap) {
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
      ? 'Indexed from 100.0 (closed trades, net of fees & slippage)'
      : 'Live Open PnL by system (switches to equity curve after first close)';

    series.forEach((s) => {
      const dimmed = ui.system !== 'ALL' && ui.system !== s.sys.code;
      const val = hasPoints ? s.ret : s.openPnl;
      legend.appendChild(el('span', {
        className: 'legend-item',
        style: { opacity: dimmed ? 0.35 : 1 }
      }, [
        el('span', { className: 'legend-swatch', style: { background: s.color } }),
        el('span', { text: `${s.sys.label} (${fmtPct(val)})` })
      ]));
    });

    if (!hasPoints) {
      // Show sleek horizontal Open PnL bar preview instead of an empty black box
      canvas.style.opacity = '0';
      previewWrap.classList.remove('hidden');
      clear(previewWrap);
      previewWrap.appendChild(el('div', {
        className: 'op-caption',
        text: '0 closed trades logged yet — showing live open PnL vs 0.00%'
      }));
      const maxAbs = Math.max(2, ...series.map((s) => Math.abs(s.openPnl)));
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
            el('div', {
              className: 'op-bar',
              style: { left: `${leftPct.toFixed(1)}%`, width: `${halfPct.toFixed(1)}%`, background: barColor }
            })
          ]),
          el('div', {
            className: `op-val mono ${s.openCount ? pnlClass(s.openPnl) : 'neu'}`,
            text: s.openCount ? fmtPct(s.openPnl) : '—'
          })
        ]));
      }
      return;
    }

    canvas.style.opacity = '1';
    previewWrap.classList.add('hidden');

    const rect = canvas.getBoundingClientRect();
    const width = Math.max(220, rect.width);
    const height = Math.max(180, rect.height);
    const dpr = window.devicePixelRatio || 1;
    canvas.width = Math.round(width * dpr);
    canvas.height = Math.round(height * dpr);

    const ctx = canvas.getContext('2d');
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, width, height);

    const padL = 48;
    const padR = 14;
    const padT = 16;
    const padB = 24;
    const plotW = width - padL - padR;
    const plotH = height - padT - padB;

    const allVals = [100];
    const allTs = [];
    for (const s of series) {
      for (const p of s.curve) {
        allVals.push(p.v);
        allTs.push(p.t);
      }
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
    ctx.strokeStyle = 'rgba(245, 197, 66, 0.38)';
    ctx.beginPath();
    ctx.moveTo(padL, yBase);
    ctx.lineTo(width - padR, yBase);
    ctx.stroke();
    ctx.restore();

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
      for (const p of s.curve) {
        ctx.lineTo(spanT === 1 ? padL + plotW : xOf(p.t), yOf(p.v));
      }
      ctx.stroke();

      const last = s.curve[s.curve.length - 1];
      const lx = spanT === 1 ? padL + plotW : xOf(last.t);
      const ly = yOf(last.v);
      ctx.fillStyle = s.color;
      ctx.beginPath();
      ctx.arc(lx, ly, focused ? 3.5 : 2.2, 0, Math.PI * 2);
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

  function renderAudit(scopedTrades, priceMap) {
    const m = computeMetrics(scopedTrades, priceMap);
    const mLabel = ui.market === 'ALL' ? 'All Markets' : ui.market === 'CRYPTO' ? 'Crypto' : 'US Stocks';
    const sLabel = ui.system === 'ALL' ? 'All Systems' : systemLabel(ui.system);
    $('auditScopeLabel').textContent = `${sLabel} • ${mLabel}`;

    const pfVal = m.pf === Infinity ? '∞' : m.closedCount ? m.pf.toFixed(2) : '—';
    const pendingTotal = m.pendingTp + m.pendingSl;

    const cards = [
      { label: 'Tracked Trades', value: `${m.total}`, sub: `${m.openCount} open • ${m.closedCount} resolved`, cls: '' },
      {
        label: 'Win / Loss',
        value: m.closedCount ? `${m.wins}W / ${m.losses}L` : (pendingTotal ? `${m.pendingTp}W* / ${m.pendingSl}L*` : '—'),
        sub: m.closedCount ? `${m.wr.toFixed(1)}% win rate` : (pendingTotal ? 'Crossed live • awaiting scan' : 'No resolved trades yet'),
        cls: ''
      },
      { label: 'Compounded Return', value: m.closedCount ? fmtPct(m.compoundedPct) : '0.00%', sub: 'Net of 0.30% RT cost', cls: m.closedCount ? pnlClass(m.compoundedPct) : 'neu' },
      { label: 'Open PnL Sum', value: m.openCount ? fmtPct(m.openPnlSum) : '—', sub: `${m.openGreen} green • ${m.openRed} red`, cls: m.openCount ? pnlClass(m.openPnlSum) : 'neu' },
      { label: 'Avg Trade PnL', value: m.closedCount ? fmtPct(m.avgPnl) : '—', sub: 'Per closed trade', cls: m.closedCount ? pnlClass(m.avgPnl) : 'neu' },
      { label: 'Profit Factor', value: pfVal, sub: 'Gross wins ÷ gross losses', cls: m.pf >= 1.2 ? 'pos' : m.closedCount && m.pf < 1 ? 'neg' : 'neu' }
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
    const tp1 = Number(t.target1Price);
    const tp2 = Number(t.target2Price);
    const price = Number(refPrice);

    // Directed progress coordinates from SL (0) -> TP2 (totalSpan)
    const dir = isLong ? 1 : -1;
    const totalSpan = (tp2 - sl) * dir;
    if (!Number.isFinite(totalSpan) || totalSpan <= 1e-9 || !Number.isFinite(price)) {
      return null;
    }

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

    let stageText = 'Near Entry';
    let fillClass = 'fill-gain';
    let markerClass = 'm-gain';

    if (rawCurPct >= 100) {
      stageText = rawCurPct > 103 ? `10% Runner (${toTp2.toFixed(0)}%)` : 'TP2 Hit • 10% Runner';
      fillClass = 'fill-runner';
      markerClass = 'm-tp2';
    } else if (curPct >= tp1Pct) {
      stageText = `Runner → TP2 (${toTp2.toFixed(0)}%)`;
      fillClass = 'fill-runner';
      markerClass = 'm-tp1';
    } else if (curPct >= entryPct) {
      stageText = `Heading TP1 (${Math.max(0, toTp1).toFixed(0)}%)`;
      fillClass = 'fill-gain';
      markerClass = 'm-gain';
    } else {
      const slSpan = (sl - entry) * dir; // negative
      const ddPct = slSpan < -1e-9 ? (((price - entry) * dir) / slSpan) * 100 : 0;
      stageText = rawCurPct <= 0 ? 'At / Past Stop Loss' : `Drawdown (${Math.min(100, Math.max(0, ddPct)).toFixed(0)}% to SL)`;
      fillClass = 'fill-loss';
      markerClass = 'm-loss';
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
        el('div', { className: 'tp-tick tp-tick-entry', style: { left: `${entryPct.toFixed(1)}%` }, title: `Entry ${fmtPrice(entry)}` }),
        el('div', { className: 'tp-tick tp-tick-tp1', style: { left: `${tp1Pct.toFixed(1)}%` }, title: `TP1 ${fmtPrice(tp1)}` }),
        el('div', { className: `tp-marker ${markerClass}`, style: { left: `${curPct.toFixed(1)}%` }, title: `Current ${fmtPrice(price)}` })
      ]),
      el('div', { className: 'tp-labels mono' }, [
        el('span', { text: `SL ${fmtPrice(sl)}` }),
        el('span', { text: `TP1 ${fmtPrice(tp1)}` }),
        el('span', { text: `TP2 ${fmtPrice(tp2)}` })
      ])
    ]);
  }

  function renderTrades(scopedTrades, priceMap) {
    const filtered = scopedTrades
      .filter((t) => ui.statusFilter === 'ALL' || (ui.statusFilter === 'OPEN' ? t.status === 'OPEN' : t.status !== 'OPEN'))
      .sort((a, b) => {
        if (a.status === 'OPEN' && b.status !== 'OPEN') return -1;
        if (b.status === 'OPEN' && a.status !== 'OPEN') return 1;
        return (b.closedAtMs ?? b.openedAtMs) - (a.closedAtMs ?? a.openedAtMs);
      });

    $('tradesCountLabel').textContent = `${filtered.length} trade${filtered.length === 1 ? '' : 's'} shown`;
    const root = $('tradesList');
    clear(root);

    if (!filtered.length) {
      root.appendChild(el('div', { className: 'empty-state', text: 'No matching paper trades yet. New signals are logged automatically when cloud scans run.' }));
      return;
    }

    const now = Date.now();
    for (const t of filtered) {
      const isLong = t.direction === 'LONG_BIAS';
      const liveRef = priceMap.get(t.symbol);
      const refPrice = t.status === 'OPEN' ? liveRef : t.exitPrice;
      const pnl = getTradePnl(t, priceMap);
      const rMult = getTradeR(t, Number(refPrice));
      const sysMeta = SYSTEM_META[t.systemCode] ?? { pill: 'pill-muted' };
      const liveTick = t.status === 'OPEN' && ui.livePrices.has(t.symbol);
      const cross = getLiveCrossState(t, liveRef);

      let cardBorder = '';
      if (cross === 'TP2_RUNNER' || cross === 'PENDING_TP2' || (t.status !== 'OPEN' && pnl > 0.1)) cardBorder = ' border-win';
      else if (cross === 'PENDING_SL' || (t.status !== 'OPEN' && pnl < -0.1)) cardBorder = ' border-loss';
      else if (cross === 'TP1_RUNNER') cardBorder = ' border-tp1';

      const durationText = t.status === 'OPEN'
        ? `Open ${fmtDuration(now - t.openedAtMs)}`
        : `Held ${fmtDuration((t.closedAtMs ?? now) - t.openedAtMs)}`;

      root.appendChild(el('article', { className: `trade-card${cardBorder}` }, [
        el('div', { className: 'trade-top' }, [
          el('div', { className: 'trade-id-block' }, [
            el('div', { className: 'trade-id-row' }, [
              el('span', { className: 'trade-symbol', text: t.symbol }),
              ui.market === 'ALL' && el('span', { className: 'pill pill-muted', text: t.assetClass === 'CRYPTO' ? 'CRYPTO' : 'STOCK' }),
              el('span', { className: `pill ${isLong ? 'pill-emerald' : 'pill-rose'}`, text: isLong ? 'LONG' : 'SHORT' }),
              el('span', { className: `pill ${sysMeta.pill}`, text: systemLabel(t.systemCode) }),
              statusBadge(t, liveRef)
            ]),
            el('div', { className: 'subtitle mono', text: `Entry ${fmtPrice(t.entryPrice)} → ${t.status === 'OPEN' ? `${liveTick ? 'Live*' : 'Scan'} ${fmtPrice(refPrice)}` : `Exit ${fmtPrice(refPrice)}`}` })
          ]),
          el('div', { className: 'trade-pnl-col' }, [
            el('div', { className: `trade-pnl mono ${pnlClass(pnl)}`, text: fmtPct(pnl) }),
            rMult != null && el('div', { className: `trade-r mono ${pnlClass(rMult)}`, text: fmtR(rMult) })
          ])
        ]),
        buildTpProgressStrip(t, refPrice),
        el('div', { className: 'trade-foot mono' }, [
          el('span', { text: `Peak ${fmtPrice(t.bestPriceSeen)} • Worst ${fmtPrice(t.worstPriceSeen)}` }),
          el('span', { text: `${durationText} • ${t.status === 'OPEN' ? fmtUtc(t.openedAtMs) : fmtUtc(t.closedAtMs)}` })
        ])
      ]));
    }
  }

  function trendPill(dir) {
    const d = String(dir || 'NEUTRAL').toUpperCase();
    if (d.includes('BULL') || d === 'UP') return el('span', { className: 'pill pill-emerald', text: 'BULL' });
    if (d.includes('BEAR') || d === 'DOWN') return el('span', { className: 'pill pill-rose', text: 'BEAR' });
    return el('span', { className: 'pill pill-muted', text: 'FLAT' });
  }

  function sysSignalCell(entry) {
    if (!entry) return el('td', { className: 'neu', text: '—' });
    const score = `${Math.round(Number(entry.scorePct ?? 0))}%`;
    if (entry.bias === 'LONG_BIAS') {
      return el('td', {}, el('span', { className: 'pill pill-emerald mono', text: `L ${score}` }));
    }
    if (entry.bias === 'SHORT_BIAS') {
      return el('td', {}, el('span', { className: 'pill pill-rose mono', text: `S ${score}` }));
    }
    return el('td', {}, el('span', { className: 'pill pill-muted mono', text: score }));
  }

  function renderScanner(priceMap) {
    const q = ui.search.trim().toLowerCase();
    const assets = filterByMarket(Array.isArray(ui.state?.assets) ? ui.state.assets : [])
      .filter((a) => !q || a.symbol.toLowerCase().includes(q) || String(a.name || '').toLowerCase().includes(q));

    $('scannerCountLabel').textContent = `${assets.length} asset${assets.length === 1 ? '' : 's'}`;
    const body = $('scannerBody');
    clear(body);

    if (!assets.length) {
      body.appendChild(el('tr', {}, el('td', { colspan: '9', className: 'neu', style: { textAlign: 'center', padding: '20px' }, text: 'No scanner rows to display yet.' })));
      return;
    }

    for (const a of assets) {
      const byCode = new Map((a.systems ?? []).map((s) => [s.code, s]));
      const hasLive = ui.livePrices.has(a.symbol);
      body.appendChild(el('tr', {}, [
        el('td', { className: 'sticky-col' }, [
          el('div', { className: 'asset-sym-row' }, [
            el('span', { className: 'asset-sym', text: a.symbol }),
            hasLive && el('span', { className: 'asset-live-dot', title: 'Live price ticking' })
          ]),
          el('span', { className: 'asset-name', text: `${a.name} • ${a.assetClass === 'CRYPTO' ? 'Crypto' : 'US Stock'}` })
        ]),
        el('td', { className: 'num mono', text: fmtPrice(priceMap.get(a.symbol) ?? a.price) }),
        el('td', {}, trendPill(a.trend1d)),
        el('td', {}, trendPill(a.trend4h)),
        el('td', {}, trendPill(a.trend1h)),
        sysSignalCell(byCode.get('S1_INST')),
        sysSignalCell(byCode.get('S2_VWAP')),
        sysSignalCell(byCode.get('S3_TREND')),
        sysSignalCell(byCode.get('S4_SCORE'))
      ]));
    }
  }

  function renderAll() {
    if (!ui.state) return;
    renderHeader();
    const priceMap = getLivePriceMap();
    const marketTrades = filterByMarket(Array.isArray(ui.state.trades) ? ui.state.trades : []);
    const scopedTrades = ui.system === 'ALL'
      ? marketTrades
      : marketTrades.filter((t) => t.systemCode === ui.system);

    renderHero(marketTrades, priceMap);
    renderLeaderboard(marketTrades, priceMap);
    renderEquityChart(marketTrades, priceMap);
    renderAudit(scopedTrades, priceMap);
    renderTrades(scopedTrades, priceMap);
    renderScanner(priceMap);
  }

  function scheduleLiveRender() {
    ui.uiDirty = true;
    if (ui.renderTimer) return;
    ui.renderTimer = setTimeout(() => {
      ui.renderTimer = null;
      if (ui.uiDirty) {
        ui.uiDirty = false;
        renderAll();
      }
    }, 1000);
  }

  function setFeedMode(mode) {
    if (ui.feedMode !== mode) {
      ui.feedMode = mode;
      renderHeader();
    }
  }

  function stopRestPolling() {
    if (ui.pollTimer) {
      clearInterval(ui.pollTimer);
      ui.pollTimer = null;
    }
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
            if (r.symbol && Number.isFinite(p) && p > 0) {
              ui.livePrices.set(r.symbol, { price: p, ts: now });
            }
          }
          setFeedMode('POLL');
          scheduleLiveRender();
          return;
        }
      } catch {
        // try fallback host
      }
    }
  }

  function startRestPolling(symbols) {
    if (ui.pollTimer) return;
    pollCryptoRest(symbols);
    ui.pollTimer = setInterval(() => {
      if (!document.hidden) pollCryptoRest(symbols);
    }, 5000);
  }

  function connectLiveCryptoFeed() {
    const symbols = (Array.isArray(ui.state?.assets) ? ui.state.assets : [])
      .filter((a) => a.assetClass === 'CRYPTO' && typeof a.symbol === 'string')
      .map((a) => a.symbol.toUpperCase())
      .sort();

    if (!symbols.length) return;
    const key = symbols.join(',');
    if (ui.ws && ui.wsKey === key && (ui.ws.readyState === WebSocket.OPEN || ui.ws.readyState === WebSocket.CONNECTING)) {
      return;
    }

    if (ui.ws) {
      try { ui.ws.close(); } catch {}
      ui.ws = null;
    }
    ui.wsKey = key;

    const streams = symbols.map((s) => `${s.toLowerCase()}@miniTicker`).join('/');
    const wsUrls = [
      `wss://stream.binance.com:9443/stream?streams=${streams}`,
      `wss://stream.binance.us:9443/stream?streams=${streams}`
    ];

    let idx = 0;
    const tryConnect = () => {
      if (idx >= wsUrls.length) {
        startRestPolling(symbols);
        return;
      }
      let opened = false;
      try {
        const ws = new WebSocket(wsUrls[idx++]);
        ui.ws = ws;

        ws.addEventListener('open', () => {
          opened = true;
          stopRestPolling();
          setFeedMode('WS');
        });

        ws.addEventListener('message', (evt) => {
          try {
            const msg = JSON.parse(evt.data);
            const d = msg?.data ?? msg;
            const sym = d?.s;
            const price = Number(d?.c);
            if (sym && Number.isFinite(price) && price > 0) {
              ui.livePrices.set(sym, { price, ts: Date.now() });
              if (!document.hidden) scheduleLiveRender();
            }
          } catch {}
        });

        ws.addEventListener('close', () => {
          if (ui.ws !== ws) return;
          if (!opened) {
            tryConnect();
          } else {
            setFeedMode('OFF');
            startRestPolling(symbols);
            setTimeout(() => connectLiveCryptoFeed(), 15_000);
          }
        });

        ws.addEventListener('error', () => {
          try { ws.close(); } catch {}
        });
      } catch {
        tryConnect();
      }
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
      errEl.textContent = `Could not load ./data/state.json (${err.message}). If you just enabled GitHub Pages, wait 1–2 minutes and click Refresh.`;
      errEl.classList.remove('hidden');
    } finally {
      btn.disabled = false;
      btn.textContent = 'Refresh';
    }
  }

  // Event bindings
  $('refreshBtn').addEventListener('click', loadState);
  $('clearSystemBtn').addEventListener('click', () => {
    ui.system = 'ALL';
    renderAll();
  });

  document.querySelectorAll('.tab').forEach((btn) => {
    btn.addEventListener('click', () => {
      ui.market = btn.dataset.market;
      renderAll();
    });
  });

  document.querySelectorAll('.chip').forEach((btn) => {
    btn.addEventListener('click', () => {
      ui.statusFilter = btn.dataset.status;
      document.querySelectorAll('.chip').forEach((c) => c.classList.toggle('active', c === btn));
      renderAll();
    });
  });

  $('searchInput').addEventListener('input', (e) => {
    ui.search = e.target.value;
    renderScanner(getLivePriceMap());
  });

  if (typeof ResizeObserver !== 'undefined') {
    new ResizeObserver(() => {
      if (ui.state) renderEquityChart(filterByMarket(Array.isArray(ui.state.trades) ? ui.state.trades : []), getLivePriceMap());
    }).observe($('equityCanvas'));
  } else {
    window.addEventListener('resize', () => {
      if (ui.state) renderEquityChart(filterByMarket(Array.isArray(ui.state.trades) ? ui.state.trades : []), getLivePriceMap());
    });
  }

  loadState();
})();
