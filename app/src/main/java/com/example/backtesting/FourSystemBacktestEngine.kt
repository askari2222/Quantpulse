package com.example.backtesting

import com.example.analysis.CrtSweepEngine
import com.example.analysis.TradeBias
import com.example.analysis.TradingSystem
import com.example.analysis.TradingSystemsEngine
import com.example.analysis.WickClusterEngine
import com.example.config.Timeframe
import com.example.config.WorkstationSettings
import com.example.data.model.Candle
import com.example.indicators.AdxResult
import com.example.indicators.BollingerBandsResult
import com.example.indicators.IndicatorEngine
import com.example.indicators.MacdResult
import com.example.indicators.MarketStructureSnapshot
import com.example.indicators.StochRsiResult
import com.example.indicators.StructureBias
import com.example.indicators.SupertrendResult
import com.example.indicators.TimeframeIndicatorSnapshot
import com.example.indicators.TrendDirection
import com.example.indicators.VolumeResult
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class FourSystemBacktestCoinStats(
    val symbol: String,
    val tradeCount: Int,
    val wins: Int,
    val losses: Int,
    val winRatePct: Double,
    val netReturnPct: Double
)

data class FourSystemBacktestResult(
    val system: TradingSystem,
    val tradeCount: Int,
    val wins: Int,
    val losses: Int,
    val winRatePct: Double,
    val profitFactor: Double,
    val maxDrawdownPct: Double,
    val expectancyPct: Double,
    val netReturnPct: Double,
    val avgHoldHours: Double,
    val longWins: Int,
    val longLosses: Int,
    val shortWins: Int,
    val shortLosses: Int,
    val equityCurve: List<Double>,
    val perCoin: List<FourSystemBacktestCoinStats>
)

data class FourSystemBacktestReport(
    val lookbackDays: Int,
    val startTimestampMs: Long,
    val endTimestampMs: Long,
    val pairsAnalyzed: Int,
    val totalBarsScanned: Int,
    val results: List<FourSystemBacktestResult>,
    val notes: List<String>,
    val errorMessage: String? = null
)

/**
 * Strictly causal 1-year historical backtester for all 4 concurrent trading systems (S1..S4)
 * across the bundled/cached 4H crypto datasets, with causally aggregated prior-day 1D bars
 * for daily EMA 50/200 bias.
 *
 * Execution model (mirrors live Performance Tracker, zero lookahead):
 * - Signals evaluated only on closed 4H bar t (pivots/bias filtered strictly to <= t).
 * - Prior 1D macro bias uses only fully completed UTC days strictly before bar t's day.
 * - Entries execute at bar t+1 OPEN + adverse slippage + entry fee.
 * - Conservative OHLC exit checks: Stop-Loss checked before Take-Profit on every bar.
 * - 50/50 TP1 -> TP2 runner: hitting TP1 banks 50% and moves SL to break-even + fee buffer.
 * - Max hold timeout closes remaining exposure at bar close minus fee & slippage.
 */
object FourSystemBacktestEngine {

    private data class SimOpenTrade(
        val symbol: String,
        val system: TradingSystem,
        val isLong: Boolean,
        val entryBarIdx: Int,
        val entryTimestampMs: Long,
        val entryFillPrice: Double,
        var currentStopPrice: Double,
        val target1Price: Double,
        val target2Price: Double,
        var tp1Hit: Boolean = false,
        var lockedFirstHalfPct: Double = 0.0
    )

    private data class SimClosedTrade(
        val symbol: String,
        val system: TradingSystem,
        val isLong: Boolean,
        val entryTimestampMs: Long,
        val exitTimestampMs: Long,
        val netReturnPct: Double,
        val holdHours: Double,
        val exitReason: String
    )

