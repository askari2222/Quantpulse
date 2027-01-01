package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.analysis.CrtDirection
import com.example.analysis.CrtSetupStatus
import com.example.analysis.CrtSweepAnalysis
import com.example.analysis.HorizonForecast
import com.example.analysis.RiskScenario
import com.example.analysis.TradeBias
import com.example.analysis.TradingSystem
import com.example.analysis.WickClusterAnalysis
import com.example.analysis.WickSetupStatus
import com.example.analysis.WickSignalType
import com.example.analysis.WickZoneType
import com.example.data.model.TimeframeHealthState
import com.example.indicators.TimeframeIndicatorSnapshot
import com.example.indicators.TrendDirection
import com.example.ui.theme.BearishCrimson
import com.example.ui.theme.BearishCrimsonDim
import com.example.ui.theme.BearishText
import com.example.ui.theme.BullishEmerald
import com.example.ui.theme.BullishEmeraldDim
import com.example.ui.theme.BullishText
import com.example.ui.theme.CautionAmber
import com.example.ui.theme.CautionAmberDim
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.MonoNumberStyle
import com.example.ui.theme.NeutralSlate
import com.example.ui.theme.NeutralSlateDim
import com.example.ui.theme.StockEquitySky
import com.example.ui.theme.SystemScoreOrchid
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalCard
import com.example.ui.theme.TerminalGridLine
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.VioletAccent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

fun formatCryptoPrice(price: Double, isStock: Boolean = false): String = when {
    price <= 0.0 -> "--"
    price >= 1000.0 -> "$${"%,.2f".format(Locale.US, price)}"
    isStock && price >= 1.0 -> "$${"%.2f".format(Locale.US, price)}"
    price >= 1.0 -> "$${"%.4f".format(Locale.US, price)}"
    else -> "$${"%.5f".format(Locale.US, price)}"
}

fun formatSignedPct(pct: Double?): String {
    if (pct == null || !pct.isFinite()) return "--"
    val sign = if (pct > 0.0) "+" else ""
    return "$sign${"%.2f".format(Locale.US, pct)}%"
}

