package com.example.analysis

import com.example.config.WorkstationSettings
import com.example.data.model.LiveTickerSnapshot
import com.example.data.model.PairDataReadiness
import com.example.data.model.PairHealthRow
import com.example.indicators.StructureBias
import com.example.indicators.TimeframeIndicatorSnapshot
import com.example.indicators.TrendDirection
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class HorizonMovementEstimate(
    val horizonHours: Int,
    val expectedReturnPct: Double,
    val medianReturnPct: Double,
    val expectedUpsidePct: Double,
    val expectedDownsidePct: Double,
    val targetLowPrice: Double,
    val targetHighPrice: Double,
    val atrVolatilityRangePct: Double
)

enum class TradeBias(val label: String) {
    LONG_BIAS("LONG BIAS"),
    SHORT_BIAS("SHORT BIAS"),
    WAIT("WAIT")
}

data class DecisionResult(
    val bias: TradeBias,
    val supportingProbabilityPct: Double,
    val setupReadinessPct: Int,
    val readinessLean: TradeBias,
    val nextTriggerSummary: String,
    val reasonsFor: List<String>,
    val reasonsAgainst: List<String>,
    val requiredConfirmations: List<String>,
    val invalidationConditions: List<String>
)

data class RiskScenario(
    val biasContext: TradeBias,
    val entryZoneLow: Double,
    val entryZoneHigh: Double,
    val invalidationLevel: Double,
    val atrStopReference: Double,
    val target1Price: Double,
    val target2Price: Double,
    val riskRewardRatio: Double,
    val roundTripCostPct: Double,
    val expectedValuePct: Double,
    val atrPct: Double
)

data class CoinAnalysisBundle(
    val symbol: String,
    val displayName: String,
    val currentPrice: Double,
    val priceChange24hPct: Double?,
    val isLivePrice: Boolean,
    val priceTimestampMs: Long?,
    val exchangeSource: String,
    val snap4h: TimeframeIndicatorSnapshot?,
    val snap1h: TimeframeIndicatorSnapshot?,
    val snap15m: TimeframeIndicatorSnapshot?,
    val mtf: MtfAlignmentResult,
    val probabilities: ProbabilitySuiteResult,
    val movements: List<HorizonMovementEstimate>,
    val decision: DecisionResult,
    val riskScenario: RiskScenario?,
    val healthRow: PairHealthRow?,
    val archiveComparison: LiveArchiveComparison? = null,
    val fvgSetup: FvgDisplacementSetup? = null
)

object ExpectedMovementEngine {

    fun calculate(
        currentPrice: Double,
        anchor: TimeframeIndicatorSnapshot?,
        probabilities: ProbabilitySuiteResult
    ): List<HorizonMovementEstimate> {
        if (currentPrice <= 0.0 || anchor == null) return emptyList()
        val baseAtrPct = anchor.currentAtrPct.coerceIn(0.2, 8.0)

        return probabilities.horizons.map { h ->
            val barsScale = sqrt(max(1.0, (h.horizonHours * 3_600_000.0) / anchor.timeframe.intervalMs.toDouble()))
            val atrRangePct = baseAtrPct * barsScale
            val upsidePct = max(h.p75ReturnPct, 0.45 * atrRangePct)
            val downsidePct = abs(min(h.p25ReturnPct, -0.45 * atrRangePct))

            HorizonMovementEstimate(
                horizonHours = h.horizonHours,
                expectedReturnPct = h.expectedReturnPct,
                medianReturnPct = h.medianReturnPct,
                expectedUpsidePct = upsidePct,
                expectedDownsidePct = downsidePct,
                targetLowPrice = currentPrice * (1.0 - downsidePct / 100.0),
                targetHighPrice = currentPrice * (1.0 + upsidePct / 100.0),
                atrVolatilityRangePct = atrRangePct
            )
        }
    }
}

object DecisionEngine {

