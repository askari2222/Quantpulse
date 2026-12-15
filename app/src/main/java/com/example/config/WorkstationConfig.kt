package com.example.config

data class CryptoPair(
    val symbol: String,
    val baseAsset: String,
    val quoteAsset: String = "USDT",
    val displayName: String
)

object PairRegistry {
    val defaultPairs: List<CryptoPair> = listOf(
        CryptoPair("BTCUSDT", "BTC", "USDT", "Bitcoin"),
        CryptoPair("ETHUSDT", "ETH", "USDT", "Ethereum"),
        CryptoPair("XRPUSDT", "XRP", "USDT", "XRP"),
        CryptoPair("ADAUSDT", "ADA", "USDT", "Cardano"),
        CryptoPair("LINKUSDT", "LINK", "USDT", "Chainlink"),
        CryptoPair("SOLUSDT", "SOL", "USDT", "Solana"),
        CryptoPair("LTCUSDT", "LTC", "USDT", "Litecoin"),
        CryptoPair("XLMUSDT", "XLM", "USDT", "Stellar")
    )
}

enum class Timeframe(
    val code: String,
    val binanceInterval: String,
    val intervalMs: Long,
    val barsPer4H: Int,
    val displayLabel: String
) {
    M15("15m", "15m", 15L * 60_000L, 16, "15-Minute"),
    H1("1H", "1h", 60L * 60_000L, 4, "1-Hour"),
    H4("4H", "4h", 4L * 60L * 60_000L, 1, "4-Hour");

    companion object {
        fun fromCode(code: String): Timeframe =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) || it.binanceInterval.equals(code, ignoreCase = true) }
                ?: H1
    }
}

enum class ProbabilityModelType(val label: String, val shortTag: String) {
    ENSEMBLE_QUANT("Calibrated Ensemble (Rules + k-NN + ML)", "Ensemble"),
    RULE_BASELINE("Rule-Based Quantitative Baseline", "Rules"),
    STATISTICAL_KNN("Statistical Comparable Setups (k-NN)", "Stats k-NN"),
    LOGISTIC_REGRESSION("Walk-Forward Logistic Regression", "LogReg ML"),
    RANDOM_FOREST("Walk-Forward Random Forest", "RF ML"),
    GRADIENT_BOOSTING("Walk-Forward Gradient Boosting", "GBM ML")
}

data class WorkstationSettings(
    // Trend indicator settings
    val emaFast: Int = 9,
    val ema20: Int = 20,
    val ema50: Int = 50,
    val ema100: Int = 100,
    val ema200: Int = 200,
    val supertrendAtrPeriod: Int = 10,
    val supertrendMultiplier: Double = 3.0,
    val adxPeriod: Int = 14,
    // Momentum & Volatility
    val rsiPeriod: Int = 14,
    val macdFast: Int = 12,
    val macdSlow: Int = 26,
    val macdSignal: Int = 9,
    val bbPeriod: Int = 20,
    val bbStdDev: Double = 2.0,
    val atrPeriod: Int = 14,
    val volumeSmaPeriod: Int = 20,
    val pivotLeftRightBars: Int = 3,
    // Decision & Risk thresholds
    val minDirectionalProbabilityPct: Double = 55.0,
    val minProbabilityEdgePct: Double = 12.0,
    val minRiskRewardRatio: Double = 1.5,
    val maxAcceptableVolatilityPct: Double = 6.5,
    val tradingFeePct: Double = 0.10,
    val slippagePct: Double = 0.05,
    val minComparableSamples: Int = 20,
    // Model & Exchange
    val probabilityModelType: ProbabilityModelType = ProbabilityModelType.ENSEMBLE_QUANT,
    val exchangeBaseUrl: String = "https://api.binance.com/",
    val exchangeName: String = "Binance",
    val customPairsCsv: String = "",
    // Background monitoring & alerts
    val backgroundMonitorEnabled: Boolean = true,
    val backgroundIntervalMinutes: Int = 30
) {
    fun allSupportedPairs(): List<CryptoPair> {
        val extras = customPairsCsv.split(",")
            .map { it.trim().uppercase() }
            .filter { it.length >= 5 && PairRegistry.defaultPairs.none { d -> d.symbol == it } }
            .distinct()
            .map { sym ->
                val base = sym.removeSuffix("USDT").removeSuffix("USD").ifBlank { sym }
                CryptoPair(sym, base, if (sym.endsWith("USDT")) "USDT" else "USD", base)
            }
        return PairRegistry.defaultPairs + extras
    }
}
