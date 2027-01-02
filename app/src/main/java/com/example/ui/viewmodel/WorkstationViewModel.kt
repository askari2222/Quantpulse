package com.example.ui.viewmodel

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.QuantAiRepository
import com.example.analysis.ArchiveIndexEngine
import com.example.analysis.CoinAnalysisBundle
import com.example.analysis.Compact4hArchiveIndex
import com.example.analysis.CryptoDerivativesSnapshot
import com.example.analysis.DecisionEngine
import com.example.analysis.EarningsEvent
import com.example.analysis.ExpectedMovementEngine
import com.example.analysis.MacroCalendar
import com.example.analysis.MacroStatus
import com.example.analysis.MultiTimeframeEngine
import com.example.analysis.NewsHeadline
import com.example.analysis.ProbabilityEngine
import com.example.analysis.RiskAnalysisEngine
import com.example.analysis.SignalTrackStatus
import com.example.analysis.SignalTrackerEngine
import com.example.analysis.SignalTrackerSummary
import com.example.analysis.WorkstationAnalysisRunner
import com.example.backtesting.BacktestConfig
import com.example.backtesting.BacktestReport
import com.example.backtesting.BacktestSimulator
import com.example.backtesting.FourSystemBacktestEngine
import com.example.backtesting.FourSystemBacktestReport
import com.example.config.AssetClass
import com.example.config.SettingsRepository
import com.example.config.Timeframe
import com.example.config.WorkstationSettings
import com.example.data.local.BacktestRecordEntity
import com.example.data.local.BundledDatasetSeeder
import com.example.data.local.DatasetMetaEntity
import com.example.data.local.QuantDatabase
import com.example.data.local.TrackedSignalEntity
import java.util.concurrent.ConcurrentHashMap
import com.example.data.model.DatasetHealthReport
import com.example.data.remote.MarketContextRepository
import com.example.data.remote.MarketDataRepository
import com.example.notifications.BackgroundScanStatus
import com.example.notifications.SignalMonitorScheduler
import com.example.notifications.SignalNotifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface AiUiState<out T> {
    data object Idle : AiUiState<Nothing>
    data object Loading : AiUiState<Nothing>
    data class Streaming(val partialText: String) : AiUiState<Nothing>
    data class Success<T>(val data: T) : AiUiState<T>
    data class Error(val message: String) : AiUiState<Nothing>
}

data class LiveMarketStatus(
    val isRefreshing: Boolean = false,
    val lastSuccessMs: Long? = null,
    val exchange: String = "Binance",
    val statusMessage: String = "Tap Sync Live to fetch latest 15m / 1H / 4H candles & prices.",
    val isError: Boolean = false
)

class WorkstationViewModel(application: Application) : AndroidViewModel(application) {

    private val db = QuantDatabase.getInstance(application)
    private val dao = db.quantDao()
    private val settingsRepo = SettingsRepository(application)
    private val marketRepo = MarketDataRepository(dao)
    private val contextRepo = MarketContextRepository()
    private val aiRepo = QuantAiRepository()

    private val _settings = MutableStateFlow(WorkstationSettings())
    val settings: StateFlow<WorkstationSettings> = _settings.asStateFlow()

    private val _coinBundles = MutableStateFlow<List<CoinAnalysisBundle>>(emptyList())
    val coinBundles: StateFlow<List<CoinAnalysisBundle>> = _coinBundles.asStateFlow()

    private val _healthReport = MutableStateFlow<DatasetHealthReport?>(null)
    val healthReport: StateFlow<DatasetHealthReport?> = _healthReport.asStateFlow()

    private val _datasetMetas = MutableStateFlow<List<DatasetMetaEntity>>(emptyList())
    val datasetMetas: StateFlow<List<DatasetMetaEntity>> = _datasetMetas.asStateFlow()

    private val _liveStatus = MutableStateFlow(LiveMarketStatus())
    val liveStatus: StateFlow<LiveMarketStatus> = _liveStatus.asStateFlow()

