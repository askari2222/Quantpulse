package com.example.analysis

import com.example.data.model.Candle
import com.example.indicators.StructureEventType
import com.example.indicators.TimeframeIndicatorSnapshot
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class WickZoneType(val label: String) {
    DEMAND("DEMAND WICK CLUSTER"),
    SUPPLY("SUPPLY WICK CLUSTER")
}

enum class WickSignalType(val label: String, val shortCode: String) {
    BUY("BUY SIGNAL", "BUY"),
    SELL("SELL SIGNAL", "SELL"),
    NONE("NO SIGNAL", "WAIT")
}

enum class WickSetupStatus(val label: String, val code: String) {
    BUY_SIGNAL("BUY SIGNAL (Sweep & Reclaim)", "BUY"),
    SELL_SIGNAL("SELL SIGNAL (Sweep & Reject)", "SELL"),
    SWEEPING_ZONE("SWEEPING CLUSTER (Awaiting Reclaim)", "SWEEP"),
    IN_ZONE("TESTING WICK CLUSTER", "TEST"),
    APPROACHING_ZONE("APPROACHING WICK CLUSTER", "NEAR"),
    NO_SETUP("NO ACTIVE CLUSTER", "NONE")
}

data class WickClusterZone(
    val type: WickZoneType,
    val zoneLow: Double,
    val zoneHigh: Double,
    val midpoint: Double,
    val wickCount: Int,
    val clusterStrength: Int,
    val avgRelativeVolume: Double,
    val firstTouchTimestampMs: Long,
    val lastTouchTimestampMs: Long,
    val lastTouchBarIndex: Int,
    val hasHtfConfluence: Boolean = false
)

data class WickClusterAnalysis(
    val symbol: String,
    val currentPrice: Double,
    val anchorTimeframeCode: String,
    val signal: WickSignalType,
    val status: WickSetupStatus,
    val activeZone: WickClusterZone? = null,
    val demandZones: List<WickClusterZone> = emptyList(),
    val supplyZones: List<WickClusterZone> = emptyList(),
    val nearestDemandZone: WickClusterZone? = null,
    val nearestSupplyZone: WickClusterZone? = null,
    val sweepTimestampMs: Long? = null,
    val sweepExtremePrice: Double? = null,
    val signalTimestampMs: Long? = null,
    val signalPrice: Double? = null,
    val distanceToActiveZonePct: Double? = null,
    val invalidationLevel: Double? = null,
    val target1Price: Double? = null,
    val target2Price: Double? = null,
    val estimatedRiskReward: Double? = null,
    val clusterConfidenceScore: Int = 0,
    val confirmation1h: String = "Pending",
    val confirmation15m: String = "Pending",
    val confirmation1hOk: Boolean = false,
    val confirmation15mOk: Boolean = false,
    val reasonsSupporting: List<String> = emptyList(),
    val reasonsAgainst: List<String> = emptyList()
)

private data class WickSample(
    val barIndex: Int,
    val timestampMs: Long,
    val low: Double,
    val high: Double,
    val wickRatio: Double,
    val rvol: Double
)

/**
 * Causal implementation of Wick Cluster Zones + Buy/Sell Signals (Liquidity Sweep & Reclaim):
 * 1. Extracts significant upper & lower candle wicks from closed 1H candles (with 4H confluence).
 * 2. Clusters overlapping/adjacent wicks into high-density Demand (lower wicks) & Supply (upper wicks) zones.
 * 3. Invalidates zones once price closes decisively beyond the cluster boundary without immediate reclaim.
 * 4. Triggers BUY on Demand Wick Cluster sweep + bullish reclaim/rejection close on 15M/1H,
 *    and SELL on Supply Wick Cluster sweep + bearish rejection/reclaim back below on 15M/1H,
 *    while guarding against entering directly into an opposing nearby Wick Cluster.
 */
object WickClusterEngine {

