package com.example.analysis

import com.example.data.model.Candle
import com.example.indicators.PivotType
import com.example.indicators.StructureBias
import com.example.indicators.StructureEventType
import com.example.indicators.TimeframeIndicatorSnapshot
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class FvgDirection(val label: String) {
    BULLISH("BULLISH"),
    BEARISH("BEARISH")
}

enum class FvgRetracementStage(val label: String) {
    NOT_TOUCHED("NOT TOUCHED"),
    APPROACHING("APPROACHING"),
    FIRST_TOUCH("FIRST TOUCH"),
    MITIGATION_50("50% MITIGATION"),
    DEEP_MITIGATION("DEEP MITIGATION"),
    FULLY_FILLED("FULLY FILLED"),
    INVALIDATED("INVALIDATED")
}

enum class FvgSetupStatus(val label: String, val code: String) {
    FORMING("A. FORMING", "FORMING"),
    APPROACHING_FVG("B. APPROACHING FVG", "APPROACHING"),
    ACTIVE_SETUP("C. ACTIVE SETUP", "ACTIVE"),
    CONFIRMED_CONTINUATION("D. CONFIRMED CONTINUATION", "CONFIRMED"),
    FAILED_SETUP("E. FAILED SETUP", "FAILED"),
    NO_SETUP("F. NO SETUP", "NONE")
}

data class FvgDisplacementSetup(
    val symbol: String,
    val direction: FvgDirection?,
    val status: FvgSetupStatus,
    val currentPrice: Double,
    val displacementTimestampMs: Long? = null,
    val fvgFormationTimestampMs: Long? = null,
    val displacementBarIndex4h: Int? = null,
    val fvgUpperBoundary: Double? = null,
    val fvgLowerBoundary: Double? = null,
    val fvgMidpoint50: Double? = null,
    val fvgSizePrice: Double? = null,
    val fvgSizePct: Double? = null,
    val currentDistanceFromFvgPct: Double? = null,
    val retracementPct: Double? = null,
    val retracementStage: FvgRetracementStage? = null,
    val isFirstRevisit: Boolean = true,
    val displacementScore: Int = 0,
    val confirmation1h: String = "No 1H confirmation",
    val confirmation15m: String = "No 15M confirmation",
    val confirmation1hOk: Boolean = false,
    val confirmation15mOk: Boolean = false,
    val rejectionTimestampMs: Long? = null,
    val rejectionPrice: Double? = null,
    val relevantSwingHigh: Double? = null,
    val relevantSwingLow: Double? = null,
    val invalidationLevel: Double? = null,
    val target1Price: Double? = null,
    val target2Price: Double? = null,
    val estimatedRiskReward: Double? = null,
    val retracementPathPoints: List<Pair<Long, Double>> = emptyList(),
    val reasonsSupporting: List<String> = emptyList(),
    val reasonsAgainst: List<String> = emptyList()
)

private data class FvgCandidateEvaluated(
    val setup: FvgDisplacementSetup,
    val priorityRank: Int
)

/**
 * Causal ICT/SMC 4H Fair Value Gap (FVG) Displacement & Continuation Detector.
 * - Uses ONLY closed 4H candles for primary FVG + displacement detection.
 * - Uses closed 1H and 15M candles strictly after FVG formation to detect retracement,
 *   rejection, and continuation without waiting for slow multi-EMA crossovers.
 * - Zero lookahead bias.
 */
object FvgDisplacementEngine {