    fun evaluate(
        currentPrice: Double,
        snap4h: TimeframeIndicatorSnapshot?,
        snap1h: TimeframeIndicatorSnapshot?,
        snap15m: TimeframeIndicatorSnapshot?,
        mtf: MtfAlignmentResult,
        probSuite: ProbabilitySuiteResult,
        movements: List<HorizonMovementEstimate>,
        risk: RiskScenario?,
        healthRow: PairHealthRow?,
        settings: WorkstationSettings,
        fvgSetup: FvgDisplacementSetup? = null
    ): DecisionResult {
        val reasonsFor = mutableListOf<String>()
        val reasonsAgainst = mutableListOf<String>()
        val confirmations = mutableListOf<String>()
        val invalidations = mutableListOf<String>()

        val primaryForecast = probSuite.primary24h ?: probSuite.primary4h
        if (primaryForecast == null || currentPrice <= 0.0) {
            return DecisionResult(
                bias = TradeBias.WAIT,
                supportingProbabilityPct = 0.0,
                setupReadinessPct = 0,
                readinessLean = TradeBias.WAIT,
                nextTriggerSummary = "Sync live market data to evaluate setup readiness.",
                reasonsFor = emptyList(),
                reasonsAgainst = listOf("INSUFFICIENT DATA: Missing historical or live candles."),
                requiredConfirmations = listOf("Refresh live market data to load 15m / 1H / 4H candles."),
                invalidationConditions = emptyList()
            )
        }

        val pUp = primaryForecast.probUpPct
        val pDown = primaryForecast.probDownPct
        val probEdge = abs(pUp - pDown)
        val roundTripCostPct = 2.0 * (settings.tradingFeePct + settings.slippagePct)
        val primaryMove = movements.firstOrNull { it.horizonHours == primaryForecast.horizonHours }
        val anchor = snap1h ?: snap4h ?: snap15m
        val atrPct = anchor?.currentAtrPct ?: 0.0

        // Check data quality & uncertainty
        val dataPoor = primaryForecast.insufficientData ||
            (healthRow?.readiness == PairDataReadiness.MISSING)
        if (dataPoor) {
            reasonsAgainst.add("Insufficient closed historical sample size (${primaryForecast.comparableSamplesCount} bars) for high-confidence signaling.")
        }
        if (healthRow?.mixedExchangeWarning == true) {
            reasonsAgainst.add("Mixed exchange provenance detected (${healthRow.exchangesDetected.joinToString()}).")
        }
        if (atrPct > settings.maxAcceptableVolatilityPct) {
            reasonsAgainst.add("Volatility elevated (${"%.2f".format(atrPct)}% ATR > ${settings.maxAcceptableVolatilityPct}% limit).")
        }
        if (mtf.hasMajorConflict) {
            reasonsAgainst.add("Timeframe conflict: ${mtf.conflictingTimeframes.joinToString(", ")}.")
        }
        if (probEdge < settings.minProbabilityEdgePct) {
            reasonsAgainst.add("Directional probability edge (${"%.1f".format(probEdge)}%) is below threshold (${settings.minProbabilityEdgePct}%).")
        }
        val expectedAbsMove = abs(primaryForecast.expectedReturnPct)
        if (expectedAbsMove < roundTripCostPct * 1.5) {
            reasonsAgainst.add("Expected move (${"%.2f".format(expectedAbsMove)}%) is small relative to fees + slippage (${"%.2f".format(roundTripCostPct)}%).")
        }

        val longCandidate = pUp >= settings.minDirectionalProbabilityPct &&
            pUp > pDown + settings.minProbabilityEdgePct &&
            (mtf.trend4h == TrendDirection.BULLISH || mtf.trend4h == null && mtf.trend1h == TrendDirection.BULLISH) &&
            (mtf.trend1h == TrendDirection.BULLISH || mtf.trend1h == null) &&
            !mtf.hasMajorConflict

        val shortCandidate = pDown >= settings.minDirectionalProbabilityPct &&
            pDown > pUp + settings.minProbabilityEdgePct &&
            (mtf.trend4h == TrendDirection.BEARISH || mtf.trend4h == null && mtf.trend1h == TrendDirection.BEARISH) &&
            (mtf.trend1h == TrendDirection.BEARISH || mtf.trend1h == null) &&
            !mtf.hasMajorConflict

        val rrOk = (risk?.riskRewardRatio ?: 0.0) >= settings.minRiskRewardRatio

        val fvgBullTrigger = fvgSetup?.status == FvgSetupStatus.CONFIRMED_CONTINUATION &&
            fvgSetup.direction == FvgDirection.BULLISH &&
            pUp >= pDown + 4.0 &&
            (fvgSetup.estimatedRiskReward ?: 0.0) >= settings.minRiskRewardRatio

        val fvgBearTrigger = fvgSetup?.status == FvgSetupStatus.CONFIRMED_CONTINUATION &&
            fvgSetup.direction == FvgDirection.BEARISH &&
            pDown >= pUp + 4.0 &&
            (fvgSetup.estimatedRiskReward ?: 0.0) >= settings.minRiskRewardRatio

        val finalBias = when {
            dataPoor || atrPct > settings.maxAcceptableVolatilityPct -> TradeBias.WAIT
            (longCandidate && rrOk && (mtf.trend15m == TrendDirection.BULLISH || mtf.trend15m == null)) || fvgBullTrigger -> TradeBias.LONG_BIAS
            (shortCandidate && rrOk && (mtf.trend15m == TrendDirection.BEARISH || mtf.trend15m == null)) || fvgBearTrigger -> TradeBias.SHORT_BIAS
            else -> TradeBias.WAIT
        }

        // Populate supporting & invalidating explanations
        if (pUp > pDown) {
            reasonsFor.add("${primaryForecast.horizonHours}h Bullish probability is ${"%.1f".format(pUp)}% vs ${"%.1f".format(pDown)}% bearish (n=${primaryForecast.comparableSamplesCount}).")
        } else {
            reasonsFor.add("${primaryForecast.horizonHours}h Bearish probability is ${"%.1f".format(pDown)}% vs ${"%.1f".format(pUp)}% bullish (n=${primaryForecast.comparableSamplesCount}).")
        }
        if (mtf.agreeingTimeframes.isNotEmpty()) {
            reasonsFor.add("Aligned timeframes: ${mtf.agreeingTimeframes.joinToString(", ")}.")
        }
        if (primaryMove != null) {
            reasonsFor.add("Expected upside ${"%.2f".format(primaryMove.expectedUpsidePct)}% vs downside ${"%.2f".format(primaryMove.expectedDownsidePct)}%.")
        }
        if (snap4h?.structure?.bias == StructureBias.BULLISH) {
            reasonsFor.add("4H market structure shows bullish HH/HL progression.")
        } else if (snap4h?.structure?.bias == StructureBias.BEARISH) {
            reasonsFor.add("4H market structure shows bearish LH/LL progression.")
        }

        if (finalBias == TradeBias.WAIT) {
            if (mtf.entryPullbackOpportunity) {
                confirmations.add("Wait for 15m candle close to realign with 4H/1H (${mtf.overallDirection.label}).")
            } else {
                confirmations.add("Wait for directional probability >= ${settings.minDirectionalProbabilityPct}% with >= ${settings.minProbabilityEdgePct}% edge and 4H/1H/15m alignment.")
            }
            if (!rrOk) {
                confirmations.add("Wait for pullback to improve hypothetical R:R above ${settings.minRiskRewardRatio}:1.")
            }
        } else if (finalBias == TradeBias.LONG_BIAS) {
            confirmations.add("4H, 1H, and 15m aligned bullish with positive R:R (${"%.2f".format(risk?.riskRewardRatio ?: 0.0)}).")
            risk?.let {
                invalidations.add("1H or 4H close below invalidation level ${formatPrice(it.invalidationLevel)}.")
            }
            invalidations.add("Bearish CHoCH on 1H or 15m Supertrend flip to red.")
        } else {
            confirmations.add("4H, 1H, and 15m aligned bearish with positive R:R (${"%.2f".format(risk?.riskRewardRatio ?: 0.0)}).")
            risk?.let {
                invalidations.add("1H or 4H close above invalidation level ${formatPrice(it.invalidationLevel)}.")
            }
            invalidations.add("Bullish CHoCH on 1H or 15m Supertrend flip to green.")
        }

        if (fvgSetup != null && fvgSetup.status != FvgSetupStatus.NO_SETUP && fvgSetup.status != FvgSetupStatus.FAILED_SETUP) {
            val dirText = fvgSetup.direction?.label ?: ""
            val stageText = fvgSetup.retracementStage?.label ?: ""
            when (fvgSetup.status) {
                FvgSetupStatus.CONFIRMED_CONTINUATION -> {
                    reasonsFor.add("4H $dirText FVG continuation confirmed ($stageText; 15M: ${fvgSetup.confirmation15m}).")
                }
                FvgSetupStatus.ACTIVE_SETUP -> {
                    reasonsFor.add("Price inside 4H $dirText FVG ($stageText, ${"%.0f".format(fvgSetup.retracementPct ?: 0.0)}% mitigated).")
                    if (finalBias == TradeBias.WAIT) {
                        confirmations.add(0, "4H $dirText FVG active ($stageText) — awaiting 15M rejection close.")
                    }
                }
                FvgSetupStatus.APPROACHING_FVG -> {
                    reasonsFor.add("Approaching 4H $dirText FVG (${"%.2f".format(abs(fvgSetup.currentDistanceFromFvgPct ?: 0.0))}% away).")
                }
                else -> {}
            }
        }

        val supportingProb = when (finalBias) {
            TradeBias.LONG_BIAS -> pUp
            TradeBias.SHORT_BIAS -> pDown
            TradeBias.WAIT -> max(pUp, pDown)
        }

        val leanDir = when {
            fvgSetup?.direction == FvgDirection.BULLISH && fvgSetup.status in setOf(FvgSetupStatus.ACTIVE_SETUP, FvgSetupStatus.CONFIRMED_CONTINUATION, FvgSetupStatus.APPROACHING_FVG) ->
                TrendDirection.BULLISH
            fvgSetup?.direction == FvgDirection.BEARISH && fvgSetup.status in setOf(FvgSetupStatus.ACTIVE_SETUP, FvgSetupStatus.CONFIRMED_CONTINUATION, FvgSetupStatus.APPROACHING_FVG) ->
                TrendDirection.BEARISH
            mtf.overallDirection == TrendDirection.BULLISH -> TrendDirection.BULLISH
            mtf.overallDirection == TrendDirection.BEARISH -> TrendDirection.BEARISH
            pUp >= pDown -> TrendDirection.BULLISH
            else -> TrendDirection.BEARISH
        }
        val readinessLean = if (leanDir == TrendDirection.BULLISH) TradeBias.LONG_BIAS else TradeBias.SHORT_BIAS

        val missingTriggers = mutableListOf<String>()
        var readinessScore = 0
        if (!dataPoor) {
            if (mtf.trend4h == leanDir) readinessScore += 20 else missingTriggers.add("4H ${leanDir.label}")
            if (mtf.trend1h == leanDir) readinessScore += 20 else missingTriggers.add("1H ${leanDir.label}")
            if (mtf.trend15m == leanDir) readinessScore += 20 else missingTriggers.add("15m ${leanDir.label}")

            val dirProb = if (leanDir == TrendDirection.BULLISH) pUp else pDown
            val probRatio = (dirProb / settings.minDirectionalProbabilityPct.coerceAtLeast(1.0)).coerceIn(0.0, 1.0)
            val edgeRatio = (probEdge / settings.minProbabilityEdgePct.coerceAtLeast(1.0)).coerceIn(0.0, 1.0)
            readinessScore += ((probRatio * 0.5 + edgeRatio * 0.5) * 25.0).toInt()
            if (dirProb < settings.minDirectionalProbabilityPct || probEdge < settings.minProbabilityEdgePct) {
                missingTriggers.add("Prob edge ≥ ${"%.0f".format(settings.minProbabilityEdgePct)}%")
            }

            if (rrOk && atrPct <= settings.maxAcceptableVolatilityPct) {
                readinessScore += 15
            } else {
                if (!rrOk) missingTriggers.add("R:R ≥ ${"%.1f".format(settings.minRiskRewardRatio)}:1")
                if (atrPct > settings.maxAcceptableVolatilityPct) missingTriggers.add("ATR ≤ ${settings.maxAcceptableVolatilityPct}%")
            }
            // Boost readiness for active / approaching 4H FVG setups
            when (fvgSetup?.status) {
                FvgSetupStatus.ACTIVE_SETUP -> readinessScore = max(readinessScore, 84)
                FvgSetupStatus.APPROACHING_FVG -> readinessScore = max(readinessScore, 72)
                else -> {}
            }
        }
        val finalReadiness = if (finalBias != TradeBias.WAIT) 100 else readinessScore.coerceIn(5, 95)
        val triggerText = when {
            finalBias != TradeBias.WAIT && (fvgBullTrigger || fvgBearTrigger) ->
                "ACTIVE SIGNAL • 4H FVG ${finalBias.label} (LTF Rejection Confirmed)"
            finalBias != TradeBias.WAIT ->
                "ACTIVE SIGNAL • ${finalBias.label} (4H/1H/15m aligned)"
            fvgSetup?.status == FvgSetupStatus.ACTIVE_SETUP ->
                "4H FVG Active (${fvgSetup.retracementStage?.label}) — awaiting 15M rejection"
            fvgSetup?.status == FvgSetupStatus.APPROACHING_FVG ->
                "Approaching 4H ${fvgSetup.direction?.label ?: ""} FVG (${"%.1f".format(abs(fvgSetup.currentDistanceFromFvgPct ?: 0.0))}% away)"
            missingTriggers.isEmpty() ->
                "Near trigger — awaiting candle close confirmation"
            else ->
                "Needs: ${missingTriggers.take(2).joinToString(" + ")}"
        }

        return DecisionResult(
            bias = finalBias,
            supportingProbabilityPct = supportingProb,
            setupReadinessPct = finalReadiness,
            readinessLean = readinessLean,
            nextTriggerSummary = triggerText,
            reasonsFor = reasonsFor,
            reasonsAgainst = reasonsAgainst,
            requiredConfirmations = confirmations,
            invalidationConditions = invalidations
        )
    }

