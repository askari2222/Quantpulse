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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CandlestickChart
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.analysis.CoinAnalysisBundle
import com.example.analysis.CrtSetupStatus
import com.example.analysis.EarningsEvent
import com.example.analysis.MacroCalendar
import com.example.analysis.MacroStatus
import com.example.analysis.MarketScannerEngine
import com.example.analysis.NewsHeadline
import com.example.analysis.ScannerSortBy
import com.example.analysis.TradeBias
import com.example.analysis.WickSetupStatus
import com.example.analysis.WickZoneType
import com.example.ui.components.DecisionBadge
import com.example.ui.components.MacroEventBanner
import com.example.ui.components.MarketNewsContextCard
import com.example.ui.components.ProbabilityBreakdownBar
import com.example.ui.components.TrendChip
import com.example.ui.components.formatCryptoPrice
import com.example.ui.components.formatSignedPct
import com.example.ui.components.formatUtcTimestamp
import com.example.ui.theme.BearishText
import com.example.ui.theme.BullishEmerald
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
import com.example.ui.viewmodel.LiveMarketStatus
import java.util.Calendar
import java.util.TimeZone

private enum class StockFilterMode(val label: String) {
    ALL("All"),
    ACTIVE("Signals"),
    NEAR_ZONE("Near Wick Zone"),
    READY("Ready 70%+")
}

