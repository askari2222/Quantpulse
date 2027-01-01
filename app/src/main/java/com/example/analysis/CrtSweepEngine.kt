package com.example.analysis

import com.example.data.model.Candle
import com.example.indicators.StructureEventType
import com.example.indicators.TimeframeIndicatorSnapshot
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class CrtDirection(val label: String) {
    BULLISH("BULLISH CRT"),
    BEARISH("BEARISH CRT"),
    NONE("NO BIAS")
}

enum class CrtSetupStatus(val label: String, val code: String) {
    CONFIRMED_BULLISH("A+ BULLISH CRT (Sweep + FVG/MSS)", "CRT BUY"),
    CONFIRMED_BEARISH("A+ BEARISH CRT (Sweep + FVG/MSS)", "CRT SELL"),
    SWEEP_BULLISH("BULLISH C2 SWEEP (Awaiting LTF)", "SWEEP ↑"),
    SWEEP_BEARISH("BEARISH C2 SWEEP (Awaiting LTF)", "SWEEP ↓"),
    INVALIDATED("INVALIDATED (Closed Outside Range)", "BREAK"),
    NO_SETUP("NO ACTIVE CRT SWEEP", "NONE")
}

data class CrtSweepAnalysis(
    val symbol: String,
    val currentPrice: Double,
    val anchorTimeframeCode: String,
    val direction: CrtDirection,
    val status: CrtSetupStatus,
    val c1TimestampMs: Long? = null,
    val c1High: Double? = null,
    val c1Low: Double? = null,
    val c1Equilibrium: Double? = null,
    val c1RangePct: Double? = null,
    val c2TimestampMs: Long? = null,
    val c2SweepExtreme: Double? = null,
    val c2ClosePrice: Double? = null,
    val sweepPenetrationPct: Double? = null,
    val isC3ExpansionPhase: Boolean = false,
    val hasFvgConfirmation: Boolean = false,
    val hasMssConfirmation: Boolean = false,
    val fvgSummary: String = "No displacement FVG",
    val mssSummary: String = "No LTF MSS/CHoCH",
    val invalidationLevel: Double? = null,
    val target1Equilibrium: Double? = null,
    val target2OppositeExtreme: Double? = null,
    val estimatedRiskReward: Double? = null,
    val confluenceScore: Int = 0,
    val reasonsSupporting: List<String> = emptyList(),
    val reasonsAgainst: List<String> = emptyList()
) {
    val isBullishConfirmed: Boolean
        get() = status == CrtSetupStatus.CONFIRMED_BULLISH

    val isBearishConfirmed: Boolean
        get() = status == CrtSetupStatus.CONFIRMED_BEARISH

    val isBullishActiveSweep: Boolean
        get() = status == CrtSetupStatus.CONFIRMED_BULLISH || status == CrtSetupStatus.SWEEP_BULLISH

    val isBearishActiveSweep: Boolean
        get() = status == CrtSetupStatus.CONFIRMED_BEARISH || status == CrtSetupStatus.SWEEP_BEARISH

    val hasLtfTrigger: Boolean
        get() = hasFvgConfirmation || hasMssConfirmation
}

/**
 * Causal Candle Range Theory (CRT) Sweep & Setup Highlighter:
 * Implements the classic 3-candle HTF institutional sequence:
 *  - C1 (Range Candle): establishes CRT High, CRT Low, and 50% Equilibrium.
 *  - C2 (Manipulation / Sweep Candle): sweeps past C1 High or Low beyond a noise filter,
 *    then MUST close back inside the C1 range (body close outside = continuation breakout, invalidated).
 *  - C3 (Distribution / Expansion) + LTF (15M/1H) Confirmation: looks for Fair Value Gap (FVG)
 *    imbalance and/or Market Structure Shift (MSS / CHoCH / BOS) after the C2 sweep.
 */
object CrtSweepEngine {

