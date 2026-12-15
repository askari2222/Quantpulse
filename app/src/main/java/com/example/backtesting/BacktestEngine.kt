package com.example.backtesting

import com.example.config.Timeframe
import com.example.config.WorkstationSettings
import com.example.data.model.Candle
import com.example.indicators.IndicatorEngine
import com.example.indicators.StructureEventType
import com.example.indicators.TimeframeIndicatorSnapshot
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class BacktestPresetStrategy(val label: String, val description: String, val isShort: Boolean = false) {
    CHOCH_SUPERTREND("Long: Bullish CHoCH + Supertrend", "Enters LONG when confirmed Bullish CHoCH/BOS aligns with green Supertrend."),
    CHOCH_SUPERTREND_RSI("Long: CHoCH + Supertrend + RSI > 50", "Adds momentum filter requiring RSI(14) > 50 at signal bar close."),
    EMA20_50_MACD("Long: EMA 20 > EMA 50 + MACD", "Trend-following bullish crossover with positive MACD histogram."),
    BEARISH_CHOCH_SUPERTREND("Short: Bearish CHoCH + Supertrend", "Enters SHORT when confirmed Bearish CHoCH/BOS aligns with red Supertrend.", isShort = true),
    BEARISH_EMA_MACD("Short: EMA 20 < EMA 50 + MACD", "Trend-following bearish crossover with negative MACD histogram.", isShort = true),
    MTF_ALIGNED_LONG("Long: Multi-TF Bullish Alignment", "Simulates multi-timeframe confirmation using EMA200 + EMA20/50 + Supertrend + RSI."),
    VOL_EXPANSION_STRUCTURE("Long: Volume Expansion + Structure", "Relative Volume >= 1.35x alongside confirmed bullish market structure."),
    FVG_DISPLACEMENT_BULL("Long: 4H FVG Displacement", "Causal Bullish FVG from strong displacement candle, retracement into zone, and bullish rejection close."),
    FVG_DISPLACEMENT_BEAR("Short: 4H FVG Displacement", "Causal Bearish FVG from strong displacement candle, upward retracement into zone, and bearish rejection close.", isShort = true)
}

data class BacktestConfig(
    val symbol: String,
    val timeframe: Timeframe,
    val strategy: BacktestPresetStrategy,
    val stopLossAtrMult: Double = 1.5,
    val takeProfitAtrMult: Double = 2.5,
    val maxHoldingBars: Int = 24,
    val feePctPerSide: Double = 0.10,
    val slippagePctPerSide: Double = 0.05,
    val useWalkForwardSplit: Boolean = true
)

data class RegimePerformance(
    val regimeName: String,
    val tradeCount: Int,
    val winRatePct: Double,
    val avgReturnPct: Double
)

data class BacktestTrade(
    val entryTimestampMs: Long,
    val exitTimestampMs: Long,
    val entryPrice: Double,
    val exitPrice: Double,
    val netReturnPct: Double,
    val barsHeld: Int,
    val exitReason: String,
    val marketRegime: String,
    val isOutOfSample: Boolean
)

data class BacktestReport(
    val config: BacktestConfig,
    val tradeCount: Int,
    val winRatePct: Double,
    val avgProfitPct: Double,
    val avgLossPct: Double,
    val profitFactor: Double,
    val maxDrawdownPct: Double,
    val expectancyPct: Double,
    val avgHoldingHours: Double,
    val totalReturnPct: Double,
    val benchmarkBuyHoldPct: Double,
    val inSampleReturnPct: Double?,
    val outOfSampleReturnPct: Double?,
    val outOfSampleWinRatePct: Double?,
    val regimeBreakdown: List<RegimePerformance>,
    val equityCurve: List<Double>,
    val recentTrades: List<BacktestTrade>,
    val errorMessage: String? = null
)

