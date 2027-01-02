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
    HIT_TRAIL_PROFIT("HIT_TRAIL_PROFIT", "PROFIT LOCK"),
    BREAKEVEN("BREAKEVEN", "BREAK EVEN"),
    HIT_SL("HIT_SL", "HIT SL"),
    EXPIRED("EXPIRED", "EXPIRED"),
    CLOSED_MANUAL("CLOSED_MANUAL", "CLOSED");

    companion object {
        fun fromCode(code: String): SignalTrackStatus =
            entries.firstOrNull { it.code == code } ?: OPEN
    }
}

data class SystemPerformanceStats(
    val system: TradingSystem,
    val totalCount: Int,
    val openCount: Int,
    val closedCount: Int,
    val winsCount: Int,
    val lossesCount: Int,
    val winRatePct: Double,
    val profitFactor: Double,
    val avgNetPnlPct: Double,
    val compoundedReturnPct: Double,
    val unrealizedPnlPct: Double,
    val equityCurve: List<Double>
)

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
    val equityCurve: List<Double>,
    val cryptoEquityCurve: List<Double> = listOf(100.0),
    val stockEquityCurve: List<Double> = listOf(100.0),
    val cryptoClosedCount: Int = 0,
    val stockClosedCount: Int = 0,
    val cryptoCompoundedReturnPct: Double = 0.0,
    val stockCompoundedReturnPct: Double = 0.0,
    val perSystemSummaries: Map<String, SystemPerformanceStats> = emptyMap()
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
            unrealizedPnlPct = -rtCost,
            systemCode = TradingSystem.S1_INST.code
        )
    }

    fun createFromSystemEvaluation(
        bundle: CoinAnalysisBundle,
        eval: SystemSignalEvaluation,
        isAutoLogged: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        settings: WorkstationSettings = WorkstationSettings()
    ): TrackedSignalEntity? {
        if (eval.bias == TradeBias.WAIT || eval.entryPrice <= 0.0) return null
        val isLong = eval.bias == TradeBias.LONG_BIAS
        val validLevels = if (isLong) {
            eval.stopLossPrice < eval.entryPrice && eval.target1Price > eval.entryPrice && eval.target2Price >= eval.target1Price
        } else {
            eval.stopLossPrice > eval.entryPrice && eval.target1Price < eval.entryPrice && eval.target2Price <= eval.target1Price
        }
        if (!validLevels) return null

        val rtCost = 2.0 * (settings.tradingFeePct + settings.slippagePct)
        return TrackedSignalEntity(
            symbol = bundle.symbol,
            direction = eval.bias.name,
            isAutoLogged = isAutoLogged,
            entryPrice = eval.entryPrice,
            stopLossPrice = eval.stopLossPrice,
            target1Price = eval.target1Price,
            target2Price = eval.target2Price,
            supportingProbPct = eval.scorePct.toDouble(),
            mtfScore = bundle.mtf.alignmentScore,
            status = SignalTrackStatus.OPEN.code,
            openedAtMs = nowMs,
            lastCheckedAtMs = nowMs,
            bestPriceSeen = eval.entryPrice,
            worstPriceSeen = eval.entryPrice,
            unrealizedPnlPct = -rtCost,
            systemCode = eval.system.code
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

    fun hasHitTp1(isLong: Boolean, target1: Double, bestPriceSeen: Double): Boolean {
        return if (isLong) {
            bestPriceSeen >= target1 - 1e-9
        } else {
            bestPriceSeen <= target1 + 1e-9
        }
    }

    fun blendedReturnPct(
        isLong: Boolean,
        entry: Double,
        target1: Double,
        exitOrCurrent: Double,
        rtCost: Double,
        tp1AlreadyHit: Boolean
    ): Double {
        return if (tp1AlreadyHit) {
            val leg1 = netReturnPct(isLong, entry, target1, rtCost)
            val leg2 = netReturnPct(isLong, entry, exitOrCurrent, rtCost)
            0.5 * leg1 + 0.5 * leg2
        } else {
            netReturnPct(isLong, entry, exitOrCurrent, rtCost)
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
        var tp1Reached = hasHitTp1(isLong, signal.target1Price, best)
        // Ensure SL honors any already-achieved peak favorable excursion before scanning new bars
        var activeSl = computeProtectedStopLoss(
            isLong = isLong,
            entry = signal.entryPrice,
            currentSl = signal.stopLossPrice,
            target1 = signal.target1Price,
            target2 = signal.target2Price,
            bestPriceSeen = best,
            roundTripCostPct = rtCost,
            systemCode = signal.systemCode
        )

        val orderedBars = candlesSinceOpen
            .filter { it.timestampMs >= signal.openedAtMs }
            .sortedBy { it.timestampMs }

        for (bar in orderedBars) {
            if (isLong) {
                // Conservative order: check existing activeSl against this bar BEFORE ratcheting from this bar's high
                if (bar.low <= activeSl) {
                    worst = min(worst, bar.low)
                    val exit = activeSl
                    val net = blendedReturnPct(true, signal.entryPrice, signal.target1Price, exit, rtCost, tp1Reached)
                    val outcome = if (tp1Reached) SignalTrackStatus.HIT_TP1 else stopOutcomeStatus(net)
                    return signal.copy(
                        status = outcome.code,
                        stopLossPrice = activeSl,
                        lastCheckedAtMs = nowMs,
                        closedAtMs = max(signal.openedAtMs, bar.timestampMs),
                        exitPrice = exit,
                        bestPriceSeen = best,
                        worstPriceSeen = worst,
                        unrealizedPnlPct = 0.0,
                        realizedPnlPct = net
                    )
                }
                best = max(best, bar.high)
                worst = min(worst, bar.low)
                if (bar.high >= signal.target1Price) {
                    tp1Reached = true
                }
                if (bar.high >= signal.target2Price) {
                    val exit = signal.target2Price
                    val net = blendedReturnPct(true, signal.entryPrice, signal.target1Price, exit, rtCost, true)
                    return signal.copy(
                        status = SignalTrackStatus.HIT_TP2.code,
                        stopLossPrice = activeSl,
                        lastCheckedAtMs = nowMs,
                        closedAtMs = max(signal.openedAtMs, bar.timestampMs),
                        exitPrice = exit,
                        bestPriceSeen = best,
                        worstPriceSeen = worst,
                        unrealizedPnlPct = 0.0,
                        realizedPnlPct = net
                    )
                }
            } else {
                if (bar.high >= activeSl) {
                    worst = max(worst, bar.high)
                    val exit = activeSl
                    val net = blendedReturnPct(false, signal.entryPrice, signal.target1Price, exit, rtCost, tp1Reached)
                    val outcome = if (tp1Reached) SignalTrackStatus.HIT_TP1 else stopOutcomeStatus(net)
                    return signal.copy(
                        status = outcome.code,
                        stopLossPrice = activeSl,
                        lastCheckedAtMs = nowMs,
                        closedAtMs = max(signal.openedAtMs, bar.timestampMs),
                        exitPrice = exit,
                        bestPriceSeen = best,
                        worstPriceSeen = worst,
                        unrealizedPnlPct = 0.0,
                        realizedPnlPct = net
                    )
                }
                best = min(best, bar.low)
                worst = max(worst, bar.high)
                if (bar.low <= signal.target1Price) {
                    tp1Reached = true
                }
                if (bar.low <= signal.target2Price) {
                    val exit = signal.target2Price
                    val net = blendedReturnPct(false, signal.entryPrice, signal.target1Price, exit, rtCost, true)
                    return signal.copy(
                        status = SignalTrackStatus.HIT_TP2.code,
                        stopLossPrice = activeSl,
                        lastCheckedAtMs = nowMs,
                        closedAtMs = max(signal.openedAtMs, bar.timestampMs),
                        exitPrice = exit,
                        bestPriceSeen = best,
                        worstPriceSeen = worst,
                        unrealizedPnlPct = 0.0,
                        realizedPnlPct = net
                    )
                }
            }
            activeSl = computeProtectedStopLoss(
                isLong = isLong,
                entry = signal.entryPrice,
                currentSl = activeSl,
                target1 = signal.target1Price,
                target2 = signal.target2Price,
                bestPriceSeen = best,
                roundTripCostPct = rtCost,
                systemCode = signal.systemCode
            )
        }

        // Check latest live ticker price against activeSl / TP before updating ratchet
        if (currentPrice > 0.0) {
            if (isLong) {
                worst = min(worst, currentPrice)
                if (currentPrice <= activeSl) {
                    val net = blendedReturnPct(true, signal.entryPrice, signal.target1Price, activeSl, rtCost, tp1Reached)
                    val outcome = if (tp1Reached) SignalTrackStatus.HIT_TP1 else stopOutcomeStatus(net)
                    return closeAt(signal.copy(stopLossPrice = activeSl), outcome, activeSl, nowMs, best, worst, rtCost, tp1Reached)
                }
                best = max(best, currentPrice)
                if (currentPrice >= signal.target1Price) {
                    tp1Reached = true
                }
                if (currentPrice >= signal.target2Price) {
                    return closeAt(signal.copy(stopLossPrice = activeSl), SignalTrackStatus.HIT_TP2, signal.target2Price, nowMs, best, worst, rtCost, true)
                }
            } else {
                worst = max(worst, currentPrice)
                if (currentPrice >= activeSl) {
                    val net = blendedReturnPct(false, signal.entryPrice, signal.target1Price, activeSl, rtCost, tp1Reached)
                    val outcome = if (tp1Reached) SignalTrackStatus.HIT_TP1 else stopOutcomeStatus(net)
                    return closeAt(signal.copy(stopLossPrice = activeSl), outcome, activeSl, nowMs, best, worst, rtCost, tp1Reached)
                }
                best = min(best, currentPrice)
                if (currentPrice <= signal.target1Price) {
                    tp1Reached = true
                }
                if (currentPrice <= signal.target2Price) {
                    return closeAt(signal.copy(stopLossPrice = activeSl), SignalTrackStatus.HIT_TP2, signal.target2Price, nowMs, best, worst, rtCost, true)
                }
            }
            activeSl = computeProtectedStopLoss(
                isLong = isLong,
                entry = signal.entryPrice,
                currentSl = activeSl,
                target1 = signal.target1Price,
                target2 = signal.target2Price,
                bestPriceSeen = best,
                roundTripCostPct = rtCost,
                systemCode = signal.systemCode
            )
        }

        if (nowMs - signal.openedAtMs >= MAX_HOLD_MS && currentPrice > 0.0) {
            return closeAt(signal.copy(stopLossPrice = activeSl), SignalTrackStatus.EXPIRED, currentPrice, nowMs, best, worst, rtCost, tp1Reached)
        }

        val liveUnrealized = if (currentPrice > 0.0) {
            blendedReturnPct(isLong, signal.entryPrice, signal.target1Price, currentPrice, rtCost, tp1Reached)
        } else {
            signal.unrealizedPnlPct
        }

        return signal.copy(
            stopLossPrice = activeSl,
            lastCheckedAtMs = nowMs,
            bestPriceSeen = best,
            worstPriceSeen = worst,
            unrealizedPnlPct = liveUnrealized
        )
    }

    /**
     * Prevents profitable trades from U-turning into full losses while letting TP1 winners run to TP2:
     * - At >= 35% progress to TP1 for S4_SCORE (>= 55% for all other systems): ratchets SL to Break-Even + fees (+0.10% net buffer).
     * - At >= 78% progress to TP1 (and when TP1 is hit): ratchets SL to Trailing Profit Lock (+45% of TP1 distance),
     *   giving the 50% runner breathing room toward TP2 while guaranteeing a solid net win.
     * - At >= 50% of the way from TP1 to TP2: ratchets SL up to TP1 so both halves lock at least TP1 gain.
     */
    fun computeProtectedStopLoss(
        isLong: Boolean,
        entry: Double,
        currentSl: Double,
        target1: Double,
        target2: Double = target1,
        bestPriceSeen: Double,
        roundTripCostPct: Double,
        systemCode: String = ""
    ): Double {
        if (entry <= 0.0) return currentSl
        val tp1Dist = abs(target1 - entry)
        if (tp1Dist <= 1e-9) return currentSl

        val favorableMove = if (isLong) {
            (bestPriceSeen - entry).coerceAtLeast(0.0)
        } else {
            (entry - bestPriceSeen).coerceAtLeast(0.0)
        }
        val progressToTp1 = favorableMove / tp1Dist
        val beTrigger = if (systemCode == "S4_SCORE") 0.35 else 0.55
        val feeBufferFrac = (roundTripCostPct / 100.0) + 0.001
        val tp2ExtraSpan = abs(target2 - target1)
        val halfwayToTp2 = tp1Dist + 0.50 * tp2ExtraSpan

        val candidateSl = when {
            tp2ExtraSpan > 1e-9 && favorableMove >= halfwayToTp2 -> target1
            progressToTp1 >= 0.78 -> {
                if (isLong) entry + 0.45 * tp1Dist else entry - 0.45 * tp1Dist
            }
            progressToTp1 >= beTrigger -> {
                if (isLong) entry * (1.0 + feeBufferFrac) else entry * (1.0 - feeBufferFrac)
            }
            else -> return currentSl
        }

        val maxCap = if (tp2ExtraSpan > 1e-9 && progressToTp1 >= 1.0) {
            if (isLong) target2 * 0.998 else target2 * 1.002
        } else {
            if (isLong) target1 * 0.998 else target1 * 1.002
        }

        return if (isLong) {
            max(currentSl, candidateSl).coerceAtMost(maxCap)
        } else {
            min(currentSl, candidateSl).coerceAtLeast(maxCap)
        }
    }

    private fun stopOutcomeStatus(netReturnPct: Double): SignalTrackStatus = when {
        netReturnPct > 0.12 -> SignalTrackStatus.HIT_TRAIL_PROFIT
        netReturnPct >= -0.15 -> SignalTrackStatus.BREAKEVEN
        else -> SignalTrackStatus.HIT_SL
    }

    fun closeManually(
        signal: TrackedSignalEntity,
        currentPrice: Double,
        nowMs: Long,
        settings: WorkstationSettings
    ): TrackedSignalEntity {
        val isLong = signal.direction == TradeBias.LONG_BIAS.name
        val rtCost = 2.0 * (settings.tradingFeePct + settings.slippagePct)
        val exit = if (currentPrice > 0.0) currentPrice else signal.entryPrice
        val tp1Reached = hasHitTp1(isLong, signal.target1Price, signal.bestPriceSeen)
        return closeAt(signal, SignalTrackStatus.CLOSED_MANUAL, exit, nowMs, signal.bestPriceSeen, signal.worstPriceSeen, rtCost, tp1Reached)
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
        val cryptoCurve = mutableListOf(100.0)
        val stockCurve = mutableListOf(100.0)
        var eq = 100.0
        var eqCrypto = 100.0
        var eqStock = 100.0
        var cryptoClosed = 0
        var stockClosed = 0
        val sysEq = TradingSystem.entries.associate { it.code to 100.0 }.toMutableMap()
        val sysCurves = TradingSystem.entries.associate { it.code to mutableListOf(100.0) }
        for (tr in closedList) {
            val mult = (1.0 + (tr.realizedPnlPct ?: 0.0) / 100.0).coerceAtLeast(0.05)
            eq *= mult
            if (isStockSymbol(tr.symbol)) {
                eqStock *= mult
                stockClosed++
            } else {
                eqCrypto *= mult
                cryptoClosed++
            }
            curve.add(eq)
            cryptoCurve.add(eqCrypto)
            stockCurve.add(eqStock)

            val sc = TradingSystem.fromCode(tr.systemCode).code
            sysEq[sc] = (sysEq[sc] ?: 100.0) * mult
            for (sys in TradingSystem.entries) {
                sysCurves[sys.code]?.add(sysEq[sys.code] ?: 100.0)
            }
        }

        val perSystem = TradingSystem.entries.associate { sys ->
            val allSys = signals.filter { TradingSystem.fromCode(it.systemCode) == sys }
            val openSys = allSys.filter { it.status == SignalTrackStatus.OPEN.code }
            val closedSys = allSys.filter { it.status != SignalTrackStatus.OPEN.code && it.realizedPnlPct != null }
            val winsSys = closedSys.filter { (it.realizedPnlPct ?: 0.0) > 0.0 }
            val lossesSys = closedSys.filter { (it.realizedPnlPct ?: 0.0) <= 0.0 }
            val wrSys = if (closedSys.isNotEmpty()) (winsSys.size.toDouble() / closedSys.size) * 100.0 else 0.0
            val sumWinSys = winsSys.sumOf { it.realizedPnlPct ?: 0.0 }
            val sumLossAbsSys = abs(lossesSys.sumOf { it.realizedPnlPct ?: 0.0 })
            val pfSys = when {
                sumLossAbsSys > 1e-9 -> sumWinSys / sumLossAbsSys
                sumWinSys > 0.0 -> 9.99
                else -> 0.0
            }
            val avgSys = if (closedSys.isNotEmpty()) closedSys.mapNotNull { it.realizedPnlPct }.average() else 0.0
            val eqList = sysCurves[sys.code]?.toList() ?: listOf(100.0)
            sys.code to SystemPerformanceStats(
                system = sys,
                totalCount = allSys.size,
                openCount = openSys.size,
                closedCount = closedSys.size,
                winsCount = winsSys.size,
                lossesCount = lossesSys.size,
                winRatePct = wrSys,
                profitFactor = pfSys,
                avgNetPnlPct = avgSys,
                compoundedReturnPct = (sysEq[sys.code] ?: 100.0) - 100.0,
                unrealizedPnlPct = openSys.sumOf { it.unrealizedPnlPct },
                equityCurve = eqList
            )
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
            equityCurve = curve,
            cryptoEquityCurve = cryptoCurve,
            stockEquityCurve = stockCurve,
            cryptoClosedCount = cryptoClosed,
            stockClosedCount = stockClosed,
            cryptoCompoundedReturnPct = eqCrypto - 100.0,
            stockCompoundedReturnPct = eqStock - 100.0,
            perSystemSummaries = perSystem
        )
    }

    fun isStockSymbol(symbol: String): Boolean =
        !symbol.endsWith("USDT") && !symbol.endsWith("USD")

    private fun closeAt(
        signal: TrackedSignalEntity,
        status: SignalTrackStatus,
        exitPrice: Double,
        nowMs: Long,
        best: Double,
        worst: Double,
        rtCost: Double,
        tp1AlreadyHit: Boolean = false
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
            realizedPnlPct = blendedReturnPct(
                isLong = isLong,
                entry = signal.entryPrice,
                target1 = signal.target1Price,
                exitOrCurrent = exitPrice,
                rtCost = rtCost,
                tp1AlreadyHit = tp1AlreadyHit
            )
        )
    }

    fun netReturnPct(isLong: Boolean, entry: Double, exit: Double, roundTripCostPct: Double): Double {
        if (entry <= 0.0 || exit <= 0.0) return 0.0
        val gross = if (isLong) ((exit - entry) / entry) * 100.0 else ((entry - exit) / entry) * 100.0
        return gross - roundTripCostPct
    }
}