fun formatUtcTimestamp(tsMs: Long?): String {
    if (tsMs == null) return "Never"
    val fmt = SimpleDateFormat("MMM dd, HH:mm:ss 'UTC'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }
    return fmt.format(Date(tsMs))
}

@Composable
fun DecisionBadge(
    bias: TradeBias,
    insufficientData: Boolean = false,
    modifier: Modifier = Modifier
) {
    val (bg, fg, label) = when {
        insufficientData -> Triple(CautionAmberDim, CautionAmber, "INSUFFICIENT")
        bias == TradeBias.LONG_BIAS -> Triple(BullishEmeraldDim, BullishEmerald, bias.label)
        bias == TradeBias.SHORT_BIAS -> Triple(BearishCrimsonDim, BearishCrimson, bias.label)
        else -> Triple(NeutralSlateDim, NeutralSlate, bias.label)
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .border(1.dp, fg.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun TrendChip(direction: TrendDirection?, labelPrefix: String = "") {
    val (bg, fg, text) = when (direction) {
        TrendDirection.BULLISH -> Triple(BullishEmeraldDim, BullishText, "${labelPrefix}Bull")
        TrendDirection.BEARISH -> Triple(BearishCrimsonDim, BearishText, "${labelPrefix}Bear")
        TrendDirection.NEUTRAL -> Triple(NeutralSlateDim, NeutralSlate, "${labelPrefix}Neut")
        null -> Triple(CautionAmberDim, CautionAmber, "${labelPrefix}Miss")
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(bg)
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = fg,
            maxLines = 1
        )
    }
}

@Composable
fun HealthStateChip(state: TimeframeHealthState) {
    val (bg, fg) = when (state) {
        TimeframeHealthState.LOADED -> BullishEmeraldDim to BullishText
        TimeframeHealthState.PARTIAL -> CautionAmberDim to CautionAmber
        TimeframeHealthState.MISSING -> NeutralSlateDim to NeutralSlate
        TimeframeHealthState.INVALID -> BearishCrimsonDim to BearishText
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(bg)
            .padding(horizontal = 7.dp, vertical = 3.dp)
    ) {
        Text(
            text = state.label,
            style = MaterialTheme.typography.labelSmall,
            color = fg,
            maxLines = 1
        )
    }
}

@Composable
fun ProbabilityBreakdownBar(
    probUp: Double,
    probSideways: Double,
    probDown: Double,
    modifier: Modifier = Modifier
) {
    val upF = (probUp / 100.0).toFloat().coerceIn(0.01f, 0.98f)
    val sideF = (probSideways / 100.0).toFloat().coerceIn(0.01f, 0.98f)
    val downF = (probDown / 100.0).toFloat().coerceIn(0.01f, 0.98f)
    val sum = upF + sideF + downF

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(10.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(TerminalCard)
        ) {
            Box(
                modifier = Modifier
                    .weight(upF / sum)
                    .fillMaxHeight()
                    .background(BullishEmerald)
            )
            Box(
                modifier = Modifier
                    .weight(sideF / sum)
                    .fillMaxHeight()
                    .background(NeutralSlate.copy(alpha = 0.6f))
            )
            Box(
                modifier = Modifier
                    .weight(downF / sum)
                    .fillMaxHeight()
                    .background(BearishCrimson)
            )
        }
        Spacer(modifier = Modifier.height(5.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "UP ${"%.1f".format(probUp)}%",
                style = MonoNumberStyle.copy(fontSize = 11.sp),
                color = BullishText
            )
            Text(
                text = "SIDE ${"%.1f".format(probSideways)}%",
                style = MonoNumberStyle.copy(fontSize = 11.sp),
                color = TextSecondary
            )
            Text(
                text = "DOWN ${"%.1f".format(probDown)}%",
                style = MonoNumberStyle.copy(fontSize = 11.sp),
                color = BearishText
            )
        }
    }
}

@Composable
fun CandlestickChartCanvas(
    snapshot: TimeframeIndicatorSnapshot,
    showEma20: Boolean,
    showEma50: Boolean,
    showEma200: Boolean,
    showSupertrend: Boolean,
    showBollinger: Boolean,
    showZones: Boolean,
    riskScenario: RiskScenario? = null,
    showTradeLevels: Boolean = true,
    wickSetup: WickClusterAnalysis? = null,
    showWickOverlay: Boolean = true,
    crtSetup: CrtSweepAnalysis? = null,
    showCrtOverlay: Boolean = true,
    isStock: Boolean = false,
    modifier: Modifier = Modifier
) {
    val candles = snapshot.closedCandles
    if (candles.isEmpty()) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .height(240.dp)
                .background(TerminalCard, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center
        ) {
            Text("No closed candles available", color = TextMuted)
        }
        return
    }

    var visibleCount by remember(candles.size) { mutableIntStateOf(min(70, candles.size)) }
    var rightOffsetBars by remember(candles.size) { mutableFloatStateOf(0f) }
    var inspectedGlobalIdx by remember(candles.size) { mutableStateOf<Int?>(null) }

    val clampedCount = visibleCount.coerceIn(min(18, candles.size), min(160, candles.size))
    val maxOffset = (candles.size - clampedCount).coerceAtLeast(0).toFloat()
    val safeOffset = rightOffsetBars.coerceIn(0f, maxOffset).roundToInt()
    val endIdx = (candles.size - safeOffset).coerceIn(clampedCount, candles.size)
    val startIdx = (endIdx - clampedCount).coerceAtLeast(0)

    val slice = candles.subList(startIdx, endIdx)
    var minPrice = slice.minOf { it.low }
    var maxPrice = slice.maxOf { it.high }
    if (showBollinger && snapshot.bollinger.upper.size == candles.size) {
        for (i in startIdx until endIdx) {
            minPrice = min(minPrice, snapshot.bollinger.lower[i])
            maxPrice = max(maxPrice, snapshot.bollinger.upper[i])
        }
    }
    if (showTradeLevels && riskScenario != null) {
        // Gently expand bounds if SL / TP1 are within reasonable proximity of current window
        val windowSpan = (maxPrice - minPrice).coerceAtLeast(maxPrice * 0.01)
        val candidates = listOf(
            riskScenario.invalidationLevel,
            riskScenario.target1Price,
            riskScenario.entryZoneLow,
            riskScenario.entryZoneHigh
        )
        for (lvl in candidates) {
            if (lvl in (minPrice - windowSpan * 0.8)..(maxPrice + windowSpan * 0.8)) {
                minPrice = min(minPrice, lvl)
                maxPrice = max(maxPrice, lvl)
            }
        }
    }
    val activeWickForChart = wickSetup?.takeIf {
        showWickOverlay && (it.demandZones.isNotEmpty() || it.supplyZones.isNotEmpty())
    }
    if (activeWickForChart != null) {
        val windowSpan = (maxPrice - minPrice).coerceAtLeast(maxPrice * 0.01)
        val wickLvls = buildList {
            activeWickForChart.activeZone?.let {
                add(it.zoneLow)
                add(it.zoneHigh)
            }
            activeWickForChart.sweepExtremePrice?.let { add(it) }
            activeWickForChart.target1Price?.let { add(it) }
        }
        for (lvl in wickLvls) {
            if (lvl in (minPrice - windowSpan * 0.8)..(maxPrice + windowSpan * 0.8)) {
                minPrice = min(minPrice, lvl)
                maxPrice = max(maxPrice, lvl)
            }
        }
    }
    val activeCrtForChart = crtSetup?.takeIf {
        showCrtOverlay && it.c1High != null && it.c1Low != null && it.c1Equilibrium != null
    }
    if (activeCrtForChart != null) {
        val windowSpan = (maxPrice - minPrice).coerceAtLeast(maxPrice * 0.01)
        val crtLvls = listOfNotNull(
            activeCrtForChart.c1Low,
            activeCrtForChart.c1High,
            activeCrtForChart.c2SweepExtreme,
            activeCrtForChart.target2OppositeExtreme
        )
        for (lvl in crtLvls) {
            if (lvl in (minPrice - windowSpan * 0.9)..(maxPrice + windowSpan * 0.9)) {
                minPrice = min(minPrice, lvl)
                maxPrice = max(maxPrice, lvl)
            }
        }
    }
    val textMeasurer = rememberTextMeasurer()
    val pad = (maxPrice - minPrice).coerceAtLeast(maxPrice * 0.002) * 0.10
    val chartLow = minPrice - pad
    val chartHigh = maxPrice + pad
    val priceSpan = (chartHigh - chartLow).coerceAtLeast(1e-9)

    val inspectedCandle = inspectedGlobalIdx?.let { idx ->
        candles.getOrNull(idx)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(TerminalCard)
            .border(1.dp, TerminalBorder, RoundedCornerShape(12.dp))
            .padding(10.dp)
    ) {
        if (inspectedCandle != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${formatUtcTimestamp(inspectedCandle.timestampMs)} • O ${formatCryptoPrice(inspectedCandle.open)} H ${formatCryptoPrice(inspectedCandle.high)} L ${formatCryptoPrice(inspectedCandle.low)} C ${formatCryptoPrice(inspectedCandle.close)}",
                    style = MonoNumberStyle.copy(fontSize = 10.sp),
                    color = ElectricCyan,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Reset",
                    style = MaterialTheme.typography.labelSmall,
                    color = CautionAmber,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .clickable { inspectedGlobalIdx = null }
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "High: ${formatCryptoPrice(maxPrice)}  |  Low: ${formatCryptoPrice(minPrice)}",
                    style = MonoNumberStyle.copy(fontSize = 11.sp),
                    color = TextSecondary
                )
                Text(
                    text = "Tap bar / Pinch / Drag",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextMuted
                )
            }
            if (showTradeLevels && riskScenario != null) {
                Spacer(modifier = Modifier.height(3.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "E ${formatCryptoPrice((riskScenario.entryZoneLow + riskScenario.entryZoneHigh) / 2.0, isStock)}",
                        style = MonoNumberStyle.copy(fontSize = 10.sp),
                        color = ElectricCyan
                    )
                    Text(
                        text = "SL ${formatCryptoPrice(riskScenario.invalidationLevel, isStock)}",
                        style = MonoNumberStyle.copy(fontSize = 10.sp),
                        color = BearishText
                    )
                    Text(
                        text = "TP1 ${formatCryptoPrice(riskScenario.target1Price, isStock)}",
                        style = MonoNumberStyle.copy(fontSize = 10.sp),
                        color = BullishText
                    )
                    Text(
                        text = "R:R ${"%.2f".format(riskScenario.riskRewardRatio)}",
                        style = MonoNumberStyle.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                        color = ElectricCyan,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(ElectricCyan.copy(alpha = 0.16f))
                            .padding(horizontal = 5.dp, vertical = 1.dp)
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(245.dp)
                .pointerInput(candles.size, startIdx, endIdx) {
                    detectTapGestures { tapOffset ->
                        val count = (endIdx - startIdx).coerceAtLeast(1)
                        val stepX = size.width / count.toFloat()
                        val localIdx = (tapOffset.x / stepX).toInt().coerceIn(0, count - 1)
                        val tappedGlobal = startIdx + localIdx
                        inspectedGlobalIdx = if (inspectedGlobalIdx == tappedGlobal) null else tappedGlobal
                    }
                }
                .pointerInput(candles.size) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        if (zoom != 1f) {
                            val newCount = (visibleCount / zoom).roundToInt()
                                .coerceIn(min(18, candles.size), min(160, candles.size))
                            visibleCount = newCount
                        }
                        if (pan.x != 0f) {
                            val barWidthPx = (size.width / visibleCount.coerceAtLeast(1).toFloat()).coerceAtLeast(4f)
                            val deltaBars = pan.x / barWidthPx
                            rightOffsetBars = (rightOffsetBars + deltaBars).coerceIn(
                                0f,
                                (candles.size - visibleCount).coerceAtLeast(0).toFloat()
                            )
                        }
                    }
                }
        ) {
            val hasRrBox = showTradeLevels && riskScenario != null && safeOffset == 0
            val hasFutureProjection = (hasRrBox || (activeWickForChart?.target1Price != null && activeWickForChart.status != WickSetupStatus.NO_SETUP)) &&
                safeOffset == 0
            val w = if (hasFutureProjection) size.width * 0.78f else size.width
            val fullW = size.width
            val h = size.height
            val priceAreaH = h * 0.80f
            val volTop = h * 0.84f
            val volH = h - volTop

            fun yForPrice(p: Double): Float {
                val norm = ((p - chartLow) / priceSpan).toFloat().coerceIn(0f, 1f)
                return priceAreaH - norm * priceAreaH
            }

            // Grid lines
            for (g in 0..4) {
                val y = (priceAreaH / 4f) * g
                drawLine(
                    color = TerminalGridLine,
                    start = Offset(0f, y),
                    end = Offset(fullW, y),
                    strokeWidth = 1f
                )
            }

            // S/R Zones
            if (showZones) {
                snapshot.structure.supportZones.forEach { z ->
                    val yTop = yForPrice(z.upperPrice)
                    val yBot = yForPrice(z.lowerPrice)
                    drawRect(
                        color = BullishEmerald.copy(alpha = 0.10f),
                        topLeft = Offset(0f, yTop),
                        size = Size(w, max(3f, yBot - yTop))
                    )
                }
                snapshot.structure.resistanceZones.forEach { z ->
                    val yTop = yForPrice(z.upperPrice)
                    val yBot = yForPrice(z.lowerPrice)
                    drawRect(
                        color = BearishCrimson.copy(alpha = 0.10f),
                        topLeft = Offset(0f, yTop),
                        size = Size(w, max(3f, yBot - yTop))
                    )
                }
            }

            val barCount = slice.size
            val stepX = w / barCount.toFloat()
            val bodyW = (stepX * 0.62f).coerceIn(2f, 18f)
            val maxVol = slice.maxOfOrNull { it.volume }?.coerceAtLeast(1e-9) ?: 1.0

            // Wick Cluster Zones (Demand lower-wick clusters & Supply upper-wick clusters)
            if (activeWickForChart != null) {
                val barCountTmp = slice.size
                val stepXTmp = w / barCountTmp.toFloat()
                val allZones = activeWickForChart.demandZones + activeWickForChart.supplyZones
                val activeZone = activeWickForChart.activeZone
                val midDash = PathEffect.dashPathEffect(floatArrayOf(5f, 5f))

                for (zone in allZones) {
                    if (zone.zoneHigh < chartLow || zone.zoneLow > chartHigh) continue
                    val isDemand = zone.type == WickZoneType.DEMAND
                    val isFocused = activeZone != null &&
                        abs(zone.zoneLow - activeZone.zoneLow) < 1e-9 &&
                        abs(zone.zoneHigh - activeZone.zoneHigh) < 1e-9
                    val zColor = if (isDemand) BullishEmerald else BearishCrimson
                    val fillAlpha = if (isFocused) 0.22f else 0.11f
                    val borderAlpha = if (isFocused) 0.78f else 0.42f

                    val firstIdx = slice.indexOfFirst { it.timestampMs >= zone.firstTouchTimestampMs }
                    val startX = if (firstIdx >= 0) firstIdx * stepXTmp else 0f

                    val yTop = yForPrice(zone.zoneHigh)
                    val yBot = yForPrice(zone.zoneLow)
                    drawRect(
                        color = zColor.copy(alpha = fillAlpha),
                        topLeft = Offset(startX, min(yTop, yBot)),
                        size = Size((fullW - startX).coerceAtLeast(14f), max(4f, abs(yBot - yTop)))
                    )
                    drawLine(
                        color = zColor.copy(alpha = borderAlpha),
                        start = Offset(startX, yTop),
                        end = Offset(fullW, yTop),
                        strokeWidth = if (isFocused) 1.5f else 1.0f
                    )
                    drawLine(
                        color = zColor.copy(alpha = borderAlpha),
                        start = Offset(startX, yBot),
                        end = Offset(fullW, yBot),
                        strokeWidth = if (isFocused) 1.5f else 1.0f
                    )
                    if (isFocused) {
                        val yMid = yForPrice(zone.midpoint)
                        drawLine(
                            color = ElectricCyan.copy(alpha = 0.80f),
                            start = Offset(startX, yMid),
                            end = Offset(fullW, yMid),
                            strokeWidth = 1.4f,
                            pathEffect = midDash
                        )
                    }
                }
            }

            // Candlesticks + Volume bars
            for (i in 0 until barCount) {
                val c = slice[i]
                val cx = i * stepX + stepX / 2f
                val isBull = c.close >= c.open
                val color = if (isBull) BullishEmerald else BearishCrimson

                val yHigh = yForPrice(c.high)
                val yLow = yForPrice(c.low)
                val yOpen = yForPrice(c.open)
                val yClose = yForPrice(c.close)

                drawLine(
                    color = color,
                    start = Offset(cx, yHigh),
                    end = Offset(cx, yLow),
                    strokeWidth = 1.5f
                )
                val bodyTop = min(yOpen, yClose)
                val bodyHeight = max(2f, abs(yClose - yOpen))
                drawRect(
                    color = color,
                    topLeft = Offset(cx - bodyW / 2f, bodyTop),
                    size = Size(bodyW, bodyHeight)
                )

                // Volume bar
                val vH = ((c.volume / maxVol) * volH).toFloat().coerceAtLeast(1f)
                drawRect(
                    color = color.copy(alpha = 0.38f),
                    topLeft = Offset(cx - bodyW / 2f, h - vH),
                    size = Size(bodyW, vH)
                )
            }

            fun drawLineOverlay(series: List<Double>, color: Color, strokeWidth: Float = 2f, dashed: Boolean = false) {
                if (series.size != candles.size) return
                val path = Path()
                for (i in 0 until barCount) {
                    val x = i * stepX + stepX / 2f
                    val y = yForPrice(series[startIdx + i])
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(
                    path = path,
                    color = color,
                    style = Stroke(
                        width = strokeWidth,
                        cap = StrokeCap.Round,
                        pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(8f, 6f)) else null
                    )
                )
            }

            if (showBollinger) {
                drawLineOverlay(snapshot.bollinger.upper, VioletAccent.copy(alpha = 0.65f), 1.6f, dashed = true)
                drawLineOverlay(snapshot.bollinger.lower, VioletAccent.copy(alpha = 0.65f), 1.6f, dashed = true)
            }
            if (showEma20) drawLineOverlay(snapshot.ema20, ElectricCyan, 2.2f)
            if (showEma50) drawLineOverlay(snapshot.ema50, CautionAmber, 2.2f)
            if (showEma200) drawLineOverlay(snapshot.ema200, VioletAccent, 2.2f)

            if (showSupertrend && snapshot.supertrend.values.size == candles.size) {
                for (i in 1 until barCount) {
                    val idxPrev = startIdx + i - 1
                    val idxCur = startIdx + i
                    val dir = snapshot.supertrend.directions[idxCur]
                    val col = if (dir > 0) BullishEmerald else BearishCrimson
                    drawLine(
                        color = col.copy(alpha = 0.85f),
                        start = Offset((i - 1) * stepX + stepX / 2f, yForPrice(snapshot.supertrend.values[idxPrev])),
                        end = Offset(i * stepX + stepX / 2f, yForPrice(snapshot.supertrend.values[idxCur])),
                        strokeWidth = 2.4f
                    )
                }
            }

            // Confirmed BOS / CHoCH markers
            snapshot.structure.events
                .filter { it.barIndex in startIdx until endIdx }
                .forEach { ev ->
                    val localIdx = ev.barIndex - startIdx
                    val cx = localIdx * stepX + stepX / 2f
                    val cy = yForPrice(ev.levelPrice)
                    val col = if (ev.type.isBullish) BullishEmerald else BearishCrimson
                    drawCircle(color = col, radius = 4.5f, center = Offset(cx, cy))
                }

            // Entry Zone / Stop-Loss / TP1 & TP2 Trade Levels
            if (showTradeLevels && riskScenario != null) {
                val dash = PathEffect.dashPathEffect(floatArrayOf(10f, 6f))
                val yEntryTop = yForPrice(riskScenario.entryZoneHigh)
                val yEntryBot = yForPrice(riskScenario.entryZoneLow)
                drawRect(
                    color = ElectricCyan.copy(alpha = 0.14f),
                    topLeft = Offset(0f, min(yEntryTop, yEntryBot)),
                    size = Size(w, max(4f, abs(yEntryBot - yEntryTop)))
                )
                val yEntryMid = yForPrice((riskScenario.entryZoneLow + riskScenario.entryZoneHigh) / 2.0)
                drawLine(
                    color = ElectricCyan.copy(alpha = 0.85f),
                    start = Offset(0f, yEntryMid),
                    end = Offset(w, yEntryMid),
                    strokeWidth = 2f
                )
                if (riskScenario.invalidationLevel in chartLow..chartHigh) {
                    val ySl = yForPrice(riskScenario.invalidationLevel)
                    drawLine(
                        color = BearishCrimson,
                        start = Offset(0f, ySl),
                        end = Offset(w, ySl),
                        strokeWidth = 2.2f,
                        pathEffect = dash
                    )
                }
                if (riskScenario.target1Price in chartLow..chartHigh) {
                    val yTp1 = yForPrice(riskScenario.target1Price)
                    drawLine(
                        color = BullishEmerald,
                        start = Offset(0f, yTp1),
                        end = Offset(w, yTp1),
                        strokeWidth = 2.2f,
                        pathEffect = dash
                    )
                }
                if (riskScenario.target2Price in chartLow..chartHigh) {
                    val yTp2 = yForPrice(riskScenario.target2Price)
                    drawLine(
                        color = BullishEmerald.copy(alpha = 0.65f),
                        start = Offset(0f, yTp2),
                        end = Offset(w, yTp2),
                        strokeWidth = 1.6f,
                        pathEffect = dash
                    )
                }
            }

            // Wick Sweep Extreme Marker, BUY/SELL Signal Marker & Hypothetical Projection Path
            if (activeWickForChart != null) {
                fun xForTs(ts: Long): Float? {
                    if (slice.isEmpty()) return null
                    if (ts < slice.first().timestampMs || ts > slice.last().timestampMs + snapshot.timeframe.intervalMs) return null
                    val idx = slice.indexOfLast { it.timestampMs <= ts }.coerceAtLeast(0)
                    return idx * stepX + stepX / 2f
                }

                // Liquidity sweep extreme ring
                activeWickForChart.sweepTimestampMs?.let { swTs ->
                    val sx = xForTs(swTs)
                    val sp = activeWickForChart.sweepExtremePrice
                    if (sx != null && sp != null && sp in chartLow..chartHigh) {
                        drawCircle(
                            color = CautionAmber,
                            radius = 6.5f,
                            center = Offset(sx, yForPrice(sp)),
                            style = Stroke(width = 2.4f)
                        )
                    }
                }

                // Confirmed BUY / SELL reclaim candle marker
                if (activeWickForChart.signal != WickSignalType.NONE) {
                    activeWickForChart.signalTimestampMs?.let { sigTs ->
                        val sigX = xForTs(sigTs)
                        val sigP = activeWickForChart.signalPrice
                        if (sigX != null && sigP != null && sigP in chartLow..chartHigh) {
                            val sigY = yForPrice(sigP)
                            val sigColor = if (activeWickForChart.signal == WickSignalType.BUY) BullishEmerald else BearishCrimson
                            drawCircle(color = sigColor, radius = 6.0f, center = Offset(sigX, sigY))
                            drawCircle(color = ElectricCyan, radius = 9.0f, center = Offset(sigX, sigY), style = Stroke(width = 2.0f))
                        }
                    }
                }

                // Hypothetical future target projection path (clearly dashed in right projection area)
                if (hasFutureProjection && activeWickForChart.target1Price != null) {
                    val lastX = (barCount - 1) * stepX + stepX / 2f
                    val lastY = yForPrice(slice.last().close)
                    val t1Y = yForPrice(activeWickForChart.target1Price)
                    val t2Y = activeWickForChart.target2Price?.let { yForPrice(it) } ?: t1Y
                    val midProjX = w + (fullW - w) * 0.45f
                    val endProjX = fullW - 4f

                    val hypPath = Path().apply {
                        moveTo(lastX, lastY)
                        lineTo(midProjX, t1Y)
                        lineTo(endProjX, t2Y)
                    }
                    val pathColor = if (activeWickForChart.activeZone?.type == WickZoneType.SUPPLY) BearishCrimson else BullishEmerald
                    drawPath(
                        path = hypPath,
                        color = pathColor.copy(alpha = 0.9f),
                        style = Stroke(
                            width = 2.4f,
                            cap = StrokeCap.Round,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f))
                        )
                    )
                    drawCircle(color = pathColor, radius = 4f, center = Offset(midProjX, t1Y))
                }
            }

            // CRT Sweep & Setup Highlighter Overlay: C1 Range Box, 50% Equilibrium & C2 Manipulation Sweep
            if (activeCrtForChart != null) {
                val c1High = activeCrtForChart.c1High!!
                val c1Low = activeCrtForChart.c1Low!!
                val c1Eq = activeCrtForChart.c1Equilibrium!!
                val crtSpanMs = if (activeCrtForChart.anchorTimeframeCode == "4H") 4L * 3_600_000L else 3_600_000L
                val c1StartIdx = activeCrtForChart.c1TimestampMs?.let { ts ->
                    val found = slice.indexOfFirst { it.timestampMs >= ts }
                    if (found >= 0) found else 0
                } ?: max(0, barCount - 8)
                val c1StartX = (c1StartIdx * stepX).coerceIn(0f, w - 12f)
                val yC1High = yForPrice(c1High)
                val yC1Low = yForPrice(c1Low)
                val yC1Eq = yForPrice(c1Eq)
                val isSweepActive = activeCrtForChart.isBullishActiveSweep || activeCrtForChart.isBearishActiveSweep

                // Shaded C1 Reference Range box (Sky Blue)
                drawRect(
                    color = StockEquitySky.copy(alpha = if (isSweepActive) 0.13f else 0.06f),
                    topLeft = Offset(c1StartX, min(yC1High, yC1Low)),
                    size = Size((w - c1StartX).coerceAtLeast(16f), max(3f, abs(yC1Low - yC1High)))
                )
                drawLine(
                    color = StockEquitySky.copy(alpha = if (isSweepActive) 0.85f else 0.45f),
                    start = Offset(c1StartX, yC1High),
                    end = Offset(w, yC1High),
                    strokeWidth = 1.6f
                )
                drawLine(
                    color = StockEquitySky.copy(alpha = if (isSweepActive) 0.85f else 0.45f),
                    start = Offset(c1StartX, yC1Low),
                    end = Offset(w, yC1Low),
                    strokeWidth = 1.6f
                )
                // 50% Equilibrium dashed midline
                drawLine(
                    color = StockEquitySky.copy(alpha = 0.72f),
                    start = Offset(c1StartX, yC1Eq),
                    end = Offset(w, yC1Eq),
                    strokeWidth = 1.4f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 5f))
                )

                val crtLabelStyle = TextStyle(
                    color = StockEquitySky,
                    fontSize = 8.5.sp,
                    fontWeight = FontWeight.Bold
                )
                val eqLayout = textMeasurer.measure("50% EQ", style = crtLabelStyle)
                drawText(
                    textLayoutResult = eqLayout,
                    topLeft = Offset((c1StartX + 4f).coerceAtMost((w - eqLayout.size.width).coerceAtLeast(0f)), (yC1Eq - eqLayout.size.height - 1f).coerceAtLeast(0f))
                )
                val hiLayout = textMeasurer.measure("C1 HI", style = crtLabelStyle)
                drawText(
                    textLayoutResult = hiLayout,
                    topLeft = Offset((c1StartX + 4f).coerceAtMost((w - hiLayout.size.width).coerceAtLeast(0f)), (yC1High - hiLayout.size.height - 1f).coerceAtLeast(0f))
                )
                val loLayout = textMeasurer.measure("C1 LO", style = crtLabelStyle)
                drawText(
                    textLayoutResult = loLayout,
                    topLeft = Offset((c1StartX + 4f).coerceAtMost((w - loLayout.size.width).coerceAtLeast(0f)), (yC1Low + 1f).coerceAtMost((priceAreaH - loLayout.size.height).coerceAtLeast(0f)))
                )

                // C2 Manipulation / Sweep Highlight Zone (Amber)
                val c2Ts = activeCrtForChart.c2TimestampMs
                val c2Ext = activeCrtForChart.c2SweepExtreme
                if (c2Ts != null && c2Ext != null && isSweepActive) {
                    val isBullCrt = activeCrtForChart.direction == CrtDirection.BULLISH
                    val c2WindowBars = slice.withIndex().filter { (_, bar) ->
                        bar.timestampMs >= c2Ts && bar.timestampMs < c2Ts + crtSpanMs
                    }
                    val sweepBarIdx = if (c2WindowBars.isNotEmpty()) {
                        if (isBullCrt) c2WindowBars.minByOrNull { it.value.low }?.index
                        else c2WindowBars.maxByOrNull { it.value.high }?.index
                    } else {
                        slice.indexOfLast { it.timestampMs <= c2Ts }.takeIf { it >= 0 }
                    }
                    if (sweepBarIdx != null) {
                        val c2StartLocal = c2WindowBars.firstOrNull()?.index ?: sweepBarIdx
                        val c2EndLocal = (c2WindowBars.lastOrNull()?.index ?: sweepBarIdx) + 1
                        val mLeft = (c2StartLocal * stepX).coerceIn(0f, w - 6f)
                        val mRight = (c2EndLocal * stepX).coerceIn(mLeft + max(stepX, 10f), w)
                        val yBound = if (isBullCrt) yC1Low else yC1High
                        val yExt = yForPrice(c2Ext)

                        // Translucent Amber Manipulation box spanning past the swept C1 boundary
                        drawRect(
                            color = CautionAmber.copy(alpha = 0.28f),
                            topLeft = Offset(mLeft, min(yBound, yExt)),
                            size = Size((mRight - mLeft).coerceAtLeast(10f), max(5f, abs(yExt - yBound)))
                        )
                        drawRect(
                            color = CautionAmber.copy(alpha = 0.85f),
                            topLeft = Offset(mLeft, min(yBound, yExt)),
                            size = Size((mRight - mLeft).coerceAtLeast(10f), max(5f, abs(yExt - yBound))),
                            style = Stroke(width = 1.4f)
                        )
                        val swCx = (sweepBarIdx * stepX + stepX / 2f).coerceIn(6f, w - 6f)
                        drawCircle(
                            color = CautionAmber,
                            radius = 5.5f,
                            center = Offset(swCx, yExt),
                            style = Stroke(width = 2.4f)
                        )
                        val swStyle = TextStyle(color = CautionAmber, fontSize = 8.5.sp, fontWeight = FontWeight.Bold)
                        val swLayout = textMeasurer.measure("SWEEP", style = swStyle)
                        val swTextY = if (isBullCrt) {
                            (yExt + 6f).coerceAtMost((priceAreaH - swLayout.size.height).coerceAtLeast(0f))
                        } else {
                            (yExt - swLayout.size.height - 6f).coerceAtLeast(0f)
                        }
                        drawText(
                            textLayoutResult = swLayout,
                            topLeft = Offset((swCx - swLayout.size.width / 2f).coerceIn(2f, (w - swLayout.size.width).coerceAtLeast(2f)), swTextY)
                        )
                    }
                }
            }

            // TradingView-style Right-Edge Risk/Reward Position Box (Red Risk Box SL->Entry, Green Reward Box Entry->TP1->TP2)
            if (hasRrBox && riskScenario != null) {
                val entryPrice = (riskScenario.entryZoneLow + riskScenario.entryZoneHigh) * 0.5
                val yEntry = yForPrice(entryPrice)
                val ySl = yForPrice(riskScenario.invalidationLevel)
                val yTp1 = yForPrice(riskScenario.target1Price)
                val yTp2 = yForPrice(riskScenario.target2Price)
                val boxLeft = w + 3f
                val boxWidth = (fullW - boxLeft - 2f).coerceAtLeast(24f)

                // Risk zone (Red)
                drawRect(
                    color = BearishCrimson.copy(alpha = 0.24f),
                    topLeft = Offset(boxLeft, min(yEntry, ySl)),
                    size = Size(boxWidth, max(4f, abs(ySl - yEntry)))
                )
                drawRect(
                    color = BearishCrimson.copy(alpha = 0.72f),
                    topLeft = Offset(boxLeft, min(yEntry, ySl)),
                    size = Size(boxWidth, max(4f, abs(ySl - yEntry))),
                    style = Stroke(width = 1.2f)
                )

                // Reward zone TP1 (Emerald)
                drawRect(
                    color = BullishEmerald.copy(alpha = 0.26f),
                    topLeft = Offset(boxLeft, min(yEntry, yTp1)),
                    size = Size(boxWidth, max(4f, abs(yTp1 - yEntry)))
                )
                drawRect(
                    color = BullishEmerald.copy(alpha = 0.78f),
                    topLeft = Offset(boxLeft, min(yEntry, yTp1)),
                    size = Size(boxWidth, max(4f, abs(yTp1 - yEntry))),
                    style = Stroke(width = 1.2f)
                )

                // Extended Reward zone TP2 (lighter Emerald)
                if (abs(yTp2 - yTp1) > 4f) {
                    drawRect(
                        color = BullishEmerald.copy(alpha = 0.12f),
                        topLeft = Offset(boxLeft, min(yTp1, yTp2)),
                        size = Size(boxWidth, max(3f, abs(yTp2 - yTp1)))
                    )
                }

                // Crisp inline labels inside the right-margin R:R box
                fun drawTag(text: String, yCenter: Float, color: Color) {
                    val lay = textMeasurer.measure(
                        text,
                        style = TextStyle(color = color, fontSize = 8.sp, fontWeight = FontWeight.Bold)
                    )
                    val ty = (yCenter - lay.size.height / 2f).coerceIn(0f, (priceAreaH - lay.size.height).coerceAtLeast(0f))
                    drawRect(
                        color = TerminalCard.copy(alpha = 0.82f),
                        topLeft = Offset(boxLeft + 2f, ty - 1f),
                        size = Size(lay.size.width + 4f, lay.size.height + 2f)
                    )
                    drawText(lay, topLeft = Offset(boxLeft + 4f, ty))
                }
                drawTag("TP2", yTp2, BullishText.copy(alpha = 0.85f))
                drawTag("TP1", yTp1, BullishText)
                drawTag("R:R ${"%.1f".format(riskScenario.riskRewardRatio)}", yEntry, ElectricCyan)
                drawTag("SL", ySl, BearishText)
            }

            // Interactive Crosshair for tapped candle
            val selIdx = inspectedGlobalIdx
            if (selIdx != null && selIdx in startIdx until endIdx) {
                val localIdx = selIdx - startIdx
                val cx = localIdx * stepX + stepX / 2f
                val cy = yForPrice(slice[localIdx].close)
                val crossDash = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))
                drawLine(
                    color = ElectricCyan.copy(alpha = 0.75f),
                    start = Offset(cx, 0f),
                    end = Offset(cx, h),
                    strokeWidth = 1.5f,
                    pathEffect = crossDash
                )
                drawLine(
                    color = ElectricCyan.copy(alpha = 0.75f),
                    start = Offset(0f, cy),
                    end = Offset(w, cy),
                    strokeWidth = 1.5f,
                    pathEffect = crossDash
                )
                drawCircle(color = ElectricCyan, radius = 5.5f, center = Offset(cx, cy))
            }
        }

        // Compact visual legend strip explaining CRT & R:R markings
        if (showCrtOverlay || (showTradeLevels && riskScenario != null)) {
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (showCrtOverlay) {
                    val crtActive = activeCrtForChart != null &&
                        (activeCrtForChart.isBullishActiveSweep || activeCrtForChart.isBearishActiveSweep)
                    Text(
                        text = if (crtActive) "■ C1 Range/Eq" else "■ C1 Range (no sweep yet)",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp),
                        color = StockEquitySky
                    )
                    if (crtActive) {
                        Text(
                            text = "● C2 Sweep",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp),
                            color = CautionAmber
                        )
                    }
                }
                if (showTradeLevels && riskScenario != null) {
                    Text(
                        text = "■ R:R Box (SL/TP)",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp),
                        color = BullishText
                    )
                }
            }
        }
    }
}

