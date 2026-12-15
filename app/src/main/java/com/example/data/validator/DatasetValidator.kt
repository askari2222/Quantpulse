package com.example.data.validator

import com.example.config.CryptoPair
import com.example.config.Timeframe
import com.example.data.local.CandleGroupStat
import com.example.data.local.DatasetMetaEntity
import com.example.data.model.Candle
import com.example.data.model.ColumnMapping
import com.example.data.model.DataSourceType
import com.example.data.model.DatasetHealthReport
import com.example.data.model.DatasetValidationSummary
import com.example.data.model.PairDataReadiness
import com.example.data.model.PairHealthRow
import com.example.data.model.TimeframeHealthState
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

data class ValidatedDatasetResult(
    val validCandles: List<Candle>,
    val summary: DatasetValidationSummary
)

object DatasetValidator {

    private val utcZone: TimeZone = TimeZone.getTimeZone("UTC")

    private val dateFormats = listOf(
        "yyyy-MM-dd'T'HH:mm:ss'Z'",
        "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
        "yyyy-MM-dd'T'HH:mm:ss",
        "yyyy-MM-dd HH:mm:ss",
        "yyyy-MM-dd HH:mm",
        "yyyy/MM/dd HH:mm:ss",
        "yyyy/MM/dd HH:mm",
        "MM/dd/yyyy HH:mm:ss",
        "MM/dd/yyyy HH:mm",
        "dd/MM/yyyy HH:mm:ss",
        "dd-MM-yyyy HH:mm:ss",
        "yyyy-MM-dd",
        "MM/dd/yyyy",
        "dd/MM/yyyy"
    )

