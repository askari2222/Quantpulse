package com.example.analysis

import android.content.Context
import android.util.Log
import com.example.config.Timeframe
import com.example.config.WorkstationSettings
import com.example.data.local.QuantDao
import com.example.data.model.Candle
import com.example.data.model.DataSourceType
import com.example.indicators.MomentumIndicators
import com.example.indicators.StructureBias
import com.example.indicators.TimeframeIndicatorSnapshot
import com.example.indicators.TrendIndicators
import com.example.indicators.VolatilityIndicators
import com.example.indicators.VolumeIndicators
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Compact, memory-safe primitive representation of a coin's full multi-year 4H candle archive
 * (e.g. 20,000+ candles stored in ~1.1 MB of flat primitive arrays instead of ~45 MB of boxed objects).
 */
class Compact4hArchiveIndex(
    val symbol: String,
    val barCount: Int,
    val earliestMs: Long,
    val latestMs: Long,
    val timestampsMs: LongArray,
    val featuresFlat: FloatArray, // stride = FEATURE_DIM
    val ret1BarPct: FloatArray,   // +4h
    val ret2BarPct: FloatArray,   // +8h
    val ret3BarPct: FloatArray,   // +12h
    val ret6BarPct: FloatArray,   // +24h
    val mfe6BarPct: FloatArray,   // Max favorable excursion over next 24h (upside %)
    val mae6BarPct: FloatArray,   // Max adverse excursion over next 24h (downside %, negative)
    val atrPctArr: FloatArray,
    val bullSignalMask: ByteArray, // 1 if causal bullish trend+momentum bar
    val bearSignalMask: ByteArray  // 1 if causal bearish trend+momentum bar
) {
    companion object {
        const val FEATURE_DIM = 9
        const val FILE_VERSION = 1
    }
}

data class FullArchiveAnalogMatch(
    val timestampMs: Long,
    val dateLabel: String,
    val similarityPct: Double,
    val return4hPct: Double,
    val return24hPct: Double,
    val maxUpside24hPct: Double,
    val maxDrawdown24hPct: Double,
    val outcomeLabel: String
)

data class SignalBacktestTrackRecord(
    val directionLabel: String, // "LONG SETUP" or "SHORT SETUP"
    val totalSignals: Int,
    val winRatePct: Double,
    val profitFactor: Double,
    val expectancyPct: Double,
    val totalReturnPct: Double,
    val maxDrawdownPct: Double,
    val bullRegimeWinRatePct: Double?,
    val bearRegimeWinRatePct: Double?,
    val chopRegimeWinRatePct: Double?,
    val equityCurve: List<Double>
)

data class LiveArchiveComparison(
    val symbol: String,
    val archiveBarsCount: Int,
    val archiveEarliestMs: Long,
    val archiveLatestMs: Long,
    val matchedSampleCount: Int,
    val probUp24hPct: Double,
    val probDown24hPct: Double,
    val probSideways24hPct: Double,
    val meanReturn24hPct: Double,
    val medianReturn24hPct: Double,
    val p25Return24hPct: Double,
    val p75Return24hPct: Double,
    val typicalUpside24hPct: Double,
    val typicalDrawdown24hPct: Double,
    val probUp4hPct: Double,
    val probDown4hPct: Double,
    val probSideways4hPct: Double,
    val meanReturn4hPct: Double,
    val topHistoricalMatches: List<FullArchiveAnalogMatch>,
    val longTrackRecord: SignalBacktestTrackRecord?,
    val shortTrackRecord: SignalBacktestTrackRecord?,
    val dominantInsight: String
)

object ArchiveIndexEngine {

    private const val TAG = "ArchiveIndexEngine"
    private const val INDEX_DIR = "archive_index_v1"