@Composable
fun OutcomeDistributionChart(
    horizons: List<HorizonForecast>,
    modifier: Modifier = Modifier
) {
    if (horizons.isEmpty()) return
    val minRet = horizons.minOf { it.p10ReturnPct }.coerceAtMost(-1.0)
    val maxRet = horizons.maxOf { it.p90ReturnPct }.coerceAtLeast(1.0)
    val span = (maxRet - minRet).coerceAtLeast(1.0)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(TerminalCard)
            .border(1.dp, TerminalBorder, RoundedCornerShape(12.dp))
            .padding(12.dp)
    ) {
        Text(
            text = "Historical Outcome Distribution (P10 / P25–P75 / Median / P90)",
            style = MaterialTheme.typography.titleSmall,
            color = TextPrimary
        )
        Spacer(modifier = Modifier.height(10.dp))
        horizons.forEach { h ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${h.horizonHours}H",
                    style = MonoNumberStyle.copy(fontSize = 12.sp, fontWeight = FontWeight.Bold),
                    color = ElectricCyan,
                    modifier = Modifier.width(34.dp)
                )
                Canvas(
                    modifier = Modifier
                        .weight(1f)
                        .height(18.dp)
                ) {
                    val w = size.width
                    val midY = size.height / 2f
                    fun xFor(v: Double): Float = (((v - minRet) / span).toFloat().coerceIn(0f, 1f)) * w

                    val xZero = xFor(0.0)
                    drawLine(
                        color = TerminalBorder,
                        start = Offset(xZero, 0f),
                        end = Offset(xZero, size.height),
                        strokeWidth = 2f
                    )
                    // P10..P90 whisker
                    drawLine(
                        color = TextMuted,
                        start = Offset(xFor(h.p10ReturnPct), midY),
                        end = Offset(xFor(h.p90ReturnPct), midY),
                        strokeWidth = 2.5f
                    )
                    // P25..P75 box
                    val x25 = xFor(h.p25ReturnPct)
                    val x75 = xFor(h.p75ReturnPct)
                    val boxColor = if (h.expectedReturnPct >= 0) BullishEmerald.copy(alpha = 0.45f) else BearishCrimson.copy(alpha = 0.45f)
                    drawRect(
                        color = boxColor,
                        topLeft = Offset(x25, 3f),
                        size = Size(max(4f, x75 - x25), size.height - 6f)
                    )
                    // Median dot
                    drawCircle(
                        color = TextPrimary,
                        radius = 4f,
                        center = Offset(xFor(h.medianReturnPct), midY)
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = formatSignedPct(h.expectedReturnPct),
                    style = MonoNumberStyle.copy(fontSize = 11.sp),
                    color = if (h.expectedReturnPct >= 0) BullishText else BearishText,
                    modifier = Modifier.width(62.dp)
                )
            }
        }
    }
}

