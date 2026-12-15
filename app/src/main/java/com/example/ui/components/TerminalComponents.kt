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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.analysis.FvgDirection
import com.example.analysis.FvgDisplacementSetup
import com.example.analysis.FvgSetupStatus
import com.example.analysis.HorizonForecast
import com.example.analysis.RiskScenario
import com.example.analysis.TradeBias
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

fun formatCryptoPrice(price: Double): String = when {
    price <= 0.0 -> "--"
    price >= 1000.0 -> "$${"%,.2f".format(Locale.US, price)}"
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
    fvgSetup: FvgDisplacementSetup? = null,
    showFvgOverlay: Boolean = true,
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
    val activeFvgForChart = fvgSetup?.takeIf {
        showFvgOverlay &&
            it.status != FvgSetupStatus.NO_SETUP &&
            it.fvgLowerBoundary != null &&
            it.fvgUpperBoundary != null
    }
    if (activeFvgForChart != null) {
        val windowSpan = (maxPrice - minPrice).coerceAtLeast(maxPrice * 0.01)
        val fvgLvls = listOfNotNull(
            activeFvgForChart.fvgLowerBoundary,
            activeFvgForChart.fvgUpperBoundary,
            activeFvgForChart.target1Price
        )
        for (lvl in fvgLvls) {
            if (lvl in (minPrice - windowSpan * 0.8)..(maxPrice + windowSpan * 0.8)) {
                minPrice = min(minPrice, lvl)
                maxPrice = max(maxPrice, lvl)
            }
        }
    }
    val pad = (maxPrice - minPrice).coerceAtLeast(maxPrice * 0.002) * 0.08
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
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Entry ${formatCryptoPrice((riskScenario.entryZoneLow + riskScenario.entryZoneHigh) / 2.0)}",
                        style = MonoNumberStyle.copy(fontSize = 10.sp),
                        color = ElectricCyan
                    )
                    Text(
                        text = "SL ${formatCryptoPrice(riskScenario.invalidationLevel)}",
                        style = MonoNumberStyle.copy(fontSize = 10.sp),
                        color = BearishText
                    )
                    Text(
                        text = "TP1 ${formatCryptoPrice(riskScenario.target1Price)}",
                        style = MonoNumberStyle.copy(fontSize = 10.sp),
                        color = BullishText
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
            val hasFutureProjection = activeFvgForChart?.target1Price != null && safeOffset == 0
            val w = if (hasFutureProjection) size.width * 0.88f else size.width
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

            // 4H FVG Shaded Rectangle & 50% Midpoint
            if (activeFvgForChart != null) {
                val fvgLower = activeFvgForChart.fvgLowerBoundary!!
                val fvgUpper = activeFvgForChart.fvgUpperBoundary!!
                val fvgMid = activeFvgForChart.fvgMidpoint50 ?: ((fvgLower + fvgUpper) / 2.0)
                val fvgColor = if (activeFvgForChart.direction == FvgDirection.BULLISH) BullishEmerald else BearishCrimson

                val fvgStartTs = activeFvgForChart.fvgFormationTimestampMs ?: 0L
                val firstVisibleAfterFvg = slice.indexOfFirst { it.timestampMs >= fvgStartTs }
                val startX = if (firstVisibleAfterFvg >= 0) firstVisibleAfterFvg * stepX else 0f

                val yTop = yForPrice(fvgUpper)
                val yBot = yForPrice(fvgLower)
                drawRect(
                    color = fvgColor.copy(alpha = 0.18f),
                    topLeft = Offset(startX, min(yTop, yBot)),
                    size = Size((fullW - startX).coerceAtLeast(12f), max(4f, abs(yBot - yTop)))
                )
                // Border top/bottom of 4H FVG
                drawLine(color = fvgColor.copy(alpha = 0.70f), start = Offset(startX, yTop), end = Offset(fullW, yTop), strokeWidth = 1.4f)
                drawLine(color = fvgColor.copy(alpha = 0.70f), start = Offset(startX, yBot), end = Offset(fullW, yBot), strokeWidth = 1.4f)
                // 50% Midpoint
                val yMid = yForPrice(fvgMid)
                drawLine(
                    color = ElectricCyan.copy(alpha = 0.90f),
                    start = Offset(startX, yMid),
                    end = Offset(fullW, yMid),
                    strokeWidth = 1.6f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 5f))
                )
                // Relevant Swing High / Low ticks
                val swingDash = PathEffect.dashPathEffect(floatArrayOf(3f, 6f))
                activeFvgForChart.relevantSwingHigh?.takeIf { it in chartLow..chartHigh }?.let { sh ->
                    val ySh = yForPrice(sh)
                    drawLine(color = CautionAmber.copy(alpha = 0.55f), start = Offset(0f, ySh), end = Offset(w, ySh), strokeWidth = 1.2f, pathEffect = swingDash)
                }
                activeFvgForChart.relevantSwingLow?.takeIf { it in chartLow..chartHigh }?.let { sl ->
                    val ySl = yForPrice(sl)
                    drawLine(color = CautionAmber.copy(alpha = 0.55f), start = Offset(0f, ySl), end = Offset(w, ySl), strokeWidth = 1.2f, pathEffect = swingDash)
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

            // 4H FVG Displacement Candle, Retracement Path, Rejection Candle & Hypothetical Continuation Path
            if (activeFvgForChart != null) {
                fun xForTs(ts: Long): Float? {
                    if (slice.isEmpty()) return null
                    if (ts < slice.first().timestampMs || ts > slice.last().timestampMs + snapshot.timeframe.intervalMs) return null
                    val idx = slice.indexOfLast { it.timestampMs <= ts }.coerceAtLeast(0)
                    return idx * stepX + stepX / 2f
                }

                // Displacement candle highlight
                activeFvgForChart.displacementTimestampMs?.let { dispTs ->
                    xForTs(dispTs)?.let { dx ->
                        drawRect(
                            color = ElectricCyan.copy(alpha = 0.22f),
                            topLeft = Offset(dx - stepX * 0.45f, 0f),
                            size = Size(stepX * 0.9f, priceAreaH)
                        )
                    }
                }

                // Retracement historical path
                val pts = activeFvgForChart.retracementPathPoints.mapNotNull { (ts, p) ->
                    xForTs(ts)?.let { x -> Offset(x, yForPrice(p)) }
                }
                if (pts.size >= 2) {
                    val retPath = Path().apply {
                        moveTo(pts.first().x, pts.first().y)
                        for (idx in 1 until pts.size) lineTo(pts[idx].x, pts[idx].y)
                    }
                    drawPath(
                        path = retPath,
                        color = CautionAmber.copy(alpha = 0.85f),
                        style = Stroke(width = 2.2f, cap = StrokeCap.Round)
                    )
                }

                // Rejection candle marker
                activeFvgForChart.rejectionTimestampMs?.let { rejTs ->
                    val rx = xForTs(rejTs)
                    val rp = activeFvgForChart.rejectionPrice
                    if (rx != null && rp != null) {
                        val ry = yForPrice(rp)
                        drawCircle(color = ElectricCyan, radius = 6.5f, center = Offset(rx, ry), style = Stroke(width = 2.5f))
                    }
                }

                // Hypothetical future continuation path (clearly dashed in right projection area)
                if (hasFutureProjection && activeFvgForChart.target1Price != null) {
                    val lastX = (barCount - 1) * stepX + stepX / 2f
                    val lastY = yForPrice(slice.last().close)
                    val t1Y = yForPrice(activeFvgForChart.target1Price)
                    val t2Y = activeFvgForChart.target2Price?.let { yForPrice(it) } ?: t1Y
                    val midProjX = w + (fullW - w) * 0.45f
                    val endProjX = fullW - 4f

                    val hypPath = Path().apply {
                        moveTo(lastX, lastY)
                        lineTo(midProjX, t1Y)
                        lineTo(endProjX, t2Y)
                    }
                    val pathColor = if (activeFvgForChart.direction == FvgDirection.BULLISH) BullishEmerald else BearishCrimson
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
