package com.example.analysis

import com.example.config.ProbabilityModelType
import com.example.config.Timeframe
import com.example.config.WorkstationSettings
import com.example.indicators.TimeframeIndicatorSnapshot
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

data class ComparableSetup(
    val timestampMs: Long,
    val dateLabel: String,
    val similarityScorePct: Double,
    val realizedReturnPct: Double,
    val outcomeLabel: String // UP, DOWN, SIDEWAYS
)

data class HorizonForecast(
    val horizonHours: Int,
    val anchorTimeframe: Timeframe,
    val probUpPct: Double,
    val probDownPct: Double,
    val probSidewaysPct: Double,
    val expectedReturnPct: Double,
    val medianReturnPct: Double,
    val p10ReturnPct: Double,
    val p25ReturnPct: Double,
    val p75ReturnPct: Double,
    val p90ReturnPct: Double,
    val observedUpRatePct: Double,
    val observedDownRatePct: Double,
    val observedSidewaysRatePct: Double,
    val confidenceIntervalHalfWidthPct: Double,
    val comparableSamplesCount: Int,
    val comparableSetups: List<ComparableSetup>,
    val outOfSampleAccuracyPct: Double?,
    val calibrationBrierScore: Double?,
    val modelUsed: ProbabilityModelType,
    val modelVersion: String,
    val insufficientData: Boolean,
    val warningMessage: String?
)

data class ProbabilitySuiteResult(
    val horizons: List<HorizonForecast>,
    val primary24h: HorizonForecast?,
    val primary4h: HorizonForecast?,
    val modelConfidenceScore: Double, // 0..100
    val dataIntegrityNotes: List<String>
)

/**
 * Strictly causal quantitative probability engine:
 * - Rule-based baseline
 * - Statistical historical comparable setups (k-NN on closed historical bars prior to t)
 * - Chronological Walk-Forward ML models (Logistic Regression, Random Forest, Gradient Boosting)
 * - Temperature / Platt calibration on validation fold
 */
object ProbabilityEngine {

    private const val MODEL_VERSION = "QP-Quant-v1.3"
    private val horizonHoursList = listOf(4, 8, 12, 24)

    fun evaluate(
        snap4h: TimeframeIndicatorSnapshot?,
        snap1h: TimeframeIndicatorSnapshot?,
        snap15m: TimeframeIndicatorSnapshot?,
        mtf: MtfAlignmentResult,
        settings: WorkstationSettings,
        archiveComparison: LiveArchiveComparison? = null
    ): ProbabilitySuiteResult {
        // Choose anchor with deepest reliable history (prefer 1H when >=1000 bars, else 4H when bundled deep history exists)
        val anchor = when {
            snap1h != null && snap1h.closedCandles.size >= 1000 -> snap1h
            snap4h != null && snap4h.closedCandles.size >= 40 -> snap4h
            snap1h != null && snap1h.closedCandles.size >= 60 -> snap1h
            snap15m != null && snap15m.closedCandles.size >= 120 -> snap15m
            else -> snap1h ?: snap4h ?: snap15m
        }

        if (anchor == null) {
            return ProbabilitySuiteResult(
                horizons = emptyList(),
                primary24h = null,
                primary4h = null,
                modelConfidenceScore = 0.0,
                dataIntegrityNotes = listOf("INSUFFICIENT DATA: No closed candle series loaded.")
            )
        }

        val notes = mutableListOf<String>()
        if (archiveComparison != null) {
            notes.add("Full-history analog engine active (${archiveComparison.archiveBarsCount} 4H bars compared).")
        } else if (anchor.closedCandles.size < 120) {
            notes.add("Limited history on ${anchor.timeframe.code} (${anchor.closedCandles.size} closed bars).")
        }

        val features = buildCausalFeatureMatrix(anchor)
        val forecasts = horizonHoursList.map { hours ->
            computeHorizonForecast(
                anchor = anchor,
                features = features,
                horizonHours = hours,
                mtf = mtf,
                settings = settings,
                archiveComparison = archiveComparison
            )
        }

        val p4 = forecasts.firstOrNull { it.horizonHours == 4 }
        val p24 = forecasts.firstOrNull { it.horizonHours == 24 }

        val validForecasts = forecasts.filter { !it.insufficientData }
        val confidence = if (validForecasts.isEmpty()) {
            15.0
        } else {
            val avgSamples = validForecasts.map { it.comparableSamplesCount }.average()
            val sampleFactor = (avgSamples / 40.0).coerceIn(0.2, 1.0) * 45.0
            val avgCi = validForecasts.map { it.confidenceIntervalHalfWidthPct }.average()
            val ciFactor = ((25.0 - avgCi) / 25.0).coerceIn(0.1, 1.0) * 30.0
            val brier = validForecasts.mapNotNull { it.calibrationBrierScore }.average().takeIf { it.isFinite() } ?: 0.65
            val calFactor = ((0.75 - brier) / 0.55).coerceIn(0.1, 1.0) * 25.0
            (sampleFactor + ciFactor + calFactor).coerceIn(5.0, 96.0)
        }

        return ProbabilitySuiteResult(
            horizons = forecasts,
            primary24h = p24,
            primary4h = p4,
            modelConfidenceScore = confidence,
            dataIntegrityNotes = notes
        )
    }