    fun analyze(
        symbol: String,
        currentPrice: Double,
        snap4h: TimeframeIndicatorSnapshot?,
        snap1h: TimeframeIndicatorSnapshot?,
        snap15m: TimeframeIndicatorSnapshot?
    ): CrtSweepAnalysis {
        if (currentPrice <= 0.0) {
            return emptyResult(symbol, currentPrice, "--", "Invalid live price.")
        }

        // Prefer 4H for cleaner HTF CRT ranges, fall back to 1H when 4H history is sparse
        val anchorCandidates = listOfNotNull(
            snap4h?.takeIf { it.closedCandles.size >= 6 },
            snap1h?.takeIf { it.closedCandles.size >= 10 }
        )
        if (anchorCandidates.isEmpty()) {
            return emptyResult(symbol, currentPrice, "--", "Need >= 6 closed 4H or 10 closed 1H candles for CRT.")
        }

        // Check 4H first, then 1H — pick the strongest active setup (preferring confirmed HTF 4H setups)
        val evaluations = anchorCandidates.map { anchor ->
            evaluateAnchor(
                symbol = symbol,
                currentPrice = currentPrice,
                anchor = anchor,
                snap1h = snap1h,
                snap15m = snap15m
            )
        }

        return evaluations.maxWithOrNull(
            compareBy<CrtSweepAnalysis> { statusPriority(it.status) }
                .thenBy { if (it.anchorTimeframeCode == "4H") 1 else 0 }
                .thenBy { it.confluenceScore }
        ) ?: emptyResult(symbol, currentPrice, anchorCandidates.first().timeframe.code, "No CRT sweep found.")
    }

    private fun statusPriority(status: CrtSetupStatus): Int = when (status) {
        CrtSetupStatus.CONFIRMED_BULLISH, CrtSetupStatus.CONFIRMED_BEARISH -> 5
        CrtSetupStatus.SWEEP_BULLISH, CrtSetupStatus.SWEEP_BEARISH -> 4
        CrtSetupStatus.INVALIDATED -> 2
        CrtSetupStatus.NO_SETUP -> 1
    }

    private fun evaluateAnchor(
        symbol: String,
        currentPrice: Double,
        anchor: TimeframeIndicatorSnapshot,
        snap1h: TimeframeIndicatorSnapshot?,
        snap15m: TimeframeIndicatorSnapshot?
    ): CrtSweepAnalysis {
        val candles = anchor.closedCandles
        val tfCode = anchor.timeframe.code
        val atr = anchor.currentAtr.coerceIn(currentPrice * 0.003, currentPrice * 0.055)
        val minSweepDepth = max(currentPrice * 0.0005, atr * 0.04)

        // Inspect recent completed (C1, C2) pairs:
        // - Pair A: (last-1, last) -> C2 just closed, entering C3 expansion now
        // - Pair B: (last-2, last-1) -> currently in C3 expansion following C2 sweep
        val lastIdx = candles.lastIndex
        val candidates = mutableListOf<CrtSweepAnalysis>()

        if (lastIdx >= 1) {
            candidates.add(
                evaluatePair(
                    symbol = symbol,
                    currentPrice = currentPrice,
                    tfCode = tfCode,
                    c1 = candles[lastIdx - 1],
                    c2 = candles[lastIdx],
                    c3 = null,
                    atr = atr,
                    minSweepDepth = minSweepDepth,
                    ltfSnap = snap15m ?: if (tfCode == "4H") snap1h else null,
                    secondaryLtf = if (tfCode == "4H") snap1h else null
                )
            )
        }
        if (lastIdx >= 2) {
            candidates.add(
                evaluatePair(
                    symbol = symbol,
                    currentPrice = currentPrice,
                    tfCode = tfCode,
                    c1 = candles[lastIdx - 2],
                    c2 = candles[lastIdx - 1],
                    c3 = candles[lastIdx],
                    atr = atr,
                    minSweepDepth = minSweepDepth,
                    ltfSnap = snap15m ?: if (tfCode == "4H") snap1h else null,
                    secondaryLtf = if (tfCode == "4H") snap1h else null
                )
            )
        }

        return candidates.maxWithOrNull(
            compareBy<CrtSweepAnalysis> { statusPriority(it.status) }
                .thenBy { it.confluenceScore }
        ) ?: emptyResult(symbol, currentPrice, tfCode, "No active $tfCode C1/C2 CRT sweep.")
    }

