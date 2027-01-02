package com.example.ui.screens

import androidx.compose.foundation.Image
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
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.analysis.CoinAnalysisBundle
import com.example.analysis.CrtSetupStatus
import com.example.analysis.CryptoDerivativesSnapshot
import com.example.analysis.MacroCalendar
import com.example.analysis.MacroStatus
import com.example.analysis.MarketScannerEngine
import com.example.analysis.NewsHeadline
import com.example.analysis.ScannerSortBy
import com.example.analysis.TradeBias
import com.example.analysis.WickSetupStatus
import com.example.analysis.WickZoneType
import com.example.ui.components.CryptoDerivativesChipRow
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

@Composable
fun DashboardScreen(
    bundles: List<CoinAnalysisBundle>,
    liveStatus: LiveMarketStatus,
    isComputing: Boolean,
    alertsEnabled: Boolean = true,
    alertIntervalMinutes: Int = 30,
    hasNotificationPermission: Boolean = true,
    macroStatus: MacroStatus = remember { MacroCalendar.evaluate() },
    derivativesMap: Map<String, CryptoDerivativesSnapshot> = emptyMap(),
    newsHeadlines: List<NewsHeadline> = emptyList(),
    isRefreshingContext: Boolean = false,
    onRefreshContext: () -> Unit = {},
    onRequestNotificationPermission: () -> Unit = {},
    onRefreshLive: () -> Unit,
    onSelectCoin: (String) -> Unit
) {
    var scannerMode by remember { mutableStateOf(false) }
    var scannerSort by remember { mutableStateOf(ScannerSortBy.SETUP_READINESS) }

    val displayedList = remember(bundles, scannerMode, scannerSort) {
        if (scannerMode) {
            MarketScannerEngine.rank(bundles, scannerSort)
        } else {
            // Automatically flush active LONG BIAS / SHORT BIAS signals to the top
            val active = bundles
                .filter { it.decision.bias != TradeBias.WAIT }
                .sortedByDescending { it.decision.supportingProbabilityPct }
            val waiting = bundles.filter { it.decision.bias == TradeBias.WAIT }
            active + waiting
        }
    }
    val topReadyBundle = remember(bundles) {
        MarketScannerEngine.rank(bundles, ScannerSortBy.SETUP_READINESS).firstOrNull { it.currentPrice > 0.0 }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBg),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Hero Header Banner
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(TerminalPanel)
                    .border(1.dp, TerminalBorder, RoundedCornerShape(16.dp))
            ) {
                Image(
                    painter = painterResource(id = R.drawable.img_terminal_banner),
                    contentDescription = "Quantitative workstation background art",
                    modifier = Modifier
                        .matchParentSize()
                        .alpha(0.28f),
                    contentScale = ContentScale.Crop
                )
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(
                            Brush.horizontalGradient(
                                listOf(ObsidianBg.copy(alpha = 0.85f), ObsidianBg.copy(alpha = 0.50f))
                            )
                        )
                )
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "CRYPTO TERMINAL",
                                style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.4.sp),
                                color = ElectricCyan
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Crypto Signal Desk",
                                style = MaterialTheme.typography.headlineSmall,
                                color = TextPrimary
                            )
                        }
                        Button(
                            onClick = onRefreshLive,
                            enabled = !liveStatus.isRefreshing,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ElectricCyan,
                                contentColor = ObsidianBg
                            ),
                            modifier = Modifier.testTag("refresh_market_button")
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
                                    contentDescription = "Refresh Market Data",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Sync Live", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val intervalLabel = when {
                            alertIntervalMinutes >= 60 -> "${alertIntervalMinutes / 60}h"
                            else -> "${alertIntervalMinutes}m"
                        }
                        Text(
                            text = "Source: ${liveStatus.exchange} • Updated: ${formatUtcTimestamp(liveStatus.lastSuccessMs)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (liveStatus.isError) CautionAmber else TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (alertsEnabled) "Scan $intervalLabel" else "Alerts Off",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (alertsEnabled && hasNotificationPermission) ElectricCyan else CautionAmber
                        )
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

        // Collapsible Free RSS News Context Feed
        item {
            MarketNewsContextCard(
                title = "Crypto & Macro News Context",
                headlines = newsHeadlines,
                earnings = emptyList(),
                isRefreshing = isRefreshingContext,
                onRefresh = onRefreshContext
            )
        }

        // Notification permission prompt (only visible if alerts enabled but phone permission not granted)
        if (alertsEnabled && !hasNotificationPermission) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(ElectricCyanDim.copy(alpha = 0.55f))
                        .border(1.dp, ElectricCyan.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.NotificationsActive,
                        contentDescription = null,
                        tint = ElectricCyan,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Turn on phone notifications to get alerted on LONG/SHORT setups even when closed.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = onRequestNotificationPermission,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ElectricCyan,
                            contentColor = ObsidianBg
                        ),
                        modifier = Modifier.testTag("enable_notifications_banner_button")
                    ) {
                        Text("Allow", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }

        // Top Setup / Closest to Trade Spotlight
        if (topReadyBundle != null) {
            item {
                val activeSignal = topReadyBundle.decision.bias != TradeBias.WAIT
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
                        .clickable { onSelectCoin(topReadyBundle.symbol) }
                        .testTag("top_setup_spotlight")
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (activeSignal) {
                                "ACTIVE SIGNAL: ${topReadyBundle.symbol} (${topReadyBundle.decision.bias.label})"
                            } else {
                                "CLOSEST TO TRADE: ${topReadyBundle.symbol} • ${topReadyBundle.decision.setupReadinessPct}% Ready"
                            },
                            style = MaterialTheme.typography.labelLarge,
                            color = if (activeSignal) BullishText else ElectricCyan
                        )
                        Text(
                            text = topReadyBundle.decision.nextTriggerSummary,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = formatCryptoPrice(topReadyBundle.currentPrice),
                        style = MonoNumberStyle.copy(fontSize = 13.sp, fontWeight = FontWeight.Bold),
                        color = TextPrimary
                    )
                }
            }
        }

        // Overview vs Market Scanner Toggle
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = !scannerMode,
                    onClick = { scannerMode = false },
                    label = { Text("Crypto Overview (${bundles.size})") },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.TrendingUp, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = ElectricCyanDim,
                        selectedLabelColor = ElectricCyan
                    ),
                    modifier = Modifier.testTag("mode_overview_chip")
                )
                FilterChip(
                    selected = scannerMode,
                    onClick = { scannerMode = true },
                    label = { Text("Market Scanner") },
                    leadingIcon = { Icon(Icons.Default.FilterList, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = ElectricCyanDim,
                        selectedLabelColor = ElectricCyan
                    ),
                    modifier = Modifier.testTag("mode_scanner_chip")
                )
                if (isComputing) {
                    Spacer(modifier = Modifier.weight(1f))
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = ElectricCyan)
                }
            }

            if (scannerMode) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ScannerSortBy.entries.forEach { sortOption ->
                        FilterChip(
                            selected = scannerSort == sortOption,
                            onClick = { scannerSort = sortOption },
                            label = { Text(sortOption.label, style = MaterialTheme.typography.labelSmall) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = BullishEmerald.copy(alpha = 0.16f),
                                selectedLabelColor = BullishText
                            )
                        )
                    }
                }
            }
        }

        // Analytical Disclaimer Banner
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
                        text = "Loading bundled 4H historical datasets... Tap 'Sync Live' anytime for fresh 15m, 1H, and 4H candles.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextPrimary
                    )
                }
            }
        }

        // Coin Cards (Compact Terminal Rows)
        itemsIndexed(displayedList, key = { _, item -> item.symbol }) { idx, bundle ->
            CoinTerminalCard(
                rank = if (scannerMode) idx + 1 else null,
                bundle = bundle,
                derivatives = derivativesMap[bundle.symbol],
                onClick = { onSelectCoin(bundle.symbol) }
            )
        }

        item {
            Text(
                text = "Analytical decision-support tool only. Probabilities reflect historical quantitative models and do not execute trades.",
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted,
                modifier = Modifier.padding(vertical = 8.dp)
            )
        }
    }
}