    fun analyze(
        symbol: String,
        currentPrice: Double,
        snap4h: TimeframeIndicatorSnapshot?,
        snap1h: TimeframeIndicatorSnapshot?,
        snap15m: TimeframeIndicatorSnapshot?
    ): FvgDisplacementSetup {
        val c4h = snap4h?.closedCandles.orEmpty()
        if (c4h.size < 25 || currentPrice <= 0.0) {
            return FvgDisplacementSetup(
                symbol = symbol,
                direction = null,
                status = FvgSetupStatus.NO_SETUP,
                currentPrice = currentPrice,
                reasonsAgainst = listOf("Insufficient closed 4H candles (need >= 25) to scan displacement FVGs.")
            )
        }

        val atr4hSeries = snap4h!!.atr14
        val atr1h = snap1h?.currentAtr?.takeIf { it > 0.0 } ?: (snap4h.currentAtr * 0.45)
        val swingHigh4h = snap4h.structure.pivots.lastOrNull { it.type == PivotType.HIGH }?.price
            ?: c4h.takeLast(30).maxOf { it.high }
        val swingLow4h = snap4h.structure.pivots.lastOrNull { it.type == PivotType.LOW }?.price
            ?: c4h.takeLast(30).minOf { it.low }

        // Evaluate FVG triplets in the most recent ~36 closed 4H bars (~6 days)
        val scanStart = max(22, c4h.size - 36)
        val candidates = mutableListOf<FvgCandidateEvaluated>()

        for (i in scanStart until c4h.size) {
            val c1 = c4h[i - 2]
            val c2 = c4h[i - 1] // displacement candle
            val c3 = c4h[i]     // FVG completion candle

            val atrLocal = atr4hSeries.getOrNull(i - 1)?.takeIf { it > 0.0 } ?: (c2.close * 0.015)

            // Bullish FVG: Candle 3 low > Candle 1 high (wick-to-wick)
            if (c3.low > c1.high) {
                val lower = c1.high
                val upper = c3.low
                val gapSize = upper - lower
                val gapPct = (gapSize / c2.close.coerceAtLeast(1e-9)) * 100.0
                if (gapSize >= atrLocal * 0.22 && gapPct >= 0.12) {
                    val dispEval = evaluateDisplacement(c4h, snap4h, i - 1, FvgDirection.BULLISH, atrLocal)
                    if (dispEval.score >= 45) {
                        val evaluated = evaluatePostFvg(
                            symbol = symbol,
                            direction = FvgDirection.BULLISH,
                            dispIdx = i - 1,
                            fvgIdx = i,
                            lower = lower,
                            upper = upper,
                            dispEval = dispEval,
                            c4h = c4h,
                            snap4h = snap4h,
                            snap1h = snap1h,
                            snap15m = snap15m,
                            atr4h = atrLocal,
                            atr1h = atr1h,
                            swingHigh = swingHigh4h,
                            swingLow = swingLow4h,
                            currentPrice = currentPrice
                        )
                        candidates.add(evaluated)
                    }
                }
            }

            // Bearish FVG: Candle 3 high < Candle 1 low (wick-to-wick)
            if (c3.high < c1.low) {
                val lower = c3.high
                val upper = c1.low
                val gapSize = upper - lower
                val gapPct = (gapSize / c2.close.coerceAtLeast(1e-9)) * 100.0
                if (gapSize >= atrLocal * 0.22 && gapPct >= 0.12) {
                    val dispEval = evaluateDisplacement(c4h, snap4h, i - 1, FvgDirection.BEARISH, atrLocal)
                    if (dispEval.score >= 45) {
                        val evaluated = evaluatePostFvg(
                            symbol = symbol,
                            direction = FvgDirection.BEARISH,
                            dispIdx = i - 1,
                            fvgIdx = i,
                            lower = lower,
                            upper = upper,
                            dispEval = dispEval,
                            c4h = c4h,
                            snap4h = snap4h,
                            snap1h = snap1h,
                            snap15m = snap15m,
                            atr4h = atrLocal,
                            atr1h = atr1h,
                            swingHigh = swingHigh4h,
                            swingLow = swingLow4h,
                            currentPrice = currentPrice
                        )
                        candidates.add(evaluated)
                    }
                }
            }
        }

        if (candidates.isEmpty()) {
            return FvgDisplacementSetup(
                symbol = symbol,
                direction = null,
                status = FvgSetupStatus.NO_SETUP,
                currentPrice = currentPrice,
                relevantSwingHigh = swingHigh4h,
                relevantSwingLow = swingLow4h,
                reasonsAgainst = listOf("No high-conviction 4H displacement FVG detected in the recent 6-day window.")
            )
        }

        val best = candidates.maxWithOrNull(
            compareBy<FvgCandidateEvaluated> { it.priorityRank }
                .thenBy { it.setup.fvgFormationTimestampMs ?: 0L }
                .thenBy { it.setup.displacementScore }
        )!!
        return best.setup
    }