    private fun evaluatePair(
        symbol: String,
        currentPrice: Double,
        tfCode: String,
        c1: Candle,
        c2: Candle,
        c3: Candle?,
        atr: Double,
        minSweepDepth: Double,
        ltfSnap: TimeframeIndicatorSnapshot?,
        secondaryLtf: TimeframeIndicatorSnapshot?
    ): CrtSweepAnalysis {
        val c1Range = (c1.high - c1.low).coerceAtLeast(1e-9)
        val c1RangePct = (c1Range / c1.close.coerceAtLeast(1e-9)) * 100.0
        val equilibrium = (c1.high + c1.low) * 0.5

        val sweptLow = c2.low <= c1.low - minSweepDepth
        val sweptHigh = c2.high >= c1.high + minSweepDepth
        val closedInside = c2.close > c1.low && c2.close < c1.high
        val closedBelowLow = c2.close <= c1.low
        val closedAboveHigh = c2.close >= c1.high

        val reasonsFor = mutableListOf<String>()
        val reasonsAgainst = mutableListOf<String>()

        // Ignore tiny noise candles that are too compressed to offer meaningful CRT range targets
        if (c1Range < atr * 0.35) {
            return CrtSweepAnalysis(
                symbol = symbol,
                currentPrice = currentPrice,
                anchorTimeframeCode = tfCode,
                direction = CrtDirection.NONE,
                status = CrtSetupStatus.NO_SETUP,
                c1TimestampMs = c1.timestampMs,
                c1High = c1.high,
                c1Low = c1.low,
                c1Equilibrium = equilibrium,
                c1RangePct = c1RangePct,
                reasonsAgainst = listOf("$tfCode C1 range (${"%.2f".format(c1RangePct)}%) is too narrow relative to ATR.")
            )
        }

        // Case 1: Decisive breakout close outside C1 range -> NOT a CRT sweep
        if ((sweptLow && closedBelowLow) || (sweptHigh && closedAboveHigh)) {
            return CrtSweepAnalysis(
                symbol = symbol,
                currentPrice = currentPrice,
                anchorTimeframeCode = tfCode,
                direction = CrtDirection.NONE,
                status = CrtSetupStatus.INVALIDATED,
                c1TimestampMs = c1.timestampMs,
                c1High = c1.high,
                c1Low = c1.low,
                c1Equilibrium = equilibrium,
                c1RangePct = c1RangePct,
                c2TimestampMs = c2.timestampMs,
                c2ClosePrice = c2.close,
                reasonsAgainst = listOf("$tfCode C2 closed outside C1 range (breakout continuation, not a CRT sweep).")
            )
        }

        // Case 2: Double-sided outside bar sweeping both extremes with equal noise -> skip (low-clarity chop)
        if (sweptLow && sweptHigh) {
            return CrtSweepAnalysis(
                symbol = symbol,
                currentPrice = currentPrice,
                anchorTimeframeCode = tfCode,
                direction = CrtDirection.NONE,
                status = CrtSetupStatus.NO_SETUP,
                c1TimestampMs = c1.timestampMs,
                c1High = c1.high,
                c1Low = c1.low,
                c1Equilibrium = equilibrium,
                c1RangePct = c1RangePct,
                c2TimestampMs = c2.timestampMs,
                c2ClosePrice = c2.close,
                reasonsAgainst = listOf("$tfCode C2 swept both High & Low (indecisive outside bar — skipped).")
            )
        }

        val isBullishSweep = sweptLow && closedInside
        val isBearishSweep = sweptHigh && closedInside

        if (!isBullishSweep && !isBearishSweep) {
            return CrtSweepAnalysis(
                symbol = symbol,
                currentPrice = currentPrice,
                anchorTimeframeCode = tfCode,
                direction = CrtDirection.NONE,
                status = CrtSetupStatus.NO_SETUP,
                c1TimestampMs = c1.timestampMs,
                c1High = c1.high,
                c1Low = c1.low,
                c1Equilibrium = equilibrium,
                c1RangePct = c1RangePct,
                reasonsAgainst = listOf("Waiting for $tfCode C2 to sweep C1 High/Low and close back inside range.")
            )
        }

        val isBull = isBullishSweep
        val sweepExtreme = if (isBull) c2.low else c2.high
        val penetrationPct = if (isBull) {
            ((c1.low - c2.low) / currentPrice) * 100.0
        } else {
            ((c2.high - c1.high) / currentPrice) * 100.0
        }

        // Ensure C3 expansion (or live price) hasn't invalidated C2's sweep extreme
        if (isBull) {
            if ((c3 != null && c3.close < c2.low) || currentPrice < c2.low - atr * 0.15) {
                return CrtSweepAnalysis(
                    symbol = symbol,
                    currentPrice = currentPrice,
                    anchorTimeframeCode = tfCode,
                    direction = CrtDirection.NONE,
                    status = CrtSetupStatus.INVALIDATED,
                    c1TimestampMs = c1.timestampMs,
                    c1High = c1.high,
                    c1Low = c1.low,
                    c1Equilibrium = equilibrium,
                    c1RangePct = c1RangePct,
                    c2TimestampMs = c2.timestampMs,
                    c2SweepExtreme = sweepExtreme,
                    c2ClosePrice = c2.close,
                    sweepPenetrationPct = penetrationPct,
                    isC3ExpansionPhase = c3 != null,
                    reasonsAgainst = listOf("Bullish CRT sweep low was broken after C2 — setup invalidated.")
                )
            }
            // Also skip if price already finished the entire move to C1 High (too late to chase!)
            if (currentPrice >= c1.high - atr * 0.15) {
                return CrtSweepAnalysis(
                    symbol = symbol,
                    currentPrice = currentPrice,
                    anchorTimeframeCode = tfCode,
                    direction = CrtDirection.NONE,
                    status = CrtSetupStatus.NO_SETUP,
                    c1TimestampMs = c1.timestampMs,
                    c1High = c1.high,
                    c1Low = c1.low,
                    c1Equilibrium = equilibrium,
                    c1RangePct = c1RangePct,
                    reasonsAgainst = listOf("CRT expansion already reached C1 High — avoid chasing exhausted move.")
                )
            }
        } else {
            if ((c3 != null && c3.close > c2.high) || currentPrice > c2.high + atr * 0.15) {
                return CrtSweepAnalysis(
                    symbol = symbol,
                    currentPrice = currentPrice,
                    anchorTimeframeCode = tfCode,
                    direction = CrtDirection.NONE,
                    status = CrtSetupStatus.INVALIDATED,
                    c1TimestampMs = c1.timestampMs,
                    c1High = c1.high,
                    c1Low = c1.low,
                    c1Equilibrium = equilibrium,
                    c1RangePct = c1RangePct,
                    c2TimestampMs = c2.timestampMs,
                    c2SweepExtreme = sweepExtreme,
                    c2ClosePrice = c2.close,
                    sweepPenetrationPct = penetrationPct,
                    isC3ExpansionPhase = c3 != null,
                    reasonsAgainst = listOf("Bearish CRT sweep high was broken after C2 — setup invalidated.")
                )
            }
            if (currentPrice <= c1.low + atr * 0.15) {
                return CrtSweepAnalysis(
                    symbol = symbol,
                    currentPrice = currentPrice,
                    anchorTimeframeCode = tfCode,
                    direction = CrtDirection.NONE,
                    status = CrtSetupStatus.NO_SETUP,
                    c1TimestampMs = c1.timestampMs,
                    c1High = c1.high,
                    c1Low = c1.low,
                    c1Equilibrium = equilibrium,
                    c1RangePct = c1RangePct,
                    reasonsAgainst = listOf("CRT expansion already reached C1 Low — avoid chasing exhausted move.")
                )
            }
        }

        // Check LTF confirmation: FVG + MSS/CHoCH since C2 start
        val fvgCheck = detectLtfFvg(isBull, c2.timestampMs, ltfSnap, secondaryLtf)
        val mssCheck = detectLtfMss(isBull, c2.timestampMs, ltfSnap, secondaryLtf)

        // Risk-Reward geometry from C2 sweep tip to C1 Equilibrium / Opposite Extreme
        val minRiskDist = max(atr * 0.55, currentPrice * 0.008)
        val maxRiskDist = min(atr * 2.8, currentPrice * 0.06).coerceAtLeast(minRiskDist)

        val invalidation: Double
        val tp1: Double
        val tp2: Double
        if (isBull) {
            val rawSl = sweepExtreme - atr * 0.22
            val riskDist = (currentPrice - rawSl).coerceIn(minRiskDist, maxRiskDist)
            invalidation = currentPrice - riskDist
            tp1 = if (equilibrium > currentPrice + riskDist * 1.15) equilibrium else (currentPrice + riskDist * 1.50)
            tp2 = if (c1.high > tp1 * 1.003 && c1.high <= currentPrice + riskDist * 3.5) c1.high else (currentPrice + riskDist * 2.45)
        } else {
            val rawSl = sweepExtreme + atr * 0.22
            val riskDist = (rawSl - currentPrice).coerceIn(minRiskDist, maxRiskDist)
            invalidation = currentPrice + riskDist
            tp1 = if (equilibrium < currentPrice - riskDist * 1.15) equilibrium else (currentPrice - riskDist * 1.50)
            tp2 = if (c1.low < tp1 * 0.997 && c1.low >= currentPrice - riskDist * 3.5) c1.low else (currentPrice - riskDist * 2.45)
        }

        val risk = abs(currentPrice - invalidation)
        val reward = abs(tp1 - currentPrice)
        val rr = if (risk > 1e-9) reward / risk else 0.0

        val hasLtfConfirm = fvgCheck.first || mssCheck.first
        val status = when {
            isBull && hasLtfConfirm -> CrtSetupStatus.CONFIRMED_BULLISH
            !isBull && hasLtfConfirm -> CrtSetupStatus.CONFIRMED_BEARISH
            isBull -> CrtSetupStatus.SWEEP_BULLISH
            else -> CrtSetupStatus.SWEEP_BEARISH
        }

        reasonsFor.add(
            "$tfCode C2 swept ${if (isBull) "below C1 Low" else "above C1 High"} by ${"%.2f".format(penetrationPct)}% and closed back inside range."
        )
        if (c3 != null) reasonsFor.add("Active C3 distribution / expansion candle following manipulation.")
        if (fvgCheck.first) reasonsFor.add(fvgCheck.second) else reasonsAgainst.add("No post-sweep LTF Fair Value Gap (FVG) yet.")
        if (mssCheck.first) reasonsFor.add(mssCheck.second) else reasonsAgainst.add("No post-sweep LTF Market Structure Shift (MSS/CHoCH) yet.")
        if (rr < 1.5) reasonsAgainst.add("CRT R:R (${"%.2f".format(rr)}:1) is below 1.5:1 threshold.")

        val score = (
            45 +
                (if (tfCode == "4H") 15 else 8) +
                (if (fvgCheck.first) 18 else 0) +
                (if (mssCheck.first) 18 else 0) +
                (if (rr >= 1.5) 8 else 0)
            ).coerceIn(10, 100)

        return CrtSweepAnalysis(
            symbol = symbol,
            currentPrice = currentPrice,
            anchorTimeframeCode = tfCode,
            direction = if (isBull) CrtDirection.BULLISH else CrtDirection.BEARISH,
            status = status,
            c1TimestampMs = c1.timestampMs,
            c1High = c1.high,
            c1Low = c1.low,
            c1Equilibrium = equilibrium,
            c1RangePct = c1RangePct,
            c2TimestampMs = c2.timestampMs,
            c2SweepExtreme = sweepExtreme,
            c2ClosePrice = c2.close,
            sweepPenetrationPct = penetrationPct,
            isC3ExpansionPhase = c3 != null,
            hasFvgConfirmation = fvgCheck.first,
            hasMssConfirmation = mssCheck.first,
            fvgSummary = fvgCheck.second,
            mssSummary = mssCheck.second,
            invalidationLevel = invalidation,
            target1Equilibrium = tp1,
            target2OppositeExtreme = tp2,
            estimatedRiskReward = rr,
            confluenceScore = score,
            reasonsSupporting = reasonsFor,
            reasonsAgainst = reasonsAgainst
        )
    }

