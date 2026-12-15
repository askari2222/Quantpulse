package com.example.indicators

import com.example.data.model.Candle

enum class VolumeState(val label: String) {
    EXPANDING("Expanding"),
    NORMAL("Normal"),
    CONTRACTING("Contracting")
}

data class VolumeResult(
    val volumeSma: List<Double>,
    val relativeVolume: List<Double>,
    val obv: List<Double>,
    val states: List<VolumeState>
)

object VolumeIndicators {

    fun calculate(candles: List<Candle>, smaPeriod: Int = 20): VolumeResult {
        val n = candles.size
        if (n == 0) return VolumeResult(emptyList(), emptyList(), emptyList(), emptyList())

        val volumes = candles.map { it.volume }
        val volSma = MomentumIndicators.sma(volumes, smaPeriod)
        val rvol = MutableList(n) { 1.0 }
        val obv = MutableList(n) { 0.0 }
        val states = MutableList(n) { VolumeState.NORMAL }

        var runningObv = 0.0
        for (i in 0 until n) {
            val avg = volSma[i]
            val ratio = if (avg > 1e-12) volumes[i] / avg else 1.0
            rvol[i] = ratio
            states[i] = when {
                ratio >= 1.35 -> VolumeState.EXPANDING
                ratio <= 0.65 -> VolumeState.CONTRACTING
                else -> VolumeState.NORMAL
            }
            if (i > 0) {
                when {
                    candles[i].close > candles[i - 1].close -> runningObv += volumes[i]
                    candles[i].close < candles[i - 1].close -> runningObv -= volumes[i]
                }
            }
            obv[i] = runningObv
        }

        return VolumeResult(
            volumeSma = volSma,
            relativeVolume = rvol,
            obv = obv,
            states = states
        )
    }
}