    fun validateAndBuildCandles(
        symbol: String,
        timeframe: Timeframe,
        exchange: String,
        rows: List<List<String>>,
        mapping: ColumnMapping
    ): ValidatedDatasetResult {
        require(mapping.isComplete) { "Column mapping is incomplete. Date, Open, High, Low, and Close are required." }

        val issues = mutableListOf<String>()
        var invalidOhlcCount = 0
        var unparseableRows = 0
        val parsedList = mutableListOf<Candle>()

        for (row in rows) {
            val rawDate = row.getOrNull(mapping.dateCol!!)?.trim().orEmpty()
            val rawTime = mapping.timeCol?.let { row.getOrNull(it)?.trim().orEmpty() }.orEmpty()
            val ts = parseTimestampUtc(rawDate, rawTime)
            if (ts == null) {
                unparseableRows++
                continue
            }

            val open = parseCleanDouble(row.getOrNull(mapping.openCol!!))
            val high = parseCleanDouble(row.getOrNull(mapping.highCol!!))
            val low = parseCleanDouble(row.getOrNull(mapping.lowCol!!))
            val close = parseCleanDouble(row.getOrNull(mapping.closeCol!!))
            val volume = mapping.volumeCol?.let { parseCleanDouble(row.getOrNull(it)) } ?: 0.0

            if (open == null || high == null || low == null || close == null ||
                !open.isFinite() || !high.isFinite() || !low.isFinite() || !close.isFinite() ||
                !volume.isFinite() ||
                open <= 0.0 || high <= 0.0 || low <= 0.0 || close <= 0.0 ||
                volume < 0.0 ||
                high < max(open, close) - 1e-9 ||
                low > min(open, close) + 1e-9 ||
                high < low
            ) {
                invalidOhlcCount++
                continue
            }

            parsedList.add(
                Candle(
                    timestampMs = ts,
                    open = open,
                    high = max(high, max(open, close)),
                    low = min(low, min(open, close)),
                    close = close,
                    volume = volume,
                    source = DataSourceType.HISTORICAL_UPLOAD,
                    exchange = exchange.ifBlank { "Custom Upload" },
                    isClosed = true
                )
            )
        }

        if (unparseableRows > 0) {
            issues.add("$unparseableRows row(s) had unrecognized timestamp format")
        }
        if (invalidOhlcCount > 0) {
            issues.add("$invalidOhlcCount row(s) failed OHLC validity bounds")
        }

        // Detect duplicates and sort chronologically
        val groupedByTs = linkedMapOf<Long, Candle>()
        var duplicateCount = 0
        for (c in parsedList.sortedBy { it.timestampMs }) {
            if (groupedByTs.containsKey(c.timestampMs)) {
                duplicateCount++
            }
            groupedByTs[c.timestampMs] = c
        }
        if (duplicateCount > 0) {
            issues.add("$duplicateCount duplicate timestamp(s) deduplicated")
        }

        val cleanCandles = groupedByTs.values.toList()
        var missingCandleCount = 0
        var irregularIntervalCount = 0
        val expectedStep = timeframe.intervalMs

        for (i in 1 until cleanCandles.size) {
            val delta = cleanCandles[i].timestampMs - cleanCandles[i - 1].timestampMs
            if (delta != expectedStep) {
                if (delta > expectedStep && delta % expectedStep == 0L) {
                    missingCandleCount += ((delta / expectedStep) - 1L).toInt()
                } else {
                    irregularIntervalCount++
                    if (delta > expectedStep) {
                        missingCandleCount += ((delta.toDouble() / expectedStep).roundToLong() - 1L)
                            .coerceAtLeast(0L).toInt()
                    }
                }
            }
        }

        if (missingCandleCount > 0) {
            issues.add("$missingCandleCount missing candle gap(s) detected for ${timeframe.code}")
        }
        if (irregularIntervalCount > 0) {
            issues.add("$irregularIntervalCount irregular interval step(s) detected")
        }

        val earliest = cleanCandles.firstOrNull()?.timestampMs
        val latest = cleanCandles.lastOrNull()?.timestampMs
        val expectedSpanCount = if (earliest != null && latest != null && latest >= earliest) {
            (((latest - earliest) / expectedStep) + 1L).coerceAtLeast(1L)
        } else 0L

        val coveragePct = if (expectedSpanCount > 0L) {
            ((cleanCandles.size.toDouble() / expectedSpanCount.toDouble()) * 100.0).coerceIn(0.0, 100.0)
        } else 0.0

        val healthState = when {
            cleanCandles.isEmpty() -> TimeframeHealthState.INVALID
            cleanCandles.size < 30 || coveragePct < 60.0 -> TimeframeHealthState.PARTIAL
            else -> TimeframeHealthState.LOADED
        }

        return ValidatedDatasetResult(
            validCandles = cleanCandles,
            summary = DatasetValidationSummary(
                symbol = symbol,
                timeframe = timeframe,
                exchange = exchange.ifBlank { "Custom Upload" },
                sourceLabel = DataSourceType.HISTORICAL_UPLOAD.label,
                totalRawRows = rows.size,
                validCandleCount = cleanCandles.size,
                duplicateTimestampCount = duplicateCount,
                missingCandleCount = missingCandleCount,
                irregularIntervalCount = irregularIntervalCount,
                invalidOhlcCount = invalidOhlcCount,
                coveragePct = coveragePct,
                earliestTimestampMs = earliest,
                latestTimestampMs = latest,
                issues = issues,
                healthState = healthState
            )
        )
    }