    /**
     * Checks recent 3-candle sequences on 15M (or fallback 1H) since C2 began for a directional FVG imbalance.
     */
    private fun detectLtfFvg(
        isBull: Boolean,
        sinceMs: Long,
        primaryLtf: TimeframeIndicatorSnapshot?,
        secondaryLtf: TimeframeIndicatorSnapshot?
    ): Pair<Boolean, String> {
        val snaps = listOfNotNull(primaryLtf, secondaryLtf)
        for (snap in snaps) {
            val bars = snap.closedCandles
            if (bars.size < 4) continue
            val startIdx = max(2, bars.size - 16)
            for (i in bars.lastIndex downTo startIdx) {
                val b1 = bars[i - 2]
                val b2 = bars[i - 1]
                val b3 = bars[i]
                if (b2.timestampMs < sinceMs) break
                if (isBull) {
                    val gap = b3.low - b1.high
                    if (gap > b2.close * 0.0008 && b2.close > b2.open) {
                        return true to "${snap.timeframe.code} Bullish FVG confirmed after sweep"
                    }
                } else {
                    val gap = b1.low - b3.high
                    if (gap > b2.close * 0.0008 && b2.close < b2.open) {
                        return true to "${snap.timeframe.code} Bearish FVG confirmed after sweep"
                    }
                }
            }
        }
        return false to "No displacement FVG"
    }