    fun analyze(
        symbol: String,
        currentPrice: Double,
        snap4h: TimeframeIndicatorSnapshot?,
        snap1h: TimeframeIndicatorSnapshot?,
        snap15m: TimeframeIndicatorSnapshot?
    ): WickClusterAnalysis {
        val anchor = when {
            snap1h != null && snap1h.closedCandles.size >= 35 -> snap1h
            snap4h != null && snap4h.closedCandles.size >= 25 -> snap4h
            else -> snap15m ?: snap1h ?: snap4h
        }

        if (anchor == null || anchor.closedCandles.size < 20 || currentPrice <= 0.0) {
            return WickClusterAnalysis(
                symbol = symbol,
                currentPrice = currentPrice,
                anchorTimeframeCode = anchor?.timeframe?.code ?: "--",
                signal = WickSignalType.NONE,
                status = WickSetupStatus.NO_SETUP,
                reasonsAgainst = listOf("Insufficient closed candles (need >= 20) to cluster wicks.")
            )
        }

        val candles = anchor.closedCandles
        val atrSeries = anchor.atr14
        val atrCur = anchor.currentAtr.coerceIn(currentPrice * 0.003, currentPrice * 0.05)

        // Build 4H reference wick bands for HTF confluence
        val htfDemandBands = mutableListOf<Pair<Double, Double>>()
        val htfSupplyBands = mutableListOf<Pair<Double, Double>>()
        if (snap4h != null && snap4h.closedCandles.size >= 15) {
            val c4 = snap4h.closedCandles
            val start4 = max(0, c4.size - 72)
            for (k in start4 until c4.size) {
                val b = c4[k]
                val r = (b.high - b.low).coerceAtLeast(1e-9)
                val atr4 = snap4h.atr14.getOrNull(k)?.takeIf { it > 0.0 } ?: atrCur
                val lw = min(b.open, b.close) - b.low
                val uw = b.high - max(b.open, b.close)
                if (lw >= r * 0.30 && lw >= atr4 * 0.25) {
                    htfDemandBands.add(b.low to min(b.open, b.close))
                }
                if (uw >= r * 0.30 && uw >= atr4 * 0.25) {
                    htfSupplyBands.add(max(b.open, b.close) to b.high)
                }
            }
        }

        // Cluster wicks strictly across pre-existing bars (excluding the latest 2 bars where sweep/reclaim happens)
        val clusterEndIdx = (candles.lastIndex - 2).coerceAtLeast(15)
        val scanStart = max(0, clusterEndIdx - 150)
        val demandSamples = mutableListOf<WickSample>()
        val supplySamples = mutableListOf<WickSample>()

        for (i in scanStart..clusterEndIdx) {
            val c = candles[i]
            val range = (c.high - c.low).coerceAtLeast(1e-9)
            val atr = atrSeries.getOrNull(i)?.takeIf { it > 0.0 } ?: atrCur
            val rvol = anchor.volume.relativeVolume.getOrNull(i) ?: 1.0

            val bodyLow = min(c.open, c.close)
            val bodyHigh = max(c.open, c.close)
            val lowerWick = (bodyLow - c.low).coerceAtLeast(0.0)
            val upperWick = (c.high - bodyHigh).coerceAtLeast(0.0)

            if (lowerWick >= range * 0.34 && lowerWick >= atr * 0.38) {
                demandSamples.add(
                    WickSample(
                        barIndex = i,
                        timestampMs = c.timestampMs,
                        low = c.low,
                        high = min(bodyLow, c.low + atr * 0.85),
                        wickRatio = lowerWick / range,
                        rvol = rvol
                    )
                )
            }
            if (upperWick >= range * 0.34 && upperWick >= atr * 0.38) {
                supplySamples.add(
                    WickSample(
                        barIndex = i,
                        timestampMs = c.timestampMs,
                        low = max(bodyHigh, c.high - atr * 0.85),
                        high = c.high,
                        wickRatio = upperWick / range,
                        rvol = rvol
                    )
                )
            }
        }

        val clusterTol = (atrCur * 0.65).coerceIn(currentPrice * 0.0025, currentPrice * 0.022)
        val demandZones = buildClusterZones(
            samples = demandSamples,
            type = WickZoneType.DEMAND,
            candles = candles,
            atrCur = atrCur,
            clusterTol = clusterTol,
            htfBands = htfDemandBands,
            currentPrice = currentPrice
        )
        val supplyZones = buildClusterZones(
            samples = supplySamples,
            type = WickZoneType.SUPPLY,
            candles = candles,
            atrCur = atrCur,
            clusterTol = clusterTol,
            htfBands = htfSupplyBands,
            currentPrice = currentPrice
        )

        // Nearest Demand zone below/around currentPrice, and nearest Supply zone above/around currentPrice
        val nearestDemand = demandZones
            .filter { it.zoneLow <= currentPrice + atrCur * 1.1 }
            .minByOrNull { abs(currentPrice - it.midpoint) }
            ?: demandZones.maxByOrNull { it.zoneHigh }

        val nearestSupply = supplyZones
            .filter { it.zoneHigh >= currentPrice - atrCur * 1.1 }
            .minByOrNull { abs(it.midpoint - currentPrice) }
            ?: supplyZones.minByOrNull { it.zoneLow }

        if (demandZones.isEmpty() && supplyZones.isEmpty()) {
            return WickClusterAnalysis(
                symbol = symbol,
                currentPrice = currentPrice,
                anchorTimeframeCode = anchor.timeframe.code,
                signal = WickSignalType.NONE,
                status = WickSetupStatus.NO_SETUP,
                reasonsAgainst = listOf("No active multi-wick Demand or Supply cluster zones detected near current price.")
            )
        }

        // Evaluate BUY (Demand sweep & reclaim) and SELL (Supply sweep & reject) candidates
        val buyEval = nearestDemand?.let { dZone ->
            evaluateZoneReaction(
                zone = dZone,
                opposingZone = nearestSupply,
                candlesAnchor = candles,
                snapAnchor = anchor,
                snap15m = snap15m,
                atrCur = atrCur,
                currentPrice = currentPrice
            )
        }
        val sellEval = nearestSupply?.let { sZone ->
            evaluateZoneReaction(
                zone = sZone,
                opposingZone = nearestDemand,
                candlesAnchor = candles,
                snapAnchor = anchor,
                snap15m = snap15m,
                atrCur = atrCur,
                currentPrice = currentPrice
            )
        }

        val chosen = listOfNotNull(buyEval, sellEval).maxWithOrNull(
            compareBy<ZoneReactionEval> { it.priority }
                .thenBy { it.zone.clusterStrength }
                .thenByDescending { it.distancePct }
        )

        if (chosen == null) {
            return WickClusterAnalysis(
                symbol = symbol,
                currentPrice = currentPrice,
                anchorTimeframeCode = anchor.timeframe.code,
                signal = WickSignalType.NONE,
                status = WickSetupStatus.NO_SETUP,
                demandZones = demandZones,
                supplyZones = supplyZones,
                nearestDemandZone = nearestDemand,
                nearestSupplyZone = nearestSupply
            )
        }

        return WickClusterAnalysis(
            symbol = symbol,
            currentPrice = currentPrice,
            anchorTimeframeCode = anchor.timeframe.code,
            signal = chosen.signal,
            status = chosen.status,
            activeZone = chosen.zone,
            demandZones = demandZones,
            supplyZones = supplyZones,
            nearestDemandZone = nearestDemand,
            nearestSupplyZone = nearestSupply,
            sweepTimestampMs = chosen.sweepTs,
            sweepExtremePrice = chosen.sweepExtreme,
            signalTimestampMs = chosen.signalTs,
            signalPrice = chosen.signalPrice,
            distanceToActiveZonePct = chosen.distancePct,
            invalidationLevel = chosen.invalidation,
            target1Price = chosen.tp1,
            target2Price = chosen.tp2,
            estimatedRiskReward = chosen.rr,
            clusterConfidenceScore = chosen.confidence,
            confirmation1h = chosen.confAnchor,
            confirmation15m = chosen.conf15m,
            confirmation1hOk = chosen.confAnchorOk,
            confirmation15mOk = chosen.conf15mOk,
            reasonsSupporting = chosen.reasonsFor,
            reasonsAgainst = chosen.reasonsAgainst
        )
    }

