package com.example.config

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "quantpulse_settings")

class SettingsRepository(private val context: Context) {

    private object Keys {
        val EMA_FAST = intPreferencesKey("ema_fast")
        val EMA_20 = intPreferencesKey("ema_20")
        val EMA_50 = intPreferencesKey("ema_50")
        val EMA_100 = intPreferencesKey("ema_100")
        val EMA_200 = intPreferencesKey("ema_200")
        val SUPERTREND_ATR = intPreferencesKey("supertrend_atr")
        val SUPERTREND_MULT = doublePreferencesKey("supertrend_mult")
        val ADX_PERIOD = intPreferencesKey("adx_period")
        val RSI_PERIOD = intPreferencesKey("rsi_period")
        val MACD_FAST = intPreferencesKey("macd_fast")
        val MACD_SLOW = intPreferencesKey("macd_slow")
        val MACD_SIGNAL = intPreferencesKey("macd_signal")
        val BB_PERIOD = intPreferencesKey("bb_period")
        val BB_STD = doublePreferencesKey("bb_std")
        val ATR_PERIOD = intPreferencesKey("atr_period")
        val VOL_SMA_PERIOD = intPreferencesKey("vol_sma_period")
        val PIVOT_BARS = intPreferencesKey("pivot_bars")
        val MIN_DIR_PROB = doublePreferencesKey("min_dir_prob")
        val MIN_PROB_EDGE = doublePreferencesKey("min_prob_edge")
        val MIN_RR = doublePreferencesKey("min_rr")
        val MAX_VOL_PCT = doublePreferencesKey("max_vol_pct")
        val FEE_PCT = doublePreferencesKey("fee_pct")
        val SLIPPAGE_PCT = doublePreferencesKey("slippage_pct")
        val MIN_SAMPLES = intPreferencesKey("min_samples")
        val MODEL_TYPE = stringPreferencesKey("model_type")
        val EXCHANGE_URL = stringPreferencesKey("exchange_url")
        val EXCHANGE_NAME = stringPreferencesKey("exchange_name")
        val CUSTOM_PAIRS = stringPreferencesKey("custom_pairs")
        val CUSTOM_STOCKS = stringPreferencesKey("custom_stocks")
        val BG_MONITOR_ENABLED = booleanPreferencesKey("bg_monitor_enabled")
        val BG_INTERVAL_MIN = intPreferencesKey("bg_interval_minutes")
        val REQUIRE_CRT_CONFLUENCE = booleanPreferencesKey("require_crt_confluence")
    }