@Composable
fun EquityCurveCanvas(
    equityCurve: List<Double>,
    modifier: Modifier = Modifier
) {
    if (equityCurve.size < 2) return
    val minEq = equityCurve.minOrNull() ?: 90.0
    val maxEq = equityCurve.maxOrNull() ?: 110.0
    val span = (maxEq - minEq).coerceAtLeast(1.0)
    val isProfit = equityCurve.last() >= equityCurve.first()
    val lineColor = if (isProfit) BullishEmerald else BearishCrimson

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(170.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(TerminalCard)
            .border(1.dp, TerminalBorder, RoundedCornerShape(12.dp))
            .padding(12.dp)
    ) {
        val w = size.width
        val h = size.height
        val baseY = h - (((100.0 - minEq) / span).toFloat().coerceIn(0f, 1f)) * h

        drawLine(
            color = TerminalBorder,
            start = Offset(0f, baseY),
            end = Offset(w, baseY),
            strokeWidth = 1.5f,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))
        )

        val path = Path()
        equityCurve.forEachIndexed { i, eq ->
            val x = (i.toFloat() / (equityCurve.size - 1).coerceAtLeast(1)) * w
            val y = h - (((eq - minEq) / span).toFloat().coerceIn(0f, 1f)) * h
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(
            path = path,
            color = lineColor,
            style = Stroke(width = 3.5f, cap = StrokeCap.Round)
        )
    }
}

