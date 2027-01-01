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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddCircleOutline
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.TrackChanges
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.TextButton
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
import com.example.analysis.SignalTrackerEngine
import com.example.analysis.SignalTrackerSummary
import com.example.analysis.SystemPerformanceStats
import com.example.analysis.TradeBias
import com.example.analysis.TradingSystem
import com.example.data.local.TrackedSignalEntity
import com.example.ui.components.DecisionBadge
import com.example.ui.components.DualEquityCurveCanvas
import com.example.ui.components.MultiSystemEquityCurveCanvas
import com.example.ui.components.formatCryptoPrice
import com.example.ui.components.formatSignedPct
import com.example.ui.components.formatUtcTimestamp
import com.example.ui.components.systemAccentColor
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
import com.example.ui.theme.StockEquitySky
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalPanel
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

private enum class TrackerMarketTab(val label: String, val testTag: String) {
    ALL("All", "tracker_market_tab_all"),
    CRYPTO("Crypto", "tracker_market_tab_crypto"),
    US_STOCKS("US Stocks", "tracker_market_tab_us_stocks")
}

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
    var activeMarketTab by remember { mutableStateOf(TrackerMarketTab.ALL) }
    var activeFilter by remember { mutableStateOf(TrackerFilter.ALL) }
    var selectedSystem by remember { mutableStateOf<TradingSystem?>(null) }
    var showClearConfirm by remember { mutableStateOf(false) }
    val bundleBySymbol = remember(bundles) { bundles.associateBy { it.symbol } }

    val cryptoSignals = remember(signals) { signals.filter { !SignalTrackerEngine.isStockSymbol(it.symbol) } }
    val stockSignals = remember(signals) { signals.filter { SignalTrackerEngine.isStockSymbol(it.symbol) } }

    val marketSignals = when (activeMarketTab) {
        TrackerMarketTab.ALL -> signals
        TrackerMarketTab.CRYPTO -> cryptoSignals
        TrackerMarketTab.US_STOCKS -> stockSignals
    }

    val marketSummary = remember(activeMarketTab, summary, cryptoSignals, stockSignals) {
        when (activeMarketTab) {
            TrackerMarketTab.ALL -> summary
            TrackerMarketTab.CRYPTO -> SignalTrackerEngine.summarize(cryptoSignals)
            TrackerMarketTab.US_STOCKS -> SignalTrackerEngine.summarize(stockSignals)
        }
    }

    val activeScopeSignals = remember(marketSignals, selectedSystem) {
        if (selectedSystem == null) marketSignals
        else marketSignals.filter { TradingSystem.fromCode(it.systemCode) == selectedSystem }
    }

    val activeSummary = remember(marketSummary, activeScopeSignals, selectedSystem) {
        if (selectedSystem == null) marketSummary
        else SignalTrackerEngine.summarize(activeScopeSignals)
    }

    val leaderboardRows = remember(marketSummary) {
        TradingSystem.entries.map { sys ->
            marketSummary.perSystemSummaries[sys.code] ?: SystemPerformanceStats(
                system = sys,
                totalCount = 0,
                openCount = 0,
                closedCount = 0,
                winsCount = 0,
                lossesCount = 0,
                winRatePct = 0.0,
                profitFactor = 0.0,
                avgNetPnlPct = 0.0,
                compoundedReturnPct = 0.0,
                unrealizedPnlPct = 0.0,
                equityCurve = listOf(100.0)
            )
        }.sortedWith(
            compareByDescending<SystemPerformanceStats> { it.closedCount > 0 }
                .thenByDescending { it.compoundedReturnPct }
                .thenByDescending { it.winRatePct }
                .thenByDescending { it.openCount }
        )
    }

    val marketBundles = remember(bundles, activeMarketTab) {
        when (activeMarketTab) {
            TrackerMarketTab.ALL -> bundles
            TrackerMarketTab.CRYPTO -> bundles.filter { !SignalTrackerEngine.isStockSymbol(it.symbol) }
            TrackerMarketTab.US_STOCKS -> bundles.filter { SignalTrackerEngine.isStockSymbol(it.symbol) }
        }
    }
    val rankedReady = remember(marketBundles) {
        MarketScannerEngine.rank(marketBundles, ScannerSortBy.SETUP_READINESS).filter { it.currentPrice > 0.0 }
    }

    val filteredSignals = remember(activeScopeSignals, activeFilter) {
        when (activeFilter) {
            TrackerFilter.ALL -> activeScopeSignals
            TrackerFilter.OPEN -> activeScopeSignals.filter { it.status == SignalTrackStatus.OPEN.code }
            TrackerFilter.CLOSED -> activeScopeSignals.filter { it.status != SignalTrackStatus.OPEN.code }
            TrackerFilter.AUTO -> activeScopeSignals.filter { it.isAutoLogged }
            TrackerFilter.MANUAL -> activeScopeSignals.filter { !it.isAutoLogged }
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
                    "Logs LONG/SHORT signals and scales out 50% at TP1 while trailing the remaining 50% runner toward TP2 with protected SL (fees & slippage included). Analytical paper tracking only.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
            }
        }

        // 1b. Market Switcher Tabs (All / Crypto / US Stocks)
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(TerminalPanel)
                    .border(1.dp, TerminalBorder, RoundedCornerShape(12.dp))
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                TrackerMarketTab.entries.forEach { tab ->
                    val selected = activeMarketTab == tab
                    val count = when (tab) {
                        TrackerMarketTab.ALL -> signals.size
                        TrackerMarketTab.CRYPTO -> cryptoSignals.size
                        TrackerMarketTab.US_STOCKS -> stockSignals.size
                    }
                    val accent = if (tab == TrackerMarketTab.US_STOCKS) StockEquitySky else ElectricCyan
                    val activeBg = if (tab == TrackerMarketTab.US_STOCKS) {
                        StockEquitySky.copy(alpha = 0.16f)
                    } else {
                        ElectricCyanDim
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (selected) activeBg else ObsidianBg.copy(alpha = 0f))
                            .then(
                                if (selected) {
                                    Modifier.border(1.dp, accent.copy(alpha = 0.55f), RoundedCornerShape(9.dp))
                                } else Modifier
                            )
                            .clickable { activeMarketTab = tab }
                            .testTag(tab.testTag)
                            .padding(horizontal = 6.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "${tab.label} ($count)",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                            ),
                            color = if (selected) accent else TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // 2. 4-System Head-to-Head Leaderboard Card
        item {
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "4-System Performance Leaderboard",
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary
                    )
                    if (selectedSystem != null) {
                        Text(
                            text = "Show All",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = ElectricCyan,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { selectedSystem = null }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                                .testTag("tracker_clear_system_filter")
                        )
                    }
                }
                Text(
                    "Tap any system to isolate its trades, win rate, and curve.",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextMuted
                )
                Spacer(modifier = Modifier.height(8.dp))
                leaderboardRows.forEachIndexed { idx, row ->
                    val sysColor = systemAccentColor(row.system)
                    val isSelected = selectedSystem == row.system
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isSelected) sysColor.copy(alpha = 0.14f) else TerminalPanel)
                            .border(
                                width = if (isSelected) 1.3.dp else 0.7.dp,
                                color = if (isSelected) sysColor.copy(alpha = 0.75f) else TerminalBorder,
                                shape = RoundedCornerShape(10.dp)
                            )
                            .clickable {
                                selectedSystem = if (isSelected) null else row.system
                            }
                            .testTag("leaderboard_row_${row.system.code}")
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = "#${idx + 1}",
                                style = MonoNumberStyle.copy(fontSize = 11.sp, fontWeight = FontWeight.Bold),
                                color = TextMuted,
                                modifier = Modifier.width(20.dp)
                            )
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(sysColor)
                            )
                            Spacer(modifier = Modifier.width(7.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${row.system.shortLabel} • ${row.system.targetHitRateLabel} est",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = if (isSelected) sysColor else TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${row.winsCount}W/${row.lossesCount}L (${"%.0f".format(row.winRatePct)}% WR) • ${row.openCount} open • PF ${if (row.closedCount > 0) "%.2f".format(row.profitFactor) else "--"}",
                                    style = MonoNumberStyle.copy(fontSize = 10.sp),
                                    color = TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                text = formatSignedPct(row.compoundedReturnPct),
                                style = MonoNumberStyle.copy(fontSize = 12.sp, fontWeight = FontWeight.Bold),
                                color = when {
                                    row.closedCount == 0 -> TextMuted
                                    row.compoundedReturnPct >= 0.0 -> BullishText
                                    else -> BearishText
                                }
                            )
                            if (row.openCount > 0) {
                                Text(
                                    text = "Open ${formatSignedPct(row.unrealizedPnlPct)}",
                                    style = MonoNumberStyle.copy(fontSize = 9.5.sp),
                                    color = if (row.unrealizedPnlPct >= 0.0) BullishText else BearishText
                                )
                            }
                        }
                    }
                }
            }
        }

        // 2b. Portfolio Audit Stats & Multi-System Curve
        item {
            SectionCard {
                val baseTitle = when (activeMarketTab) {
                    TrackerMarketTab.ALL -> "Audit Scoreboard"
                    TrackerMarketTab.CRYPTO -> "Crypto Audit Scoreboard"
                    TrackerMarketTab.US_STOCKS -> "US Stocks Audit Scoreboard"
                }
                val scoreboardTitle = selectedSystem?.let { "${it.shortLabel} — $baseTitle" } ?: "All 4 Systems — $baseTitle"
                Text(scoreboardTitle, style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                Spacer(modifier = Modifier.height(8.dp))

                if (selectedSystem == null && marketSummary.closedCount > 0) {
                    val sysCurves = TradingSystem.entries.map { sys ->
                        sys to (marketSummary.perSystemSummaries[sys.code]?.equityCurve ?: listOf(100.0))
                    }
                    MultiSystemEquityCurveCanvas(curvesBySystem = sysCurves)
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TradingSystem.entries.forEach { sys ->
                            val st = marketSummary.perSystemSummaries[sys.code]
                            val col = systemAccentColor(sys)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(col)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "${sys.shortLabel}: ${formatSignedPct(st?.compoundedReturnPct ?: 0.0)}",
                                    style = MonoNumberStyle.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                                    color = col
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                } else {
                    val showCryptoLine = activeMarketTab != TrackerMarketTab.US_STOCKS && activeSummary.cryptoClosedCount > 0
                    val showStockLine = activeMarketTab != TrackerMarketTab.CRYPTO && activeSummary.stockClosedCount > 0
                    if (activeSummary.closedCount > 0 && (showCryptoLine || showStockLine)) {
                        DualEquityCurveCanvas(
                            cryptoCurve = activeSummary.cryptoEquityCurve,
                            stockCurve = activeSummary.stockEquityCurve,
                            hasCryptoTrades = showCryptoLine,
                            hasStockTrades = showStockLine
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = if (showCryptoLine && showStockLine) Arrangement.SpaceBetween else Arrangement.Start,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (activeMarketTab != TrackerMarketTab.US_STOCKS) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(modifier = Modifier.size(9.dp).clip(CircleShape).background(ElectricCyan))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Crypto (${activeSummary.cryptoClosedCount}): ${formatSignedPct(activeSummary.cryptoCompoundedReturnPct)}",
                                        style = MonoNumberStyle.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                                        color = ElectricCyan
                                    )
                                }
                            }
                            if (activeMarketTab != TrackerMarketTab.CRYPTO) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(modifier = Modifier.size(9.dp).clip(CircleShape).background(StockEquitySky))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "US Stocks (${activeSummary.stockClosedCount}): ${formatSignedPct(activeSummary.stockCompoundedReturnPct)}",
                                        style = MonoNumberStyle.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                                        color = StockEquitySky
                                    )
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                    }
                }
                MetricRow("Tracked Signals", "${activeSummary.totalCount} (${activeSummary.openCount} open, ${activeSummary.closedCount} resolved)")
                MetricRow(
                    "Win / Loss Record",
                    "${activeSummary.winsCount}W / ${activeSummary.lossesCount}L (${"%.1f".format(activeSummary.winRatePct)}% WR)",
                    if (activeSummary.winRatePct >= 50.0) BullishText else if (activeSummary.closedCount == 0) TextSecondary else BearishText
                )
                MetricRow(
                    "Realized Compounded Return",
                    formatSignedPct(activeSummary.totalCompoundedReturnPct),
                    if (activeSummary.totalCompoundedReturnPct >= 0.0) BullishText else BearishText
                )
                MetricRow(
                    "Open Unrealized PnL (Sum)",
                    formatSignedPct(activeSummary.totalUnrealizedPnlPct),
                    if (activeSummary.totalUnrealizedPnlPct >= 0.0) BullishText else BearishText
                )
                MetricRow("Avg Net PnL / Closed Signal", formatSignedPct(activeSummary.avgNetPnlPct))
                MetricRow(
                    "Profit Factor",
                    if (activeSummary.closedCount > 0) "${"%.2f".format(activeSummary.profitFactor)}" else "--",
                    selectedSystem?.let { systemAccentColor(it) } ?: if (activeMarketTab == TrackerMarketTab.US_STOCKS) StockEquitySky else ElectricCyan
                )
                MetricRow("Origin Breakdown", "${activeSummary.autoSignalsCount} Auto • ${activeSummary.manualSignalsCount} Manual")
            }
        }

        // 3. Quick Paper-Track Closest Setup Bar
        if (rankedReady.isNotEmpty()) {
            item {
                SectionCard {
                    val assetWord = when (activeMarketTab) {
                        TrackerMarketTab.ALL -> "asset"
                        TrackerMarketTab.CRYPTO -> "coin"
                        TrackerMarketTab.US_STOCKS -> "stock"
                    }
                    Text("Quick Paper-Track Setup", style = MaterialTheme.typography.titleSmall, color = TextPrimary)
                    Text(
                        "Tap any $assetWord below to lock in its current Entry, Stop-Loss, and TP1/TP2 targets right now and monitor live progress.",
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

        // 4. System Filter Chips + Status Filter Chips + Clear Resolved
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(
                        selected = selectedSystem == null,
                        onClick = { selectedSystem = null },
                        label = { Text("All Systems", style = MaterialTheme.typography.labelSmall) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = ElectricCyanDim,
                            selectedLabelColor = ElectricCyan
                        ),
                        modifier = Modifier.testTag("tracker_sys_chip_ALL")
                    )
                    TradingSystem.entries.forEach { sys ->
                        val col = systemAccentColor(sys)
                        val count = marketSummary.perSystemSummaries[sys.code]?.totalCount ?: 0
                        FilterChip(
                            selected = selectedSystem == sys,
                            onClick = { selectedSystem = if (selectedSystem == sys) null else sys },
                            label = { Text("${sys.shortLabel} ($count)", style = MaterialTheme.typography.labelSmall) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = col.copy(alpha = 0.20f),
                                selectedLabelColor = col
                            ),
                            modifier = Modifier.testTag("tracker_sys_chip_${sys.code}")
                        )
                    }
                }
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
                        OutlinedButton(
                            onClick = { showClearConfirm = true },
                            modifier = Modifier.testTag("tracker_clear_resolved_button")
                        ) {
                            Text("Clear Resolved", style = MaterialTheme.typography.labelSmall)
                        }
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

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            containerColor = TerminalPanel,
            title = {
                Text("Clear All Resolved Trades?", color = TextPrimary)
            },
            text = {
                Text(
                    "This permanently deletes all ${summary.closedCount} resolved trade(s) across ALL 4 systems (S1–S4) and both Crypto & US Stocks, resetting your historical win/loss rates and equity curves. Open trades will stay intact.",
                    color = TextSecondary,
                    style = MaterialTheme.typography.bodySmall
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirm = false
                        onClearResolved()
                    },
                    modifier = Modifier.testTag("tracker_confirm_clear_resolved")
                ) {
                    Text("Delete ${summary.closedCount} Resolved", color = BearishText)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showClearConfirm = false },
                    modifier = Modifier.testTag("tracker_cancel_clear_resolved")
                ) {
                    Text("Cancel", color = TextPrimary)
                }
            }
        )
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
    val isStock = SignalTrackerEngine.isStockSymbol(signal.symbol)
    val statusEnum = SignalTrackStatus.fromCode(signal.status)
    val dirBias = if (signal.direction == TradeBias.LONG_BIAS.name) TradeBias.LONG_BIAS else TradeBias.SHORT_BIAS
    val isLongDir = dirBias == TradeBias.LONG_BIAS
    val tp1HitRunner = isOpen && SignalTrackerEngine.hasHitTp1(isLongDir, signal.target1Price, signal.bestPriceSeen)
    val pnlPct = if (isOpen) signal.unrealizedPnlPct else (signal.realizedPnlPct ?: 0.0)
    val pnlColor = if (pnlPct >= 0.0) BullishText else BearishText

    val (statusBg, statusFg) = when {
        tp1HitRunner -> BullishEmeraldDim to BullishEmerald
        statusEnum == SignalTrackStatus.OPEN -> ElectricCyanDim to ElectricCyan
        statusEnum == SignalTrackStatus.HIT_TP1 || statusEnum == SignalTrackStatus.HIT_TP2 || statusEnum == SignalTrackStatus.HIT_TRAIL_PROFIT -> BullishEmeraldDim to BullishEmerald
        statusEnum == SignalTrackStatus.BREAKEVEN -> CautionAmberDim to CautionAmber
        statusEnum == SignalTrackStatus.HIT_SL -> BearishCrimsonDim to BearishCrimson
        statusEnum == SignalTrackStatus.EXPIRED -> CautionAmberDim to CautionAmber
        else -> NeutralSlateDim to NeutralSlate
    }
    val statusBadgeText = if (tp1HitRunner) "TP1 • RUN TP2" else statusEnum.label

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
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (isStock) StockEquitySky else ElectricCyan)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = signal.symbol,
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary
                )
                Spacer(modifier = Modifier.width(6.dp))
                DecisionBadge(bias = dirBias)
                Spacer(modifier = Modifier.width(5.dp))
                val sysEnum = TradingSystem.fromCode(signal.systemCode)
                val sysCol = systemAccentColor(sysEnum)
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(sysCol.copy(alpha = 0.16f))
                        .border(0.6.dp, sysCol.copy(alpha = 0.50f), RoundedCornerShape(4.dp))
                        .padding(horizontal = 5.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = sysEnum.badgeLabel,
                        style = MonoNumberStyle.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold),
                        color = sysCol,
                        maxLines = 1
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(statusBg)
                        .padding(horizontal = 7.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = statusBadgeText,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = statusFg
                    )
                }
                IconButton(onClick = onDelete) {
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
                    "Entry ${formatCryptoPrice(signal.entryPrice, isStock)} → Now ${formatCryptoPrice(livePrice, isStock)}"
                } else {
                    "Entry ${formatCryptoPrice(signal.entryPrice, isStock)} → Exit ${formatCryptoPrice(signal.exitPrice ?: signal.entryPrice, isStock)}"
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
        // Progress from SL -> Entry -> TP1, or TP1 -> TP2 when runner is active
        if (isOpen && livePrice != null && livePrice > 0.0) {
            val isLong = dirBias == TradeBias.LONG_BIAS
            val progress = if (tp1HitRunner) {
                val tpSpan = kotlin.math.abs(signal.target2Price - signal.target1Price).coerceAtLeast(1e-9)
                val moved = if (isLong) livePrice - signal.target1Price else signal.target1Price - livePrice
                (moved / tpSpan).toFloat().coerceIn(0.05f, 1f)
            } else {
                val totalSpan = if (isLong) {
                    (signal.target1Price - signal.stopLossPrice).coerceAtLeast(1e-9)
                } else {
                    (signal.stopLossPrice - signal.target1Price).coerceAtLeast(1e-9)
                }
                if (isLong) {
                    ((livePrice - signal.stopLossPrice) / totalSpan).toFloat().coerceIn(0.02f, 1f)
                } else {
                    ((signal.stopLossPrice - livePrice) / totalSpan).toFloat().coerceIn(0.02f, 1f)
                }
            }

            if (tp1HitRunner) {
                Text(
                    text = "50% banked at TP1 • Remaining 50% runner chasing TP2",
                    style = MaterialTheme.typography.labelSmall,
                    color = BullishText
                )
                Spacer(modifier = Modifier.height(4.dp))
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
                        .background(if (tp1HitRunner || pnlPct >= 0) BullishEmerald else BearishCrimson)
                )
            }
            Spacer(modifier = Modifier.height(5.dp))
        }

        val slProtectedTag = if (isOpen) {
            val lockedTp1 = if (isLongDir) signal.stopLossPrice >= signal.target1Price * 0.999 else signal.stopLossPrice <= signal.target1Price * 1.001
            val lockedGain = if (isLongDir) signal.stopLossPrice > signal.entryPrice * 1.005 else signal.stopLossPrice < signal.entryPrice * 0.995
            val lockedBe = if (isLongDir) signal.stopLossPrice >= signal.entryPrice else signal.stopLossPrice <= signal.entryPrice
            when {
                lockedTp1 -> " [TP1 LOCKED]"
                lockedGain -> " [TRAIL LOCKED]"
                lockedBe -> " [BE LOCKED]"
                else -> ""
            }
        } else ""

        MetricRow(
            "SL$slProtectedTag / TP1 / TP2",
            "${formatCryptoPrice(signal.stopLossPrice, isStock)} / ${formatCryptoPrice(signal.target1Price, isStock)} / ${formatCryptoPrice(signal.target2Price, isStock)}",
            if (slProtectedTag.isNotEmpty()) BullishText else TextPrimary
        )
        MetricRow(
            "Peak / Worst Price Seen",
            "${formatCryptoPrice(signal.bestPriceSeen, isStock)} / ${formatCryptoPrice(signal.worstPriceSeen, isStock)}"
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
