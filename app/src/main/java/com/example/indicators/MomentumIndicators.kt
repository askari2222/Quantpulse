package com.example.indicators

import kotlin.math.max
import kotlin.math.min

data class MacdResult(
    val macdLine: List<Double>,
    val signalLine: List<Double>,
    val histogram: List<Double>
)

data class StochRsiResult(
    val k: List<Double>,
    val d: List<Double>
)

object MomentumIndicators {

    fun rsi(closes: List<Double>, period: Int = 14): List<Double> {
        val n = closes.size
        if (n == 0) return emptyList()
        val p = period.coerceAtLeast(2)
        val out = MutableList(n) { 50.0 }
        if (n < 2) return out

        var avgGain = 0.0
        var avgLoss = 0.0

        for (i in 1 until n) {
            val change = closes[i] - closes[i - 1]
            val gain = max(change, 0.0)
            val loss = max(-change, 0.0)

            if (i <= p) {
                avgGain += gain
                avgLoss += loss
                if (i == p) {
                    avgGain /= p
                    avgLoss /= p
                }
                val g = if (i < p) avgGain / i else avgGain
                val l = if (i < p) avgLoss / i else avgLoss
                out[i] = computeRsi(g, l)
            } else {
                avgGain = (avgGain * (p - 1) + gain) / p
                avgLoss = (avgLoss * (p - 1) + loss) / p
                out[i] = computeRsi(avgGain, avgLoss)
            }
        }
        return out
    }

    private fun computeRsi(avgGain: Double, avgLoss: Double): Double {
        if (avgLoss <= 1e-12 && avgGain <= 1e-12) return 50.0
        if (avgLoss <= 1e-12) return 100.0
        val rs = avgGain / avgLoss
        return 100.0 - (100.0 / (1.0 + rs))
    }

    fun macd(
        closes: List<Double>,
        fastPeriod: Int = 12,
        slowPeriod: Int = 26,
        signalPeriod: Int = 9
    ): MacdResult {
        if (closes.isEmpty()) return MacdResult(emptyList(), emptyList(), emptyList())
        val fast = TrendIndicators.ema(closes, fastPeriod)
        val slow = TrendIndicators.ema(closes, slowPeriod)
        val macdLine = closes.indices.map { fast[it] - slow[it] }
        val signalLine = TrendIndicators.ema(macdLine, signalPeriod)
        val histogram = closes.indices.map { macdLine[it] - signalLine[it] }
        return MacdResult(macdLine, signalLine, histogram)
    }

    fun stochRsi(
        closes: List<Double>,
        rsiPeriod: Int = 14,
        stochPeriod: Int = 14,
        smoothK: Int = 3,
        smoothD: Int = 3
    ): StochRsiResult {
        val rsiSeries = rsi(closes, rsiPeriod)
        val n = rsiSeries.size
        if (n == 0) return StochRsiResult(emptyList(), emptyList())

        val rawStoch = MutableList(n) { 50.0 }
        for (i in 0 until n) {
            val start = (i - stochPeriod + 1).coerceAtLeast(0)
            var minRsi = rsiSeries[start]
            var maxRsi = rsiSeries[start]
            for (j in start..i) {
                minRsi = min(minRsi, rsiSeries[j])
                maxRsi = max(maxRsi, rsiSeries[j])
            }
            val span = maxRsi - minRsi
            rawStoch[i] = if (span > 1e-9) ((rsiSeries[i] - minRsi) / span) * 100.0 else 50.0
        }

        val k = sma(rawStoch, smoothK)
        val d = sma(k, smoothD)
        return StochRsiResult(k, d)
    }

    fun sma(values: List<Double>, period: Int): List<Double> {
        if (values.isEmpty()) return emptyList()
        val p = period.coerceAtLeast(1)
        val out = MutableList(values.size) { 0.0 }
        var rolling = 0.0
        for (i in values.indices) {
            rolling += values[i]
            if (i >= p) rolling -= values[i - p]
            val count = min(i + 1, p)
            out[i] = rolling / count
        }
        return out
    }
}