    private fun detectLtfMss(
        isBull: Boolean,
        sinceMs: Long,
        primaryLtf: TimeframeIndicatorSnapshot?,
        secondaryLtf: TimeframeIndicatorSnapshot?
    ): Pair<Boolean, String> {
        val snaps = listOfNotNull(primaryLtf, secondaryLtf)
        for (snap in snaps) {
            val matched = snap.structure.events.lastOrNull { ev ->
                ev.timestampMs >= sinceMs && (
                    (isBull && (ev.type == StructureEventType.BULLISH_CHOCH || ev.type == StructureEventType.BULLISH_BOS || ev.type == StructureEventType.BULLISH_SWEEP)) ||
                        (!isBull && (ev.type == StructureEventType.BEARISH_CHOCH || ev.type == StructureEventType.BEARISH_BOS || ev.type == StructureEventType.BEARISH_SWEEP))
                    )
            }
            if (matched != null) {
                return true to "${snap.timeframe.code} ${matched.type.name.replace('_', ' ')} confirmed"
            }
        }
        return false to "No LTF MSS/CHoCH"
    }

    private fun emptyResult(
        symbol: String,
        currentPrice: Double,
        tfCode: String,
        reason: String
    ): CrtSweepAnalysis = CrtSweepAnalysis(
        symbol = symbol,
        currentPrice = currentPrice,
        anchorTimeframeCode = tfCode,
        direction = CrtDirection.NONE,
        status = CrtSetupStatus.NO_SETUP,
        reasonsAgainst = listOf(reason)
    )
}
