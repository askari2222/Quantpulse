package com.example.analysis

import com.example.config.Timeframe
import com.example.data.model.Candle
import com.example.indicators.StructureBias
import com.example.indicators.StructureEventType
import com.example.indicators.TimeframeIndicatorSnapshot
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class TradingSystem(
    val code: String,
    val shortLabel: String,
    val badgeLabel: String,
    val fullName: String,
    val targetHitRateLabel: String,
    val bestTimeframes: String
) {
    S1_INST(
        code = "S1_INST",
        shortLabel = "S1 Inst",
        badgeLabel = "S1 INST",
        fullName = "4-Factor Institutional Confluence",
        targetHitRateLabel = "65%–75%",
        bestTimeframes = "4H / 1D"
    ),
    S2_VWAP(
        code = "S2_VWAP",
        shortLabel = "S2 Inv",
        badgeLabel = "S2 INV",
        fullName = "VWAP + Volume Profile + Orderflow (Inverted)",
        targetHitRateLabel = "Inverted",
        bestTimeframes = "1H / 4H"
    ),
    S3_TREND(
        code = "S3_TREND",
        shortLabel = "S3 Trend",
        badgeLabel = "S3 TREND",
        fullName = "Trend Pullback + Volatility Filter",
        targetHitRateLabel = "60%–65%",
        bestTimeframes = "4H / 1D"
    ),
    S4_SCORE(
        code = "S4_SCORE",
        shortLabel = "S4 Score",
        badgeLabel = "S4 SCORE",
        fullName = "Weighted Confluence Scoring Engine",
        targetHitRateLabel = "60%–70%",
        bestTimeframes = "4H / 1D"
    );

    companion object {
        fun fromCode(code: String?): TradingSystem =
            entries.firstOrNull { it.code == code } ?: S1_INST
    }
}

data class SystemFactorCheck(
    val label: String,
    val passed: Boolean,
    val detail: String
)

data class SystemSignalEvaluation(
    val system: TradingSystem,
    val bias: TradeBias,
    val scorePct: Int,
    val factors: List<SystemFactorCheck>,
    val summary: String,
    val entryPrice: Double,
    val stopLossPrice: Double,
    val target1Price: Double,
    val target2Price: Double,
    val riskRewardRatio: Double,
    val dataNote: String? = null
)

data class AnchoredVwapResult(
    val value: Double,
    val anchorPrice: Double,
    val anchorBarIndex: Int,
    val priceAboveVwap: Boolean
)

data class VolumeProfileResult(
    val pocPrice: Double,
    val valueAreaLow: Double,
    val valueAreaHigh: Double,
    val nearestHvn: Double,
    val nearestLvn: Double,
    val nearHvn: Boolean,
    val nearLvn: Boolean
)

data class CvdProxyResult(
    val recentDeltaSum: Double,
    val previousDeltaSum: Double,
    val bullishAbsorption: Boolean,
    val bearishAbsorption: Boolean,
    val slopeBullish: Boolean
)

data class RsiDivergenceResult(
    val bullishDivergence: Boolean,
    val bearishDivergence: Boolean,
    val detail: String
)

data class ObvResult(
    val latestObv: Double,
    val obvEma: Double,
    val bullishTrend: Boolean,
    val bearishTrend: Boolean
)

data class FibGoldenZoneResult(
    val swingLow: Double,
    val swingHigh: Double,
    val bullZoneLow: Double,  // 0.618 retracement from high
    val bullZoneHigh: Double, // 0.500 retracement from high
    val bearZoneLow: Double,  // 0.500 retracement from low
    val bearZoneHigh: Double, // 0.618 retracement from low
    val inBullGoldenZone: Boolean,
    val inBearGoldenZone: Boolean
)

/**
 * Evaluates all 4 high-hit-rate trading systems concurrently using strictly closed candles
 * (zero lookahead bias) with realistic bounded SL (<= 6%) and R:R geometry (>= 1.5 target1).
 *
 * Honest Data Notes:
 * - System 2 (CVD): Computed causally from OHLCV signed bar delta proxy since public REST
 *   candle endpoints do not expose tick-level bid/ask orderflow tape.
 * - System 4 (CP-SCI): No verified public TradingView script formula exists for "Chain Protocol
 *   Swing Confluence Indicator", so this implements a documented weighted Swing Confluence Index
 *   (0-100) combining EMA stack, MACD/RSI momentum, ADX trend strength, BOS/CHoCH structure, and RVOL.
 */
object TradingSystemsEngine {

    fun evaluateAll(
        symbol: String,
        currentPrice: Double,
        snap4h: TimeframeIndicatorSnapshot?,
        snap1h: TimeframeIndicatorSnapshot?,
        snap15m: TimeframeIndicatorSnapshot?,
        wickSetup: WickClusterAnalysis?,
        crtSetup: CrtSweepAnalysis?,
        minRiskRewardRatio: Double = 1.5,
        snap1d: TimeframeIndicatorSnapshot? = null
    ): List<SystemSignalEvaluation> {
        if (currentPrice <= 0.0) {
            return TradingSystem.entries.map { sys -> emptyEvaluation(sys, currentPrice, "Awaiting live market price.") }
        }
        val anchorHtf = snap4h?.takeIf { it.closedCandles.size >= 20 }
            ?: snap1h?.takeIf { it.closedCandles.size >= 20 }
        val anchorMid = snap1h?.takeIf { it.closedCandles.size >= 20 }
            ?: snap4h?.takeIf { it.closedCandles.size >= 20 }

        if (anchorHtf == null || anchorMid == null) {
            return TradingSystem.entries.map { sys ->
                emptyEvaluation(sys, currentPrice, "Need >= 20 closed 1H or 4H candles.")
            }
        }

        // True Daily macro bias requires >= 100 closed daily bars; otherwise fall back cleanly to 4H/HTF
        val macroBias = snap1d?.takeIf { it.closedCandles.size >= 100 } ?: anchorHtf

        val s1 = evaluateSystem1Institutional(
            currentPrice = currentPrice,
            macro = macroBias,
            htf = anchorHtf,
            mid = anchorMid,
            ltf = snap15m,
            wickSetup = wickSetup,
            crtSetup = crtSetup,
            minRr = minRiskRewardRatio
        )
        val s2 = evaluateSystem2VwapVolumeOrderflow(
            currentPrice = currentPrice,
            mid = anchorMid,
            htf = anchorHtf,
            minRr = minRiskRewardRatio
        )
        val s3 = evaluateSystem3TrendPullbackVolatility(
            currentPrice = currentPrice,
            macro = macroBias,
            htf = anchorHtf,
            mid = anchorMid,
            minRr = minRiskRewardRatio
        )
        val s4 = evaluateSystem4WeightedConfluence(
            currentPrice = currentPrice,
            macro = macroBias,
            htf = anchorHtf,
            mid = anchorMid,
            ltf = snap15m,
            minRr = minRiskRewardRatio
        )
        return listOf(s1, s2, s3, s4)
    }

