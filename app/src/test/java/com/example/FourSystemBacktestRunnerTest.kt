package com.example

import com.example.backtesting.FourSystemBacktestEngine
import com.example.config.PairRegistry
import com.example.config.Timeframe
import com.example.config.WorkstationSettings
import com.example.data.model.Candle
import com.example.data.model.DataSourceType
import com.example.data.validator.DatasetValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class FourSystemBacktestRunnerTest {

    @Test
    fun runRealOneYearCryptoBacktestOnBundledDatasets() {
        val candidateDirs = listOf(
            File("src/main/assets/datasets"),
            File("app/src/main/assets/datasets")
        )
        val datasetsDir = candidateDirs.firstOrNull { it.isDirectory }
        assertTrue("Datasets directory not found", datasetsDir != null)

        val candlesBySymbol = linkedMapOf<String, List<Candle>>()
        for (pair in PairRegistry.defaultPairs) {
            val csv = File(datasetsDir!!, "${pair.symbol}_4h.csv")
            if (!csv.exists()) continue
            val lines = csv.readLines()
            val out = ArrayList<Candle>(lines.size)
            for (i in 1 until lines.size) {
                val line = lines[i]
                if (line.isBlank()) continue
                val cols = line.split(",")
                if (cols.size < 7) continue
                val ts = DatasetValidator.parseTimestampUtc(cols[0].trim(), cols[1].trim()) ?: continue
                val o = cols[2].trim().toDoubleOrNull() ?: continue
                val h = cols[3].trim().toDoubleOrNull() ?: continue
                val l = cols[4].trim().toDoubleOrNull() ?: continue
                val c = cols[5].trim().toDoubleOrNull() ?: continue
                val v = cols[6].trim().toDoubleOrNull() ?: 0.0
                if (o <= 0.0 || h <= 0.0 || l <= 0.0 || c <= 0.0) continue
                out.add(
                    Candle(
                        timestampMs = ts,
                        open = o,
                        high = maxOf(h, o, c),
                        low = minOf(l, o, c),
                        close = c,
                        volume = v,
                        source = DataSourceType.HISTORICAL_UPLOAD,
                        exchange = "Binance (Bundled 4H)",
                        isClosed = true
                    )
                )
            }
            if (out.isNotEmpty()) {
                candlesBySymbol[pair.symbol] = out.sortedBy { it.timestampMs }
            }
        }

        val settings = WorkstationSettings()
        val report = FourSystemBacktestEngine.runAcrossPairs(
            candlesBySymbol = candlesBySymbol,
            settings = settings,
            lookbackDays = 365
        )

        assertNull(report.errorMessage)
        assertEquals(8, report.pairsAnalyzed)
        assertEquals(4, report.results.size)
        assertTrue(report.totalBarsScanned > 10_000)

        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        println("=== REAL 1-YEAR 4-SYSTEM CRYPTO BACKTEST (${fmt.format(Date(report.startTimestampMs))} to ${fmt.format(Date(report.endTimestampMs))}) ===")
        println("Pairs: ${report.pairsAnalyzed} | Total 4H Bars Scanned: ${report.totalBarsScanned}")
        for (res in report.results) {
            println(
                String.format(
                    Locale.US,
                    "%s | Trades=%d | Wins=%d | Losses=%d | WR=%.1f%% | NetRet=%+.2f%% | PF=%.2f | MaxDD=-%.2f%% | Exp=%+.2f%% | AvgHold=%.1fh | L=%dW/%dL | S=%dW/%dL",
                    res.system.code,
                    res.tradeCount,
                    res.wins,
                    res.losses,
                    res.winRatePct,
                    res.netReturnPct,
                    res.profitFactor,
                    res.maxDrawdownPct,
                    res.expectancyPct,
                    res.avgHoldHours,
                    res.longWins,
                    res.longLosses,
                    res.shortWins,
                    res.shortLosses
                )
            )
            val coinLine = res.perCoin.joinToString(" | ") { c ->
                "${c.symbol.removeSuffix("USDT")}:${c.wins}W/${c.losses}L(${String.format(Locale.US, "%.0f%%", c.winRatePct)},${String.format(Locale.US, "%+.1f%%", c.netReturnPct)})"
            }
            println("   Coins -> $coinLine")
        }
    }

    @Test
    fun runRealTwoYearCryptoBacktestOnBundledDatasets() {
        val candidateDirs = listOf(
            File("src/main/assets/datasets"),
            File("app/src/main/assets/datasets")
        )
        val datasetsDir = candidateDirs.firstOrNull { it.isDirectory }
        assertTrue("Datasets directory not found", datasetsDir != null)

        val candlesBySymbol = linkedMapOf<String, List<Candle>>()
        for (pair in PairRegistry.defaultPairs) {
            val csv = File(datasetsDir!!, "${pair.symbol}_4h.csv")
            if (!csv.exists()) continue
            val lines = csv.readLines()
            val out = ArrayList<Candle>(lines.size)
            for (i in 1 until lines.size) {
                val line = lines[i]
                if (line.isBlank()) continue
                val cols = line.split(",")
                if (cols.size < 7) continue
                val ts = DatasetValidator.parseTimestampUtc(cols[0].trim(), cols[1].trim()) ?: continue
                val o = cols[2].trim().toDoubleOrNull() ?: continue
                val h = cols[3].trim().toDoubleOrNull() ?: continue
                val l = cols[4].trim().toDoubleOrNull() ?: continue
                val c = cols[5].trim().toDoubleOrNull() ?: continue
                val v = cols[6].trim().toDoubleOrNull() ?: 0.0
                if (o <= 0.0 || h <= 0.0 || l <= 0.0 || c <= 0.0) continue
                out.add(
                    Candle(
                        timestampMs = ts,
                        open = o,
                        high = maxOf(h, o, c),
                        low = minOf(l, o, c),
                        close = c,
                        volume = v,
                        source = DataSourceType.HISTORICAL_UPLOAD,
                        exchange = "Binance (Bundled 4H)",
                        isClosed = true
                    )
                )
            }
            if (out.isNotEmpty()) {
                candlesBySymbol[pair.symbol] = out.sortedBy { it.timestampMs }
            }
        }

        val report = FourSystemBacktestEngine.runAcrossPairs(
            candlesBySymbol = candlesBySymbol,
            settings = WorkstationSettings(),
            lookbackDays = 730
        )

        assertNull(report.errorMessage)
        assertEquals(8, report.pairsAnalyzed)
        assertEquals(4, report.results.size)
        assertTrue(report.totalBarsScanned > 30_000)

        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        println("=== REAL 2-YEAR 4-SYSTEM CRYPTO BACKTEST (${fmt.format(Date(report.startTimestampMs))} to ${fmt.format(Date(report.endTimestampMs))}) ===")
        println("Pairs: ${report.pairsAnalyzed} | Total 4H Bars Scanned: ${report.totalBarsScanned}")
        for (res in report.results) {
            println(
                String.format(
                    Locale.US,
                    "%s | Trades=%d | Wins=%d | Losses=%d | WR=%.1f%% | NetRet=%+.2f%% | PF=%.2f | MaxDD=-%.2f%% | Exp=%+.2f%% | AvgHold=%.1fh | L=%dW/%dL | S=%dW/%dL",
                    res.system.code,
                    res.tradeCount,
                    res.wins,
                    res.losses,
                    res.winRatePct,
                    res.netReturnPct,
                    res.profitFactor,
                    res.maxDrawdownPct,
                    res.expectancyPct,
                    res.avgHoldHours,
                    res.longWins,
                    res.longLosses,
                    res.shortWins,
                    res.shortLosses
                )
            )
            val coinLine = res.perCoin.joinToString(" | ") { c ->
                "${c.symbol.removeSuffix("USDT")}:${c.wins}W/${c.losses}L(${String.format(Locale.US, "%.0f%%", c.winRatePct)},${String.format(Locale.US, "%+.1f%%", c.netReturnPct)})"
            }
            println("   Coins -> $coinLine")
        }
    }
}
