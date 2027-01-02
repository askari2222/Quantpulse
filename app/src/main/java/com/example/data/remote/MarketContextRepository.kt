package com.example.data.remote

import android.util.Xml
import com.example.analysis.CryptoDerivativesSnapshot
import com.example.analysis.EarningsEvent
import com.example.analysis.NewsHeadline
import com.example.analysis.isSafeWebUrl
import com.example.config.AssetClass
import com.example.config.CryptoPair
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * 100% free, zero-API-key market context fetcher for Android:
 * - Crypto Funding Rate & 24h OI change (Binance Futures -> OKX Swap -> Bybit v5)
 * - US Stock upcoming earnings dates (TradingView public scanner)
 * - Tagged RSS news headlines (Cointelegraph, Decrypt, Google News, Yahoo Finance)
 */
class MarketContextRepository {

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    private val userAgent = "Mozilla/5.0 (compatible; QuantPulseAndroid/1.0)"
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val keywordAliases = mapOf(
        "BTCUSDT" to listOf("bitcoin", "btc", "ibit", "microstrategy", "strategy"),
        "ETHUSDT" to listOf("ethereum", "ether", "eth", "etha"),
        "SOLUSDT" to listOf("solana", "sol"),
        "XRPUSDT" to listOf("xrp", "ripple"),
        "ADAUSDT" to listOf("cardano", "ada"),
        "LINKUSDT" to listOf("chainlink"),
        "LTCUSDT" to listOf("litecoin"),
        "XLMUSDT" to listOf("stellar", "xlm"),
        "ZECUSDT" to listOf("zcash", "zec"),
        "AAPL" to listOf("apple"),
        "TSLA" to listOf("tesla"),
        "TSM" to listOf("tsmc", "taiwan semiconductor"),
        "NVDA" to listOf("nvidia"),
        "MSFT" to listOf("microsoft"),
        "AMD" to listOf("advanced micro devices", "amd"),
        "AVGO" to listOf("broadcom"),
        "INTC" to listOf("intel"),
        "PLTR" to listOf("palantir"),
        "MU" to listOf("micron"),
        "ASML" to listOf("asml"),
        "NFLX" to listOf("netflix"),
        "QCOM" to listOf("qualcomm"),
        "ARM" to listOf("arm holdings"),
        "AMAT" to listOf("applied materials"),
        "SMCI" to listOf("super micro", "supermicro"),
        "MRVL" to listOf("marvell"),
        "KLAC" to listOf("kla"),
        "LRCX" to listOf("lam research"),
        "NOW" to listOf("servicenow"),
        "RTX" to listOf("raytheon", "rtx"),
        "ZM" to listOf("zoom"),
        "APLD" to listOf("applied digital"),
        "BE" to listOf("bloom energy")
    )

    private val securityRegex = Regex("\\b(hack|hacked|exploit|exploited|breach|drain|drained|rug|rugpull|outage|halt|halted|suspend|suspended|insolvency|bankrupt|bankruptcy|depeg|depegged|attack)\\b")
    private val macroRegex = Regex("\\b(cpi|fomc|fed|federal reserve|powell|inflation|rate cut|rate hike|interest rate|payroll|nonfarm|jobs report|treasury|yield|gdp|pce|tariff|tariffs)\\b")
    private val regulatoryRegex = Regex("\\b(sec|cftc|doj|lawsuit|subpoena|indict|sanction|regulation|regulatory|ban|approval|approved|etf|spot etf|court|ruling|settlement)\\b")
    private val earningsRegex = Regex("\\b(earnings|guidance|revenue|eps|quarterly|q1|q2|q3|q4|profit|beat expectations|misses|outlook|forecast)\\b")
    private val exchangeRegex = Regex("\\b(listing|binance|coinbase|okx|upgrade|hard fork|mainnet|unlock|token unlock)\\b")