    private fun buildCausalFeatureMatrix(snap: TimeframeIndicatorSnapshot): List<DoubleArray> {
        val n = snap.closedCandles.size
        val candles = snap.closedCandles
        return List(n) { t ->
            val close = candles[t].close.coerceAtLeast(1e-9)
            val atr = snap.atr14[t].coerceAtLeast(close * 0.001)
            val emaSlope = (snap.ema20[t] - snap.ema50[t]) / close * 100.0
            val ema200Dist = (close - snap.ema200[t]) / close * 100.0
            val rsiNorm = (snap.rsi14[t] - 50.0) / 25.0
            val macdNorm = (snap.macd.histogram[t] / atr).coerceIn(-3.0, 3.0)
            val stDir = snap.supertrend.directions[t].toDouble()
            val adxBias = ((snap.adx.plusDi[t] - snap.adx.minusDi[t]) / 50.0) * (snap.adx.adx[t] / 40.0).coerceIn(0.2, 1.5)
            val rvolNorm = (snap.volume.relativeVolume[t] - 1.0).coerceIn(-1.0, 2.5)
            val volRegime = (atr / close * 100.0).coerceIn(0.1, 10.0) / 3.0
            val structureBias = snap.structure.causalBiasByBar.getOrElse(t) { 0 }.toDouble()

            doubleArrayOf(
                emaSlope.coerceIn(-4.0, 4.0),
                ema200Dist.coerceIn(-8.0, 8.0) / 2.0,
                rsiNorm.coerceIn(-2.0, 2.0),
                macdNorm,
                stDir,
                adxBias.coerceIn(-2.0, 2.0),
                rvolNorm,
                volRegime,
                structureBias
            )
        }
    }