@Composable
private fun CoinTerminalCard(
    rank: Int?,
    bundle: CoinAnalysisBundle,
    derivatives: CryptoDerivativesSnapshot? = null,
    onClick: () -> Unit
) {
    val f24 = bundle.probabilities.primary24h
    val insufficient = f24 == null || f24.insufficientData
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
            .testTag("coin_card_${bundle.symbol}")
            .padding(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (rank != null) {
                    Text(
                        text = "#$rank",
                        style = MonoNumberStyle.copy(fontSize = 13.sp, fontWeight = FontWeight.Bold),
                        color = ElectricCyan,
                        modifier = Modifier.padding(end = 8.dp)
                    )
                }
                Column {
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
                            color = TextMuted
                        )
                    }
                    Text(
                        text = bundle.exchangeSource,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (bundle.isLivePrice) BullishText else TextMuted
                    )
                }
            }

            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = formatCryptoPrice(bundle.currentPrice),
                    style = MonoNumberStyle.copy(fontSize = 16.sp, fontWeight = FontWeight.Bold),
                    color = TextPrimary
                )
                bundle.priceChange24hPct?.let { chg ->
                    Text(
                        text = "24h ${formatSignedPct(chg)}",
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
                insufficientData = insufficient && bundle.decision.bias == TradeBias.WAIT && bundle.currentPrice <= 0.0
            )
        }

        if (derivatives != null) {
            Spacer(modifier = Modifier.height(8.dp))
            CryptoDerivativesChipRow(snapshot = derivatives)
        }

        if (f24 != null) {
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
                    text = "24h Exp: ${formatSignedPct(f24.expectedReturnPct)} (Med ${formatSignedPct(f24.medianReturnPct)})",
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = bundle.decision.nextTriggerSummary,
                    style = MaterialTheme.typography.labelSmall,
                    color = TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                bundle.archiveComparison?.let { arc ->
                    Spacer(modifier = Modifier.width(6.dp))
                    val arcBias = if (arc.probUp24hPct >= arc.probDown24hPct) {
                        "9Y: ${"%.0f".format(arc.probUp24hPct)}% UP"
                    } else {
                        "9Y: ${"%.0f".format(arc.probDown24hPct)}% DN"
                    }
                    Text(
                        text = arcBias,
                        style = MonoNumberStyle.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                        color = if (arc.probUp24hPct >= arc.probDown24hPct) BullishText else BearishText
                    )
                }
            }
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
                val zoneStr = " • ${formatCryptoPrice(az.zoneLow)}–${formatCryptoPrice(az.zoneHigh)}"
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
                text = "INSUFFICIENT DATA — Sync live data or wait for bundled history indexing.",
                style = MaterialTheme.typography.labelSmall,
                color = CautionAmber
            )
        }
    }
}
