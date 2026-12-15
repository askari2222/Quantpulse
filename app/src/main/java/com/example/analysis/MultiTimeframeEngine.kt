package com.example.analysis

import com.example.indicators.StructureBias
import com.example.indicators.TimeframeIndicatorSnapshot
import com.example.indicators.TrendDirection

data class MtfAlignmentResult(
    val trend4h: TrendDirection?,
    val trend1h: TrendDirection?,
    val trend15m: TrendDirection?,
    val overallDirection: TrendDirection,
    val alignmentScore: Int, // 0..100
    val agreeingTimeframes: List<String>,
    val conflictingTimeframes: List<String>,
    val missingTimeframes: List<String>,
    val hasMajorConflict: Boolean,
    val entryPullbackOpportunity: Boolean,
    val interpretation: String
)

object MultiTimeframeEngine {

    fun analyze(
        snap4h: TimeframeIndicatorSnapshot?,
        snap1h: TimeframeIndicatorSnapshot?,
        snap15m: TimeframeIndicatorSnapshot?
    ): MtfAlignmentResult {
        val missing = buildList {
            if (snap4h == null) add("4H")
            if (snap1h == null) add("1H")
            if (snap15m == null) add("15m")
        }

        val t4h = snap4h?.trendDirection
        val t1h = snap1h?.trendDirection
        val t15m = snap15m?.trendDirection

        // Hierarchy: 4H = primary structure/direction, 1H = confirmation, 15m = entry timing
        val primaryBias = when {
            t4h != null && t4h != TrendDirection.NEUTRAL -> t4h
            t1h != null && t1h != TrendDirection.NEUTRAL -> t1h
            else -> TrendDirection.NEUTRAL
        }

        val agreeing = mutableListOf<String>()
        val conflicting = mutableListOf<String>()

        fun evaluateTf(name: String, dir: TrendDirection?) {
            if (dir == null) return
            when {
                primaryBias == TrendDirection.NEUTRAL -> {
                    if (dir == TrendDirection.NEUTRAL) agreeing.add("$name (Neutral)")
                    else conflicting.add("$name (${dir.label})")
                }
                dir == primaryBias -> agreeing.add("$name (${dir.label})")
                dir == TrendDirection.NEUTRAL -> conflicting.add("$name (Neutral)")
                else -> conflicting.add("$name (${dir.label} vs ${primaryBias.label})")
            }
        }

        evaluateTf("4H", t4h)
        evaluateTf("1H", t1h)
        evaluateTf("15m", t15m)

        // Weighted score: 4H=50, 1H=30, 15m=20
        var weighted = 0.0
        var availableWeight = 0.0

        fun addWeight(dir: TrendDirection?, weight: Double) {
            if (dir == null) return
            availableWeight += weight
            if (primaryBias != TrendDirection.NEUTRAL) {
                when (dir) {
                    primaryBias -> weighted += weight
                    TrendDirection.NEUTRAL -> weighted += weight * 0.35
                    else -> weighted += 0.0
                }
            } else if (dir == TrendDirection.NEUTRAL) {
                weighted += weight * 0.5
            }
        }

        addWeight(t4h, 50.0)
        addWeight(t1h, 30.0)
        addWeight(t15m, 20.0)

        val alignmentScore = if (availableWeight > 0.0) {
            ((weighted / availableWeight) * 100.0).toInt().coerceIn(0, 100)
        } else 0

        // Guardrail: 4H strongly opposite to 1H or 15m
        val hasMajorConflict = when {
            t4h == TrendDirection.BULLISH && t1h == TrendDirection.BEARISH -> true
            t4h == TrendDirection.BEARISH && t1h == TrendDirection.BULLISH -> true
            t4h == TrendDirection.BEARISH && t15m == TrendDirection.BULLISH &&
                (snap4h?.structure?.bias == StructureBias.BEARISH) -> true
            t4h == TrendDirection.BULLISH && t15m == TrendDirection.BEARISH &&
                (snap4h?.structure?.bias == StructureBias.BULLISH) -> true
            else -> false
        }

        // Pullback opportunity: 4H & 1H aligned, 15m temporarily counter-trend
        val pullbackSetup = (t4h == TrendDirection.BULLISH && t1h == TrendDirection.BULLISH && t15m == TrendDirection.BEARISH) ||
            (t4h == TrendDirection.BEARISH && t1h == TrendDirection.BEARISH && t15m == TrendDirection.BULLISH)

        val interpretation = when {
            missing.size == 3 -> "No timeframe datasets loaded. Upload CSV/XLSX data or sync Binance live candles."
            t4h == TrendDirection.BULLISH && t1h == TrendDirection.BULLISH && t15m == TrendDirection.BULLISH ->
                "Full bullish multi-timeframe alignment across 4H structure, 1H trend, and 15m momentum."
            t4h == TrendDirection.BEARISH && t1h == TrendDirection.BEARISH && t15m == TrendDirection.BEARISH ->
                "Full bearish multi-timeframe alignment across 4H structure, 1H trend, and 15m momentum."
            t4h == TrendDirection.BULLISH && t1h == TrendDirection.BULLISH && t15m != TrendDirection.BULLISH ->
                "4H structure and 1H trend are bullish while 15m is consolidating/pulling back. Potential LONG setup if 15m confirms upward reversal."
            t4h == TrendDirection.BEARISH && t1h == TrendDirection.BEARISH && t15m != TrendDirection.BEARISH ->
                "4H structure and 1H trend are bearish while 15m shows a counter-trend bounce. Potential SHORT setup only if 15m recovery fails and bearish confirmation resumes."
            t4h != null && t1h != null && t4h != t1h ->
                "Higher timeframes conflict (4H ${t4h.label} vs 1H ${t1h.label}). Avoid forcing directional bias until alignment resolves."
            else ->
                "Mixed or partial multi-timeframe regime (${agreeing.size} agreeing, ${conflicting.size} conflicting)."
        }

        return MtfAlignmentResult(
            trend4h = t4h,
            trend1h = t1h,
            trend15m = t15m,
            overallDirection = primaryBias,
            alignmentScore = alignmentScore,
            agreeingTimeframes = agreeing,
            conflictingTimeframes = conflicting,
            missingTimeframes = missing,
            hasMajorConflict = hasMajorConflict,
            entryPullbackOpportunity = pullbackSetup,
            interpretation = interpretation
        )
    }
}