    private fun formatPrice(p: Double): String = when {
        p >= 1000.0 -> "${"%.2f".format(p)}"
        p >= 1.0 -> "${"%.4f".format(p)}"
        else -> "${"%.5f".format(p)}"
    }
}

object RiskAnalysisEngine {

    fun calculate(
        currentPrice: Double,
        anchor: TimeframeIndicatorSnapshot?,
        mtf: MtfAlignmentResult,
        probSuite: ProbabilitySuiteResult,
        settings: WorkstationSettings,
        fvgSetup: FvgDisplacementSetup? = null
    ): RiskScenario? {
        if (currentPrice <= 0.0 || anchor == null) return null
        val atr = anchor.currentAtr.coerceIn(currentPrice * 0.004, currentPrice * 0.045)
        val atrPct = (atr / currentPrice) * 100.0
        val forecast = probSuite.primary24h ?: probSuite.primary4h

        val useFvgAnchor = fvgSetup != null &&
            (fvgSetup.status == FvgSetupStatus.CONFIRMED_CONTINUATION || fvgSetup.status == FvgSetupStatus.ACTIVE_SETUP) &&
            fvgSetup.invalidationLevel != null &&
            fvgSetup.target1Price != null &&
            fvgSetup.target2Price != null &&
            (fvgSetup.estimatedRiskReward ?: 0.0) >= 1.2

        val directionContext = when {
            useFvgAnchor && fvgSetup?.direction == FvgDirection.BULLISH -> TradeBias.LONG_BIAS
            useFvgAnchor && fvgSetup?.direction == FvgDirection.BEARISH -> TradeBias.SHORT_BIAS
            mtf.overallDirection == TrendDirection.BULLISH -> TradeBias.LONG_BIAS
            mtf.overallDirection == TrendDirection.BEARISH -> TradeBias.SHORT_BIAS
            (forecast?.probUpPct ?: 50.0) >= (forecast?.probDownPct ?: 50.0) -> TradeBias.LONG_BIAS
            else -> TradeBias.SHORT_BIAS
        }

        val minRiskDist = maxOf(0.8 * atr, currentPrice * 0.008)
        val maxRiskDist = minOf(3.0 * atr, currentPrice * 0.06).coerceAtLeast(minRiskDist)

        val entryLow: Double
        val entryHigh: Double
        val stopRef: Double
        val invalidation: Double
        val t1: Double
        val t2: Double

        if (useFvgAnchor && fvgSetup != null) {
            entryLow = fvgSetup.fvgLowerBoundary ?: (currentPrice - 0.25 * atr)
            entryHigh = fvgSetup.fvgUpperBoundary ?: (currentPrice + 0.25 * atr)
            stopRef = if (directionContext == TradeBias.LONG_BIAS) currentPrice - 1.5 * atr else currentPrice + 1.5 * atr
            invalidation = fvgSetup.invalidationLevel!!
            t1 = fvgSetup.target1Price!!
            t2 = fvgSetup.target2Price!!
        } else if (directionContext == TradeBias.LONG_BIAS) {
            entryLow = currentPrice - 0.35 * atr
            entryHigh = currentPrice + 0.15 * atr
            stopRef = currentPrice - 1.5 * atr
            // Only anchor to the NEAREST support zone within sensible risk bounds (ignore distant multi-month zones)
            val nearbySupport = anchor.structure.supportZones
                .filter { z ->
                    val candidate = z.lowerPrice - 0.25 * atr
                    val dist = currentPrice - candidate
                    z.lowerPrice < currentPrice && dist in minRiskDist..maxRiskDist
                }
                .maxByOrNull { it.lowerPrice }
            val rawStop = if (nearbySupport != null) {
                minOf(stopRef, nearbySupport.lowerPrice - 0.25 * atr)
            } else {
                stopRef
            }
            val riskDist = (currentPrice - rawStop).coerceIn(minRiskDist, maxRiskDist)
            invalidation = currentPrice - riskDist
            t1 = currentPrice + 1.5 * riskDist
            t2 = currentPrice + 2.5 * riskDist
        } else {
            entryLow = currentPrice - 0.15 * atr
            entryHigh = currentPrice + 0.35 * atr
            stopRef = currentPrice + 1.5 * atr
            // Only anchor to the NEAREST resistance zone within sensible risk bounds (ignore distant multi-month zones)
            val nearbyResistance = anchor.structure.resistanceZones
                .filter { z ->
                    val candidate = z.upperPrice + 0.25 * atr
                    val dist = candidate - currentPrice
                    z.upperPrice > currentPrice && dist in minRiskDist..maxRiskDist
                }
                .minByOrNull { it.upperPrice }
            val rawStop = if (nearbyResistance != null) {
                maxOf(stopRef, nearbyResistance.upperPrice + 0.25 * atr)
            } else {
                stopRef
            }
            val riskDist = (rawStop - currentPrice).coerceIn(minRiskDist, maxRiskDist)
            invalidation = currentPrice + riskDist
            t1 = (currentPrice - 1.5 * riskDist).coerceAtLeast(currentPrice * 0.70)
            t2 = (currentPrice - 2.5 * riskDist).coerceAtLeast(currentPrice * 0.55)
        }

        val riskPct = (abs(currentPrice - invalidation) / currentPrice) * 100.0
        val rewardPct = (abs(t1 - currentPrice) / currentPrice) * 100.0
        val rr = if (riskPct > 1e-6) rewardPct / riskPct else 0.0
        val roundTripCostPct = 2.0 * (settings.tradingFeePct + settings.slippagePct)

        val winProb = when (directionContext) {
            TradeBias.LONG_BIAS -> (forecast?.probUpPct ?: 50.0) / 100.0
            else -> (forecast?.probDownPct ?: 50.0) / 100.0
        }
        val evPct = (winProb * rewardPct) - ((1.0 - winProb) * riskPct) - roundTripCostPct

        return RiskScenario(
            biasContext = directionContext,
            entryZoneLow = entryLow,
            entryZoneHigh = entryHigh,
            invalidationLevel = invalidation,
            atrStopReference = stopRef,
            target1Price = t1,
            target2Price = t2,
            riskRewardRatio = rr,
            roundTripCostPct = roundTripCostPct,
            expectedValuePct = evPct,
            atrPct = atrPct
        )
    }
}

