package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.analysis.CoinAnalysisBundle
import com.example.analysis.SignalBacktestTrackRecord
import com.example.analysis.TradeBias
import com.example.backtesting.BacktestConfig
import com.example.backtesting.BacktestPresetStrategy
import com.example.backtesting.BacktestReport
import com.example.config.CryptoPair
import com.example.config.Timeframe
import com.example.config.WorkstationSettings
import com.example.data.local.BacktestRecordEntity
import com.example.ui.components.DecisionBadge
import com.example.ui.components.EquityCurveCanvas
import com.example.ui.components.ProbabilityBreakdownBar
import com.example.ui.components.formatCryptoPrice
import com.example.ui.components.formatSignedPct
import com.example.ui.theme.BearishText
import com.example.ui.theme.BullishText
import com.example.ui.theme.CautionAmber
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanDim
import com.example.ui.theme.MonoNumberStyle
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalPanel
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

@Composable
fun BacktestingLabScreen(
    bundles: List<CoinAnalysisBundle>,
    pairs: List<CryptoPair>,
    settings: WorkstationSettings,
    report: BacktestReport?,
    isRunning: Boolean,
    history: List<BacktestRecordEntity>,
    onRunBacktest: (BacktestConfig) -> Unit
) {
    val defaultSymbol = remember(bundles, pairs) {
        bundles.maxByOrNull { it.decision.setupReadinessPct }?.symbol
            ?: pairs.firstOrNull()?.symbol
            ?: "BTCUSDT"
    }
    var selectedSymbol by remember(defaultSymbol) { mutableStateOf(defaultSymbol) }
    val activeBundle = bundles.firstOrNull { it.symbol == selectedSymbol } ?: bundles.firstOrNull()
    val archiveComp = activeBundle?.archiveComparison

    var showCustomLab by remember { mutableStateOf(false) }
    var selectedTimeframe by remember { mutableStateOf(Timeframe.H4) }
    var selectedStrategy by remember { mutableStateOf(BacktestPresetStrategy.CHOCH_SUPERTREND) }
    var slAtr by remember { mutableDoubleStateOf(1.5) }
    var tpAtr by remember { mutableDoubleStateOf(2.5) }
    var maxHoldBars by remember { mutableIntStateOf(24) }
    var useWalkForward by remember { mutableStateOf(true) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBg),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Live vs 2017–2026 Historical Edge Header + Pair Picker
        item {
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Analytics,
                            contentDescription = null,
                            tint = ElectricCyan,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            "Live vs Full History Edge",
                            style = MaterialTheme.typography.headlineSmall,
                            color = TextPrimary
                        )
                    }
                    activeBundle?.let { DecisionBadge(bias = it.decision.bias) }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    "Automatically compares today's live 4H setup against your entire 2017–2026 historical archive.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    pairs.forEach { p ->
                        val b = bundles.firstOrNull { it.symbol == p.symbol }
                        val readiness = b?.decision?.setupReadinessPct ?: 0
                        FilterChip(
                            selected = selectedSymbol == p.symbol,
                            onClick = { selectedSymbol = p.symbol },
                            label = {
                                Text(
                                    text = if (b != null) "${p.baseAsset} ($readiness%)" else p.baseAsset,
                                    style = MaterialTheme.typography.labelSmall
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ElectricCyanDim,
                                selectedLabelColor = ElectricCyan
                            )
                        )
                    }
                }

                activeBundle?.let { b ->
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(TerminalPanel)
                            .border(1.dp, TerminalBorder, RoundedCornerShape(10.dp))
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${b.symbol} • ${formatCryptoPrice(b.currentPrice)}",
                                style = MaterialTheme.typography.titleSmall,
                                color = TextPrimary
                            )
                            Text(
                                text = b.decision.nextTriggerSummary,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (b.decision.bias != TradeBias.WAIT) BullishText else ElectricCyan
                            )
                        }
                        Text(
                            text = "${b.decision.setupReadinessPct}% Ready",
                            style = MonoNumberStyle.copy(fontSize = 14.sp, fontWeight = FontWeight.Bold),
                            color = if (b.decision.setupReadinessPct >= 75) BullishText else CautionAmber
                        )
                    }
                }
            }
        }

        // 2. Automatic Full-Archive Historical Twin Analysis
        if (archiveComp != null) {
            item {
                val rangeFmt = remember {
                    SimpleDateFormat("MMM yyyy", Locale.US).apply {
                        timeZone = TimeZone.getTimeZone("UTC")
                    }
                }
                val dateRange = "${rangeFmt.format(Date(archiveComp.archiveEarliestMs))} – ${rangeFmt.format(Date(archiveComp.archiveLatestMs))}"

                SectionCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Full-Archive Pattern Match", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                        Text(
                            "${archiveComp.archiveBarsCount} bars ($dateRange)",
                            style = MonoNumberStyle.copy(fontSize = 11.sp),
                            color = ElectricCyan
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        archiveComp.dominantInsight,
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    ProbabilityBreakdownBar(
                        probUp = archiveComp.probUp24hPct,
                        probSideways = archiveComp.probSideways24hPct,
                        probDown = archiveComp.probDown24hPct
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    MetricRow("Matched Historical Twins", "${archiveComp.matchedSampleCount} closest setups")
                    MetricRow("24H Mean / Median Return", "${formatSignedPct(archiveComp.meanReturn24hPct)} / ${formatSignedPct(archiveComp.medianReturn24hPct)}")
                    MetricRow("24H P25 – P75 Range", "${formatSignedPct(archiveComp.p25Return24hPct)} to ${formatSignedPct(archiveComp.p75Return24hPct)}")
                    MetricRow("Typical 24H Upside (MFE P75)", formatSignedPct(archiveComp.typicalUpside24hPct), BullishText)
                    MetricRow("Typical 24H Drawdown (MAE P25)", formatSignedPct(archiveComp.typicalDrawdown24hPct), BearishText)
                    MetricRow(
                        "Next 4H Historical Skew",
                        "UP ${"%.0f".format(archiveComp.probUp4hPct)}% | DOWN ${"%.0f".format(archiveComp.probDown4hPct)}% (${formatSignedPct(archiveComp.meanReturn4hPct)})"
                    )
                }
            }

            // 3. Top Historical Twin Dates
            if (archiveComp.topHistoricalMatches.isNotEmpty()) {
                item {
                    SectionCard {
                        Text("Closest Historical Setups Across 2017–2026", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                        Text(
                            "Realized outcomes after market states most similar to today's live 4H candles.",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextMuted
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        archiveComp.topHistoricalMatches.forEach { m ->
                            Column(modifier = Modifier.padding(vertical = 4.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(m.dateLabel, style = MonoNumberStyle.copy(fontSize = 11.sp), color = TextPrimary)
                                    Text("Sim ${"%.0f".format(m.similarityPct)}%", style = MonoNumberStyle.copy(fontSize = 11.sp), color = ElectricCyan)
                                    Text(
                                        text = "24h ${formatSignedPct(m.return24hPct)}",
                                        style = MonoNumberStyle.copy(fontSize = 11.sp, fontWeight = FontWeight.Bold),
                                        color = if (m.return24hPct >= 0) BullishText else BearishText
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        "4h ${formatSignedPct(m.return4hPct)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = TextMuted
                                    )
                                    Text(
                                        "Peak +${"%.2f".format(m.maxUpside24hPct)}%  |  Max DD ${"%.2f".format(m.maxDrawdown24hPct)}%",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = TextSecondary
                                    )
                                }
                            }
                            HorizontalDivider(color = TerminalBorder.copy(alpha = 0.5f), thickness = 0.5.dp)
                        }
                    }
                }
            }

            // 4. Automatic Long vs Short Rule Track Record
            val leanIsShort = activeBundle.decision.readinessLean == TradeBias.SHORT_BIAS
            val primaryRec = if (leanIsShort) archiveComp.shortTrackRecord ?: archiveComp.longTrackRecord
            else archiveComp.longTrackRecord ?: archiveComp.shortTrackRecord
            val secondaryRec = if (leanIsShort) archiveComp.longTrackRecord else archiveComp.shortTrackRecord

            primaryRec?.let { rec ->
                item {
                    TrackRecordCard(
                        title = "Active Lean Historical Edge (${rec.directionLabel})",
                        record = rec,
                        showCurve = true
                    )
                }
            }
            secondaryRec?.let { rec ->
                item {
                    TrackRecordCard(
                        title = "Counter-Trend Historical Edge (${rec.directionLabel})",
                        record = rec,
                        showCurve = false
                    )
                }
            }
        } else {
            item {
                SectionCard {
                    Text(
                        "Indexing multi-year 4H archive or waiting for live 4H candles for $selectedSymbol...",
                        style = MaterialTheme.typography.bodySmall,
                        color = CautionAmber
                    )
                }
            }
        }

        // 5. Collapsible Custom Strategy Simulator (Now supports Long & Short)
        item {
            OutlinedButton(
                onClick = { showCustomLab = !showCustomLab },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("toggle_custom_backtest_button")
            ) {
                Icon(
                    if (showCustomLab) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    if (showCustomLab) "Hide Custom Strategy Simulator" else "Open Custom Strategy Simulator (Long & Short)",
                    style = MaterialTheme.typography.labelLarge
                )
            }
        }

        item {
            AnimatedVisibility(visible = showCustomLab) {
                SectionCard {
                    Text("Custom Walk-Forward Simulator", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                    Text(
                        "Evaluates signals on closed bar t and fills at bar t+1 open + slippage + fees (zero lookahead bias).",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    Text("Timeframe", style = MaterialTheme.typography.labelSmall, color = TextMuted)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(Timeframe.H4, Timeframe.H1, Timeframe.M15).forEach { tf ->
                            FilterChip(
                                selected = selectedTimeframe == tf,
                                onClick = { selectedTimeframe = tf },
                                label = { Text(tf.code, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }

                    Text("Strategy Rules (Long & Short)", style = MaterialTheme.typography.labelSmall, color = TextMuted)
                    Spacer(modifier = Modifier.height(4.dp))
                    BacktestPresetStrategy.entries.forEach { strat ->
                        FilterChip(
                            selected = selectedStrategy == strat,
                            onClick = { selectedStrategy = strat },
                            label = { Text(strat.label, style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Text(selectedStrategy.description, style = MaterialTheme.typography.bodySmall, color = TextSecondary)

                    Spacer(modifier = Modifier.height(8.dp))
                    Text("Stop Loss: ${"%.1f".format(slAtr)} x ATR", style = MaterialTheme.typography.labelSmall, color = TextPrimary)
                    Slider(
                        value = slAtr.toFloat(),
                        onValueChange = { slAtr = it.toDouble() },
                        valueRange = 0.5f..4.0f
                    )
                    Text("Take Profit: ${"%.1f".format(tpAtr)} x ATR", style = MaterialTheme.typography.labelSmall, color = TextPrimary)
                    Slider(
                        value = tpAtr.toFloat(),
                        onValueChange = { tpAtr = it.toDouble() },
                        valueRange = 1.0f..6.0f
                    )
                    Text("Max Holding Period: $maxHoldBars bars", style = MaterialTheme.typography.labelSmall, color = TextPrimary)
                    Slider(
                        value = maxHoldBars.toFloat(),
                        onValueChange = { maxHoldBars = it.toInt() },
                        valueRange = 4f..96f
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Chronological Walk-Forward Split (70/30 OOS)", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                        Switch(checked = useWalkForward, onCheckedChange = { useWalkForward = it })
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Button(
                        onClick = {
                            onRunBacktest(
                                BacktestConfig(
                                    symbol = selectedSymbol,
                                    timeframe = selectedTimeframe,
                                    strategy = selectedStrategy,
                                    stopLossAtrMult = slAtr,
                                    takeProfitAtrMult = tpAtr,
                                    maxHoldingBars = maxHoldBars,
                                    feePctPerSide = settings.tradingFeePct,
                                    slippagePctPerSide = settings.slippagePct,
                                    useWalkForwardSplit = useWalkForward
                                )
                            )
                        },
                        enabled = !isRunning,
                        colors = ButtonDefaults.buttonColors(containerColor = ElectricCyan, contentColor = ObsidianBg),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("run_backtest_button")
                    ) {
                        if (isRunning) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = ObsidianBg)
                        } else {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Run Custom Simulation on $selectedSymbol", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }

        if (showCustomLab && report != null) {
            if (report.errorMessage != null) {
                item {
                    SectionCard {
                        Text(report.errorMessage, style = MaterialTheme.typography.bodySmall, color = CautionAmber)
                    }
                }
            } else {
                item {
                    SectionCard {
                        Text("Custom Report: ${report.config.symbol} ${report.config.timeframe.code}", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                        Spacer(modifier = Modifier.height(8.dp))
                        EquityCurveCanvas(equityCurve = report.equityCurve)
                        Spacer(modifier = Modifier.height(10.dp))
                        MetricRow("Total Trades", "${report.tradeCount}")
                        MetricRow("Win Rate", "${"%.1f".format(report.winRatePct)}%", if (report.winRatePct >= 50) BullishText else BearishText)
                        MetricRow("Net Strategy Return", formatSignedPct(report.totalReturnPct), if (report.totalReturnPct >= 0) BullishText else BearishText)
                        MetricRow("Buy & Hold Benchmark", formatSignedPct(report.benchmarkBuyHoldPct))
                        MetricRow("Profit Factor", "${"%.2f".format(report.profitFactor)}")
                        MetricRow("Max Drawdown", "-${"%.2f".format(report.maxDrawdownPct)}%", BearishText)
                        MetricRow("Expectancy per Trade", formatSignedPct(report.expectancyPct))
                        if (report.inSampleReturnPct != null && report.outOfSampleReturnPct != null) {
                            HorizontalDivider(color = TerminalBorder, modifier = Modifier.padding(vertical = 6.dp))
                            MetricRow("In-Sample Return (70%)", formatSignedPct(report.inSampleReturnPct))
                            MetricRow("Out-of-Sample Return (30%)", formatSignedPct(report.outOfSampleReturnPct), ElectricCyan)
                        }
                    }
                }
            }
        }

        if (showCustomLab && history.isNotEmpty()) {
            item {
                Text("Recent Custom Runs", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
            }
            items(history.take(3), key = { it.id }) { rec ->
                SectionCard {
                    MetricRow("${rec.symbol} ${rec.timeframeCode} • ${rec.strategyName}", "${rec.tradeCount} trades")
                    MetricRow("Return vs Benchmark", "${formatSignedPct(rec.totalReturnPct)} vs ${formatSignedPct(rec.benchmarkReturnPct)}")
                }
            }
        }
    }
}

@Composable
private fun TrackRecordCard(
    title: String,
    record: SignalBacktestTrackRecord,
    showCurve: Boolean
) {
    SectionCard {
        Text(title, style = MaterialTheme.typography.titleMedium, color = TextPrimary)
        Text(
            "9-year 4H archive simulation (1.5x ATR stop, 2.5x ATR target, 24h max hold, fees+slippage deducted).",
            style = MaterialTheme.typography.labelSmall,
            color = TextMuted
        )
        if (showCurve && record.equityCurve.size >= 2) {
            Spacer(modifier = Modifier.height(8.dp))
            EquityCurveCanvas(equityCurve = record.equityCurve)
        }
        Spacer(modifier = Modifier.height(8.dp))
        MetricRow("Historical Signals", "${record.totalSignals} non-overlapping setups")
        MetricRow("Win Rate", "${"%.1f".format(record.winRatePct)}%", if (record.winRatePct >= 50.0) BullishText else BearishText)
        MetricRow("Profit Factor", "${"%.2f".format(record.profitFactor)}", if (record.profitFactor >= 1.1) BullishText else CautionAmber)
        MetricRow("Expectancy / Setup", formatSignedPct(record.expectancyPct), if (record.expectancyPct >= 0) BullishText else BearishText)
        MetricRow("Simulated Net Return", formatSignedPct(record.totalReturnPct), if (record.totalReturnPct >= 0) BullishText else BearishText)
        MetricRow("Max Drawdown", "-${"%.2f".format(record.maxDrawdownPct)}%", BearishText)
        val regimeText = listOfNotNull(
            record.bullRegimeWinRatePct?.let { "Bull ${"%.0f".format(it)}%" },
            record.bearRegimeWinRatePct?.let { "Bear ${"%.0f".format(it)}%" },
            record.chopRegimeWinRatePct?.let { "Chop ${"%.0f".format(it)}%" }
        ).joinToString(" • ")
        if (regimeText.isNotBlank()) {
            MetricRow("Regime Win Rates", regimeText, ElectricCyan)
        }
    }
}
