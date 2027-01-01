package com.example.data.remote

import android.util.Log
import com.example.config.Timeframe
import com.example.data.local.CandleEntity
import com.example.data.local.LiveTickerEntity
import com.example.data.local.QuantDao
import com.example.data.model.Candle
import com.example.data.model.DataSourceType
import com.example.data.model.LiveTickerSnapshot
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.TimeUnit

data class MarketRefreshResult(
    val success: Boolean,
    val updatedPairs: Int,
    val updatedCandles: Int,
    val exchange: String,
    val fetchedAtMs: Long,
    val message: String
)

class MarketDataRepository(
    private val dao: QuantDao
) {
    private val okHttp = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val yahooOkHttp = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val req = chain.request().newBuilder()
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
                )
                .header("Accept", "application/json")
                .build()
            chain.proceed(req)
        }
        .build()

    private val moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private fun <T> buildService(baseUrl: String, clazz: Class<T>, client: OkHttpClient = okHttp): T {
        val normalized = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"
        return Retrofit.Builder()
            .baseUrl(normalized)
            .client(client)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(clazz)
    }

    suspend fun refreshLiveMarketData(
        symbols: List<String>,
        baseUrl: String,
        exchangeName: String,
        candleLimit: Int = 300
    ): MarketRefreshResult {
        val now = System.currentTimeMillis()
        val notes = mutableListOf<String>()

        // 1. Try configured Binance endpoint + official global Binance Vision mirror
        val binanceMirrors = listOf(
            (if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/") to exchangeName,
            "https://data-api.binance.vision/" to "Binance Vision"
        ).distinctBy { it.first }

        for ((url, label) in binanceMirrors) {
            val attempt = tryBinanceEndpoint(url, label, symbols, candleLimit, now)
            if (attempt.success) {
                val prefix = if (notes.isNotEmpty()) "${notes.joinToString("; ")}; " else ""
                return attempt.copy(message = "$prefix${attempt.message}")
            } else {
                notes.add("$label: ${attempt.message}")
            }
        }

        // 2. Fallback to OKX Public Market API (supports all 8 pairs, broad global availability)
        val okxAttempt = tryOkxEndpoint(symbols, candleLimit, now)
        if (okxAttempt.success) {
            return okxAttempt.copy(
                message = "Primary Binance restricted (${notes.firstOrNull().orEmpty()}); ${okxAttempt.message}"
            )
        } else {
            notes.add("OKX: ${okxAttempt.message}")
        }

        // 3. Fallback to Gate.io Public Spot API (supports all 8 pairs)
        val gateAttempt = tryGateEndpoint(symbols, candleLimit, now)
        if (gateAttempt.success) {
            return gateAttempt.copy(
                message = "Primary Binance restricted; ${gateAttempt.message}"
            )
        } else {
            notes.add("Gate.io: ${gateAttempt.message}")
        }

        // 4. Last fallback: Binance.US
        val usAttempt = tryBinanceEndpoint("https://api.binance.us/", "Binance.US", symbols, candleLimit, now)
        if (usAttempt.success) {
            return usAttempt.copy(
                message = "Primary Binance restricted; ${usAttempt.message}"
            )
        } else {
            notes.add("Binance.US: ${usAttempt.message}")
        }

        return MarketRefreshResult(
            success = false,
            updatedPairs = 0,
            updatedCandles = 0,
            exchange = exchangeName,
            fetchedAtMs = now,
            message = "All live exchange feeds unavailable (${notes.lastOrNull().orEmpty()}). Historical & screenshot modes remain active."
        )
    }

    private suspend fun tryBinanceEndpoint(
        url: String,
        label: String,
        symbols: List<String>,
        candleLimit: Int,
        now: Long
    ): MarketRefreshResult {
        return try {
            val api = buildService(url, BinanceApiService::class.java)
            val symbolsJson = symbols.joinToString(prefix = "[\"", postfix = "\"]", separator = "\",\"")
            val tickerResp = api.getTickers24hr(symbolsJson)

            if (tickerResp.code() == 451 || tickerResp.code() == 403) {
                return MarketRefreshResult(
                    success = false,
                    updatedPairs = 0,
                    updatedCandles = 0,
                    exchange = label,
                    fetchedAtMs = now,
                    message = "HTTP ${tickerResp.code()} (region restricted)"
                )
            }
            if (tickerResp.code() == 429 || tickerResp.code() == 418) {
                return MarketRefreshResult(
                    success = false,
                    updatedPairs = 0,
                    updatedCandles = 0,
                    exchange = label,
                    fetchedAtMs = now,
                    message = "HTTP ${tickerResp.code()} rate limit"
                )
            }

            val tickerEntities = mutableListOf<LiveTickerEntity>()
            if (tickerResp.isSuccessful) {
                tickerResp.body().orEmpty().mapNotNullTo(tickerEntities) { dto ->
                    val last = dto.lastPrice?.toDoubleOrNull() ?: return@mapNotNullTo null
                    LiveTickerEntity(
                        symbol = dto.symbol,
                        lastPrice = last,
                        priceChangePct24h = dto.priceChangePercent?.toDoubleOrNull() ?: 0.0,
                        volume24h = dto.volume?.toDoubleOrNull() ?: 0.0,
                        quoteVolume24h = dto.quoteVolume?.toDoubleOrNull() ?: 0.0,
                        high24h = dto.highPrice?.toDoubleOrNull() ?: last,
                        low24h = dto.lowPrice?.toDoubleOrNull() ?: last,
                        exchange = label,
                        fetchedAtMs = now
                    )
                }
            } else if (tickerResp.code() == 400) {
                // One of the custom symbols isn't listed; query individually
                for (sym in symbols) {
                    delay(40L)
                    val single = api.getSingleTicker24hr(sym)
                    if (single.isSuccessful) {
                        val dto = single.body()
                        val last = dto?.lastPrice?.toDoubleOrNull()
                        if (dto != null && last != null) {
                            tickerEntities.add(
                                LiveTickerEntity(
                                    symbol = dto.symbol,
                                    lastPrice = last,
                                    priceChangePct24h = dto.priceChangePercent?.toDoubleOrNull() ?: 0.0,
                                    volume24h = dto.volume?.toDoubleOrNull() ?: 0.0,
                                    quoteVolume24h = dto.quoteVolume?.toDoubleOrNull() ?: 0.0,
                                    high24h = dto.highPrice?.toDoubleOrNull() ?: last,
                                    low24h = dto.lowPrice?.toDoubleOrNull() ?: last,
                                    exchange = label,
                                    fetchedAtMs = now
                                )
                            )
                        }
                    }
                }
            }

            if (tickerEntities.isNotEmpty()) {
                dao.insertLiveTickers(tickerEntities)
            }

            var totalCandles = 0
            for (symbol in symbols) {
                for (tf in listOf(Timeframe.D1, Timeframe.H4, Timeframe.H1, Timeframe.M15)) {
                    delay(55L)
                    val klinesResp = api.getKlines(
                        symbol = symbol,
                        interval = tf.binanceInterval,
                        limit = candleLimit
                    )
                    if (klinesResp.code() == 451 || klinesResp.code() == 403) {
                        return MarketRefreshResult(
                            success = false,
                            updatedPairs = 0,
                            updatedCandles = 0,
                            exchange = label,
                            fetchedAtMs = now,
                            message = "HTTP ${klinesResp.code()} (region restricted)"
                        )
                    }
                    if (klinesResp.isSuccessful) {
                        val rawRows = klinesResp.body().orEmpty()
                        val fetchTime = System.currentTimeMillis()
                        val entities = rawRows.mapNotNull { row ->
                            if (row.size < 7) return@mapNotNull null
                            val openTime = (row[0] as? Number)?.toLong() ?: return@mapNotNull null
                            val open = row[1].toString().toDoubleOrNull() ?: return@mapNotNull null
                            val high = row[2].toString().toDoubleOrNull() ?: return@mapNotNull null
                            val low = row[3].toString().toDoubleOrNull() ?: return@mapNotNull null
                            val close = row[4].toString().toDoubleOrNull() ?: return@mapNotNull null
                            val volume = row[5].toString().toDoubleOrNull() ?: 0.0
                            val closeTime = (row[6] as? Number)?.toLong() ?: (openTime + tf.intervalMs - 1L)
                            CandleEntity(
                                symbol = symbol,
                                timeframeCode = tf.code,
                                timestampMs = openTime,
                                sourceType = DataSourceType.BINANCE_LIVE.name,
                                exchange = label,
                                open = open,
                                high = high,
                                low = low,
                                close = close,
                                volume = volume,
                                isClosed = fetchTime >= closeTime
                            )
                        }
                        if (entities.isNotEmpty()) {
                            dao.deleteCandlesBySource(symbol, tf.code, DataSourceType.BINANCE_LIVE.name)
                            dao.insertCandles(entities)
                            totalCandles += entities.size
                        }
                    }
                }
            }

            if (tickerEntities.isEmpty() && totalCandles == 0) {
                MarketRefreshResult(
                    success = false,
                    updatedPairs = 0,
                    updatedCandles = 0,
                    exchange = label,
                    fetchedAtMs = now,
                    message = "HTTP ${tickerResp.code()}"
                )
            } else {
                MarketRefreshResult(
                    success = true,
                    updatedPairs = tickerEntities.size,
                    updatedCandles = totalCandles,
                    exchange = label,
                    fetchedAtMs = now,
                    message = "Synced ${tickerEntities.size} pairs & $totalCandles candles from $label."
                )
            }
        } catch (e: Exception) {
            Log.w("MarketDataRepo", "$label failed: ${e.message}")
            MarketRefreshResult(
                success = false,
                updatedPairs = 0,
                updatedCandles = 0,
                exchange = label,
                fetchedAtMs = now,
                message = e.localizedMessage ?: "Connection failed"
            )
        }
    }

    private suspend fun tryOkxEndpoint(
        symbols: List<String>,
        candleLimit: Int,
        now: Long
    ): MarketRefreshResult {
        val label = "OKX"
        return try {
            val api = buildService("https://www.okx.com/", OkxApiService::class.java)
            val tickersResp = api.getSpotTickers("SPOT")
            if (!tickersResp.isSuccessful) {
                return MarketRefreshResult(false, 0, 0, label, now, "HTTP ${tickersResp.code()}")
            }

            val okxByInstId = tickersResp.body()?.data.orEmpty().associateBy { it.instId.orEmpty() }
            val tickerEntities = symbols.mapNotNull { sym ->
                val instId = toHyphenPair(sym)
                val dto = okxByInstId[instId] ?: return@mapNotNull null
                val last = dto.last?.toDoubleOrNull() ?: return@mapNotNull null
                val open24 = dto.open24h?.toDoubleOrNull()
                val chgPct = if (open24 != null && open24 > 0.0) ((last - open24) / open24) * 100.0 else 0.0
                LiveTickerEntity(
                    symbol = sym,
                    lastPrice = last,
                    priceChangePct24h = chgPct,
                    volume24h = dto.vol24h?.toDoubleOrNull() ?: 0.0,
                    quoteVolume24h = dto.volCcy24h?.toDoubleOrNull() ?: 0.0,
                    high24h = dto.high24h?.toDoubleOrNull() ?: last,
                    low24h = dto.low24h?.toDoubleOrNull() ?: last,
                    exchange = label,
                    fetchedAtMs = now
                )
            }
            if (tickerEntities.isNotEmpty()) {
                dao.insertLiveTickers(tickerEntities)
            }

            var totalCandles = 0
            for (sym in symbols) {
                val instId = toHyphenPair(sym)
                for (tf in listOf(Timeframe.D1, Timeframe.H4, Timeframe.H1, Timeframe.M15)) {
                    delay(65L)
                    val bar = when (tf) {
                        Timeframe.M15 -> "15m"
                        Timeframe.H1 -> "1H"
                        Timeframe.H4 -> "4H"
                        Timeframe.D1 -> "1D"
                    }
                    val resp = api.getCandles(instId, bar, candleLimit.coerceAtMost(300))
                    if (resp.isSuccessful) {
                        val rows = resp.body()?.data.orEmpty()
                        val entities = rows.mapNotNull { r ->
                            if (r.size < 6) return@mapNotNull null
                            val ts = r[0].toLongOrNull() ?: return@mapNotNull null
                            val open = r[1].toDoubleOrNull() ?: return@mapNotNull null
                            val high = r[2].toDoubleOrNull() ?: return@mapNotNull null
                            val low = r[3].toDoubleOrNull() ?: return@mapNotNull null
                            val close = r[4].toDoubleOrNull() ?: return@mapNotNull null
                            val vol = r[5].toDoubleOrNull() ?: 0.0
                            val confirm = r.getOrNull(8) != "0"
                            CandleEntity(
                                symbol = sym,
                                timeframeCode = tf.code,
                                timestampMs = ts,
                                sourceType = DataSourceType.BINANCE_LIVE.name,
                                exchange = label,
                                open = open,
                                high = high,
                                low = low,
                                close = close,
                                volume = vol,
                                isClosed = confirm
                            )
                        }.sortedBy { it.timestampMs }
                        if (entities.isNotEmpty()) {
                            dao.deleteCandlesBySource(sym, tf.code, DataSourceType.BINANCE_LIVE.name)
                            dao.insertCandles(entities)
                            totalCandles += entities.size
                        }
                    }
                }
            }

            if (tickerEntities.isEmpty() && totalCandles == 0) {
                MarketRefreshResult(false, 0, 0, label, now, "No OKX pairs matched")
            } else {
                MarketRefreshResult(
                    success = true,
                    updatedPairs = tickerEntities.size,
                    updatedCandles = totalCandles,
                    exchange = label,
                    fetchedAtMs = now,
                    message = "Synced ${tickerEntities.size} pairs & $totalCandles candles from $label."
                )
            }
        } catch (e: Exception) {
            Log.w("MarketDataRepo", "OKX failed: ${e.message}")
            MarketRefreshResult(false, 0, 0, label, now, e.localizedMessage ?: "Connection failed")
        }
    }

    private suspend fun tryGateEndpoint(
        symbols: List<String>,
        candleLimit: Int,
        now: Long
    ): MarketRefreshResult {
        val label = "Gate.io"
        return try {
            val api = buildService("https://api.gateio.ws/", GateApiService::class.java)
            val tickersResp = api.getTickers()
            if (!tickersResp.isSuccessful) {
                return MarketRefreshResult(false, 0, 0, label, now, "HTTP ${tickersResp.code()}")
            }

            val gateByPair = tickersResp.body().orEmpty().associateBy { it.currency_pair.orEmpty() }
            val tickerEntities = symbols.mapNotNull { sym ->
                val pair = toUnderscorePair(sym)
                val dto = gateByPair[pair] ?: return@mapNotNull null
                val last = dto.last?.toDoubleOrNull() ?: return@mapNotNull null
                LiveTickerEntity(
                    symbol = sym,
                    lastPrice = last,
                    priceChangePct24h = dto.change_percentage?.toDoubleOrNull() ?: 0.0,
                    volume24h = dto.base_volume?.toDoubleOrNull() ?: 0.0,
                    quoteVolume24h = dto.quote_volume?.toDoubleOrNull() ?: 0.0,
                    high24h = dto.high_24h?.toDoubleOrNull() ?: last,
                    low24h = dto.low_24h?.toDoubleOrNull() ?: last,
                    exchange = label,
                    fetchedAtMs = now
                )
            }
            if (tickerEntities.isNotEmpty()) {
                dao.insertLiveTickers(tickerEntities)
            }

            var totalCandles = 0
            for (sym in symbols) {
                val pair = toUnderscorePair(sym)
                for (tf in listOf(Timeframe.D1, Timeframe.H4, Timeframe.H1, Timeframe.M15)) {
                    delay(65L)
                    val resp = api.getCandlesticks(pair, tf.binanceInterval, candleLimit.coerceAtMost(300))
                    if (resp.isSuccessful) {
                        val rows = resp.body().orEmpty()
                        val fetchTime = System.currentTimeMillis()
                        val entities = rows.mapNotNull { r ->
                            // Gate.io format: [ts_sec, quote_vol, close, high, low, open, base_vol, window_closed]
                            if (r.size < 6) return@mapNotNull null
                            val tsSec = r[0].toLongOrNull() ?: return@mapNotNull null
                            val tsMs = tsSec * 1000L
                            val close = r[2].toDoubleOrNull() ?: return@mapNotNull null
                            val high = r[3].toDoubleOrNull() ?: return@mapNotNull null
                            val low = r[4].toDoubleOrNull() ?: return@mapNotNull null
                            val open = r[5].toDoubleOrNull() ?: return@mapNotNull null
                            val vol = r.getOrNull(6)?.toDoubleOrNull() ?: r[1].toDoubleOrNull() ?: 0.0
                            val closed = r.getOrNull(7)?.equals("true", ignoreCase = true)
                                ?: (fetchTime >= tsMs + tf.intervalMs)
                            CandleEntity(
                                symbol = sym,
                                timeframeCode = tf.code,
                                timestampMs = tsMs,
                                sourceType = DataSourceType.BINANCE_LIVE.name,
                                exchange = label,
                                open = open,
                                high = high,
                                low = low,
                                close = close,
                                volume = vol,
                                isClosed = closed
                            )
                        }.sortedBy { it.timestampMs }
                        if (entities.isNotEmpty()) {
                            dao.deleteCandlesBySource(sym, tf.code, DataSourceType.BINANCE_LIVE.name)
                            dao.insertCandles(entities)
                            totalCandles += entities.size
                        }
                    }
                }
            }

            if (tickerEntities.isEmpty() && totalCandles == 0) {
                MarketRefreshResult(false, 0, 0, label, now, "No Gate.io pairs matched")
            } else {
                MarketRefreshResult(
                    success = true,
                    updatedPairs = tickerEntities.size,
                    updatedCandles = totalCandles,
                    exchange = label,
                    fetchedAtMs = now,
                    message = "Synced ${tickerEntities.size} pairs & $totalCandles candles from $label."
                )
            }
        } catch (e: Exception) {
            Log.w("MarketDataRepo", "Gate.io failed: ${e.message}")
            MarketRefreshResult(false, 0, 0, label, now, e.localizedMessage ?: "Connection failed")
        }
    }

    private fun toHyphenPair(symbol: String): String = when {
        symbol.endsWith("USDT") -> "${symbol.removeSuffix("USDT")}-USDT"
        symbol.endsWith("USD") -> "${symbol.removeSuffix("USD")}-USD"
        else -> symbol
    }

    private fun toUnderscorePair(symbol: String): String = when {
        symbol.endsWith("USDT") -> "${symbol.removeSuffix("USDT")}_USDT"
        symbol.endsWith("USD") -> "${symbol.removeSuffix("USD")}_USD"
        else -> symbol
    }

    suspend fun refreshUsStocksData(symbols: List<String>): MarketRefreshResult {
        val now = System.currentTimeMillis()
        if (symbols.isEmpty()) {
            return MarketRefreshResult(false, 0, 0, "Yahoo Finance", now, "No stock symbols configured.")
        }

        val api1 = buildService("https://query1.finance.yahoo.com/", YahooFinanceApiService::class.java, yahooOkHttp)
        val api2 = buildService("https://query2.finance.yahoo.com/", YahooFinanceApiService::class.java, yahooOkHttp)
        val semaphore = Semaphore(4)

        val perSymbolResults = coroutineScope {
            symbols.mapIndexed { idx, sym ->
                async {
                    semaphore.withPermit {
                        if (idx > 0) delay(35L)
                        fetchSingleStock(sym, api1, api2, now)
                    }
                }
            }.awaitAll()
        }

        val tickers = perSymbolResults.mapNotNull { it.ticker }
        val totalCandles = perSymbolResults.sumOf { it.candleCount }
        val updatedStocks = perSymbolResults.count { it.candleCount > 0 || it.ticker != null }
        val missingSymbols = perSymbolResults.filter { it.candleCount == 0 && it.ticker == null }.map { it.symbol }

        if (tickers.isNotEmpty()) {
            dao.insertLiveTickers(tickers)
        }

        if (updatedStocks == 0) {
            return MarketRefreshResult(
                success = false,
                updatedPairs = 0,
                updatedCandles = 0,
                exchange = "Yahoo Finance",
                fetchedAtMs = now,
                message = "US stocks feed unavailable right now. Cached candles remain active."
            )
        }

        val missingNote = if (missingSymbols.isNotEmpty()) {
            " (${missingSymbols.size} unavailable: ${missingSymbols.take(4).joinToString()}${if (missingSymbols.size > 4) "..." else ""})"
        } else ""

        return MarketRefreshResult(
            success = true,
            updatedPairs = updatedStocks,
            updatedCandles = totalCandles,
            exchange = "Yahoo Finance",
            fetchedAtMs = now,
            message = "Synced $updatedStocks/${symbols.size} US stocks & $totalCandles bars from Yahoo Finance$missingNote."
        )
    }

    private data class SingleStockSync(
        val symbol: String,
        val ticker: LiveTickerEntity?,
        val candleCount: Int
    )

    private suspend fun fetchSingleStock(
        symbol: String,
        primary: YahooFinanceApiService,
        fallback: YahooFinanceApiService,
        now: Long
    ): SingleStockSync {
        val resp15m = fetchYahooChartWithFallback(symbol, "15m", "1mo", primary, fallback)
        val resp1h = fetchYahooChartWithFallback(symbol, "1h", "1y", primary, fallback)
        val resp1d = fetchYahooChartWithFallback(symbol, "1d", "2y", primary, fallback)

        val bars15m = resp15m?.let { parseYahooCandles(symbol, Timeframe.M15, it, now) }.orEmpty()
        val bars1h = resp1h?.let { parseYahooCandles(symbol, Timeframe.H1, it, now) }.orEmpty()
        val bars4h = if (bars1h.isNotEmpty()) aggregate1hTo4hStockCandles(symbol, bars1h, now) else emptyList()
        val bars1d = resp1d?.let { parseYahooCandles(symbol, Timeframe.D1, it, now) }.orEmpty()

        var inserted = 0
        if (bars15m.isNotEmpty()) {
            dao.deleteCandlesBySource(symbol, Timeframe.M15.code, DataSourceType.YAHOO_LIVE.name)
            dao.insertCandles(bars15m)
            inserted += bars15m.size
        }
        if (bars1h.isNotEmpty()) {
            dao.deleteCandlesBySource(symbol, Timeframe.H1.code, DataSourceType.YAHOO_LIVE.name)
            dao.insertCandles(bars1h)
            inserted += bars1h.size
        }
        if (bars4h.isNotEmpty()) {
            dao.deleteCandlesBySource(symbol, Timeframe.H4.code, DataSourceType.YAHOO_LIVE.name)
            dao.insertCandles(bars4h)
            inserted += bars4h.size
        }
        if (bars1d.isNotEmpty()) {
            dao.deleteCandlesBySource(symbol, Timeframe.D1.code, DataSourceType.YAHOO_LIVE.name)
            dao.insertCandles(bars1d)
            inserted += bars1d.size
        }

        val meta = resp15m?.meta ?: resp1h?.meta ?: resp1d?.meta
        val lastBar = bars15m.lastOrNull() ?: bars1h.lastOrNull() ?: bars1d.lastOrNull()
        val lastPrice = meta?.regularMarketPrice?.takeIf { it > 0.0 } ?: lastBar?.close
        val ticker = if (lastPrice != null && lastPrice > 0.0) {
            val prevClose = meta?.chartPreviousClose?.takeIf { it > 0.0 }
                ?: meta?.previousClose?.takeIf { it > 0.0 }
                ?: bars1h.lastOrNull { it.timestampMs < (lastBar?.timestampMs ?: now) }?.close
            val chgPct = if (prevClose != null && prevClose > 0.0) {
                ((lastPrice - prevClose) / prevClose) * 100.0
            } else 0.0
            val exchTag = meta?.exchangeName?.takeIf { it.isNotBlank() }?.let { "Yahoo ($it)" } ?: "Yahoo Finance"
            LiveTickerEntity(
                symbol = symbol,
                lastPrice = lastPrice,
                priceChangePct24h = chgPct,
                volume24h = meta?.regularMarketVolume ?: lastBar?.volume ?: 0.0,
                quoteVolume24h = 0.0,
                high24h = meta?.regularMarketDayHigh ?: lastBar?.high ?: lastPrice,
                low24h = meta?.regularMarketDayLow ?: lastBar?.low ?: lastPrice,
                exchange = exchTag,
                fetchedAtMs = now
            )
        } else null

        return SingleStockSync(symbol, ticker, inserted)
    }

    private suspend fun fetchYahooChartWithFallback(
        symbol: String,
        interval: String,
        range: String,
        primary: YahooFinanceApiService,
        fallback: YahooFinanceApiService
    ): YahooChartResult? {
        for (api in listOf(primary, fallback)) {
            try {
                val resp = api.getChart(symbol = symbol, interval = interval, range = range, includePrePost = false)
                if (resp.isSuccessful) {
                    val result = resp.body()?.chart?.result?.firstOrNull()
                    if (result != null && !result.timestamp.isNullOrEmpty()) {
                        return result
                    }
                } else if (resp.code() == 404 || resp.code() == 400) {
                    // Ticker doesn't exist on Yahoo — no need to retry on query2
                    return null
                }
            } catch (e: Exception) {
                Log.w("MarketDataRepo", "Yahoo $interval fetch failed for $symbol: ${e.message}")
            }
        }
        return null
    }

    private fun parseYahooCandles(
        symbol: String,
        tf: Timeframe,
        result: YahooChartResult,
        now: Long
    ): List<CandleEntity> {
        val timestamps = result.timestamp.orEmpty()
        val quote = result.indicators?.quote?.firstOrNull() ?: return emptyList()
        val opens = quote.open.orEmpty()
        val highs = quote.high.orEmpty()
        val lows = quote.low.orEmpty()
        val closes = quote.close.orEmpty()
        val volumes = quote.volume.orEmpty()
        val exchLabel = result.meta?.exchangeName?.takeIf { it.isNotBlank() }?.let { "Yahoo ($it)" } ?: "Yahoo Finance"

        val out = ArrayList<CandleEntity>(timestamps.size)
        for (idx in timestamps.indices) {
            val tsSec = timestamps[idx] ?: continue
            val o = opens.getOrNull(idx) ?: continue
            val h = highs.getOrNull(idx) ?: continue
            val l = lows.getOrNull(idx) ?: continue
            val c = closes.getOrNull(idx) ?: continue
            if (o <= 0.0 || h <= 0.0 || l <= 0.0 || c <= 0.0) continue
            val v = (volumes.getOrNull(idx) ?: 0L).toDouble().coerceAtLeast(0.0)
            val tsMs = tsSec * 1000L
            val isLast = idx == timestamps.lastIndex
            val isClosed = !isLast || now >= (tsMs + tf.intervalMs)

            out.add(
                CandleEntity(
                    symbol = symbol,
                    timeframeCode = tf.code,
                    timestampMs = tsMs,
                    sourceType = DataSourceType.YAHOO_LIVE.name,
                    exchange = exchLabel,
                    open = o,
                    high = maxOf(h, o, c),
                    low = minOf(l, o, c),
                    close = c,
                    volume = v,
                    isClosed = isClosed
                )
            )
        }
        return out.sortedBy { it.timestampMs }
    }

    /**
     * Deterministically aggregates 1H regular-session US stock candles into 4H session blocks
     * (morning 4h block + afternoon 3h block per ET trading day), mirroring TradingView 4H charts.
     */
    private fun aggregate1hTo4hStockCandles(
        symbol: String,
        bars1h: List<CandleEntity>,
        now: Long
    ): List<CandleEntity> {
        val nyTz = TimeZone.getTimeZone("America/New_York")
        val cal = Calendar.getInstance(nyTz)
        val byDay = linkedMapOf<Int, MutableList<CandleEntity>>()

        for (bar in bars1h) {
            cal.timeInMillis = bar.timestampMs
            val dayKey = cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR)
            byDay.getOrPut(dayKey) { mutableListOf() }.add(bar)
        }

        val dayKeys = byDay.keys.toList()
        val lastDayKey = dayKeys.lastOrNull()
        val out = mutableListOf<CandleEntity>()

        for ((dayKey, dayBars) in byDay) {
            val chunks = dayBars.sortedBy { it.timestampMs }.chunked(4)
            chunks.forEachIndexed { cIdx, chunk ->
                val isVeryLastChunk = (dayKey == lastDayKey) && (cIdx == chunks.lastIndex)
                val first = chunk.first()
                val last = chunk.last()
                val isClosed = !isVeryLastChunk || (last.isClosed && (now >= first.timestampMs + Timeframe.H4.intervalMs || chunk.size >= 3))
                out.add(
                    CandleEntity(
                        symbol = symbol,
                        timeframeCode = Timeframe.H4.code,
                        timestampMs = first.timestampMs,
                        sourceType = DataSourceType.YAHOO_LIVE.name,
                        exchange = first.exchange,
                        open = first.open,
                        high = chunk.maxOf { it.high },
                        low = chunk.minOf { it.low },
                        close = last.close,
                        volume = chunk.sumOf { it.volume },
                        isClosed = isClosed
                    )
                )
            }
        }
        return out
    }

    /**
     * Loads the most recent [limit] candles per source for dashboard/indicator calculations,
     * keeping heap usage small even when 20,000+ historical candles are stored on disk.
     */
    suspend fun loadRecentCombinedCandles(
        symbol: String,
        timeframe: Timeframe,
        limit: Int = 1500
    ): Pair<List<Candle>, List<String>> {
        val historical = dao.getRecentCandlesBySource(
            symbol, timeframe.code, DataSourceType.HISTORICAL_UPLOAD.name, limit
        ).map { it.toDomain() }

        val live = dao.getRecentLiveCandles(
            symbol, timeframe.code, DataSourceType.HISTORICAL_UPLOAD.name, limit
        ).map { it.toDomain() }

        val combinedMap = sortedMapOf<Long, Candle>()
        historical.forEach { combinedMap[it.timestampMs] = it }
        live.forEach { candle ->
            if (!combinedMap.containsKey(candle.timestampMs)) {
                combinedMap[candle.timestampMs] = candle
            }
        }

        val sources = (historical + live).map { "${it.exchange} (${it.source.label})" }.distinct()
        return combinedMap.values.toList() to sources
    }

    /**
     * Merges full historical uploaded candles and cached live candles strictly without overwriting
     * historical records, used for single-pair full-history backtesting.
     */
    suspend fun loadCombinedCandles(symbol: String, timeframe: Timeframe): Pair<List<Candle>, List<String>> {
        val historical = dao.getCandlesBySource(
            symbol, timeframe.code, DataSourceType.HISTORICAL_UPLOAD.name
        ).map { it.toDomain() }

        val live = dao.getLiveCandles(
            symbol, timeframe.code, DataSourceType.HISTORICAL_UPLOAD.name
        ).map { it.toDomain() }

        val combinedMap = sortedMapOf<Long, Candle>()
        historical.forEach { combinedMap[it.timestampMs] = it }
        live.forEach { candle ->
            if (!combinedMap.containsKey(candle.timestampMs)) {
                combinedMap[candle.timestampMs] = candle
            }
        }

        val sources = (historical + live).map { "${it.exchange} (${it.source.label})" }.distinct()
        return combinedMap.values.toList() to sources
    }

    suspend fun getCachedTickers(): Map<String, LiveTickerSnapshot> =
        dao.getLiveTickers().associate { it.symbol to it.toDomain() }
}