    private val _stockLiveStatus = MutableStateFlow(
        LiveMarketStatus(
            exchange = "Yahoo Finance",
            statusMessage = "Tap Sync Stocks for live 15m / 1H / 4H US equities data."
        )
    )
    val stockLiveStatus: StateFlow<LiveMarketStatus> = _stockLiveStatus.asStateFlow()

    private val _backtestReport = MutableStateFlow<BacktestReport?>(null)
    val backtestReport: StateFlow<BacktestReport?> = _backtestReport.asStateFlow()

    private val _isBacktesting = MutableStateFlow(false)
    val isBacktesting: StateFlow<Boolean> = _isBacktesting.asStateFlow()

    private val _fourSystemBacktestReport = MutableStateFlow<FourSystemBacktestReport?>(null)
    val fourSystemBacktestReport: StateFlow<FourSystemBacktestReport?> = _fourSystemBacktestReport.asStateFlow()

    private val _isRunningFourSystemBacktest = MutableStateFlow(false)
    val isRunningFourSystemBacktest: StateFlow<Boolean> = _isRunningFourSystemBacktest.asStateFlow()

    private val _backtestHistory = MutableStateFlow<List<BacktestRecordEntity>>(emptyList())
    val backtestHistory: StateFlow<List<BacktestRecordEntity>> = _backtestHistory.asStateFlow()

    private val _trackedSignals = MutableStateFlow<List<TrackedSignalEntity>>(emptyList())
    val trackedSignals: StateFlow<List<TrackedSignalEntity>> = _trackedSignals.asStateFlow()

    private val _trackerSummary = MutableStateFlow(SignalTrackerEngine.summarize(emptyList()))
    val trackerSummary: StateFlow<SignalTrackerSummary> = _trackerSummary.asStateFlow()

    private val _aiExplanationState = MutableStateFlow<AiUiState<String>>(AiUiState.Idle)
    val aiExplanationState: StateFlow<AiUiState<String>> = _aiExplanationState.asStateFlow()

    private val _isComputingAnalysis = MutableStateFlow(false)
    val isComputingAnalysis: StateFlow<Boolean> = _isComputingAnalysis.asStateFlow()

    private val _isSeedingDatasets = MutableStateFlow(true)
    val isSeedingDatasets: StateFlow<Boolean> = _isSeedingDatasets.asStateFlow()

    private val _backgroundScanStatus = MutableStateFlow(SignalNotifier.readLastBackgroundScan(application))
    val backgroundScanStatus: StateFlow<BackgroundScanStatus> = _backgroundScanStatus.asStateFlow()

    private val _macroStatus = MutableStateFlow(MacroCalendar.evaluate())
    val macroStatus: StateFlow<MacroStatus> = _macroStatus.asStateFlow()

    private val _derivativesMap = MutableStateFlow<Map<String, CryptoDerivativesSnapshot>>(emptyMap())
    val derivativesMap: StateFlow<Map<String, CryptoDerivativesSnapshot>> = _derivativesMap.asStateFlow()

    private val _newsHeadlines = MutableStateFlow<List<NewsHeadline>>(emptyList())
    val newsHeadlines: StateFlow<List<NewsHeadline>> = _newsHeadlines.asStateFlow()

    private val _upcomingEarnings = MutableStateFlow<List<EarningsEvent>>(emptyList())
    val upcomingEarnings: StateFlow<List<EarningsEvent>> = _upcomingEarnings.asStateFlow()

    private val _isRefreshingContext = MutableStateFlow(false)
    val isRefreshingContext: StateFlow<Boolean> = _isRefreshingContext.asStateFlow()

    private var recomputeJob: Job? = null
    private val archiveIndexes = ConcurrentHashMap<String, Compact4hArchiveIndex>()