    private fun computeHorizonForecast(
        anchor: TimeframeIndicatorSnapshot,
        features: List<DoubleArray>,
        horizonHours: Int,
        mtf: MtfAlignmentResult,
        settings: WorkstationSettings,
        archiveComparison: LiveArchiveComparison?
    ): HorizonForecast {
        val barsAhead = max(1, ((horizonHours * 3_600_000L) / anchor.timeframe.intervalMs).toInt())
        val candles = anchor.closedCandles
        val n = candles.size
        val warmup = 25.coerceAtMost(n / 4)
        val currentIdx = n - 1
        val maxCompletedSampleIdx = currentIdx - barsAhead

        // Sideways deadband scaled by current ATR% and sqrt(barsAhead)
        val atrPct = anchor.currentAtrPct.coerceIn(0.2, 6.0)
        val sidewaysThresholdPct = max(0.25, 0.35 * atrPct * sqrt(barsAhead.toDouble())).coerceAtMost(2.5)

        // Build strictly completed historical labeled observations [warmup .. maxCompletedSampleIdx]
        val samples = mutableListOf<LabeledSample>()
        if (maxCompletedSampleIdx > warmup) {
            for (i in warmup..maxCompletedSampleIdx) {
                val entryPrice = candles[i].close
                val futurePrice = candles[i + barsAhead].close
                if (entryPrice <= 0.0 || futurePrice <= 0.0) continue
                val retPct = ((futurePrice - entryPrice) / entryPrice) * 100.0
                val label = when {
                    retPct > sidewaysThresholdPct -> 0 // UP
                    retPct < -sidewaysThresholdPct -> 1 // DOWN
                    else -> 2 // SIDEWAYS
                }
                samples.add(LabeledSample(i, candles[i].timestampMs, features[i], retPct, label))
            }
        }

        // 1. Rule-Based Baseline
        val ruleProbs = computeRuleBaselineProbs(anchor, mtf)

        // Check minimum sample sufficiency
        val insufficient = samples.size < settings.minComparableSamples
        if (samples.size < 8) {
            val normalized = normalize3(ruleProbs[0], ruleProbs[1], ruleProbs[2])
            return HorizonForecast(
                horizonHours = horizonHours,
                anchorTimeframe = anchor.timeframe,
                probUpPct = normalized[0] * 100.0,
                probDownPct = normalized[1] * 100.0,
                probSidewaysPct = normalized[2] * 100.0,
                expectedReturnPct = 0.0,
                medianReturnPct = 0.0,
                p10ReturnPct = -atrPct * sqrt(barsAhead.toDouble()),
                p25ReturnPct = -0.5 * atrPct * sqrt(barsAhead.toDouble()),
                p75ReturnPct = 0.5 * atrPct * sqrt(barsAhead.toDouble()),
                p90ReturnPct = atrPct * sqrt(barsAhead.toDouble()),
                observedUpRatePct = 0.0,
                observedDownRatePct = 0.0,
                observedSidewaysRatePct = 0.0,
                confidenceIntervalHalfWidthPct = 40.0,
                comparableSamplesCount = samples.size,
                comparableSetups = emptyList(),
                outOfSampleAccuracyPct = null,
                calibrationBrierScore = null,
                modelUsed = settings.probabilityModelType,
                modelVersion = MODEL_VERSION,
                insufficientData = true,
                warningMessage = "INSUFFICIENT DATA: Need at least ${settings.minComparableSamples} completed historical bars for ${horizonHours}h horizon (found ${samples.size})."
            )
        }

        // 2. Statistical Historical Comparable Setups (k-NN with feature standardization)
        // Use up to the most recent 2,500 completed bars so k-NN & ML stay responsive on multi-year 4H histories
        val boundedSamples = if (samples.size > 2500) samples.takeLast(2500) else samples
        val currentVec = features[currentIdx]
        val knnResult = runStatisticalKnn(boundedSamples, currentVec)

        // 3. Chronological Walk-Forward ML Model (60% train / 20% val calibration / 20% OOS test)
        val mlResult = runChronologicalMl(
            samples = boundedSamples,
            currentVec = currentVec,
            modelType = settings.probabilityModelType
        )

        // Combine according to selected model type
        val rawProbs = when (settings.probabilityModelType) {
            ProbabilityModelType.RULE_BASELINE -> ruleProbs
            ProbabilityModelType.STATISTICAL_KNN -> knnResult.probs
            ProbabilityModelType.LOGISTIC_REGRESSION,
            ProbabilityModelType.RANDOM_FOREST,
            ProbabilityModelType.GRADIENT_BOOSTING -> {
                if (mlResult.probs != null) mlResult.probs else knnResult.probs
            }
            ProbabilityModelType.ENSEMBLE_QUANT -> {
                val mlP = mlResult.probs
                if (mlP != null) {
                    doubleArrayOf(
                        0.25 * ruleProbs[0] + 0.40 * knnResult.probs[0] + 0.35 * mlP[0],
                        0.25 * ruleProbs[1] + 0.40 * knnResult.probs[1] + 0.35 * mlP[1],
                        0.25 * ruleProbs[2] + 0.40 * knnResult.probs[2] + 0.35 * mlP[2]
                    )
                } else {
                    doubleArrayOf(
                        0.35 * ruleProbs[0] + 0.65 * knnResult.probs[0],
                        0.35 * ruleProbs[1] + 0.65 * knnResult.probs[1],
                        0.35 * ruleProbs[2] + 0.65 * knnResult.probs[2]
                    )
                }
            }
        }

        // Blend in full multi-year 4H archive analog results when available (for 24H & 4H)
        val useArchive24 = archiveComparison != null && horizonHours == 24
        val useArchive4 = archiveComparison != null && horizonHours == 4
        val blendedRawProbs = when {
            useArchive24 -> doubleArrayOf(
                0.55 * rawProbs[0] + 0.45 * (archiveComparison!!.probUp24hPct / 100.0),
                0.55 * rawProbs[1] + 0.45 * (archiveComparison.probDown24hPct / 100.0),
                0.55 * rawProbs[2] + 0.45 * (archiveComparison.probSideways24hPct / 100.0)
            )
            useArchive4 -> doubleArrayOf(
                0.55 * rawProbs[0] + 0.45 * (archiveComparison!!.probUp4hPct / 100.0),
                0.55 * rawProbs[1] + 0.45 * (archiveComparison.probDown4hPct / 100.0),
                0.55 * rawProbs[2] + 0.45 * (archiveComparison.probSideways4hPct / 100.0)
            )
            else -> rawProbs
        }

        val probs = normalize3(blendedRawProbs[0], blendedRawProbs[1], blendedRawProbs[2])
        val maxDirProb = max(probs[0], probs[1])
        val nEff = max(
            knnResult.comparableCount,
            if (useArchive24 || useArchive4) archiveComparison?.matchedSampleCount ?: 0 else 0
        ).coerceAtLeast(1)
        // 95% Wilson-approximated half-width in percentage points
        val ciHalfWidth = (1.96 * sqrt((maxDirProb * (1.0 - maxDirProb)) / nEff.toDouble()) * 100.0)
            .coerceIn(3.0, 45.0)

        val finalSetups = if (useArchive24 && archiveComparison != null && archiveComparison.topHistoricalMatches.isNotEmpty()) {
            archiveComparison.topHistoricalMatches.map { m ->
                ComparableSetup(
                    timestampMs = m.timestampMs,
                    dateLabel = m.dateLabel,
                    similarityScorePct = m.similarityPct,
                    realizedReturnPct = m.return24hPct,
                    outcomeLabel = m.outcomeLabel
                )
            }
        } else {
            knnResult.topSetups
        }

        val warning = buildList {
            if (insufficient) {
                add("INSUFFICIENT DATA: Only ${samples.size} historical observations (min ${settings.minComparableSamples}).")
            } else if (nEff < settings.minComparableSamples) {
                add("Small comparable sample size (n=$nEff).")
            }
            if (mlResult.brierScore != null && mlResult.brierScore > 0.72) {
                add("Out-of-sample calibration Brier=${"%.2f".format(mlResult.brierScore)} indicates elevated uncertainty.")
            }
        }.joinToString(" ").ifBlank { null }

        return HorizonForecast(
            horizonHours = horizonHours,
            anchorTimeframe = anchor.timeframe,
            probUpPct = probs[0] * 100.0,
            probDownPct = probs[1] * 100.0,
            probSidewaysPct = probs[2] * 100.0,
            expectedReturnPct = if (useArchive24) (0.5 * knnResult.meanReturnPct + 0.5 * archiveComparison!!.meanReturn24hPct) else knnResult.meanReturnPct,
            medianReturnPct = if (useArchive24) (0.5 * knnResult.medianReturnPct + 0.5 * archiveComparison!!.medianReturn24hPct) else knnResult.medianReturnPct,
            p10ReturnPct = knnResult.p10,
            p25ReturnPct = if (useArchive24) min(knnResult.p25, archiveComparison!!.p25Return24hPct) else knnResult.p25,
            p75ReturnPct = if (useArchive24) max(knnResult.p75, archiveComparison!!.p75Return24hPct) else knnResult.p75,
            p90ReturnPct = knnResult.p90,
            observedUpRatePct = if (useArchive24) archiveComparison!!.probUp24hPct else knnResult.observedUpRate * 100.0,
            observedDownRatePct = if (useArchive24) archiveComparison!!.probDown24hPct else knnResult.observedDownRate * 100.0,
            observedSidewaysRatePct = if (useArchive24) archiveComparison!!.probSideways24hPct else knnResult.observedSidewaysRate * 100.0,
            confidenceIntervalHalfWidthPct = ciHalfWidth,
            comparableSamplesCount = nEff,
            comparableSetups = finalSetups,
            outOfSampleAccuracyPct = mlResult.oosAccuracyPct,
            calibrationBrierScore = mlResult.brierScore,
            modelUsed = settings.probabilityModelType,
            modelVersion = MODEL_VERSION,
            insufficientData = insufficient,
            warningMessage = warning
        )
    }

