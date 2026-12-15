package com.example.notifications

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.analysis.Compact4hArchiveIndex
import com.example.analysis.TradeBias
import com.example.analysis.WorkstationAnalysisRunner
import com.example.config.SettingsRepository
import com.example.data.local.BundledDatasetSeeder
import com.example.data.local.QuantDatabase
import com.example.data.remote.MarketDataRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

class BackgroundSignalWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            val context = applicationContext
            val settings = SettingsRepository(context).settingsFlow.first()
            if (!settings.backgroundMonitorEnabled) {
                return Result.success()
            }

            val db = QuantDatabase.getInstance(context)
            val dao = db.quantDao()
            val marketRepo = MarketDataRepository(dao)

            withContext(Dispatchers.IO) {
                BundledDatasetSeeder.seedIfNeeded(context, db)
            }

            val symbols = settings.allSupportedPairs().map { it.symbol }
            val refreshResult = withContext(Dispatchers.IO) {
                marketRepo.refreshLiveMarketData(
                    symbols = symbols,
                    baseUrl = settings.exchangeBaseUrl,
                    exchangeName = settings.exchangeName,
                    candleLimit = 300
                )
            }

            val archiveCache = mutableMapOf<String, Compact4hArchiveIndex>()
            val scanOutput = withContext(Dispatchers.Default) {
                WorkstationAnalysisRunner.runFullAnalysis(
                    context = context,
                    dao = dao,
                    marketRepo = marketRepo,
                    settings = settings,
                    archiveIndexCache = archiveCache
                )
            }

            val nowMs = System.currentTimeMillis()
            val activeSignals = scanOutput.bundles.filter { it.decision.bias != TradeBias.WAIT }
            val sentAlerts = SignalNotifier.notifyTradeEvents(context, scanOutput)

            val summary = buildString {
                if (refreshResult.success) {
                    append("Synced ${refreshResult.exchange}")
                } else {
                    append("Offline fallback")
                }
                append(" • ${activeSignals.size} active signal(s)")
                if (sentAlerts > 0) {
                    append(" • $sentAlerts alert(s) sent")
                }
            }
            SignalNotifier.recordBackgroundScan(context, nowMs, summary)
            Log.d("BackgroundSignalWorker", summary)

            if (!refreshResult.success && runAttemptCount < 2) {
                Result.retry()
            } else {
                Result.success()
            }
        } catch (e: Exception) {
            Log.e("BackgroundSignalWorker", "Background scan failed", e)
            if (runAttemptCount < 2) Result.retry() else Result.failure()
        }
    }
}
