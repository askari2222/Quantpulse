package com.example.data.local

import android.content.Context
import android.util.Log
import androidx.room.withTransaction
import com.example.config.PairRegistry
import com.example.config.Timeframe
import com.example.data.model.DataSourceType
import com.example.data.model.TimeframeHealthState
import com.example.data.parser.DatasetParser
import com.example.data.validator.DatasetValidator
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

object BundledDatasetSeeder {

    private const val TAG = "BundledDatasetSeeder"
    private const val ASSETS_DIR = "datasets"
    private const val EXCHANGE_LABEL = "Binance (Bundled 4H)"

    /**
     * Streams each bundled CSV line-by-line into Room SQLite in small chunks so memory
     * overhead stays minimal (< 4 MB) even across 140,000+ historical candles.
     */
    suspend fun seedIfNeeded(context: Context, db: QuantDatabase) {
        val dao = db.quantDao()
        val existingMetas = dao.getAllDatasetMetadata()
            .filter { it.timeframeCode == Timeframe.H4.code && it.exchange == EXCHANGE_LABEL }
            .map { it.symbol }
            .toSet()

        val assetFiles = context.assets.list(ASSETS_DIR)?.toSet().orEmpty()
        val pairsToSeed = PairRegistry.defaultPairs.filter { pair ->
            pair.symbol !in existingMetas && "${pair.symbol}_4h.csv" in assetFiles
        }

        if (pairsToSeed.isEmpty()) return

        val expectedStep = Timeframe.H4.intervalMs

        for (pair in pairsToSeed) {
            try {
                val fileName = "${pair.symbol}_4h.csv"
                context.assets.open("$ASSETS_DIR/$fileName").bufferedReader().use { reader ->
                    val headerLine = reader.readLine()?.removePrefix("\uFEFF") ?: return@use
                    val headers = headerLine.split(",").map { it.trim() }
                    val mapping = DatasetParser.inferColumnMapping(headers, null)
                    if (!mapping.isComplete) return@use

                    val dateIdx = mapping.dateCol!!
                    val timeIdx = mapping.timeCol
                    val openIdx = mapping.openCol!!
                    val highIdx = mapping.highCol!!
                    val lowIdx = mapping.lowCol!!
                    val closeIdx = mapping.closeCol!!
                    val volIdx = mapping.volumeCol

                    var rawCount = 0
                    var validCount = 0
                    var dupCount = 0
                    var missingCount = 0
                    var irregularCount = 0
                    var invalidOhlc = 0
                    var earliestTs: Long? = null
                    var latestTs: Long? = null
                    var prevTs: Long? = null

                    val batch = ArrayList<CandleEntity>(1000)

                    db.withTransaction {
                        dao.deleteCandlesBySourceAndExchange(
                            pair.symbol,
                            Timeframe.H4.code,
                            DataSourceType.HISTORICAL_UPLOAD.name,
                            EXCHANGE_LABEL
                        )

                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isBlank()) continue
                            rawCount++
                            val cols = line.split(",")
                            val rawDate = cols.getOrNull(dateIdx)?.trim().orEmpty()
                            val rawTime = timeIdx?.let { cols.getOrNull(it)?.trim().orEmpty() }.orEmpty()
                            val ts = DatasetValidator.parseTimestampUtc(rawDate, rawTime)
                            if (ts == null) {
                                invalidOhlc++
                                continue
                            }

                            val o = cols.getOrNull(openIdx)?.trim()?.toDoubleOrNull()
                            val h = cols.getOrNull(highIdx)?.trim()?.toDoubleOrNull()
                            val l = cols.getOrNull(lowIdx)?.trim()?.toDoubleOrNull()
                            val c = cols.getOrNull(closeIdx)?.trim()?.toDoubleOrNull()
                            val v = volIdx?.let { cols.getOrNull(it)?.trim()?.toDoubleOrNull() } ?: 0.0

                            if (o == null || h == null || l == null || c == null ||
                                !o.isFinite() || !h.isFinite() || !l.isFinite() || !c.isFinite() ||
                                !v.isFinite() || o <= 0.0 || h <= 0.0 || l <= 0.0 || c <= 0.0 ||
                                v < 0.0 || h < max(o, c) - 1e-9 || l > min(o, c) + 1e-9 || h < l
                            ) {
                                invalidOhlc++
                                continue
                            }

                            if (prevTs != null) {
                                when {
                                    ts == prevTs -> {
                                        dupCount++
                                        continue
                                    }
                                    ts > prevTs!! -> {
                                        val delta = ts - prevTs!!
                                        if (delta > expectedStep) {
                                            if (delta % expectedStep == 0L) {
                                                missingCount += ((delta / expectedStep) - 1L).toInt()
                                            } else {
                                                irregularCount++
                                                missingCount += ((delta.toDouble() / expectedStep).roundToLong() - 1L)
                                                    .coerceAtLeast(0L).toInt()
                                            }
                                        }
                                    }
                                }
                            }

                            prevTs = ts
                            if (earliestTs == null || ts < earliestTs!!) earliestTs = ts
                            if (latestTs == null || ts > latestTs!!) latestTs = ts
                            validCount++

                            batch.add(
                                CandleEntity(
                                    symbol = pair.symbol,
                                    timeframeCode = Timeframe.H4.code,
                                    timestampMs = ts,
                                    sourceType = DataSourceType.HISTORICAL_UPLOAD.name,
                                    exchange = EXCHANGE_LABEL,
                                    open = o,
                                    high = max(h, max(o, c)),
                                    low = min(l, min(o, c)),
                                    close = c,
                                    volume = v,
                                    isClosed = true
                                )
                            )

                            if (batch.size >= 1000) {
                                dao.insertCandles(batch)
                                batch.clear()
                            }
                        }

                        if (batch.isNotEmpty()) {
                            dao.insertCandles(batch)
                            batch.clear()
                        }

                        val expectedSpan = if (earliestTs != null && latestTs != null && latestTs!! >= earliestTs!!) {
                            (((latestTs!! - earliestTs!!) / expectedStep) + 1L).coerceAtLeast(1L)
                        } else 0L
                        val coveragePct = if (expectedSpan > 0L) {
                            ((validCount.toDouble() / expectedSpan.toDouble()) * 100.0).coerceIn(0.0, 100.0)
                        } else 0.0
                        val health = when {
                            validCount == 0 -> TimeframeHealthState.INVALID
                            validCount < 30 || coveragePct < 60.0 -> TimeframeHealthState.PARTIAL
                            else -> TimeframeHealthState.LOADED
                        }

                        dao.insertDatasetMeta(
                            DatasetMetaEntity(
                                symbol = pair.symbol,
                                timeframeCode = Timeframe.H4.code,
                                exchange = EXCHANGE_LABEL,
                                fileName = fileName,
                                preservedFilePath = "assets/$ASSETS_DIR/$fileName",
                                candleCount = validCount,
                                duplicateCount = dupCount,
                                missingCandleCount = missingCount,
                                irregularIntervalCount = irregularCount,
                                invalidOhlcCount = invalidOhlc,
                                coveragePct = coveragePct,
                                earliestTimestampMs = earliestTs,
                                latestTimestampMs = latestTs,
                                healthState = health.name,
                                issuesSummary = "Raw rows: $rawCount",
                                updatedAtMs = System.currentTimeMillis()
                            )
                        )
                    }
                    Log.d(TAG, "Stream-seeded $validCount 4H candles for ${pair.symbol}")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed seeding bundled 4H dataset for ${pair.symbol}", e)
            }
        }
    }
}
