package com.example.indicators

import com.example.config.Timeframe
import com.example.config.WorkstationSettings
import com.example.data.model.Candle

enum class TrendDirection(val label: String) {
    BULLISH("Bullish"),
    BEARISH("Bearish"),
    NEUTRAL("Neutral")
}

data class TimeframeIndicatorSnapshot(
    val timeframe: Timeframe,
    val closedCandles: List<Candle>,
    val latestPrice: Double,
    val ema9: List<Double>,
    val ema20: List<Double>,
    val ema50: List<Double>,
    val ema100: List<Double>,
    val ema200: List<Double>,
    val supertrend: SupertrendResult,
    val adx: AdxResult,
    val rsi14: List<Double>,
    val macd: MacdResult,
    val stochRsi: StochRsiResult,
    val atr14: List<Double>,
    val bollinger: BollingerBandsResult,
    val avgCandleRangePct: List<Double>,
    val historicalVolatilityPct: List<Double>,
    val volume: VolumeResult,
    val structure: MarketStructureSnapshot,
    val trendDirection: TrendDirection,
    val trendStrengthScore: Double, // -100 to +100
    val dataSources: List<String>
) {
    val lastIdx: Int get() = closedCandles.lastIndex
    val currentEma9: Double get() = ema9.lastOrNull() ?: latestPrice
    val currentEma20: Double get() = ema20.lastOrNull() ?: latestPrice
    val currentEma50: Double get() = ema50.lastOrNull() ?: latestPrice
    val currentEma100: Double get() = ema100.lastOrNull() ?: latestPrice
    val currentEma200: Double get() = ema200.lastOrNull() ?: latestPrice
    val currentSupertrendDir: Int get() = supertrend.directions.lastOrNull() ?: 0
    val currentSupertrendVal: Double get() = supertrend.values.lastOrNull() ?: latestPrice
    val currentAdx: Double get() = adx.adx.lastOrNull() ?: 0.0
    val currentPlusDi: Double get() = adx.plusDi.lastOrNull() ?: 0.0
    val currentMinusDi: Double get() = adx.minusDi.lastOrNull() ?: 0.0
    val currentRsi: Double get() = rsi14.lastOrNull() ?: 50.0
    val currentMacdHist: Double get() = macd.histogram.lastOrNull() ?: 0.0
    val currentStochK: Double get() = stochRsi.k.lastOrNull() ?: 50.0
    val currentStochD: Double get() = stochRsi.d.lastOrNull() ?: 50.0
    val currentAtr: Double get() = atr14.lastOrNull() ?: 0.0
    val currentAtrPct: Double get() = if (latestPrice > 1e-12) (currentAtr / latestPrice) * 100.0 else 0.0
    val currentBbBandwidthPct: Double get() = bollinger.bandwidthPct.lastOrNull() ?: 0.0
    val currentAvgRangePct: Double get() = avgCandleRangePct.lastOrNull() ?: 0.0
    val currentHistVolPct: Double get() = historicalVolatilityPct.lastOrNull() ?: 0.0
    val currentRvol: Double get() = volume.relativeVolume.lastOrNull() ?: 1.0
    val currentVolumeState: VolumeState get() = volume.states.lastOrNull() ?: VolumeState.NORMAL
}

object IndicatorEngine {

    fun compute(
        timeframe: Timeframe,
        rawCandles: List<Candle>,
        settings: WorkstationSettings,
        dataSources: List<String> = emptyList()
    ): TimeframeIndicatorSnapshot? {
        // Strictly exclude unfinished candles from indicator & structure calculations
        val closed = rawCandles.filter { it.isClosed }.sortedBy { it.timestampMs }
        if (closed.size < 15) return null

        val closes = closed.map { it.close }
        val ema9 = TrendIndicators.ema(closes, settings.emaFast)
        val ema20 = TrendIndicators.ema(closes, settings.ema20)
        val ema50 = TrendIndicators.ema(closes, settings.ema50)
        val ema100 = TrendIndicators.ema(closes, settings.ema100)
        val ema200 = TrendIndicators.ema(closes, settings.ema200)
        val supertrend = TrendIndicators.supertrend(
            closed,
            atrPeriod = settings.supertrendAtrPeriod,
            multiplier = settings.supertrendMultiplier
        )
        val adx = TrendIndicators.adx(closed, settings.adxPeriod)
        val rsi = MomentumIndicators.rsi(closes, settings.rsiPeriod)
        val macd = MomentumIndicators.macd(closes, settings.macdFast, settings.macdSlow, settings.macdSignal)
        val stochRsi = MomentumIndicators.stochRsi(closes, settings.rsiPeriod)
        val atr = VolatilityIndicators.atr(closed, settings.atrPeriod)
        val bb = VolatilityIndicators.bollingerBands(closes, settings.bbPeriod, settings.bbStdDev)
        val avgRange = VolatilityIndicators.averageCandleRangePct(closed, 20)
        val barsPerYear = (365.0 * 24.0 * 60.0 * 60_000.0) / timeframe.intervalMs.toDouble()
        val histVol = VolatilityIndicators.historicalVolatilityPct(closes, 20, barsPerYear)
        val volume = VolumeIndicators.calculate(closed, settings.volumeSmaPeriod)
        val structure = MarketStructureEngine.analyze(
            closed,
            atr,
            leftBars = settings.pivotLeftRightBars,
            rightBars = settings.pivotLeftRightBars
        )

        val last = closed.lastIndex
        var score = 0.0
        if (closes[last] > ema20[last]) score += 15.0 else score -= 15.0
        if (ema20[last] > ema50[last]) score += 20.0 else score -= 20.0
        if (ema50[last] > ema200[last]) score += 15.0 else score -= 15.0
        if (supertrend.directions[last] > 0) score += 20.0 else score -= 20.0
        if (macd.histogram[last] > 0) score += 10.0 else score -= 10.0
        if (rsi[last] >= 53.0) score += 10.0 else if (rsi[last] <= 47.0) score -= 10.0
        when (structure.bias) {
            StructureBias.BULLISH -> score += 10.0
            StructureBias.BEARISH -> score -= 10.0
            StructureBias.RANGING -> {}
        }

        val direction = when {
            score >= 22.0 -> TrendDirection.BULLISH
            score <= -22.0 -> TrendDirection.BEARISH
            else -> TrendDirection.NEUTRAL
        }

        return TimeframeIndicatorSnapshot(
            timeframe = timeframe,
            closedCandles = closed,
            latestPrice = rawCandles.lastOrNull()?.close ?: closed.last().close,
            ema9 = ema9,
            ema20 = ema20,
            ema50 = ema50,
            ema100 = ema100,
            ema200 = ema200,
            supertrend = supertrend,
            adx = adx,
            rsi14 = rsi,
            macd = macd,
            stochRsi = stochRsi,
            atr14 = atr,
            bollinger = bb,
            avgCandleRangePct = avgRange,
            historicalVolatilityPct = histVol,
            volume = volume,
            structure = structure,
            trendDirection = direction,
            trendStrengthScore = score.coerceIn(-100.0, 100.0),
            dataSources = dataSources
        )
    }
}