    init {
        viewModelScope.launch {
            _isSeedingDatasets.value = true
            withContext(Dispatchers.IO) {
                BundledDatasetSeeder.seedIfNeeded(getApplication(), db)
            }
            _isSeedingDatasets.value = false

            // Build or load compact 4H binary archive indexes for Crypto pairs only (<8 MB heap)
            withContext(Dispatchers.Default) {
                val pairs = _settings.value.allCryptoPairs()
                for (pair in pairs) {
                    ArchiveIndexEngine.loadOrBuildIndex(getApplication(), dao, pair.symbol)?.let { idx ->
                        archiveIndexes[pair.symbol] = idx
                    }
                }
            }

            recomputeAllAnalysis()

            // Ensure notification channel and periodic WorkManager schedule are active
            SignalNotifier.ensureChannel(getApplication())
            SignalMonitorScheduler.syncSchedule(
                context = getApplication(),
                enabled = _settings.value.backgroundMonitorEnabled,
                intervalMinutes = _settings.value.backgroundIntervalMinutes
            )

            // Auto-sync live crypto + US stocks on launch if tickers are missing or >5 min stale
            val shouldAutoSync = withContext(Dispatchers.IO) {
                val cached = marketRepo.getCachedTickers()
                val latest = cached.values.maxOfOrNull { it.fetchedAtMs }
                cached.size < _settings.value.allSupportedPairs().size ||
                    latest == null ||
                    (System.currentTimeMillis() - latest) > 5 * 60_000L
            }
            if (shouldAutoSync) {
                refreshAllMarkets()
            } else {
                refreshMarketContext()
            }

            // Gentle foreground auto-refresh every 5 minutes while app is open
            launch {
                while (isActive) {
                    delay(5L * 60_000L)
                    if (_settings.value.backgroundMonitorEnabled &&
                        !_liveStatus.value.isRefreshing &&
                        !_stockLiveStatus.value.isRefreshing
                    ) {
                        refreshAllMarkets()
                    }
                }
            }

            // Start single combined observer after initial bundled 4H history seeding finishes
            launch {
                @OptIn(FlowPreview::class)
                combine(
                    settingsRepo.settingsFlow,
                    dao.observeTotalCandleCount(),
                    dao.observeLiveTickers()
                ) { s, count, tickers ->
                    Triple(s, count, tickers)
                }
                    .debounce(250L)
                    .collect { (s, _, tickers) ->
                        val scheduleChanged =
                            s.backgroundMonitorEnabled != _settings.value.backgroundMonitorEnabled ||
                                s.backgroundIntervalMinutes != _settings.value.backgroundIntervalMinutes
                        _settings.value = s
                        if (scheduleChanged) {
                            SignalMonitorScheduler.syncSchedule(
                                context = getApplication(),
                                enabled = s.backgroundMonitorEnabled,
                                intervalMinutes = s.backgroundIntervalMinutes
                            )
                        }
                        val latestFetch = tickers.maxOfOrNull { it.fetchedAtMs }
                        if (latestFetch != null && _liveStatus.value.lastSuccessMs == null) {
                            _liveStatus.update {
                                it.copy(
                                    lastSuccessMs = latestFetch,
                                    exchange = tickers.firstOrNull()?.exchange ?: it.exchange,
                                    statusMessage = "Loaded cached ${tickers.size} pairs + bundled 4H history."
                                )
                            }
                        }
                        if (!_liveStatus.value.isRefreshing) {
                            recomputeAllAnalysis()
                        }
                    }
            }
            launch {
                dao.observeDatasetMetadata().collect { metas ->
                    _datasetMetas.value = metas
                }
            }
            launch {
                dao.observeBacktestRecords().collect { records ->
                    _backtestHistory.value = records
                }
            }
            launch {
                dao.observeTrackedSignals().collect { signals ->
                    _trackedSignals.value = signals
                    _trackerSummary.value = SignalTrackerEngine.summarize(signals)
                }
            }
        }
    }

