package com.example.analysis

import com.example.config.WorkstationSettings
import com.example.data.local.TrackedSignalEntity
import com.example.data.model.Candle
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class SignalTrackStatus(val code: String, val label: String) {
    OPEN("OPEN", "OPEN"),
    HIT_TP1("HIT_TP1", "HIT TP1"),
    HIT_TP2("HIT_TP2", "HIT TP2"),
    HIT_SL("HIT_SL", "HIT SL"),
    EXPIRED("EXPIRED", "EXPIRED"),
    CLOSED_MANUAL("CLOSED_MANUAL", "CLOSED");

    companion object {
        fun fromCode(code: String): SignalTrackStatus =
            entries.firstOrNull { it.code == code } ?: OPEN
    }
}

data class SignalTrackerSummary(
    val totalCount: Int,
    val openCount: Int,
    val closedCount: Int,
    val winsCount: Int,
    val lossesCount: Int,
    val winRatePct: Double,
    val profitFactor: Double,
    val avgNetPnlPct: Double,
    val totalCompoundedReturnPct: Double,
    val totalUnrealizedPnlPct: Double,
    val autoSignalsCount: Int,
    val manualSignalsCount: Int,
    val equityCurve: List<Double>
)

object SignalTrackerEngine {

    private const val MAX_HOLD_MS = 48L * 3_600_000L

    fun createFromBundle(
        bundle: CoinAnalysisBundle,
        isAutoLogged: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        settings: WorkstationSettings = WorkstationSettings()
    ): TrackedSignalEntity? {
        val risk = bundle.riskScenario ?: return null
        val price = bundle.currentPrice
        if (price <= 0.0) return null

        val dir = when {
            bundle.decision.bias != TradeBias.WAIT -> bundle.decision.bias
            risk.biasContext != TradeBias.WAIT -> risk.biasContext
            else -> bundle.decision.readinessLean
        }
        if (dir == TradeBias.WAIT) return null

        val sl = risk.invalidationLevel
        val t1 = risk.target1Price
        val t2 = risk.target2Price

        // Sanity guard: ensure stop/target geometry matches chosen direction
        val validLevels = if (dir == TradeBias.LONG_BIAS) {
            sl < price && t1 > price && t2 >= t1
        } else {
            sl > price && t1 < price && t2 <= t1
        }
        val finalSl: Double
        val finalT1: Double
        val finalT2: Double
        if (validLevels) {
            finalSl = sl; finalT1 = t1; finalT2 = t2
        } else {
            val atr = risk.atrPct.coerceIn(0.4, 6.0) / 100.0
            if (dir == TradeBias.LONG_BIAS) {
                finalSl = price * (1.0 - 1.5 * atr)
                finalT1 = price * (1.0 + 2.25 * atr)
                finalT2 = price * (1.0 + 3.75 * atr)
            } else {
                finalSl = price * (1.0 + 1.5 * atr)
                finalT1 = price * (1.0 - 2.25 * atr)
                finalT2 = price * (1.0 - 3.75 * atr)
            }
        }

        val rtCost = 2.0 * (settings.tradingFeePct + settings.slippagePct)
        return TrackedSignalEntity(
            symbol = bundle.symbol,
            direction = dir.name,
            isAutoLogged = isAutoLogged,
            entryPrice = price,
            stopLossPrice = finalSl,
            target1Price = finalT1,
            target2Price = finalT2,
            supportingProbPct = bundle.decision.supportingProbabilityPct,
            mtfScore = bundle.mtf.alignmentScore,
            status = SignalTrackStatus.OPEN.code,
            openedAtMs = nowMs,
            lastCheckedAtMs = nowMs,
            bestPriceSeen = price,
            worstPriceSeen = price,
            unrealizedPnlPct = -rtCost
        )
    }