    private data class DisplacementEval(
        val score: Int,
        val bodyVs20: Double,
        val bodyToRange: Double,
        val atrExpansion: Double,
        val consecutiveCount: Int,
        val brokeStructure: Boolean,
        val followedSweep: Boolean,
        val notes: List<String>
    )

    private fun evaluateDisplacement(
        candles: List<Candle>,
        snap4h: TimeframeIndicatorSnapshot,
        dispIdx: Int,
        dir: FvgDirection,
        atrLocal: Double
    ): DisplacementEval {
        val c = candles[dispIdx]
        val prevWindow = candles.subList(max(0, dispIdx - 20), dispIdx)
        val avgBody20 = prevWindow.map { abs(it.close - it.open) }.average().coerceAtLeast(1e-9)
        val body = abs(c.close - c.open)
        val range = (c.high - c.low).coerceAtLeast(1e-9)
        val bodyVs20 = body / avgBody20
        val bodyToRange = body / range
        val atrExpansion = range / atrLocal.coerceAtLeast(1e-9)

        val rightDirection = if (dir == FvgDirection.BULLISH) c.close > c.open else c.close < c.open
        if (!rightDirection) {
            return DisplacementEval(0, bodyVs20, bodyToRange, atrExpansion, 0, false, false, emptyList())
        }

        var consecutive = 1
        if (dispIdx - 1 >= 0) {
            val p = candles[dispIdx - 1]
            if ((dir == FvgDirection.BULLISH && p.close > p.open) ||
                (dir == FvgDirection.BEARISH && p.close < p.open)
            ) consecutive++
        }
        if (dispIdx + 1 < candles.size) {
            val n = candles[dispIdx + 1]
            if ((dir == FvgDirection.BULLISH && n.close > n.open) ||
                (dir == FvgDirection.BEARISH && n.close < n.open)
            ) consecutive++
        }

        val brokeStructure = snap4h.structure.events.any { ev ->
            ev.barIndex in dispIdx..(dispIdx + 1) && (
                (dir == FvgDirection.BULLISH && (ev.type == StructureEventType.BULLISH_BOS || ev.type == StructureEventType.BULLISH_CHOCH)) ||
                    (dir == FvgDirection.BEARISH && (ev.type == StructureEventType.BEARISH_BOS || ev.type == StructureEventType.BEARISH_CHOCH))
                )
        } || (dir == FvgDirection.BULLISH && c.close > prevWindow.maxOf { it.high }) ||
            (dir == FvgDirection.BEARISH && c.close < prevWindow.minOf { it.low })

        val followedSweep = snap4h.structure.events.any { ev ->
            ev.barIndex in max(0, dispIdx - 5)..dispIdx && (
                (dir == FvgDirection.BULLISH && ev.type == StructureEventType.BULLISH_SWEEP) ||
                    (dir == FvgDirection.BEARISH && ev.type == StructureEventType.BEARISH_SWEEP)
                )
        }

        var score = 0
        val notes = mutableListOf<String>()
        if (bodyVs20 >= 1.8) {
            score += 25; notes.add("Strong displacement body (${"%.1f".format(bodyVs20)}x 20-bar avg)")
        } else if (bodyVs20 >= 1.3) {
            score += 16; notes.add("Above-average displacement body (${"%.1f".format(bodyVs20)}x 20-bar avg)")
        }
        if (bodyToRange >= 0.65) {
            score += 20; notes.add("Clean impulse close (${"%.0f".format(bodyToRange * 100)}% body/range)")
        } else if (bodyToRange >= 0.48) {
            score += 12
        }
        if (atrExpansion >= 1.35) {
            score += 15; notes.add("ATR expansion (${"%.2f".format(atrExpansion)}x ATR)")
        } else if (atrExpansion >= 1.05) {
            score += 8
        }
        if (consecutive >= 2) {
            score += 15; notes.add("$consecutive consecutive directional 4H candles")
        }
        if (brokeStructure) {
            score += 15; notes.add("Displacement broke prior 4H swing level")
        }
        if (followedSweep) {
            score += 10; notes.add("Preceded by liquidity sweep")
        }

        return DisplacementEval(score.coerceIn(0, 100), bodyVs20, bodyToRange, atrExpansion, consecutive, brokeStructure, followedSweep, notes)
    }