    fun recomputeAllAnalysis() {
        recomputeJob?.cancel()
        recomputeJob = viewModelScope.launch {
            _isComputingAnalysis.value = true
            val currentSettings = _settings.value

            val scanOutput = withContext(Dispatchers.Default) {
                WorkstationAnalysisRunner.runFullAnalysis(
                    context = getApplication(),
                    dao = dao,
                    marketRepo = marketRepo,
                    settings = currentSettings,
                    archiveIndexCache = archiveIndexes
                )
            }

            if (currentSettings.backgroundMonitorEnabled) {
                SignalNotifier.notifyTradeEvents(getApplication(), scanOutput)
            }
            _backgroundScanStatus.value = SignalNotifier.readLastBackgroundScan(getApplication())

            _coinBundles.value = scanOutput.bundles
            _healthReport.value = scanOutput.healthReport
            _isComputingAnalysis.value = false
        }
    }

    fun refreshLiveMarket() {
        if (_liveStatus.value.isRefreshing) return
        viewModelScope.launch {
            val s = _settings.value
            val symbols = s.allCryptoPairs().map { it.symbol }
            _liveStatus.update {
                it.copy(isRefreshing = true, isError = false, statusMessage = "Fetching ${symbols.size} crypto pairs from ${s.exchangeName}...")
            }
            val result = withContext(Dispatchers.IO) {
                marketRepo.refreshLiveMarketData(
                    symbols = symbols,
                    baseUrl = s.exchangeBaseUrl,
                    exchangeName = s.exchangeName
                )
            }
            _liveStatus.value = LiveMarketStatus(
                isRefreshing = false,
                lastSuccessMs = if (result.success) result.fetchedAtMs else _liveStatus.value.lastSuccessMs,
                exchange = result.exchange,
                statusMessage = result.message,
                isError = !result.success
            )
            recomputeAllAnalysis()
            refreshMarketContext()
        }
    }

    fun refreshStocksMarket() {
        if (_stockLiveStatus.value.isRefreshing) return
        viewModelScope.launch {
            val s = _settings.value
            val symbols = s.allStockPairs().map { it.symbol }
            _stockLiveStatus.update {
                it.copy(isRefreshing = true, isError = false, statusMessage = "Fetching ${symbols.size} US stocks from Yahoo Finance...")
            }
            val result = withContext(Dispatchers.IO) {
                marketRepo.refreshUsStocksData(symbols)
            }
            _stockLiveStatus.value = LiveMarketStatus(
                isRefreshing = false,
                lastSuccessMs = if (result.success) result.fetchedAtMs else _stockLiveStatus.value.lastSuccessMs,
                exchange = result.exchange,
                statusMessage = result.message,
                isError = !result.success
            )
            recomputeAllAnalysis()
            refreshMarketContext()
        }
    }

    fun refreshAllMarkets() {
        viewModelScope.launch {
            val s = _settings.value
            val cryptoSymbols = s.allCryptoPairs().map { it.symbol }
            val stockSymbols = s.allStockPairs().map { it.symbol }
            val runCrypto = !_liveStatus.value.isRefreshing
            val runStocks = !_stockLiveStatus.value.isRefreshing
            if (!runCrypto && !runStocks) return@launch

            if (runCrypto) {
                _liveStatus.update {
                    it.copy(isRefreshing = true, isError = false, statusMessage = "Fetching ${cryptoSymbols.size} crypto pairs...")
                }
            }
            if (runStocks) {
                _stockLiveStatus.update {
                    it.copy(isRefreshing = true, isError = false, statusMessage = "Fetching ${stockSymbols.size} US stocks...")
                }
            }

            withContext(Dispatchers.IO) {
                coroutineScope {
                    val cryptoJob = if (runCrypto) {
                        async {
                            marketRepo.refreshLiveMarketData(
                                symbols = cryptoSymbols,
                                baseUrl = s.exchangeBaseUrl,
                                exchangeName = s.exchangeName
                            )
                        }
                    } else null
                    val stockJob = if (runStocks) {
                        async { marketRepo.refreshUsStocksData(stockSymbols) }
                    } else null

                    cryptoJob?.await()?.let { res ->
                        _liveStatus.value = LiveMarketStatus(
                            isRefreshing = false,
                            lastSuccessMs = if (res.success) res.fetchedAtMs else _liveStatus.value.lastSuccessMs,
                            exchange = res.exchange,
                            statusMessage = res.message,
                            isError = !res.success
                        )
                    }
                    stockJob?.await()?.let { res ->
                        _stockLiveStatus.value = LiveMarketStatus(
                            isRefreshing = false,
                            lastSuccessMs = if (res.success) res.fetchedAtMs else _stockLiveStatus.value.lastSuccessMs,
                            exchange = res.exchange,
                            statusMessage = res.message,
                            isError = !res.success
                        )
                    }
                }
            }
            recomputeAllAnalysis()
            refreshMarketContext()
        }
    }