enum class ScannerSortBy(val label: String) {
    SETUP_READINESS("Closest to Trade"),
    BULLISH_PROB("Highest Bullish %"),
    BEARISH_PROB("Highest Bearish %"),
    TREND_STRENGTH("Strongest Trend"),
    EXPECTED_MOVE("Largest Expected Move"),
    BEST_RR("Best Hypothetical R:R"),
    MODEL_CONFIDENCE("Highest Confidence")
}

object MarketScannerEngine {
    fun rank(bundles: List<CoinAnalysisBundle>, sortBy: ScannerSortBy): List<CoinAnalysisBundle> {
        return when (sortBy) {
            ScannerSortBy.SETUP_READINESS -> bundles.sortedWith(
                compareByDescending<CoinAnalysisBundle> { it.decision.bias != TradeBias.WAIT }
                    .thenByDescending { it.decision.setupReadinessPct }
                    .thenByDescending { it.mtf.alignmentScore }
            )
            ScannerSortBy.BULLISH_PROB -> bundles.sortedByDescending { it.probabilities.primary24h?.probUpPct ?: 0.0 }
            ScannerSortBy.BEARISH_PROB -> bundles.sortedByDescending { it.probabilities.primary24h?.probDownPct ?: 0.0 }
            ScannerSortBy.TREND_STRENGTH -> bundles.sortedByDescending { it.mtf.alignmentScore }
            ScannerSortBy.EXPECTED_MOVE -> bundles.sortedByDescending { abs(it.probabilities.primary24h?.expectedReturnPct ?: 0.0) }
            ScannerSortBy.BEST_RR -> bundles.sortedByDescending { it.riskScenario?.riskRewardRatio ?: 0.0 }
            ScannerSortBy.MODEL_CONFIDENCE -> bundles.sortedByDescending { it.probabilities.modelConfidenceScore }
        }
    }
}