    private fun fetchText(url: String): String? {
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent)
                .get()
                .build()
            client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return null
                res.body?.string()
            }
        }.getOrNull()
    }

    private fun postJson(url: String, body: String): String? {
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent)
                .post(body.toRequestBody(jsonMediaType))
                .build()
            client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return null
                res.body?.string()
            }
        }.getOrNull()
    }

    private fun crowdingLabel(fundingPct: Double?): String {
        if (fundingPct == null || !fundingPct.isFinite()) return "NEUTRAL"
        return when {
            fundingPct >= 0.05 -> "CROWDED_LONG"
            fundingPct <= -0.05 -> "CROWDED_SHORT"
            else -> "NEUTRAL"
        }
    }

    suspend fun fetchCryptoDerivatives(symbols: List<String>): Map<String, CryptoDerivativesSnapshot> =
        withContext(Dispatchers.IO) {
            coroutineScope {
                symbols.distinct().map { sym ->
                    async {
                        val snap = fetchSingleCryptoDerivative(sym)
                        if (snap != null) sym to snap else null
                    }
                }.awaitAll().filterNotNull().toMap()
            }
        }

    private fun fetchSingleCryptoDerivative(symbol: String): CryptoDerivativesSnapshot? {
        // 1. Binance Futures (primary)
        val premRaw = fetchText("https://fapi.binance.com/fapi/v1/premiumIndex?symbol=$symbol")
        val oiRaw = fetchText("https://fapi.binance.com/futures/data/openInterestHist?symbol=$symbol&period=1h&limit=25")
        if (!premRaw.isNullOrBlank()) {
            val snap = runCatching {
                val prem = JSONObject(premRaw)
                val fundingPct = prem.optString("lastFundingRate").toDoubleOrNull()?.times(100.0)
                val nextFundingMs = prem.optLong("nextFundingTime", 0L).takeIf { it > 0L }
                var oiUsd: Double? = null
                var oiChange24hPct: Double? = null
                if (!oiRaw.isNullOrBlank() && oiRaw.trim().startsWith("[")) {
                    val arr = JSONArray(oiRaw)
                    if (arr.length() >= 2) {
                        val firstVal = arr.getJSONObject(0).optString("sumOpenInterestValue").toDoubleOrNull() ?: 0.0
                        val lastVal = arr.getJSONObject(arr.length() - 1).optString("sumOpenInterestValue").toDoubleOrNull() ?: 0.0
                        if (lastVal > 0.0) {
                            oiUsd = lastVal
                            if (firstVal > 0.0) {
                                oiChange24hPct = ((lastVal - firstVal) / firstVal) * 100.0
                            }
                        }
                    }
                }
                if (fundingPct != null || oiUsd != null) {
                    CryptoDerivativesSnapshot(
                        symbol = symbol,
                        fundingRatePct = fundingPct,
                        oiUsd = oiUsd,
                        oiChange24hPct = oiChange24hPct,
                        nextFundingMs = nextFundingMs,
                        crowdingFlag = crowdingLabel(fundingPct),
                        source = "Binance Perp"
                    )
                } else null
            }.getOrNull()
            if (snap != null) return snap
        }

        // 2. OKX Swap fallback
        val base = symbol.removeSuffix("USDT")
        val okxInst = "$base-USDT-SWAP"
        val okxFrRaw = fetchText("https://www.okx.com/api/v5/public/funding-rate?instId=$okxInst")
        val okxOiRaw = fetchText("https://www.okx.com/api/v5/rubik/stat/contracts/open-interest-volume?ccy=$base&period=1H")
        if (!okxFrRaw.isNullOrBlank()) {
            val snap = runCatching {
                val frObj = JSONObject(okxFrRaw).optJSONArray("data")?.optJSONObject(0)
                val fundingPct = frObj?.optString("fundingRate")?.toDoubleOrNull()?.times(100.0)
                val nextFundingMs = frObj?.optString("nextFundingTime")?.toLongOrNull()
                var oiUsd: Double? = null
                var oiChange24hPct: Double? = null
                if (!okxOiRaw.isNullOrBlank()) {
                    val rows = JSONObject(okxOiRaw).optJSONArray("data")
                    if (rows != null && rows.length() >= 2) {
                        val newest = rows.getJSONArray(0).optString(1).toDoubleOrNull() ?: 0.0
                        val idx = (rows.length() - 1).coerceAtMost(24)
                        val oldest = rows.getJSONArray(idx).optString(1).toDoubleOrNull() ?: 0.0
                        if (newest > 0.0) {
                            oiUsd = newest
                            if (oldest > 0.0) oiChange24hPct = ((newest - oldest) / oldest) * 100.0
                        }
                    }
                }
                if (fundingPct != null || oiUsd != null) {
                    CryptoDerivativesSnapshot(
                        symbol = symbol,
                        fundingRatePct = fundingPct,
                        oiUsd = oiUsd,
                        oiChange24hPct = oiChange24hPct,
                        nextFundingMs = nextFundingMs,
                        crowdingFlag = crowdingLabel(fundingPct),
                        source = "OKX Perp"
                    )
                } else null
            }.getOrNull()
            if (snap != null) return snap
        }

        // 3. Bybit v5 fallback
        val bybitRaw = fetchText("https://api.bybit.com/v5/market/tickers?category=linear&symbol=$symbol")
        if (!bybitRaw.isNullOrBlank()) {
            return runCatching {
                val item = JSONObject(bybitRaw)
                    .optJSONObject("result")
                    ?.optJSONArray("list")
                    ?.optJSONObject(0) ?: return null
                val fundingPct = item.optString("fundingRate").toDoubleOrNull()?.times(100.0)
                val oiUsd = item.optString("openInterestValue").toDoubleOrNull()?.takeIf { it > 0.0 }
                val nextFundingMs = item.optString("nextFundingTime").toLongOrNull()
                if (fundingPct != null || oiUsd != null) {
                    CryptoDerivativesSnapshot(
                        symbol = symbol,
                        fundingRatePct = fundingPct,
                        oiUsd = oiUsd,
                        oiChange24hPct = null,
                        nextFundingMs = nextFundingMs,
                        crowdingFlag = crowdingLabel(fundingPct),
                        source = "Bybit Perp"
                    )
                } else null
            }.getOrNull()
        }
        return null
    }

    suspend fun fetchUpcomingEarnings(
        stockSymbols: List<String>,
        openSymbols: Set<String> = emptySet(),
        nowMs: Long = System.currentTimeMillis()
    ): List<EarningsEvent> = withContext(Dispatchers.IO) {
        if (stockSymbols.isEmpty()) return@withContext emptyList()
        val payload = JSONObject().apply {
            put("filter", JSONArray().put(JSONObject().apply {
                put("left", "name")
                put("operation", "in_range")
                put("right", JSONArray(stockSymbols))
            }))
            put("columns", JSONArray(listOf("name", "earnings_release_next_date", "exchange")))
            put("range", JSONArray(listOf(0, stockSymbols.size.coerceAtLeast(30))))
        }
        val raw = postJson("https://scanner.tradingview.com/america/scan", payload.toString())
            ?: return@withContext emptyList()
        runCatching {
            val data = JSONObject(raw).optJSONArray("data") ?: return@withContext emptyList()
            val out = mutableListOf<EarningsEvent>()
            val dateFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)
            for (i in 0 until data.length()) {
                val d = data.optJSONObject(i)?.optJSONArray("d") ?: continue
                val sym = d.optString(0).trim()
                val nextSec = d.optLong(1, 0L)
                val exch = d.optString(2).trim()
                if (sym.isEmpty() || nextSec <= 0L) continue
                val tsMs = nextSec * 1000L
                val daysAway = (tsMs - nowMs) / 86_400_000.0
                if (daysAway < -1.0 || daysAway > 120.0) continue
                val utcDate = Instant.ofEpochMilli(tsMs).atOffset(ZoneOffset.UTC).toLocalDate().format(dateFmt)
                out.add(
                    EarningsEvent(
                        symbol = sym,
                        exchange = exch,
                        timestampMs = tsMs,
                        utcDate = utcDate,
                        daysAway = daysAway,
                        affectsOpen = sym in openSymbols
                    )
                )
            }
            out.sortedBy { it.timestampMs }
        }.getOrDefault(emptyList())
    }

    suspend fun fetchMarketNews(
        allPairs: List<CryptoPair>,
        openSymbols: Set<String> = emptySet(),
        nowMs: Long = System.currentTimeMillis()
    ): List<NewsHeadline> = withContext(Dispatchers.IO) {
        val pairSymbols = allPairs.map { it.symbol }
        val stockSymbols = allPairs.filter { it.assetClass == AssetClass.US_STOCK }.map { it.symbol }
        val openStocks = stockSymbols.filter { it in openSymbols }
        val coreStocks = listOf("NVDA", "AAPL", "TSLA", "MSFT", "AMD", "TSM", "AVGO", "INTC", "PLTR", "MU", "ASML")
        val targetStocks = (openStocks + coreStocks).distinct().take(18)
        val chunks = targetStocks.chunked(6)

        val rawItems = coroutineScope {
            val jobs = buildList {
                add(async { parseRssXml(fetchText("https://cointelegraph.com/rss"), "Cointelegraph", emptyList()) })
                add(async { parseRssXml(fetchText("https://decrypt.co/feed"), "Decrypt", emptyList()) })
                add(async {
                    parseRssXml(
                        fetchText("https://news.google.com/rss/search?q=(FOMC+OR+CPI+OR+Fed+OR+Bitcoin+OR+crypto+ETF)+when:2d&hl=en-US&gl=US&ceid=US:en"),
                        "Google News",
                        emptyList()
                    )
                })
                chunks.forEach { ch ->
                    add(async {
                        val query = URLEncoder.encode(ch.joinToString(","), "UTF-8")
                        val url = "https://feeds.finance.yahoo.com/rss/2.0/headline?s=$query&region=US&lang=en-US"
                        parseRssXml(fetchText(url), "Yahoo Finance", if (ch.size == 1) ch else emptyList())
                    })
                }
            }
            jobs.awaitAll().flatten()
        }

        val seen = HashSet<String>()
        val enriched = mutableListOf<NewsHeadline>()
        for (item in rawItems) {
            val key = item.title.lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "").take(56)
            if (key.isEmpty() || !seen.add(key)) continue
            if (nowMs - item.publishedAtMs > 5L * 86_400_000L) continue

            val tags = detectTags("${item.title} ${item.desc}".lowercase(Locale.US))
            val symbols = matchSymbols(item.title, item.desc, item.hintSymbols, pairSymbols)
            val affectsOpen = symbols.any { it in openSymbols }
            val isRelevant = symbols.isNotEmpty() || "MACRO" in tags || "SECURITY" in tags || "REGULATORY" in tags
            if (!isRelevant) continue

            val severity = when {
                "SECURITY" in tags || "MACRO" in tags || "EARNINGS" in tags -> "HIGH"
                "REGULATORY" in tags || "EXCHANGE" in tags -> "MEDIUM"
                else -> "INFO"
            }
            enriched.add(
                NewsHeadline(
                    title = item.title,
                    url = item.url,
                    source = item.source,
                    publishedAtMs = item.publishedAtMs,
                    symbols = symbols.take(4),
                    tags = tags,
                    severity = severity,
                    affectsOpen = affectsOpen
                )
            )
        }

        enriched.sortedWith(
            compareByDescending<NewsHeadline> { it.affectsOpen }
                .thenByDescending { sevRank(it.severity) }
                .thenByDescending { it.publishedAtMs }
        ).take(40)
    }

    private fun sevRank(severity: String): Int = when (severity) {
        "HIGH" -> 2
        "MEDIUM" -> 1
        else -> 0
    }

    private fun detectTags(textLower: String): List<String> = buildList {
        if (securityRegex.containsMatchIn(textLower)) add("SECURITY")
        if (macroRegex.containsMatchIn(textLower)) add("MACRO")
        if (regulatoryRegex.containsMatchIn(textLower)) add("REGULATORY")
        if (earningsRegex.containsMatchIn(textLower)) add("EARNINGS")
        if (exchangeRegex.containsMatchIn(textLower)) add("EXCHANGE")
    }

    private fun matchSymbols(
        title: String,
        desc: String,
        hintSymbols: List<String>,
        pairSymbols: List<String>
    ): List<String> {
        val matched = LinkedHashSet<String>()
        val textLower = "$title $desc".lowercase(Locale.US)
        for (sym in pairSymbols) {
            val base = sym.removeSuffix("USDT")
            if (base.length >= 3) {
                val pattern = if (base == "NOW" || base == "ARM" || base == "ANT") {
                    Regex("\\$$base\\b")
                } else {
                    Regex("(\\$${Regex.escape(base)}\\b|\\b${Regex.escape(base)}\\b)")
                }
                if (pattern.containsMatchIn(title)) {
                    matched.add(sym)
                }
            }
            val aliases = keywordAliases[sym].orEmpty()
            if (aliases.any { al -> Regex("\\b${Regex.escape(al)}\\b", RegexOption.IGNORE_CASE).containsMatchIn(textLower) }) {
                matched.add(sym)
            }
        }
        if (matched.isEmpty() && hintSymbols.size == 1) {
            matched.add(hintSymbols[0])
        }
        return matched.toList()
    }

    private data class RawRssItem(
        val title: String,
        val url: String,
        val source: String,
        val desc: String,
        val publishedAtMs: Long,
        val hintSymbols: List<String>
    )

    private fun parseRssXml(xmlText: String?, fallbackSource: String, hintSymbols: List<String>): List<RawRssItem> {
        if (xmlText.isNullOrBlank()) return emptyList()
        return runCatching {
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(StringReader(xmlText))

            val out = mutableListOf<RawRssItem>()
            var inItem = false
            var tag = ""
            var title = ""
            var link = ""
            var desc = ""
            var pubDate = ""
            var src = ""

            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT && out.size < 25) {
                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        tag = parser.name?.lowercase(Locale.US).orEmpty()
                        if (tag == "item" || tag == "entry") {
                            inItem = true
                            title = ""
                            link = ""
                            desc = ""
                            pubDate = ""
                            src = ""
                        } else if (inItem && tag == "link") {
                            val href = parser.getAttributeValue(null, "href")
                            if (!href.isNullOrBlank()) link = href.trim()
                        }
                    }
                    XmlPullParser.TEXT -> {
                        if (inItem) {
                            val txt = parser.text.orEmpty()
                            when (tag) {
                                "title" -> title += txt
                                "link" -> if (link.isBlank()) link += txt
                                "description", "summary" -> desc += txt
                                "pubdate", "published", "updated" -> pubDate += txt
                                "source" -> src += txt
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val endName = parser.name?.lowercase(Locale.US).orEmpty()
                        if (endName == "item" || endName == "entry") {
                            val cleanTitle = cleanHtml(title).trim()
                            val cleanLink = link.trim()
                            if (cleanTitle.length >= 10 && isSafeWebUrl(cleanLink)) {
                                out.add(
                                    RawRssItem(
                                        title = cleanTitle.take(180),
                                        url = cleanLink,
                                        source = cleanHtml(src).trim().ifEmpty { fallbackSource },
                                        desc = cleanHtml(desc).trim().take(240),
                                        publishedAtMs = parsePubDateMs(pubDate.trim()),
                                        hintSymbols = hintSymbols
                                    )
                                )
                            }
                            inItem = false
                        }
                        tag = ""
                    }
                }
                eventType = parser.next()
            }
            out
        }.getOrDefault(emptyList())
    }

    private fun cleanHtml(raw: String): String {
        return raw
            .replace(Regex("<[^>]+>"), " ")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace(Regex("\\s+"), " ")
    }

    private fun parsePubDateMs(raw: String): Long {
        if (raw.isBlank()) return System.currentTimeMillis()
        runCatching { return ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }
        runCatching { return Instant.parse(raw).toEpochMilli() }
        runCatching { return ZonedDateTime.parse(raw, DateTimeFormatter.ISO_DATE_TIME).toInstant().toEpochMilli() }
        return System.currentTimeMillis()
    }
}