    /**
     * Ensures a compact binary 4H feature index exists for [symbol].
     * Processes one symbol at a time to keep transient heap below ~8 MB even for 20,000+ bars.
     */
    suspend fun loadOrBuildIndex(
        context: Context,
        dao: QuantDao,
        symbol: String
    ): Compact4hArchiveIndex? {
        val dir = File(context.filesDir, INDEX_DIR).apply { mkdirs() }
        val file = File(dir, "${symbol}_4h.idx")

        val dbRows = dao.getCandlesBySource(symbol, Timeframe.H4.code, DataSourceType.HISTORICAL_UPLOAD.name)
        if (dbRows.size < 60) return null

        val expectedCount = dbRows.size
        val expectedLatest = dbRows.last().timestampMs

        if (file.exists()) {
            readBinaryIndex(file, symbol)?.let { cached ->
                if (cached.barCount == expectedCount && cached.latestMs == expectedLatest) {
                    return cached
                }
            }
        }

        val candles = dbRows.map { it.toDomain() }
        val built = buildIndexFromCandles(symbol, candles) ?: return null
        writeBinaryIndex(file, built)
        return built
    }

    fun buildIndexFromCandles(
        symbol: String,
        candles: List<Candle>
    ): Compact4hArchiveIndex? {
        val n = candles.size
        if (n < 60) return null

        val closes = candles.map { it.close }
        val ema20 = TrendIndicators.ema(closes, 20)
        val ema50 = TrendIndicators.ema(closes, 50)
        val ema200 = TrendIndicators.ema(closes, 200)
        val supertrend = TrendIndicators.supertrend(candles, 10, 3.0)
        val adx = TrendIndicators.adx(candles, 14)
        val rsi14 = MomentumIndicators.rsi(closes, 14)
        val macd = MomentumIndicators.macd(closes, 12, 26, 9)
        val atr14 = VolatilityIndicators.atr(candles, 14)
        val volume = VolumeIndicators.calculate(candles, 20)

        val timestamps = LongArray(n) { candles[it].timestampMs }
        val dim = Compact4hArchiveIndex.FEATURE_DIM
        val features = FloatArray(n * dim)
        val ret1 = FloatArray(n)
        val ret2 = FloatArray(n)
        val ret3 = FloatArray(n)
        val ret6 = FloatArray(n)
        val mfe6 = FloatArray(n)
        val mae6 = FloatArray(n)
        val atrPctArr = FloatArray(n)
        val bullMask = ByteArray(n)
        val bearMask = ByteArray(n)

        for (t in 0 until n) {
            val close = closes[t].coerceAtLeast(1e-9)
            val atr = atr14[t].coerceAtLeast(close * 0.001)
            val atrPct = ((atr / close) * 100.0).coerceIn(0.1, 15.0)
            atrPctArr[t] = atrPct.toFloat()

            val emaSlope = ((ema20[t] - ema50[t]) / close * 100.0).coerceIn(-4.0, 4.0)
            val ema200Dist = ((close - ema200[t]) / close * 100.0).coerceIn(-8.0, 8.0) / 2.0
            val rsiNorm = ((rsi14[t] - 50.0) / 25.0).coerceIn(-2.0, 2.0)
            val macdNorm = (macd.histogram[t] / atr).coerceIn(-3.0, 3.0)
            val stDir = supertrend.directions[t].toDouble()
            val adxBias = (((adx.plusDi[t] - adx.minusDi[t]) / 50.0) * (adx.adx[t] / 40.0).coerceIn(0.2, 1.5)).coerceIn(-2.0, 2.0)
            val rvolNorm = (volume.relativeVolume[t] - 1.0).coerceIn(-1.0, 2.5)
            val volRegime = (atrPct.coerceIn(0.1, 10.0) / 3.0)
            val localBias = when {
                ema20[t] > ema50[t] && stDir > 0 -> 1.0
                ema20[t] < ema50[t] && stDir < 0 -> -1.0
                else -> 0.0
            }

            val base = t * dim
            features[base] = emaSlope.toFloat()
            features[base + 1] = ema200Dist.toFloat()
            features[base + 2] = rsiNorm.toFloat()
            features[base + 3] = macdNorm.toFloat()
            features[base + 4] = stDir.toFloat()
            features[base + 5] = adxBias.toFloat()
            features[base + 6] = rvolNorm.toFloat()
            features[base + 7] = volRegime.toFloat()
            features[base + 8] = localBias.toFloat()

            if (t + 1 < n) ret1[t] = (((closes[t + 1] - close) / close) * 100.0).toFloat()
            if (t + 2 < n) ret2[t] = (((closes[t + 2] - close) / close) * 100.0).toFloat()
            if (t + 3 < n) ret3[t] = (((closes[t + 3] - close) / close) * 100.0).toFloat()
            if (t + 6 < n) {
                ret6[t] = (((closes[t + 6] - close) / close) * 100.0).toFloat()
                var maxH = close
                var minL = close
                for (k in 1..6) {
                    val ck = candles[t + k]
                    if (ck.high > maxH) maxH = ck.high
                    if (ck.low < minL) minL = ck.low
                }
                mfe6[t] = (((maxH - close) / close) * 100.0).toFloat()
                mae6[t] = (((minL - close) / close) * 100.0).toFloat()
            }

            val isBull = ema20[t] > ema50[t] && stDir > 0 && rsi14[t] > 50.0 && macd.histogram[t] > 0.0
            val isBear = ema20[t] < ema50[t] && stDir < 0 && rsi14[t] < 50.0 && macd.histogram[t] < 0.0
            bullMask[t] = if (isBull) 1 else 0
            bearMask[t] = if (isBear) 1 else 0
        }

        return Compact4hArchiveIndex(
            symbol = symbol,
            barCount = n,
            earliestMs = timestamps.first(),
            latestMs = timestamps.last(),
            timestampsMs = timestamps,
            featuresFlat = features,
            ret1BarPct = ret1,
            ret2BarPct = ret2,
            ret3BarPct = ret3,
            ret6BarPct = ret6,
            mfe6BarPct = mfe6,
            mae6BarPct = mae6,
            atrPctArr = atrPctArr,
            bullSignalMask = bullMask,
            bearSignalMask = bearMask
        )
    }