    private fun computeRuleBaselineProbs(
        snap: TimeframeIndicatorSnapshot,
        mtf: MtfAlignmentResult
    ): DoubleArray {
        var score = 0.0
        // Multi-timeframe alignment weight
        score += when (mtf.overallDirection.name) {
            "BULLISH" -> 0.9 * (mtf.alignmentScore / 100.0)
            "BEARISH" -> -0.9 * (mtf.alignmentScore / 100.0)
            else -> 0.0
        }
        // EMA & Supertrend
        score += if (snap.currentEma20 > snap.currentEma50) 0.45 else -0.45
        score += if (snap.currentSupertrendDir > 0) 0.55 else -0.55
        // Momentum: RSI & MACD
        val rsi = snap.currentRsi
        score += when {
            rsi in 52.0..68.0 -> 0.35
            rsi > 74.0 -> -0.20 // overbought mean-reversion caution
            rsi in 32.0..48.0 -> -0.35
            rsi < 26.0 -> 0.20 // oversold bounce caution
            else -> 0.0
        }
        score += if (snap.currentMacdHist > 0) 0.35 else -0.35
        // ADX strength & RVOL confirmation
        val trendAmp = if (snap.currentAdx >= 22.0) 1.15 else 0.75
        val volAmp = if (snap.currentRvol >= 1.2) 1.10 else 0.92
        val directionalLogit = (score * trendAmp * volAmp).coerceIn(-3.0, 3.0)

        // Sideways higher when ADX < 18 or Bollinger squeeze
        val sidewaysBase = if (snap.currentAdx < 18.0) 0.32 else 0.16
        val remaining = 1.0 - sidewaysBase
        val pUpRaw = 1.0 / (1.0 + exp(-directionalLogit))
        val pDownRaw = 1.0 - pUpRaw
        return normalize3(pUpRaw * remaining, pDownRaw * remaining, sidewaysBase)
    }