    /**
     * Repairs previously-saved OPEN auto-signals whose stop-loss or TP2 exceeded realistic
     * capped risk bounds (e.g. from distant multi-month resistance zones before the 6% SL cap).
     */
    fun recalibrateExtremeLevels(
        signal: TrackedSignalEntity,
        risk: RiskScenario?,
        nowMs: Long
    ): TrackedSignalEntity {
        if (!signal.isAutoLogged || signal.status != SignalTrackStatus.OPEN.code || signal.entryPrice <= 0.0) {
            return signal
        }
        val entry = signal.entryPrice
        val isLong = signal.direction == TradeBias.LONG_BIAS.name
        val slDistPct = (abs(signal.stopLossPrice - entry) / entry) * 100.0
        val tp2DistPct = (abs(signal.target2Price - entry) / entry) * 100.0
        val wrongGeometry = if (isLong) {
            signal.stopLossPrice >= entry || signal.target1Price <= entry || signal.target2Price < signal.target1Price
        } else {
            signal.stopLossPrice <= entry || signal.target1Price >= entry || signal.target2Price > signal.target1Price
        }

        if (!wrongGeometry && slDistPct <= 10.0 && tp2DistPct <= 22.0) {
            return signal
        }

        val atrFraction = (risk?.atrPct ?: 2.0).coerceIn(0.8, 3.8) / 100.0
        val riskDistFraction = (1.5 * atrFraction).coerceIn(0.012, 0.06)
        return if (isLong) {
            signal.copy(
                stopLossPrice = entry * (1.0 - riskDistFraction),
                target1Price = entry * (1.0 + 1.5 * riskDistFraction),
                target2Price = entry * (1.0 + 2.5 * riskDistFraction),
                lastCheckedAtMs = nowMs
            )
        } else {
            signal.copy(
                stopLossPrice = entry * (1.0 + riskDistFraction),
                target1Price = entry * (1.0 - 1.5 * riskDistFraction),
                target2Price = entry * (1.0 - 2.5 * riskDistFraction),
                lastCheckedAtMs = nowMs
            )
        }
    }