    fun runAcrossPairs(
        candlesBySymbol: Map<String, List<Candle>>,
        settings: WorkstationSettings,
        lookbackDays: Int = 365,
        maxHoldBars4h: Int = 84
    ): FourSystemBacktestReport {
        val validMap = candlesBySymbol.filterValues { list -> list.count { it.isClosed } >= 80 }
        if (validMap.isEmpty()) {
            return FourSystemBacktestReport(
                lookbackDays = lookbackDays,
                startTimestampMs = 0L,
                endTimestampMs = 0L,
                pairsAnalyzed = 0,
                totalBarsScanned = 0,
                results = emptyList(),
                notes = emptyList(),
                errorMessage = "Insufficient closed 4H crypto candles to run 1-year backtest."
            )
        }

        val allClosedTrades = mutableListOf<SimClosedTrade>()
        var minStartTs = Long.MAX_VALUE
        var maxEndTs = Long.MIN_VALUE
        var totalBars = 0
        val dayMs = 86_400_000L
        val warmupDays = 240L
        val fee = settings.tradingFeePct / 100.0
        val slippage = settings.slippagePct / 100.0
        val roundTripHalfBuffer = (fee + slippage) * 2.0

        for ((symbol, rawList) in validMap.entries.sortedBy { it.key }) {
            val allClosed4h = rawList.filter { it.isClosed }.sortedBy { it.timestampMs }
            val endTs = allClosed4h.last().timestampMs
            val evalStartTs = endTs - lookbackDays.toLong() * dayMs
            val loadStartTs = evalStartTs - warmupDays * dayMs
            val h4Slice = allClosed4h.filter { it.timestampMs >= loadStartTs }
            if (h4Slice.size < 120) continue

            val full4h = IndicatorEngine.compute(Timeframe.H4, h4Slice, settings) ?: continue
            val d1Candles = aggregate4hToUtcDaily(full4h.closedCandles)
            val full1d = if (d1Candles.size >= 25) IndicatorEngine.compute(Timeframe.D1, d1Candles, settings) else null

            val closed = full4h.closedCandles
            val firstEvalIdx = closed.indexOfFirst { it.timestampMs >= evalStartTs }.coerceAtLeast(35)
            if (firstEvalIdx >= closed.size - 2) continue

            minStartTs = min(minStartTs, closed[firstEvalIdx].timestampMs)
            maxEndTs = max(maxEndTs, closed.last().timestampMs)
            totalBars += (closed.size - 1 - firstEvalIdx).coerceAtLeast(0)

            val openBySys = mutableMapOf<TradingSystem, SimOpenTrade>()
            var lastD1Idx = -1
            var cachedD1Snap: TimeframeIndicatorSnapshot? = null

            for (i in firstEvalIdx until closed.size) {
                val bar = closed[i]

                // 1. Update open simulated trades conservatively on bar i
                val systemsToClose = mutableListOf<TradingSystem>()
                for ((sys, open) in openBySys) {
                    val outcome = evaluateBarExit(
                        open = open,
                        bar = bar,
                        barIdx = i,
                        maxHoldBars = maxHoldBars4h,
                        fee = fee,
                        slippage = slippage,
                        beBuffer = roundTripHalfBuffer
                    )
                    if (outcome != null) {
                        allClosedTrades.add(outcome)
                        systemsToClose.add(sys)
                    }
                }
                systemsToClose.forEach { openBySys.remove(it) }

                // 2. Skip signal check on final bar (need bar i+1 open to enter causally)
                if (i >= closed.lastIndex) continue
                if (openBySys.size == TradingSystem.entries.size) continue

                // Advance completed prior-day index strictly before current bar's UTC day
                if (full1d != null) {
                    val barDayStart = (bar.timestampMs / dayMs) * dayMs
                    var advanced = false
                    while (lastD1Idx + 1 < full1d.closedCandles.size &&
                        full1d.closedCandles[lastD1Idx + 1].timestampMs + dayMs <= barDayStart
                    ) {
                        lastD1Idx++
                        advanced = true
                    }
                    if (advanced && lastD1Idx >= 20) {
                        cachedD1Snap = sliceSnapshotCausal(
                            full = full1d,
                            endIdx = lastD1Idx,
                            windowSize = 140
                        )
                    }
                }

                // 3. Build strictly causal 4H snapshot window ending at bar i (<= 110 bars)
                val htfSnap = sliceSnapshotCausal(full = full4h, endIdx = i, windowSize = 110)
                val price = bar.close
                val wickSetup = WickClusterEngine.analyze(symbol, price, htfSnap, htfSnap, null)
                val crtSetup = CrtSweepEngine.analyze(symbol, price, htfSnap, htfSnap, null)

                val evals = TradingSystemsEngine.evaluateAll(
                    symbol = symbol,
                    currentPrice = price,
                    snap4h = htfSnap,
                    snap1h = htfSnap,
                    snap15m = null,
                    wickSetup = wickSetup,
                    crtSetup = crtSetup,
                    minRiskRewardRatio = settings.minRiskRewardRatio,
                    snap1d = cachedD1Snap
                )

                val nextBar = closed[i + 1]
                for (eval in evals) {
                    if (eval.bias == TradeBias.WAIT) continue
                    if (openBySys.containsKey(eval.system)) continue
                    val isLong = eval.bias == TradeBias.LONG_BIAS
                    val rawEntry = nextBar.open
                    if (rawEntry <= 0.0 || eval.entryPrice <= 0.0) continue

                    val fillEntry = if (isLong) rawEntry * (1.0 + slippage) else rawEntry * (1.0 - slippage)
                    val scale = fillEntry / eval.entryPrice
                    val sl = eval.stopLossPrice * scale
                    val tp1 = eval.target1Price * scale
                    val tp2 = eval.target2Price * scale

                    // Sanity guard against degenerate geometry
                    val validLevels = if (isLong) {
                        sl < fillEntry && tp1 > fillEntry && tp2 > tp1
                    } else {
                        sl > fillEntry && tp1 < fillEntry && tp2 < tp1
                    }
                    if (!validLevels) continue

                    openBySys[eval.system] = SimOpenTrade(
                        symbol = symbol,
                        system = eval.system,
                        isLong = isLong,
                        entryBarIdx = i + 1,
                        entryTimestampMs = nextBar.timestampMs,
                        entryFillPrice = fillEntry,
                        currentStopPrice = sl,
                        target1Price = tp1,
                        target2Price = tp2
                    )
                }
            }
        }

        // Build aligned equity curves chronologically across all closed trades
        val sortedAll = allClosedTrades.sortedBy { it.exitTimestampMs }
        val eqBySys = TradingSystem.entries.associateWith { 100.0 }.toMutableMap()
        val curveBySys = TradingSystem.entries.associateWith { mutableListOf(100.0) }
        val peakBySys = TradingSystem.entries.associateWith { 100.0 }.toMutableMap()
        val maxDdBySys = TradingSystem.entries.associateWith { 0.0 }.toMutableMap()

        for (t in sortedAll) {
            val prev = eqBySys[t.system] ?: 100.0
            val next = (prev * (1.0 + t.netReturnPct / 100.0)).coerceAtLeast(1.0)
            eqBySys[t.system] = next
            val peak = max(peakBySys[t.system] ?: 100.0, next)
            peakBySys[t.system] = peak
            val dd = if (peak > 0.0) ((peak - next) / peak) * 100.0 else 0.0
            maxDdBySys[t.system] = max(maxDdBySys[t.system] ?: 0.0, dd)
            for (sys in TradingSystem.entries) {
                curveBySys[sys]?.add(eqBySys[sys] ?: 100.0)
            }
        }

        val results = TradingSystem.entries.map { sys ->
            val sysTrades = sortedAll.filter { it.system == sys }
            val wins = sysTrades.filter { it.netReturnPct > 0.0 }
            val losses = sysTrades.filter { it.netReturnPct <= 0.0 }
            val winRate = if (sysTrades.isNotEmpty()) (wins.size.toDouble() / sysTrades.size) * 100.0 else 0.0
            val grossWin = wins.sumOf { it.netReturnPct }
            val grossLoss = abs(losses.sumOf { it.netReturnPct })
            val pf = when {
                grossLoss > 1e-9 -> grossWin / grossLoss
                grossWin > 0.0 -> 9.99
                else -> 0.0
            }
            val exp = if (sysTrades.isNotEmpty()) sysTrades.map { it.netReturnPct }.average() else 0.0
            val avgHold = if (sysTrades.isNotEmpty()) sysTrades.map { it.holdHours }.average() else 0.0

            val perCoin = validMap.keys.sorted().map { sym ->
                val ct = sysTrades.filter { it.symbol == sym }
                val cw = ct.count { it.netReturnPct > 0.0 }
                val cl = ct.size - cw
                var coinEq = 100.0
                for (tr in ct) coinEq = (coinEq * (1.0 + tr.netReturnPct / 100.0)).coerceAtLeast(1.0)
                FourSystemBacktestCoinStats(
                    symbol = sym,
                    tradeCount = ct.size,
                    wins = cw,
                    losses = cl,
                    winRatePct = if (ct.isNotEmpty()) (cw.toDouble() / ct.size) * 100.0 else 0.0,
                    netReturnPct = coinEq - 100.0
                )
            }

            // Downsample curve if very large (>180 pts) while preserving start/end
            val rawCurve = curveBySys[sys].orEmpty()
            val compactCurve = downsampleCurve(rawCurve, maxPoints = 180)

            FourSystemBacktestResult(
                system = sys,
                tradeCount = sysTrades.size,
                wins = wins.size,
                losses = losses.size,
                winRatePct = winRate,
                profitFactor = pf,
                maxDrawdownPct = maxDdBySys[sys] ?: 0.0,
                expectancyPct = exp,
                netReturnPct = (eqBySys[sys] ?: 100.0) - 100.0,
                avgHoldHours = avgHold,
                longWins = sysTrades.count { it.isLong && it.netReturnPct > 0.0 },
                longLosses = sysTrades.count { it.isLong && it.netReturnPct <= 0.0 },
                shortWins = sysTrades.count { !it.isLong && it.netReturnPct > 0.0 },
                shortLosses = sysTrades.count { !it.isLong && it.netReturnPct <= 0.0 },
                equityCurve = compactCurve,
                perCoin = perCoin
            )
        }

        val windowLabel = when (lookbackDays) {
            365 -> "1-year"
            730 -> "2-year"
            else -> "${lookbackDays}-day"
        }
        val notes = listOf(
            "Runs the exact live S1–S4 causal rules across all ${validMap.size} crypto pairs on 4H candles + completed prior-day 1D EMA bias.",
            "15m/1H sub-bars are not stored in the $windowLabel archive, so 4H candles stand in for mid-TF checks (S2 CVD remains OHLCV proxy).",
            "Includes ${"%.2f".format(settings.tradingFeePct)}% fee + ${"%.2f".format(settings.slippagePct)}% slippage per side, next-bar open fills, and 50/50 TP1→TP2 trailing BE."
        )

        return FourSystemBacktestReport(
            lookbackDays = lookbackDays,
            startTimestampMs = if (minStartTs == Long.MAX_VALUE) 0L else minStartTs,
            endTimestampMs = if (maxEndTs == Long.MIN_VALUE) 0L else maxEndTs,
            pairsAnalyzed = validMap.size,
            totalBarsScanned = totalBars,
            results = results,
            notes = notes
        )
    }