    private data class LabeledSample(
        val index: Int,
        val timestampMs: Long,
        val features: DoubleArray,
        val returnPct: Double,
        val label: Int // 0=UP, 1=DOWN, 2=SIDEWAYS
    )

    private data class KnnStats(
        val probs: DoubleArray,
        val observedUpRate: Double,
        val observedDownRate: Double,
        val observedSidewaysRate: Double,
        val meanReturnPct: Double,
        val medianReturnPct: Double,
        val p10: Double,
        val p25: Double,
        val p75: Double,
        val p90: Double,
        val comparableCount: Int,
        val topSetups: List<ComparableSetup>
    )

    private fun runStatisticalKnn(
        samples: List<LabeledSample>,
        currentVec: DoubleArray
    ): KnnStats {
        val dim = currentVec.size
        val means = DoubleArray(dim)
        val stds = DoubleArray(dim) { 1.0 }

        for (d in 0 until dim) {
            means[d] = samples.map { it.features[d] }.average()
            val variance = samples.map { (it.features[d] - means[d]).pow(2) }.average()
            stds[d] = sqrt(variance).coerceAtLeast(0.25)
        }

        val scored = samples.map { sample ->
            var distSq = 0.0
            for (d in 0 until dim) {
                val z1 = (sample.features[d] - means[d]) / stds[d]
                val z2 = (currentVec[d] - means[d]) / stds[d]
                val diff = z1 - z2
                distSq += diff * diff
            }
            val dist = sqrt(distSq / dim.toDouble())
            sample to dist
        }.sortedBy { it.second }

        val k = min(45, max(12, samples.size / 3)).coerceAtMost(scored.size)
        val neighbors = scored.take(k)

        var wUp = 0.0
        var wDown = 0.0
        var wSide = 0.0
        var wTotal = 0.0
        var weightedRetSum = 0.0
        var cUp = 0
        var cDown = 0
        var cSide = 0

        for ((s, dist) in neighbors) {
            val w = 1.0 / (0.25 + dist)
            wTotal += w
            weightedRetSum += w * s.returnPct
            when (s.label) {
                0 -> { wUp += w; cUp++ }
                1 -> { wDown += w; cDown++ }
                else -> { wSide += w; cSide++ }
            }
        }

        val retsSorted = neighbors.map { it.first.returnPct }.sorted()
        val meanRet = if (wTotal > 0.0) weightedRetSum / wTotal else retsSorted.average()

        // Laplace smoothing so 0-count class doesn't collapse to hard 0%
        val pUp = (wUp + 0.5) / (wTotal + 1.5)
        val pDown = (wDown + 0.5) / (wTotal + 1.5)
        val pSide = (wSide + 0.5) / (wTotal + 1.5)

        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }

