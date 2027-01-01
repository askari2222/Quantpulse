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

  // Safe DOM element builder (never uses innerHTML for data)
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

  function pnlClass(p) {
    const n = Number(p);
    if (!Number.isFinite(n) || Math.abs(n) < 0.005) return 'neu';
    return n > 0 ? 'pos' : 'neg';
  }

  function fmtUtc(ms) {
    if (!ms || ms <= 0) return '—';
    return new Date(ms).toISOString().replace('T', ' ').slice(0, 16) + ' UTC';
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
    const list = Array.isArray(ui.state?.systems) && ui.state.systems.length
      ? ui.state.systems
      : SYSTEM_ORDER.map((code) => ({
          code,
          label: SYSTEM_META[code].defaultLabel,
          fullName: code,
          tfs: ''
        }));
    return list;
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

  function getTradePnl(t, priceMap = null) {
    if (t.status !== 'OPEN') return Number(t.realizedPnlPct ?? 0);
    const live = priceMap ? priceMap.get(t.symbol) : ui.livePrices.get(t.symbol)?.price;
    if (Number.isFinite(live) && live > 0 && Number(t.entryPrice) > 0) {
      const isLong = t.direction === 'LONG_BIAS';
      const entry = Number(t.entryPrice);
      const tp1 = Number(t.target1Price);
      const tp1Hit = isTp1HitOnOpen(t, live);
      return tp1Hit
        ? 0.5 * netReturnPct(isLong, entry, tp1) + 0.5 * netReturnPct(isLong, entry, live)
        : netReturnPct(isLong, entry, live);
    }
    return Number(t.unrealizedPnlPct ?? 0);
  }

  function filterByMarket(items) {
    if (ui.market === 'ALL') return items;
    return items.filter((item) => item.assetClass === ui.market);
  }

  function computeMetrics(trades) {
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

    const totalClosed = closed.length;
    const avgPnl = totalClosed > 0
      ? closed.reduce((s, t) => s + Number(t.realizedPnlPct), 0) / totalClosed
      : 0;
    const wr = totalClosed > 0 ? (wins / totalClosed) * 100 : 0;
    const pf = grossLoss > 1e-6 ? grossWin / grossLoss : grossWin > 0 ? Infinity : 0;
    const compoundedPct = eq - 100;
    const priceMap = getLivePriceMap();
    const openPnlSum = open.reduce((s, t) => s + getTradePnl(t, priceMap), 0);

    return {
      total: trades.length,
      closedCount: totalClosed,
      openCount: open.length,
      wins,
      losses,
      wr,
      pf,
      avgPnl,
      compoundedPct,
      openPnlSum,
      curve
    };
  }

  function renderHeader() {
    const s = ui.state;
    const updated = Number(s?.updatedAtMs ?? 0);
    if (updated > 0) {
      $('lastScanText').textContent = `Last scan: ${fmtUtc(updated)} (${fmtRelative(updated)})`;
      $('bannerEmpty').classList.add('hidden');
    } else {
      $('lastScanText').textContent = 'Waiting for first cloud scan…';
      $('bannerEmpty').classList.remove('hidden');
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

  function renderLeaderboard(marketTrades) {
    const root = $('leaderboardBody');
    clear(root);

    const rows = getSystems().map((sys) => {
      const sysTrades = marketTrades.filter((t) => t.systemCode === sys.code);
      return { sys, metrics: computeMetrics(sysTrades) };
    }).sort((a, b) => {
      if (b.metrics.closedCount === 0 && a.metrics.closedCount > 0) return -1;
      if (a.metrics.closedCount === 0 && b.metrics.closedCount > 0) return 1;
      return b.metrics.compoundedPct - a.metrics.compoundedPct;
    });

    rows.forEach(({ sys, metrics }, idx) => {
      const meta = SYSTEM_META[sys.code] ?? { color: '#F5C542' };
      const isActive = ui.system === sys.code;
      const pfText = metrics.pf === Infinity ? '∞' : metrics.closedCount ? metrics.pf.toFixed(2) : '—';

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
            el('span', { className: 'lb-rank mono', text: `#${idx + 1}` }),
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
        el('div', { className: `lb-return mono ${metrics.closedCount ? pnlClass(metrics.compoundedPct) : 'neu'}`, text: metrics.closedCount ? fmtPct(metrics.compoundedPct) : '0.00%' }),
        el('div', { className: 'lb-meta' }, [
          el('div', {}, [
            el('span', { className: 'lb-meta-label', text: 'W/L (WR)' }),
            el('span', { className: 'lb-meta-val mono', text: metrics.closedCount ? `${metrics.wins}/${metrics.losses} (${metrics.wr.toFixed(0)}%)` : '—' })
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
      ]);
      root.appendChild(card);
    });
  }

  function renderEquityChart(marketTrades) {
    const canvas = $('equityCanvas');
    const emptyEl = $('equityEmpty');
    const legend = $('equityLegend');
    clear(legend);

    const series = getSystems().map((sys) => {
      const m = computeMetrics(marketTrades.filter((t) => t.systemCode === sys.code));
      const meta = SYSTEM_META[sys.code] ?? { color: '#F5C542' };
      return { sys, color: meta.color, curve: m.curve, ret: m.compoundedPct };
    });

    series.forEach((s) => {
      const dimmed = ui.system !== 'ALL' && ui.system !== s.sys.code;
      legend.appendChild(el('span', {
        className: 'legend-item',
        style: { opacity: dimmed ? 0.35 : 1 }
      }, [
        el('span', { className: 'legend-swatch', style: { background: s.color } }),
        el('span', { text: `${s.sys.label} (${fmtPct(s.ret)})` })
      ]));
    });

    const hasPoints = series.some((s) => s.curve.length > 0);
    emptyEl.classList.toggle('hidden', hasPoints);

    const rect = canvas.getBoundingClientRect();
    const width = Math.max(240, rect.width);
    const height = Math.max(180, rect.height);
    const dpr = window.devicePixelRatio || 1;
    canvas.width = Math.round(width * dpr);
    canvas.height = Math.round(height * dpr);

    const ctx = canvas.getContext('2d');
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, width, height);

    if (!hasPoints) return;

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

    // Subtle horizontal grid
    ctx.strokeStyle = 'rgba(255,255,255,0.06)';
    ctx.lineWidth = 1;
    ctx.font = '10px ui-monospace, SFMono-Regular, monospace';
    ctx.fillStyle = '#6C7484';
    ctx.textAlign = 'right';
    ctx.textBaseline = 'middle';

    const steps = 4;
    for (let i = 0; i <= steps; i++) {
      const val = loV + (i / steps) * (hiV - loV);
      const y = yOf(val);
      ctx.beginPath();
      ctx.moveTo(padL, y);
      ctx.lineTo(width - padR, y);
      ctx.stroke();
      ctx.fillText(val.toFixed(1), padL - 6, y);
    }

    // Baseline 100 dashed
    const yBase = yOf(100);
    ctx.save();
    ctx.setLineDash([4, 4]);
    ctx.strokeStyle = 'rgba(245, 197, 66, 0.35)';
    ctx.beginPath();
    ctx.moveTo(padL, yBase);
    ctx.lineTo(width - padR, yBase);
    ctx.stroke();
    ctx.restore();

    // Draw each system equity curve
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
        const x = spanT === 1 ? padL + plotW : xOf(p.t);
        ctx.lineTo(x, yOf(p.v));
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

    // Time axis labels
    ctx.fillStyle = '#6C7484';
    ctx.textBaseline = 'top';
    ctx.textAlign = 'left';
    ctx.fillText(new Date(minT).toISOString().slice(5, 10), padL, height - 16);
    ctx.textAlign = 'right';
    ctx.fillText(new Date(maxT).toISOString().slice(5, 10), width - padR, height - 16);
  }

  function renderAudit(scopedTrades) {
    const m = computeMetrics(scopedTrades);
    const mLabel = ui.market === 'ALL' ? 'All Markets' : ui.market === 'CRYPTO' ? 'Crypto' : 'US Stocks';
    const sLabel = ui.system === 'ALL' ? 'All Systems' : systemLabel(ui.system);
    $('auditScopeLabel').textContent = `${sLabel} • ${mLabel}`;

    const pfVal = m.pf === Infinity ? '∞' : m.closedCount ? m.pf.toFixed(2) : '—';
    const cards = [
      { label: 'Tracked Trades', value: `${m.total}`, sub: `${m.openCount} open • ${m.closedCount} resolved`, cls: '' },
      { label: 'Win / Loss', value: m.closedCount ? `${m.wins}W / ${m.losses}L` : '—', sub: m.closedCount ? `${m.wr.toFixed(1)}% win rate` : 'No resolved trades yet', cls: '' },
      { label: 'Compounded Return', value: m.closedCount ? fmtPct(m.compoundedPct) : '0.00%', sub: 'Net of 0.30% RT cost', cls: m.closedCount ? pnlClass(m.compoundedPct) : 'neu' },
      { label: 'Open PnL Sum', value: m.openCount ? fmtPct(m.openPnlSum) : '—', sub: `${m.openCount} active position(s)`, cls: m.openCount ? pnlClass(m.openPnlSum) : 'neu' },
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
      return isTp1HitOnOpen(t, livePrice)
        ? el('span', { className: 'pill pill-amber', text: 'TP1 • RUN TP2' })
        : el('span', { className: 'pill pill-sky', text: 'OPEN' });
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

  function renderTrades(scopedTrades) {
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
      root.appendChild(el('div', { className: 'empty-state', text: 'No matching paper trades yet. New signals are recorded automatically every 15 minutes.' }));
      return;
    }

    const priceMap = getLivePriceMap();

    for (const t of filtered) {
      const isLong = t.direction === 'LONG_BIAS';
      const liveRef = priceMap.get(t.symbol);
      const pnl = getTradePnl(t, priceMap);
      const sysMeta = SYSTEM_META[t.systemCode] ?? { pill: 'pill-muted' };
      const refPrice = t.status === 'OPEN' ? liveRef : t.exitPrice;
      const liveTick = t.status === 'OPEN' && ui.livePrices.has(t.symbol);

      root.appendChild(el('article', { className: 'trade-card' }, [
        el('div', { className: 'trade-top' }, [
          el('div', {}, [
            el('div', { className: 'trade-id-row' }, [
              el('span', { className: 'trade-symbol', text: t.symbol }),
              el('span', { className: `pill ${isLong ? 'pill-emerald' : 'pill-rose'}`, text: isLong ? 'LONG' : 'SHORT' }),
              el('span', { className: `pill ${sysMeta.pill}`, text: systemLabel(t.systemCode) }),
              statusBadge(t, liveRef)
            ]),
            el('div', { className: 'subtitle mono', text: `Entry ${fmtPrice(t.entryPrice)} → ${t.status === 'OPEN' ? `${liveTick ? 'Live*' : 'Scan'} ${fmtPrice(refPrice)}` : `Exit ${fmtPrice(refPrice)}`}` })
          ]),
          el('div', { className: `trade-pnl mono ${pnlClass(pnl)}`, text: fmtPct(pnl) })
        ]),
        el('div', { className: 'trade-prices mono' }, [
          el('div', {}, [el('span', { className: 'kv-label', text: 'Stop Loss' }), el('span', { text: fmtPrice(t.stopLossPrice) })]),
          el('div', {}, [el('span', { className: 'kv-label', text: 'TP1 (50%)' }), el('span', { text: fmtPrice(t.target1Price) })]),
          el('div', {}, [el('span', { className: 'kv-label', text: 'TP2 (Runner)' }), el('span', { text: fmtPrice(t.target2Price) })])
        ]),
        el('div', { className: 'trade-foot mono' }, [
          el('span', { text: `Peak ${fmtPrice(t.bestPriceSeen)} • Worst ${fmtPrice(t.worstPriceSeen)}` }),
          el('span', { text: t.status === 'OPEN' ? `Opened ${fmtUtc(t.openedAtMs)}` : `Closed ${fmtUtc(t.closedAtMs)}` })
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

  function renderScanner() {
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
      body.appendChild(el('tr', {}, [
        el('td', {}, [
          el('span', { className: 'asset-sym', text: a.symbol }),
          el('span', { className: 'asset-name', text: `${a.name} • ${a.assetClass === 'CRYPTO' ? 'Crypto' : 'US Stock'}` })
        ]),
        el('td', { className: 'num mono', text: fmtPrice(getAssetPrice(a.symbol, a.price)) }),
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
    const marketTrades = filterByMarket(Array.isArray(ui.state.trades) ? ui.state.trades : []);
    const scopedTrades = ui.system === 'ALL'
      ? marketTrades
      : marketTrades.filter((t) => t.systemCode === ui.system);

    renderLeaderboard(marketTrades);
    renderEquityChart(marketTrades);
    renderAudit(scopedTrades);
    renderTrades(scopedTrades);
    renderScanner();
  }

  function renderLiveSections() {
    if (!ui.state) return;
    renderHeader();
    const marketTrades = filterByMarket(Array.isArray(ui.state.trades) ? ui.state.trades : []);
    const scopedTrades = ui.system === 'ALL'
      ? marketTrades
      : marketTrades.filter((t) => t.systemCode === ui.system);
    renderLeaderboard(marketTrades);
    renderAudit(scopedTrades);
    renderTrades(scopedTrades);
    renderScanner();
  }

  function scheduleLiveRender() {
    ui.uiDirty = true;
    if (ui.renderTimer) return;
    ui.renderTimer = setTimeout(() => {
      ui.renderTimer = null;
      if (ui.uiDirty) {
        ui.uiDirty = false;
        renderLiveSections();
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
    renderScanner();
  });

  if (typeof ResizeObserver !== 'undefined') {
    new ResizeObserver(() => {
      if (ui.state) renderEquityChart(filterByMarket(Array.isArray(ui.state.trades) ? ui.state.trades : []));
    }).observe($('equityCanvas'));
  } else {
    window.addEventListener('resize', () => {
      if (ui.state) renderEquityChart(filterByMarket(Array.isArray(ui.state.trades) ? ui.state.trades : []));
    });
  }

  loadState();
})();
