// Free, zero-API-key market context engine for QuantPulse Web Tracker:
// 1. Official 2027 US CPI (BLS) & FOMC (Federal Reserve) macro event schedule (+/-30m warning window)
// 2. Crypto perpetual derivatives: Funding Rate + 24h Open Interest % change (Binance Futures -> OKX -> Bybit)
// 3. Free RSS news scanner (Cointelegraph, Decrypt, Yahoo Finance, Google News) with deterministic tags
// 4. Upcoming US stock earnings dates via TradingView public america/scan endpoint

const MACRO_EVENTS = [
  // Official 2027 BLS US CPI releases (8:30 AM ET)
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

const PAUSE_HALF_WINDOW_MS = 30 * 60_000;

export function evaluateMacroStatus(nowMs = Date.now()) {
  const activeEvent = MACRO_EVENTS.find((e) => Math.abs(nowMs - e.timestampMs) <= PAUSE_HALF_WINDOW_MS) ?? null;
  const upcomingEvents = MACRO_EVENTS
    .filter((e) => e.timestampMs + PAUSE_HALF_WINDOW_MS >= nowMs)
    .slice(0, 6)
    .map((e) => ({
      ...e,
      hoursAway: Number(((e.timestampMs - nowMs) / 3600_000).toFixed(1)),
      inWindow: Math.abs(nowMs - e.timestampMs) <= PAUSE_HALF_WINDOW_MS
    }));
  const nextEvent = upcomingEvents[0] ?? null;
  return {
    inPauseWindow: Boolean(activeEvent),
    activeEvent: activeEvent ? { ...activeEvent, minutesDelta: Math.round((activeEvent.timestampMs - nowMs) / 60_000) } : null,
    pauseReason: activeEvent
      ? `Inside ±30m ${activeEvent.type} volatility window (${activeEvent.label})`
      : '',
    nextEvent,
    upcomingEvents,
    updatedAtMs: nowMs
  };
}

async function fetchText(url, timeoutMs = 9000, headers = {}) {
  const ctrl = new AbortController();
  const id = setTimeout(() => ctrl.abort(), timeoutMs);
  try {
    const res = await fetch(url, {
      signal: ctrl.signal,
      redirect: 'follow',
      headers: {
        'User-Agent': 'Mozilla/5.0 (compatible; QuantPulseTracker/1.0)',
        ...headers
      }
    });
    if (!res.ok) return null;
    return await res.text();
  } catch {
    return null;
  } finally {
    clearTimeout(id);
  }
}

async function fetchJson(url, timeoutMs = 9000, init = {}) {
  const ctrl = new AbortController();
  const id = setTimeout(() => ctrl.abort(), timeoutMs);
  try {
    const res = await fetch(url, {
      ...init,
      signal: ctrl.signal,
      headers: {
        'User-Agent': 'Mozilla/5.0 (compatible; QuantPulseTracker/1.0)',
        ...(init.headers || {})
      }
    });
    if (!res.ok) return null;
    return await res.json();
  } catch {
    return null;
  } finally {
    clearTimeout(id);
  }
}

function classifyCrowding(fundingRatePct) {
  if (!Number.isFinite(fundingRatePct)) return 'UNKNOWN';
  if (fundingRatePct >= 0.03) return 'CROWDED_LONG';
  if (fundingRatePct <= -0.02) return 'CROWDED_SHORT';
  return 'NEUTRAL';
}

// ===== CRYPTO DERIVATIVES (FUNDING RATE + 24H OI CHANGE) =====
export async function fetchCryptoDerivatives(symbol) {
  // 1. Binance USDT-M Futures public API
  try {
    const [prem, oiHist] = await Promise.all([
      fetchJson(`https://fapi.binance.com/fapi/v1/premiumIndex?symbol=${symbol}`, 7000),
      fetchJson(`https://fapi.binance.com/futures/data/openInterestHist?symbol=${symbol}&period=1h&limit=25`, 7000)
    ]);
    const fundingRaw = Number(prem?.lastFundingRate);
    if (Number.isFinite(fundingRaw)) {
      const fundingRatePct = Number((fundingRaw * 100).toFixed(4));
      let oiUsd = null;
      let oiChange24hPct = null;
      if (Array.isArray(oiHist) && oiHist.length >= 2) {
        const firstVal = Number(oiHist[0]?.sumOpenInterestValue);
        const lastVal = Number(oiHist[oiHist.length - 1]?.sumOpenInterestValue);
        if (Number.isFinite(lastVal) && lastVal > 0) {
          oiUsd = Math.round(lastVal);
          if (Number.isFinite(firstVal) && firstVal > 0) {
            oiChange24hPct = Number((((lastVal - firstVal) / firstVal) * 100).toFixed(2));
          }
        }
      }
      return {
        fundingRatePct,
        oiUsd,
        oiChange24hPct,
        nextFundingMs: Number(prem?.nextFundingTime) || null,
        crowdingFlag: classifyCrowding(fundingRatePct),
        source: 'Binance Perp'
      };
    }
  } catch {}

  // 2. OKX Public Swap API fallback
  try {
    const base = symbol.replace(/USDT$/, '');
    const instId = `${base}-USDT-SWAP`;
    const [fr, oiRes] = await Promise.all([
      fetchJson(`https://www.okx.com/api/v5/public/funding-rate?instId=${instId}`, 7000),
      fetchJson(`https://www.okx.com/api/v5/rubik/stat/contracts/open-interest-volume?ccy=${base}&period=1H`, 7000)
    ]);
    const fundingRaw = Number(fr?.data?.[0]?.fundingRate);
    if (Number.isFinite(fundingRaw)) {
      const fundingRatePct = Number((fundingRaw * 100).toFixed(4));
      let oiUsd = null;
      let oiChange24hPct = null;
      const rows = Array.isArray(oiRes?.data) ? oiRes.data : [];
      if (rows.length >= 2) {
        // OKX rubik returns newest first: [ts, oiUsd, volUsd]
        const latest = Number(rows[0]?.[1]);
        const prev24 = Number(rows[Math.min(24, rows.length - 1)]?.[1]);
        if (Number.isFinite(latest) && latest > 0) {
          oiUsd = Math.round(latest);
          if (Number.isFinite(prev24) && prev24 > 0) {
            oiChange24hPct = Number((((latest - prev24) / prev24) * 100).toFixed(2));
          }
        }
      }
      return {
        fundingRatePct,
        oiUsd,
        oiChange24hPct,
        nextFundingMs: Number(fr?.data?.[0]?.fundingTime) || null,
        crowdingFlag: classifyCrowding(fundingRatePct),
        source: 'OKX Swap'
      };
    }
  } catch {}

  // 3. Bybit Public v5 fallback (funding + live OI)
  try {
    const bb = await fetchJson(`https://api.bybit.com/v5/market/tickers?category=linear&symbol=${symbol}`, 7000);
    const row = bb?.result?.list?.[0];
    const fundingRaw = Number(row?.fundingRate);
    if (Number.isFinite(fundingRaw)) {
      const fundingRatePct = Number((fundingRaw * 100).toFixed(4));
      const oiVal = Number(row?.openInterestValue);
      return {
        fundingRatePct,
        oiUsd: Number.isFinite(oiVal) && oiVal > 0 ? Math.round(oiVal) : null,
        oiChange24hPct: null,
        nextFundingMs: Number(row?.nextFundingTime) || null,
        crowdingFlag: classifyCrowding(fundingRatePct),
        source: 'Bybit Perp'
      };
    }
  } catch {}

  return null;
}

// ===== UPCOMING US STOCK EARNINGS (TRADINGVIEW PUBLIC SCANNER) =====
export async function fetchUpcomingEarnings(stockSymbols, openSymbols = new Set(), nowMs = Date.now()) {
  if (!Array.isArray(stockSymbols) || !stockSymbols.length) return [];
  const json = await fetchJson('https://scanner.tradingview.com/america/scan', 8000, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({
      filter: [{ left: 'name', operation: 'in_range', right: stockSymbols }],
      columns: ['name', 'earnings_release_next_date', 'exchange'],
      range: [0, 60]
    })
  });
  const rows = Array.isArray(json?.data) ? json.data : [];
  const out = [];
  for (const r of rows) {
    const symbol = String(r?.d?.[0] ?? '').toUpperCase();
    const sec = Number(r?.d?.[1]);
    const exchange = String(r?.d?.[2] ?? '');
    if (!symbol || !Number.isFinite(sec) || sec <= 0) continue;
    const timestampMs = sec * 1000;
    if (timestampMs < nowMs - 12 * 3600_000) continue;
    const daysAway = Number(((timestampMs - nowMs) / 86_400_000).toFixed(1));
    out.push({
      symbol,
      exchange,
      timestampMs,
      utcDate: new Date(timestampMs).toISOString().slice(0, 10),
      daysAway,
      affectsOpen: openSymbols.has(symbol)
    });
  }
  return out.sort((a, b) => a.timestampMs - b.timestampMs).slice(0, 20);
}