    private fun evaluateBarExit(
        open: SimOpenTrade,
        bar: Candle,
        barIdx: Int,
        maxHoldBars: Int,
        fee: Double,
        slippage: Double,
        beBuffer: Double
    ): SimClosedTrade? {
        val roundTripFeePct = fee * 200.0

        fun legReturnPct(exitRaw: Double, exitSlipped: Boolean): Double {
            val fillExit = if (!exitSlipped) exitRaw else {
                if (open.isLong) exitRaw * (1.0 - slippage) else exitRaw * (1.0 + slippage)
            }
            val rawPct = if (open.isLong) {
                ((fillExit - open.entryFillPrice) / open.entryFillPrice) * 100.0
            } else {
                ((open.entryFillPrice - fillExit) / open.entryFillPrice) * 100.0
            }
            return rawPct - roundTripFeePct
        }

        val slHit = if (open.isLong) bar.low <= open.currentStopPrice else bar.high >= open.currentStopPrice
        val tp1HitNow = if (open.isLong) bar.high >= open.target1Price else bar.low <= open.target1Price
        val tp2HitNow = if (open.isLong) bar.high >= open.target2Price else bar.low <= open.target2Price
        val holdHours = max(4.0, (bar.timestampMs - open.entryTimestampMs) / 3_600_000.0)

        if (!open.tp1Hit) {
            // Conservative: always evaluate Stop-Loss before Take-Profit if both touch on the same bar
            if (slHit) {
                return SimClosedTrade(
                    symbol = open.symbol,
                    system = open.system,
                    isLong = open.isLong,
                    entryTimestampMs = open.entryTimestampMs,
                    exitTimestampMs = bar.timestampMs,
                    netReturnPct = legReturnPct(open.currentStopPrice, exitSlipped = true),
                    holdHours = holdHours,
                    exitReason = "SL"
                )
            }
            if (tp1HitNow) {
                open.tp1Hit = true
                open.lockedFirstHalfPct = legReturnPct(open.target1Price, exitSlipped = false)
                open.currentStopPrice = if (open.isLong) {
                    open.entryFillPrice * (1.0 + beBuffer)
                } else {
                    open.entryFillPrice * (1.0 - beBuffer)
                }
                if (tp2HitNow) {
                    val secondHalf = legReturnPct(open.target2Price, exitSlipped = false)
                    return SimClosedTrade(
                        symbol = open.symbol,
                        system = open.system,
                        isLong = open.isLong,
                        entryTimestampMs = open.entryTimestampMs,
                        exitTimestampMs = bar.timestampMs,
                        netReturnPct = 0.5 * open.lockedFirstHalfPct + 0.5 * secondHalf,
                        holdHours = holdHours,
                        exitReason = "TP2"
                    )
                }
                return null
            }
        } else {
            // Runner active (50% already banked at TP1)
            if (slHit) {
                val secondHalf = legReturnPct(open.currentStopPrice, exitSlipped = true)
                return SimClosedTrade(
                    symbol = open.symbol,
                    system = open.system,
                    isLong = open.isLong,
                    entryTimestampMs = open.entryTimestampMs,
                    exitTimestampMs = bar.timestampMs,
                    netReturnPct = 0.5 * open.lockedFirstHalfPct + 0.5 * secondHalf,
                    holdHours = holdHours,
                    exitReason = "TP1_BE"
                )
            }
            if (tp2HitNow) {
                val secondHalf = legReturnPct(open.target2Price, exitSlipped = false)
                return SimClosedTrade(
                    symbol = open.symbol,
                    system = open.system,
                    isLong = open.isLong,
                    entryTimestampMs = open.entryTimestampMs,
                    exitTimestampMs = bar.timestampMs,
                    netReturnPct = 0.5 * open.lockedFirstHalfPct + 0.5 * secondHalf,
                    holdHours = holdHours,
                    exitReason = "TP2"
                )
            }
        }

        if (barIdx - open.entryBarIdx >= maxHoldBars) {
            val closePct = legReturnPct(bar.close, exitSlipped = true)
            val totalPct = if (open.tp1Hit) 0.5 * open.lockedFirstHalfPct + 0.5 * closePct else closePct
            return SimClosedTrade(
                symbol = open.symbol,
                system = open.system,
                isLong = open.isLong,
                entryTimestampMs = open.entryTimestampMs,
                exitTimestampMs = bar.timestampMs,
                netReturnPct = totalPct,
                holdHours = holdHours,
                exitReason = if (open.tp1Hit) "TP1_TIME" else "TIME"
            )
        }
        return null
    }

