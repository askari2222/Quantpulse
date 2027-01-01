package com.example.config

enum class AssetClass(val label: String) {
    CRYPTO("Crypto"),
    US_STOCK("US Stocks")
}

data class CryptoPair(
    val symbol: String,
    val baseAsset: String,
    val quoteAsset: String = "USDT",
    val displayName: String,
    val assetClass: AssetClass = AssetClass.CRYPTO
)

object PairRegistry {
    val defaultPairs: List<CryptoPair> = listOf(
        CryptoPair("BTCUSDT", "BTC", "USDT", "Bitcoin", AssetClass.CRYPTO),
        CryptoPair("ETHUSDT", "ETH", "USDT", "Ethereum", AssetClass.CRYPTO),
        CryptoPair("XRPUSDT", "XRP", "USDT", "XRP", AssetClass.CRYPTO),
        CryptoPair("ADAUSDT", "ADA", "USDT", "Cardano", AssetClass.CRYPTO),
        CryptoPair("LINKUSDT", "LINK", "USDT", "Chainlink", AssetClass.CRYPTO),
        CryptoPair("SOLUSDT", "SOL", "USDT", "Solana", AssetClass.CRYPTO),
        CryptoPair("LTCUSDT", "LTC", "USDT", "Litecoin", AssetClass.CRYPTO),
        CryptoPair("XLMUSDT", "XLM", "USDT", "Stellar", AssetClass.CRYPTO),
        CryptoPair("ZECUSDT", "ZEC", "USDT", "Zcash", AssetClass.CRYPTO)
    )

    val defaultUsStocks: List<CryptoPair> = listOf(
        CryptoPair("AAPL", "AAPL", "USD", "Apple Inc.", AssetClass.US_STOCK),
        CryptoPair("TSLA", "TSLA", "USD", "Tesla Inc.", AssetClass.US_STOCK),
        CryptoPair("TSM", "TSM", "USD", "TSMC (ADR)", AssetClass.US_STOCK),
        CryptoPair("SPCX", "SPCX", "USD", "SpaceX", AssetClass.US_STOCK),
        CryptoPair("MSTZ", "MSTZ", "USD", "T-Rex 2X Inv MSTR", AssetClass.US_STOCK),
        CryptoPair("CRCL", "CRCL", "USD", "Circle Internet", AssetClass.US_STOCK),
        CryptoPair("CBRS", "CBRS", "USD", "Cerebras Systems", AssetClass.US_STOCK),
        CryptoPair("AMAT", "AMAT", "USD", "Applied Materials", AssetClass.US_STOCK),
        CryptoPair("SMCI", "SMCI", "USD", "Super Micro Computer", AssetClass.US_STOCK),
        CryptoPair("BE", "BE", "USD", "Bloom Energy", AssetClass.US_STOCK),
        CryptoPair("APLD", "APLD", "USD", "Applied Digital", AssetClass.US_STOCK),
        CryptoPair("ASML", "ASML", "USD", "ASML Holding", AssetClass.US_STOCK),
        CryptoPair("AMD", "AMD", "USD", "AMD", AssetClass.US_STOCK),
        CryptoPair("MRVL", "MRVL", "USD", "Marvell Technology", AssetClass.US_STOCK),
        CryptoPair("AVGO", "AVGO", "USD", "Broadcom Inc.", AssetClass.US_STOCK),
        CryptoPair("KLAC", "KLAC", "USD", "KLA Corp.", AssetClass.US_STOCK),
        CryptoPair("LRCX", "LRCX", "USD", "Lam Research", AssetClass.US_STOCK),
        CryptoPair("MSFT", "MSFT", "USD", "Microsoft Corp.", AssetClass.US_STOCK),
        CryptoPair("NFLX", "NFLX", "USD", "Netflix Inc.", AssetClass.US_STOCK),
        CryptoPair("NOW", "NOW", "USD", "ServiceNow Inc.", AssetClass.US_STOCK),
        CryptoPair("NVDA", "NVDA", "USD", "NVIDIA Corp.", AssetClass.US_STOCK),
        CryptoPair("PLTR", "PLTR", "USD", "Palantir Tech", AssetClass.US_STOCK),
        CryptoPair("POET", "POET", "USD", "POET Technologies", AssetClass.US_STOCK),
        CryptoPair("QCOM", "QCOM", "USD", "Qualcomm Inc.", AssetClass.US_STOCK),
        CryptoPair("ARM", "ARM", "USD", "Arm Holdings", AssetClass.US_STOCK),
        CryptoPair("RTX", "RTX", "USD", "RTX Corp.", AssetClass.US_STOCK),
        CryptoPair("INTC", "INTC", "USD", "Intel Corp.", AssetClass.US_STOCK),
        CryptoPair("ZM", "ZM", "USD", "Zoom Comm.", AssetClass.US_STOCK),
        CryptoPair("MU", "MU", "USD", "Micron Technology", AssetClass.US_STOCK),
        CryptoPair("ANT", "ANT", "USD", "Anthropic, PBC", AssetClass.US_STOCK)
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
    H4("4H", "4h", 4L * 60L * 60_000L, 1, "4-Hour"),
    D1("1D", "1d", 24L * 60L * 60_000L, 1, "1-Day");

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
    val customStocksCsv: String = "",
    // Background monitoring & alerts
    val backgroundMonitorEnabled: Boolean = true,
    val backgroundIntervalMinutes: Int = 30,
    // Strategy Confluence
    val requireCrtConfluence: Boolean = true
) {
    fun allCryptoPairs(): List<CryptoPair> {
        val extras = customPairsCsv.split(",")
            .map { it.trim().uppercase() }
            .filter { it.length >= 5 && PairRegistry.defaultPairs.none { d -> d.symbol == it } }
            .distinct()
            .map { sym ->
                val base = sym.removeSuffix("USDT").removeSuffix("USD").ifBlank { sym }
                CryptoPair(sym, base, if (sym.endsWith("USDT")) "USDT" else "USD", base, AssetClass.CRYPTO)
            }
        return PairRegistry.defaultPairs + extras
    }

    fun allStockPairs(): List<CryptoPair> {
        val extras = customStocksCsv.split(",")
            .map { it.trim().uppercase() }
            .filter { it.isNotEmpty() && it.length <= 6 && PairRegistry.defaultUsStocks.none { d -> d.symbol == it } }
            .distinct()
            .map { sym ->
                CryptoPair(sym, sym, "USD", sym, AssetClass.US_STOCK)
            }
        return PairRegistry.defaultUsStocks + extras
    }

    fun allSupportedPairs(): List<CryptoPair> = allCryptoPairs() + allStockPairs()
}