    val settingsFlow: Flow<WorkstationSettings> = context.settingsDataStore.data.map { prefs ->
        val default = WorkstationSettings()
        WorkstationSettings(
            emaFast = prefs[Keys.EMA_FAST] ?: default.emaFast,
            ema20 = prefs[Keys.EMA_20] ?: default.ema20,
            ema50 = prefs[Keys.EMA_50] ?: default.ema50,
            ema100 = prefs[Keys.EMA_100] ?: default.ema100,
            ema200 = prefs[Keys.EMA_200] ?: default.ema200,
            supertrendAtrPeriod = prefs[Keys.SUPERTREND_ATR] ?: default.supertrendAtrPeriod,
            supertrendMultiplier = prefs[Keys.SUPERTREND_MULT] ?: default.supertrendMultiplier,
            adxPeriod = prefs[Keys.ADX_PERIOD] ?: default.adxPeriod,
            rsiPeriod = prefs[Keys.RSI_PERIOD] ?: default.rsiPeriod,
            macdFast = prefs[Keys.MACD_FAST] ?: default.macdFast,
            macdSlow = prefs[Keys.MACD_SLOW] ?: default.macdSlow,
            macdSignal = prefs[Keys.MACD_SIGNAL] ?: default.macdSignal,
            bbPeriod = prefs[Keys.BB_PERIOD] ?: default.bbPeriod,
            bbStdDev = prefs[Keys.BB_STD] ?: default.bbStdDev,
            atrPeriod = prefs[Keys.ATR_PERIOD] ?: default.atrPeriod,
            volumeSmaPeriod = prefs[Keys.VOL_SMA_PERIOD] ?: default.volumeSmaPeriod,
            pivotLeftRightBars = prefs[Keys.PIVOT_BARS] ?: default.pivotLeftRightBars,
            minDirectionalProbabilityPct = prefs[Keys.MIN_DIR_PROB] ?: default.minDirectionalProbabilityPct,
            minProbabilityEdgePct = prefs[Keys.MIN_PROB_EDGE] ?: default.minProbabilityEdgePct,
            minRiskRewardRatio = prefs[Keys.MIN_RR] ?: default.minRiskRewardRatio,
            maxAcceptableVolatilityPct = prefs[Keys.MAX_VOL_PCT] ?: default.maxAcceptableVolatilityPct,
            tradingFeePct = prefs[Keys.FEE_PCT] ?: default.tradingFeePct,
            slippagePct = prefs[Keys.SLIPPAGE_PCT] ?: default.slippagePct,
            minComparableSamples = prefs[Keys.MIN_SAMPLES] ?: default.minComparableSamples,
            probabilityModelType = prefs[Keys.MODEL_TYPE]?.let { name ->
                ProbabilityModelType.entries.firstOrNull { it.name == name }
            } ?: default.probabilityModelType,
            exchangeBaseUrl = prefs[Keys.EXCHANGE_URL] ?: default.exchangeBaseUrl,
            exchangeName = prefs[Keys.EXCHANGE_NAME] ?: default.exchangeName,
            customPairsCsv = prefs[Keys.CUSTOM_PAIRS] ?: default.customPairsCsv,
            customStocksCsv = prefs[Keys.CUSTOM_STOCKS] ?: default.customStocksCsv,
            backgroundMonitorEnabled = prefs[Keys.BG_MONITOR_ENABLED] ?: default.backgroundMonitorEnabled,
            backgroundIntervalMinutes = (prefs[Keys.BG_INTERVAL_MIN] ?: default.backgroundIntervalMinutes).coerceAtLeast(15),
            requireCrtConfluence = prefs[Keys.REQUIRE_CRT_CONFLUENCE] ?: default.requireCrtConfluence
        )
    }