/**
 * Strictly causal backtesting simulator:
 * - Signal evaluated ONLY on closed bar t (using confirmed pivots <= t).
 * - Entry executed at bar t+1 OPEN + slippage (never peeking at t close/future).
 * - Stop-loss checked conservatively against bar low before take-profit on each subsequent bar.
 */
object BacktestSimulator {

    fun run(
        candles: List<Candle>,
        config: BacktestConfig,
        settings: WorkstationSettings
    ): BacktestReport {
        val snap = IndicatorEngine.compute(config.timeframe, candles, settings)
            ?: return emptyErrorReport(config, "Insufficient closed candles on ${config.symbol} ${config.timeframe.code} (need >= 30).")

        val closed = snap.closedCandles
        if (closed.size < 40) {
            return emptyErrorReport(config, "Need at least 40 closed bars for backtest simulation (found ${closed.size}).")
        }

        val splitIndex = if (config.useWalkForwardSplit) (closed.size * 0.70).toInt() else closed.size
        val warmup = 25
        val trades = mutableListOf<BacktestTrade>()
        val structureEventsByBar = snap.structure.events.groupBy { it.barIndex }

        var i = warmup
        while (i < closed.size - 2) {
            val signal = evaluateEntrySignal(i, snap, structureEventsByBar, config.strategy)
            if (!signal) {
                i++
                continue
            }

            // Fill at NEXT bar open + adverse slippage (zero lookahead!)
            val entryIdx = i + 1
            val rawEntry = closed[entryIdx].open
            val slippage = config.slippagePctPerSide / 100.0
            val fee = config.feePctPerSide / 100.0
            val isShort = config.strategy.isShort
            val fillEntry = if (isShort) rawEntry * (1.0 - slippage) else rawEntry * (1.0 + slippage)
            val atrAtSignal = snap.atr14[i].coerceAtLeast(fillEntry * 0.003)
            val stopPrice = if (isShort) {
                fillEntry + config.stopLossAtrMult * atrAtSignal
            } else {
                fillEntry - config.stopLossAtrMult * atrAtSignal
            }
            val targetPrice = if (isShort) {
                fillEntry - config.takeProfitAtrMult * atrAtSignal
            } else {
                fillEntry + config.takeProfitAtrMult * atrAtSignal
            }

            val regime = when {
                snap.adx.adx[i] >= 22.0 && snap.ema20[i] > snap.ema50[i] -> "Trending Bull"
                snap.adx.adx[i] >= 22.0 && snap.ema20[i] < snap.ema50[i] -> "Trending Bear"
                else -> "Sideways / Chop"
            }

            var exitIdx = min(closed.lastIndex, entryIdx + config.maxHoldingBars)
            var exitPrice = if (isShort) closed[exitIdx].close * (1.0 + slippage) else closed[exitIdx].close * (1.0 - slippage)
            var exitReason = "Max Hold"

            for (j in entryIdx..exitIdx) {
                val bar = closed[j]
                if (isShort) {
                    // Conservative order: check stop-loss (high >= stop) first
                    if (bar.high >= stopPrice) {
                        exitIdx = j
                        exitPrice = max(bar.open, stopPrice) * (1.0 + slippage)
                        exitReason = "Stop Loss"
                        break
                    }
                    if (bar.low <= targetPrice) {
                        exitIdx = j
                        exitPrice = min(bar.open, targetPrice) * (1.0 + slippage)
                        exitReason = "Take Profit"
                        break
                    }
                } else {
                    if (bar.low <= stopPrice) {
                        exitIdx = j
                        exitPrice = min(bar.open, stopPrice) * (1.0 - slippage)
                        exitReason = "Stop Loss"
                        break
                    }
                    if (bar.high >= targetPrice) {
                        exitIdx = j
                        exitPrice = max(bar.open, targetPrice) * (1.0 - slippage)
                        exitReason = "Take Profit"
                        break
                    }
                }
            }

            val netReturnPct = if (isShort) {
                val grossShort = (fillEntry - exitPrice) / fillEntry
                (grossShort - 2.0 * fee) * 100.0
            } else {
                val grossMult = exitPrice / fillEntry
                (grossMult * (1.0 - fee) / (1.0 + fee) - 1.0) * 100.0
            }

            trades.add(
                BacktestTrade(
                    entryTimestampMs = closed[entryIdx].timestampMs,
                    exitTimestampMs = closed[exitIdx].timestampMs,
                    entryPrice = fillEntry,
                    exitPrice = exitPrice,
                    netReturnPct = netReturnPct,
                    barsHeld = (exitIdx - entryIdx + 1),
                    exitReason = exitReason,
                    marketRegime = regime,
                    isOutOfSample = config.useWalkForwardSplit && entryIdx >= splitIndex
                )
            )
            i = exitIdx + 1
        }

        val equityCurve = mutableListOf(100.0)
        var peak = 100.0
        var maxDrawdown = 0.0
        var eq = 100.0
        for (tr in trades) {
            eq *= (1.0 + tr.netReturnPct / 100.0)
            equityCurve.add(eq)
            if (eq > peak) peak = eq
            val dd = ((peak - eq) / peak) * 100.0
            if (dd > maxDrawdown) maxDrawdown = dd
        }

        val wins = trades.filter { it.netReturnPct > 0.0 }
        val losses = trades.filter { it.netReturnPct <= 0.0 }
        val winRate = if (trades.isNotEmpty()) (wins.size.toDouble() / trades.size) * 100.0 else 0.0
        val avgProfit = if (wins.isNotEmpty()) wins.map { it.netReturnPct }.average() else 0.0
        val avgLoss = if (losses.isNotEmpty()) losses.map { it.netReturnPct }.average() else 0.0
        val sumWins = wins.sumOf { it.netReturnPct }
        val sumLossesAbs = abs(losses.sumOf { it.netReturnPct })
        val profitFactor = when {
            sumLossesAbs > 1e-9 -> sumWins / sumLossesAbs
            sumWins > 0.0 -> 9.99
            else -> 0.0
        }
        val expectancy = if (trades.isNotEmpty()) trades.map { it.netReturnPct }.average() else 0.0
        val avgHoldHours = if (trades.isNotEmpty()) {
            trades.map { it.barsHeld }.average() * (config.timeframe.intervalMs.toDouble() / 3_600_000.0)
        } else 0.0

        val totalReturnPct = eq - 100.0
        val startClose = closed[warmup].close
        val endClose = closed.last().close
        val buyHoldPct = if (startClose > 0.0) ((endClose - startClose) / startClose) * 100.0 else 0.0

        val isTrades = trades.filter { !it.isOutOfSample }
        val oosTrades = trades.filter { it.isOutOfSample }
        val isRet = if (config.useWalkForwardSplit) compoundReturn(isTrades) else null
        val oosRet = if (config.useWalkForwardSplit) compoundReturn(oosTrades) else null
        val oosWr = if (config.useWalkForwardSplit && oosTrades.isNotEmpty()) {
            (oosTrades.count { it.netReturnPct > 0.0 }.toDouble() / oosTrades.size) * 100.0
        } else null

        val regimePerf = trades.groupBy { it.marketRegime }.map { (regime, list) ->
            RegimePerformance(
                regimeName = regime,
                tradeCount = list.size,
                winRatePct = (list.count { it.netReturnPct > 0.0 }.toDouble() / list.size) * 100.0,
                avgReturnPct = list.map { it.netReturnPct }.average()
            )
        }

        return BacktestReport(
            config = config,
            tradeCount = trades.size,
            winRatePct = winRate,
            avgProfitPct = avgProfit,
            avgLossPct = avgLoss,
            profitFactor = profitFactor,
            maxDrawdownPct = maxDrawdown,
            expectancyPct = expectancy,
            avgHoldingHours = avgHoldHours,
            totalReturnPct = totalReturnPct,
            benchmarkBuyHoldPct = buyHoldPct,
            inSampleReturnPct = isRet,
            outOfSampleReturnPct = oosRet,
            outOfSampleWinRatePct = oosWr,
            regimeBreakdown = regimePerf,
            equityCurve = equityCurve,
            recentTrades = trades.takeLast(12).reversed()
        )
    }