    fun buildHealthReportFromStats(
        pairs: List<CryptoPair>,
        metadataList: List<DatasetMetaEntity>,
        stats: List<CandleGroupStat>
    ): DatasetHealthReport {
        val byPairTf = stats.groupBy { it.symbol to it.timeframeCode }

        val rows = pairs.map { pair ->
            val stats15m = byPairTf[pair.symbol to Timeframe.M15.code].orEmpty()
            val stats1h = byPairTf[pair.symbol to Timeframe.H1.code].orEmpty()
            val stats4h = byPairTf[pair.symbol to Timeframe.H4.code].orEmpty()

            val c15 = stats15m.sumOf { it.candleCount }
            val c1h = stats1h.sumOf { it.candleCount }
            val c4h = stats4h.sumOf { it.candleCount }

            fun resolveStatus(tf: Timeframe, count: Int): TimeframeHealthState {
                if (count == 0) return TimeframeHealthState.MISSING
                val meta = metadataList.filter { it.symbol == pair.symbol && it.timeframeCode == tf.code }
                if (meta.any { it.healthState == TimeframeHealthState.INVALID.name }) {
                    return TimeframeHealthState.INVALID
                }
                return if (count >= 30) TimeframeHealthState.LOADED else TimeframeHealthState.PARTIAL
            }

            val s15 = resolveStatus(Timeframe.M15, c15)
            val s1h = resolveStatus(Timeframe.H1, c1h)
            val s4h = resolveStatus(Timeframe.H4, c4h)

            val exchanges = (stats15m + stats1h + stats4h)
                .map { it.exchange }
                .filter { it.isNotBlank() }
                .distinct()

            val readiness = when {
                s15 == TimeframeHealthState.LOADED &&
                    s1h == TimeframeHealthState.LOADED &&
                    s4h == TimeframeHealthState.LOADED -> PairDataReadiness.READY
                s15 == TimeframeHealthState.MISSING &&
                    s1h == TimeframeHealthState.MISSING &&
                    s4h == TimeframeHealthState.MISSING -> PairDataReadiness.MISSING
                else -> PairDataReadiness.PARTIAL
            }

            PairHealthRow(
                symbol = pair.symbol,
                status15m = s15,
                status1h = s1h,
                status4h = s4h,
                candles15m = c15,
                candles1h = c1h,
                candles4h = c4h,
                exchangesDetected = exchanges,
                mixedExchangeWarning = exchanges.size > 1,
                readiness = readiness
            )
        }

        val totalCandles = rows.sumOf { it.candles15m + it.candles1h + it.candles4h }
        return DatasetHealthReport(
            rows = rows,
            totalCandlesStored = totalCandles,
            readyPairsCount = rows.count { it.readiness == PairDataReadiness.READY },
            partialPairsCount = rows.count { it.readiness == PairDataReadiness.PARTIAL },
            missingPairsCount = rows.count { it.readiness == PairDataReadiness.MISSING }
        )
    }

    fun buildHealthReport(
        pairs: List<CryptoPair>,
        metadataList: List<DatasetMetaEntity>,
        candleCountsByPairTf: Map<Pair<String, String>, List<Candle>>
    ): DatasetHealthReport {
        val rows = pairs.map { pair ->
            val candles15m = candleCountsByPairTf[pair.symbol to Timeframe.M15.code].orEmpty()
            val candles1h = candleCountsByPairTf[pair.symbol to Timeframe.H1.code].orEmpty()
            val candles4h = candleCountsByPairTf[pair.symbol to Timeframe.H4.code].orEmpty()

            fun resolveStatus(tf: Timeframe, candles: List<Candle>): TimeframeHealthState {
                if (candles.isEmpty()) return TimeframeHealthState.MISSING
                val meta = metadataList.filter { it.symbol == pair.symbol && it.timeframeCode == tf.code }
                if (meta.any { it.healthState == TimeframeHealthState.INVALID.name }) {
                    return TimeframeHealthState.INVALID
                }
                return if (candles.size >= 30) TimeframeHealthState.LOADED else TimeframeHealthState.PARTIAL
            }

            val s15 = resolveStatus(Timeframe.M15, candles15m)
            val s1h = resolveStatus(Timeframe.H1, candles1h)
            val s4h = resolveStatus(Timeframe.H4, candles4h)

            val exchanges = (candles15m + candles1h + candles4h)
                .map { it.exchange }
                .filter { it.isNotBlank() }
                .distinct()

            val readiness = when {
                s15 == TimeframeHealthState.LOADED &&
                    s1h == TimeframeHealthState.LOADED &&
                    s4h == TimeframeHealthState.LOADED -> PairDataReadiness.READY
                s15 == TimeframeHealthState.MISSING &&
                    s1h == TimeframeHealthState.MISSING &&
                    s4h == TimeframeHealthState.MISSING -> PairDataReadiness.MISSING
                else -> PairDataReadiness.PARTIAL
            }

            PairHealthRow(
                symbol = pair.symbol,
                status15m = s15,
                status1h = s1h,
                status4h = s4h,
                candles15m = candles15m.size,
                candles1h = candles1h.size,
                candles4h = candles4h.size,
                exchangesDetected = exchanges,
                mixedExchangeWarning = exchanges.size > 1,
                readiness = readiness
            )
        }

        val totalCandles = rows.sumOf { it.candles15m + it.candles1h + it.candles4h }
        return DatasetHealthReport(
            rows = rows,
            totalCandlesStored = totalCandles,
            readyPairsCount = rows.count { it.readiness == PairDataReadiness.READY },
            partialPairsCount = rows.count { it.readiness == PairDataReadiness.PARTIAL },
            missingPairsCount = rows.count { it.readiness == PairDataReadiness.MISSING }
        )
    }

