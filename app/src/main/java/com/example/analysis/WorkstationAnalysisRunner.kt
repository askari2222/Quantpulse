package com.example.analysis

import android.content.Context
import com.example.config.AssetClass
import com.example.config.Timeframe
import com.example.config.WorkstationSettings
import com.example.data.local.QuantDao
import com.example.data.local.TrackedSignalEntity
import com.example.data.model.Candle
import com.example.data.model.DatasetHealthReport
import com.example.data.model.LiveTickerSnapshot
import com.example.data.remote.MarketDataRepository
import com.example.data.validator.DatasetValidator
import com.example.indicators.IndicatorEngine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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

    // Prevents concurrent foreground ViewModel and BackgroundSignalWorker runs from
    // reading stale tracked_signals and creating duplicates or overwriting updates.
    private val analysisMutex = Mutex()

    suspend fun runFullAnalysis(
        context: Context,
        dao: QuantDao,
        marketRepo: MarketDataRepository,
        settings: WorkstationSettings,
        archiveIndexCache: MutableMap<String, Compact4hArchiveIndex>
    ): WorkstationScanOutput = analysisMutex.withLock {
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
            val (c1d, s1d) = marketRepo.loadRecentCombinedCandles(pair.symbol, Timeframe.D1, limit = 500)
            val (c4h, s4) = marketRepo.loadRecentCombinedCandles(pair.symbol, Timeframe.H4, limit = 1500)
            val (c1h, s1) = marketRepo.loadRecentCombinedCandles(pair.symbol, Timeframe.H1, limit = 1500)
            val (c15m, s15) = marketRepo.loadRecentCombinedCandles(pair.symbol, Timeframe.M15, limit = 1500)

            val snap1d = IndicatorEngine.compute(Timeframe.D1, c1d, settings, s1d)
            val snap4h = IndicatorEngine.compute(Timeframe.H4, c4h, settings, s4)
            val snap1h = IndicatorEngine.compute(Timeframe.H1, c1h, settings, s1)
            val snap15m = IndicatorEngine.compute(Timeframe.M15, c15m, settings, s15)

            val archiveIdx = if (pair.assetClass == AssetClass.CRYPTO) {
                archiveIndexCache[pair.symbol]
                    ?: ArchiveIndexEngine.loadOrBuildIndex(context, dao, pair.symbol)?.also {
                        archiveIndexCache[pair.symbol] = it
                    }
            } else null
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
            val wickSetup = WickClusterEngine.analyze(pair.symbol, currentPrice, snap4h, snap1h, snap15m)
            val crtSetup = CrtSweepEngine.analyze(pair.symbol, currentPrice, snap4h, snap1h, snap15m)
            val systemEvals = TradingSystemsEngine.evaluateAll(
                symbol = pair.symbol,
                currentPrice = currentPrice,
                snap4h = snap4h,
                snap1h = snap1h,
                snap15m = snap15m,
                wickSetup = wickSetup,
                crtSetup = crtSetup,
                minRiskRewardRatio = settings.minRiskRewardRatio,
                snap1d = snap1d
            )
            val risk = RiskAnalysisEngine.calculate(currentPrice, anchor, mtf, probSuite, settings, wickSetup, crtSetup)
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
                wickSetup = wickSetup,
                crtSetup = crtSetup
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
                wickSetup = wickSetup,
                crtSetup = crtSetup,
                assetClass = pair.assetClass,
                systemEvaluations = systemEvals,
                snap1d = snap1d
            )

            // Evaluate any OPEN tracked signals for this coin against full candle span since open
            val openForPair = openSignalsBySymbol[pair.symbol].orEmpty()
            val justClosedSystems = mutableSetOf<String>()
            if (openForPair.isNotEmpty() && currentPrice > 0.0) {
                for (sig in openForPair) {
                    val barsSinceOpen = buildBarsSinceOpen(sig.openedAtMs, c15m, c1h, c4h)
                    val sanitized = SignalTrackerEngine.recalibrateExtremeLevels(sig, risk, nowMs)
                    val updated = SignalTrackerEngine.evaluateOpenSignal(
                        signal = sanitized,
                        candlesSinceOpen = barsSinceOpen,
                        currentPrice = currentPrice,
                        nowMs = nowMs,
                        settings = settings
                    )
                    if (updated != sig) updatedTracked.add(updated)
                    if (updated.status == SignalTrackStatus.OPEN.code) {
                        remainingOpenSignals.add(updated)
                    } else {
                        closedSignals.add(updated)
                        justClosedSystems.add(updated.systemCode)
                    }
                }
            } else {
                remainingOpenSignals.addAll(openForPair)
            }

            // Auto-log each of the 4 systems independently per (symbol, systemCode) with 4h cooldown
            if (currentPrice > 0.0) {
                for (eval in systemEvals) {
                    if (eval.bias == TradeBias.WAIT) continue
                    val sc = eval.system.code
                    if (sc in justClosedSystems) continue
                    val alreadyTrackedForSystem = allExistingSignals.any {
                        it.symbol == pair.symbol &&
                            it.systemCode == sc &&
                            (it.status == SignalTrackStatus.OPEN.code ||
                                (it.direction == eval.bias.name && (nowMs - (it.closedAtMs ?: it.openedAtMs)) < 4L * 3_600_000L))
                    } || newAutoSignals.any { it.symbol == pair.symbol && it.systemCode == sc }
                    if (!alreadyTrackedForSystem) {
                        SignalTrackerEngine.createFromSystemEvaluation(
                            bundle = bundle,
                            eval = eval,
                            isAutoLogged = true,
                            nowMs = nowMs,
                            settings = settings
                        )?.let {
                            newAutoSignals.add(it)
                            remainingOpenSignals.add(it)
                        }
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

        WorkstationScanOutput(
            bundles = computedBundles,
            healthReport = report,
            newSignalsLogged = newAutoSignals,
            closedSignals = closedSignals,
            openSignals = remainingOpenSignals
        )
    }

    /**
     * Merges closed/live candles covering the full span since [openedAtMs] using highest
     * available resolution (15m recent, 1H before earliest 15m, 4H before earliest 1H) so
     * multi-day offline gaps never skip TP/SL touches.
     */
    internal fun buildBarsSinceOpen(
        openedAtMs: Long,
        c15m: List<Candle>,
        c1h: List<Candle>,
        c4h: List<Candle>
    ): List<Candle> {
        val recent15m = c15m.filter { it.timestampMs >= openedAtMs }
        val earliest15mTs = recent15m.minOfOrNull { it.timestampMs } ?: Long.MAX_VALUE
        val earlier1h = c1h.filter { it.timestampMs >= openedAtMs && it.timestampMs < earliest15mTs }
        val earliest1hTs = earlier1h.minOfOrNull { it.timestampMs } ?: earliest15mTs
        val earlier4h = c4h.filter { it.timestampMs >= openedAtMs && it.timestampMs < earliest1hTs }
        return (earlier4h + earlier1h + recent15m).sortedBy { it.timestampMs }
    }
}