    private fun macroTfTag(macro: TimeframeIndicatorSnapshot): String =
        if (macro.timeframe == Timeframe.D1) "1D" else "${macro.timeframe.code} fallback"

    /**
     * System 1: 4-Factor Institutional Confluence (65%-75% target, 4H / 1D)
     * 200 EMA (Trend) + TGN Wick Cluster / OB (Zone) + CRT Sweep Highlighter (Sweep) + SMC CHoCH/FVG (Trigger)
     */
    private fun evaluateSystem1Institutional(
        currentPrice: Double,
        macro: TimeframeIndicatorSnapshot,
        htf: TimeframeIndicatorSnapshot,
        mid: TimeframeIndicatorSnapshot,
        ltf: TimeframeIndicatorSnapshot?,
        wickSetup: WickClusterAnalysis?,
        crtSetup: CrtSweepAnalysis?,
        minRr: Double
    ): SystemSignalEvaluation {
        val atr = mid.currentAtr.coerceIn(currentPrice * 0.004, currentPrice * 0.045)
        val ema200Macro = macro.currentEma200
        val emaBull = currentPrice >= ema200Macro * 0.996
        val emaBear = currentPrice <= ema200Macro * 1.004

        val wickBullZone = wickSetup?.status == WickSetupStatus.BUY_SIGNAL ||
            (wickSetup?.activeZone?.type == WickZoneType.DEMAND &&
                wickSetup.status in setOf(WickSetupStatus.IN_ZONE, WickSetupStatus.SWEEPING_ZONE, WickSetupStatus.APPROACHING_ZONE))
        val wickBearZone = wickSetup?.status == WickSetupStatus.SELL_SIGNAL ||
            (wickSetup?.activeZone?.type == WickZoneType.SUPPLY &&
                wickSetup.status in setOf(WickSetupStatus.IN_ZONE, WickSetupStatus.SWEEPING_ZONE, WickSetupStatus.APPROACHING_ZONE))

        val crtBull = crtSetup?.isBullishActiveSweep == true
        val crtBear = crtSetup?.isBearishActiveSweep == true

        val smcBull = hasRecentSmcTrigger(isBull = true, ltf = ltf, mid = mid, htf = htf) ||
            (crtSetup?.isBullishConfirmed == true)
        val smcBear = hasRecentSmcTrigger(isBull = false, ltf = ltf, mid = mid, htf = htf) ||
            (crtSetup?.isBearishConfirmed == true)

        val bullScore = (if (emaBull) 25 else 0) + (if (wickBullZone) 25 else 0) + (if (crtBull) 25 else 0) + (if (smcBull) 25 else 0)
        val bearScore = (if (emaBear) 25 else 0) + (if (wickBearZone) 25 else 0) + (if (crtBear) 25 else 0) + (if (smcBear) 25 else 0)
        val leanBull = bullScore >= bearScore

        val rawSlLong = listOfNotNull(
            wickSetup?.invalidationLevel?.takeIf { it < currentPrice },
            crtSetup?.invalidationLevel?.takeIf { it < currentPrice }
        ).minOrNull() ?: (currentPrice - atr * 1.55)
        val rawSlShort = listOfNotNull(
            wickSetup?.invalidationLevel?.takeIf { it > currentPrice },
            crtSetup?.invalidationLevel?.takeIf { it > currentPrice }
        ).maxOrNull() ?: (currentPrice + atr * 1.55)

        val levels = buildLevels(
            isLong = leanBull,
            entry = currentPrice,
            rawStop = if (leanBull) rawSlLong else rawSlShort,
            atr = atr,
            suggestedTp1 = if (leanBull) {
                wickSetup?.target1Price?.takeIf { it > currentPrice } ?: crtSetup?.target1Equilibrium?.takeIf { it > currentPrice }
            } else {
                wickSetup?.target1Price?.takeIf { it < currentPrice } ?: crtSetup?.target1Equilibrium?.takeIf { it < currentPrice }
            },
            suggestedTp2 = if (leanBull) {
                crtSetup?.target2OppositeExtreme?.takeIf { it > currentPrice } ?: wickSetup?.target2Price?.takeIf { it > currentPrice }
            } else {
                crtSetup?.target2OppositeExtreme?.takeIf { it < currentPrice } ?: wickSetup?.target2Price?.takeIf { it < currentPrice }
            }
        )

        val emaOk = if (leanBull) emaBull else emaBear
        val zoneOk = if (leanBull) wickBullZone else wickBearZone
        val crtOk = if (leanBull) crtBull else crtBear
        val smcOk = if (leanBull) smcBull else smcBear
        val passCount = listOf(emaOk, zoneOk, crtOk, smcOk).count { it }

        // Require strong institutional alignment (at least 3/4 with mandatory sweep or SMC trigger + R:R)
        val bias = when {
            levels.rr < minRr -> TradeBias.WAIT
            leanBull && passCount >= 3 && (crtBull || wickSetup?.status == WickSetupStatus.BUY_SIGNAL) && smcBull -> TradeBias.LONG_BIAS
            !leanBull && passCount >= 3 && (crtBear || wickSetup?.status == WickSetupStatus.SELL_SIGNAL) && smcBear -> TradeBias.SHORT_BIAS
            else -> TradeBias.WAIT
        }

        val dirTag = if (leanBull) "Bullish" else "Bearish"
        val macroLabel = macroTfTag(macro)
        val factors = listOf(
            SystemFactorCheck(
                "200 EMA ($macroLabel)",
                emaOk,
                if (emaOk) "Price aligned $dirTag vs $macroLabel EMA200 (${formatCompact(ema200Macro)})"
                else "Price counter to $macroLabel EMA200 (${formatCompact(ema200Macro)})"
            ),
            SystemFactorCheck(
                "Wick Cluster / OB Zone",
                zoneOk,
                if (zoneOk) wickSetup?.status?.code ?: "Active Zone" else "Not testing aligned cluster"
            ),
            SystemFactorCheck(
                "CRT Sweep Highlighter",
                crtOk,
                if (crtOk) crtSetup?.status?.code ?: "C2 Sweep Active" else "Awaiting C2 sweep reclaim"
            ),
            SystemFactorCheck(
                "SMC CHoCH / FVG Trigger",
                smcOk,
                if (smcOk) "Post-sweep CHoCH/BOS/FVG confirmed" else "Awaiting CHoCH/FVG shift"
            )
        )

        val summary = when (bias) {
            TradeBias.LONG_BIAS -> "A+ Institutional LONG ($passCount/4) • Sweep + SMC trigger aligned"
            TradeBias.SHORT_BIAS -> "A+ Institutional SHORT ($passCount/4) • Sweep + SMC trigger aligned"
            TradeBias.WAIT -> "$passCount/4 $dirTag factors aligned — awaiting sweep/SMC confluence"
        }

        return SystemSignalEvaluation(
            system = TradingSystem.S1_INST,
            bias = bias,
            scorePct = max(bullScore, bearScore),
            factors = factors,
            summary = summary,
            entryPrice = currentPrice,
            stopLossPrice = levels.sl,
            target1Price = levels.tp1,
            target2Price = levels.tp2,
            riskRewardRatio = levels.rr
        )
    }