    fun evaluateOpenSignal(
        signal: TrackedSignalEntity,
        candlesSinceOpen: List<Candle>,
        currentPrice: Double,
        nowMs: Long,
        settings: WorkstationSettings
    ): TrackedSignalEntity {
        if (signal.status != SignalTrackStatus.OPEN.code || signal.entryPrice <= 0.0) return signal

        val isLong = signal.direction == TradeBias.LONG_BIAS.name
        val rtCost = 2.0 * (settings.tradingFeePct + settings.slippagePct)

        var best = signal.bestPriceSeen
        var worst = signal.worstPriceSeen

        val orderedBars = candlesSinceOpen
            .filter { it.timestampMs + 15 * 60_000L >= signal.openedAtMs }
            .sortedBy { it.timestampMs }

        for (bar in orderedBars) {
            if (isLong) {
                best = max(best, bar.high)
                worst = min(worst, bar.low)
                if (bar.low <= signal.stopLossPrice) {
                    val exit = signal.stopLossPrice
                    return signal.copy(
                        status = SignalTrackStatus.HIT_SL.code,
                        lastCheckedAtMs = nowMs,
                        closedAtMs = max(signal.openedAtMs, bar.timestampMs),
                        exitPrice = exit,
                        bestPriceSeen = best,
                        worstPriceSeen = worst,
                        unrealizedPnlPct = 0.0,
                        realizedPnlPct = netReturnPct(true, signal.entryPrice, exit, rtCost)
                    )
                }
                if (bar.high >= signal.target2Price) {
                    val exit = signal.target2Price
                    return signal.copy(
                        status = SignalTrackStatus.HIT_TP2.code,
                        lastCheckedAtMs = nowMs,
                        closedAtMs = max(signal.openedAtMs, bar.timestampMs),
                        exitPrice = exit,
                        bestPriceSeen = best,
                        worstPriceSeen = worst,
                        unrealizedPnlPct = 0.0,
                        realizedPnlPct = netReturnPct(true, signal.entryPrice, exit, rtCost)
                    )
                }
                if (bar.high >= signal.target1Price) {
                    val exit = signal.target1Price
                    return signal.copy(
                        status = SignalTrackStatus.HIT_TP1.code,
                        lastCheckedAtMs = nowMs,
                        closedAtMs = max(signal.openedAtMs, bar.timestampMs),
                        exitPrice = exit,
                        bestPriceSeen = best,
                        worstPriceSeen = worst,
                        unrealizedPnlPct = 0.0,
                        realizedPnlPct = netReturnPct(true, signal.entryPrice, exit, rtCost)
                    )
                }
            } else {
                best = min(best, bar.low)
                worst = max(worst, bar.high)
                if (bar.high >= signal.stopLossPrice) {
                    val exit = signal.stopLossPrice
                    return signal.copy(
                        status = SignalTrackStatus.HIT_SL.code,
                        lastCheckedAtMs = nowMs,
                        closedAtMs = max(signal.openedAtMs, bar.timestampMs),
                        exitPrice = exit,
                        bestPriceSeen = best,
                        worstPriceSeen = worst,
                        unrealizedPnlPct = 0.0,
                        realizedPnlPct = netReturnPct(false, signal.entryPrice, exit, rtCost)
                    )
                }
                if (bar.low <= signal.target2Price) {
                    val exit = signal.target2Price
                    return signal.copy(
                        status = SignalTrackStatus.HIT_TP2.code,
                        lastCheckedAtMs = nowMs,
                        closedAtMs = max(signal.openedAtMs, bar.timestampMs),
                        exitPrice = exit,
                        bestPriceSeen = best,
                        worstPriceSeen = worst,
                        unrealizedPnlPct = 0.0,
                        realizedPnlPct = netReturnPct(false, signal.entryPrice, exit, rtCost)
                    )
                }
                if (bar.low <= signal.target1Price) {
                    val exit = signal.target1Price
                    return signal.copy(
                        status = SignalTrackStatus.HIT_TP1.code,
                        lastCheckedAtMs = nowMs,
                        closedAtMs = max(signal.openedAtMs, bar.timestampMs),
                        exitPrice = exit,
                        bestPriceSeen = best,
                        worstPriceSeen = worst,
                        unrealizedPnlPct = 0.0,
                        realizedPnlPct = netReturnPct(false, signal.entryPrice, exit, rtCost)
                    )
                }
            }
        }

        // Also check latest live ticker price in case intra-bar price already touched SL / TP
        if (currentPrice > 0.0) {
            if (isLong) {
                best = max(best, currentPrice)
                worst = min(worst, currentPrice)
                when {
                    currentPrice <= signal.stopLossPrice -> return closeAt(signal, SignalTrackStatus.HIT_SL, signal.stopLossPrice, nowMs, best, worst, rtCost)
                    currentPrice >= signal.target2Price -> return closeAt(signal, SignalTrackStatus.HIT_TP2, signal.target2Price, nowMs, best, worst, rtCost)
                    currentPrice >= signal.target1Price -> return closeAt(signal, SignalTrackStatus.HIT_TP1, signal.target1Price, nowMs, best, worst, rtCost)
                }
            } else {
                best = min(best, currentPrice)
                worst = max(worst, currentPrice)
                when {
                    currentPrice >= signal.stopLossPrice -> return closeAt(signal, SignalTrackStatus.HIT_SL, signal.stopLossPrice, nowMs, best, worst, rtCost)
                    currentPrice <= signal.target2Price -> return closeAt(signal, SignalTrackStatus.HIT_TP2, signal.target2Price, nowMs, best, worst, rtCost)
                    currentPrice <= signal.target1Price -> return closeAt(signal, SignalTrackStatus.HIT_TP1, signal.target1Price, nowMs, best, worst, rtCost)
                }
            }
        }

        if (nowMs - signal.openedAtMs >= MAX_HOLD_MS && currentPrice > 0.0) {
            return closeAt(signal, SignalTrackStatus.EXPIRED, currentPrice, nowMs, best, worst, rtCost)
        }

        val liveUnrealized = if (currentPrice > 0.0) {
            netReturnPct(isLong, signal.entryPrice, currentPrice, rtCost)
        } else {
            signal.unrealizedPnlPct
        }

        return signal.copy(
            lastCheckedAtMs = nowMs,
            bestPriceSeen = best,
            worstPriceSeen = worst,
            unrealizedPnlPct = liveUnrealized
        )
    }