        val topSetups = neighbors.take(6).map { (s, dist) ->
            ComparableSetup(
                timestampMs = s.timestampMs,
                dateLabel = fmt.format(Date(s.timestampMs)) + " UTC",
                similarityScorePct = (exp(-dist) * 100.0).coerceIn(10.0, 99.9),
                realizedReturnPct = s.returnPct,
                outcomeLabel = when (s.label) {
                    0 -> "UP"
                    1 -> "DOWN"
                    else -> "SIDEWAYS"
                }
            )
        }

        return KnnStats(
            probs = normalize3(pUp, pDown, pSide),
            observedUpRate = cUp.toDouble() / k,
            observedDownRate = cDown.toDouble() / k,
            observedSidewaysRate = cSide.toDouble() / k,
            meanReturnPct = meanRet,
            medianReturnPct = percentile(retsSorted, 0.50),
            p10 = percentile(retsSorted, 0.10),
            p25 = percentile(retsSorted, 0.25),
            p75 = percentile(retsSorted, 0.75),
            p90 = percentile(retsSorted, 0.90),
            comparableCount = k,
            topSetups = topSetups
        )
    }

    private data class MlRunResult(
        val probs: DoubleArray?,
        val oosAccuracyPct: Double?,
        val brierScore: Double?
    )

    private fun runChronologicalMl(
        samples: List<LabeledSample>,
        currentVec: DoubleArray,
        modelType: ProbabilityModelType
    ): MlRunResult {
        if (samples.size < 45) return MlRunResult(null, null, null)

        // Strictly chronological split: 60% train, 20% val (temperature calibration), 20% test (OOS)
        val trainEnd = (samples.size * 0.60).toInt().coerceAtLeast(25)
        val valEnd = (samples.size * 0.80).toInt().coerceAtLeast(trainEnd + 8)
        if (valEnd >= samples.size - 4) return MlRunResult(null, null, null)

        val train = samples.subList(0, trainEnd)
        val valSet = samples.subList(trainEnd, valEnd)
        val testSet = samples.subList(valEnd, samples.size)

        val predictor: (DoubleArray) -> DoubleArray = when (modelType) {
            ProbabilityModelType.RANDOM_FOREST -> trainRandomForest(train)
            ProbabilityModelType.GRADIENT_BOOSTING -> trainGradientBoosting(train)
            else -> trainSoftmaxLogisticRegression(train)
        }

        // Temperature calibration on chronological validation fold
        var bestTemp = 1.0
        var bestValLoss = Double.MAX_VALUE
        for (temp in listOf(0.75, 1.0, 1.25, 1.5, 2.0)) {
            var nll = 0.0
            for (s in valSet) {
                val p = applyTemperature(predictor(s.features), temp)
                nll -= ln(p[s.label].coerceAtLeast(1e-6))
            }
            if (nll < bestValLoss) {
                bestValLoss = nll
                bestTemp = temp
            }
        }

        // Out-of-sample evaluation on final 20% test fold
        var correct = 0
        var brierSum = 0.0
        for (s in testSet) {
            val p = applyTemperature(predictor(s.features), bestTemp)
            val predClass = p.indices.maxByOrNull { p[it] } ?: 2
            if (predClass == s.label) correct++
            for (c in 0..2) {
                val target = if (s.label == c) 1.0 else 0.0
                brierSum += (p[c] - target).pow(2)
            }
        }

        val oosAcc = (correct.toDouble() / testSet.size.toDouble()) * 100.0
        val brier = brierSum / testSet.size.toDouble()
        val finalCurrentProbs = applyTemperature(predictor(currentVec), bestTemp)

        return MlRunResult(
            probs = finalCurrentProbs,
            oosAccuracyPct = oosAcc,
            brierScore = brier
        )
    }

    private fun trainSoftmaxLogisticRegression(train: List<LabeledSample>): (DoubleArray) -> DoubleArray {
        val dim = train[0].features.size
        val weights = Array(3) { DoubleArray(dim) }
        val bias = DoubleArray(3)
        val lr = 0.04
        val l2 = 0.015

        repeat(45) {
            for (s in train) {
                val logits = DoubleArray(3) { c ->
                    var z = bias[c]
                    for (d in 0 until dim) z += weights[c][d] * s.features[d]
                    z
                }
                val probs = softmax(logits)
                for (c in 0..2) {
                    val target = if (s.label == c) 1.0 else 0.0
                    val err = probs[c] - target
                    bias[c] -= lr * err
                    for (d in 0 until dim) {
                        weights[c][d] -= lr * (err * s.features[d] + l2 * weights[c][d])
                    }
                }
            }
        }

        return { x ->
            val logits = DoubleArray(3) { c ->
                var z = bias[c]
                for (d in 0 until dim) z += weights[c][d] * x[d]
                z
            }
            softmax(logits)
        }
    }

    private data class DecisionStump(
        val featureIdx: Int,
        val threshold: Double,
        val leftProbs: DoubleArray,
        val rightProbs: DoubleArray
    )

    private fun trainRandomForest(train: List<LabeledSample>): (DoubleArray) -> DoubleArray {
        val dim = train[0].features.size
        val stumps = mutableListOf<DecisionStump>()
        val numTrees = 15
        for (t in 0 until numTrees) {
            // Deterministic temporal bootstrap block + feature subset (reproducible)
            val start = (t * train.size / (numTrees + 2)).coerceAtMost((train.size - 10).coerceAtLeast(0))
            val block = train.subList(start, min(train.size, start + max(18, train.size / 2)))
            val candidateFeatures = listOf(t % dim, (t * 3 + 1) % dim, (t * 5 + 2) % dim).distinct()
            stumps.add(fitBestStump(block, candidateFeatures))
        }
        return { x ->
            val acc = DoubleArray(3)
            for (stump in stumps) {
                val p = if (x[stump.featureIdx] <= stump.threshold) stump.leftProbs else stump.rightProbs
                acc[0] += p[0]; acc[1] += p[1]; acc[2] += p[2]
            }
            normalize3(acc[0], acc[1], acc[2])
        }
    }

    private fun trainGradientBoosting(train: List<LabeledSample>): (DoubleArray) -> DoubleArray {
        val dim = train[0].features.size
        val stumps = mutableListOf<Pair<Double, DecisionStump>>()
        val base = DoubleArray(3)
        for (s in train) base[s.label] += 1.0
        val initProbs = normalize3(base[0] + 1.0, base[1] + 1.0, base[2] + 1.0)

        val steps = 8
        for (m in 0 until steps) {
            val featSet = listOf(m % dim, (m + 2) % dim, (m + 4) % dim).distinct()
            val stump = fitBestStump(train, featSet)
            stumps.add(0.25 to stump)
        }

        return { x ->
            val scores = doubleArrayOf(ln(initProbs[0]), ln(initProbs[1]), ln(initProbs[2]))
            for ((lr, stump) in stumps) {
                val p = if (x[stump.featureIdx] <= stump.threshold) stump.leftProbs else stump.rightProbs
                scores[0] += lr * (p[0] - 0.33)
                scores[1] += lr * (p[1] - 0.33)
                scores[2] += lr * (p[2] - 0.33)
            }
            softmax(scores)
        }
    }

    private fun fitBestStump(samples: List<LabeledSample>, featureIndices: List<Int>): DecisionStump {
        var bestGini = Double.MAX_VALUE
        var bestFeat = featureIndices.first()
        var bestThresh = 0.0
        var bestLeft = doubleArrayOf(0.34, 0.33, 0.33)
        var bestRight = doubleArrayOf(0.34, 0.33, 0.33)

        for (f in featureIndices) {
            val vals = samples.map { it.features[f] }.sorted()
            val thresholds = listOf(0.25, 0.50, 0.75).map { percentile(vals, it) }
            for (th in thresholds) {
                val left = IntArray(3)
                val right = IntArray(3)
                var lc = 0
                var rc = 0
                for (s in samples) {
                    if (s.features[f] <= th) { left[s.label]++; lc++ } else { right[s.label]++; rc++ }
                }
                if (lc == 0 || rc == 0) continue
                val gL = 1.0 - (0..2).sumOf { (left[it].toDouble() / lc).pow(2) }
                val gR = 1.0 - (0..2).sumOf { (right[it].toDouble() / rc).pow(2) }
                val gini = (lc * gL + rc * gR) / samples.size
                if (gini < bestGini) {
                    bestGini = gini
                    bestFeat = f
                    bestThresh = th
                    bestLeft = normalize3(left[0] + 0.5, left[1] + 0.5, left[2] + 0.5)
                    bestRight = normalize3(right[0] + 0.5, right[1] + 0.5, right[2] + 0.5)
                }
            }
        }
        return DecisionStump(bestFeat, bestThresh, bestLeft, bestRight)
    }

    private fun softmax(logits: DoubleArray): DoubleArray {
        val maxL = logits.maxOrNull() ?: 0.0
        val exps = DoubleArray(logits.size) { exp((logits[it] - maxL).coerceIn(-20.0, 20.0)) }
        val sum = exps.sum().coerceAtLeast(1e-12)
        return DoubleArray(logits.size) { exps[it] / sum }
    }

    private fun applyTemperature(probs: DoubleArray, temp: Double): DoubleArray {
        val logits = DoubleArray(probs.size) { ln(probs[it].coerceAtLeast(1e-6)) / temp }
        return softmax(logits)
    }

    private fun normalize3(a: Double, b: Double, c: Double): DoubleArray {
        val ca = a.coerceAtLeast(0.001)
        val cb = b.coerceAtLeast(0.001)
        val cc = c.coerceAtLeast(0.001)
        val sum = ca + cb + cc
        return doubleArrayOf(ca / sum, cb / sum, cc / sum)
    }

    private fun percentile(sorted: List<Double>, q: Double): Double {
        if (sorted.isEmpty()) return 0.0
        val idx = (q * (sorted.size - 1)).coerceIn(0.0, (sorted.size - 1).toDouble())
        val lo = idx.toInt()
        val hi = min(lo + 1, sorted.lastIndex)
        val frac = idx - lo
        return sorted[lo] * (1.0 - frac) + sorted[hi] * frac
    }
}