    /**
     * System 2: VWAP + Volume Profile + Orderflow Stack (60%-70% target, 1H / 4H)
     * Anchored VWAP (Mean) + FRVP (HVN/LVN) + CVD Proxy (Absorption) + RSI Divergence (Exhaustion)
     */
    private fun evaluateSystem2VwapVolumeOrderflow(
        currentPrice: Double,
        mid: TimeframeIndicatorSnapshot,
        htf: TimeframeIndicatorSnapshot,
        minRr: Double
    ): SystemSignalEvaluation {
        val candles = mid.closedCandles
        val atr = mid.currentAtr.coerceIn(currentPrice * 0.004, currentPrice * 0.045)
        val vwap = computeAnchoredVwap(candles, lookback = 60)
        val vp = computeVolumeProfile(candles, lookback = 96, bins = 24, currentPrice = currentPrice, atr = atr)
        val cvd = computeCvdProxy(candles, lookback = 12)
        val rsiDiv = computeRsiDivergence(candles, mid.rsi14, lookback = 42)

        val nearVwap = abs(currentPrice - vwap.value) <= atr * 1.15
        val vwapBull = (currentPrice >= vwap.value * 0.996 && (nearVwap || vwap.priceAboveVwap))
        val vwapBear = (currentPrice <= vwap.value * 1.004 && (nearVwap || !vwap.priceAboveVwap))

        val vpBull = (currentPrice >= vp.pocPrice * 0.996 && vp.nearHvn) ||
            (currentPrice <= vp.valueAreaLow + atr * 0.75) ||
            (vp.nearLvn && currentPrice >= vp.pocPrice)
        val vpBear = (currentPrice <= vp.pocPrice * 1.004 && vp.nearHvn) ||
            (currentPrice >= vp.valueAreaHigh - atr * 0.75) ||
            (vp.nearLvn && currentPrice <= vp.pocPrice)

        val cvdBull = cvd.bullishAbsorption || (cvd.slopeBullish && currentPrice >= vwap.value * 0.995)
        val cvdBear = cvd.bearishAbsorption || (!cvd.slopeBullish && currentPrice <= vwap.value * 1.005)

        val rsiBull = rsiDiv.bullishDivergence || mid.currentRsi <= 46.0
        val rsiBear = rsiDiv.bearishDivergence || mid.currentRsi >= 54.0

        val bullScore = (if (vwapBull) 25 else 0) + (if (vpBull) 25 else 0) + (if (cvdBull) 25 else 0) + (if (rsiBull) 25 else 0)
        val bearScore = (if (vwapBear) 25 else 0) + (if (vpBear) 25 else 0) + (if (cvdBear) 25 else 0) + (if (rsiBear) 25 else 0)
        val leanBull = bullScore >= bearScore

        val rawSlLong = min(vp.valueAreaLow, vwap.value) - atr * 0.55
        val rawSlShort = max(vp.valueAreaHigh, vwap.value) + atr * 0.55
        val levels = buildLevels(
            isLong = leanBull,
            entry = currentPrice,
            rawStop = if (leanBull) rawSlLong else rawSlShort,
            atr = atr,
            suggestedTp1 = if (leanBull) vp.valueAreaHigh.takeIf { it > currentPrice } else vp.valueAreaLow.takeIf { it < currentPrice },
            suggestedTp2 = null
        )

        val vwapOk = if (leanBull) vwapBull else vwapBear
        val vpOk = if (leanBull) vpBull else vpBear
        val cvdOk = if (leanBull) cvdBull else cvdBear
        val rsiOk = if (leanBull) rsiBull else rsiBear
        val passCount = listOf(vwapOk, vpOk, cvdOk, rsiOk).count { it }

        // Require 3/4 factors with either explicit divergence or absorption signal + R:R
        val htfNotHardOpposed = if (leanBull) htf.trendStrengthScore > -55.0 else htf.trendStrengthScore < 55.0
        val orderflowEdge = if (leanBull) (cvd.bullishAbsorption || rsiDiv.bullishDivergence || (cvd.slopeBullish && currentPrice >= vwap.value))
        else (cvd.bearishAbsorption || rsiDiv.bearishDivergence || (!cvd.slopeBullish && currentPrice <= vwap.value))

        val rawBias = when {
            levels.rr < minRr || !htfNotHardOpposed -> TradeBias.WAIT
            leanBull && passCount >= 3 && orderflowEdge && vwapBull -> TradeBias.LONG_BIAS
            !leanBull && passCount >= 3 && orderflowEdge && vwapBear -> TradeBias.SHORT_BIAS
            else -> TradeBias.WAIT
        }

        // Inverted mode: keep exact raw S2 trigger conditions, execute opposite trade with mirrored SL/TP1/TP2
        val invertedBias = when (rawBias) {
            TradeBias.LONG_BIAS -> TradeBias.SHORT_BIAS
            TradeBias.SHORT_BIAS -> TradeBias.LONG_BIAS
            TradeBias.WAIT -> TradeBias.WAIT
        }
        val invertedIsLong = !leanBull
        val mirroredRiskDist = abs(currentPrice - levels.sl)
            .coerceIn(max(atr * 0.75, currentPrice * 0.008), min(atr * 2.8, currentPrice * 0.06))
        val execLevels = buildLevels(
            isLong = invertedIsLong,
            entry = currentPrice,
            rawStop = if (invertedIsLong) currentPrice - mirroredRiskDist else currentPrice + mirroredRiskDist,
            atr = atr,
            suggestedTp1 = if (invertedIsLong) vp.valueAreaHigh.takeIf { it > currentPrice } else vp.valueAreaLow.takeIf { it < currentPrice },
            suggestedTp2 = null
        )

        val factors = listOf(
            SystemFactorCheck(
                "Anchored VWAP",
                vwapOk,
                "AVWAP ${formatCompact(vwap.value)} (${if (vwap.priceAboveVwap) "Above" else "Below"})"
            ),
            SystemFactorCheck(
                "Volume Profile (FRVP)",
                vpOk,
                "POC ${formatCompact(vp.pocPrice)} • ${if (vp.nearHvn) "Near HVN" else if (vp.nearLvn) "LVN Vacuum" else "VA Range"}"
            ),
            SystemFactorCheck(
                "CVD Orderflow (Est.)",
                cvdOk,
                when {
                    cvd.bullishAbsorption -> "Bullish absorption divergence"
                    cvd.bearishAbsorption -> "Bearish absorption divergence"
                    cvd.slopeBullish -> "Positive signed delta slope"
                    else -> "Negative signed delta slope"
                }
            ),
            SystemFactorCheck(
                "RSI Divergence / Exhaustion",
                rsiOk,
                if (rsiDiv.bullishDivergence || rsiDiv.bearishDivergence) rsiDiv.detail else "RSI(14) ${"%.1f".format(mid.currentRsi)}"
            )
        )

        val summary = when (invertedBias) {
            TradeBias.LONG_BIAS -> "Inverted S2: Raw SHORT ($passCount/4) → LONG trade"
            TradeBias.SHORT_BIAS -> "Inverted S2: Raw LONG ($passCount/4) → SHORT trade"
            TradeBias.WAIT -> "$passCount/4 orderflow factors aligned — inverted mode fires opposite trade on trigger"
        }

        return SystemSignalEvaluation(
            system = TradingSystem.S2_VWAP,
            bias = invertedBias,
            scorePct = max(bullScore, bearScore),
            factors = factors,
            summary = summary,
            entryPrice = currentPrice,
            stopLossPrice = execLevels.sl,
            target1Price = execLevels.tp1,
            target2Price = execLevels.tp2,
            riskRewardRatio = execLevels.rr,
            dataNote = "INVERTED MODE: Flips raw S2 LONG↔SHORT signals with mirrored SL/TP1/TP2. CVD is estimated causally from OHLCV signed bar volume."
        )
    }