    private fun evaluatePostFvg(
        symbol: String,
        direction: FvgDirection,
        dispIdx: Int,
        fvgIdx: Int,
        lower: Double,
        upper: Double,
        dispEval: DisplacementEval,
        c4h: List<Candle>,
        snap4h: TimeframeIndicatorSnapshot,
        snap1h: TimeframeIndicatorSnapshot?,
        snap15m: TimeframeIndicatorSnapshot?,
        atr4h: Double,
        atr1h: Double,
        swingHigh: Double,
        swingLow: Double,
        currentPrice: Double
    ): FvgCandidateEvaluated {
        val cDisp = c4h[dispIdx]
        val cFvg = c4h[fvgIdx]
        val mid = (lower + upper) / 2.0
        val gapSize = (upper - lower).coerceAtLeast(1e-9)
        val gapPct = (gapSize / cDisp.close.coerceAtLeast(1e-9)) * 100.0
        val isBull = direction == FvgDirection.BULLISH

        // Collect closed bars strictly after FVG completion
        val post4h = if (fvgIdx + 1 < c4h.size) c4h.subList(fvgIdx + 1, c4h.size) else emptyList()
        val post1h = snap1h?.closedCandles.orEmpty().filter { it.timestampMs > cFvg.timestampMs }
        val post15m = snap15m?.closedCandles.orEmpty().filter { it.timestampMs > cFvg.timestampMs }

        // Check invalidation strictly on closed 4H candles (or decisive close beyond distal boundary)
        var invalidated = false
        var peakAwayPrice = if (isBull) cFvg.high else cFvg.low
        var peakAwayTs = cFvg.timestampMs
        var deepestTouchPrice = if (isBull) upper else lower
        var deepestTouchTs: Long? = null
        var revisitCount = 0
        var currentlyInside = false

        val timelineBars = if (post1h.isNotEmpty()) post1h else post4h
        for (bar in timelineBars) {
            if (isBull) {
                if (bar.high > peakAwayPrice) {
                    peakAwayPrice = bar.high
                    peakAwayTs = bar.timestampMs
                }
                val inZone = bar.low <= upper
                if (inZone && !currentlyInside) {
                    revisitCount++
                    currentlyInside = true
                } else if (!inZone && bar.close > upper + 0.15 * gapSize) {
                    currentlyInside = false
                }
                if (bar.low < deepestTouchPrice) {
                    deepestTouchPrice = bar.low
                    deepestTouchTs = bar.timestampMs
                }
            } else {
                if (bar.low < peakAwayPrice) {
                    peakAwayPrice = bar.low
                    peakAwayTs = bar.timestampMs
                }
                val inZone = bar.high >= lower
                if (inZone && !currentlyInside) {
                    revisitCount++
                    currentlyInside = true
                } else if (!inZone && bar.close < lower - 0.15 * gapSize) {
                    currentlyInside = false
                }
                if (bar.high > deepestTouchPrice) {
                    deepestTouchPrice = bar.high
                    deepestTouchTs = bar.timestampMs
                }
            }
        }

        // Check live price penetration too (for touch awareness, NEVER for 4H FVG formation)
        if (isBull && currentPrice < deepestTouchPrice) {
            deepestTouchPrice = currentPrice
            if (revisitCount == 0 && currentPrice <= upper) revisitCount = 1
        } else if (!isBull && currentPrice > deepestTouchPrice) {
            deepestTouchPrice = currentPrice
            if (revisitCount == 0 && currentPrice >= lower) revisitCount = 1
        }

        // Decisive 4H invalidation check
        for (bar4h in post4h) {
            if (isBull && bar4h.close < lower - 0.15 * atr4h) {
                invalidated = true
                break
            }
            if (!isBull && bar4h.close > upper + 0.15 * atr4h) {
                invalidated = true
                break
            }
        }
        // Also invalidate if live price broke decisively beyond FVG distal boundary
        if ((isBull && currentPrice < lower - 0.25 * atr4h) ||
            (!isBull && currentPrice > upper + 0.25 * atr4h)
        ) {
            invalidated = true
        }

        val rawPenetrationPct = if (isBull) {
            ((upper - deepestTouchPrice) / gapSize) * 100.0
        } else {
            ((deepestTouchPrice - lower) / gapSize) * 100.0
        }.coerceAtLeast(0.0)

        val distFromFvgPct = when {
            currentPrice in lower..upper -> 0.0
            isBull && currentPrice > upper -> ((currentPrice - upper) / currentPrice) * 100.0
            isBull && currentPrice < lower -> -((lower - currentPrice) / currentPrice) * 100.0
            !isBull && currentPrice < lower -> ((lower - currentPrice) / currentPrice) * 100.0
            else -> -((currentPrice - upper) / currentPrice) * 100.0
        }

        val isApproaching = rawPenetrationPct <= 0.0 && !invalidated && abs(distFromFvgPct) <= ((atr4h / currentPrice) * 145.0).coerceIn(1.2, 4.5)

        val stage = when {
            invalidated -> FvgRetracementStage.INVALIDATED
            rawPenetrationPct <= 0.0 && isApproaching -> FvgRetracementStage.APPROACHING
            rawPenetrationPct <= 0.0 -> FvgRetracementStage.NOT_TOUCHED
            rawPenetrationPct < 45.0 -> FvgRetracementStage.FIRST_TOUCH
            rawPenetrationPct < 70.0 -> FvgRetracementStage.MITIGATION_50
            rawPenetrationPct < 98.0 -> FvgRetracementStage.DEEP_MITIGATION
            else -> FvgRetracementStage.FULLY_FILLED
        }

        // LTF (1H & 15M) Rejection & Continuation Confirmations (only meaningful once zone is touched/approached)
        val hasTouchedZone = rawPenetrationPct > 0.0 && !invalidated
        val ltf1h = evaluate1hConfirmation(snap1h, post1h, direction, lower, upper)
        val ltf15m = evaluate15mConfirmation(snap15m, post15m, direction, lower, upper, atr4h)

        val priceRejectingOutOfZone = if (isBull) {
            currentPrice >= mid * 0.998 && (ltf15m.rejectionBarClose != null || currentPrice > lower)
        } else {
            currentPrice <= mid * 1.002 && (ltf15m.rejectionBarClose != null || currentPrice < upper)
        }

        val status = when {
            invalidated -> FvgSetupStatus.FAILED_SETUP
            hasTouchedZone && priceRejectingOutOfZone && ltf15m.confirmed && (ltf1h.confirmed || ltf15m.hasStructureOrEngulfing) ->
                FvgSetupStatus.CONFIRMED_CONTINUATION
            hasTouchedZone -> FvgSetupStatus.ACTIVE_SETUP
            isApproaching -> FvgSetupStatus.APPROACHING_FVG
            else -> FvgSetupStatus.FORMING
        }

        // Risk, invalidation & targets anchored to FVG + capped risk <= 6%
        val minRiskDist = max(atr1h * 0.8, currentPrice * 0.008)
        val maxRiskDist = min(atr1h * 3.0, currentPrice * 0.06).coerceAtLeast(minRiskDist)

        val fvgStopBuffer = atr1h * 0.35
        val rawInvalidation = if (isBull) lower - fvgStopBuffer else upper + fvgStopBuffer
        val clampedDist = abs(currentPrice - rawInvalidation).coerceIn(minRiskDist, maxRiskDist)
        val invalidation = if (isBull) currentPrice - clampedDist else currentPrice + clampedDist

        val t1 = if (isBull) {
            currentPrice + 1.5 * clampedDist
        } else {
            (currentPrice - 1.5 * clampedDist).coerceAtLeast(currentPrice * 0.70)
        }
        val t2 = if (isBull) {
            max(currentPrice + 2.5 * clampedDist, if (swingHigh > t1 && swingHigh <= currentPrice * 1.18) swingHigh else currentPrice + 2.5 * clampedDist)
        } else {
            val candidateSwing = if (swingLow < t1 && swingLow >= currentPrice * 0.82) swingLow else currentPrice - 2.5 * clampedDist
            min(currentPrice - 2.5 * clampedDist, candidateSwing).coerceAtLeast(currentPrice * 0.55)
        }
        val estRr = abs(t1 - currentPrice) / clampedDist.coerceAtLeast(1e-9)

        val reasonsFor = mutableListOf<String>()
        val reasonsAgainst = mutableListOf<String>()
        reasonsFor.addAll(dispEval.notes)
        reasonsFor.add("4H ${direction.label} FVG size ${"%.2f".format(gapPct)}% (${stage.label}).")
        if (revisitCount <= 1 && hasTouchedZone) reasonsFor.add("Fresh first revisit to unmitigated 4H FVG.")
        if (ltf1h.confirmed) reasonsFor.add("1H: ${ltf1h.summary}")
        if (ltf15m.confirmed) reasonsFor.add("15M: ${ltf15m.summary}")

        if (invalidated) {
            reasonsAgainst.add("Price closed decisively past FVG distal boundary (${stage.label}).")
        }
        if (revisitCount > 1) {
            reasonsAgainst.add("Subsequent revisit (#$revisitCount) — FVG liquidity partially consumed.")
        }
        if (!hasTouchedZone && !invalidated) {
            reasonsAgainst.add("Price has not yet retraced into the 4H FVG (${"%.2f".format(abs(distFromFvgPct))}% away).")
        } else if (!ltf15m.confirmed && !invalidated) {
            reasonsAgainst.add("Awaiting decisive 15M rejection close / structure shift (touch alone is not an entry).")
        }
        if (!ltf1h.confirmed && !invalidated) {
            reasonsAgainst.add("1H reaction still developing (${ltf1h.summary}).")
        }
        if (isBull && snap4h.structure.bias == StructureBias.BEARISH) {
            reasonsAgainst.add("Broader 4H structure still labeled bearish; requires follow-through above swing high.")
        } else if (!isBull && snap4h.structure.bias == StructureBias.BULLISH) {
            reasonsAgainst.add("Broader 4H structure still labeled bullish; counter-structure short carries reversal risk.")
        }

        val pathPoints = buildList {
            add(cFvg.timestampMs to cFvg.close)
            if (peakAwayTs > cFvg.timestampMs) add(peakAwayTs to peakAwayPrice)
            if (deepestTouchTs != null) add(deepestTouchTs to deepestTouchPrice)
            if (ltf15m.rejectionTimestampMs != null && ltf15m.rejectionBarClose != null) {
                add(ltf15m.rejectionTimestampMs to ltf15m.rejectionBarClose)
            }
        }

        val priority = when (status) {
            FvgSetupStatus.CONFIRMED_CONTINUATION -> 500 + dispEval.score
            FvgSetupStatus.ACTIVE_SETUP -> 400 + dispEval.score
            FvgSetupStatus.APPROACHING_FVG -> 300 + dispEval.score
            FvgSetupStatus.FORMING -> 200 + dispEval.score
            FvgSetupStatus.FAILED_SETUP -> 50
            FvgSetupStatus.NO_SETUP -> 0
        }

        return FvgCandidateEvaluated(
            setup = FvgDisplacementSetup(
                symbol = symbol,
                direction = direction,
                status = status,
                currentPrice = currentPrice,
                displacementTimestampMs = cDisp.timestampMs,
                fvgFormationTimestampMs = cFvg.timestampMs,
                displacementBarIndex4h = dispIdx,
                fvgUpperBoundary = upper,
                fvgLowerBoundary = lower,
                fvgMidpoint50 = mid,
                fvgSizePrice = gapSize,
                fvgSizePct = gapPct,
                currentDistanceFromFvgPct = distFromFvgPct,
                retracementPct = rawPenetrationPct,
                retracementStage = stage,
                isFirstRevisit = revisitCount <= 1,
                displacementScore = dispEval.score,
                confirmation1h = ltf1h.summary,
                confirmation15m = ltf15m.summary,
                confirmation1hOk = ltf1h.confirmed,
                confirmation15mOk = ltf15m.confirmed,
                rejectionTimestampMs = ltf15m.rejectionTimestampMs ?: ltf1h.rejectionTimestampMs,
                rejectionPrice = ltf15m.rejectionBarClose ?: ltf1h.rejectionBarClose,
                relevantSwingHigh = swingHigh,
                relevantSwingLow = swingLow,
                invalidationLevel = invalidation,
                target1Price = t1,
                target2Price = t2,
                estimatedRiskReward = estRr,
                retracementPathPoints = pathPoints,
                reasonsSupporting = reasonsFor,
                reasonsAgainst = reasonsAgainst
            ),
            priorityRank = priority
        )
    }