    private fun evaluateEntrySignal(
        barIdx: Int,
        snap: TimeframeIndicatorSnapshot,
        eventsByBar: Map<Int, List<com.example.indicators.StructureEvent>>,
        strategy: BacktestPresetStrategy
    ): Boolean {
        val recentBullStructure = (max(0, barIdx - 4)..barIdx).any { idx ->
            eventsByBar[idx].orEmpty().any {
                it.type == StructureEventType.BULLISH_CHOCH || it.type == StructureEventType.BULLISH_BOS
            }
        } || snap.structure.causalBiasByBar[barIdx] > 0

        val recentBearStructure = (max(0, barIdx - 4)..barIdx).any { idx ->
            eventsByBar[idx].orEmpty().any {
                it.type == StructureEventType.BEARISH_CHOCH || it.type == StructureEventType.BEARISH_BOS
            }
        } || snap.structure.causalBiasByBar[barIdx] < 0

        val stGreen = snap.supertrend.directions[barIdx] > 0
        val stRed = snap.supertrend.directions[barIdx] < 0
        val rsiAbove50 = snap.rsi14[barIdx] > 50.0
        val emaBull = snap.ema20[barIdx] > snap.ema50[barIdx]
        val emaBear = snap.ema20[barIdx] < snap.ema50[barIdx]
        val macdBull = snap.macd.histogram[barIdx] > 0.0
        val macdBear = snap.macd.histogram[barIdx] < 0.0
        val rvolExp = snap.volume.relativeVolume[barIdx] >= 1.35

        return when (strategy) {
            BacktestPresetStrategy.CHOCH_SUPERTREND -> recentBullStructure && stGreen
            BacktestPresetStrategy.CHOCH_SUPERTREND_RSI -> recentBullStructure && stGreen && rsiAbove50
            BacktestPresetStrategy.EMA20_50_MACD -> emaBull && macdBull && snap.ema20[barIdx - 1] <= snap.ema50[barIdx - 1]
            BacktestPresetStrategy.BEARISH_CHOCH_SUPERTREND -> recentBearStructure && stRed
            BacktestPresetStrategy.BEARISH_EMA_MACD -> emaBear && macdBear && snap.ema20[barIdx - 1] >= snap.ema50[barIdx - 1]
            BacktestPresetStrategy.MTF_ALIGNED_LONG -> snap.closedCandles[barIdx].close > snap.ema200[barIdx] && emaBull && stGreen && rsiAbove50
            BacktestPresetStrategy.VOL_EXPANSION_STRUCTURE -> rvolExp && recentBullStructure && macdBull
            BacktestPresetStrategy.FVG_DISPLACEMENT_BULL -> hasCausalFvgRejectionSignal(barIdx, snap, isBullish = true)
            BacktestPresetStrategy.FVG_DISPLACEMENT_BEAR -> hasCausalFvgRejectionSignal(barIdx, snap, isBullish = false)
        }
    }