    /**
     * System 3: Trend Pullback + Volatility Filter (60%-65% target, 4H / 1D)
     * 200 EMA + 50 EMA (Bias) + ADX > 25 (Strength) + Fibonacci Golden Zone (0.5-0.618) + OBV (Volume)
     */
    private fun evaluateSystem3TrendPullbackVolatility(
        currentPrice: Double,
        macro: TimeframeIndicatorSnapshot,
        htf: TimeframeIndicatorSnapshot,
        mid: TimeframeIndicatorSnapshot,
        minRr: Double
    ): SystemSignalEvaluation {
        val atr = htf.currentAtr.coerceIn(currentPrice * 0.004, currentPrice * 0.05)
        val ema50 = macro.currentEma50
        val ema200 = macro.currentEma200

        val biasBull = ema50 > ema200 && currentPrice >= ema200 * 0.992
        val biasBear = ema50 < ema200 && currentPrice <= ema200 * 1.008

        val adxVal = htf.currentAdx
        val adxStrong = adxVal >= 25.0

        val fib = computeFibGoldenZone(htf.closedCandles, lookback = 55, currentPrice = currentPrice, atr = atr)
        val obv = computeObv(mid.closedCandles, emaPeriod = 14)

        val bullScore = (if (biasBull) 30 else 0) + (if (adxStrong) 20 else if (adxVal >= 20.0) 10 else 0) +
            (if (fib.inBullGoldenZone) 25 else 0) + (if (obv.bullishTrend) 25 else 0)
        val bearScore = (if (biasBear) 30 else 0) + (if (adxStrong) 20 else if (adxVal >= 20.0) 10 else 0) +
            (if (fib.inBearGoldenZone) 25 else 0) + (if (obv.bearishTrend) 25 else 0)
        val leanBull = bullScore >= bearScore

        val rawSlLong = fib.bullZoneLow - atr * 0.65
        val rawSlShort = fib.bearZoneHigh + atr * 0.65
        val levels = buildLevels(
            isLong = leanBull,
            entry = currentPrice,
            rawStop = if (leanBull) rawSlLong else rawSlShort,
            atr = atr,
            suggestedTp1 = if (leanBull) fib.swingHigh.takeIf { it > currentPrice } else fib.swingLow.takeIf { it < currentPrice },
            suggestedTp2 = null
        )

        val biasOk = if (leanBull) biasBull else biasBear
        val fibOk = if (leanBull) fib.inBullGoldenZone else fib.inBearGoldenZone
        val obvOk = if (leanBull) obv.bullishTrend else obv.bearishTrend
        val passCount = listOf(biasOk, adxStrong, fibOk, obvOk).count { it }

        // Strictly require EMA trend bias + ADX > 25 + Golden Zone pullback (or OBV + strong trend alignment)
        val bias = when {
            levels.rr < minRr || !adxStrong || !biasOk -> TradeBias.WAIT
            leanBull && fibOk && obvOk -> TradeBias.LONG_BIAS
            !leanBull && fibOk && obvOk -> TradeBias.SHORT_BIAS
            else -> TradeBias.WAIT
        }

        val zoneText = if (leanBull) {
            "${formatCompact(fib.bullZoneLow)}–${formatCompact(fib.bullZoneHigh)}"
        } else {
            "${formatCompact(fib.bearZoneLow)}–${formatCompact(fib.bearZoneHigh)}"
        }

        val macroLabel = macroTfTag(macro)
        val factors = listOf(
            SystemFactorCheck(
                "EMA 50 / 200 Bias ($macroLabel)",
                biasOk,
                if (biasBull) "Bullish $macroLabel (EMA50 > EMA200)" else if (biasBear) "Bearish $macroLabel (EMA50 < EMA200)" else "Mixed $macroLabel EMA stack"
            ),
            SystemFactorCheck(
                "ADX Volatility Filter",
                adxStrong,
                "ADX ${"%.1f".format(adxVal)} (${if (adxStrong) "> 25 Strong" else "< 25 Choppy"})"
            ),
            SystemFactorCheck(
                "Fib Golden Zone (0.5–0.618)",
                fibOk,
                if (fibOk) "Inside $zoneText" else "Zone $zoneText"
            ),
            SystemFactorCheck(
                "OBV Volume Flow",
                obvOk,
                if (obv.bullishTrend) "OBV rising above EMA14" else if (obv.bearishTrend) "OBV falling below EMA14" else "OBV flat/mixed"
            )
        )

        val summary = when (bias) {
            TradeBias.LONG_BIAS -> "Trend Pullback LONG (4/4) • ADX ${"%.0f".format(adxVal)} + Golden Zone + OBV"
            TradeBias.SHORT_BIAS -> "Trend Pullback SHORT (4/4) • ADX ${"%.0f".format(adxVal)} + Golden Zone + OBV"
            TradeBias.WAIT -> "$passCount/4 pullback conditions met — awaiting ADX > 25 & Fib 0.5–0.618 tap"
        }

        return SystemSignalEvaluation(
            system = TradingSystem.S3_TREND,
            bias = bias,
            scorePct = max(bullScore, bearScore),
            factors = factors,
            summary = summary,
            entryPrice = currentPrice,
            stopLossPrice = levels.sl,
            target1Price = levels.tp1,
            target2Price = levels.tp2,
            riskRewardRatio = levels.rr
        )
    }