    suspend fun updateSettings(transform: (WorkstationSettings) -> WorkstationSettings) {
        context.settingsDataStore.edit { prefs ->
            val current = WorkstationSettings(
                emaFast = prefs[Keys.EMA_FAST] ?: 9,
                ema20 = prefs[Keys.EMA_20] ?: 20,
                ema50 = prefs[Keys.EMA_50] ?: 50,
                ema100 = prefs[Keys.EMA_100] ?: 100,
                ema200 = prefs[Keys.EMA_200] ?: 200,
                supertrendAtrPeriod = prefs[Keys.SUPERTREND_ATR] ?: 10,
                supertrendMultiplier = prefs[Keys.SUPERTREND_MULT] ?: 3.0,
                adxPeriod = prefs[Keys.ADX_PERIOD] ?: 14,
                rsiPeriod = prefs[Keys.RSI_PERIOD] ?: 14,
                macdFast = prefs[Keys.MACD_FAST] ?: 12,
                macdSlow = prefs[Keys.MACD_SLOW] ?: 26,
                macdSignal = prefs[Keys.MACD_SIGNAL] ?: 9,
                bbPeriod = prefs[Keys.BB_PERIOD] ?: 20,
                bbStdDev = prefs[Keys.BB_STD] ?: 2.0,
                atrPeriod = prefs[Keys.ATR_PERIOD] ?: 14,
                volumeSmaPeriod = prefs[Keys.VOL_SMA_PERIOD] ?: 20,
                pivotLeftRightBars = prefs[Keys.PIVOT_BARS] ?: 3,
                minDirectionalProbabilityPct = prefs[Keys.MIN_DIR_PROB] ?: 55.0,
                minProbabilityEdgePct = prefs[Keys.MIN_PROB_EDGE] ?: 12.0,
                minRiskRewardRatio = prefs[Keys.MIN_RR] ?: 1.5,
                maxAcceptableVolatilityPct = prefs[Keys.MAX_VOL_PCT] ?: 6.5,
                tradingFeePct = prefs[Keys.FEE_PCT] ?: 0.10,
                slippagePct = prefs[Keys.SLIPPAGE_PCT] ?: 0.05,
                minComparableSamples = prefs[Keys.MIN_SAMPLES] ?: 20,
                probabilityModelType = prefs[Keys.MODEL_TYPE]?.let { n ->
                    ProbabilityModelType.entries.firstOrNull { it.name == n }
                } ?: ProbabilityModelType.ENSEMBLE_QUANT,
                exchangeBaseUrl = prefs[Keys.EXCHANGE_URL] ?: "https://api.binance.com/",
                exchangeName = prefs[Keys.EXCHANGE_NAME] ?: "Binance",
                customPairsCsv = prefs[Keys.CUSTOM_PAIRS] ?: "",
                customStocksCsv = prefs[Keys.CUSTOM_STOCKS] ?: "",
                backgroundMonitorEnabled = prefs[Keys.BG_MONITOR_ENABLED] ?: true,
                backgroundIntervalMinutes = (prefs[Keys.BG_INTERVAL_MIN] ?: 30).coerceAtLeast(15),
                requireCrtConfluence = prefs[Keys.REQUIRE_CRT_CONFLUENCE] ?: true
            )
            val updated = transform(current)
            prefs[Keys.EMA_FAST] = updated.emaFast
            prefs[Keys.EMA_20] = updated.ema20
            prefs[Keys.EMA_50] = updated.ema50
            prefs[Keys.EMA_100] = updated.ema100
            prefs[Keys.EMA_200] = updated.ema200
            prefs[Keys.SUPERTREND_ATR] = updated.supertrendAtrPeriod
            prefs[Keys.SUPERTREND_MULT] = updated.supertrendMultiplier
            prefs[Keys.ADX_PERIOD] = updated.adxPeriod
            prefs[Keys.RSI_PERIOD] = updated.rsiPeriod
            prefs[Keys.MACD_FAST] = updated.macdFast
            prefs[Keys.MACD_SLOW] = updated.macdSlow
            prefs[Keys.MACD_SIGNAL] = updated.macdSignal
            prefs[Keys.BB_PERIOD] = updated.bbPeriod
            prefs[Keys.BB_STD] = updated.bbStdDev
            prefs[Keys.ATR_PERIOD] = updated.atrPeriod
            prefs[Keys.VOL_SMA_PERIOD] = updated.volumeSmaPeriod
            prefs[Keys.PIVOT_BARS] = updated.pivotLeftRightBars
            prefs[Keys.MIN_DIR_PROB] = updated.minDirectionalProbabilityPct
            prefs[Keys.MIN_PROB_EDGE] = updated.minProbabilityEdgePct
            prefs[Keys.MIN_RR] = updated.minRiskRewardRatio
            prefs[Keys.MAX_VOL_PCT] = updated.maxAcceptableVolatilityPct
            prefs[Keys.FEE_PCT] = updated.tradingFeePct
            prefs[Keys.SLIPPAGE_PCT] = updated.slippagePct
            prefs[Keys.MIN_SAMPLES] = updated.minComparableSamples
            prefs[Keys.MODEL_TYPE] = updated.probabilityModelType.name
            prefs[Keys.EXCHANGE_URL] = updated.exchangeBaseUrl
            prefs[Keys.EXCHANGE_NAME] = updated.exchangeName
            prefs[Keys.CUSTOM_PAIRS] = updated.customPairsCsv
            prefs[Keys.CUSTOM_STOCKS] = updated.customStocksCsv
            prefs[Keys.BG_MONITOR_ENABLED] = updated.backgroundMonitorEnabled
            prefs[Keys.BG_INTERVAL_MIN] = updated.backgroundIntervalMinutes.coerceAtLeast(15)
            prefs[Keys.REQUIRE_CRT_CONFLUENCE] = updated.requireCrtConfluence
        }
    }
}