@Composable
fun StocksScreen(
    bundles: List<CoinAnalysisBundle>,
    liveStatus: LiveMarketStatus,
    isComputing: Boolean,
    macroStatus: MacroStatus = remember { MacroCalendar.evaluate() },
    newsHeadlines: List<NewsHeadline> = emptyList(),
    upcomingEarnings: List<EarningsEvent> = emptyList(),
    isRefreshingContext: Boolean = false,
    onRefreshContext: () -> Unit = {},
    onRefreshStocks: () -> Unit,
    onSelectStock: (String) -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    var filterMode by remember { mutableStateOf(StockFilterMode.ALL) }
    var sortBy by remember { mutableStateOf(ScannerSortBy.SETUP_READINESS) }

    val sessionInfo = remember { currentUsMarketSessionInfo() }
    val activeSignalsCount = remember(bundles) { bundles.count { it.decision.bias != TradeBias.WAIT } }
    val nearZoneCount = remember(bundles) {
        bundles.count { b ->
            val st = b.wickSetup?.status
            st != null && st != WickSetupStatus.NO_SETUP
        }
    }

    val topStock = remember(bundles) {
        bundles.filter { it.currentPrice > 0.0 }
            .sortedWith(
                compareByDescending<CoinAnalysisBundle> { it.decision.bias != TradeBias.WAIT }
                    .thenByDescending { it.decision.setupReadinessPct }
                    .thenByDescending { it.decision.supportingProbabilityPct }
            )
            .firstOrNull()
    }

    val filteredSorted = remember(bundles, searchQuery, filterMode, sortBy) {
        val q = searchQuery.trim().uppercase()
        val base = bundles.filter { b ->
            val matchesQuery = q.isEmpty() ||
                b.symbol.contains(q, ignoreCase = true) ||
                b.displayName.contains(q, ignoreCase = true)
            val matchesFilter = when (filterMode) {
                StockFilterMode.ALL -> true
                StockFilterMode.ACTIVE -> b.decision.bias != TradeBias.WAIT
                StockFilterMode.NEAR_ZONE -> {
                    val st = b.wickSetup?.status
                    st != null && st != WickSetupStatus.NO_SETUP
                }
                StockFilterMode.READY -> b.decision.setupReadinessPct >= 70 || b.decision.bias != TradeBias.WAIT
            }
            matchesQuery && matchesFilter
        }
        val ranked = MarketScannerEngine.rank(base, sortBy)
        // Always float active LONG BIAS / SHORT BIAS to the top
        val active = ranked.filter { it.decision.bias != TradeBias.WAIT }
        val rest = ranked.filter { it.decision.bias == TradeBias.WAIT }
        active + rest
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBg),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header Banner
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(
                        Brush.horizontalGradient(
                            listOf(TerminalPanel, TerminalCard)
                        )
                    )
                    .border(1.dp, TerminalBorder, RoundedCornerShape(16.dp))
                    .padding(16.dp)
            ) {
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.CandlestickChart,
                                    contentDescription = null,
                                    tint = ElectricCyan,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "US EQUITIES • WICK CLUSTER DESK",
                                    style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp),
                                    color = ElectricCyan
                                )
                            }
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "US Stocks (${bundles.size})",
                                style = MaterialTheme.typography.headlineSmall,
                                color = TextPrimary
                            )
                        }
                        Button(
                            onClick = onRefreshStocks,
                            enabled = !liveStatus.isRefreshing,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ElectricCyan,
                                contentColor = ObsidianBg
                            ),
                            modifier = Modifier.testTag("refresh_stocks_button")
                        ) {
                            if (liveStatus.isRefreshing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = ObsidianBg
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = "Refresh US Stocks",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Sync Stocks", style = MaterialTheme.typography.labelLarge)
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${sessionInfo.first} • Updated: ${formatUtcTimestamp(liveStatus.lastSuccessMs)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = sessionInfo.second,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (isComputing) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = ElectricCyan)
                        }
                    }
                    Text(
                        text = liveStatus.statusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (liveStatus.isError) CautionAmber else TextMuted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Macro Event Warning / Countdown (observe & tag only)
        item {
            MacroEventBanner(macroStatus = macroStatus)
        }

        // Collapsible US Earnings & News Context Panel
        item {
            MarketNewsContextCard(
                title = "Earnings & Equities News",
                headlines = newsHeadlines,
                earnings = upcomingEarnings,
                isRefreshing = isRefreshingContext,
                onRefresh = onRefreshContext
            )
        }

        // Top Equity Spotlight
        if (topStock != null) {
            item {
                val activeSignal = topStock.decision.bias != TradeBias.WAIT
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (activeSignal) BullishEmerald.copy(alpha = 0.14f) else ElectricCyanDim.copy(alpha = 0.45f))
                        .border(
                            1.dp,
                            if (activeSignal) BullishEmerald.copy(alpha = 0.55f) else ElectricCyan.copy(alpha = 0.45f),
                            RoundedCornerShape(12.dp)
                        )
                        .clickable { onSelectStock(topStock.symbol) }
                        .testTag("top_stock_spotlight")
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (activeSignal) {
                                "ACTIVE STOCK SIGNAL: ${topStock.symbol} (${topStock.decision.bias.label})"
                            } else {
                                "CLOSEST STOCK SETUP: ${topStock.symbol} • ${topStock.decision.setupReadinessPct}% Ready"
                            },
                            style = MaterialTheme.typography.labelLarge,
                            color = if (activeSignal) BullishText else ElectricCyan
                        )
                        Text(
                            text = topStock.decision.nextTriggerSummary,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = formatCryptoPrice(topStock.currentPrice, isStock = true),
                        style = MonoNumberStyle.copy(fontSize = 13.sp, fontWeight = FontWeight.Bold),
                        color = TextPrimary
                    )
                }
            }
        }

        // Search + Filter Chips
        item {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search ticker or company (e.g. NVDA, TSLA, PLTR)...", style = MaterialTheme.typography.bodySmall) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = TextMuted, modifier = Modifier.size(18.dp)) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Default.Clear, contentDescription = "Clear search", tint = TextMuted, modifier = Modifier.size(18.dp))
                        }
                    }
                },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = ElectricCyan,
                    unfocusedBorderColor = TerminalBorder,
                    focusedContainerColor = TerminalPanel,
                    unfocusedContainerColor = TerminalPanel
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("stocks_search_input")
            )

            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                StockFilterMode.entries.forEach { mode ->
                    val label = when (mode) {
                        StockFilterMode.ALL -> "All (${bundles.size})"
                        StockFilterMode.ACTIVE -> "Signals ($activeSignalsCount)"
                        StockFilterMode.NEAR_ZONE -> "Wick Zones ($nearZoneCount)"
                        StockFilterMode.READY -> "Ready 70%+"
                    }
                    FilterChip(
                        selected = filterMode == mode,
                        onClick = { filterMode = mode },
                        label = { Text(label, style = MaterialTheme.typography.labelSmall) },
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
                listOf(
                    ScannerSortBy.SETUP_READINESS,
                    ScannerSortBy.BULLISH_PROB,
                    ScannerSortBy.BEARISH_PROB,
                    ScannerSortBy.TREND_STRENGTH,
                    ScannerSortBy.BEST_RR
                ).forEach { sOpt ->
                    FilterChip(
                        selected = sortBy == sOpt,
                        onClick = { sortBy = sOpt },
                        label = { Text("Sort: ${sOpt.label}", style = MaterialTheme.typography.labelSmall) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = BullishEmerald.copy(alpha = 0.16f),
                            selectedLabelColor = BullishText
                        )
                    )
                }
            }
        }

        if (bundles.all { it.currentPrice <= 0.0 }) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(CautionAmberDim)
                        .border(1.dp, CautionAmber.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.WarningAmber, contentDescription = null, tint = CautionAmber)
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = if (liveStatus.isRefreshing) {
                            "Syncing 15m / 1H / 4H Yahoo Finance candles for your US stocks..."
                        } else {
                            "Tap 'Sync Stocks' above to download 15m, 1H, and 4H candles for your 29 US stocks."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = TextPrimary
                    )
                }
            }
        } else if (filteredSorted.isEmpty()) {
            item {
                SectionCard {
                    Text("No stocks match that filter.", style = MaterialTheme.typography.titleSmall, color = TextPrimary)
                    Text(
                        "Try switching back to 'All' or clearing your search.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
            }
        }

        itemsIndexed(filteredSorted, key = { _, item -> item.symbol }) { _, bundle ->
            StockSignalCard(
                bundle = bundle,
                onClick = { onSelectStock(bundle.symbol) }
            )
        }

        item {
            Text(
                text = "Uses Wick Cluster Sweep & Reclaim + Anti-U-Turn Break-Even/Profit Lock across Yahoo Finance 15m/1H/4H regular-session bars. Pre-IPO or delisted tickers without public feeds will show offline until listed.",
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted,
                modifier = Modifier.padding(vertical = 8.dp)
            )
        }
    }
}