    /**
     * System 4: Weighted Confluence Scoring Engine (60%-70% target, 4H / 1D)
     * Swing Confluence Index (CP-SCI proxy) + 200 EMA + Volume Profile + ATR Stop-Loss
     */
    private fun evaluateSystem4WeightedConfluence(
        currentPrice: Double,
        macro: TimeframeIndicatorSnapshot,
        htf: TimeframeIndicatorSnapshot,
        mid: TimeframeIndicatorSnapshot,
        ltf: TimeframeIndicatorSnapshot?,
        minRr: Double
    ): SystemSignalEvaluation {
        val atr = htf.currentAtr.coerceIn(currentPrice * 0.004, currentPrice * 0.05)
        val vp = computeVolumeProfile(htf.closedCandles, lookback = 96, bins = 24, currentPrice = currentPrice, atr = atr)

        // Weighted Swing Confluence Score (CP-SCI proxy, 0..100 for bull & bear)
        var bullPts = 0
        var bearPts = 0

        // 1. Macro trend EMA alignment (25 pts)
        if (macro.currentEma20 > macro.currentEma50) bullPts += 13 else bearPts += 13
        if (macro.currentEma50 > macro.currentEma200) bullPts += 12 else bearPts += 12

        // 2. Market structure BOS/CHoCH (25 pts)
        when (htf.structure.bias) {
            StructureBias.BULLISH -> bullPts += 15
            StructureBias.BEARISH -> bearPts += 15
            StructureBias.RANGING -> {}
        }
        when (mid.structure.bias) {
            StructureBias.BULLISH -> bullPts += 10
            StructureBias.BEARISH -> bearPts += 10
            StructureBias.RANGING -> {}
        }

        // 3. Momentum RSI + MACD (25 pts)
        if (htf.currentMacdHist > 0.0) bullPts += 13 else bearPts += 13
        if (htf.currentRsi in 50.0..70.0) bullPts += 12 else if (htf.currentRsi in 30.0..50.0) bearPts += 12

        // 4. LTF Supertrend + Relative Volume + ADX boost (25 pts)
        val stAgreeBull = (ltf?.currentSupertrendDir ?: mid.currentSupertrendDir) > 0
        val stAgreeBear = (ltf?.currentSupertrendDir ?: mid.currentSupertrendDir) < 0
        if (stAgreeBull) bullPts += 12 else if (stAgreeBear) bearPts += 12
        if (mid.currentRvol >= 1.10) {
            if (mid.closedCandles.last().close >= mid.closedCandles.last().open) bullPts += 8 else bearPts += 8
        }
        if (htf.currentAdx >= 22.0) {
            if (htf.currentPlusDi > htf.currentMinusDi) bullPts += 5 else bearPts += 5
        }

        val leanBull = bullPts >= bearPts
        val topScore = max(bullPts, bearPts).coerceIn(0, 100)
        val sciStrong = topScore >= 72

        val ema200Ok = if (leanBull) currentPrice >= macro.currentEma200 else currentPrice <= macro.currentEma200
        val vpOk = if (leanBull) {
            currentPrice >= vp.pocPrice * 0.996 || vp.nearHvn
        } else {
            currentPrice <= vp.pocPrice * 1.004 || vp.nearHvn
        }
        val atrStopDist = (atr * 1.8).coerceIn(currentPrice * 0.008, currentPrice * 0.06)
        val rawSl = if (leanBull) currentPrice - atrStopDist else currentPrice + atrStopDist
        val levels = buildLevels(
            isLong = leanBull,
            entry = currentPrice,
            rawStop = rawSl,
            atr = atr,
            suggestedTp1 = null,
            suggestedTp2 = null
        )
        val atrHealthy = htf.currentAtrPct in 0.35..6.5

        val passCount = listOf(sciStrong, ema200Ok, vpOk, atrHealthy).count { it }
        val bias = when {
            levels.rr < minRr || !atrHealthy -> TradeBias.WAIT
            leanBull && sciStrong && ema200Ok && vpOk -> TradeBias.LONG_BIAS
            !leanBull && sciStrong && ema200Ok && vpOk -> TradeBias.SHORT_BIAS
            else -> TradeBias.WAIT
        }

        val factors = listOf(
            SystemFactorCheck(
                "Swing Confluence Index (CP-SCI*)",
                sciStrong,
                "Score $topScore/100 (${if (sciStrong) "≥ 72 Trigger" else "Need ≥ 72"})"
            ),
            SystemFactorCheck(
                "200 EMA (${macroTfTag(macro)})",
                ema200Ok,
                if (ema200Ok) "Aligned with ${macroTfTag(macro)} EMA200 (${formatCompact(macro.currentEma200)})"
                else "Opposes ${macroTfTag(macro)} EMA200 (${formatCompact(macro.currentEma200)})"
            ),
            SystemFactorCheck(
                "Volume Profile POC",
                vpOk,
                "POC ${formatCompact(vp.pocPrice)} (${if (vpOk) "Favorable side" else "Counter side"})"
            ),
            SystemFactorCheck(
                "ATR Stop-Loss Guard",
                atrHealthy,
                "SL dist ${"%.2f".format((abs(currentPrice - levels.sl) / currentPrice) * 100.0)}% (ATR ${"%.2f".format(htf.currentAtrPct)}%)"
            )
        )

        val summary = when (bias) {
            TradeBias.LONG_BIAS -> "Weighted Score LONG ($topScore/100) • EMA200 + POC + ATR aligned"
            TradeBias.SHORT_BIAS -> "Weighted Score SHORT ($topScore/100) • EMA200 + POC + ATR aligned"
            TradeBias.WAIT -> "Score $topScore/100 ($passCount/4 checks) — needs ≥ 72 + EMA200 + POC"
        }

        return SystemSignalEvaluation(
            system = TradingSystem.S4_SCORE,
            bias = bias,
            scorePct = topScore,
            factors = factors,
            summary = summary,
            entryPrice = currentPrice,
            stopLossPrice = levels.sl,
            target1Price = levels.tp1,
            target2Price = levels.tp2,
            riskRewardRatio = levels.rr,
            dataNote = "*CP-SCI uses a weighted Swing Confluence Score proxy (no public TradingView CP-SCI script exists)."
        )
    }