    fun parseTimestampUtc(dateStr: String, timeStr: String = ""): Long? {
        val combined = if (timeStr.isNotBlank() && !dateStr.contains(":")) {
            "$dateStr $timeStr".trim()
        } else {
            dateStr.trim()
        }
        if (combined.isBlank()) return null

        // Numeric timestamp: Unix seconds, Unix millis, or Excel serial date
        val numeric = combined.toDoubleOrNull()
        if (numeric != null && numeric.isFinite()) {
            return when {
                numeric > 1e14 -> (numeric / 1000.0).toLong() // microseconds -> ms
                numeric > 1e11 -> numeric.toLong() // milliseconds
                numeric > 1e8 -> (numeric * 1000.0).toLong() // seconds
                numeric in 25000.0..80000.0 -> {
                    // Excel serial date (days since 1899-12-30)
                    val excelEpochMs = -2209161600000L
                    excelEpochMs + (numeric * 86_400_000.0).roundToLong()
                }
                else -> null
            }
        }

        // Fast-path for standard "MM/dd/yyyy HH:mm:ss" and "yyyy-MM-dd HH:mm:ss"
        fastParseDateTimeUtc(combined)?.let { return it }

        // Strip trailing timezone offsets like +00:00 for clean matching
        val normalized = combined.replace(Regex("\\+00:?00$"), "Z")
        for (pattern in dateFormats) {
            try {
                val sdf = SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = utcZone
                    isLenient = false
                }
                val parsed = sdf.parse(normalized)
                if (parsed != null) return parsed.time
            } catch (_: Exception) {
            }
        }
        return null
    }

    private val threadCal: ThreadLocal<java.util.GregorianCalendar> = ThreadLocal.withInitial {
        java.util.GregorianCalendar(utcZone).apply { isLenient = false }
    }

    private fun fastParseDateTimeUtc(s: String): Long? {
        // Matches "MM/dd/yyyy HH:mm:ss" (len 19) or "yyyy-MM-dd HH:mm:ss" (len 19)
        if (s.length == 19 && s[10] == ' ' && s[13] == ':' && s[16] == ':') {
            val year: Int
            val month: Int
            val day: Int
            if (s[2] == '/' && s[5] == '/') {
                month = s.substring(0, 2).toIntOrNull() ?: return null
                day = s.substring(3, 5).toIntOrNull() ?: return null
                year = s.substring(6, 10).toIntOrNull() ?: return null
            } else if (s[4] == '-' && s[7] == '-') {
                year = s.substring(0, 4).toIntOrNull() ?: return null
                month = s.substring(5, 7).toIntOrNull() ?: return null
                day = s.substring(8, 10).toIntOrNull() ?: return null
            } else {
                return null
            }
            val hour = s.substring(11, 13).toIntOrNull() ?: return null
            val min = s.substring(14, 16).toIntOrNull() ?: return null
            val sec = s.substring(17, 19).toIntOrNull() ?: return null
            return try {
                val cal = threadCal.get()!!
                cal.clear()
                cal.set(year, month - 1, day, hour, min, sec)
                cal.timeInMillis
            } catch (_: Exception) {
                null
            }
        }
        return null
    }

    private fun parseCleanDouble(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim().replace(",", "").replace("$", "")
        return cleaned.toDoubleOrNull()
    }
}