// ===== FREE RSS NEWS SCANNER (DETERMINISTIC TAGS, NO LLM) =====
function decodeEntities(str) {
  return String(str ?? '')
    .replace(/<!\[CDATA\[([\s\S]*?)\]\]>/g, '$1')
    .replace(/&amp;/g, '&')
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
    .replace(/&quot;/g, '"')
    .replace(/&#39;|&apos;/g, "'")
    .replace(/&#(\d+);/g, (_, n) => String.fromCharCode(Number(n)))
    .replace(/<[^>]+>/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

function extractTag(block, tagName) {
  const re = new RegExp(`<${tagName}[^>]*>([\\s\\S]*?)<\\/${tagName}>`, 'i');
  const m = block.match(re);
  return m ? decodeEntities(m[1]) : '';
}

function parseRssXml(xml, fallbackSource, hintSymbols = []) {
  if (!xml || typeof xml !== 'string') return [];
  const items = [];
  const re = /<item[\s>]([\s\S]*?)<\/item>/gi;
  let m;
  while ((m = re.exec(xml)) !== null) {
    const raw = m[1];
    const title = extractTag(raw, 'title');
    if (!title || title.length < 8) continue;
    const linkRaw = extractTag(raw, 'link');
    const url = /^https?:\/\//i.test(linkRaw) ? linkRaw : '';
    const pubStr = extractTag(raw, 'pubDate');
    const pubMs = pubStr ? Date.parse(pubStr) : Date.now();
    const sourceTag = extractTag(raw, 'source') || fallbackSource;
    const desc = extractTag(raw, 'description').slice(0, 220);
    items.push({
      title,
      url,
      source: sourceTag,
      publishedAtMs: Number.isFinite(pubMs) ? pubMs : Date.now(),
      hintSymbols,
      desc
    });
    if (items.length >= 25) break;
  }
  return items;
}

const KEYWORD_ALIASES = {
  BTCUSDT: ['bitcoin', 'btc'],
  ETHUSDT: ['ethereum', 'ether', 'eth'],
  XRPUSDT: ['xrp', 'ripple'],
  ADAUSDT: ['cardano', 'ada'],
  LINKUSDT: ['chainlink'],
  SOLUSDT: ['solana', 'sol'],
  LTCUSDT: ['litecoin', 'ltc'],
  XLMUSDT: ['stellar', 'xlm'],
  ZECUSDT: ['zcash', 'zec'],
  NVDA: ['nvidia', 'nvda'],
  AAPL: ['apple', 'aapl'],
  TSLA: ['tesla', 'tsla'],
  TSM: ['tsmc', 'taiwan semiconductor'],
  MSFT: ['microsoft', 'msft'],
  AMD: ['amd', 'advanced micro devices'],
  NFLX: ['netflix', 'nflx'],
  AVGO: ['broadcom', 'avgo'],
  INTC: ['intel', 'intc'],
  PLTR: ['palantir', 'pltr'],
  QCOM: ['qualcomm', 'qcom'],
  ASML: ['asml'],
  ARM: ['arm holdings'],
  AMAT: ['applied materials', 'amat'],
  LRCX: ['lam research', 'lrcx'],
  KLAC: ['kla corp', 'klac'],
  MRVL: ['marvell', 'mrvl'],
  SMCI: ['super micro', 'smci'],
  MU: ['micron'],
  NOW: ['servicenow'],
  RTX: ['rtx corp', 'raytheon'],
  ZM: ['zoom video', 'zoom comm'],
  CRCL: ['circle internet', 'usdc issuer'],
  SPCX: ['spacex'],
  BE: ['bloom energy'],
  APLD: ['applied digital'],
  POET: ['poet technologies'],
  ANT: ['anthropic']
};

function detectNewsTags(textLower) {
  const tags = [];
  if (/\b(hack|hacked|exploit|breach|stolen|drained|drain|halt|halted|delist|delisting|outage|insolvent|bankrupt)\b/.test(textLower)) {
    tags.push('SECURITY');
  }
  if (/\b(fomc|fed|powell|cpi|inflation|interest rate|rate cut|rate hike|payroll|nonfarm|tariff|tariffs|recession|treasury|gdp)\b/.test(textLower)) {
    tags.push('MACRO');
  }
  if (/\b(sec|cftc|etf|lawsuit|doj|subpoena|ban|banned|regulation|regulatory|approved|approval|settlement|fine)\b/.test(textLower)) {
    tags.push('REGULATORY');
  }
  if (/\b(earnings|guidance|revenue|eps|quarterly|q1|q2|q3|q4|profit|beat expectations|misses|outlook|forecast)\b/.test(textLower)) {
    tags.push('EARNINGS');
  }
  if (/\b(listing|binance|coinbase|okx|upgrade|hard fork|mainnet|unlock|token unlock)\b/.test(textLower)) {
    tags.push('EXCHANGE');
  }
  return tags;
}

function matchSymbols(title, desc, hintSymbols, pairSymbols) {
  const matched = new Set();
  const text = `${title} ${desc}`;
  const textLower = text.toLowerCase();

  for (const sym of pairSymbols) {
    // Direct cashtag or clean uppercase ticker match
    const base = sym.replace(/USDT$/, '');
    if (base.length >= 3 && new RegExp(`(\\$${base}\\b|\\b${base}\\b)`).test(title)) {
      if (base !== 'NOW' && base !== 'ARM' && base !== 'ANT') {
        matched.add(sym);
      } else if (title.includes(`$${base}`)) {
        matched.add(sym);
      }
    }
    const aliases = KEYWORD_ALIASES[sym] || [];
    for (const al of aliases) {
      if (new RegExp(`\\b${al.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}\\b`, 'i').test(textLower)) {
        matched.add(sym);
        break;
      }
    }
  }
  if (!matched.size && hintSymbols.length === 1) {
    matched.add(hintSymbols[0]);
  }
  return [...matched];
}

export async function fetchMarketNews(allPairs, openSymbols = new Set(), nowMs = Date.now()) {
  const pairSymbols = allPairs.map((p) => p.symbol);
  const stockSymbols = allPairs.filter((p) => p.assetClass === 'US_STOCK').map((p) => p.symbol);
  const openStocks = stockSymbols.filter((s) => openSymbols.has(s));
  const coreStocks = ['NVDA', 'AAPL', 'TSLA', 'MSFT', 'AMD', 'TSM', 'AVGO', 'INTC', 'PLTR', 'MU', 'ASML'];
  const targetStocks = [...new Set([...openStocks, ...coreStocks])].slice(0, 18);

  const chunks = [];
  for (let i = 0; i < targetStocks.length; i += 6) chunks.push(targetStocks.slice(i, i + 6));

  const jobs = [
    fetchText('https://cointelegraph.com/rss').then((x) => parseRssXml(x, 'Cointelegraph')),
    fetchText('https://decrypt.co/feed').then((x) => parseRssXml(x, 'Decrypt')),
    fetchText('https://news.google.com/rss/search?q=(FOMC+OR+CPI+OR+Fed+OR+Bitcoin+OR+crypto+ETF)+when:2d&hl=en-US&gl=US&ceid=US:en').then((x) => parseRssXml(x, 'Google News')),
    ...chunks.map((ch) =>
      fetchText(`https://feeds.finance.yahoo.com/rss/2.0/headline?s=${encodeURIComponent(ch.join(','))}&region=US&lang=en-US`)
        .then((x) => parseRssXml(x, 'Yahoo Finance', ch.length === 1 ? ch : []))
    )
  ];

  const settled = await Promise.all(jobs);
  const rawItems = settled.flat();
  const seen = new Set();
  const enriched = [];

  for (const item of rawItems) {
    const key = item.title.toLowerCase().replace(/[^a-z0-9]/g, '').slice(0, 56);
    if (!key || seen.has(key)) continue;
    seen.add(key);

    // Ignore stale articles older than 5 days
    if (nowMs - item.publishedAtMs > 5 * 86_400_000) continue;

    const tags = detectNewsTags(`${item.title} ${item.desc}`.toLowerCase());
    const symbols = matchSymbols(item.title, item.desc, item.hintSymbols, pairSymbols);
    const affectsOpen = symbols.some((s) => openSymbols.has(s));

    // Keep items relevant to our watchlist, open trades, or high-impact macro/security/regulatory
    const isRelevant = symbols.length > 0 || tags.includes('MACRO') || tags.includes('SECURITY') || tags.includes('REGULATORY');
    if (!isRelevant) continue;

    let severity = 'INFO';
    if (tags.includes('SECURITY') || tags.includes('MACRO') || tags.includes('EARNINGS')) severity = 'HIGH';
    else if (tags.includes('REGULATORY') || tags.includes('EXCHANGE')) severity = 'MEDIUM';

    enriched.push({
      title: item.title,
      url: item.url,
      source: item.source,
      publishedAtMs: item.publishedAtMs,
      symbols: symbols.slice(0, 4),
      tags,
      severity,
      affectsOpen
    });
  }

  enriched.sort((a, b) => {
    if (a.affectsOpen !== b.affectsOpen) return a.affectsOpen ? -1 : 1;
    const sevRank = { HIGH: 2, MEDIUM: 1, INFO: 0 };
    if (sevRank[a.severity] !== sevRank[b.severity]) return sevRank[b.severity] - sevRank[a.severity];
    return b.publishedAtMs - a.publishedAtMs;
  });

  return enriched.slice(0, 40);
}

export function matchNewsForSymbol(newsItems, symbol, maxItems = 2) {
  return (newsItems || [])
    .filter((n) => Array.isArray(n.symbols) && n.symbols.includes(symbol))
    .slice(0, maxItems)
    .map((n) => ({
      title: n.title,
      source: n.source,
      url: n.url,
      tags: n.tags,
      severity: n.severity,
      publishedAtMs: n.publishedAtMs
    }));
}