    private fun hasRecentSmcTrigger(
        isBull: Boolean,
        ltf: TimeframeIndicatorSnapshot?,
        mid: TimeframeIndicatorSnapshot,
        htf: TimeframeIndicatorSnapshot
    ): Boolean {
        val snaps = listOfNotNull(ltf, mid, htf)
        for (snap in snaps) {
            val recentCutoffMs = snap.closedCandles.lastOrNull()?.timestampMs?.minus(snap.timeframe.intervalMs * 8L) ?: 0L
            val foundEv = snap.structure.events.any { ev ->
                ev.timestampMs >= recentCutoffMs && if (isBull) {
                    ev.type == StructureEventType.BULLISH_CHOCH || ev.type == StructureEventType.BULLISH_BOS || ev.type == StructureEventType.BULLISH_SWEEP
                } else {
                    ev.type == StructureEventType.BEARISH_CHOCH || ev.type == StructureEventType.BEARISH_BOS || ev.type == StructureEventType.BEARISH_SWEEP
                }
            }
            if (foundEv) return true
            val bars = snap.closedCandles
            if (bars.size >= 4) {
                val start = max(2, bars.size - 8)
                for (i in bars.lastIndex downTo start) {
                    val b1 = bars[i - 2]
                    val b2 = bars[i - 1]
                    val b3 = bars[i]
                    if (isBull && b3.low - b1.high > b2.close * 0.0008 && b2.close > b2.open) return true
                    if (!isBull && b1.low - b3.high > b2.close * 0.0008 && b2.close < b2.open) return true
                }
            }
        }
        return false
    }

