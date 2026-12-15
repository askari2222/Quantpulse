package com.example.indicators

import com.example.data.model.Candle
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class PivotType { HIGH, LOW }

enum class PivotLabel(val code: String) {
    HH("HH"), HL("HL"), LH("LH"), LL("LL"), INIT("PIVOT")
}

data class ConfirmedPivot(
    val pivotIndex: Int,
    val confirmedAtIndex: Int,
    val timestampMs: Long,
    val price: Double,
    val type: PivotType,
    val label: PivotLabel
)

enum class StructureEventType(val label: String, val isBullish: Boolean) {
    BULLISH_BOS("Bullish BOS", true),
    BEARISH_BOS("Bearish BOS", false),
    BULLISH_CHOCH("Bullish CHoCH", true),
    BEARISH_CHOCH("Bearish CHoCH", false),
    BULLISH_SWEEP("Bullish Liquidity Sweep", true),
    BEARISH_SWEEP("Bearish Liquidity Sweep", false)
}

data class StructureEvent(
    val barIndex: Int,
    val timestampMs: Long,
    val type: StructureEventType,
    val levelPrice: Double
)

data class PriceZone(
    val lowerPrice: Double,
    val upperPrice: Double,
    val centerPrice: Double,
    val isSupport: Boolean,
    val touches: Int
)

enum class StructureBias(val label: String) {
    BULLISH("Bullish Structure"),
    BEARISH("Bearish Structure"),
    RANGING("Ranging / Mixed")
}

data class MarketStructureSnapshot(
    val bias: StructureBias,
    val pivots: List<ConfirmedPivot>,
    val events: List<StructureEvent>,
    val supportZones: List<PriceZone>,
    val resistanceZones: List<PriceZone>,
    val lastBosType: StructureEventType?,
    val lastChochType: StructureEventType?,
    val recentLiquiditySweep: StructureEvent?,
    val causalBiasByBar: List<Int> // +1 bullish, -1 bearish, 0 neutral at each bar t (no lookahead!)
)

/**
 * Market structure engine with strict pivot confirmation delay (pivot at index p is
 * only visible once p + rightBars has closed) to eliminate lookahead bias.
 */
object MarketStructureEngine {