    private data class LtfCheckResult(
        val confirmed: Boolean,
        val hasStructureOrEngulfing: Boolean,
        val summary: String,
        val rejectionTimestampMs: Long? = null,
        val rejectionBarClose: Double? = null
    )

    private fun evaluate1hConfirmation(
        snap1h: TimeframeIndicatorSnapshot?,
        post1h: List<Candle>,
        dir: FvgDirection,
        lower: Double,
        upper: Double
    ): LtfCheckResult {
        if (snap1h == null || post1h.isEmpty()) {
            return LtfCheckResult(false, false, "1H data pending")
        }
        val recent = post1h.takeLast(6)
        val isBull = dir == FvgDirection.BULLISH

        var rejTs: Long? = null
        var rejClose: Double? = null
        var hasCandleRej = false

        for (idx in recent.indices) {
            val b = recent[idx]
            val range = (b.high - b.low).coerceAtLeast(1e-9)
            val body = abs(b.close - b.open)
            val prev = if (idx > 0) recent[idx - 1] else null
            if (isBull) {
                val lowerWick = min(b.open, b.close) - b.low
                val nearZone = b.low <= upper * 1.005 && b.close >= lower
                val bullRej = nearZone && b.close > b.open && (lowerWick >= body * 0.9 || b.close >= b.low + 0.6 * range)
                val bullEngulf = nearZone && prev != null && prev.close < prev.open && b.close > prev.open && b.close > b.open
                if (bullRej || bullEngulf) {
                    hasCandleRej = true; rejTs = b.timestampMs; rejClose = b.close
                }
            } else {
                val upperWick = b.high - max(b.open, b.close)
                val nearZone = b.high >= lower * 0.995 && b.close <= upper
                val bearRej = nearZone && b.close < b.open && (upperWick >= body * 0.9 || b.close <= b.high - 0.6 * range)
                val bearEngulf = nearZone && prev != null && prev.close > prev.open && b.close < prev.open && b.close < b.open
                if (bearRej || bearEngulf) {
                    hasCandleRej = true; rejTs = b.timestampMs; rejClose = b.close
                }
            }
        }

        val lastFvgTs = recent.first().timestampMs
        val hasStructure = snap1h.structure.events.any { ev ->
            ev.timestampMs >= lastFvgTs && (
                (isBull && (ev.type == StructureEventType.BULLISH_CHOCH || ev.type == StructureEventType.BULLISH_BOS || ev.type == StructureEventType.BULLISH_SWEEP)) ||
                    (!isBull && (ev.type == StructureEventType.BEARISH_CHOCH || ev.type == StructureEventType.BEARISH_BOS || ev.type == StructureEventType.BEARISH_SWEEP))
                )
        }
        val momentumOk = if (isBull) {
            snap1h.currentMacdHist > 0 || snap1h.currentSupertrendDir > 0 || (snap1h.closedCandles.lastOrNull()?.let { it.close > it.open } == true)
        } else {
            snap1h.currentMacdHist < 0 || snap1h.currentSupertrendDir < 0 || (snap1h.closedCandles.lastOrNull()?.let { it.close < it.open } == true)
        }

        val confirmed = hasCandleRej || (hasStructure && momentumOk)
        val summary = when {
            hasCandleRej && hasStructure -> "Confirmed (Rejection + 1H BOS/CHoCH)"
            hasCandleRej -> "Confirmed (1H rejection / engulfing close)"
            hasStructure -> "1H structure shift detected"
            momentumOk -> "1H momentum leaning ${dir.label}"
            else -> "Awaiting 1H bullish/bearish reaction"
        }
        return LtfCheckResult(confirmed, hasStructure || hasCandleRej, summary, rejTs, rejClose)
    }