@Composable
fun DualEquityCurveCanvas(
    cryptoCurve: List<Double>,
    stockCurve: List<Double>,
    hasCryptoTrades: Boolean,
    hasStockTrades: Boolean,
    modifier: Modifier = Modifier
) {
    val activeValues = buildList {
        add(100.0)
        if (hasCryptoTrades) addAll(cryptoCurve)
        if (hasStockTrades) addAll(stockCurve)
    }
    if (activeValues.size < 2) return
    val minEq = activeValues.minOrNull() ?: 95.0
    val maxEq = activeValues.maxOrNull() ?: 105.0
    val span = (maxEq - minEq).coerceAtLeast(1.0)
    val maxPoints = max(cryptoCurve.size, stockCurve.size)
    if (maxPoints < 2) return

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(175.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(TerminalCard)
            .border(1.dp, TerminalBorder, RoundedCornerShape(12.dp))
            .padding(12.dp)
    ) {
        val w = size.width
        val h = size.height
        val baseY = h - (((100.0 - minEq) / span).toFloat().coerceIn(0f, 1f)) * h

        drawLine(
            color = TerminalBorder,
            start = Offset(0f, baseY),
            end = Offset(w, baseY),
            strokeWidth = 1.5f,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))
        )

        fun drawSeries(series: List<Double>, color: Color) {
            if (series.size < 2) return
            val path = Path()
            series.forEachIndexed { i, eq ->
                val x = (i.toFloat() / (series.size - 1).coerceAtLeast(1)) * w
                val y = h - (((eq - minEq) / span).toFloat().coerceIn(0f, 1f)) * h
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(
                path = path,
                color = color,
                style = Stroke(width = 4f, cap = StrokeCap.Round)
            )
            // End-point marker
            val lastY = h - (((series.last() - minEq) / span).toFloat().coerceIn(0f, 1f)) * h
            drawCircle(color = color, radius = 5.5f, center = Offset(w, lastY))
        }

        if (hasCryptoTrades) {
            drawSeries(cryptoCurve, ElectricCyan)
        }
        if (hasStockTrades) {
            drawSeries(stockCurve, StockEquitySky)
        }
    }
}

