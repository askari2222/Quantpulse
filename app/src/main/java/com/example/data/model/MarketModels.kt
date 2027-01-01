package com.example.data.model

import com.example.config.Timeframe

enum class DataSourceType(val label: String) {
    HISTORICAL_UPLOAD("Historical Upload"),
    BINANCE_LIVE("Binance Live API"),
    YAHOO_LIVE("Yahoo Finance Live")
}

data class Candle(
    val timestampMs: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double,
    val source: DataSourceType = DataSourceType.HISTORICAL_UPLOAD,
    val exchange: String = "Unknown",
    val isClosed: Boolean = true
)

enum class TimeframeHealthState(val label: String) {
    LOADED("Loaded"),
    PARTIAL("Partial"),
    MISSING("Missing"),
    INVALID("Invalid")
}

enum class PairDataReadiness(val label: String) {
    READY("Ready"),
    PARTIAL("Partial"),
    MISSING("Missing")
}

data class DatasetValidationSummary(
    val symbol: String,
    val timeframe: Timeframe,
    val exchange: String,
    val sourceLabel: String,
    val totalRawRows: Int,
    val validCandleCount: Int,
    val duplicateTimestampCount: Int,
    val missingCandleCount: Int,
    val irregularIntervalCount: Int,
    val invalidOhlcCount: Int,
    val coveragePct: Double,
    val earliestTimestampMs: Long?,
    val latestTimestampMs: Long?,
    val issues: List<String>,
    val healthState: TimeframeHealthState
)

data class PairHealthRow(
    val symbol: String,
    val status15m: TimeframeHealthState,
    val status1h: TimeframeHealthState,
    val status4h: TimeframeHealthState,
    val candles15m: Int,
    val candles1h: Int,
    val candles4h: Int,
    val exchangesDetected: List<String>,
    val mixedExchangeWarning: Boolean,
    val readiness: PairDataReadiness
)

data class DatasetHealthReport(
    val rows: List<PairHealthRow>,
    val totalCandlesStored: Int,
    val readyPairsCount: Int,
    val partialPairsCount: Int,
    val missingPairsCount: Int
)

data class ColumnMapping(
    val dateCol: Int?,
    val timeCol: Int?, // Optional separate time column
    val openCol: Int?,
    val highCol: Int?,
    val lowCol: Int?,
    val closeCol: Int?,
    val volumeCol: Int?
) {
    val isComplete: Boolean
        get() = dateCol != null && openCol != null && highCol != null && lowCol != null && closeCol != null
}

data class ParsedTablePreview(
    val fileName: String,
    val fileExtension: String,
    val headers: List<String>,
    val rows: List<List<String>>,
    val inferredMapping: ColumnMapping,
    val preservedLocalPath: String? = null
)

enum class ImportMode(val label: String) {
    REPLACE("Replace Existing"),
    APPEND("Append / Merge")
}

data class LiveTickerSnapshot(
    val symbol: String,
    val lastPrice: Double,
    val priceChangePct24h: Double,
    val volume24h: Double,
    val quoteVolume24h: Double,
    val high24h: Double,
    val low24h: Double,
    val exchange: String,
    val fetchedAtMs: Long
) {
    fun isStale(nowMs: Long = System.currentTimeMillis(), maxAgeMs: Long = 5 * 60_000L): Boolean =
        (nowMs - fetchedAtMs) > maxAgeMs
}