    private fun evaluate15mConfirmation(
        snap15m: TimeframeIndicatorSnapshot?,
        post15m: List<Candle>,
        dir: FvgDirection,
        lower: Double,
        upper: Double,
        atr4h: Double
    ): LtfCheckResult {
        if (snap15m == null || post15m.isEmpty()) {
            return LtfCheckResult(false, false, "15M data pending")
        }
        val recent = post15m.takeLast(12)
        val isBull = dir == FvgDirection.BULLISH
        val tol = atr4h * 0.12

        var rejTs: Long? = null
        var rejClose: Double? = null
        var hasCandleRej = false
        var hasHlOrLh = false

        for (idx in recent.indices) {
            val b = recent[idx]
            val range = (b.high - b.low).coerceAtLeast(1e-9)
            val body = abs(b.close - b.open)
            val prev = if (idx > 0) recent[idx - 1] else null

            if (isBull) {
                val lowerWick = min(b.open, b.close) - b.low
                val nearZone = b.low <= upper + tol && b.close >= lower
                val bullRej = nearZone && b.close > b.open && (lowerWick >= body * 0.85 || b.close >= b.low + 0.62 * range)
                val bullEngulf = nearZone && prev != null && prev.close < prev.open && b.close > prev.open && b.close > b.open
                if (bullRej || bullEngulf) {
                    hasCandleRej = true; rejTs = b.timestampMs; rejClose = b.close
                }
                if (idx >= 2 && b.low > recent[idx - 2].low && b.close > recent[idx - 1].high && nearZone) {
                    hasHlOrLh = true
                }
            } else {
                val upperWick = b.high - max(b.open, b.close)
                val nearZone = b.high >= lower - tol && b.close <= upper
                val bearRej = nearZone && b.close < b.open && (upperWick >= body * 0.85 || b.close <= b.high - 0.62 * range)
                val bearEngulf = nearZone && prev != null && prev.close > prev.open && b.close < prev.open && b.close < b.open
                if (bearRej || bearEngulf) {
                    hasCandleRej = true; rejTs = b.timestampMs; rejClose = b.close
                }
                if (idx >= 2 && b.high < recent[idx - 2].high && b.close < recent[idx - 1].low && nearZone) {
                    hasHlOrLh = true
                }
            }
        }

        val windowStartTs = recent.first().timestampMs
        val hasStructure = snap15m.structure.events.any { ev ->
            ev.timestampMs >= windowStartTs && (
                (isBull && (ev.type == StructureEventType.BULLISH_CHOCH || ev.type == StructureEventType.BULLISH_BOS || ev.type == StructureEventType.BULLISH_SWEEP)) ||
                    (!isBull && (ev.type == StructureEventType.BEARISH_CHOCH || ev.type == StructureEventType.BEARISH_BOS || ev.type == StructureEventType.BEARISH_SWEEP))
                )
        }
        val lastBar = recent.last()
        val momentumOk = if (isBull) {
            lastBar.close > lastBar.open || snap15m.currentSupertrendDir > 0
        } else {
            lastBar.close < lastBar.open || snap15m.currentSupertrendDir < 0
        }

        val confirmed = (hasCandleRej || hasHlOrLh || hasStructure) && momentumOk
        val summary = when {
            hasCandleRej && (hasStructure || hasHlOrLh) -> "Confirmed (15M Rejection + Structure Shift)"
            hasCandleRej -> "Confirmed (15M Rejection / Engulfing close)"
            hasHlOrLh -> "Confirmed (15M ${if (isBull) "Higher Low" else "Lower High"} continuation)"
            hasStructure -> "Confirmed (15M BOS/CHoCH)"
            else -> "Awaiting 15M rejection close"
        }
        return LtfCheckResult(confirmed, hasCandleRej || hasStructure || hasHlOrLh, summary, rejTs, rejClose)
    }
}
