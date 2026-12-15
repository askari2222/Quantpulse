package com.example.analysis

import android.content.Context
import com.example.config.Timeframe
import com.example.config.WorkstationSettings
import com.example.data.local.QuantDao
import com.example.data.local.TrackedSignalEntity
import com.example.data.model.DatasetHealthReport
import com.example.data.model.LiveTickerSnapshot
import com.example.data.remote.MarketDataRepository
import com.example.data.validator.DatasetValidator
import com.example.indicators.IndicatorEngine

data class WorkstationScanOutput(
    val bundles: List<CoinAnalysisBundle>,
    val healthReport: DatasetHealthReport,
    val newSignalsLogged: List<TrackedSignalEntity>,
    val closedSignals: List<TrackedSignalEntity> = emptyList(),
    val openSignals: List<TrackedSignalEntity> = emptyList()
)

/**
 * Runs the full causal indicator, archive comparison, MTF, probability, risk, decision,
 * and Performance Tracker update pipeline across all configured pairs.
 * Shared by both the foreground ViewModel and the background WorkManager scanner.
 */
object WorkstationAnalysisRunner {

    suspend fun runFullAnalysis(
        context: Context,
        dao: QuantDao,
        marketRepo: MarketDataRepository,
        settings: WorkstationSettings,
        archiveIndexCache: MutableMap<String, Compact4hArchiveIndex>
    ): WorkstationScanOutput {
        val pairs = settings.allSupportedPairs()
        val metas = dao.getAllDatasetMetadata()
        val groupStats = dao.getCandleGroupStats()
        val tickers = marketRepo.getCachedTickers()
        val report = DatasetValidator.buildHealthReportFromStats(pairs, metas, groupStats)

        val allExistingSignals = dao.getAllTrackedSignals()
        val openSignalsBySymbol = allExistingSignals
            .filter { it.status == SignalTrackStatus.OPEN.code }
            .groupBy { it.symbol }
        val updatedTracked = mutableListOf<TrackedSignalEntity>()
        val closedSignals = mutableListOf<TrackedSignalEntity>()
        val remainingOpenSignals = mutableListOf<TrackedSignalEntity>()
        val newAutoSignals = mutableListOf<TrackedSignalEntity>()
        val nowMs = System.currentTimeMillis()

        val computedBundles = pairs.map { pair ->
            val healthRow = report.rows.firstOrNull { it.symbol == pair.symbol }
            // Load bounded recent window (1500 bars per TF) so heap remains small
            val (c4h, s4) = marketRepo.loadRecentCombinedCandles(pair.symbol, Timeframe.H4, limit = 1500)
            val (c1h, s1) = marketRepo.loadRecentCombinedCandles(pair.symbol, Timeframe.H1, limit = 1500)
            val (c15m, s15) = marketRepo.loadRecentCombinedCandles(pair.symbol, Timeframe.M15, limit = 1500)

            val snap4h = IndicatorEngine.compute(Timeframe.H4, c4h, settings, s4)
            val snap1h = IndicatorEngine.compute(Timeframe.H1, c1h, settings, s1)
            val snap15m = IndicatorEngine.compute(Timeframe.M15, c15m, settings, s15)

            val archiveIdx = archiveIndexCache[pair.symbol]
                ?: ArchiveIndexEngine.loadOrBuildIndex(context, dao, pair.symbol)?.also {
                    archiveIndexCache[pair.symbol] = it
                }
            val archiveComp = if (archiveIdx != null && snap4h != null) {
                ArchiveIndexEngine.compareLiveAgainstArchive(archiveIdx, snap4h, settings)
            } else null

            val mtf = MultiTimeframeEngine.analyze(snap4h, snap1h, snap15m)
            val probSuite = ProbabilityEngine.evaluate(
                snap4h = snap4h,
                snap1h = snap1h,
                snap15m = snap15m,
                mtf = mtf,
                settings = settings,
                archiveComparison = archiveComp
            )

            val ticker: LiveTickerSnapshot? = tickers[pair.symbol]
            val fallbackCandle = c15m.lastOrNull() ?: c1h.lastOrNull() ?: c4h.lastOrNull()
            val currentPrice = ticker?.lastPrice ?: fallbackCandle?.close ?: 0.0
            val isLive = ticker != null && !ticker.isStale()
            val priceTs = ticker?.fetchedAtMs ?: fallbackCandle?.timestampMs
            val exchangeSrc = when {
                ticker != null -> "${ticker.exchange} (${if (isLive) "Live" else "Cached"})"
                fallbackCandle != null -> fallbackCandle.exchange
                else -> "No Data"
            }

            val anchor = when {
                snap1h != null && snap1h.closedCandles.size >= 100 -> snap1h
                snap4h != null && snap4h.closedCandles.size >= 40 -> snap4h
                else -> snap1h ?: snap4h ?: snap15m
            }
            val movements = ExpectedMovementEngine.calculate(currentPrice, anchor, probSuite)
            val fvgSetup = FvgDisplacementEngine.analyze(pair.symbol, currentPrice, snap4h, snap1h, snap15m)
            val risk = RiskAnalysisEngine.calculate(currentPrice, anchor, mtf, probSuite, settings, fvgSetup)
            val decision = DecisionEngine.evaluate(
                currentPrice = currentPrice,
                snap4h = snap4h,
                snap1h = snap1h,
                snap15m = snap15m,
                mtf = mtf,
                probSuite = probSuite,
                movements = movements,
                risk = risk,
                healthRow = healthRow,
                settings = settings,
                fvgSetup = fvgSetup
            )

            val bundle = CoinAnalysisBundle(
                symbol = pair.symbol,
                displayName = pair.displayName,
                currentPrice = currentPrice,
                priceChange24hPct = ticker?.priceChangePct24h,
                isLivePrice = isLive,
                priceTimestampMs = priceTs,
                exchangeSource = exchangeSrc,
                snap4h = snap4h,
                snap1h = snap1h,
                snap15m = snap15m,
                mtf = mtf,
                probabilities = probSuite,
                movements = movements,
                decision = decision,
                riskScenario = risk,
                healthRow = healthRow,
                archiveComparison = archiveComp,
                fvgSetup = fvgSetup
            )

            // Evaluate any OPEN tracked signals for this coin against real candles & live price
            val openForPair = openSignalsBySymbol[pair.symbol].orEmpty()
            var pairJustClosed = false
            if (openForPair.isNotEmpty() && currentPrice > 0.0) {
                val recentBars = c15m.takeLast(192) + c1h.takeLast(48) + c4h.takeLast(12)
                for (sig in openForPair) {
                    val sanitized = SignalTrackerEngine.recalibrateExtremeLevels(sig, risk, nowMs)
                    val updated = SignalTrackerEngine.evaluateOpenSignal(
                        signal = sanitized,
                        candlesSinceOpen = recentBars,
                        currentPrice = currentPrice,
                        nowMs = nowMs,
                        settings = settings
                    )
                    if (updated != sig) updatedTracked.add(updated)
                    if (updated.status == SignalTrackStatus.OPEN.code) {
                        remainingOpenSignals.add(updated)
                    } else {
                        closedSignals.add(updated)
                        pairJustClosed = true
                    }
                }
            } else {
                remainingOpenSignals.addAll(openForPair)
            }

            // Auto-log active LONG_BIAS / SHORT_BIAS signals only if no open trade and not closed in last 4h
            if (decision.bias != TradeBias.WAIT && currentPrice > 0.0 && !pairJustClosed) {
                val alreadyTracked = allExistingSignals.any {
                    it.symbol == pair.symbol &&
                        it.direction == decision.bias.name &&
                        (it.status == SignalTrackStatus.OPEN.code ||
                            (nowMs - (it.closedAtMs ?: it.openedAtMs)) < 4L * 3_600_000L)
                }
                if (!alreadyTracked) {
                    SignalTrackerEngine.createFromBundle(
                        bundle = bundle,
                        isAutoLogged = true,
                        nowMs = nowMs,
                        settings = settings
                    )?.let {
                        newAutoSignals.add(it)
                        remainingOpenSignals.add(it)
                    }
                }
            }

            bundle
        }

        if (updatedTracked.isNotEmpty()) {
            dao.updateTrackedSignals(updatedTracked)
        }
        for (sig in newAutoSignals) {
            dao.insertTrackedSignal(sig)
        }

        return WorkstationScanOutput(
            bundles = computedBundles,
            healthReport = report,
            newSignalsLogged = newAutoSignals,
            closedSignals = closedSignals,
            openSignals = remainingOpenSignals
        )
    }
}
