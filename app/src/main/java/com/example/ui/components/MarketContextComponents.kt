package com.example.ui.components

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Newspaper
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.analysis.CryptoDerivativesSnapshot
import com.example.analysis.EarningsEvent
import com.example.analysis.MacroStatus
import com.example.analysis.NewsHeadline
import com.example.analysis.formatFundingPct
import com.example.analysis.formatMacroCountdown
import com.example.analysis.formatOiChangePct
import com.example.analysis.formatRelativeAge
import com.example.analysis.formatUsdCompact
import com.example.analysis.isSafeWebUrl
import com.example.ui.theme.BearishText
import com.example.ui.theme.BullishText
import com.example.ui.theme.CautionAmber
import com.example.ui.theme.CautionAmberDim
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanDim
import com.example.ui.theme.MonoNumberStyle
import com.example.ui.theme.StockEquitySky
import com.example.ui.theme.SystemScoreOrchid
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalCard
import com.example.ui.theme.TerminalPanel
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

@Composable
fun MacroEventBanner(
    macroStatus: MacroStatus,
    modifier: Modifier = Modifier
) {
    val active = macroStatus.activeEvent
    val next = macroStatus.nextEvent
    if (macroStatus.inPauseWindow && active != null) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(CautionAmberDim)
                .border(1.dp, CautionAmber.copy(alpha = 0.75f), RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .testTag("macro_pause_banner"),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.WarningAmber,
                contentDescription = "Macro event volatility warning",
                tint = CautionAmber,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "MACRO WINDOW (±30m): ${active.label}",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = CautionAmber
                )
                Text(
                    text = "Observe & tag only — strategies keep running unbiased. Expect elevated ${active.type} volatility (${active.note}).",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextPrimary
                )
            }
        }
    } else if (next != null) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(TerminalPanel)
                .border(0.8.dp, TerminalBorder, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .testTag("macro_countdown_strip"),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Default.Event,
                    contentDescription = "Next macro event",
                    tint = ElectricCyan,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Next Macro: ${next.label} (${next.note})",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = formatMacroCountdown(next.timestampMs),
                style = MonoNumberStyle.copy(fontSize = 11.sp, fontWeight = FontWeight.Bold),
                color = ElectricCyan
            )
        }
    }
}

@Composable
fun CryptoDerivativesChipRow(
    snapshot: CryptoDerivativesSnapshot,
    modifier: Modifier = Modifier
) {
    val funding = snapshot.fundingRatePct
    val oiChg = snapshot.oiChange24hPct
    val fundColor = when {
        funding == null -> TextMuted
        funding >= 0.05 -> BearishText
        funding <= -0.05 -> BullishText
        else -> TextSecondary
    }
    val oiColor = when {
        oiChg == null -> TextMuted
        oiChg > 0 -> BullishText
        oiChg < 0 -> BearishText
        else -> TextSecondary
    }
    val crowdLabel = when (snapshot.crowdingFlag) {
        "CROWDED_LONG" -> "CROWDED L"
        "CROWDED_SHORT" -> "CROWDED S"
        else -> null
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(TerminalPanel)
            .border(0.7.dp, TerminalBorder, RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "FR ${formatFundingPct(funding)}",
            style = MonoNumberStyle.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
            color = fundColor
        )
        Text(
            text = "OI 24h ${formatOiChangePct(oiChg)}",
            style = MonoNumberStyle.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
            color = oiColor
        )
        if (crowdLabel != null) {
            Text(
                text = crowdLabel,
                style = MonoNumberStyle.copy(fontSize = 9.5.sp, fontWeight = FontWeight.Bold),
                color = CautionAmber
            )
        } else {
            Text(
                text = snapshot.source,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp),
                color = TextMuted,
                maxLines = 1
            )
        }
    }
}

