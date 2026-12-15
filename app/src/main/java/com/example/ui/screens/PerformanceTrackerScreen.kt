package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.filled.AddCircleOutline
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.TrackChanges
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.analysis.CoinAnalysisBundle
import com.example.analysis.MarketScannerEngine
import com.example.analysis.ScannerSortBy
import com.example.analysis.SignalTrackStatus
import com.example.analysis.SignalTrackerSummary
import com.example.analysis.TradeBias
import com.example.data.local.TrackedSignalEntity
import com.example.ui.components.DecisionBadge
import com.example.ui.components.EquityCurveCanvas
import com.example.ui.components.formatCryptoPrice
import com.example.ui.components.formatSignedPct
import com.example.ui.components.formatUtcTimestamp
import com.example.ui.theme.BearishCrimson
import com.example.ui.theme.BearishCrimsonDim
import com.example.ui.theme.BearishText
import com.example.ui.theme.BullishEmerald
import com.example.ui.theme.BullishEmeraldDim
import com.example.ui.theme.BullishText
import com.example.ui.theme.CautionAmber
import com.example.ui.theme.CautionAmberDim
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanDim
import com.example.ui.theme.MonoNumberStyle
import com.example.ui.theme.NeutralSlate
import com.example.ui.theme.NeutralSlateDim
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalPanel
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

private enum class TrackerFilter(val label: String) {
    ALL("All"),
    OPEN("Open"),
    CLOSED("Resolved"),
    AUTO("Auto Signals"),
    MANUAL("Paper Manual")
}