    fun closeManually(
        signal: TrackedSignalEntity,
        currentPrice: Double,
        nowMs: Long,
        settings: WorkstationSettings
    ): TrackedSignalEntity {
        val rtCost = 2.0 * (settings.tradingFeePct + settings.slippagePct)
        val exit = if (currentPrice > 0.0) currentPrice else signal.entryPrice
        return closeAt(signal, SignalTrackStatus.CLOSED_MANUAL, exit, nowMs, signal.bestPriceSeen, signal.worstPriceSeen, rtCost)
    }

    fun summarize(signals: List<TrackedSignalEntity>): SignalTrackerSummary {
        val openList = signals.filter { it.status == SignalTrackStatus.OPEN.code }
        val closedList = signals
            .filter { it.status != SignalTrackStatus.OPEN.code && it.realizedPnlPct != null }
            .sortedBy { it.closedAtMs ?: it.openedAtMs }

        val wins = closedList.filter { (it.realizedPnlPct ?: 0.0) > 0.0 }
        val losses = closedList.filter { (it.realizedPnlPct ?: 0.0) <= 0.0 }
        val winRate = if (closedList.isNotEmpty()) (wins.size.toDouble() / closedList.size) * 100.0 else 0.0

        val sumWin = wins.sumOf { it.realizedPnlPct ?: 0.0 }
        val sumLossAbs = abs(losses.sumOf { it.realizedPnlPct ?: 0.0 })
        val pf = when {
            sumLossAbs > 1e-9 -> sumWin / sumLossAbs
            sumWin > 0.0 -> 9.99
            else -> 0.0
        }

        val avgPnl = if (closedList.isNotEmpty()) {
            closedList.mapNotNull { it.realizedPnlPct }.average()
        } else 0.0

        val curve = mutableListOf(100.0)
        var eq = 100.0
        for (tr in closedList) {
            eq *= (1.0 + (tr.realizedPnlPct ?: 0.0) / 100.0).coerceAtLeast(0.05)
            curve.add(eq)
        }

        return SignalTrackerSummary(
            totalCount = signals.size,
            openCount = openList.size,
            closedCount = closedList.size,
            winsCount = wins.size,
            lossesCount = losses.size,
            winRatePct = winRate,
            profitFactor = pf,
            avgNetPnlPct = avgPnl,
            totalCompoundedReturnPct = eq - 100.0,
            totalUnrealizedPnlPct = openList.sumOf { it.unrealizedPnlPct },
            autoSignalsCount = signals.count { it.isAutoLogged },
            manualSignalsCount = signals.count { !it.isAutoLogged },
            equityCurve = curve
        )
    }

    private fun closeAt(
        signal: TrackedSignalEntity,
        status: SignalTrackStatus,
        exitPrice: Double,
        nowMs: Long,
        best: Double,
        worst: Double,
        rtCost: Double
    ): TrackedSignalEntity {
        val isLong = signal.direction == TradeBias.LONG_BIAS.name
        return signal.copy(
            status = status.code,
            lastCheckedAtMs = nowMs,
            closedAtMs = nowMs,
            exitPrice = exitPrice,
            bestPriceSeen = best,
            worstPriceSeen = worst,
            unrealizedPnlPct = 0.0,
            realizedPnlPct = netReturnPct(isLong, signal.entryPrice, exitPrice, rtCost)
        )
    }

    fun netReturnPct(isLong: Boolean, entry: Double, exit: Double, roundTripCostPct: Double): Double {
        if (entry <= 0.0 || exit <= 0.0) return 0.0
        val gross = if (isLong) ((exit - entry) / entry) * 100.0 else ((entry - exit) / entry) * 100.0
        return gross - roundTripCostPct
    }
}