    internal fun computeAnchoredVwap(candles: List<Candle>, lookback: Int = 60): AnchoredVwapResult {
        val startIdx = max(0, candles.size - lookback)
        val window = candles.subList(startIdx, candles.size)
        val swingLowIdx = window.indices.minByOrNull { window[it].low } ?: 0
        val swingHighIdx = window.indices.maxByOrNull { window[it].high } ?: 0
        // Anchor from whichever major swing extreme occurred more recently (but at least 3 bars ago when possible)
        val anchorLocal = max(swingLowIdx, swingHighIdx).let { latest ->
            if (latest >= window.size - 2 && min(swingLowIdx, swingHighIdx) < window.size - 3) min(swingLowIdx, swingHighIdx)
            else latest
        }
        var pv = 0.0
        var vol = 0.0
        for (i in anchorLocal until window.size) {
            val c = window[i]
            val typ = (c.high + c.low + c.close) / 3.0
            val v = c.volume.coerceAtLeast(1e-6)
            pv += typ * v
            vol += v
        }
        val vwap = if (vol > 0.0) pv / vol else window.last().close
        return AnchoredVwapResult(
            value = vwap,
            anchorPrice = window[anchorLocal].close,
            anchorBarIndex = startIdx + anchorLocal,
            priceAboveVwap = window.last().close >= vwap
        )
    }

    internal fun computeVolumeProfile(
        candles: List<Candle>,
        lookback: Int = 96,
        bins: Int = 24,
        currentPrice: Double,
        atr: Double
    ): VolumeProfileResult {
        val window = candles.takeLast(min(lookback, candles.size))
        val minLow = window.minOf { it.low }
        val maxHigh = window.maxOf { it.high }
        val span = (maxHigh - minLow).coerceAtLeast(currentPrice * 0.005)
        val step = span / bins.toDouble()
        val bucketVol = DoubleArray(bins)

        for (c in window) {
            val typ = (c.high + c.low + c.close) / 3.0
            val idx = ((typ - minLow) / step).toInt().coerceIn(0, bins - 1)
            bucketVol[idx] += c.volume.coerceAtLeast(0.0)
        }

        val pocIdx = bucketVol.indices.maxByOrNull { bucketVol[it] } ?: (bins / 2)
        val pocPrice = minLow + (pocIdx + 0.5) * step
        val totalVol = bucketVol.sum().coerceAtLeast(1e-9)

        // Expand around POC until >= 70% of volume is inside Value Area
        var vaLowIdx = pocIdx
        var vaHighIdx = pocIdx
        var accVol = bucketVol[pocIdx]
        while (accVol / totalVol < 0.70 && (vaLowIdx > 0 || vaHighIdx < bins - 1)) {
            val downVol = if (vaLowIdx > 0) bucketVol[vaLowIdx - 1] else -1.0
            val upVol = if (vaHighIdx < bins - 1) bucketVol[vaHighIdx + 1] else -1.0
            if (upVol >= downVol && vaHighIdx < bins - 1) {
                vaHighIdx++
                accVol += bucketVol[vaHighIdx]
            } else if (vaLowIdx > 0) {
                vaLowIdx--
                accVol += bucketVol[vaLowIdx]
            } else break
        }

        val avgVol = totalVol / bins.toDouble()
        val hvnPrices = bucketVol.indices.filter { bucketVol[it] >= avgVol * 1.35 }.map { minLow + (it + 0.5) * step }
        val lvnPrices = bucketVol.indices.filter { bucketVol[it] <= avgVol * 0.55 }.map { minLow + (it + 0.5) * step }
        val nearestHvn = hvnPrices.minByOrNull { abs(it - currentPrice) } ?: pocPrice
        val nearestLvn = lvnPrices.minByOrNull { abs(it - currentPrice) } ?: pocPrice

        val tol = max(atr * 0.65, currentPrice * 0.004)
        return VolumeProfileResult(
            pocPrice = pocPrice,
            valueAreaLow = minLow + vaLowIdx * step,
            valueAreaHigh = minLow + (vaHighIdx + 1) * step,
            nearestHvn = nearestHvn,
            nearestLvn = nearestLvn,
            nearHvn = abs(currentPrice - nearestHvn) <= tol,
            nearLvn = abs(currentPrice - nearestLvn) <= tol
        )
    }

    internal fun computeCvdProxy(candles: List<Candle>, lookback: Int = 12): CvdProxyResult {
        val window = candles.takeLast(min(lookback * 2, candles.size))
        if (window.size < 4) {
            return CvdProxyResult(0.0, 0.0, false, false, false)
        }
        val half = window.size / 2
        fun signedDelta(c: Candle): Double {
            val range = (c.high - c.low).coerceAtLeast(1e-9)
            val ratio = ((c.close - c.low) - (c.high - c.close)) / range // [-1, +1]
            return c.volume * ratio
        }
        val prevBars = window.subList(0, half)
        val recBars = window.subList(half, window.size)
        val prevDelta = prevBars.sumOf { signedDelta(it) }
        val recDelta = recBars.sumOf { signedDelta(it) }

        val prevClose = prevBars.last().close
        val recClose = recBars.last().close
        // Bullish absorption: price dipped slightly or flat while CVD delta improved strongly
        val bullAbsorb = recClose <= prevClose * 1.003 && recDelta > prevDelta && recDelta > 0.0
        // Bearish absorption: price pushed higher or flat while CVD delta faded sharply
        val bearAbsorb = recClose >= prevClose * 0.997 && recDelta < prevDelta && recDelta < 0.0

        return CvdProxyResult(
            recentDeltaSum = recDelta,
            previousDeltaSum = prevDelta,
            bullishAbsorption = bullAbsorb,
            bearishAbsorption = bearAbsorb,
            slopeBullish = recDelta >= prevDelta
        )
    }

