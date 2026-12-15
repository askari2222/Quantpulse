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
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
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

    private val moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private fun <T> buildService(baseUrl: String, clazz: Class<T>): T {
        val normalized = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"
        return Retrofit.Builder()
            .baseUrl(normalized)
            .client(okHttp)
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
                for (tf in listOf(Timeframe.H4, Timeframe.H1, Timeframe.M15)) {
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
                for (tf in listOf(Timeframe.H4, Timeframe.H1, Timeframe.M15)) {
                    delay(65L)
                    val bar = when (tf) {
                        Timeframe.M15 -> "15m"
                        Timeframe.H1 -> "1H"
                        Timeframe.H4 -> "4H"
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
                for (tf in listOf(Timeframe.H4, Timeframe.H1, Timeframe.M15)) {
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

        val live = dao.getRecentCandlesBySource(
            symbol, timeframe.code, DataSourceType.BINANCE_LIVE.name, limit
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

        val live = dao.getCandlesBySource(
            symbol, timeframe.code, DataSourceType.BINANCE_LIVE.name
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