    /**
     * Automatically compares the current live 4H snapshot against the entire 2017–2026 4H archive.
     */
    fun compareLiveAgainstArchive(
        index: Compact4hArchiveIndex,
        liveSnap4h: TimeframeIndicatorSnapshot,
        settings: WorkstationSettings
    ): LiveArchiveComparison? {
        val closed = liveSnap4h.closedCandles
        if (closed.size < 30 || index.barCount < 60) return null

        val lastIdx = closed.lastIndex
        val liveCandle = closed[lastIdx]
        val close = liveCandle.close.coerceAtLeast(1e-9)
        val atr = liveSnap4h.atr14[lastIdx].coerceAtLeast(close * 0.001)
        val atrPct = ((atr / close) * 100.0).coerceIn(0.1, 15.0)
        val stBias = when (liveSnap4h.structure.bias) {
            StructureBias.BULLISH -> 1.0
            StructureBias.BEARISH -> -1.0
            else -> 0.0
        }

        val curVec = doubleArrayOf(
            ((liveSnap4h.ema20[lastIdx] - liveSnap4h.ema50[lastIdx]) / close * 100.0).coerceIn(-4.0, 4.0),
            ((close - liveSnap4h.ema200[lastIdx]) / close * 100.0).coerceIn(-8.0, 8.0) / 2.0,
            ((liveSnap4h.rsi14[lastIdx] - 50.0) / 25.0).coerceIn(-2.0, 2.0),
            (liveSnap4h.macd.histogram[lastIdx] / atr).coerceIn(-3.0, 3.0),
            liveSnap4h.supertrend.directions[lastIdx].toDouble(),
            (((liveSnap4h.adx.plusDi[lastIdx] - liveSnap4h.adx.minusDi[lastIdx]) / 50.0) * (liveSnap4h.adx.adx[lastIdx] / 40.0).coerceIn(0.2, 1.5)).coerceIn(-2.0, 2.0),
            (liveSnap4h.volume.relativeVolume[lastIdx] - 1.0).coerceIn(-1.0, 2.5),
            (atrPct.coerceIn(0.1, 10.0) / 3.0),
            stBias
        )

        val dim = Compact4hArchiveIndex.FEATURE_DIM
        val warmup = 25
        // Exclude bars overlapping or within 24h of current bar to prevent duplicate-window leakage
        val cutoffTs = liveCandle.timestampMs - (6 * Timeframe.H4.intervalMs)
        val maxIdx = (index.barCount - 7).coerceAtLeast(warmup)
        if (maxIdx <= warmup) return null

        // Feature means & stds across the full archive
        val means = DoubleArray(dim)
        val stds = DoubleArray(dim) { 1.0 }
        var validCount = 0
        for (i in warmup..maxIdx) {
            if (index.timestampsMs[i] >= cutoffTs) break
            val base = i * dim
            for (d in 0 until dim) means[d] += index.featuresFlat[base + d]
            validCount++
        }
        if (validCount < 25) return null
        for (d in 0 until dim) means[d] /= validCount.toDouble()

        val vars = DoubleArray(dim)
        for (i in warmup until warmup + validCount) {
            val base = i * dim
            for (d in 0 until dim) {
                val diff = index.featuresFlat[base + d] - means[d]
                vars[d] += diff * diff
            }
        }
        for (d in 0 until dim) {
            stds[d] = sqrt(vars[d] / validCount.toDouble()).coerceAtLeast(0.25)
        }

        // Standardize live query vector once
        val zCur = DoubleArray(dim) { d -> (curVec[d] - means[d]) / stds[d] }

        // Keep top K=45 nearest neighbors using a simple bounded selection (zero giant Pair list allocation)
        val k = min(45, validCount)
        val bestIndices = IntArray(k) { -1 }
        val bestDists = DoubleArray(k) { Double.MAX_VALUE }
        var worstSlot = 0

        for (i in warmup until warmup + validCount) {
            val base = i * dim
            var distSq = 0.0
            for (d in 0 until dim) {
                val z = (index.featuresFlat[base + d] - means[d]) / stds[d]
                val diff = z - zCur[d]
                distSq += diff * diff
            }
            val dist = sqrt(distSq / dim.toDouble())
            if (dist < bestDists[worstSlot]) {
                bestDists[worstSlot] = dist
                bestIndices[worstSlot] = i
                // Find new worst in K=45
                var wIdx = 0
                var wVal = bestDists[0]
                for (m in 1 until k) {
                    if (bestDists[m] > wVal) {
                        wVal = bestDists[m]
                        wIdx = m
                    }
                }
                worstSlot = wIdx
            }
        }

        val sortedNeighbors = (0 until k)
            .filter { bestIndices[it] >= 0 }
            .map { bestIndices[it] to bestDists[it] }
            .sortedBy { it.second }

        val deadband24h = max(0.35, 0.35 * atrPct * sqrt(6.0)).coerceAtMost(3.0)
        val deadband4h = max(0.20, 0.35 * atrPct).coerceAtMost(1.8)

        var wUp24 = 0.0; var wDown24 = 0.0; var wSide24 = 0.0
        var wUp4 = 0.0; var wDown4 = 0.0; var wSide4 = 0.0
        var wSum = 0.0
        var wRet24 = 0.0; var wRet4 = 0.0
        val ret24List = ArrayList<Double>(k)
        val mfeList = ArrayList<Double>(k)
        val maeList = ArrayList<Double>(k)

        for ((idx, dist) in sortedNeighbors) {
            val w = 1.0 / (0.25 + dist)
            wSum += w
            val r24 = index.ret6BarPct[idx].toDouble()
            val r4 = index.ret1BarPct[idx].toDouble()
            wRet24 += w * r24
            wRet4 += w * r4
            ret24List.add(r24)
            mfeList.add(index.mfe6BarPct[idx].toDouble())
            maeList.add(index.mae6BarPct[idx].toDouble())

            when {
                r24 > deadband24h -> wUp24 += w
                r24 < -deadband24h -> wDown24 += w
                else -> wSide24 += w
            }
            when {
                r4 > deadband4h -> wUp4 += w
                r4 < -deadband4h -> wDown4 += w
                else -> wSide4 += w
            }
        }

        ret24List.sort()
        mfeList.sort()
        maeList.sort()

        val pUp24 = ((wUp24 + 0.5) / (wSum + 1.5))
        val pDown24 = ((wDown24 + 0.5) / (wSum + 1.5))
        val pSide24 = ((wSide24 + 0.5) / (wSum + 1.5))
        val norm24 = normalize3(pUp24, pDown24, pSide24)

        val pUp4 = ((wUp4 + 0.5) / (wSum + 1.5))
        val pDown4 = ((wDown4 + 0.5) / (wSum + 1.5))
        val pSide4 = ((wSide4 + 0.5) / (wSum + 1.5))
        val norm4 = normalize3(pUp4, pDown4, pSide4)

        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val topMatches = sortedNeighbors.take(8).map { (idx, dist) ->
            val r24 = index.ret6BarPct[idx].toDouble()
            val label = when {
                r24 > deadband24h -> "UP"
                r24 < -deadband24h -> "DOWN"
                else -> "SIDEWAYS"
            }
            FullArchiveAnalogMatch(
                timestampMs = index.timestampsMs[idx],
                dateLabel = fmt.format(Date(index.timestampsMs[idx])) + " UTC",
                similarityPct = (exp(-dist) * 100.0).coerceIn(10.0, 99.9),
                return4hPct = index.ret1BarPct[idx].toDouble(),
                return24hPct = r24,
                maxUpside24hPct = index.mfe6BarPct[idx].toDouble(),
                maxDrawdown24hPct = index.mae6BarPct[idx].toDouble(),
                outcomeLabel = label
            )
        }

        val longRec = simulateHistoricalRuleTrackRecord(index, isLong = true, settings = settings)
        val shortRec = simulateHistoricalRuleTrackRecord(index, isLong = false, settings = settings)

        val mean24 = if (wSum > 0.0) wRet24 / wSum else 0.0
        val mean4 = if (wSum > 0.0) wRet4 / wSum else 0.0
        val median24 = percentile(ret24List, 0.50)
        val p25 = percentile(ret24List, 0.25)
        val p75 = percentile(ret24List, 0.75)
        val typUp = percentile(mfeList, 0.75)
        val typDd = percentile(maeList, 0.25)

        val leanText = when {
            norm24[0] > norm24[1] + 0.10 -> "Bullish edge (${"%.0f".format(norm24[0] * 100)}% UP vs ${"%.0f".format(norm24[1] * 100)}% DOWN)"
            norm24[1] > norm24[0] + 0.10 -> "Bearish edge (${"%.0f".format(norm24[1] * 100)}% DOWN vs ${"%.0f".format(norm24[0] * 100)}% UP)"
            else -> "Balanced / choppy (${"%.0f".format(norm24[0] * 100)}% UP / ${"%.0f".format(norm24[1] * 100)}% DOWN)"
        }
        val insight = "Across ${index.barCount} historical 4H bars, the ${sortedNeighbors.size} closest setups showed a $leanText over 24h with median ${if (median24 >= 0) "+" else ""}${"%.2f".format(median24)}%."

        return LiveArchiveComparison(
            symbol = index.symbol,
            archiveBarsCount = index.barCount,
            archiveEarliestMs = index.earliestMs,
            archiveLatestMs = index.latestMs,
            matchedSampleCount = sortedNeighbors.size,
            probUp24hPct = norm24[0] * 100.0,
            probDown24hPct = norm24[1] * 100.0,
            probSideways24hPct = norm24[2] * 100.0,
            meanReturn24hPct = mean24,
            medianReturn24hPct = median24,
            p25Return24hPct = p25,
            p75Return24hPct = p75,
            typicalUpside24hPct = typUp,
            typicalDrawdown24hPct = typDd,
            probUp4hPct = norm4[0] * 100.0,
            probDown4hPct = norm4[1] * 100.0,
            probSideways4hPct = norm4[2] * 100.0,
            meanReturn4hPct = mean4,
            topHistoricalMatches = topMatches,
            longTrackRecord = longRec,
            shortTrackRecord = shortRec,
            dominantInsight = insight
        )
    }

