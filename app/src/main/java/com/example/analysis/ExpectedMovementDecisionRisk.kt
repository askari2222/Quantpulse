package com.example.analysis

import com.example.config.AssetClass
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
    val wickSetup: WickClusterAnalysis? = null,
    val crtSetup: CrtSweepAnalysis? = null,
    val assetClass: AssetClass = AssetClass.CRYPTO,
    val systemEvaluations: List<SystemSignalEvaluation> = emptyList(),
    val snap1d: TimeframeIndicatorSnapshot? = null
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
        wickSetup: WickClusterAnalysis? = null,
        crtSetup: CrtSweepAnalysis? = null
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

        val nearOverheadSupply = wickSetup?.nearestSupplyZone?.let { sz ->
            sz.zoneLow >= currentPrice && ((sz.zoneLow - currentPrice) / currentPrice) * 100.0 < 0.85
        } == true
        val nearBelowDemand = wickSetup?.nearestDemandZone?.let { dz ->
            dz.zoneHigh <= currentPrice && ((currentPrice - dz.zoneHigh) / currentPrice) * 100.0 < 0.85
        } == true

        val longCandidate = pUp >= settings.minDirectionalProbabilityPct &&
            pUp > pDown + settings.minProbabilityEdgePct &&
            (mtf.trend4h == TrendDirection.BULLISH || mtf.trend4h == null && mtf.trend1h == TrendDirection.BULLISH) &&
            (mtf.trend1h == TrendDirection.BULLISH || mtf.trend1h == null) &&
            !mtf.hasMajorConflict &&
            !nearOverheadSupply

        val shortCandidate = pDown >= settings.minDirectionalProbabilityPct &&
            pDown > pUp + settings.minProbabilityEdgePct &&
            (mtf.trend4h == TrendDirection.BEARISH || mtf.trend4h == null && mtf.trend1h == TrendDirection.BEARISH) &&
            (mtf.trend1h == TrendDirection.BEARISH || mtf.trend1h == null) &&
            !mtf.hasMajorConflict &&
            !nearBelowDemand

        val rrOk = (risk?.riskRewardRatio ?: 0.0) >= settings.minRiskRewardRatio

        // Primary TGN Wick Cluster Zones + Buy/Sell Signal triggers (Sweep & Reclaim / Rejection)
        val wickBuyTrigger = wickSetup?.status == WickSetupStatus.BUY_SIGNAL &&
            (wickSetup.estimatedRiskReward ?: 0.0) >= settings.minRiskRewardRatio &&
            pDown <= pUp + 18.0

        val wickSellTrigger = wickSetup?.status == WickSetupStatus.SELL_SIGNAL &&
            (wickSetup.estimatedRiskReward ?: 0.0) >= settings.minRiskRewardRatio &&
            pUp <= pDown + 18.0

        // Candle Range Theory (CRT) Sweep & Setup Highlighter confluence signals
        val crtBullActive = crtSetup?.isBullishActiveSweep == true
        val crtBearActive = crtSetup?.isBearishActiveSweep == true
        val crtBullConfirmed = crtSetup?.isBullishConfirmed == true &&
            (crtSetup.estimatedRiskReward ?: 0.0) >= settings.minRiskRewardRatio
        val crtBearConfirmed = crtSetup?.isBearishConfirmed == true &&
            (crtSetup.estimatedRiskReward ?: 0.0) >= settings.minRiskRewardRatio

        // High-conviction confluence: fewer trades, requiring CRT agreement when enabled
        val aPlusLong = (wickBuyTrigger && crtBullActive) ||
            (crtBullConfirmed && (mtf.trend1h == TrendDirection.BULLISH || longCandidate) && !nearOverheadSupply)
        val aPlusShort = (wickSellTrigger && crtBearActive) ||
            (crtBearConfirmed && (mtf.trend1h == TrendDirection.BEARISH || shortCandidate) && !nearBelowDemand)

        val blockedWickBuyByCrt = settings.requireCrtConfluence && wickBuyTrigger && !crtBullActive
        val blockedWickSellByCrt = settings.requireCrtConfluence && wickSellTrigger && !crtBearActive

        val finalBias = when {
            dataPoor || atrPct > settings.maxAcceptableVolatilityPct -> TradeBias.WAIT
            settings.requireCrtConfluence -> when {
                aPlusLong && !nearOverheadSupply -> TradeBias.LONG_BIAS
                aPlusShort && !nearBelowDemand -> TradeBias.SHORT_BIAS
                else -> TradeBias.WAIT
            }
            wickBuyTrigger -> TradeBias.LONG_BIAS
            wickSellTrigger -> TradeBias.SHORT_BIAS
            longCandidate && rrOk && (mtf.trend15m == TrendDirection.BULLISH || mtf.trend15m == null) -> TradeBias.LONG_BIAS
            shortCandidate && rrOk && (mtf.trend15m == TrendDirection.BEARISH || mtf.trend15m == null) -> TradeBias.SHORT_BIAS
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

        if (nearOverheadSupply && finalBias == TradeBias.WAIT) {
            reasonsAgainst.add("Guardrail: Price is pressing directly under a Supply Wick Cluster (< 0.85% overhead).")
        }
        if (nearBelowDemand && finalBias == TradeBias.WAIT) {
            reasonsAgainst.add("Guardrail: Price is sitting right above a Demand Wick Cluster (< 0.85% below) — avoid shorting the floor.")
        }

        if (blockedWickBuyByCrt) {
            reasonsAgainst.add("CRT Confluence Filter: Wick BUY held at WAIT — awaiting bullish CRT C2 sweep/reclaim inside range.")
        }
        if (blockedWickSellByCrt) {
            reasonsAgainst.add("CRT Confluence Filter: Wick SELL held at WAIT — awaiting bearish CRT C2 sweep/rejection inside range.")
        }

        if (finalBias == TradeBias.WAIT) {
            when {
                blockedWickBuyByCrt ->
                    confirmations.add(0, "Wick BUY ready — awaiting bullish CRT Sweep (C2 close back inside C1 range) for A+ confluence.")
                blockedWickSellByCrt ->
                    confirmations.add(0, "Wick SELL ready — awaiting bearish CRT Sweep (C2 close back inside C1 range) for A+ confluence.")
                crtSetup?.status == CrtSetupStatus.SWEEP_BULLISH ->
                    confirmations.add(0, "Bullish ${crtSetup.anchorTimeframeCode} CRT sweep spotted — await LTF FVG/MSS or Demand Wick reclaim.")
                crtSetup?.status == CrtSetupStatus.SWEEP_BEARISH ->
                    confirmations.add(0, "Bearish ${crtSetup.anchorTimeframeCode} CRT sweep spotted — await LTF FVG/MSS or Supply Wick reject.")
                wickSetup?.status == WickSetupStatus.SWEEPING_ZONE -> {
                    val dirWord = if (wickSetup.activeZone?.type == WickZoneType.DEMAND) "bullish reclaim" else "bearish rejection"
                    confirmations.add(0, "Liquidity sweep in progress — wait for $dirWord candle close inside/past cluster.")
                }
                wickSetup?.status == WickSetupStatus.IN_ZONE -> {
                    confirmations.add(0, "Testing ${wickSetup.activeZone?.type?.label?.lowercase() ?: "wick cluster"} — await 15M/1H sweep & reclaim.")
                }
                else -> {
                    val filterLabel = if (settings.requireCrtConfluence) "Wick Cluster + CRT Sweep confluence" else "Wick Cluster sweep + reclaim"
                    confirmations.add("Wait for $filterLabel trigger (fewer, higher-quality setups).")
                }
            }
            if (!rrOk) {
                confirmations.add("Wait for pullback into cluster to improve hypothetical R:R above ${settings.minRiskRewardRatio}:1.")
            }
        } else if (finalBias == TradeBias.LONG_BIAS) {
            val triggerSource = when {
                wickBuyTrigger && crtBullActive -> "A+ CONFLUENCE (Wick Cluster BUY + ${crtSetup?.anchorTimeframeCode ?: "HTF"} CRT Sweep)"
                crtBullConfirmed -> "${crtSetup?.anchorTimeframeCode ?: "HTF"} CRT Sweep BUY (FVG/MSS + MTF)"
                wickBuyTrigger -> "Wick Cluster BUY (Sweep & Reclaim)"
                else -> "4H/1H/15m Bullish Alignment"
            }
            confirmations.add("$triggerSource confirmed with R:R ${"%.2f".format(risk?.riskRewardRatio ?: 0.0)}:1.")
            risk?.let {
                invalidations.add("Close below sweep/cluster invalidation ${formatPrice(it.invalidationLevel)}.")
            }
            invalidations.add("Close below C2 CRT sweep extreme or bearish 15M/1H CHoCH.")
        } else {
            val triggerSource = when {
                wickSellTrigger && crtBearActive -> "A+ CONFLUENCE (Wick Cluster SELL + ${crtSetup?.anchorTimeframeCode ?: "HTF"} CRT Sweep)"
                crtBearConfirmed -> "${crtSetup?.anchorTimeframeCode ?: "HTF"} CRT Sweep SELL (FVG/MSS + MTF)"
                wickSellTrigger -> "Wick Cluster SELL (Sweep & Reject)"
                else -> "4H/1H/15m Bearish Alignment"
            }
            confirmations.add("$triggerSource confirmed with R:R ${"%.2f".format(risk?.riskRewardRatio ?: 0.0)}:1.")
            risk?.let {
                invalidations.add("Close above sweep/cluster invalidation ${formatPrice(it.invalidationLevel)}.")
            }
            invalidations.add("Close above C2 CRT sweep extreme or bullish 15M/1H CHoCH.")
        }

        if (crtSetup != null && crtSetup.status != CrtSetupStatus.NO_SETUP) {
            when (crtSetup.status) {
                CrtSetupStatus.CONFIRMED_BULLISH ->
                    reasonsFor.add("CRT ${crtSetup.anchorTimeframeCode} Bullish Sweep confirmed (${listOfNotNull("FVG".takeIf { crtSetup.hasFvgConfirmation }, "MSS".takeIf { crtSetup.hasMssConfirmation }).joinToString(" + ")}).")
                CrtSetupStatus.CONFIRMED_BEARISH ->
                    reasonsFor.add("CRT ${crtSetup.anchorTimeframeCode} Bearish Sweep confirmed (${listOfNotNull("FVG".takeIf { crtSetup.hasFvgConfirmation }, "MSS".takeIf { crtSetup.hasMssConfirmation }).joinToString(" + ")}).")
                CrtSetupStatus.SWEEP_BULLISH ->
                    reasonsFor.add("CRT ${crtSetup.anchorTimeframeCode} C2 swept C1 Low & closed inside range (awaiting LTF trigger).")
                CrtSetupStatus.SWEEP_BEARISH ->
                    reasonsFor.add("CRT ${crtSetup.anchorTimeframeCode} C2 swept C1 High & closed inside range (awaiting LTF trigger).")
                CrtSetupStatus.INVALIDATED ->
                    reasonsAgainst.add("Recent ${crtSetup.anchorTimeframeCode} candle broke outside C1 range (CRT invalidated).")
                CrtSetupStatus.NO_SETUP -> {}
            }
        }

        if (wickSetup != null && wickSetup.status != WickSetupStatus.NO_SETUP) {
            val zType = wickSetup.activeZone?.type?.label ?: "Wick Cluster"
            val wCount = wickSetup.activeZone?.wickCount ?: 0
            when (wickSetup.status) {
                WickSetupStatus.BUY_SIGNAL ->
                    reasonsFor.add("Wick Cluster BUY: $wCount-wick Demand sweep & reclaim (${wickSetup.confirmation15m}).")
                WickSetupStatus.SELL_SIGNAL ->
                    reasonsFor.add("Wick Cluster SELL: $wCount-wick Supply sweep & rejection (${wickSetup.confirmation15m}).")
                WickSetupStatus.SWEEPING_ZONE ->
                    reasonsFor.add("Sweeping $zType ($wCount wicks) — watching for reclaim close.")
                WickSetupStatus.IN_ZONE ->
                    reasonsFor.add("Testing $zType ($wCount wicks, strength ${wickSetup.activeZone?.clusterStrength ?: 0}/100).")
                WickSetupStatus.APPROACHING_ZONE ->
                    reasonsFor.add("Approaching $zType (${"%.2f".format(abs(wickSetup.distanceToActiveZonePct ?: 0.0))}% away).")
                WickSetupStatus.NO_SETUP -> {}
            }
        }

        val supportingProb = when (finalBias) {
            TradeBias.LONG_BIAS -> pUp
            TradeBias.SHORT_BIAS -> pDown
            TradeBias.WAIT -> max(pUp, pDown)
        }

        val leanDir = when {
            wickSetup?.activeZone?.type == WickZoneType.DEMAND && wickSetup.status != WickSetupStatus.NO_SETUP ->
                TrendDirection.BULLISH
            wickSetup?.activeZone?.type == WickZoneType.SUPPLY && wickSetup.status != WickSetupStatus.NO_SETUP ->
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
            if (mtf.trend4h == leanDir) readinessScore += 18 else missingTriggers.add("4H ${leanDir.label}")
            if (mtf.trend1h == leanDir) readinessScore += 18 else missingTriggers.add("1H ${leanDir.label}")
            if (mtf.trend15m == leanDir) readinessScore += 14 else missingTriggers.add("15m ${leanDir.label}")

            val dirProb = if (leanDir == TrendDirection.BULLISH) pUp else pDown
            val probRatio = (dirProb / settings.minDirectionalProbabilityPct.coerceAtLeast(1.0)).coerceIn(0.0, 1.0)
            val edgeRatio = (probEdge / settings.minProbabilityEdgePct.coerceAtLeast(1.0)).coerceIn(0.0, 1.0)
            readinessScore += ((probRatio * 0.5 + edgeRatio * 0.5) * 20.0).toInt()
            if (dirProb < settings.minDirectionalProbabilityPct || probEdge < settings.minProbabilityEdgePct) {
                missingTriggers.add("Wick Sweep Reclaim or Prob ≥ ${"%.0f".format(settings.minDirectionalProbabilityPct)}%")
            }

            if (rrOk && atrPct <= settings.maxAcceptableVolatilityPct) {
                readinessScore += 15
            } else {
                if (!rrOk) missingTriggers.add("R:R ≥ ${"%.1f".format(settings.minRiskRewardRatio)}:1")
                if (atrPct > settings.maxAcceptableVolatilityPct) missingTriggers.add("ATR ≤ ${settings.maxAcceptableVolatilityPct}%")
            }
            when (wickSetup?.status) {
                WickSetupStatus.SWEEPING_ZONE -> readinessScore = max(readinessScore, 86)
                WickSetupStatus.IN_ZONE -> readinessScore = max(readinessScore, 78)
                WickSetupStatus.APPROACHING_ZONE -> readinessScore = max(readinessScore, 68)
                else -> {}
            }
            if (crtBullActive || crtBearActive) {
                readinessScore = max(readinessScore, if (crtBullConfirmed || crtBearConfirmed) 90 else 82)
            }
            if (blockedWickBuyByCrt || blockedWickSellByCrt) {
                readinessScore = max(readinessScore, 88)
            }
        }
        val finalReadiness = if (finalBias != TradeBias.WAIT) 100 else readinessScore.coerceIn(5, 95)
        val triggerText = when {
            finalBias == TradeBias.LONG_BIAS && wickBuyTrigger && crtBullActive ->
                "A+ CONFLUENCE BUY • Wick Cluster + ${crtSetup?.anchorTimeframeCode ?: "HTF"} CRT Sweep"
            finalBias == TradeBias.SHORT_BIAS && wickSellTrigger && crtBearActive ->
                "A+ CONFLUENCE SELL • Wick Cluster + ${crtSetup?.anchorTimeframeCode ?: "HTF"} CRT Sweep"
            finalBias == TradeBias.LONG_BIAS && crtBullConfirmed ->
                "CRT SWEEP BUY • ${crtSetup?.anchorTimeframeCode ?: "HTF"} Sweep + FVG/MSS"
            finalBias == TradeBias.SHORT_BIAS && crtBearConfirmed ->
                "CRT SWEEP SELL • ${crtSetup?.anchorTimeframeCode ?: "HTF"} Sweep + FVG/MSS"
            finalBias != TradeBias.WAIT && wickBuyTrigger ->
                "BUY SIGNAL • Demand Wick Cluster Sweep & Reclaim"
            finalBias != TradeBias.WAIT && wickSellTrigger ->
                "SELL SIGNAL • Supply Wick Cluster Sweep & Reject"
            finalBias != TradeBias.WAIT ->
                "ACTIVE SIGNAL • ${finalBias.label} (MTF + Cluster Clear)"
            blockedWickBuyByCrt ->
                "Wick BUY filtered — awaiting bullish CRT Sweep confluence"
            blockedWickSellByCrt ->
                "Wick SELL filtered — awaiting bearish CRT Sweep confluence"
            crtSetup?.status == CrtSetupStatus.SWEEP_BULLISH ->
                "${crtSetup.anchorTimeframeCode} Bullish CRT Sweep — awaiting LTF FVG/MSS"
            crtSetup?.status == CrtSetupStatus.SWEEP_BEARISH ->
                "${crtSetup.anchorTimeframeCode} Bearish CRT Sweep — awaiting LTF FVG/MSS"
            wickSetup?.status == WickSetupStatus.SWEEPING_ZONE -> {
                val side = if (wickSetup.activeZone?.type == WickZoneType.DEMAND) "Demand" else "Supply"
                "Sweeping $side Wick Cluster — awaiting reclaim close"
            }
            wickSetup?.status == WickSetupStatus.IN_ZONE -> {
                val side = if (wickSetup.activeZone?.type == WickZoneType.DEMAND) "Demand" else "Supply"
                "Testing $side Wick Cluster (${wickSetup.activeZone?.wickCount ?: 0} wicks)"
            }
            wickSetup?.status == WickSetupStatus.APPROACHING_ZONE -> {
                val side = if (wickSetup.activeZone?.type == WickZoneType.DEMAND) "Demand" else "Supply"
                "Near $side Wick Cluster (${"%.1f".format(abs(wickSetup.distanceToActiveZonePct ?: 0.0))}% away)"
            }
            missingTriggers.isEmpty() ->
                "Scanning clusters & CRT — awaiting sweep confluence"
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
        wickSetup: WickClusterAnalysis? = null,
        crtSetup: CrtSweepAnalysis? = null
    ): RiskScenario? {
        if (currentPrice <= 0.0 || anchor == null) return null
        val atr = anchor.currentAtr.coerceIn(currentPrice * 0.004, currentPrice * 0.045)
        val atrPct = (atr / currentPrice) * 100.0
        val forecast = probSuite.primary24h ?: probSuite.primary4h

        val useWickAnchor = wickSetup != null &&
            wickSetup.status in setOf(
                WickSetupStatus.BUY_SIGNAL,
                WickSetupStatus.SELL_SIGNAL,
                WickSetupStatus.SWEEPING_ZONE,
                WickSetupStatus.IN_ZONE
            ) &&
            wickSetup.invalidationLevel != null &&
            wickSetup.target1Price != null &&
            wickSetup.target2Price != null &&
            (wickSetup.estimatedRiskReward ?: 0.0) >= 1.2

        val useCrtAnchor = !useWickAnchor &&
            crtSetup != null &&
            (crtSetup.isBullishConfirmed || crtSetup.isBearishConfirmed) &&
            crtSetup.invalidationLevel != null &&
            crtSetup.target1Equilibrium != null &&
            crtSetup.target2OppositeExtreme != null &&
            (crtSetup.estimatedRiskReward ?: 0.0) >= 1.2

        val directionContext = when {
            useWickAnchor && wickSetup?.activeZone?.type == WickZoneType.DEMAND -> TradeBias.LONG_BIAS
            useWickAnchor && wickSetup?.activeZone?.type == WickZoneType.SUPPLY -> TradeBias.SHORT_BIAS
            useCrtAnchor && crtSetup?.direction == CrtDirection.BULLISH -> TradeBias.LONG_BIAS
            useCrtAnchor && crtSetup?.direction == CrtDirection.BEARISH -> TradeBias.SHORT_BIAS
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

        if (useWickAnchor && wickSetup != null) {
            entryLow = wickSetup.activeZone?.zoneLow ?: (currentPrice - 0.25 * atr)
            entryHigh = wickSetup.activeZone?.zoneHigh ?: (currentPrice + 0.25 * atr)
            stopRef = if (directionContext == TradeBias.LONG_BIAS) currentPrice - 1.5 * atr else currentPrice + 1.5 * atr
            // When CRT sweep aligns with Wick Cluster, guard stop beyond the wider sweep tip (capped <= 6%)
            val alignedCrtSl = crtSetup?.invalidationLevel?.takeIf {
                (directionContext == TradeBias.LONG_BIAS && crtSetup.isBullishActiveSweep && it < currentPrice) ||
                    (directionContext == TradeBias.SHORT_BIAS && crtSetup.isBearishActiveSweep && it > currentPrice)
            }
            val rawInv = if (alignedCrtSl != null) {
                if (directionContext == TradeBias.LONG_BIAS) min(wickSetup.invalidationLevel!!, alignedCrtSl)
                else max(wickSetup.invalidationLevel!!, alignedCrtSl)
            } else {
                wickSetup.invalidationLevel!!
            }
            val riskDist = abs(currentPrice - rawInv).coerceIn(minRiskDist, maxRiskDist)
            invalidation = if (directionContext == TradeBias.LONG_BIAS) currentPrice - riskDist else currentPrice + riskDist
            t1 = wickSetup.target1Price!!
            t2 = wickSetup.target2Price!!
        } else if (useCrtAnchor && crtSetup != null) {
            entryLow = currentPrice - 0.25 * atr
            entryHigh = currentPrice + 0.25 * atr
            stopRef = if (directionContext == TradeBias.LONG_BIAS) currentPrice - 1.5 * atr else currentPrice + 1.5 * atr
            val riskDist = abs(currentPrice - crtSetup.invalidationLevel!!).coerceIn(minRiskDist, maxRiskDist)
            invalidation = if (directionContext == TradeBias.LONG_BIAS) currentPrice - riskDist else currentPrice + riskDist
            t1 = crtSetup.target1Equilibrium!!
            t2 = crtSetup.target2OppositeExtreme!!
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