    internal fun computeRsiDivergence(candles: List<Candle>, rsi: List<Double>, lookback: Int = 42): RsiDivergenceResult {
        if (candles.size < 14 || rsi.size != candles.size) {
            return RsiDivergenceResult(false, false, "RSI history short")
        }
        val end = candles.lastIndex
        val start = max(2, end - lookback)
        val mid = (start + end) / 2
        if (mid <= start + 2 || end <= mid + 2) {
            return RsiDivergenceResult(false, false, "Insufficient swing span")
        }

        val pLow1Idx = (start..mid).minByOrNull { candles[it].low } ?: start
        val pLow2Idx = ((mid + 1)..end).minByOrNull { candles[it].low } ?: end
        val pHigh1Idx = (start..mid).maxByOrNull { candles[it].high } ?: start
        val pHigh2Idx = ((mid + 1)..end).maxByOrNull { candles[it].high } ?: end

        val bullDiv = candles[pLow2Idx].low < candles[pLow1Idx].low * 0.999 &&
            rsi[pLow2Idx] > rsi[pLow1Idx] + 2.5 &&
            rsi[pLow2Idx] <= 48.0
        val bearDiv = candles[pHigh2Idx].high > candles[pHigh1Idx].high * 1.001 &&
            rsi[pHigh2Idx] < rsi[pHigh1Idx] - 2.5 &&
            rsi[pHigh2Idx] >= 52.0

        val detail = when {
            bullDiv -> "Bullish div (RSI ${"%.0f".format(rsi[pLow1Idx])}→${"%.0f".format(rsi[pLow2Idx])})"
            bearDiv -> "Bearish div (RSI ${"%.0f".format(rsi[pHigh1Idx])}→${"%.0f".format(rsi[pHigh2Idx])})"
            else -> "No swing RSI divergence"
        }
        return RsiDivergenceResult(bullDiv, bearDiv, detail)
    }

    internal fun computeObv(candles: List<Candle>, emaPeriod: Int = 14): ObvResult {
        if (candles.size < 3) return ObvResult(0.0, 0.0, false, false)
        val obv = DoubleArray(candles.size)
        for (i in 1 until candles.size) {
            obv[i] = when {
                candles[i].close > candles[i - 1].close -> obv[i - 1] + candles[i].volume
                candles[i].close < candles[i - 1].close -> obv[i - 1] - candles[i].volume
                else -> obv[i - 1]
            }
        }
        val k = 2.0 / (emaPeriod + 1.0)
        var ema = obv[0]
        for (i in 1 until obv.size) {
            ema = obv[i] * k + ema * (1.0 - k)
        }
        val last = obv.last()
        val prev = obv[max(0, obv.lastIndex - 3)]
        return ObvResult(
            latestObv = last,
            obvEma = ema,
            bullishTrend = last >= ema && last >= prev,
            bearishTrend = last <= ema && last <= prev
        )
    }

    internal fun computeFibGoldenZone(
        candles: List<Candle>,
        lookback: Int = 55,
        currentPrice: Double,
        atr: Double
    ): FibGoldenZoneResult {
        val window = candles.takeLast(min(lookback, candles.size))
        val swingLow = window.minOf { it.low }
        val swingHigh = window.maxOf { it.high }
        val span = (swingHigh - swingLow).coerceAtLeast(currentPrice * 0.005)
        val buf = atr * 0.15

        val bullLow = swingHigh - span * 0.618
        val bullHigh = swingHigh - span * 0.500
        val bearLow = swingLow + span * 0.500
        val bearHigh = swingLow + span * 0.618

        return FibGoldenZoneResult(
            swingLow = swingLow,
            swingHigh = swingHigh,
            bullZoneLow = bullLow,
            bullZoneHigh = bullHigh,
            bearZoneLow = bearLow,
            bearZoneHigh = bearHigh,
            inBullGoldenZone = currentPrice in (bullLow - buf)..(bullHigh + buf),
            inBearGoldenZone = currentPrice in (bearLow - buf)..(bearHigh + buf)
        )
    }

    private data class LevelSet(val sl: Double, val tp1: Double, val tp2: Double, val rr: Double)

    private fun buildLevels(
        isLong: Boolean,
        entry: Double,
        rawStop: Double,
        atr: Double,
        suggestedTp1: Double?,
        suggestedTp2: Double?
    ): LevelSet {
        val minRisk = max(atr * 0.75, entry * 0.008)
        val maxRisk = min(atr * 2.8, entry * 0.06).coerceAtLeast(minRisk)
        val riskDist = abs(entry - rawStop).coerceIn(minRisk, maxRisk)
        val sl = if (isLong) entry - riskDist else entry + riskDist

        val tp1 = if (isLong) {
            suggestedTp1?.takeIf { it >= entry + riskDist * 1.50 && it <= entry + riskDist * 2.6 }
                ?: (entry + riskDist * 1.55)
        } else {
            suggestedTp1?.takeIf { it <= entry - riskDist * 1.50 && it >= entry - riskDist * 2.6 }
                ?: (entry - riskDist * 1.55)
        }
        val tp2 = if (isLong) {
            suggestedTp2?.takeIf { it > tp1 * 1.003 && it <= entry + riskDist * 3.5 }
                ?: (entry + riskDist * 2.50)
        } else {
            suggestedTp2?.takeIf { it < tp1 * 0.997 && it >= entry - riskDist * 3.5 }
                ?: (entry - riskDist * 2.50)
        }
        val rr = if (riskDist > 1e-9) abs(tp1 - entry) / riskDist else 0.0
        return LevelSet(sl = sl, tp1 = tp1, tp2 = tp2, rr = rr)
    }

    private fun emptyEvaluation(
        system: TradingSystem,
        price: Double,
        reason: String
    ): SystemSignalEvaluation = SystemSignalEvaluation(
        system = system,
        bias = TradeBias.WAIT,
        scorePct = 0,
        factors = emptyList(),
        summary = reason,
        entryPrice = price,
        stopLossPrice = price,
        target1Price = price,
        target2Price = price,
        riskRewardRatio = 0.0
    )

    private fun formatCompact(p: Double): String = when {
        p >= 1000.0 -> "$${"%.1f".format(p)}"
        p >= 1.0 -> "$${"%.2f".format(p)}"
        else -> "$${"%.4f".format(p)}"
    }
}