    private fun buildClusterZones(
        samples: List<WickSample>,
        type: WickZoneType,
        candles: List<Candle>,
        atrCur: Double,
        clusterTol: Double,
        htfBands: List<Pair<Double, Double>>,
        currentPrice: Double
    ): List<WickClusterZone> {
        if (samples.size < 2) return emptyList()
        val sorted = samples.sortedBy { (it.low + it.high) * 0.5 }
        val groups = mutableListOf<MutableList<WickSample>>()

        for (s in sorted) {
            val mid = (s.low + s.high) * 0.5
            val lastGroup = groups.lastOrNull()
            if (lastGroup == null) {
                groups.add(mutableListOf(s))
            } else {
                val grpLow = lastGroup.minOf { it.low }
                val grpHigh = lastGroup.maxOf { it.high }
                val grpMid = (grpLow + grpHigh) * 0.5
                val spanAfterAdd = max(grpHigh, s.high) - min(grpLow, s.low)
                if ((abs(mid - grpMid) <= clusterTol || (s.low <= grpHigh + clusterTol * 0.35 && s.high >= grpLow - clusterTol * 0.35)) &&
                    spanAfterAdd <= atrCur * 1.65
                ) {
                    lastGroup.add(s)
                } else {
                    groups.add(mutableListOf(s))
                }
            }
        }

        val maxBandWidth = (atrCur * 1.25).coerceAtLeast(currentPrice * 0.004)
        val zones = mutableListOf<WickClusterZone>()

        for (grp in groups) {
            if (grp.size < 2) continue
            val rawLow = grp.minOf { it.low }
            val rawHigh = grp.maxOf { it.high }
            val zLow: Double
            val zHigh: Double
            if (rawHigh - rawLow > maxBandWidth) {
                if (type == WickZoneType.DEMAND) {
                    zLow = rawLow
                    zHigh = rawLow + maxBandWidth
                } else {
                    zHigh = rawHigh
                    zLow = rawHigh - maxBandWidth
                }
            } else {
                zLow = rawLow
                zHigh = rawHigh
            }
            val mid = (zLow + zHigh) * 0.5
            val lastIdx = grp.maxOf { it.barIndex }
            val firstTs = grp.minOf { it.timestampMs }
            val lastTs = grp.maxOf { it.timestampMs }

            // Check if zone was decisively broken after its last cluster formation wick
            // Allow transient 1-2 bar sweeps below/above if quickly reclaimed!
            var consecutiveBreaks = 0
            var broken = false
            for (k in (lastIdx + 1) until candles.lastIndex) {
                val close = candles[k].close
                val decisiveOut = if (type == WickZoneType.DEMAND) {
                    close < zLow - atrCur * 0.30
                } else {
                    close > zHigh + atrCur * 0.30
                }
                if (decisiveOut) {
                    consecutiveBreaks++
                    if (consecutiveBreaks >= 2) {
                        broken = true
                        break
                    }
                } else {
                    consecutiveBreaks = 0
                }
            }
            // Also broken if currentPrice is already far beyond the cluster (wrong side by > 1.2 ATR)
            if (type == WickZoneType.DEMAND && currentPrice < zLow - atrCur * 1.20) broken = true
            if (type == WickZoneType.SUPPLY && currentPrice > zHigh + atrCur * 1.20) broken = true
            if (broken) continue

            val avgRvol = grp.map { it.rvol }.average()
            val avgRatio = grp.map { it.wickRatio }.average()
            val hasHtf = htfBands.any { (hl, hh) -> zLow <= hh + atrCur * 0.25 && zHigh >= hl - atrCur * 0.25 }

            val recencyBars = (candles.lastIndex - lastIdx).coerceAtLeast(1)
            val recencyPts = when {
                recencyBars <= 24 -> 15
                recencyBars <= 60 -> 10
                else -> 4
            }
            val countPts = min(40, 16 + (grp.size - 2) * 8)
            val volPts = if (avgRvol >= 1.35) 18 else if (avgRvol >= 1.05) 11 else 5
            val wickPts = if (avgRatio >= 0.45) 15 else if (avgRatio >= 0.34) 10 else 6
            val htfPts = if (hasHtf) 12 else 0
            val strength = (countPts + volPts + wickPts + recencyPts + htfPts).coerceIn(25, 100)

            zones.add(
                WickClusterZone(
                    type = type,
                    zoneLow = zLow,
                    zoneHigh = zHigh,
                    midpoint = mid,
                    wickCount = grp.size,
                    clusterStrength = strength,
                    avgRelativeVolume = avgRvol,
                    firstTouchTimestampMs = firstTs,
                    lastTouchTimestampMs = lastTs,
                    lastTouchBarIndex = lastIdx,
                    hasHtfConfluence = hasHtf
                )
            )
        }

        // Keep top 4 strongest & closest zones
        return zones
            .sortedWith(compareBy<WickClusterZone> { abs(currentPrice - it.midpoint) }.thenByDescending { it.clusterStrength })
            .take(4)
    }