    fun refreshMarketContext() {
        if (_isRefreshingContext.value) return
        viewModelScope.launch {
            _isRefreshingContext.value = true
            _macroStatus.value = MacroCalendar.evaluate()
            try {
                val s = _settings.value
                val cryptoSyms = s.allCryptoPairs().map { it.symbol }
                val stockSyms = s.allStockPairs().map { it.symbol }
                val allPairs = s.allSupportedPairs()
                val openSyms = _trackedSignals.value
                    .filter { it.status == SignalTrackStatus.OPEN.code }
                    .map { it.symbol }
                    .toSet()

                coroutineScope {
                    val derivJob = async {
                        runCatching { contextRepo.fetchCryptoDerivatives(cryptoSyms) }.getOrNull()
                    }
                    val earnJob = async {
                        runCatching { contextRepo.fetchUpcomingEarnings(stockSyms, openSyms) }.getOrNull()
                    }
                    val newsJob = async {
                        runCatching { contextRepo.fetchMarketNews(allPairs, openSyms) }.getOrNull()
                    }
                    derivJob.await()?.takeIf { it.isNotEmpty() }?.let { _derivativesMap.value = it }
                    earnJob.await()?.takeIf { it.isNotEmpty() }?.let { _upcomingEarnings.value = it }
                    newsJob.await()?.takeIf { it.isNotEmpty() }?.let { _newsHeadlines.value = it }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("WorkstationVM", "Market context refresh failed", e)
            } finally {
                _macroStatus.value = MacroCalendar.evaluate()
                _isRefreshingContext.value = false
            }
        }
    }

    fun runBacktest(config: BacktestConfig) {
        viewModelScope.launch {
            _isBacktesting.value = true
            val currentSettings = _settings.value
            val report = withContext(Dispatchers.Default) {
                val (candles, _) = marketRepo.loadCombinedCandles(config.symbol, config.timeframe)
                BacktestSimulator.run(candles, config, currentSettings)
            }
            _backtestReport.value = report
            if (report.errorMessage == null && report.tradeCount > 0) {
                withContext(Dispatchers.IO) {
                    dao.insertBacktestRecord(
                        BacktestRecordEntity(
                            symbol = config.symbol,
                            timeframeCode = config.timeframe.code,
                            strategyName = config.strategy.label,
                            tradeCount = report.tradeCount,
                            winRatePct = report.winRatePct,
                            profitFactor = report.profitFactor,
                            maxDrawdownPct = report.maxDrawdownPct,
                            expectancyPct = report.expectancyPct,
                            totalReturnPct = report.totalReturnPct,
                            benchmarkReturnPct = report.benchmarkBuyHoldPct,
                            runAtMs = System.currentTimeMillis()
                        )
                    )
                }
            }
            _isBacktesting.value = false
        }
    }

    fun runFourSystemBacktest(lookbackDays: Int = 365) {
        if (_isRunningFourSystemBacktest.value) return
        viewModelScope.launch {
            _isRunningFourSystemBacktest.value = true
            val currentSettings = _settings.value
            val report = withContext(Dispatchers.Default) {
                val cryptoPairs = currentSettings.allCryptoPairs().filter { it.assetClass == AssetClass.CRYPTO }
                val candlesMap = mutableMapOf<String, List<com.example.data.model.Candle>>()
                // (lookbackDays + 255d warmup for 1D EMA200) * 6 bars/day
                val barLimit = ((lookbackDays + 255) * 6).coerceAtLeast(3800)
                for (pair in cryptoPairs) {
                    val (candles, _) = marketRepo.loadRecentCombinedCandles(pair.symbol, Timeframe.H4, limit = barLimit)
                    if (candles.isNotEmpty()) {
                        candlesMap[pair.symbol] = candles
                    }
                }
                FourSystemBacktestEngine.runAcrossPairs(
                    candlesBySymbol = candlesMap,
                    settings = currentSettings,
                    lookbackDays = lookbackDays
                )
            }
            _fourSystemBacktestReport.value = report
            _isRunningFourSystemBacktest.value = false
        }
    }

    fun trackSetupManually(bundle: CoinAnalysisBundle) {
        viewModelScope.launch {
            val nowMs = System.currentTimeMillis()
            val s = _settings.value
            val existingOpen = _trackedSignals.value.any {
                it.symbol == bundle.symbol &&
                    it.status == SignalTrackStatus.OPEN.code &&
                    (nowMs - it.openedAtMs) < 15 * 60_000L
            }
            if (existingOpen) return@launch
            val created = SignalTrackerEngine.createFromBundle(
                bundle = bundle,
                isAutoLogged = false,
                nowMs = nowMs,
                settings = s
            ) ?: return@launch
            withContext(Dispatchers.IO) {
                dao.insertTrackedSignal(created)
            }
        }
    }

    fun closeTrackedSignalAtMarket(signal: TrackedSignalEntity) {
        viewModelScope.launch {
            val currentPrice = _coinBundles.value
                .firstOrNull { it.symbol == signal.symbol }
                ?.currentPrice
                ?: signal.entryPrice
            val closed = SignalTrackerEngine.closeManually(
                signal = signal,
                currentPrice = currentPrice,
                nowMs = System.currentTimeMillis(),
                settings = _settings.value
            )
            withContext(Dispatchers.IO) {
                dao.updateTrackedSignals(listOf(closed))
            }
        }
    }

    fun deleteTrackedSignal(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            dao.deleteTrackedSignal(id)
        }
    }

