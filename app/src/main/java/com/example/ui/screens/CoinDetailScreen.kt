package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import com.example.analysis.FvgDirection
import com.example.analysis.FvgSetupStatus
import com.example.config.Timeframe
import com.example.ui.components.CandlestickChartCanvas
import com.example.ui.components.DecisionBadge
import com.example.ui.components.OutcomeDistributionChart
import com.example.ui.components.ProbabilityBreakdownBar
import com.example.ui.components.TrendChip
import com.example.ui.components.formatCryptoPrice
import com.example.ui.components.formatSignedPct
import com.example.ui.components.formatUtcTimestamp
import com.example.ui.theme.BearishText
import com.example.ui.theme.BullishText
import com.example.ui.theme.CautionAmber
import com.example.ui.theme.CautionAmberDim
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanDim
import com.example.ui.theme.MonoNumberStyle
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalCard
import com.example.ui.theme.TerminalPanel
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.VioletAccent
import com.example.ui.viewmodel.AiUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CoinDetailScreen(
    bundle: CoinAnalysisBundle?,
    aiState: AiUiState<String>,
    isSignalTrackedOpen: Boolean = false,
    onBack: () -> Unit,
    onTrackSetup: (CoinAnalysisBundle) -> Unit = {},
    onRequestAiExplanation: (CoinAnalysisBundle) -> Unit
) {
    if (bundle == null) {
        Box(modifier = Modifier.fillMaxSize().background(ObsidianBg), contentAlignment = Alignment.Center) {
            Text("Pair not found", color = TextSecondary)
        }
        return
    }

    var selectedTf by remember { mutableStateOf(Timeframe.H1) }
    var showEma20 by remember { mutableStateOf(true) }
    var showEma50 by remember { mutableStateOf(true) }
    var showEma200 by remember { mutableStateOf(false) }
    var showSupertrend by remember { mutableStateOf(true) }
    var showBollinger by remember { mutableStateOf(false) }
    var showZones by remember { mutableStateOf(true) }
    var showTradeLevels by remember { mutableStateOf(true) }
    var showFvgOverlay by remember { mutableStateOf(true) }

    val activeSnap = when (selectedTf) {
        Timeframe.H4 -> bundle.snap4h
        Timeframe.H1 -> bundle.snap1h
        Timeframe.M15 -> bundle.snap15m
    } ?: bundle.snap1h ?: bundle.snap4h ?: bundle.snap15m

    Scaffold(
        containerColor = ObsidianBg,
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${bundle.symbol} Desk", style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.width(8.dp))
                        DecisionBadge(bias = bundle.decision.bias)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("coin_detail_back")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = TerminalPanel,
                    titleContentColor = TextPrimary,
                    navigationIconContentColor = TextPrimary
                )
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Price & MTF Summary Header
            item {
                SectionCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = formatCryptoPrice(bundle.currentPrice),
                                style = MonoNumberStyle.copy(fontSize = 26.sp, fontWeight = FontWeight.Bold),
                                color = TextPrimary
                            )
                            Text(
                                text = "${bundle.exchangeSource} • Confidence ${"%.0f".format(bundle.probabilities.modelConfidenceScore)}%",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (bundle.isLivePrice) BullishText else TextSecondary
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text("MTF Alignment", style = MaterialTheme.typography.labelSmall, color = TextMuted)
                            Text(
                                text = "${bundle.mtf.alignmentScore}/100",
                                style = MonoNumberStyle.copy(fontSize = 20.sp, fontWeight = FontWeight.Bold),
                                color = ElectricCyan
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TrendChip(bundle.mtf.trend4h, "4H: ")
                        TrendChip(bundle.mtf.trend1h, "1H: ")
                        TrendChip(bundle.mtf.trend15m, "15m: ")
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(bundle.mtf.interpretation, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                }
            }

            // 2. Interactive Candlestick Chart & Timeframe Toggle
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(Timeframe.H4, Timeframe.H1, Timeframe.M15).forEach { tf ->
                        FilterChip(
                            selected = selectedTf == tf,
                            onClick = { selectedTf = tf },
                            label = { Text(tf.code) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ElectricCyanDim,
                                selectedLabelColor = ElectricCyan
                            )
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OverlayToggle("EMA20", showEma20) { showEma20 = !showEma20 }
                    OverlayToggle("EMA50", showEma50) { showEma50 = !showEma50 }
                    OverlayToggle("EMA200", showEma200) { showEma200 = !showEma200 }
                    OverlayToggle("Supertrend", showSupertrend) { showSupertrend = !showSupertrend }
                    OverlayToggle("BB(20)", showBollinger) { showBollinger = !showBollinger }
                    OverlayToggle("S/R Zones", showZones) { showZones = !showZones }
                    OverlayToggle("Trade Levels", showTradeLevels) { showTradeLevels = !showTradeLevels }
                    OverlayToggle("4H FVG", showFvgOverlay) { showFvgOverlay = !showFvgOverlay }
                }
                Spacer(modifier = Modifier.height(6.dp))
                if (activeSnap != null) {
                    CandlestickChartCanvas(
                        snapshot = activeSnap,
                        showEma20 = showEma20,
                        showEma50 = showEma50,
                        showEma200 = showEma200,
                        showSupertrend = showSupertrend,
                        showBollinger = showBollinger,
                        showZones = showZones,
                        riskScenario = bundle.riskScenario,
                        showTradeLevels = showTradeLevels,
                        fvgSetup = bundle.fvgSetup,
                        showFvgOverlay = showFvgOverlay
                    )
                } else {
                    SectionCard {
                        Text(
                            "No closed candles loaded for ${selectedTf.code}. Tap Sync Live on the Terminal tab to fetch ${selectedTf.code} candles.",
                            color = CautionAmber,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }

            // 3. Decision Engine Card (LONG / SHORT / WAIT)
            item {
                val d = bundle.decision
                SectionCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Decision Engine", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "Ready ${d.setupReadinessPct}%  ",
                                style = MonoNumberStyle.copy(fontSize = 12.sp),
                                color = ElectricCyan
                            )
                            DecisionBadge(bias = d.bias)
                        }
                    }
                    Text(
                        text = d.nextTriggerSummary,
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    if (d.reasonsFor.isNotEmpty()) {
                        Text("Reasons Supporting:", style = MaterialTheme.typography.labelLarge, color = BullishText)
                        d.reasonsFor.forEach { r ->
                            Text("• $r", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                    }
                    if (d.reasonsAgainst.isNotEmpty()) {
                        Text("Reasons Against / Risks:", style = MaterialTheme.typography.labelLarge, color = BearishText)
                        d.reasonsAgainst.forEach { r ->
                            Text("• $r", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                    }
                    if (d.requiredConfirmations.isNotEmpty()) {
                        Text("Required Confirmations:", style = MaterialTheme.typography.labelLarge, color = ElectricCyan)
                        d.requiredConfirmations.forEach { r ->
                            Text("• $r", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                    }
                    if (d.invalidationConditions.isNotEmpty()) {
                        Text("Invalidation Conditions:", style = MaterialTheme.typography.labelLarge, color = CautionAmber)
                        d.invalidationConditions.forEach { r ->
                            Text("• $r", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                        }
                    }
                }
            }

            // 3B. 4H FVG Displacement & Continuation Detector (Section 10 Output)
            bundle.fvgSetup?.let { fvg ->
                item {
                    SectionCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("4H FVG Displacement Detector", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                            Text(
                                text = fvg.status.label,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = when (fvg.status) {
                                    FvgSetupStatus.CONFIRMED_CONTINUATION -> BullishText
                                    FvgSetupStatus.ACTIVE_SETUP, FvgSetupStatus.APPROACHING_FVG -> ElectricCyan
                                    FvgSetupStatus.FAILED_SETUP -> BearishText
                                    else -> TextMuted
                                }
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        if (fvg.status == FvgSetupStatus.NO_SETUP) {
                            Text(
                                text = fvg.reasonsAgainst.firstOrNull() ?: "No qualifying 4H displacement FVG in recent window.",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary
                            )
                        } else {
                            val dirColor = if (fvg.direction == FvgDirection.BULLISH) BullishText else BearishText
                            MetricRow("Direction", fvg.direction?.label ?: "--", dirColor)
                            MetricRow("4H Displacement Candle", formatUtcTimestamp(fvg.displacementTimestampMs))
                            MetricRow("FVG Formation Time", formatUtcTimestamp(fvg.fvgFormationTimestampMs))
                            MetricRow("FVG Upper / Lower", "${formatCryptoPrice(fvg.fvgUpperBoundary ?: 0.0)} / ${formatCryptoPrice(fvg.fvgLowerBoundary ?: 0.0)}")
                            MetricRow("FVG 50% Midpoint", formatCryptoPrice(fvg.fvgMidpoint50 ?: 0.0), ElectricCyan)
                            MetricRow("FVG Size", "${formatCryptoPrice(fvg.fvgSizePrice ?: 0.0)} (${"%.2f".format(fvg.fvgSizePct ?: 0.0)}%)")
                            MetricRow("Distance / Retracement", "${"%.2f".format(fvg.currentDistanceFromFvgPct ?: 0.0)}% | ${"%.0f".format(fvg.retracementPct ?: 0.0)}% (${fvg.retracementStage?.label ?: "--"})")
                            MetricRow("1H Confirmation", fvg.confirmation1h, if (fvg.confirmation1hOk) BullishText else TextSecondary)
                            MetricRow("15M Confirmation", fvg.confirmation15m, if (fvg.confirmation15mOk) BullishText else TextSecondary)
                            MetricRow("4H Swing High / Low", "${formatCryptoPrice(fvg.relevantSwingHigh ?: 0.0)} / ${formatCryptoPrice(fvg.relevantSwingLow ?: 0.0)}")
                            MetricRow("Invalidation / Targets", "${formatCryptoPrice(fvg.invalidationLevel ?: 0.0)} → ${formatCryptoPrice(fvg.target1Price ?: 0.0)} / ${formatCryptoPrice(fvg.target2Price ?: 0.0)}")
                            MetricRow("Est. R:R / Disp. Score", "${"%.2f".format(fvg.estimatedRiskReward ?: 0.0)}:1 | ${fvg.displacementScore}/100", ElectricCyan)

                            if (fvg.reasonsSupporting.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(6.dp))
                                Text("Supporting Evidence:", style = MaterialTheme.typography.labelLarge, color = BullishText)
                                fvg.reasonsSupporting.forEach { r ->
                                    Text("• $r", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                                }
                            }
                            if (fvg.reasonsAgainst.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text("Caveats & Risks:", style = MaterialTheme.typography.labelLarge, color = CautionAmber)
                                fvg.reasonsAgainst.forEach { r ->
                                    Text("• $r", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                                }
                            }
                        }
                    }
                }
            }

            // 4. Probability Forecast Table (4H / 8H / 12H / 24H) & Outcome Distribution
            item {
                SectionCard {
                    Text(
                        text = "Directional Probability Forecast",
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary
                    )
                    val first = bundle.probabilities.horizons.firstOrNull()
                    if (first != null) {
                        Text(
                            text = "Model: ${first.modelUsed.label} (${first.modelVersion}) • Anchor ${first.anchorTimeframe.code}",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextMuted
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    if (bundle.probabilities.horizons.isEmpty()) {
                        Text("INSUFFICIENT DATA: No horizons available.", color = CautionAmber)
                    } else {
                        bundle.probabilities.horizons.forEach { h ->
                            Column(modifier = Modifier.padding(vertical = 6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "Next ${h.horizonHours}h (n=${h.comparableSamplesCount}, ±${"%.1f".format(h.confidenceIntervalHalfWidthPct)}% CI)",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = ElectricCyan
                                    )
                                    Text(
                                        text = "Exp ${formatSignedPct(h.expectedReturnPct)} | Med ${formatSignedPct(h.medianReturnPct)}",
                                        style = MonoNumberStyle.copy(fontSize = 11.sp),
                                        color = TextPrimary
                                    )
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                ProbabilityBreakdownBar(h.probUpPct, h.probSidewaysPct, h.probDownPct)
                                if (h.outOfSampleAccuracyPct != null && h.calibrationBrierScore != null) {
                                    Text(
                                        text = "OOS Acc: ${"%.1f".format(h.outOfSampleAccuracyPct)}% • Brier: ${"%.3f".format(h.calibrationBrierScore)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = TextMuted
                                    )
                                }
                                if (h.warningMessage != null) {
                                    Row(
                                        modifier = Modifier
                                            .padding(top = 4.dp)
                                            .fillMaxWidth()
                                            .background(CautionAmberDim, RoundedCornerShape(6.dp))
                                            .padding(6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(Icons.Default.WarningAmber, contentDescription = null, tint = CautionAmber, modifier = Modifier.size(14.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(h.warningMessage, style = MaterialTheme.typography.labelSmall, color = CautionAmber)
                                    }
                                }
                            }
                            HorizontalDivider(color = TerminalBorder, thickness = 0.5.dp)
                        }
                    }
                }
            }

            if (bundle.probabilities.horizons.isNotEmpty()) {
                item {
                    OutcomeDistributionChart(horizons = bundle.probabilities.horizons)
                }
            }

            // 5. Expected Price Movement & Target Ranges
            if (bundle.movements.isNotEmpty()) {
                item {
                    SectionCard {
                        Text("Expected Price Movement & Volatility Range", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                        Spacer(modifier = Modifier.height(8.dp))
                        bundle.movements.forEach { m ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("${m.horizonHours}H", style = MonoNumberStyle.copy(fontWeight = FontWeight.Bold), color = ElectricCyan)
                                Text(
                                    text = "+${"%.2f".format(m.expectedUpsidePct)}% / -${"%.2f".format(m.expectedDownsidePct)}%",
                                    style = MonoNumberStyle.copy(fontSize = 12.sp),
                                    color = TextPrimary
                                )
                                Text(
                                    text = "${formatCryptoPrice(m.targetLowPrice)} – ${formatCryptoPrice(m.targetHighPrice)}",
                                    style = MonoNumberStyle.copy(fontSize = 11.sp),
                                    color = TextSecondary
                                )
                            }
                        }
                    }
                }
            }

            // 6. Risk & Hypothetical Trade Scenario
            bundle.riskScenario?.let { risk ->
                item {
                    SectionCard {
                        Text("Hypothetical Risk & Scenario Analysis", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                        Text(
                            text = "Analytical simulation only — never auto-executes or guarantees fills.",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextMuted
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        MetricRow("Scenario Context", risk.biasContext.label)
                        MetricRow("Potential Entry Zone", "${formatCryptoPrice(risk.entryZoneLow)} – ${formatCryptoPrice(risk.entryZoneHigh)}")
                        MetricRow("Invalidation Level", formatCryptoPrice(risk.invalidationLevel), BearishText)
                        MetricRow("ATR(14) Stop Reference", "${formatCryptoPrice(risk.atrStopReference)} (ATR ${"%.2f".format(risk.atrPct)}%)")
                        MetricRow("Target Zones (T1 / T2)", "${formatCryptoPrice(risk.target1Price)} / ${formatCryptoPrice(risk.target2Price)}", BullishText)
                        MetricRow("Risk / Reward Ratio", "${"%.2f".format(risk.riskRewardRatio)} : 1", ElectricCyan)
                        MetricRow("Est. Fees + Slippage (RT)", "${"%.2f".format(risk.roundTripCostPct)}%")
                        MetricRow(
                            "Expected Value (under assumptions)",
                            formatSignedPct(risk.expectedValuePct),
                            if (risk.expectedValuePct >= 0) BullishText else BearishText
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Button(
                            onClick = { onTrackSetup(bundle) },
                            enabled = !isSignalTrackedOpen && bundle.currentPrice > 0.0,
                            colors = ButtonDefaults.buttonColors(containerColor = ElectricCyan, contentColor = ObsidianBg),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("coin_detail_track_setup_button")
                        ) {
                            Text(
                                text = if (isSignalTrackedOpen) "Already Paper-Tracking (See Tracker Tab)" else "Paper-Track Entry / SL / TP Targets",
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                }
            }

            // 7. Technical Indicator Readings & Market Structure
            activeSnap?.let { s ->
                item {
                    SectionCard {
                        Text("Technical Indicators (${s.timeframe.code})", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                        Spacer(modifier = Modifier.height(8.dp))
                        MetricRow("EMA 9 / 20 / 50", "${formatCryptoPrice(s.currentEma9)} / ${formatCryptoPrice(s.currentEma20)} / ${formatCryptoPrice(s.currentEma50)}")
                        MetricRow("EMA 100 / 200", "${formatCryptoPrice(s.currentEma100)} / ${formatCryptoPrice(s.currentEma200)}")
                        MetricRow(
                            "Supertrend",
                            "${if (s.currentSupertrendDir > 0) "Bullish (Green)" else "Bearish (Red)"} @ ${formatCryptoPrice(s.currentSupertrendVal)}",
                            if (s.currentSupertrendDir > 0) BullishText else BearishText
                        )
                        MetricRow("ADX(14) / +DI / -DI", "${"%.1f".format(s.currentAdx)} (${"%.1f".format(s.currentPlusDi)} / ${"%.1f".format(s.currentMinusDi)})")
                        MetricRow("RSI(14) / StochRSI K/D", "${"%.1f".format(s.currentRsi)}  |  ${"%.1f".format(s.currentStochK)} / ${"%.1f".format(s.currentStochD)}")
                        MetricRow("MACD Histogram", "${"%.4f".format(s.currentMacdHist)}", if (s.currentMacdHist >= 0) BullishText else BearishText)
                        MetricRow("BB Bandwidth / Avg Range", "${"%.2f".format(s.currentBbBandwidthPct)}% / ${"%.2f".format(s.currentAvgRangePct)}%")
                        MetricRow("Hist. Volatility (Ann.)", "${"%.1f".format(s.currentHistVolPct)}%")
                        MetricRow("Relative Volume / State", "${"%.2f".format(s.currentRvol)}x (${s.currentVolumeState.label})")
                        HorizontalDivider(color = TerminalBorder, modifier = Modifier.padding(vertical = 8.dp))
                        Text("Confirmed Market Structure (Zero Lookahead)", style = MaterialTheme.typography.titleSmall, color = ElectricCyan)
                        MetricRow("Structure Bias", s.structure.bias.label)
                        MetricRow("Latest BOS", s.structure.lastBosType?.label ?: "None")
                        MetricRow("Latest CHoCH", s.structure.lastChochType?.label ?: "None")
                        MetricRow("Recent Liquidity Sweep", s.structure.recentLiquiditySweep?.type?.label ?: "None")
                    }
                }
            }

            // 8. Historical Comparable Setups (Full 2017–2026 Archive)
            val setups = bundle.probabilities.primary24h?.comparableSetups.orEmpty()
            val arc = bundle.archiveComparison
            if (setups.isNotEmpty() || arc != null) {
                item {
                    SectionCard {
                        Text(
                            text = if (arc != null) "Full-Archive Twin Setups (${arc.archiveBarsCount} bars)" else "Top Historical Comparable Setups (24H)",
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary
                        )
                        arc?.let {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(it.dominantInsight, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                            it.longTrackRecord?.let { lr ->
                                MetricRow(
                                    "9Y Long Setup Edge (${lr.totalSignals}x)",
                                    "WR ${"%.1f".format(lr.winRatePct)}% • PF ${"%.2f".format(lr.profitFactor)} • Exp ${formatSignedPct(lr.expectancyPct)}",
                                    if (lr.expectancyPct >= 0) BullishText else BearishText
                                )
                            }
                            it.shortTrackRecord?.let { sr ->
                                MetricRow(
                                    "9Y Short Setup Edge (${sr.totalSignals}x)",
                                    "WR ${"%.1f".format(sr.winRatePct)}% • PF ${"%.2f".format(sr.profitFactor)} • Exp ${formatSignedPct(sr.expectancyPct)}",
                                    if (sr.expectancyPct >= 0) BullishText else BearishText
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        setups.forEach { st ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 3.dp),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(st.dateLabel, style = MonoNumberStyle.copy(fontSize = 11.sp), color = TextSecondary)
                                Text("Sim ${"%.0f".format(st.similarityScorePct)}%", style = MonoNumberStyle.copy(fontSize = 11.sp), color = ElectricCyan)
                                Text(
                                    text = "${st.outcomeLabel} (${formatSignedPct(st.realizedReturnPct)})",
                                    style = MonoNumberStyle.copy(fontSize = 11.sp),
                                    color = if (st.realizedReturnPct >= 0) BullishText else BearishText
                                )
                            }
                        }
                    }
                }
            }

            // 9. Optional AI Plain-English Explanation Layer
            item {
                SectionCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("AI Quantitative Explainer", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                            Text(
                                "Translates actual calculated model outputs into plain English without inventing figures.",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextMuted
                            )
                        }
                        Button(
                            onClick = { onRequestAiExplanation(bundle) },
                            enabled = aiState !is AiUiState.Loading && aiState !is AiUiState.Streaming,
                            colors = ButtonDefaults.buttonColors(containerColor = VioletAccent, contentColor = ObsidianBg),
                            modifier = Modifier.testTag("generate_ai_explanation_button")
                        ) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Explain")
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    when (aiState) {
                        AiUiState.Idle -> {}
                        AiUiState.Loading -> {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = VioletAccent)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Synthesizing quantitative summary...", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                            }
                        }
                        is AiUiState.Streaming -> {
                            Text(aiState.partialText, style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
                        }
                        is AiUiState.Success -> {
                            Text(aiState.data, style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
                        }
                        is AiUiState.Error -> {
                            Text("AI Explanation Error: ${aiState.message}", style = MaterialTheme.typography.bodySmall, color = BearishText)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OverlayToggle(label: String, active: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = active,
        onClick = onClick,
        label = { Text(label, style = MaterialTheme.typography.labelSmall) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = ElectricCyanDim,
            selectedLabelColor = ElectricCyan
        )
    )
}

@Composable
fun SectionCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(TerminalCard)
            .border(1.dp, TerminalBorder, RoundedCornerShape(14.dp))
            .padding(14.dp)
    ) {
        content()
    }
}

@Composable
fun MetricRow(label: String, value: String, valueColor: androidx.compose.ui.graphics.Color = TextPrimary) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        Text(value, style = MonoNumberStyle.copy(fontSize = 12.sp), color = valueColor)
    }
}