    fun analyze(
        candles: List<Candle>,
        atrSeries: List<Double>,
        leftBars: Int = 3,
        rightBars: Int = 3
    ): MarketStructureSnapshot {
        val n = candles.size
        if (n < leftBars + rightBars + 3) {
            return MarketStructureSnapshot(
                bias = StructureBias.RANGING,
                pivots = emptyList(),
                events = emptyList(),
                supportZones = emptyList(),
                resistanceZones = emptyList(),
                lastBosType = null,
                lastChochType = null,
                recentLiquiditySweep = null,
                causalBiasByBar = List(n) { 0 }
            )
        }

        val confirmedPivots = mutableListOf<ConfirmedPivot>()
        val events = mutableListOf<StructureEvent>()
        val causalBias = MutableList(n) { 0 }

        var prevSwingHigh: ConfirmedPivot? = null
        var prevSwingLow: ConfirmedPivot? = null
        var currentTrend = 0 // +1 uptrend, -1 downtrend, 0 unknown
        var lastBrokenHighIdx = -1
        var lastBrokenLowIdx = -1

        for (t in 0 until n) {
            // 1. Check if a pivot at p = t - rightBars becomes CONFIRMED at closed bar t
            val p = t - rightBars
            if (p >= leftBars) {
                var isSwingHigh = true
                var isSwingLow = true
                val pHigh = candles[p].high
                val pLow = candles[p].low

                for (k in (p - leftBars) until p) {
                    if (candles[k].high >= pHigh) isSwingHigh = false
                    if (candles[k].low <= pLow) isSwingLow = false
                }
                for (k in (p + 1)..t) {
                    if (candles[k].high > pHigh) isSwingHigh = false
                    if (candles[k].low < pLow) isSwingLow = false
                }

                if (isSwingHigh) {
                    val label = when {
                        prevSwingHigh == null -> PivotLabel.INIT
                        pHigh > prevSwingHigh.price -> PivotLabel.HH
                        else -> PivotLabel.LH
                    }
                    val pivot = ConfirmedPivot(
                        pivotIndex = p,
                        confirmedAtIndex = t,
                        timestampMs = candles[p].timestampMs,
                        price = pHigh,
                        type = PivotType.HIGH,
                        label = label
                    )
                    confirmedPivots.add(pivot)
                    prevSwingHigh = pivot
                }

                if (isSwingLow) {
                    val label = when {
                        prevSwingLow == null -> PivotLabel.INIT
                        pLow > prevSwingLow.price -> PivotLabel.HL
                        else -> PivotLabel.LL
                    }
                    val pivot = ConfirmedPivot(
                        pivotIndex = p,
                        confirmedAtIndex = t,
                        timestampMs = candles[p].timestampMs,
                        price = pLow,
                        type = PivotType.LOW,
                        label = label
                    )
                    confirmedPivots.add(pivot)
                    prevSwingLow = pivot
                }
            }

            // 2. Evaluate structural breaks & sweeps at closed bar t against ALREADY confirmed pivots
            val bar = candles[t]
            val highRef = prevSwingHigh
            if (highRef != null && highRef.pivotIndex != lastBrokenHighIdx) {
                if (bar.close > highRef.price) {
                    val eventType = if (currentTrend == -1) {
                        StructureEventType.BULLISH_CHOCH
                    } else {
                        StructureEventType.BULLISH_BOS
                    }
                    events.add(StructureEvent(t, bar.timestampMs, eventType, highRef.price))
                    currentTrend = 1
                    lastBrokenHighIdx = highRef.pivotIndex
                } else if (bar.high > highRef.price && bar.close < highRef.price) {
                    events.add(
                        StructureEvent(t, bar.timestampMs, StructureEventType.BEARISH_SWEEP, highRef.price)
                    )
                }
            }

            val lowRef = prevSwingLow
            if (lowRef != null && lowRef.pivotIndex != lastBrokenLowIdx) {
                if (bar.close < lowRef.price) {
                    val eventType = if (currentTrend == 1) {
                        StructureEventType.BEARISH_CHOCH
                    } else {
                        StructureEventType.BEARISH_BOS
                    }
                    events.add(StructureEvent(t, bar.timestampMs, eventType, lowRef.price))
                    currentTrend = -1
                    lastBrokenLowIdx = lowRef.pivotIndex
                } else if (bar.low < lowRef.price && bar.close > lowRef.price) {
                    events.add(
                        StructureEvent(t, bar.timestampMs, StructureEventType.BULLISH_SWEEP, lowRef.price)
                    )
                }
            }

            // Infer HH+HL / LH+LL bias if no explicit BOS yet
            if (currentTrend == 0 && prevSwingHigh != null && prevSwingLow != null) {
                currentTrend = when {
                    prevSwingHigh.label == PivotLabel.HH && prevSwingLow.label == PivotLabel.HL -> 1
                    prevSwingHigh.label == PivotLabel.LH && prevSwingLow.label == PivotLabel.LL -> -1
                    else -> 0
                }
            }
            causalBias[t] = currentTrend
        }

        val currentPrice = candles.last().close
        val latestAtr = atrSeries.lastOrNull()?.takeIf { it > 0.0 } ?: (currentPrice * 0.01)
        val zoneTolerance = max(latestAtr * 0.65, currentPrice * 0.004)

        val supportZones = clusterZones(
            pivots = confirmedPivots.filter { it.type == PivotType.LOW && it.price <= currentPrice * 1.02 },
            tolerance = zoneTolerance,
            isSupport = true
        )
        val resistanceZones = clusterZones(
            pivots = confirmedPivots.filter { it.type == PivotType.HIGH && it.price >= currentPrice * 0.98 },
            tolerance = zoneTolerance,
            isSupport = false
        )

        val finalBias = when (causalBias.lastOrNull() ?: 0) {
            1 -> StructureBias.BULLISH
            -1 -> StructureBias.BEARISH
            else -> StructureBias.RANGING
        }

        val lastBos = events.lastOrNull {
            it.type == StructureEventType.BULLISH_BOS || it.type == StructureEventType.BEARISH_BOS
        }?.type
        val lastChoch = events.lastOrNull {
            it.type == StructureEventType.BULLISH_CHOCH || it.type == StructureEventType.BEARISH_CHOCH
        }?.type
        val recentSweep = events.lastOrNull {
            (it.type == StructureEventType.BULLISH_SWEEP || it.type == StructureEventType.BEARISH_SWEEP) &&
                it.barIndex >= n - 12
        }

        return MarketStructureSnapshot(
            bias = finalBias,
            pivots = confirmedPivots,
            events = events,
            supportZones = supportZones,
            resistanceZones = resistanceZones,
            lastBosType = lastBos,
            lastChochType = lastChoch,
            recentLiquiditySweep = recentSweep,
            causalBiasByBar = causalBias
        )
    }

    private fun clusterZones(
        pivots: List<ConfirmedPivot>,
        tolerance: Double,
        isSupport: Boolean
    ): List<PriceZone> {
        if (pivots.isEmpty()) return emptyList()
        val recent = pivots.takeLast(18).sortedBy { it.price }
        val clusters = mutableListOf<MutableList<Double>>()
        for (p in recent) {
            val match = clusters.firstOrNull { cluster ->
                abs(cluster.average() - p.price) <= tolerance
            }
            if (match != null) {
                match.add(p.price)
            } else {
                clusters.add(mutableListOf(p.price))
            }
        }
        return clusters.map { prices ->
            val center = prices.average()
            val halfPad = tolerance * 0.35
            PriceZone(
                lowerPrice = min(prices.min(), center - halfPad),
                upperPrice = max(prices.max(), center + halfPad),
                centerPrice = center,
                isSupport = isSupport,
                touches = prices.size
            )
        }.sortedByDescending { it.touches }.take(3)
    }
}