    private data class ZoneReactionEval(
        val zone: WickClusterZone,
        val signal: WickSignalType,
        val status: WickSetupStatus,
        val priority: Int,
        val confidence: Int,
        val distancePct: Double,
        val sweepTs: Long?,
        val sweepExtreme: Double?,
        val signalTs: Long?,
        val signalPrice: Double?,
        val invalidation: Double,
        val tp1: Double,
        val tp2: Double,
        val rr: Double,
        val confAnchor: String,
        val conf15m: String,
        val confAnchorOk: Boolean,
        val conf15mOk: Boolean,
        val reasonsFor: List<String>,
        val reasonsAgainst: List<String>
    )

    private fun evaluateZoneReaction(
        zone: WickClusterZone,
        opposingZone: WickClusterZone?,
        candlesAnchor: List<Candle>,
        snapAnchor: TimeframeIndicatorSnapshot,
        snap15m: TimeframeIndicatorSnapshot?,
        atrCur: Double,
        currentPrice: Double
    ): ZoneReactionEval {
        val isDemand = zone.type == WickZoneType.DEMAND
        val distPct = when {
            currentPrice in zone.zoneLow..zone.zoneHigh -> 0.0
            isDemand && currentPrice > zone.zoneHigh -> ((currentPrice - zone.zoneHigh) / currentPrice) * 100.0
            isDemand && currentPrice < zone.zoneLow -> -((zone.zoneLow - currentPrice) / currentPrice) * 100.0
            !isDemand && currentPrice < zone.zoneLow -> ((zone.zoneLow - currentPrice) / currentPrice) * 100.0
            else -> -((currentPrice - zone.zoneHigh) / currentPrice) * 100.0
        }

        // Inspect last 5 closed anchor bars for a sweep / zone touch & reclaim
        val anchorStart = max(zone.lastTouchBarIndex + 1, candlesAnchor.size - 5).coerceAtLeast(0)
        var sweptZone = false
        var touchedZone = false
        var sweepTs: Long? = null
        var sweepExtreme: Double? = null
        var anchorReclaim = false
        var anchorSignalTs: Long? = null
        var anchorSignalPrice: Double? = null

        for (i in anchorStart until candlesAnchor.size) {
            val b = candlesAnchor[i]
            val prev = if (i > 0) candlesAnchor[i - 1] else null
            val range = (b.high - b.low).coerceAtLeast(1e-9)
            val body = abs(b.close - b.open)

            if (isDemand) {
                if (b.low < zone.zoneLow && b.low >= zone.zoneLow - atrCur * 1.15) {
                    sweptZone = true
                    if (sweepExtreme == null || b.low < sweepExtreme) {
                        sweepExtreme = b.low
                        sweepTs = b.timestampMs
                    }
                }
                if (b.low <= zone.zoneHigh + atrCur * 0.15 && b.high >= zone.zoneLow - atrCur * 0.10) {
                    touchedZone = true
                    if (sweepExtreme == null || b.low < sweepExtreme) {
                        sweepExtreme = b.low
                        sweepTs = b.timestampMs
                    }
                }
                val lowerWick = min(b.open, b.close) - b.low
                val bullishClose = b.close > b.open && b.close >= zone.zoneLow
                val rejectionBar = bullishClose && (lowerWick >= body * 0.70 || lowerWick >= range * 0.34 || b.close >= zone.midpoint)
                val bullEngulf = prev != null && bullishClose && prev.close <= prev.open && b.close > prev.open && b.low <= zone.zoneHigh
                if ((sweptZone || touchedZone) && (rejectionBar || bullEngulf) && i >= candlesAnchor.lastIndex - 1) {
                    anchorReclaim = true
                    anchorSignalTs = b.timestampMs
                    anchorSignalPrice = b.close
                }
            } else {
                if (b.high > zone.zoneHigh && b.high <= zone.zoneHigh + atrCur * 1.15) {
                    sweptZone = true
                    if (sweepExtreme == null || b.high > sweepExtreme) {
                        sweepExtreme = b.high
                        sweepTs = b.timestampMs
                    }
                }
                if (b.high >= zone.zoneLow - atrCur * 0.15 && b.low <= zone.zoneHigh + atrCur * 0.10) {
                    touchedZone = true
                    if (sweepExtreme == null || b.high > sweepExtreme) {
                        sweepExtreme = b.high
                        sweepTs = b.timestampMs
                    }
                }
                val upperWick = b.high - max(b.open, b.close)
                val bearishClose = b.close < b.open && b.close <= zone.zoneHigh
                val rejectionBar = bearishClose && (upperWick >= body * 0.70 || upperWick >= range * 0.34 || b.close <= zone.midpoint)
                val bearEngulf = prev != null && bearishClose && prev.close >= prev.open && b.close < prev.open && b.high >= zone.zoneLow
                if ((sweptZone || touchedZone) && (rejectionBar || bearEngulf) && i >= candlesAnchor.lastIndex - 1) {
                    anchorReclaim = true
                    anchorSignalTs = b.timestampMs
                    anchorSignalPrice = b.close
                }
            }
        }

        // Check 15M precision sweep & reclaim/rejection over last 12 bars
        var m15Reclaim = false
        var m15Ts: Long? = null
        var m15Price: Double? = null
        var m15Summary = "15M awaiting zone touch"
        val c15 = snap15m?.closedCandles.orEmpty()
        if (c15.size >= 4) {
            val recent15 = c15.takeLast(12)
            var m15SweepIdx = -1
            for (idx in recent15.indices) {
                val b = recent15[idx]
                if (isDemand && b.low <= zone.zoneHigh + atrCur * 0.15 && b.low >= zone.zoneLow - atrCur * 1.15) {
                    touchedZone = true
                    if (b.low < zone.zoneLow) sweptZone = true
                    if (sweepExtreme == null || b.low < sweepExtreme) {
                        sweepExtreme = b.low
                        sweepTs = b.timestampMs
                    }
                    m15SweepIdx = idx
                } else if (!isDemand && b.high >= zone.zoneLow - atrCur * 0.15 && b.high <= zone.zoneHigh + atrCur * 1.15) {
                    touchedZone = true
                    if (b.high > zone.zoneHigh) sweptZone = true
                    if (sweepExtreme == null || b.high > sweepExtreme) {
                        sweepExtreme = b.high
                        sweepTs = b.timestampMs
                    }
                    m15SweepIdx = idx
                }
            }

            if (m15SweepIdx >= 0) {
                val lastIdx15 = recent15.lastIndex
                for (idx in max(m15SweepIdx, lastIdx15 - 2)..lastIdx15) {
                    val b = recent15[idx]
                    val prev = if (idx > 0) recent15[idx - 1] else null
                    val range = (b.high - b.low).coerceAtLeast(1e-9)
                    val body = abs(b.close - b.open)
                    if (isDemand) {
                        val lowerWick = min(b.open, b.close) - b.low
                        val reclaimed = b.close > b.open && b.close >= zone.zoneLow
                        val strongBar = (lowerWick >= body * 0.70) ||
                            (b.close >= b.low + range * 0.60) ||
                            (prev != null && prev.close <= prev.open && b.close > prev.open)
                        if (reclaimed && strongBar) {
                            m15Reclaim = true
                            m15Ts = b.timestampMs
                            m15Price = b.close
                        }
                    } else {
                        val upperWick = b.high - max(b.open, b.close)
                        val reclaimed = b.close < b.open && b.close <= zone.zoneHigh
                        val strongBar = (upperWick >= body * 0.70) ||
                            (b.close <= b.high - range * 0.60) ||
                            (prev != null && prev.close >= prev.open && b.close < prev.open)
                        if (reclaimed && strongBar) {
                            m15Reclaim = true
                            m15Ts = b.timestampMs
                            m15Price = b.close
                        }
                    }
                }
                val has15mStructure = snap15m!!.structure.events.any { ev ->
                    ev.timestampMs >= (sweepTs ?: 0L) && (
                        (isDemand && (ev.type == StructureEventType.BULLISH_CHOCH || ev.type == StructureEventType.BULLISH_BOS || ev.type == StructureEventType.BULLISH_SWEEP)) ||
                            (!isDemand && (ev.type == StructureEventType.BEARISH_CHOCH || ev.type == StructureEventType.BEARISH_BOS || ev.type == StructureEventType.BEARISH_SWEEP))
                        )
                }
                if (!m15Reclaim && has15mStructure) {
                    val lastB = recent15.last()
                    if ((isDemand && lastB.close > lastB.open && lastB.close >= zone.zoneLow) ||
                        (!isDemand && lastB.close < lastB.open && lastB.close <= zone.zoneHigh)
                    ) {
                        m15Reclaim = true
                        m15Ts = lastB.timestampMs
                        m15Price = lastB.close
                    }
                }
                m15Summary = when {
                    m15Reclaim && has15mStructure -> "Confirmed (15M sweep reclaim + CHoCH/BOS)"
                    m15Reclaim -> "Confirmed (15M rejection / engulfing reclaim)"
                    sweptZone -> "Swept cluster on 15M — awaiting reclaim close"
                    else -> "Inside cluster on 15M — watching reaction"
                }
            }
        }

        // Check if currentPrice is still near/above reclaim (haven't already broken down or runaway too far > 2.2 ATR)
        val withinExecutionWindow = if (isDemand) {
            currentPrice >= zone.zoneLow - atrCur * 0.25 && currentPrice <= zone.zoneHigh + atrCur * 2.2
        } else {
            currentPrice <= zone.zoneHigh + atrCur * 0.25 && currentPrice >= zone.zoneLow - atrCur * 2.2
        }

        val anchorSummary = when {
            anchorReclaim -> "Confirmed (${snapAnchor.timeframe.code} wick rejection / reclaim close)"
            sweptZone -> "${snapAnchor.timeframe.code} swept cluster — awaiting reclaim close"
            touchedZone -> "${snapAnchor.timeframe.code} testing wick cluster"
            else -> "${snapAnchor.timeframe.code} mapped ${zone.wickCount}-wick shelf"
        }

        // Compute FVG/Wick risk bounds strictly bounded [0.8% .. 6.0%]
        val minRiskDist = max(atrCur * 0.80, currentPrice * 0.008)
        val maxRiskDist = min(atrCur * 2.80, currentPrice * 0.06).coerceAtLeast(minRiskDist)

        val invalidation: Double
        val tp1: Double
        val tp2: Double
        if (isDemand) {
            val sweepFloor = min(sweepExtreme ?: zone.zoneLow, zone.zoneLow) - atrCur * 0.38
            val riskDist = (currentPrice - sweepFloor).coerceIn(minRiskDist, maxRiskDist)
            invalidation = currentPrice - riskDist
            val frontRunTp1 = opposingZone?.zoneLow?.minus(atrCur * 0.12)?.takeIf {
                it > currentPrice + riskDist * 1.32 && it <= currentPrice + riskDist * 2.2
            }
            tp1 = frontRunTp1 ?: (currentPrice + riskDist * 1.50)
            val oppTp2 = opposingZone?.midpoint?.takeIf {
                it > tp1 * 1.003 && it <= currentPrice + riskDist * 3.0
            }
            tp2 = oppTp2 ?: (currentPrice + riskDist * 2.45)
        } else {
            val sweepCeil = max(sweepExtreme ?: zone.zoneHigh, zone.zoneHigh) + atrCur * 0.38
            val riskDist = (sweepCeil - currentPrice).coerceIn(minRiskDist, maxRiskDist)
            invalidation = currentPrice + riskDist
            val frontRunTp1 = opposingZone?.zoneHigh?.plus(atrCur * 0.12)?.takeIf {
                it < currentPrice - riskDist * 1.32 && it >= currentPrice - riskDist * 2.2
            }
            tp1 = frontRunTp1 ?: (currentPrice - riskDist * 1.50)
            val oppTp2 = opposingZone?.midpoint?.takeIf {
                it < tp1 * 0.997 && it >= currentPrice - riskDist * 3.0
            }
            tp2 = oppTp2 ?: (currentPrice - riskDist * 2.45)
        }

        val riskPct = abs(currentPrice - invalidation)
        val rewardPct = abs(tp1 - currentPrice)
        val rr = if (riskPct > 1e-9) rewardPct / riskPct else 0.0

        // Clearance guardrail against immediate strong opposing wick cluster
        val opposingTooClose = if (opposingZone != null && opposingZone.clusterStrength >= 50) {
            if (isDemand) {
                opposingZone.zoneLow > currentPrice && (opposingZone.zoneLow - currentPrice) < riskPct * 0.90
            } else {
                opposingZone.zoneHigh < currentPrice && (currentPrice - opposingZone.zoneHigh) < riskPct * 0.90
            }
        } else false

        val confirmedReclaim = (touchedZone || sweptZone) && withinExecutionWindow && (anchorReclaim || m15Reclaim) && !opposingTooClose
        val currentlySweeping = sweptZone && withinExecutionWindow && !confirmedReclaim
        val isNear = abs(distPct) <= ((atrCur / currentPrice) * 165.0).coerceIn(1.0, 4.0)

        val signal = when {
            confirmedReclaim && isDemand -> WickSignalType.BUY
            confirmedReclaim && !isDemand -> WickSignalType.SELL
            else -> WickSignalType.NONE
        }
        val status = when {
            signal == WickSignalType.BUY -> WickSetupStatus.BUY_SIGNAL
            signal == WickSignalType.SELL -> WickSetupStatus.SELL_SIGNAL
            currentlySweeping -> WickSetupStatus.SWEEPING_ZONE
            touchedZone && withinExecutionWindow -> WickSetupStatus.IN_ZONE
            isNear -> WickSetupStatus.APPROACHING_ZONE
            else -> WickSetupStatus.NO_SETUP
        }

        val priority = when (status) {
            WickSetupStatus.BUY_SIGNAL, WickSetupStatus.SELL_SIGNAL -> 500 + zone.clusterStrength
            WickSetupStatus.SWEEPING_ZONE -> 400 + zone.clusterStrength
            WickSetupStatus.IN_ZONE -> 320 + zone.clusterStrength
            WickSetupStatus.APPROACHING_ZONE -> 220 + zone.clusterStrength
            WickSetupStatus.NO_SETUP -> 50
        }

        val reasonsFor = mutableListOf<String>()
        val reasonsAgainst = mutableListOf<String>()

        reasonsFor.add("${zone.wickCount} significant wicks clustered (${"%.2f".format(zone.avgRelativeVolume)}x avg RVOL)${if (zone.hasHtfConfluence) " + 4H HTF overlap" else ""}.")
        if (sweptZone && sweepExtreme != null) {
            reasonsFor.add("Liquidity sweep probed ${if (isDemand) "below" else "above"} cluster to ${formatPriceCompact(sweepExtreme)} before rejecting.")
        } else if (touchedZone) {
            reasonsFor.add("Price tapped ${zone.type.label.lowercase()} and absorbed resting orders.")
        }
        if (anchorReclaim) reasonsFor.add(anchorSummary)
        if (m15Reclaim) reasonsFor.add(m15Summary)

        if (opposingTooClose && opposingZone != null) {
            reasonsAgainst.add("Opposing ${opposingZone.type.label.lowercase()} sits within <1.15R of current price.")
        }
        if (!confirmedReclaim && touchedZone) {
            reasonsAgainst.add("Waiting for crisp ${if (isDemand) "bullish reclaim" else "bearish rejection"} candle close before entry.")
        }
        if (!touchedZone && isNear) {
            reasonsAgainst.add("Price is ${"%.2f".format(abs(distPct))}% from zone — avoid chasing before sweep/test.")
        }

        val confidence = (
            zone.clusterStrength * 0.55 +
                (if (sweptZone) 20.0 else if (touchedZone) 12.0 else 0.0) +
                (if (anchorReclaim) 15.0 else 0.0) +
                (if (m15Reclaim) 15.0 else 0.0) -
                (if (opposingTooClose) 20.0 else 0.0)
            ).toInt().coerceIn(15, 98)

        return ZoneReactionEval(
            zone = zone,
            signal = signal,
            status = status,
            priority = priority,
            confidence = confidence,
            distancePct = distPct,
            sweepTs = sweepTs,
            sweepExtreme = sweepExtreme,
            signalTs = m15Ts ?: anchorSignalTs,
            signalPrice = m15Price ?: anchorSignalPrice,
            invalidation = invalidation,
            tp1 = tp1,
            tp2 = tp2,
            rr = rr,
            confAnchor = anchorSummary,
            conf15m = m15Summary,
            confAnchorOk = anchorReclaim,
            conf15mOk = m15Reclaim,
            reasonsFor = reasonsFor,
            reasonsAgainst = reasonsAgainst
        )
    }

    private fun formatPriceCompact(p: Double): String = when {
        p >= 1000.0 -> "$${"%.2f".format(p)}"
        p >= 1.0 -> "$${"%.4f".format(p)}"
        else -> "$${"%.5f".format(p)}"
    }
}