    internal fun aggregate4hToUtcDaily(h4Candles: List<Candle>): List<Candle> {
        val dayMs = 86_400_000L
        val grouped = sortedMapOf<Long, MutableList<Candle>>()
        for (c in h4Candles) {
            if (!c.isClosed) continue
            val dayStart = (c.timestampMs / dayMs) * dayMs
            grouped.getOrPut(dayStart) { mutableListOf() }.add(c)
        }
        val out = ArrayList<Candle>(grouped.size)
        for ((dayStart, bars) in grouped) {
            if (bars.size < 4) continue
            val sorted = bars.sortedBy { it.timestampMs }
            out.add(
                Candle(
                    timestampMs = dayStart,
                    open = sorted.first().open,
                    high = sorted.maxOf { it.high },
                    low = sorted.minOf { it.low },
                    close = sorted.last().close,
                    volume = sorted.sumOf { it.volume },
                    source = sorted.first().source,
                    exchange = sorted.first().exchange,
                    isClosed = true
                )
            )
        }
        return out
    }

    private fun sliceSnapshotCausal(
        full: TimeframeIndicatorSnapshot,
        endIdx: Int,
        windowSize: Int
    ): TimeframeIndicatorSnapshot {
        val start = max(0, endIdx - windowSize + 1)
        val endExcl = endIdx + 1
        val candles = full.closedCandles.subList(start, endExcl)
        val latestPrice = candles.last().close

        // Strict causality: keep only pivots confirmed at or before endIdx, and events at or before endIdx
        val validEvents = full.structure.events
            .filter { it.barIndex in start..endIdx }
            .map { it.copy(barIndex = it.barIndex - start) }
        val validPivots = full.structure.pivots
            .filter { it.confirmedAtIndex <= endIdx && it.pivotIndex >= start }
            .map {
                it.copy(
                    pivotIndex = it.pivotIndex - start,
                    confirmedAtIndex = it.confirmedAtIndex - start
                )
            }
        val causalBiasInt = full.structure.causalBiasByBar.getOrElse(endIdx) { 0 }
        val bias = when {
            causalBiasInt > 0 -> StructureBias.BULLISH
            causalBiasInt < 0 -> StructureBias.BEARISH
            else -> StructureBias.RANGING
        }
        val struct = MarketStructureSnapshot(
            bias = bias,
            pivots = validPivots,
            events = validEvents,
            supportZones = emptyList(),
            resistanceZones = emptyList(),
            lastBosType = validEvents.lastOrNull { it.type.name.endsWith("BOS") }?.type,
            lastChochType = validEvents.lastOrNull { it.type.name.endsWith("CHOCH") }?.type,
            recentLiquiditySweep = validEvents.lastOrNull { it.type.name.endsWith("SWEEP") },
            causalBiasByBar = full.structure.causalBiasByBar.subList(start, endExcl)
        )

        val ema20 = full.ema20.subList(start, endExcl)
        val ema50 = full.ema50.subList(start, endExcl)
        val ema200 = full.ema200.subList(start, endExcl)
        val stDirs = full.supertrend.directions.subList(start, endExcl)
        val macdHist = full.macd.histogram.subList(start, endExcl)
        val rsi = full.rsi14.subList(start, endExcl)

        var score = 0.0
        if (latestPrice > ema20.last()) score += 15.0 else score -= 15.0
        if (ema20.last() > ema50.last()) score += 20.0 else score -= 20.0
        if (ema50.last() > ema200.last()) score += 15.0 else score -= 15.0
        if (stDirs.last() > 0) score += 20.0 else score -= 20.0
        if (macdHist.last() > 0) score += 10.0 else score -= 10.0
        if (rsi.last() >= 53.0) score += 10.0 else if (rsi.last() <= 47.0) score -= 10.0
        when (bias) {
            StructureBias.BULLISH -> score += 10.0
            StructureBias.BEARISH -> score -= 10.0
            StructureBias.RANGING -> {}
        }
        val trendDir = when {
            score >= 22.0 -> TrendDirection.BULLISH
            score <= -22.0 -> TrendDirection.BEARISH
            else -> TrendDirection.NEUTRAL
        }

        return TimeframeIndicatorSnapshot(
            timeframe = full.timeframe,
            closedCandles = candles,
            latestPrice = latestPrice,
            ema9 = full.ema9.subList(start, endExcl),
            ema20 = ema20,
            ema50 = ema50,
            ema100 = full.ema100.subList(start, endExcl),
            ema200 = ema200,
            supertrend = SupertrendResult(
                values = full.supertrend.values.subList(start, endExcl),
                directions = stDirs
            ),
            adx = AdxResult(
                adx = full.adx.adx.subList(start, endExcl),
                plusDi = full.adx.plusDi.subList(start, endExcl),
                minusDi = full.adx.minusDi.subList(start, endExcl)
            ),
            rsi14 = rsi,
            macd = MacdResult(
                macdLine = full.macd.macdLine.subList(start, endExcl),
                signalLine = full.macd.signalLine.subList(start, endExcl),
                histogram = macdHist
            ),
            stochRsi = StochRsiResult(
                k = full.stochRsi.k.subList(start, endExcl),
                d = full.stochRsi.d.subList(start, endExcl)
            ),
            atr14 = full.atr14.subList(start, endExcl),
            bollinger = BollingerBandsResult(
                middle = full.bollinger.middle.subList(start, endExcl),
                upper = full.bollinger.upper.subList(start, endExcl),
                lower = full.bollinger.lower.subList(start, endExcl),
                bandwidthPct = full.bollinger.bandwidthPct.subList(start, endExcl)
            ),
            avgCandleRangePct = full.avgCandleRangePct.subList(start, endExcl),
            historicalVolatilityPct = full.historicalVolatilityPct.subList(start, endExcl),
            volume = VolumeResult(
                volumeSma = full.volume.volumeSma.subList(start, endExcl),
                relativeVolume = full.volume.relativeVolume.subList(start, endExcl),
                obv = full.volume.obv.subList(start, endExcl),
                states = full.volume.states.subList(start, endExcl)
            ),
            structure = struct,
            trendDirection = trendDir,
            trendStrengthScore = score.coerceIn(-100.0, 100.0),
            dataSources = full.dataSources
        )
    }

    private fun downsampleCurve(curve: List<Double>, maxPoints: Int): List<Double> {
        if (curve.size <= maxPoints) return curve
        val out = ArrayList<Double>(maxPoints)
        val step = (curve.size - 1).toDouble() / (maxPoints - 1).toDouble()
        for (i in 0 until maxPoints) {
            val idx = (i * step).toInt().coerceIn(0, curve.lastIndex)
            out.add(curve[idx])
        }
        out[out.lastIndex] = curve.last()
        return out
    }
}
