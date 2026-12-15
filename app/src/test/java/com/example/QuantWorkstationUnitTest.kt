package com.example

import com.example.analysis.ArchiveIndexEngine
import com.example.analysis.DecisionEngine
import com.example.analysis.ExpectedMovementEngine
import com.example.analysis.FvgDirection
import com.example.analysis.FvgDisplacementEngine
import com.example.analysis.FvgRetracementStage
import com.example.analysis.FvgSetupStatus
import com.example.analysis.MultiTimeframeEngine
import com.example.analysis.ProbabilityEngine
import com.example.analysis.RiskAnalysisEngine
import com.example.analysis.SignalTrackStatus
import com.example.analysis.SignalTrackerEngine
import com.example.analysis.TradeBias
import com.example.backtesting.BacktestConfig
import com.example.backtesting.BacktestPresetStrategy
import com.example.backtesting.BacktestSimulator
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

        val tpCandle = Candle(
            timestampMs = 1_900_000L,
            open = 101.0,
            high = 109.0,
            low = 99.0,
            close = 107.0,
            volume = 500.0,
            isClosed = true
        )
        val resolvedTp = SignalTrackerEngine.evaluateOpenSignal(
            signal = openLong,
            candlesSinceOpen = listOf(tpCandle),
            currentPrice = 107.0,
            nowMs = 2_000_000L,
            settings = settings
        )
        assertEquals(SignalTrackStatus.HIT_TP1.code, resolvedTp.status)
        assertTrue((resolvedTp.realizedPnlPct ?: 0.0) > 7.0)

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

        val summary = SignalTrackerEngine.summarize(listOf(resolvedTp, resolvedSl))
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
    fun fvgDisplacementEngineDetectsBullishSetupRetracementConfirmationAndInvalidation() {
        val settings = WorkstationSettings()
        val baseTs = 1_700_000_000_000L
        val h4 = Timeframe.H4.intervalMs
        val h1 = Timeframe.H1.intervalMs
        val m15 = Timeframe.M15.intervalMs

        val baseBars = MutableList(29) { idx ->
            val o = 100.0 + (idx % 2) * 0.3
            val c = o + if (idx % 2 == 0) 0.4 else -0.35
            Candle(
                timestampMs = baseTs + idx * h4,
                open = o,
                high = maxOf(o, c) + 0.3,
                low = minOf(o, c) - 0.3,
                close = c,
                volume = 1000.0,
                isClosed = true
            )
        }
        val c1 = Candle(baseTs + 29 * h4, open = 100.2, high = 101.0, low = 99.8, close = 100.8, volume = 1100.0, isClosed = true)
        val c2Disp = Candle(baseTs + 30 * h4, open = 100.8, high = 105.5, low = 100.6, close = 105.2, volume = 3200.0, isClosed = true)
        val c3Fvg = Candle(baseTs + 31 * h4, open = 105.2, high = 107.0, low = 103.5, close = 106.5, volume = 2100.0, isClosed = true)
        val candles4h = baseBars + listOf(c1, c2Disp, c3Fvg)
        val snap4h = IndicatorEngine.compute(Timeframe.H4, candles4h, settings)!!

        // 1. Untouched setup while price is far above FVG -> FORMING & NOT TOUCHED
        val forming = FvgDisplacementEngine.analyze(
            symbol = "ETHUSDT",
            currentPrice = 116.0,
            snap4h = snap4h,
            snap1h = null,
            snap15m = null
        )
        assertEquals(FvgDirection.BULLISH, forming.direction)
        assertEquals(FvgSetupStatus.FORMING, forming.status)
        assertEquals(FvgRetracementStage.NOT_TOUCHED, forming.retracementStage)
        assertEquals(101.0, forming.fvgLowerBoundary!!, 0.001)
        assertEquals(103.5, forming.fvgUpperBoundary!!, 0.001)
        assertEquals(102.25, forming.fvgMidpoint50!!, 0.001)
        assertTrue(forming.displacementScore >= 60)

        // 2. Retracement into 50% FVG + 1H and 15M bullish rejection/engulfing -> CONFIRMED CONTINUATION
        val candles1h = generateSyntheticCandles(32, h1, startPrice = 99.0, driftPerBar = 0.08).toMutableList()
        val fvgTs = c3Fvg.timestampMs
        candles1h.add(Candle(fvgTs + 1 * h1, open = 106.0, high = 106.2, low = 103.4, close = 103.6, volume = 900.0, isClosed = true))
        candles1h.add(Candle(fvgTs + 2 * h1, open = 103.6, high = 103.7, low = 101.9, close = 102.1, volume = 950.0, isClosed = true))
        candles1h.add(Candle(fvgTs + 3 * h1, open = 102.1, high = 103.9, low = 101.8, close = 103.8, volume = 1600.0, isClosed = true))
        val snap1h = IndicatorEngine.compute(Timeframe.H1, candles1h, settings)!!

        val candles15m = generateSyntheticCandles(32, m15, startPrice = 100.0, driftPerBar = 0.02).toMutableList()
        candles15m.add(Candle(fvgTs + 1 * m15, open = 105.0, high = 105.1, low = 103.6, close = 103.7, volume = 400.0, isClosed = true))
        candles15m.add(Candle(fvgTs + 2 * m15, open = 103.7, high = 103.8, low = 102.2, close = 102.3, volume = 450.0, isClosed = true))
        candles15m.add(Candle(fvgTs + 3 * m15, open = 102.3, high = 103.4, low = 101.9, close = 103.2, volume = 800.0, isClosed = true))
        candles15m.add(Candle(fvgTs + 4 * m15, open = 103.2, high = 104.1, low = 102.9, close = 103.9, volume = 900.0, isClosed = true))
        val snap15m = IndicatorEngine.compute(Timeframe.M15, candles15m, settings)!!

        val confirmed = FvgDisplacementEngine.analyze(
            symbol = "ETHUSDT",
            currentPrice = 103.9,
            snap4h = snap4h,
            snap1h = snap1h,
            snap15m = snap15m
        )
        assertEquals(FvgDirection.BULLISH, confirmed.direction)
        assertEquals(FvgSetupStatus.CONFIRMED_CONTINUATION, confirmed.status)
        assertTrue(confirmed.confirmation15mOk)
        assertTrue((confirmed.retracementPct ?: 0.0) >= 45.0)
        assertTrue((confirmed.estimatedRiskReward ?: 0.0) >= 1.5)

        // 3. Decisive 4H close below lower FVG boundary -> FAILED SETUP & INVALIDATED
        val invalidBar = Candle(fvgTs + h4, open = 102.0, high = 102.2, low = 94.5, close = 95.0, volume = 2500.0, isClosed = true)
        val snap4hInvalid = IndicatorEngine.compute(Timeframe.H4, candles4h + invalidBar, settings)!!
        val failed = FvgDisplacementEngine.analyze(
            symbol = "ETHUSDT",
            currentPrice = 95.0,
            snap4h = snap4hInvalid,
            snap1h = snap1h,
            snap15m = snap15m
        )
        assertEquals(FvgSetupStatus.FAILED_SETUP, failed.status)
        assertEquals(FvgRetracementStage.INVALIDATED, failed.retracementStage)
    }

    @Test
    fun backtestSimulatorSupportsFvgDisplacementStrategies() {
        val settings = WorkstationSettings()
        val baseTs = 1_700_000_000_000L
        val h4 = Timeframe.H4.intervalMs
        val series = MutableList(60) { idx ->
            val o = 100.0 + (idx % 2) * 0.25
            val c = o + if (idx % 2 == 0) 0.3 else -0.25
            Candle(baseTs + idx * h4, o, maxOf(o, c) + 0.25, minOf(o, c) - 0.25, c, 1000.0, isClosed = true)
        }
        // Append clean displacement FVG -> pullback -> bullish rejection -> follow-through rally
        var nextTs = baseTs + 60 * h4
        val seq = listOf(
            Candle(nextTs, 100.2, 101.0, 99.9, 100.7, 1100.0, isClosed = true),
            Candle(nextTs + 1 * h4, 100.7, 105.6, 100.6, 105.3, 3100.0, isClosed = true),
            Candle(nextTs + 2 * h4, 105.3, 106.8, 103.5, 106.2, 2000.0, isClosed = true),
            Candle(nextTs + 3 * h4, 106.2, 106.3, 102.1, 103.4, 1600.0, isClosed = true),
            Candle(nextTs + 4 * h4, 103.4, 109.5, 103.1, 109.0, 2200.0, isClosed = true)
        )
        series.addAll(seq)
        val tail = List(25) { idx ->
            val ts = nextTs + (5 + idx) * h4
            val o = 109.0 + idx * 0.4
            Candle(ts, o, o + 0.8, o - 0.3, o + 0.5, 1200.0, isClosed = true)
        }
        series.addAll(tail)

        val bullReport = BacktestSimulator.run(
            candles = series,
            config = BacktestConfig(
                symbol = "ETHUSDT",
                timeframe = Timeframe.H4,
                strategy = BacktestPresetStrategy.FVG_DISPLACEMENT_BULL,
                useWalkForwardSplit = true
            ),
            settings = settings
        )
        assertTrue(bullReport.errorMessage == null)
        assertTrue("Expected at least 1 causal FVG trade", bullReport.tradeCount >= 1)

        val bearReport = BacktestSimulator.run(
            candles = series,
            config = BacktestConfig(
                symbol = "ETHUSDT",
                timeframe = Timeframe.H4,
                strategy = BacktestPresetStrategy.FVG_DISPLACEMENT_BEAR,
                useWalkForwardSplit = true
            ),
            settings = settings
        )
        assertTrue(bearReport.errorMessage == null)
    }
}