@Composable
private fun StockSignalCard(
    bundle: CoinAnalysisBundle,
    onClick: () -> Unit
) {
    val f24 = bundle.probabilities.primary24h ?: bundle.probabilities.primary4h
    val priceColor = when {
        bundle.priceChange24hPct == null -> TextPrimary
        bundle.priceChange24hPct >= 0 -> BullishText
        else -> BearishText
    }
    val isActiveSignal = bundle.decision.bias != TradeBias.WAIT
    val cardBorderColor = if (isActiveSignal) ElectricCyan else TerminalBorder
    val cardBorderWidth = if (isActiveSignal) 1.5.dp else 1.dp

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(TerminalCard)
            .border(cardBorderWidth, cardBorderColor, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .testTag("stock_card_${bundle.symbol}")
            .padding(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = bundle.symbol,
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = bundle.displayName,
                        style = MaterialTheme.typography.bodySmall,
                        color = TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = bundle.exchangeSource,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (bundle.isLivePrice) BullishText else TextMuted
                )
            }

            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = formatCryptoPrice(bundle.currentPrice, isStock = true),
                    style = MonoNumberStyle.copy(fontSize = 16.sp, fontWeight = FontWeight.Bold),
                    color = TextPrimary
                )
                bundle.priceChange24hPct?.let { chg ->
                    Text(
                        text = "Sess ${formatSignedPct(chg)}",
                        style = MonoNumberStyle.copy(fontSize = 11.sp),
                        color = priceColor
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        HorizontalDivider(color = TerminalBorder, thickness = 0.7.dp)
        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TrendChip(bundle.mtf.trend4h, "4H ")
                TrendChip(bundle.mtf.trend1h, "1H ")
                TrendChip(bundle.mtf.trend15m, "15m ")
            }
            DecisionBadge(
                bias = bundle.decision.bias,
                insufficientData = bundle.currentPrice <= 0.0
            )
        }

        if (f24 != null && bundle.currentPrice > 0.0) {
            Spacer(modifier = Modifier.height(10.dp))
            ProbabilityBreakdownBar(
                probUp = f24.probUpPct,
                probSideways = f24.probSidewaysPct,
                probDown = f24.probDownPct
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "${f24.horizonHours}h Exp: ${formatSignedPct(f24.expectedReturnPct)} (Med ${formatSignedPct(f24.medianReturnPct)})",
                    style = MonoNumberStyle.copy(fontSize = 11.sp),
                    color = TextSecondary
                )
                Text(
                    text = "Ready ${bundle.decision.setupReadinessPct}% • MTF ${bundle.mtf.alignmentScore}%",
                    style = MonoNumberStyle.copy(fontSize = 11.sp),
                    color = if (bundle.decision.setupReadinessPct >= 75) BullishText else ElectricCyan
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = bundle.decision.nextTriggerSummary,
                style = MaterialTheme.typography.labelSmall,
                color = TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            bundle.wickSetup?.takeIf {
                it.status != WickSetupStatus.NO_SETUP && it.activeZone != null
            }?.let { wick ->
                val az = wick.activeZone!!
                Spacer(modifier = Modifier.height(6.dp))
                val isDemand = az.type == WickZoneType.DEMAND
                val wickColor = when (wick.status) {
                    WickSetupStatus.BUY_SIGNAL -> BullishText
                    WickSetupStatus.SELL_SIGNAL -> BearishText
                    WickSetupStatus.SWEEPING_ZONE, WickSetupStatus.IN_ZONE -> ElectricCyan
                    WickSetupStatus.APPROACHING_ZONE -> CautionAmber
                    WickSetupStatus.NO_SETUP -> TextMuted
                }
                val sideShort = if (isDemand) "DEMAND" else "SUPPLY"
                val zoneStr = " • ${formatCryptoPrice(az.zoneLow, isStock = true)}–${formatCryptoPrice(az.zoneHigh, isStock = true)}"
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(wickColor.copy(alpha = 0.12f))
                        .border(0.7.dp, wickColor.copy(alpha = 0.38f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "WICK $sideShort (${az.wickCount}w) • ${wick.status.code}",
                        style = MonoNumberStyle.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                        color = wickColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = zoneStr,
                        style = MonoNumberStyle.copy(fontSize = 10.sp),
                        color = TextSecondary,
                        maxLines = 1
                    )
                }
            }
            bundle.crtSetup?.takeIf {
                it.isBullishActiveSweep || it.isBearishActiveSweep
            }?.let { crt ->
                Spacer(modifier = Modifier.height(4.dp))
                val crtColor = when (crt.status) {
                    CrtSetupStatus.CONFIRMED_BULLISH -> BullishText
                    CrtSetupStatus.CONFIRMED_BEARISH -> BearishText
                    else -> ElectricCyan
                }
                val ltfTags = listOfNotNull(
                    "FVG".takeIf { crt.hasFvgConfirmation },
                    "MSS".takeIf { crt.hasMssConfirmation }
                ).joinToString("+").ifEmpty { "AWAIT LTF" }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(crtColor.copy(alpha = 0.11f))
                        .border(0.7.dp, crtColor.copy(alpha = 0.36f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "CRT ${crt.anchorTimeframeCode} • ${crt.status.code}",
                        style = MonoNumberStyle.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                        color = crtColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = ltfTags,
                        style = MonoNumberStyle.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                        color = TextSecondary,
                        maxLines = 1
                    )
                }
            }
            val activeSys = bundle.systemEvaluations.filter { it.bias != TradeBias.WAIT }
            if (activeSys.isNotEmpty()) {
                Spacer(modifier = Modifier.height(4.dp))
                val tags = activeSys.joinToString(" • ") { ev ->
                    val arrow = if (ev.bias == TradeBias.LONG_BIAS) "↑" else "↓"
                    "${ev.system.shortLabel.substringBefore(" ")}$arrow"
                }
                val isBullMaj = activeSys.count { it.bias == TradeBias.LONG_BIAS } >= activeSys.count { it.bias == TradeBias.SHORT_BIAS }
                val badgeCol = if (isBullMaj) BullishText else BearishText
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(badgeCol.copy(alpha = 0.12f))
                        .border(0.7.dp, badgeCol.copy(alpha = 0.40f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${activeSys.size}/4 SYS ACTIVE",
                        style = MonoNumberStyle.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                        color = badgeCol
                    )
                    Text(
                        text = tags,
                        style = MonoNumberStyle.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                        color = TextPrimary
                    )
                }
            }
        } else {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "No live equity feed yet — tap Sync Stocks or check ticker symbol on Yahoo Finance.",
                style = MaterialTheme.typography.labelSmall,
                color = CautionAmber
            )
        }
    }
}

private fun currentUsMarketSessionInfo(): Pair<String, androidx.compose.ui.graphics.Color> {
    val cal = Calendar.getInstance(TimeZone.getTimeZone("America/New_York"))
    val dow = cal.get(Calendar.DAY_OF_WEEK)
    if (dow == Calendar.SATURDAY || dow == Calendar.SUNDAY) {
        return "US Market: Weekend Closed" to TextSecondary
    }
    val mins = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
    return when {
        mins in (9 * 60 + 30) until (16 * 60) -> "US Market: Regular Session Open" to BullishText
        mins in (4 * 60) until (9 * 60 + 30) -> "US Market: Pre-Market" to CautionAmber
        mins in (16 * 60) until (20 * 60) -> "US Market: After-Hours" to CautionAmber
        else -> "US Market: Closed" to TextSecondary
    }
}