fun systemAccentColor(system: TradingSystem): Color = when (system) {
    TradingSystem.S1_INST -> ElectricCyan
    TradingSystem.S2_VWAP -> StockEquitySky
    TradingSystem.S3_TREND -> BullishEmerald
    TradingSystem.S4_SCORE -> SystemScoreOrchid
}

@Composable
fun MultiSystemEquityCurveCanvas(
    curvesBySystem: List<Pair<TradingSystem, List<Double>>>,
    modifier: Modifier = Modifier
) {
    val activeSeries = curvesBySystem.filter { it.second.size >= 2 }
    if (activeSeries.isEmpty()) return
    val allValues = buildList {
        add(100.0)
        activeSeries.forEach { addAll(it.second) }
    }
    val minEq = allValues.minOrNull() ?: 95.0
    val maxEq = allValues.maxOrNull() ?: 105.0
    val span = (maxEq - minEq).coerceAtLeast(1.0)

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(185.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(TerminalCard)
            .border(1.dp, TerminalBorder, RoundedCornerShape(12.dp))
            .padding(12.dp)
    ) {
        val w = size.width
        val h = size.height
        val baseY = h - (((100.0 - minEq) / span).toFloat().coerceIn(0f, 1f)) * h

        drawLine(
            color = TerminalBorder,
            start = Offset(0f, baseY),
            end = Offset(w, baseY),
            strokeWidth = 1.5f,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))
        )

        activeSeries.forEach { (sys, series) ->
            val color = systemAccentColor(sys)
            val path = Path()
            series.forEachIndexed { i, eq ->
                val x = (i.toFloat() / (series.size - 1).coerceAtLeast(1)) * w
                val y = h - (((eq - minEq) / span).toFloat().coerceIn(0f, 1f)) * h
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(
                path = path,
                color = color,
                style = Stroke(width = 3.8f, cap = StrokeCap.Round)
            )
            val lastY = h - (((series.last() - minEq) / span).toFloat().coerceIn(0f, 1f)) * h
            drawCircle(color = color, radius = 5.0f, center = Offset(w, lastY))
        }
    }
}