    /**
     * Simulates non-overlapping 24h-horizon trades across the entire 4H archive whenever
     * the causal trend+momentum rule fired, factoring fees + slippage and ATR stop/target caps.
     */
    private fun simulateHistoricalRuleTrackRecord(
        index: Compact4hArchiveIndex,
        isLong: Boolean,
        settings: WorkstationSettings
    ): SignalBacktestTrackRecord? {
        val warmup = 50
        val maxIdx = index.barCount - 7
        if (maxIdx <= warmup) return null

        val roundTripCostPct = 2.0 * (settings.tradingFeePct + settings.slippagePct)
        val dim = Compact4hArchiveIndex.FEATURE_DIM

        var eq = 100.0
        var peak = 100.0
        var maxDd = 0.0
        val curve = ArrayList<Double>(256).apply { add(100.0) }

        var count = 0
        var wins = 0
        var sumWin = 0.0
        var sumLossAbs = 0.0
        var sumRet = 0.0

        var bullCount = 0; var bullWins = 0
        var bearCount = 0; var bearWins = 0
        var chopCount = 0; var chopWins = 0

        var i = warmup
        while (i <= maxIdx) {
            val trigger = if (isLong) index.bullSignalMask[i] == 1.toByte() else index.bearSignalMask[i] == 1.toByte()
            if (!trigger) {
                i++
                continue
            }

            val atrPct = index.atrPctArr[i].toDouble().coerceIn(0.3, 8.0)
            val stopPct = 1.5 * atrPct
            val targetPct = 2.5 * atrPct

            val rawRet24 = index.ret6BarPct[i].toDouble()
            val mfe = index.mfe6BarPct[i].toDouble()
            val mae = index.mae6BarPct[i].toDouble() // <= 0

            val grossRet = if (isLong) {
                when {
                    mae <= -stopPct -> -stopPct
                    mfe >= targetPct -> targetPct
                    else -> rawRet24
                }
            } else {
                // Short profit comes from adverse price drop (-mae is max drop, mfe is adverse rally)
                when {
                    mfe >= stopPct -> -stopPct
                    -mae >= targetPct -> targetPct
                    else -> -rawRet24
                }
            }

            val netRet = grossRet - roundTripCostPct
            count++
            sumRet += netRet
            if (netRet > 0.0) {
                wins++
                sumWin += netRet
            } else {
                sumLossAbs += abs(netRet)
            }

            val base = i * dim
            val adxBias = abs(index.featuresFlat[base + 5].toDouble())
            val emaSlope = index.featuresFlat[base].toDouble()
            when {
                adxBias >= 0.45 && emaSlope > 0.0 -> {
                    bullCount++
                    if (netRet > 0.0) bullWins++
                }
                adxBias >= 0.45 && emaSlope < 0.0 -> {
                    bearCount++
                    if (netRet > 0.0) bearWins++
                }
                else -> {
                    chopCount++
                    if (netRet > 0.0) chopWins++
                }
            }

            eq *= (1.0 + netRet / 100.0).coerceAtLeast(0.05)
            curve.add(eq)
            if (eq > peak) peak = eq
            val dd = if (peak > 0.0) ((peak - eq) / peak) * 100.0 else 0.0
            if (dd > maxDd) maxDd = dd

            // Non-overlapping 24h step (6 x 4h bars)
            i += 6
        }

        if (count == 0) return null

        // Downsample equity curve to max 120 points for crisp UI rendering
        val compactCurve = if (curve.size <= 120) {
            curve
        } else {
            val step = (curve.size - 1).toDouble() / 119.0
            List(120) { k -> curve[(k * step).toInt().coerceIn(0, curve.lastIndex)] }
        }

        val pf = when {
            sumLossAbs > 1e-9 -> sumWin / sumLossAbs
            sumWin > 0.0 -> 9.99
            else -> 0.0
        }

        return SignalBacktestTrackRecord(
            directionLabel = if (isLong) "LONG SETUP" else "SHORT SETUP",
            totalSignals = count,
            winRatePct = (wins.toDouble() / count) * 100.0,
            profitFactor = pf,
            expectancyPct = sumRet / count.toDouble(),
            totalReturnPct = eq - 100.0,
            maxDrawdownPct = maxDd,
            bullRegimeWinRatePct = if (bullCount > 0) (bullWins.toDouble() / bullCount) * 100.0 else null,
            bearRegimeWinRatePct = if (bearCount > 0) (bearWins.toDouble() / bearCount) * 100.0 else null,
            chopRegimeWinRatePct = if (chopCount > 0) (chopWins.toDouble() / chopCount) * 100.0 else null,
            equityCurve = compactCurve
        )
    }