@Composable
fun PerformanceTrackerScreen(
    signals: List<TrackedSignalEntity>,
    summary: SignalTrackerSummary,
    bundles: List<CoinAnalysisBundle>,
    isRefreshingLive: Boolean,
    onRefreshLive: () -> Unit,
    onTrackSetup: (CoinAnalysisBundle) -> Unit,
    onCloseSignal: (TrackedSignalEntity) -> Unit,
    onDeleteSignal: (Long) -> Unit,
    onClearResolved: () -> Unit,
    onSelectCoin: (String) -> Unit
) {
    var activeFilter by remember { mutableStateOf(TrackerFilter.ALL) }
    val bundleBySymbol = remember(bundles) { bundles.associateBy { it.symbol } }
    val rankedReady = remember(bundles) {
        MarketScannerEngine.rank(bundles, ScannerSortBy.SETUP_READINESS).filter { it.currentPrice > 0.0 }
    }

    val filteredSignals = remember(signals, activeFilter) {
        when (activeFilter) {
            TrackerFilter.ALL -> signals
            TrackerFilter.OPEN -> signals.filter { it.status == SignalTrackStatus.OPEN.code }
            TrackerFilter.CLOSED -> signals.filter { it.status != SignalTrackStatus.OPEN.code }
            TrackerFilter.AUTO -> signals.filter { it.isAutoLogged }
            TrackerFilter.MANUAL -> signals.filter { !it.isAutoLogged }
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBg),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Header Card
        item {
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Icon(
                            Icons.Default.TrackChanges,
                            contentDescription = null,
                            tint = ElectricCyan,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Signal Performance Tracker", style = MaterialTheme.typography.headlineSmall, color = TextPrimary)
                    }
                    Button(
                        onClick = onRefreshLive,
                        enabled = !isRefreshingLive,
                        colors = ButtonDefaults.buttonColors(containerColor = ElectricCyan, contentColor = ObsidianBg),
                        modifier = Modifier.testTag("tracker_sync_live_button")
                    ) {
                        if (isRefreshingLive) {
                            CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = ObsidianBg)
                        } else {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Update", style = MaterialTheme.typography.labelMedium)
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    "Automatically logs LONG BIAS / SHORT BIAS signals and checks real market candles against SL, TP1, and TP2 targets (fees & slippage included). Analytical paper tracking only.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
            }
        }

        // 2. Portfolio Audit Stats
        item {
            SectionCard {
                Text("Live Audit Scoreboard", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                Spacer(modifier = Modifier.height(8.dp))
                if (summary.equityCurve.size >= 2) {
                    EquityCurveCanvas(equityCurve = summary.equityCurve)
                    Spacer(modifier = Modifier.height(10.dp))
                }
                MetricRow("Tracked Signals", "${summary.totalCount} (${summary.openCount} open, ${summary.closedCount} resolved)")
                MetricRow(
                    "Win / Loss Record",
                    "${summary.winsCount}W / ${summary.lossesCount}L (${"%.1f".format(summary.winRatePct)}% WR)",
                    if (summary.winRatePct >= 50.0) BullishText else if (summary.closedCount == 0) TextSecondary else BearishText
                )
                MetricRow(
                    "Realized Compounded Return",
                    formatSignedPct(summary.totalCompoundedReturnPct),
                    if (summary.totalCompoundedReturnPct >= 0.0) BullishText else BearishText
                )
                MetricRow(
                    "Open Unrealized PnL (Sum)",
                    formatSignedPct(summary.totalUnrealizedPnlPct),
                    if (summary.totalUnrealizedPnlPct >= 0.0) BullishText else BearishText
                )
                MetricRow("Avg Net PnL / Closed Signal", formatSignedPct(summary.avgNetPnlPct))
                MetricRow("Profit Factor", if (summary.closedCount > 0) "${"%.2f".format(summary.profitFactor)}" else "--", ElectricCyan)
                MetricRow("Origin Breakdown", "${summary.autoSignalsCount} Auto • ${summary.manualSignalsCount} Manual")
            }
        }

        // 3. Quick Paper-Track Closest Setup Bar
        if (rankedReady.isNotEmpty()) {
            item {
                SectionCard {
                    Text("Quick Paper-Track Setup", style = MaterialTheme.typography.titleSmall, color = TextPrimary)
                    Text(
                        "Tap any coin below to lock in its current Entry, Stop-Loss, and TP1/TP2 targets right now and monitor live progress.",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextMuted
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        rankedReady.forEach { b ->
                            val isAlreadyOpen = signals.any {
                                it.symbol == b.symbol && it.status == SignalTrackStatus.OPEN.code
                            }
                            val leanLabel = if (b.decision.readinessLean == TradeBias.SHORT_BIAS) "Short" else "Long"
                            OutlinedButton(
                                onClick = { onTrackSetup(b) },
                                enabled = !isAlreadyOpen && b.riskScenario != null,
                                modifier = Modifier.testTag("quick_track_${b.symbol}")
                            ) {
                                Icon(Icons.Default.AddCircleOutline, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = if (isAlreadyOpen) "${b.displayName} Open" else "${b.displayName} $leanLabel (${b.decision.setupReadinessPct}%)",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                        }
                    }
                }
            }
        }

        // 4. Filter Chips + Clear Resolved
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TrackerFilter.entries.forEach { filter ->
                    FilterChip(
                        selected = activeFilter == filter,
                        onClick = { activeFilter = filter },
                        label = { Text(filter.label, style = MaterialTheme.typography.labelSmall) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = ElectricCyanDim,
                            selectedLabelColor = ElectricCyan
                        )
                    )
                }
                if (summary.closedCount > 0) {
                    OutlinedButton(onClick = onClearResolved) {
                        Text("Clear Resolved", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }

        // 5. Signal List or Empty State
        if (filteredSignals.isEmpty()) {
            item {
                SectionCard {
                    Text(
                        "No tracked signals in this view yet.",
                        style = MaterialTheme.typography.titleSmall,
                        color = TextPrimary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "When the Decision Engine detects an aligned LONG BIAS or SHORT BIAS setup, it is logged here automatically. You can also tap any coin above to start paper-tracking its current targets right away.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
            }
        } else {
            items(filteredSignals, key = { it.id }) { sig ->
                val liveBundle = bundleBySymbol[sig.symbol]
                TrackedSignalCard(
                    signal = sig,
                    livePrice = liveBundle?.currentPrice,
                    onOpenCoin = { onSelectCoin(sig.symbol) },
                    onCloseAtMarket = { onCloseSignal(sig) },
                    onDelete = { onDeleteSignal(sig.id) }
                )
            }
        }
    }
}

@Composable
private fun TrackedSignalCard(
    signal: TrackedSignalEntity,
    livePrice: Double?,
    onOpenCoin: () -> Unit,
    onCloseAtMarket: () -> Unit,
    onDelete: () -> Unit
) {
    val isOpen = signal.status == SignalTrackStatus.OPEN.code
    val statusEnum = SignalTrackStatus.fromCode(signal.status)
    val dirBias = if (signal.direction == TradeBias.LONG_BIAS.name) TradeBias.LONG_BIAS else TradeBias.SHORT_BIAS
    val pnlPct = if (isOpen) signal.unrealizedPnlPct else (signal.realizedPnlPct ?: 0.0)
    val pnlColor = if (pnlPct >= 0.0) BullishText else BearishText

    val (statusBg, statusFg) = when (statusEnum) {
        SignalTrackStatus.OPEN -> ElectricCyanDim to ElectricCyan
        SignalTrackStatus.HIT_TP1, SignalTrackStatus.HIT_TP2 -> BullishEmeraldDim to BullishEmerald
        SignalTrackStatus.HIT_SL -> BearishCrimsonDim to BearishCrimson
        SignalTrackStatus.EXPIRED -> CautionAmberDim to CautionAmber
        SignalTrackStatus.CLOSED_MANUAL -> NeutralSlateDim to NeutralSlate
    }

    SectionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClick = onOpenCoin)
            ) {
                Text(
                    text = signal.symbol,
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary
                )
                Spacer(modifier = Modifier.width(6.dp))
                DecisionBadge(bias = dirBias)
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (signal.isAutoLogged) "AUTO" else "MANUAL",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextMuted
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(statusBg)
                        .padding(horizontal = 7.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = statusEnum.label,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = statusFg
                    )
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.DeleteOutline, contentDescription = "Delete Signal", tint = TextMuted, modifier = Modifier.size(18.dp))
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (isOpen && livePrice != null) {
                    "Entry ${formatCryptoPrice(signal.entryPrice)} → Now ${formatCryptoPrice(livePrice)}"
                } else {
                    "Entry ${formatCryptoPrice(signal.entryPrice)} → Exit ${formatCryptoPrice(signal.exitPrice ?: signal.entryPrice)}"
                },
                style = MonoNumberStyle.copy(fontSize = 12.sp),
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = formatSignedPct(pnlPct),
                style = MonoNumberStyle.copy(fontSize = 15.sp, fontWeight = FontWeight.Bold),
                color = pnlColor
            )
        }

        Spacer(modifier = Modifier.height(6.dp))
        // Progress from SL (0.0) -> Entry -> TP1 (1.0)
        if (isOpen && livePrice != null && livePrice > 0.0) {
            val isLong = dirBias == TradeBias.LONG_BIAS
            val totalSpan = if (isLong) {
                (signal.target1Price - signal.stopLossPrice).coerceAtLeast(1e-9)
            } else {
                (signal.stopLossPrice - signal.target1Price).coerceAtLeast(1e-9)
            }
            val progress = if (isLong) {
                ((livePrice - signal.stopLossPrice) / totalSpan).toFloat().coerceIn(0.02f, 1f)
            } else {
                ((signal.stopLossPrice - livePrice) / totalSpan).toFloat().coerceIn(0.02f, 1f)
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(TerminalPanel)
                    .border(0.5.dp, TerminalBorder, RoundedCornerShape(4.dp))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress)
                        .fillMaxHeight()
                        .background(if (pnlPct >= 0) BullishEmerald else BearishCrimson)
                )
            }
            Spacer(modifier = Modifier.height(5.dp))
        }

        MetricRow(
            "SL / TP1 / TP2",
            "${formatCryptoPrice(signal.stopLossPrice)} / ${formatCryptoPrice(signal.target1Price)} / ${formatCryptoPrice(signal.target2Price)}"
        )
        MetricRow(
            "Peak / Worst Price Seen",
            "${formatCryptoPrice(signal.bestPriceSeen)} / ${formatCryptoPrice(signal.worstPriceSeen)}"
        )
        MetricRow(
            if (isOpen) "Opened UTC" else "Closed UTC",
            formatUtcTimestamp(if (isOpen) signal.openedAtMs else signal.closedAtMs)
        )

        if (isOpen) {
            Spacer(modifier = Modifier.height(6.dp))
            OutlinedButton(
                onClick = onCloseAtMarket,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("close_signal_${signal.id}")
            ) {
                Text("Close Paper Trade at Current Market Price", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}