    fun clearResolvedSignals() {
        viewModelScope.launch(Dispatchers.IO) {
            dao.clearResolvedSignals()
        }
    }

    fun generatePlainEnglishExplanation(bundle: CoinAnalysisBundle) {
        viewModelScope.launch {
            _aiExplanationState.value = AiUiState.Loading
            try {
                var finalText = ""
                aiRepo.streamQuantitativeExplanation(bundle).collect { partial ->
                    finalText = partial
                    _aiExplanationState.value = AiUiState.Streaming(partial)
                }
                if (finalText.isNotBlank()) {
                    _aiExplanationState.value = AiUiState.Success(finalText)
                } else {
                    _aiExplanationState.value = AiUiState.Error("Empty AI explanation.")
                }
            } catch (e: TimeoutCancellationException) {
                Log.e("WorkstationVM", "AI explanation timed out", e)
                _aiExplanationState.value = AiUiState.Error("AI explanation timed out. Please retry.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("WorkstationVM", "AI explanation failed", e)
                _aiExplanationState.value = AiUiState.Error(e.localizedMessage ?: "Failed to generate explanation.")
            }
        }
    }

    fun clearAiExplanation() {
        _aiExplanationState.value = AiUiState.Idle
    }

    fun updateSettings(transform: (WorkstationSettings) -> WorkstationSettings) {
        viewModelScope.launch {
            settingsRepo.updateSettings(transform)
        }
    }

    fun sendTestAlert(): Boolean {
        return SignalNotifier.sendTestNotification(getApplication())
    }

    fun triggerBackgroundScanNow() {
        SignalMonitorScheduler.triggerImmediateScan(getApplication())
        refreshAllMarkets()
    }

    fun refreshBackgroundScanStatus() {
        _backgroundScanStatus.value = SignalNotifier.readLastBackgroundScan(getApplication())
    }
}
