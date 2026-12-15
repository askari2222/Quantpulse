package com.example.indicators

import com.example.data.model.Candle
import kotlin.math.abs
import kotlin.math.max

data class SupertrendResult(
    val values: List<Double>,
    val directions: List<Int> // +1 bullish (green), -1 bearish (red)
)

data class AdxResult(
    val adx: List<Double>,
    val plusDi: List<Double>,
    val minusDi: List<Double>
)

object TrendIndicators {

    fun ema(values: List<Double>, period: Int): List<Double> {
        if (values.isEmpty()) return emptyList()
        val p = period.coerceAtLeast(1)
        val out = MutableList(values.size) { values[0] }
        val k = 2.0 / (p + 1.0)
        var prev = values[0]
        for (i in values.indices) {
            prev = if (i == 0) values[0] else values[i] * k + prev * (1.0 - k)
            out[i] = prev
        }
        return out
    }

    fun supertrend(candles: List<Candle>, atrPeriod: Int = 10, multiplier: Double = 3.0): SupertrendResult {
        val n = candles.size
        if (n == 0) return SupertrendResult(emptyList(), emptyList())

        val atr = VolatilityIndicators.atr(candles, atrPeriod)
        val upperBand = MutableList(n) { 0.0 }
        val lowerBand = MutableList(n) { 0.0 }
        val supertrend = MutableList(n) { candles[0].close }
        val direction = MutableList(n) { 1 }

        for (i in 0 until n) {
            val hl2 = (candles[i].high + candles[i].low) / 2.0
            val basicUpper = hl2 + multiplier * atr[i]
            val basicLower = hl2 - multiplier * atr[i]

            if (i == 0) {
                upperBand[i] = basicUpper
                lowerBand[i] = basicLower
                direction[i] = 1
                supertrend[i] = lowerBand[i]
                continue
            }

            upperBand[i] = if (basicUpper < upperBand[i - 1] || candles[i - 1].close > upperBand[i - 1]) {
                basicUpper
            } else {
                upperBand[i - 1]
            }

            lowerBand[i] = if (basicLower > lowerBand[i - 1] || candles[i - 1].close < lowerBand[i - 1]) {
                basicLower
            } else {
                lowerBand[i - 1]
            }

            val prevDir = direction[i - 1]
            val dir = when {
                prevDir == -1 && candles[i].close > upperBand[i] -> 1
                prevDir == 1 && candles[i].close < lowerBand[i] -> -1
                else -> prevDir
            }
            direction[i] = dir
            supertrend[i] = if (dir == 1) lowerBand[i] else upperBand[i]
        }
        return SupertrendResult(supertrend, direction)
    }

    fun adx(candles: List<Candle>, period: Int = 14): AdxResult {
        val n = candles.size
        if (n < 2) {
            return AdxResult(
                adx = List(n) { 0.0 },
                plusDi = List(n) { 0.0 },
                minusDi = List(n) { 0.0 }
            )
        }
        val p = period.coerceAtLeast(2)
        val tr = MutableList(n) { 0.0 }
        val plusDm = MutableList(n) { 0.0 }
        val minusDm = MutableList(n) { 0.0 }

        for (i in 1 until n) {
            val cur = candles[i]
            val prev = candles[i - 1]
            tr[i] = max(
                cur.high - cur.low,
                max(abs(cur.high - prev.close), abs(cur.low - prev.close))
            )
            val upMove = cur.high - prev.high
            val downMove = prev.low - cur.low
            plusDm[i] = if (upMove > downMove && upMove > 0.0) upMove else 0.0
            minusDm[i] = if (downMove > upMove && downMove > 0.0) downMove else 0.0
        }

        val smoothedTr = wilderSmooth(tr, p)
        val smoothedPlus = wilderSmooth(plusDm, p)
        val smoothedMinus = wilderSmooth(minusDm, p)

        val plusDi = MutableList(n) { 0.0 }
        val minusDi = MutableList(n) { 0.0 }
        val dx = MutableList(n) { 0.0 }

        for (i in 0 until n) {
            val denomTr = smoothedTr[i]
            if (denomTr > 1e-12) {
                plusDi[i] = 100.0 * (smoothedPlus[i] / denomTr)
                minusDi[i] = 100.0 * (smoothedMinus[i] / denomTr)
            }
            val diSum = plusDi[i] + minusDi[i]
            dx[i] = if (diSum > 1e-12) 100.0 * (abs(plusDi[i] - minusDi[i]) / diSum) else 0.0
        }

        val adxSeries = wilderSmooth(dx, p)
        return AdxResult(adx = adxSeries, plusDi = plusDi, minusDi = minusDi)
    }

    internal fun wilderSmooth(values: List<Double>, period: Int): List<Double> {
        val n = values.size
        if (n == 0) return emptyList()
        val out = MutableList(n) { 0.0 }
        var sum = 0.0
        for (i in 0 until n) {
            if (i < period) {
                sum += values[i]
                out[i] = sum / (i + 1)
            } else {
                out[i] = (out[i - 1] * (period - 1) + values[i]) / period
            }
        }
        return out
    }
}