    private fun hasCausalFvgRejectionSignal(
        barIdx: Int,
        snap: TimeframeIndicatorSnapshot,
        isBullish: Boolean
    ): Boolean {
        if (barIdx < 24) return false
        val closed = snap.closedCandles
        val cur = closed[barIdx]
        val prev = closed[barIdx - 1]
        val curBody = abs(cur.close - cur.open)
        val curRange = (cur.high - cur.low).coerceAtLeast(1e-9)

        val searchStart = max(22, barIdx - 14)
        for (fvgEnd in (barIdx - 1) downTo searchStart) {
            val c1 = closed[fvgEnd - 2]
            val c2 = closed[fvgEnd - 1]
            val c3 = closed[fvgEnd]

            val c2Range = (c2.high - c2.low).coerceAtLeast(1e-9)
            val c2Body = abs(c2.close - c2.open)
            val bodyRatio = c2Body / c2Range
            val atr = snap.atr14.getOrNull(fvgEnd - 1)?.takeIf { it > 0.0 } ?: (c2.close * 0.015)

            var avgBody20 = 0.0
            for (k in (fvgEnd - 21) until (fvgEnd - 1)) {
                avgBody20 += abs(closed[k].close - closed[k].open)
            }
            avgBody20 /= 20.0

            val strongDisplacement = avgBody20 > 0.0 &&
                c2Body >= avgBody20 * 1.40 &&
                bodyRatio >= 0.52 &&
                c2Range >= atr * 1.10

            if (!strongDisplacement) continue

            if (isBullish) {
                if (c2.close <= c2.open) continue
                val gap = c3.low - c1.high
                if (gap < atr * 0.12) continue

                val lower = c1.high
                val upper = c3.low
                val mid = (lower + upper) / 2.0

                // Ensure not previously invalidated before barIdx
                var invalidated = false
                for (k in (fvgEnd + 1) until barIdx) {
                    if (closed[k].close < lower) {
                        invalidated = true
                        break
                    }
                }
                if (invalidated) continue

                // Current bar enters/touches FVG, holds above lower boundary, and shows bullish rejection/engulfing
                val touchedZone = cur.low <= upper && cur.close >= lower
                if (!touchedZone) continue

                val lowerWick = min(cur.open, cur.close) - cur.low
                val bullishRejection = (cur.close > cur.open && (cur.close >= mid || lowerWick >= curBody * 0.55)) ||
                    (cur.close > cur.open && cur.close > prev.high && curBody >= abs(prev.close - prev.open) * 0.9) ||
                    (lowerWick >= curRange * 0.40 && cur.close >= (cur.low + curRange * 0.55))
                if (bullishRejection) return true
            } else {
                if (c2.close >= c2.open) continue
                val gap = c1.low - c3.high
                if (gap < atr * 0.12) continue

                val lower = c3.high
                val upper = c1.low
                val mid = (lower + upper) / 2.0

                var invalidated = false
                for (k in (fvgEnd + 1) until barIdx) {
                    if (closed[k].close > upper) {
                        invalidated = true
                        break
                    }
                }
                if (invalidated) continue

                val touchedZone = cur.high >= lower && cur.close <= upper
                if (!touchedZone) continue

                val upperWick = cur.high - max(cur.open, cur.close)
                val bearishRejection = (cur.close < cur.open && (cur.close <= mid || upperWick >= curBody * 0.55)) ||
                    (cur.close < cur.open && cur.close < prev.low && curBody >= abs(prev.close - prev.open) * 0.9) ||
                    (upperWick >= curRange * 0.40 && cur.close <= (cur.high - curRange * 0.55))
                if (bearishRejection) return true
            }
        }
        return false
    }

    private fun compoundReturn(trades: List<BacktestTrade>): Double {
        var eq = 1.0
        for (t in trades) eq *= (1.0 + t.netReturnPct / 100.0)
        return (eq - 1.0) * 100.0
    }

    private fun emptyErrorReport(config: BacktestConfig, msg: String) = BacktestReport(
        config = config,
        tradeCount = 0,
        winRatePct = 0.0,
        avgProfitPct = 0.0,
        avgLossPct = 0.0,
        profitFactor = 0.0,
        maxDrawdownPct = 0.0,
        expectancyPct = 0.0,
        avgHoldingHours = 0.0,
        totalReturnPct = 0.0,
        benchmarkBuyHoldPct = 0.0,
        inSampleReturnPct = null,
        outOfSampleReturnPct = null,
        outOfSampleWinRatePct = null,
        regimeBreakdown = emptyList(),
        equityCurve = listOf(100.0),
        recentTrades = emptyList(),
        errorMessage = msg
    )
}
