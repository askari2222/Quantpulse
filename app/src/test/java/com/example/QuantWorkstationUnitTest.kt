package com.example

import com.example.analysis.ArchiveIndexEngine
import com.example.analysis.CrtDirection
import com.example.analysis.CrtSetupStatus
import com.example.analysis.CrtSweepEngine
import com.example.analysis.DecisionEngine
import com.example.analysis.ExpectedMovementEngine
import com.example.analysis.MultiTimeframeEngine
import com.example.analysis.ProbabilityEngine
import com.example.analysis.RiskAnalysisEngine
import com.example.analysis.SignalTrackStatus
import com.example.analysis.SignalTrackerEngine
import com.example.analysis.TradeBias
import com.example.analysis.WickClusterEngine
import com.example.analysis.WickSetupStatus
import com.example.analysis.WickSignalType
import com.example.analysis.WickZoneType
import com.example.backtesting.BacktestConfig
import com.example.backtesting.BacktestPresetStrategy
import com.example.backtesting.BacktestSimulator
import com.example.config.AssetClass
import com.example.config.PairRegistry
import com.example.config.Timeframe
import com.example.config.WorkstationSettings
import com.example.data.local.TrackedSignalEntity
import com.example.data.model.Candle
import com.example.data.parser.DatasetParser
import com.example.data.validator.DatasetValidator
import com.example.indicators.IndicatorEngine
import com.example.indicators.MarketStructureEngine
import com.example.indicators.VolatilityIndicators
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class QuantWorkstationUnitTest {

    private fun generateSyntheticCandles(
        count: Int,
        intervalMs: Long = Timeframe.H1.intervalMs,
        startPrice: Double = 50_000.0,
        driftPerBar: Double = 25.0
    ): List<Candle> {
        val baseTs = 1_700_000_000_000L
        var price = startPrice
        return List(count) { i ->
            val wave = sin(i / 4.0) * 180.0
            val open = price
            val close = (open + driftPerBar + wave).coerceAtLeast(100.0)
            val high = maxOf(open, close) + 120.0
            val low = minOf(open, close) - 110.0
            price = close
            Candle(
                timestampMs = baseTs + i * intervalMs,
                open = open,
                high = high,
                low = low,
                close = close,
                volume = 1000.0 + (i % 7) * 250.0,
                isClosed = true
            )
        }
    }

    @Test
    fun csvParserAndValidatorDetectDuplicatesMissingAndInvalidOhlc() {
        val csv = """
            Date,Open,High,Low,Close,Volume
            2025-01-01 00:00:00,100,105,99,103,500
            2025-01-01 00:00:00,100,105,99,103,510
            2025-01-01 01:00:00,103,108,101,106,600
            2025-01-01 03:00:00,106,110,104,109,700
            2025-01-01 04:00:00,109,105,112,107,800
        """.trimIndent().toByteArray()

        val rows = DatasetParser.parseCsv(csv)
        val headers = rows.first()
        val data = rows.drop(1)
        val mapping = DatasetParser.inferColumnMapping(headers, data.firstOrNull())
        assertTrue(mapping.isComplete)

        val res = DatasetValidator.validateAndBuildCandles(
            symbol = "BTCUSDT",
            timeframe = Timeframe.H1,
            exchange = "Binance",
            rows = data,
            mapping = mapping
        )
        assertEquals(1, res.summary.duplicateTimestampCount)
        assertEquals(1, res.summary.missingCandleCount)
        assertEquals(1, res.summary.invalidOhlcCount)
        assertEquals(3, res.validCandles.size)
    }

    @Test
    fun marketStructureHasZeroLookaheadBias() {
        val fullCandles = generateSyntheticCandles(120)
        val atrFull = VolatilityIndicators.atr(fullCandles, 14)
        val snapFull = MarketStructureEngine.analyze(fullCandles, atrFull, leftBars = 3, rightBars = 3)

        val prefixCut = 80
        val prefixCandles = fullCandles.take(prefixCut)
        val atrPrefix = VolatilityIndicators.atr(prefixCandles, 14)
        val snapPrefix = MarketStructureEngine.analyze(prefixCandles, atrPrefix, leftBars = 3, rightBars = 3)

        // Causal bias and structure events at t <= 79 must be identical regardless of future bars 80..119
        for (t in 0 until prefixCut) {
            assertEquals(
                "Causal bias at bar $t changed when future bars were added!",
                snapPrefix.causalBiasByBar[t],
                snapFull.causalBiasByBar[t]
            )
        }
        val prefixEvents = snapPrefix.events.map { it.barIndex to it.type }
        val fullEventsUpToCut = snapFull.events.filter { it.barIndex < prefixCut }.map { it.barIndex to it.type }
        assertEquals(prefixEvents, fullEventsUpToCut)
    }

    @Test
    fun probabilityEngineNormalizesTo100AndFlagsInsufficientData() {
        val settings = WorkstationSettings(minComparableSamples = 20)

        // Short dataset -> INSUFFICIENT DATA
        val short1h = generateSyntheticCandles(25, Timeframe.H1.intervalMs)
        val shortSnap = IndicatorEngine.compute(Timeframe.H1, short1h, settings)!!
        val shortMtf = MultiTimeframeEngine.analyze(null, shortSnap, null)
        val shortProb = ProbabilityEngine.evaluate(null, shortSnap, null, shortMtf, settings)
        assertTrue(shortProb.horizons.all { it.insufficientData })

        // Deep dataset -> normalized probabilities summing to 100%
        val deep4h = generateSyntheticCandles(160, Timeframe.H4.intervalMs, driftPerBar = 45.0)
        val deep1h = generateSyntheticCandles(260, Timeframe.H1.intervalMs, driftPerBar = 15.0)
        val deep15m = generateSyntheticCandles(200, Timeframe.M15.intervalMs, driftPerBar = -8.0)

        val s4h = IndicatorEngine.compute(Timeframe.H4, deep4h, settings)
        val s1h = IndicatorEngine.compute(Timeframe.H1, deep1h, settings)
        val s15m = IndicatorEngine.compute(Timeframe.M15, deep15m, settings)

        val mtf = MultiTimeframeEngine.analyze(s4h, s1h, s15m)
        val suite = ProbabilityEngine.evaluate(s4h, s1h, s15m, mtf, settings)
        assertEquals(4, suite.horizons.size)
        suite.horizons.forEach { h ->
            val sum = h.probUpPct + h.probDownPct + h.probSidewaysPct
            assertEquals(100.0, sum, 0.05)
            assertFalse(h.insufficientData)
        }

        // Conflicting 15m bearish vs 4H/1H bullish must result in WAIT (pullback guardrail)
        val moves = ExpectedMovementEngine.calculate(deep1h.last().close, s1h, suite)
        val risk = RiskAnalysisEngine.calculate(deep1h.last().close, s1h, mtf, suite, settings)
        val decision = DecisionEngine.evaluate(
            currentPrice = deep1h.last().close,
            snap4h = s4h,
            snap1h = s1h,
            snap15m = s15m,
            mtf = mtf,
            probSuite = suite,
            movements = moves,
            risk = risk,
            healthRow = null,
            settings = settings
        )
        assertEquals(TradeBias.WAIT, decision.bias)
    }

    @Test
    fun backtestSimulatorRunsChronologicallyWithWalkForward() {
        val settings = WorkstationSettings()
        val candles = generateSyntheticCandles(240, Timeframe.H1.intervalMs, driftPerBar = 12.0)
        val report = BacktestSimulator.run(
            candles = candles,
            config = BacktestConfig(
                symbol = "BTCUSDT",
                timeframe = Timeframe.H1,
                strategy = BacktestPresetStrategy.CHOCH_SUPERTREND,
                useWalkForwardSplit = true
            ),
            settings = settings
        )
        assertTrue(report.errorMessage == null)
        assertTrue(report.equityCurve.isNotEmpty())
        assertTrue(report.inSampleReturnPct != null)
        assertTrue(report.outOfSampleReturnPct != null)
    }

    @Test
    fun archiveIndexComparesLiveAgainstFullHistoryAndShortBacktestRuns() {
        val settings = WorkstationSettings()
        val full4h = generateSyntheticCandles(400, Timeframe.H4.intervalMs, driftPerBar = 18.0)
        val index = ArchiveIndexEngine.buildIndexFromCandles("BTCUSDT", full4h)
        assertNotNull(index)

        val liveSnap4h = IndicatorEngine.compute(Timeframe.H4, full4h.takeLast(160), settings)!!
        val comparison = ArchiveIndexEngine.compareLiveAgainstArchive(index!!, liveSnap4h, settings)
        assertNotNull(comparison)
        assertEquals(400, comparison!!.archiveBarsCount)
        assertTrue(comparison.matchedSampleCount in 10..45)
        assertEquals(100.0, comparison.probUp24hPct + comparison.probDown24hPct + comparison.probSideways24hPct, 0.1)
        assertTrue(comparison.topHistoricalMatches.isNotEmpty())

        val bearCandles = generateSyntheticCandles(220, Timeframe.H4.intervalMs, driftPerBar = -22.0)
        val shortReport = BacktestSimulator.run(
            candles = bearCandles,
            config = BacktestConfig(
                symbol = "BTCUSDT",
                timeframe = Timeframe.H4,
                strategy = BacktestPresetStrategy.BEARISH_CHOCH_SUPERTREND,
                useWalkForwardSplit = true
            ),
            settings = settings
        )
        assertTrue(shortReport.errorMessage == null)
    }

    @Test
    fun signalTrackerEvaluatesTargetsAndComputesSummary() {
        val settings = WorkstationSettings(tradingFeePct = 0.1, slippagePct = 0.05)
        val openLong = TrackedSignalEntity(
            id = 1L,
            symbol = "BTCUSDT",
            direction = TradeBias.LONG_BIAS.name,
            isAutoLogged = true,
            entryPrice = 100.0,
            stopLossPrice = 95.0,
            target1Price = 108.0,
            target2Price = 114.0,
            supportingProbPct = 66.0,
            mtfScore = 85,
            status = SignalTrackStatus.OPEN.code,
            openedAtMs = 1_000_000L,
            lastCheckedAtMs = 1_000_000L,
            bestPriceSeen = 100.0,
            worstPriceSeen = 100.0
        )

        val tp1Candle = Candle(
            timestampMs = 1_900_000L,
            open = 101.0,
            high = 109.0,
            low = 99.0,
            close = 107.0,
            volume = 500.0,
            isClosed = true
        )
        val runnerOpen = SignalTrackerEngine.evaluateOpenSignal(
            signal = openLong,
            candlesSinceOpen = listOf(tp1Candle),
            currentPrice = 107.0,
            nowMs = 2_000_000L,
            settings = settings
        )
        // Hitting TP1 (108) banks 50% and keeps the remaining 50% runner open toward TP2 (114)
        assertEquals(SignalTrackStatus.OPEN.code, runnerOpen.status)
        assertTrue(SignalTrackerEngine.hasHitTp1(true, runnerOpen.target1Price, runnerOpen.bestPriceSeen))
        assertTrue(runnerOpen.stopLossPrice >= 103.5)
        assertTrue(runnerOpen.unrealizedPnlPct > 7.0)

        // Runner reaches TP2 (114) -> closes HIT_TP2 with blended 50% @ TP1 (+7.7%) + 50% @ TP2 (+13.7%) = +10.7%
        val tp2Candle = Candle(
            timestampMs = 2_800_000L,
            open = 107.5,
            high = 114.5,
            low = 106.5,
            close = 114.0,
            volume = 600.0,
            isClosed = true
        )
        val resolvedTp2 = SignalTrackerEngine.evaluateOpenSignal(
            signal = runnerOpen,
            candlesSinceOpen = listOf(tp2Candle),
            currentPrice = 114.0,
            nowMs = 3_000_000L,
            settings = settings
        )
        assertEquals(SignalTrackStatus.HIT_TP2.code, resolvedTp2.status)
        assertEquals(10.7, resolvedTp2.realizedPnlPct ?: 0.0, 0.05)

        // If instead runner pulls back to protected SL after TP1 -> closes HIT_TP1 with blended winning return
        val pullbackCandle = Candle(
            timestampMs = 2_800_000L,
            open = 107.0,
            high = 107.2,
            low = 102.0,
            close = 102.5,
            volume = 550.0,
            isClosed = true
        )
        val resolvedTp1Pullback = SignalTrackerEngine.evaluateOpenSignal(
            signal = runnerOpen,
            candlesSinceOpen = listOf(pullbackCandle),
            currentPrice = 102.5,
            nowMs = 3_000_000L,
            settings = settings
        )
        assertEquals(SignalTrackStatus.HIT_TP1.code, resolvedTp1Pullback.status)
        assertTrue((resolvedTp1Pullback.realizedPnlPct ?: 0.0) > 5.0)

        val openShort = openLong.copy(
            id = 2L,
            symbol = "ETHUSDT",
            direction = TradeBias.SHORT_BIAS.name,
            stopLossPrice = 105.0,
            target1Price = 92.0,
            target2Price = 86.0
        )
        val resolvedSl = SignalTrackerEngine.evaluateOpenSignal(
            signal = openShort,
            candlesSinceOpen = emptyList(),
            currentPrice = 106.0,
            nowMs = 2_000_000L,
            settings = settings
        )
        assertEquals(SignalTrackStatus.HIT_SL.code, resolvedSl.status)
        assertTrue((resolvedSl.realizedPnlPct ?: 0.0) < -5.0)

        val summary = SignalTrackerEngine.summarize(listOf(resolvedTp2, resolvedSl))
        assertEquals(2, summary.closedCount)
        assertEquals(1, summary.winsCount)
        assertEquals(1, summary.lossesCount)
        assertEquals(50.0, summary.winRatePct, 0.01)
        assertEquals(3, summary.equityCurve.size)
    }

    @Test
    fun riskBoundsIgnoreDistantResistanceAndRecalibrateExtremeSignal() {
        val settings = WorkstationSettings()
        // Price rallies to $10, then drops sharply to ~$6.83 — leaving an old resistance high ~45% above current price
        val rally = generateSyntheticCandles(70, Timeframe.H1.intervalMs, startPrice = 7.0, driftPerBar = 0.045)
        val drop = generateSyntheticCandles(70, Timeframe.H1.intervalMs, startPrice = 10.1, driftPerBar = -0.047)
            .mapIndexed { idx, c -> c.copy(timestampMs = rally.last().timestampMs + (idx + 1) * Timeframe.H1.intervalMs) }
        val combined = rally + drop
        val snap = IndicatorEngine.compute(Timeframe.H1, combined, settings)!!
        val mtf = MultiTimeframeEngine.analyze(null, snap, null)
        val suite = ProbabilityEngine.evaluate(null, snap, null, mtf, settings)

        val currentPrice = combined.last().close
        val risk = RiskAnalysisEngine.calculate(currentPrice, snap, mtf, suite, settings)!!

        val slPct = (kotlin.math.abs(risk.invalidationLevel - currentPrice) / currentPrice) * 100.0
        val tp1Pct = (kotlin.math.abs(risk.target1Price - currentPrice) / currentPrice) * 100.0
        val tp2Pct = (kotlin.math.abs(risk.target2Price - currentPrice) / currentPrice) * 100.0

        // Stop loss must be capped <= 6%, TP1 = 1.5R (<= 9%), TP2 = 2.5R (<= 15%)
        assertTrue("Expected SL <= 6.05%, got $slPct%", slPct <= 6.05)
        assertTrue("Expected TP1 <= 9.1%, got $tp1Pct%", tp1Pct <= 9.1)
        assertTrue("Expected TP2 <= 15.1%, got $tp2Pct%", tp2Pct <= 15.1)
        assertEquals(1.5, risk.riskRewardRatio, 0.05)

        // Legacy LINKUSDT-style extreme open signal ($6.826 entry, $9.45 SL, $0.267 TP2) is recalibrated cleanly
        val extremeLegacy = TrackedSignalEntity(
            id = 2L,
            symbol = "LINKUSDT",
            direction = TradeBias.SHORT_BIAS.name,
            isAutoLogged = true,
            entryPrice = 6.8260,
            stopLossPrice = 9.4497,
            target1Price = 2.8904,
            target2Price = 0.26673,
            supportingProbPct = 62.0,
            mtfScore = 80,
            status = SignalTrackStatus.OPEN.code,
            openedAtMs = 1_000_000L,
            lastCheckedAtMs = 1_000_000L,
            bestPriceSeen = 6.8160,
            worstPriceSeen = 6.8650
        )
        val repaired = SignalTrackerEngine.recalibrateExtremeLevels(extremeLegacy, risk, 2_000_000L)
        val repairedSlPct = ((repaired.stopLossPrice - repaired.entryPrice) / repaired.entryPrice) * 100.0
        val repairedTp2Pct = ((repaired.entryPrice - repaired.target2Price) / repaired.entryPrice) * 100.0
        assertTrue("Repaired SL should be <= 6.05%, got $repairedSlPct%", repairedSlPct <= 6.05)
        assertTrue("Repaired TP2 should be <= 15.1%, got $repairedTp2Pct%", repairedTp2Pct <= 15.1)
        assertTrue(repaired.target2Price > 5.5)
    }

    @Test
    fun wickClusterEngineDetectsDemandSweepReclaimBuyAndSupplySweepRejectSell() {
        val settings = WorkstationSettings()
        val baseTs = 1_700_000_000_000L
        val h1 = Timeframe.H1.intervalMs
        val m15 = Timeframe.M15.intervalMs

        // Build 34 1H bars: consolidate 101..104 while stamping 3 distinct lower wicks around 99.8..100.8 (Demand Wick Cluster)
        val bars1h = MutableList(34) { idx ->
            val o = 102.0 + (idx % 3) * 0.4
            val c = o + if (idx % 2 == 0) 0.5 else -0.4
            Candle(
                timestampMs = baseTs + idx * h1,
                open = o,
                high = maxOf(o, c) + 0.35,
                low = minOf(o, c) - 0.30,
                close = c,
                volume = 1000.0,
                isClosed = true
            )
        }
        // Stamp 3 prominent lower rejection wicks clustering at 99.7..100.8
        bars1h[22] = Candle(baseTs + 22 * h1, open = 101.6, high = 102.1, low = 99.8, close = 101.8, volume = 1800.0, isClosed = true)
        bars1h[26] = Candle(baseTs + 26 * h1, open = 101.4, high = 102.0, low = 99.7, close = 101.7, volume = 1900.0, isClosed = true)
        bars1h[29] = Candle(baseTs + 29 * h1, open = 101.5, high = 102.2, low = 99.9, close = 101.9, volume = 1750.0, isClosed = true)

        // Append sweep bar below 99.7 followed by bullish reclaim close at 101.6
        bars1h.add(Candle(baseTs + 34 * h1, open = 101.2, high = 101.4, low = 99.2, close = 99.9, volume = 2100.0, isClosed = true))
        bars1h.add(Candle(baseTs + 35 * h1, open = 99.9, high = 102.0, low = 99.3, close = 101.6, volume = 2600.0, isClosed = true))

        val snap1h = IndicatorEngine.compute(Timeframe.H1, bars1h, settings)!!
        val last1hTs = bars1h.last().timestampMs
        val bars15m = generateSyntheticCandles(30, m15, startPrice = 101.0, driftPerBar = 0.02).toMutableList()
        bars15m.add(Candle(last1hTs - 2 * m15, open = 100.8, high = 100.9, low = 99.2, close = 99.8, volume = 700.0, isClosed = true))
        bars15m.add(Candle(last1hTs - 1 * m15, open = 99.8, high = 101.2, low = 99.5, close = 101.0, volume = 950.0, isClosed = true))
        bars15m.add(Candle(last1hTs, open = 101.0, high = 101.9, low = 100.6, close = 101.6, volume = 1100.0, isClosed = true))
        val snap15m = IndicatorEngine.compute(Timeframe.M15, bars15m, settings)!!

        val buyAnalysis = WickClusterEngine.analyze(
            symbol = "ETHUSDT",
            currentPrice = 101.6,
            snap4h = null,
            snap1h = snap1h,
            snap15m = snap15m
        )
        assertEquals(WickSignalType.BUY, buyAnalysis.signal)
        assertEquals(WickSetupStatus.BUY_SIGNAL, buyAnalysis.status)
        assertEquals(WickZoneType.DEMAND, buyAnalysis.activeZone?.type)
        assertTrue((buyAnalysis.activeZone?.wickCount ?: 0) >= 2)
        assertTrue((buyAnalysis.estimatedRiskReward ?: 0.0) >= 1.5)

        // Supply Wick Cluster test: 3 upper wicks at 110.2..111.4, sweep up to 111.9, bearish rejection close at 109.6
        val supplyBars = MutableList(34) { idx ->
            val o = 108.0 + (idx % 3) * 0.3
            val c = o + if (idx % 2 == 0) 0.4 else -0.35
            Candle(baseTs + idx * h1, o, maxOf(o, c) + 0.3, minOf(o, c) - 0.3, c, 1000.0, isClosed = true)
        }
        supplyBars[21] = Candle(baseTs + 21 * h1, open = 109.4, high = 111.3, low = 109.1, close = 109.3, volume = 1800.0, isClosed = true)
        supplyBars[25] = Candle(baseTs + 25 * h1, open = 109.5, high = 111.4, low = 109.2, close = 109.3, volume = 1850.0, isClosed = true)
        supplyBars[29] = Candle(baseTs + 29 * h1, open = 109.6, high = 111.2, low = 109.0, close = 109.4, volume = 1900.0, isClosed = true)
        supplyBars.add(Candle(baseTs + 34 * h1, open = 109.5, high = 111.9, low = 109.4, close = 111.2, volume = 2200.0, isClosed = true))
        supplyBars.add(Candle(baseTs + 35 * h1, open = 111.2, high = 111.7, low = 109.3, close = 109.6, volume = 2500.0, isClosed = true))
        val snapSupply = IndicatorEngine.compute(Timeframe.H1, supplyBars, settings)!!

        val sellAnalysis = WickClusterEngine.analyze(
            symbol = "SOLUSDT",
            currentPrice = 109.6,
            snap4h = null,
            snap1h = snapSupply,
            snap15m = null
        )
        assertEquals(WickSignalType.SELL, sellAnalysis.signal)
        assertEquals(WickSetupStatus.SELL_SIGNAL, sellAnalysis.status)
        assertEquals(WickZoneType.SUPPLY, sellAnalysis.activeZone?.type)
        assertTrue((sellAnalysis.estimatedRiskReward ?: 0.0) >= 1.5)
    }

    @Test
    fun backtestSimulatorSupportsWickClusterBuyAndSellStrategies() {
        val settings = WorkstationSettings()
        val baseTs = 1_700_000_000_000L
        val h1 = Timeframe.H1.intervalMs
        val series = MutableList(50) { idx ->
            val o = 102.0 + (idx % 3) * 0.3
            val c = o + if (idx % 2 == 0) 0.3 else -0.25
            Candle(baseTs + idx * h1, o, maxOf(o, c) + 0.25, minOf(o, c) - 0.25, c, 1000.0, isClosed = true)
        }
        // Cluster 3 lower wicks near 100.0 -> sweep to 99.3 -> bullish reclaim close at 101.6 -> rally
        series[32] = Candle(baseTs + 32 * h1, 101.6, 102.0, 99.8, 101.8, 1700.0, isClosed = true)
        series[36] = Candle(baseTs + 36 * h1, 101.5, 102.1, 99.7, 101.7, 1800.0, isClosed = true)
        series[40] = Candle(baseTs + 40 * h1, 101.4, 102.0, 99.9, 101.7, 1750.0, isClosed = true)
        var nextTs = baseTs + 50 * h1
        series.add(Candle(nextTs, 101.2, 101.3, 99.3, 99.9, 2000.0, isClosed = true))
        series.add(Candle(nextTs + h1, 99.9, 102.1, 99.4, 101.7, 2500.0, isClosed = true))
        val tail = List(25) { idx ->
            val ts = nextTs + (2 + idx) * h1
            val o = 101.7 + idx * 0.35
            Candle(ts, o, o + 0.7, o - 0.2, o + 0.45, 1200.0, isClosed = true)
        }
        series.addAll(tail)

        val buyReport = BacktestSimulator.run(
            candles = series,
            config = BacktestConfig(
                symbol = "ETHUSDT",
                timeframe = Timeframe.H1,
                strategy = BacktestPresetStrategy.WICK_CLUSTER_BUY,
                useWalkForwardSplit = true
            ),
            settings = settings
        )
        assertTrue(buyReport.errorMessage == null)
        assertTrue("Expected at least 1 causal Wick Cluster BUY trade", buyReport.tradeCount >= 1)

        val sellReport = BacktestSimulator.run(
            candles = series,
            config = BacktestConfig(
                symbol = "ETHUSDT",
                timeframe = Timeframe.H1,
                strategy = BacktestPresetStrategy.WICK_CLUSTER_SELL,
                useWalkForwardSplit = true
            ),
            settings = settings
        )
        assertTrue(sellReport.errorMessage == null)
    }

    @Test
    fun antiUTurnBreakEvenAndProfitLockProtectFavorableTrades() {
        val settings = WorkstationSettings(tradingFeePct = 0.1, slippagePct = 0.05) // 0.30% round-trip
        val openTs = 2_000_000L
        val m15 = Timeframe.M15.intervalMs

        // Pre-entry bar with deep wick below SL must NOT falsely trigger SL
        val preEntryBar = Candle(
            timestampMs = openTs - m15,
            open = 100.0,
            high = 101.0,
            low = 90.0,
            close = 100.0,
            volume = 500.0,
            isClosed = true
        )

        val openLong = TrackedSignalEntity(
            id = 10L,
            symbol = "BTCUSDT",
            direction = TradeBias.LONG_BIAS.name,
            isAutoLogged = true,
            entryPrice = 100.0,
            stopLossPrice = 95.0,
            target1Price = 110.0, // TP1 distance = 10.0 -> 55% = 105.5, 78% = 107.8
            target2Price = 118.0,
            supportingProbPct = 68.0,
            mtfScore = 88,
            status = SignalTrackStatus.OPEN.code,
            openedAtMs = openTs,
            lastCheckedAtMs = openTs,
            bestPriceSeen = 100.0,
            worstPriceSeen = 100.0
        )

        // 1) Move +60% toward TP1 (106.0) then U-turn to 99.0 -> must close as BREAKEVEN above entry (not HIT_SL at 95)
        val pushTo60 = Candle(openTs + m15, 100.2, 106.0, 99.8, 105.2, 800.0, isClosed = true)
        val uturnTo99 = Candle(openTs + 2 * m15, 105.0, 105.1, 99.0, 99.5, 900.0, isClosed = true)
        val beClosed = SignalTrackerEngine.evaluateOpenSignal(
            signal = openLong,
            candlesSinceOpen = listOf(preEntryBar, pushTo60, uturnTo99),
            currentPrice = 99.5,
            nowMs = openTs + 3 * m15,
            settings = settings
        )
        assertEquals(SignalTrackStatus.BREAKEVEN.code, beClosed.status)
        assertTrue("Expected protected SL > 100.0, was ${beClosed.stopLossPrice}", beClosed.stopLossPrice > 100.0)
        assertTrue("Expected near-zero/positive net return on Break-Even, was ${beClosed.realizedPnlPct}", (beClosed.realizedPnlPct ?: -99.0) >= -0.05)

        // 2) Move +82% toward TP1 (108.2) then U-turn to 103.5 -> must close as HIT_TRAIL_PROFIT (> +4% net)
        val pushTo82 = Candle(openTs + m15, 100.5, 108.2, 100.1, 107.6, 950.0, isClosed = true)
        val uturnTo1035 = Candle(openTs + 2 * m15, 107.4, 107.5, 103.5, 103.8, 850.0, isClosed = true)
        val trailClosed = SignalTrackerEngine.evaluateOpenSignal(
            signal = openLong,
            candlesSinceOpen = listOf(preEntryBar, pushTo82, uturnTo1035),
            currentPrice = 103.8,
            nowMs = openTs + 3 * m15,
            settings = settings
        )
        assertEquals(SignalTrackStatus.HIT_TRAIL_PROFIT.code, trailClosed.status)
        assertTrue("Expected Trail SL at ~104.5, was ${trailClosed.stopLossPrice}", trailClosed.stopLossPrice >= 104.4)
        assertTrue("Expected profitable trail exit > +3.5%, was ${trailClosed.realizedPnlPct}", (trailClosed.realizedPnlPct ?: 0.0) > 3.5)

        // 3) Verify BacktestConfig supports useBreakEvenProtection flag cleanly
        val btCandles = generateSyntheticCandles(160, Timeframe.H1.intervalMs, driftPerBar = 8.0)
        val btReport = BacktestSimulator.run(
            candles = btCandles,
            config = BacktestConfig(
                symbol = "BTCUSDT",
                timeframe = Timeframe.H1,
                strategy = BacktestPresetStrategy.CHOCH_SUPERTREND,
                useBreakEvenProtection = true
            ),
            settings = settings
        )
        assertTrue(btReport.errorMessage == null)
    }

    @Test
    fun usStockWatchlistContainsAll29TickersAndSupportsWickClusterStrategy() {
        val settings = WorkstationSettings(customStocksCsv = "META, GOOGL")
        val defaults = PairRegistry.defaultUsStocks
        assertEquals(29, defaults.size)
        assertTrue(defaults.all { it.assetClass == AssetClass.US_STOCK })
        val expected = listOf(
            "AAPL", "TSLA", "TSM", "SPCX", "MSTZ", "CRCL", "CBRS", "AMAT", "SMCI", "BE",
            "APLD", "ASML", "AMD", "MRVL", "AVGO", "KLAC", "LRCX", "MSFT", "NFLX", "NOW",
            "NVDA", "PLTR", "POET", "QCOM", "ARM", "RTX", "INTC", "ZM", "MU"
        )
        assertEquals(expected, defaults.map { it.symbol })
        assertEquals(31, settings.allStockPairs().size)
        assertEquals(8, settings.allCryptoPairs().size)
        assertEquals(39, settings.allSupportedPairs().size)

        // Verify Tracker separates Crypto and US Stocks equity curves cleanly
        val cryptoWin = TrackedSignalEntity(
            id = 101L, symbol = "BTCUSDT", direction = TradeBias.LONG_BIAS.name, isAutoLogged = true,
            entryPrice = 100.0, stopLossPrice = 95.0, target1Price = 110.0, target2Price = 115.0,
            supportingProbPct = 65.0, mtfScore = 80, status = SignalTrackStatus.HIT_TP1.code,
            openedAtMs = 1_000L, lastCheckedAtMs = 2_000L, closedAtMs = 2_000L,
            exitPrice = 110.0, bestPriceSeen = 110.0, worstPriceSeen = 100.0, realizedPnlPct = 5.0
        )
        val stockWin = cryptoWin.copy(id = 102L, symbol = "NVDA", closedAtMs = 3_000L, realizedPnlPct = 3.0)
        val dualSummary = SignalTrackerEngine.summarize(listOf(cryptoWin, stockWin))
        assertEquals(1, dualSummary.cryptoClosedCount)
        assertEquals(1, dualSummary.stockClosedCount)
        assertEquals(3, dualSummary.cryptoEquityCurve.size)
        assertEquals(3, dualSummary.stockEquityCurve.size)
        assertEquals(5.0, dualSummary.cryptoCompoundedReturnPct, 0.01)
        assertEquals(3.0, dualSummary.stockCompoundedReturnPct, 0.01)
    }

    @Test
    fun crtSweepHighlighterAndConfluenceGateFilterLowQualityTrades() {
        val settings = WorkstationSettings(requireCrtConfluence = true)
        val baseTs = 1_700_000_000_000L
        val h4 = Timeframe.H4.intervalMs
        val m15 = Timeframe.M15.intervalMs

        // Build 20 closed 4H candles ending with a clean Bullish CRT (C1 = 100..110, C2 sweeps 98.2 and closes 102.2)
        val bars4h = MutableList(18) { i ->
            Candle(baseTs + i * h4, 102.0 + (i % 2), 106.5, 101.2, 103.5 + ((i + 1) % 2), 1000.0, isClosed = true)
        }
        // C1 range candle: High=110, Low=100, Eq=105
        bars4h.add(Candle(baseTs + 18 * h4, 102.0, 110.0, 100.0, 104.5, 1200.0, isClosed = true))
        // C2 manipulation candle: sweeps below 100 down to 98.2, closes back inside at 102.2
        bars4h.add(Candle(baseTs + 19 * h4, 104.5, 105.0, 98.2, 102.2, 2200.0, isClosed = true))
        val snap4hBull = IndicatorEngine.compute(Timeframe.H4, bars4h, settings)

        // 15M candles after C2 start containing a bullish FVG displacement (b1.high=100.0 < b3.low=101.2)
        val c2Start = baseTs + 19 * h4
        val bars15m = MutableList(20) { i ->
            Candle(c2Start - (20 - i) * m15, 102.0, 102.6, 101.4, 102.1, 400.0, isClosed = true)
        }
        bars15m.add(Candle(c2Start + 1 * m15, 99.6, 100.0, 98.2, 99.5, 900.0, isClosed = true))
        bars15m.add(Candle(c2Start + 2 * m15, 99.5, 102.0, 99.4, 101.8, 1400.0, isClosed = true))
        bars15m.add(Candle(c2Start + 3 * m15, 101.8, 102.5, 101.2, 102.2, 1100.0, isClosed = true))
        val snap15m = IndicatorEngine.compute(Timeframe.M15, bars15m, settings)

        val crtBull = CrtSweepEngine.analyze("BTCUSDT", 102.2, snap4hBull, null, snap15m)
        assertEquals(CrtDirection.BULLISH, crtBull.direction)
        assertEquals(CrtSetupStatus.CONFIRMED_BULLISH, crtBull.status)
        assertTrue(crtBull.hasFvgConfirmation)
        assertEquals(105.0, crtBull.c1Equilibrium ?: 0.0, 0.01)

        // Breakout close outside C1 range MUST invalidate CRT
        val breakout4h = bars4h.dropLast(1) + Candle(baseTs + 19 * h4, 104.5, 105.0, 97.5, 98.2, 2400.0, isClosed = true)
        val snap4hBreak = IndicatorEngine.compute(Timeframe.H4, breakout4h, settings)
        val crtInvalid = CrtSweepEngine.analyze("BTCUSDT", 98.2, snap4hBreak, null, null)
        assertEquals(CrtSetupStatus.INVALIDATED, crtInvalid.status)

        // Bearish CRT: C2 sweeps above C1 High (110) to 112.0, closes back inside at 107.8
        val bear4h = bars4h.dropLast(1) + Candle(baseTs + 19 * h4, 104.5, 112.0, 104.0, 107.8, 2100.0, isClosed = true)
        val snap4hBear = IndicatorEngine.compute(Timeframe.H4, bear4h, settings)
        val crtBear = CrtSweepEngine.analyze("ETHUSDT", 107.8, snap4hBear, null, null)
        assertEquals(CrtDirection.BEARISH, crtBear.direction)
        assertEquals(CrtSetupStatus.SWEEP_BEARISH, crtBear.status)

        // Confluence Gate test: Wick-only BUY blocked when requireCrtConfluence = true, passes when CRT aligns
        val deep1h = List(160) { i ->
            val p = 100.0 + i * 0.03 + sin(i / 4.0) * 0.45
            Candle(
                timestampMs = baseTs + i * Timeframe.H1.intervalMs,
                open = p - 0.15,
                high = p + 0.55,
                low = p - 0.55,
                close = p + 0.15,
                volume = 1200.0 + (i % 5) * 150.0,
                isClosed = true
            )
        }
        val s1h = IndicatorEngine.compute(Timeframe.H1, deep1h, settings)!!
        val mtf = MultiTimeframeEngine.analyze(snap4hBull, s1h, snap15m)
        val prob = ProbabilityEngine.evaluate(snap4hBull, s1h, snap15m, mtf, settings)
        val moves = ExpectedMovementEngine.calculate(102.2, s1h, prob)
        val risk = RiskAnalysisEngine.calculate(102.2, s1h, mtf, prob, settings, null, crtBull)

        val fakeWickBuy = com.example.analysis.WickClusterAnalysis(
            symbol = "BTCUSDT",
            currentPrice = 102.2,
            anchorTimeframeCode = "1H",
            signal = WickSignalType.BUY,
            status = WickSetupStatus.BUY_SIGNAL,
            activeZone = com.example.analysis.WickClusterZone(
                type = WickZoneType.DEMAND,
                zoneLow = 99.5,
                zoneHigh = 101.0,
                midpoint = 100.25,
                wickCount = 3,
                clusterStrength = 82,
                avgRelativeVolume = 1.4,
                firstTouchTimestampMs = baseTs,
                lastTouchTimestampMs = baseTs + 4 * h4,
                lastTouchBarIndex = 10
            ),
            invalidationLevel = 98.0,
            target1Price = 109.0,
            target2Price = 113.0,
            estimatedRiskReward = 1.62
        )

        val blocked = DecisionEngine.evaluate(
            currentPrice = 102.2,
            snap4h = snap4hBreak,
            snap1h = s1h,
            snap15m = snap15m,
            mtf = mtf,
            probSuite = prob,
            movements = moves,
            risk = risk,
            healthRow = null,
            settings = settings,
            wickSetup = fakeWickBuy,
            crtSetup = crtInvalid
        )
        assertEquals(TradeBias.WAIT, blocked.bias)

        val allowedConfluence = DecisionEngine.evaluate(
            currentPrice = 102.2,
            snap4h = snap4hBull,
            snap1h = s1h,
            snap15m = snap15m,
            mtf = mtf,
            probSuite = prob,
            movements = moves,
            risk = risk,
            healthRow = null,
            settings = settings,
            wickSetup = fakeWickBuy,
            crtSetup = crtBull
        )
        assertEquals(TradeBias.LONG_BIAS, allowedConfluence.bias)
    }

    @Test
    fun fourHighHitRateSystemsEvaluateAndTrackIndependently() {
        val settings = WorkstationSettings()
        val baseTs = 1_700_000_000_000L
        val bars4h = generateSyntheticCandles(120, Timeframe.H4.intervalMs, startPrice = 100.0, driftPerBar = 0.12)
        val bars1h = generateSyntheticCandles(160, Timeframe.H1.intervalMs, startPrice = 105.0, driftPerBar = 0.05)
        val bars15m = generateSyntheticCandles(80, Timeframe.M15.intervalMs, startPrice = 110.0, driftPerBar = 0.02)

        val s4h = IndicatorEngine.compute(Timeframe.H4, bars4h, settings)
        val s1h = IndicatorEngine.compute(Timeframe.H1, bars1h, settings)
        val s15m = IndicatorEngine.compute(Timeframe.M15, bars15m, settings)
        val price = bars1h.last().close

        // 1. Evaluates all 4 systems concurrently with 4 factor checks each and bounded SL <= 6%
        val evals = com.example.analysis.TradingSystemsEngine.evaluateAll(
            symbol = "BTCUSDT",
            currentPrice = price,
            snap4h = s4h,
            snap1h = s1h,
            snap15m = s15m,
            wickSetup = WickClusterEngine.analyze("BTCUSDT", price, s4h, s1h, s15m),
            crtSetup = CrtSweepEngine.analyze("BTCUSDT", price, s4h, s1h, s15m),
            minRiskRewardRatio = 1.5
        )
        assertEquals(4, evals.size)
        assertEquals(
            setOf("S1_INST", "S2_VWAP", "S3_TREND", "S4_SCORE"),
            evals.map { it.system.code }.toSet()
        )
        evals.forEach { ev ->
            assertEquals("Expected 4 factor checks for ${ev.system.code}", 4, ev.factors.size)
            val slPct = (kotlin.math.abs(ev.stopLossPrice - ev.entryPrice) / ev.entryPrice) * 100.0
            assertTrue("SL exceeded 6.1% for ${ev.system.code}: $slPct", slPct <= 6.1)
            assertTrue("Expected R:R >= 1.49 for ${ev.system.code}: ${ev.riskRewardRatio}", ev.riskRewardRatio >= 1.49)
        }

        // 2. Sparse data returns 4 WAIT evaluations gracefully without crashing
        val sparseEvals = com.example.analysis.TradingSystemsEngine.evaluateAll(
            symbol = "NEWCOIN",
            currentPrice = 50.0,
            snap4h = null,
            snap1h = null,
            snap15m = null,
            wickSetup = null,
            crtSetup = null
        )
        assertEquals(4, sparseEvals.size)
        assertTrue(sparseEvals.all { it.bias == TradeBias.WAIT })

        // 3. SignalTrackerEngine separates stats & aligned equity curves cleanly per systemCode
        val baseSig = TrackedSignalEntity(
            id = 1L, symbol = "BTCUSDT", direction = TradeBias.LONG_BIAS.name, isAutoLogged = true,
            entryPrice = 100.0, stopLossPrice = 96.0, target1Price = 106.0, target2Price = 110.0,
            supportingProbPct = 78.0, mtfScore = 85, status = SignalTrackStatus.HIT_TP1.code,
            openedAtMs = baseTs, lastCheckedAtMs = baseTs + 3_600_000L, closedAtMs = baseTs + 3_600_000L,
            exitPrice = 106.0, bestPriceSeen = 106.5, worstPriceSeen = 99.5, realizedPnlPct = 4.0,
            systemCode = "S1_INST"
        )
        val s2Loss = baseSig.copy(id = 2L, symbol = "ETHUSDT", systemCode = "S2_VWAP", status = SignalTrackStatus.HIT_SL.code, closedAtMs = baseTs + 7_200_000L, realizedPnlPct = -2.0)
        val s3Win = baseSig.copy(id = 3L, symbol = "NVDA", systemCode = "S3_TREND", status = SignalTrackStatus.HIT_TP2.code, closedAtMs = baseTs + 10_800_000L, realizedPnlPct = 6.0)
        val s4Win = baseSig.copy(id = 4L, symbol = "AAPL", systemCode = "S4_SCORE", status = SignalTrackStatus.HIT_TP1.code, closedAtMs = baseTs + 14_400_000L, realizedPnlPct = 3.0)

        val summary = SignalTrackerEngine.summarize(listOf(baseSig, s2Loss, s3Win, s4Win))
        assertEquals(4, summary.perSystemSummaries.size)
        assertEquals(4.0, summary.perSystemSummaries["S1_INST"]?.compoundedReturnPct ?: 0.0, 0.01)
        assertEquals(100.0, summary.perSystemSummaries["S1_INST"]?.winRatePct ?: 0.0, 0.01)
        assertEquals(-2.0, summary.perSystemSummaries["S2_VWAP"]?.compoundedReturnPct ?: 0.0, 0.01)
        assertEquals(0.0, summary.perSystemSummaries["S2_VWAP"]?.winRatePct ?: 0.0, 0.01)
        assertEquals(6.0, summary.perSystemSummaries["S3_TREND"]?.compoundedReturnPct ?: 0.0, 0.01)
        assertEquals(3.0, summary.perSystemSummaries["S4_SCORE"]?.compoundedReturnPct ?: 0.0, 0.01)
        // All 4 system curves are aligned to the 4 closed trades (+ initial 100.0 baseline = 5 points)
        assertTrue(summary.perSystemSummaries.values.all { it.equityCurve.size == 5 })
    }

    @Test
    fun dailyMacroBiasAppliesToS1S3S4WithClean4hFallback() {
        val settings = WorkstationSettings()
        val bars1dFull = generateSyntheticCandles(160, Timeframe.D1.intervalMs, startPrice = 80.0, driftPerBar = 0.25)
        val bars1dShort = generateSyntheticCandles(40, Timeframe.D1.intervalMs, startPrice = 100.0, driftPerBar = 0.20)
        val bars4h = generateSyntheticCandles(120, Timeframe.H4.intervalMs, startPrice = 105.0, driftPerBar = 0.08)
        val bars1h = generateSyntheticCandles(160, Timeframe.H1.intervalMs, startPrice = 112.0, driftPerBar = 0.03)
        val bars15m = generateSyntheticCandles(80, Timeframe.M15.intervalMs, startPrice = 115.0, driftPerBar = 0.01)

        val s1dFull = IndicatorEngine.compute(Timeframe.D1, bars1dFull, settings)
        val s1dShort = IndicatorEngine.compute(Timeframe.D1, bars1dShort, settings)
        val s4h = IndicatorEngine.compute(Timeframe.H4, bars4h, settings)
        val s1h = IndicatorEngine.compute(Timeframe.H1, bars1h, settings)
        val s15m = IndicatorEngine.compute(Timeframe.M15, bars15m, settings)
        val price = bars1h.last().close

        val withDaily = com.example.analysis.TradingSystemsEngine.evaluateAll(
            symbol = "BTCUSDT",
            currentPrice = price,
            snap4h = s4h,
            snap1h = s1h,
            snap15m = s15m,
            wickSetup = WickClusterEngine.analyze("BTCUSDT", price, s4h, s1h, s15m),
            crtSetup = CrtSweepEngine.analyze("BTCUSDT", price, s4h, s1h, s15m),
            snap1d = s1dFull
        ).associateBy { it.system.code }

        assertTrue(withDaily["S1_INST"]!!.factors.any { it.label == "200 EMA (1D)" })
        assertTrue(withDaily["S3_TREND"]!!.factors.any { it.label == "EMA 50 / 200 Bias (1D)" })
        assertTrue(withDaily["S4_SCORE"]!!.factors.any { it.label == "200 EMA (1D)" })
        // S2 stays strictly on 1H / 4H stack
        assertTrue(withDaily["S2_VWAP"]!!.factors.none { it.label.contains("(1D)") })

        val withSparseDaily = com.example.analysis.TradingSystemsEngine.evaluateAll(
            symbol = "NEWIPO",
            currentPrice = price,
            snap4h = s4h,
            snap1h = s1h,
            snap15m = s15m,
            wickSetup = null,
            crtSetup = null,
            snap1d = s1dShort
        ).associateBy { it.system.code }

        assertTrue(withSparseDaily["S1_INST"]!!.factors.any { it.label == "200 EMA (4H fallback)" })
        assertTrue(withSparseDaily["S3_TREND"]!!.factors.any { it.label == "EMA 50 / 200 Bias (4H fallback)" })
        assertTrue(withSparseDaily["S4_SCORE"]!!.factors.any { it.label == "200 EMA (4H fallback)" })
    }

    @Test
    fun trackerRetainsOver200TradesAndStitchesMultiDayGaps() {
        val baseTs = 1_700_000_000_000L
        val h1 = Timeframe.H1.intervalMs
        val h4 = Timeframe.H4.intervalMs
        val m15 = Timeframe.M15.intervalMs

        // Open 10 hours before earliest 1H bar, which starts 8 hours before earliest 15m bar
        val c4h = listOf(
            Candle(baseTs, 100.0, 101.0, 99.0, 100.5, 10.0),
            Candle(baseTs + h4, 100.5, 102.0, 100.0, 101.0, 10.0),
            Candle(baseTs + 3 * h4, 101.0, 103.0, 100.5, 102.0, 10.0) // overlaps 1H -> excluded
        )
        val c1h = listOf(
            Candle(baseTs + 10 * h1, 101.0, 102.0, 100.5, 101.5, 5.0),
            Candle(baseTs + 14 * h1, 101.5, 103.0, 101.0, 102.0, 5.0),
            Candle(baseTs + 19 * h1, 102.0, 104.0, 101.5, 103.0, 5.0) // overlaps 15m -> excluded
        )
        val c15m = listOf(
            Candle(baseTs + 18 * h1, 102.0, 103.5, 101.5, 103.0, 2.0),
            Candle(baseTs + 18 * h1 + m15, 103.0, 104.0, 102.5, 103.5, 2.0)
        )
        val stitched = com.example.analysis.WorkstationAnalysisRunner.buildBarsSinceOpen(baseTs, c15m, c1h, c4h)
        // Expected: 2 bars from 4H + 2 bars from 1H + 2 bars from 15m = 6 bars, strictly ascending
        assertEquals(6, stitched.size)
        assertTrue(stitched.zipWithNext().all { (a, b) -> a.timestampMs < b.timestampMs })

        // Verify summarize handles 260 trades across all 4 systems with zero truncation
        val systems = listOf("S1_INST", "S2_VWAP", "S3_TREND", "S4_SCORE")
        val trades = (1..260).map { idx ->
            val sys = systems[(idx - 1) % 4]
            val pnl = if (idx % 2 == 0) 2.0 else -1.0
            TrackedSignalEntity(
                id = idx.toLong(),
                symbol = if (idx % 3 == 0) "NVDA" else "BTCUSDT",
                direction = TradeBias.LONG_BIAS.name,
                isAutoLogged = true,
                entryPrice = 100.0,
                stopLossPrice = 97.0,
                target1Price = 104.5,
                target2Price = 107.5,
                supportingProbPct = 70.0,
                mtfScore = 75,
                status = if (pnl > 0) SignalTrackStatus.HIT_TP1.code else SignalTrackStatus.HIT_SL.code,
                openedAtMs = baseTs + idx * 60_000L,
                lastCheckedAtMs = baseTs + idx * 60_000L,
                closedAtMs = baseTs + idx * 60_000L + 30_000L,
                exitPrice = 100.0 + pnl,
                bestPriceSeen = 102.0,
                worstPriceSeen = 99.0,
                realizedPnlPct = pnl,
                systemCode = sys
            )
        }
        val summary = SignalTrackerEngine.summarize(trades)
        assertEquals(260, summary.totalCount)
        assertEquals(260, summary.closedCount)
        systems.forEach { sc ->
            assertEquals(65, summary.perSystemSummaries[sc]?.totalCount)
            assertEquals(65, summary.perSystemSummaries[sc]?.closedCount)
        }
    }
}



