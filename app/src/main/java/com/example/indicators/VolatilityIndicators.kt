package com.example.indicators

import com.example.data.model.Candle
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class BollingerBandsResult(
    val upper: List<Double>,
    val middle: List<Double>,
    val lower: List<Double>,
    val bandwidthPct: List<Double>
)

object VolatilityIndicators {

    fun atr(candles: List<Candle>, period: Int = 14): List<Double> {
        val n = candles.size
        if (n == 0) return emptyList()
        val p = period.coerceAtLeast(1)
        val tr = MutableList(n) { candles[0].high - candles[0].low }
        for (i in 1 until n) {
            val cur = candles[i]
            val prevClose = candles[i - 1].close
            tr[i] = max(
                cur.high - cur.low,
                max(abs(cur.high - prevClose), abs(cur.low - prevClose))
            )
        }
        return TrendIndicators.wilderSmooth(tr, p)
    }

    fun bollingerBands(
        closes: List<Double>,
        period: Int = 20,
        stdDevMult: Double = 2.0
    ): BollingerBandsResult {
        val n = closes.size
        if (n == 0) return BollingerBandsResult(emptyList(), emptyList(), emptyList(), emptyList())
        val p = period.coerceAtLeast(2)
        val upper = MutableList(n) { closes[0] }
        val middle = MutableList(n) { closes[0] }
        val lower = MutableList(n) { closes[0] }
        val bandwidthPct = MutableList(n) { 0.0 }

        for (i in 0 until n) {
            val start = (i - p + 1).coerceAtLeast(0)
            val count = i - start + 1
            var sum = 0.0
            for (j in start..i) sum += closes[j]
            val mean = sum / count
            var varSum = 0.0
            for (j in start..i) {
                val diff = closes[j] - mean
                varSum += diff * diff
            }
            val std = sqrt(varSum / count)
            middle[i] = mean
            upper[i] = mean + stdDevMult * std
            lower[i] = mean - stdDevMult * std
            bandwidthPct[i] = if (mean > 1e-12) ((upper[i] - lower[i]) / mean) * 100.0 else 0.0
        }
        return BollingerBandsResult(upper, middle, lower, bandwidthPct)
    }

    fun averageCandleRangePct(candles: List<Candle>, period: Int = 20): List<Double> {
        val rangesPct = candles.map { c ->
            if (c.close > 1e-12) ((c.high - c.low) / c.close) * 100.0 else 0.0
        }
        return MomentumIndicators.sma(rangesPct, period)
    }

    fun historicalVolatilityPct(
        closes: List<Double>,
        window: Int = 20,
        barsPerYear: Double = 365.0 * 24.0
    ): List<Double> {
        val n = closes.size
        if (n < 2) return List(n) { 0.0 }
        val logReturns = MutableList(n) { 0.0 }
        for (i in 1 until n) {
            if (closes[i - 1] > 1e-12 && closes[i] > 1e-12) {
                logReturns[i] = ln(closes[i] / closes[i - 1])
            }
        }
        val out = MutableList(n) { 0.0 }
        val w = window.coerceAtLeast(2)
        for (i in 1 until n) {
            val start = max(1, i - w + 1)
            val count = i - start + 1
            var sum = 0.0
            for (j in start..i) sum += logReturns[j]
            val mean = sum / count
            var sq = 0.0
            for (j in start..i) {
                val d = logReturns[j] - mean
                sq += d * d
            }
            val std = sqrt(sq / count)
            out[i] = std * sqrt(barsPerYear) * 100.0
        }
        return out
    }
}