    private fun writeBinaryIndex(file: File, index: Compact4hArchiveIndex) {
        try {
            DataOutputStream(BufferedOutputStream(file.outputStream())).use { out ->
                out.writeInt(Compact4hArchiveIndex.FILE_VERSION)
                out.writeInt(index.barCount)
                out.writeLong(index.earliestMs)
                out.writeLong(index.latestMs)
                for (v in index.timestampsMs) out.writeLong(v)
                for (v in index.featuresFlat) out.writeFloat(v)
                for (v in index.ret1BarPct) out.writeFloat(v)
                for (v in index.ret2BarPct) out.writeFloat(v)
                for (v in index.ret3BarPct) out.writeFloat(v)
                for (v in index.ret6BarPct) out.writeFloat(v)
                for (v in index.mfe6BarPct) out.writeFloat(v)
                for (v in index.mae6BarPct) out.writeFloat(v)
                for (v in index.atrPctArr) out.writeFloat(v)
                out.write(index.bullSignalMask)
                out.write(index.bearSignalMask)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed writing archive index for ${index.symbol}", e)
        }
    }

    private fun readBinaryIndex(file: File, symbol: String): Compact4hArchiveIndex? {
        return try {
            DataInputStream(BufferedInputStream(file.inputStream())).use { inp ->
                val ver = inp.readInt()
                if (ver != Compact4hArchiveIndex.FILE_VERSION) return null
                val n = inp.readInt()
                if (n < 60 || n > 100_000) return null
                val earliest = inp.readLong()
                val latest = inp.readLong()
                val timestamps = LongArray(n) { inp.readLong() }
                val dim = Compact4hArchiveIndex.FEATURE_DIM
                val features = FloatArray(n * dim) { inp.readFloat() }
                val ret1 = FloatArray(n) { inp.readFloat() }
                val ret2 = FloatArray(n) { inp.readFloat() }
                val ret3 = FloatArray(n) { inp.readFloat() }
                val ret6 = FloatArray(n) { inp.readFloat() }
                val mfe6 = FloatArray(n) { inp.readFloat() }
                val mae6 = FloatArray(n) { inp.readFloat() }
                val atrPct = FloatArray(n) { inp.readFloat() }
                val bull = ByteArray(n).also { inp.readFully(it) }
                val bear = ByteArray(n).also { inp.readFully(it) }
                Compact4hArchiveIndex(
                    symbol = symbol,
                    barCount = n,
                    earliestMs = earliest,
                    latestMs = latest,
                    timestampsMs = timestamps,
                    featuresFlat = features,
                    ret1BarPct = ret1,
                    ret2BarPct = ret2,
                    ret3BarPct = ret3,
                    ret6BarPct = ret6,
                    mfe6BarPct = mfe6,
                    mae6BarPct = mae6,
                    atrPctArr = atrPct,
                    bullSignalMask = bull,
                    bearSignalMask = bear
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed reading archive index for $symbol; rebuilding.", e)
            null
        }
    }

    private fun normalize3(a: Double, b: Double, c: Double): DoubleArray {
        val ca = a.coerceAtLeast(0.001)
        val cb = b.coerceAtLeast(0.001)
        val cc = c.coerceAtLeast(0.001)
        val s = ca + cb + cc
        return doubleArrayOf(ca / s, cb / s, cc / s)
    }

    private fun percentile(sorted: List<Double>, q: Double): Double {
        if (sorted.isEmpty()) return 0.0
        val idx = (q * (sorted.size - 1)).coerceIn(0.0, (sorted.size - 1).toDouble())
        val lo = idx.toInt()
        val hi = min(lo + 1, sorted.lastIndex)
        val frac = idx - lo
        return sorted[lo] * (1.0 - frac) + sorted[hi] * frac
    }
}