@Composable
fun MarketNewsContextCard(
    title: String,
    headlines: List<NewsHeadline>,
    earnings: List<EarningsEvent>,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    initiallyExpanded: Boolean = false
) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    val context = LocalContext.current

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(TerminalCard)
            .border(1.dp, TerminalBorder, RoundedCornerShape(14.dp))
            .testTag("market_news_context_card")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .clickable { expanded = !expanded }
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Default.Newspaper,
                    contentDescription = "Market news and events",
                    tint = ElectricCyan,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelLarge,
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val earnTxt = if (earnings.isNotEmpty()) " • ${earnings.size} earnings" else ""
                    Text(
                        text = "${headlines.size} tagged headlines$earnTxt (observe only)",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onRefresh,
                    enabled = !isRefreshing,
                    modifier = Modifier.testTag("refresh_market_context_button")
                ) {
                    if (isRefreshing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = ElectricCyan
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Refresh news and funding context",
                            tint = ElectricCyan,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Collapse news panel" else "Expand news panel",
                    tint = TextSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        if (expanded) {
            HorizontalDivider(color = TerminalBorder, thickness = 0.7.dp)
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (earnings.isNotEmpty()) {
                    Text(
                        text = "UPCOMING EARNINGS",
                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.sp),
                        color = StockEquitySky
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        earnings.take(8).forEach { ev ->
                            val badgeColor = if (ev.affectsOpen) CautionAmber else StockEquitySky
                            Column(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(badgeColor.copy(alpha = 0.12f))
                                    .border(0.7.dp, badgeColor.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                                    .padding(horizontal = 8.dp, vertical = 5.dp)
                            ) {
                                Text(
                                    text = ev.symbol,
                                    style = MonoNumberStyle.copy(fontSize = 11.sp, fontWeight = FontWeight.Bold),
                                    color = badgeColor
                                )
                                Text(
                                    text = ev.utcDate,
                                    style = MonoNumberStyle.copy(fontSize = 9.5.sp),
                                    color = TextSecondary
                                )
                            }
                        }
                    }
                }

                if (headlines.isEmpty()) {
                    Text(
                        text = if (isRefreshing) "Loading free RSS headlines..." else "No headlines loaded yet. Tap refresh above.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextMuted
                    )
                } else {
                    headlines.take(10).forEach { item ->
                        HeadlineItemRow(
                            item = item,
                            onOpen = { url ->
                                if (isSafeWebUrl(url)) {
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun AssetPositioningCard(
    snapshot: CryptoDerivativesSnapshot,
    modifier: Modifier = Modifier
) {
    val fundColor = when {
        snapshot.fundingRatePct == null -> TextMuted
        snapshot.fundingRatePct >= 0.05 -> BearishText
        snapshot.fundingRatePct <= -0.05 -> BullishText
        else -> TextPrimary
    }
    val oiColor = when {
        snapshot.oiChange24hPct == null -> TextMuted
        snapshot.oiChange24hPct > 0 -> BullishText
        snapshot.oiChange24hPct < 0 -> BearishText
        else -> TextPrimary
    }
    val crowdColor = when (snapshot.crowdingFlag) {
        "CROWDED_LONG" -> BearishText
        "CROWDED_SHORT" -> BullishText
        else -> TextSecondary
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(TerminalCard)
            .border(1.dp, TerminalBorder, RoundedCornerShape(14.dp))
            .padding(14.dp)
            .testTag("asset_positioning_card"),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Derivatives Positioning",
                style = MaterialTheme.typography.titleMedium,
                color = TextPrimary
            )
            Text(
                text = snapshot.source,
                style = MaterialTheme.typography.labelSmall,
                color = ElectricCyan
            )
        }
        Spacer(modifier = Modifier.height(2.dp))
        PositioningMetricRow("Funding Rate", formatFundingPct(snapshot.fundingRatePct), fundColor)
        PositioningMetricRow("Open Interest (USD)", formatUsdCompact(snapshot.oiUsd), TextPrimary)
        PositioningMetricRow("OI 24h Change", formatOiChangePct(snapshot.oiChange24hPct), oiColor)
        PositioningMetricRow("Crowding Flag", snapshot.crowdingFlag.replace('_', ' '), crowdColor)
    }
}

@Composable
fun AssetHeadlinesCard(
    symbol: String,
    earnings: EarningsEvent?,
    headlines: List<NewsHeadline>,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(TerminalCard)
            .border(1.dp, TerminalBorder, RoundedCornerShape(14.dp))
            .padding(14.dp)
            .testTag("asset_headlines_card"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "Market Context & News ($symbol)",
            style = MaterialTheme.typography.titleMedium,
            color = TextPrimary
        )
        if (earnings != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(StockEquitySky.copy(alpha = 0.12f))
                    .border(0.7.dp, StockEquitySky.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Next Earnings (${earnings.exchange})",
                    style = MaterialTheme.typography.labelSmall,
                    color = StockEquitySky
                )
                Text(
                    text = earnings.utcDate,
                    style = MonoNumberStyle.copy(fontSize = 11.sp, fontWeight = FontWeight.Bold),
                    color = TextPrimary
                )
            }
        }
        if (headlines.isEmpty()) {
            Text(
                text = "No recent tagged headlines matched $symbol.",
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted
            )
        } else {
            headlines.take(5).forEach { item ->
                HeadlineItemRow(
                    item = item,
                    onOpen = { url ->
                        if (isSafeWebUrl(url)) {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                            }
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun PositioningMetricRow(label: String, value: String, valueColor: Color) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        Text(value, style = MonoNumberStyle.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold), color = valueColor)
    }
}

@Composable
private fun HeadlineItemRow(
    item: NewsHeadline,
    onOpen: (String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(10.dp))
            .background(TerminalPanel)
            .border(
                0.7.dp,
                if (item.affectsOpen) CautionAmber.copy(alpha = 0.55f) else TerminalBorder,
                RoundedCornerShape(10.dp)
            )
            .clickable { onOpen(item.url) }
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                if (item.affectsOpen) {
                    ContextTagPill("OPEN POS", CautionAmber)
                }
                item.tags.take(2).forEach { tg ->
                    ContextTagPill(tg, newsTagColor(tg))
                }
                if (item.tags.isEmpty() && item.symbols.isNotEmpty()) {
                    ContextTagPill(item.symbols.first(), ElectricCyan)
                }
            }
            Spacer(modifier = Modifier.width(6.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                contentDescription = "Open headline link",
                tint = TextMuted,
                modifier = Modifier.size(14.dp)
            )
        }
        Text(
            text = item.title,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
            color = TextPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = "${item.source} • ${formatRelativeAge(item.publishedAtMs)}" +
                if (item.symbols.isNotEmpty()) " • ${item.symbols.joinToString(", ")}" else "",
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
            color = TextMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ContextTagPill(label: String, color: Color) {
    Text(
        text = label,
        style = MonoNumberStyle.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold),
        color = color,
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(color.copy(alpha = 0.14f))
            .border(0.6.dp, color.copy(alpha = 0.45f), RoundedCornerShape(5.dp))
            .padding(horizontal = 5.dp, vertical = 2.dp)
    )
}

private fun newsTagColor(tag: String): Color = when (tag) {
    "SECURITY" -> BearishText
    "MACRO" -> CautionAmber
    "REGULATORY" -> SystemScoreOrchid
    "EARNINGS" -> StockEquitySky
    "EXCHANGE" -> ElectricCyan
    else -> ElectricCyan
}
