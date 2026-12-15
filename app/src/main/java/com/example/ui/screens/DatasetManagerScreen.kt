package com.example.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.DatasetMetaEntity
import com.example.data.model.DatasetHealthReport
import com.example.data.model.PairDataReadiness
import com.example.ui.components.HealthStateChip
import com.example.ui.components.formatUtcTimestamp
import com.example.ui.theme.BullishText
import com.example.ui.theme.CautionAmber
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.MonoNumberStyle
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

@Composable
fun DatasetManagerScreen(
    healthReport: DatasetHealthReport?,
    datasetMetas: List<DatasetMetaEntity>,
    isSeedingBundled: Boolean,
    isRefreshingLive: Boolean,
    onRefreshLive: () -> Unit
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBg),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.CheckCircle, contentDescription = null, tint = BullishText, modifier = Modifier.size(20.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Dataset Health & Coverage", style = MaterialTheme.typography.headlineSmall, color = TextPrimary)
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    "Multi-year Binance 4H historical datasets for all 8 pairs are bundled directly into the app. Sync Live fetches fresh 15m, 1H, and 4H candles without overwriting your historical archive.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
                Spacer(modifier = Modifier.height(10.dp))
                if (isSeedingBundled) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = ElectricCyan)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Validating & indexing bundled 4H CSV datasets...", style = MaterialTheme.typography.bodySmall, color = ElectricCyan)
                    }
                } else {
                    Button(
                        onClick = onRefreshLive,
                        enabled = !isRefreshingLive,
                        colors = ButtonDefaults.buttonColors(containerColor = ElectricCyan, contentColor = ObsidianBg),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("datasets_sync_live_button")
                    ) {
                        if (isRefreshingLive) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = ObsidianBg)
                        } else {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Sync Live 15m / 1H / 4H Candles", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }

        healthReport?.let { report ->
            item {
                SectionCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Pair Readiness Matrix", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                        Text(
                            "${report.totalCandlesStored} candles",
                            style = MonoNumberStyle.copy(fontSize = 12.sp),
                            color = ElectricCyan
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Pair", style = MaterialTheme.typography.labelSmall, color = TextMuted, modifier = Modifier.weight(1.2f))
                        Text("15m", style = MaterialTheme.typography.labelSmall, color = TextMuted, modifier = Modifier.weight(1f))
                        Text("1H", style = MaterialTheme.typography.labelSmall, color = TextMuted, modifier = Modifier.weight(1f))
                        Text("4H", style = MaterialTheme.typography.labelSmall, color = TextMuted, modifier = Modifier.weight(1f))
                        Text("Status", style = MaterialTheme.typography.labelSmall, color = TextMuted, modifier = Modifier.weight(0.9f))
                    }
                    HorizontalDivider(color = TerminalBorder, modifier = Modifier.padding(vertical = 6.dp))
                    report.rows.forEach { row ->
                        Column(modifier = Modifier.padding(vertical = 5.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    row.symbol.removeSuffix("USDT"),
                                    style = MonoNumberStyle.copy(fontSize = 12.sp, fontWeight = FontWeight.Bold),
                                    color = TextPrimary,
                                    modifier = Modifier.weight(1.2f)
                                )
                                Box(modifier = Modifier.weight(1f)) { HealthStateChip(row.status15m) }
                                Box(modifier = Modifier.weight(1f)) { HealthStateChip(row.status1h) }
                                Box(modifier = Modifier.weight(1f)) { HealthStateChip(row.status4h) }
                                val statusColor = when (row.readiness) {
                                    PairDataReadiness.READY -> BullishText
                                    PairDataReadiness.PARTIAL -> CautionAmber
                                    PairDataReadiness.MISSING -> TextMuted
                                }
                                Text(
                                    row.readiness.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = statusColor,
                                    modifier = Modifier.weight(0.9f)
                                )
                            }
                            Text(
                                "Candles: 15m=${row.candles15m} | 1H=${row.candles1h} | 4H=${row.candles4h}",
                                style = MaterialTheme.typography.labelSmall,
                                color = TextMuted
                            )
                            if (row.mixedExchangeWarning) {
                                Text(
                                    "Provenance: ${row.exchangesDetected.joinToString(" + ")}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = CautionAmber
                                )
                            }
                        }
                        HorizontalDivider(color = TerminalBorder.copy(alpha = 0.4f), thickness = 0.5.dp)
                    }
                }
            }
        }

        if (datasetMetas.isNotEmpty()) {
            item {
                Text(
                    "Bundled 4H Historical Datasets (${datasetMetas.size})",
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary
                )
            }
            items(datasetMetas, key = { "${it.symbol}_${it.timeframeCode}_${it.exchange}" }) { meta ->
                SectionCard {
                    Text(
                        "${meta.symbol} • ${meta.timeframeCode} (${meta.exchange})",
                        style = MaterialTheme.typography.titleSmall,
                        color = ElectricCyan
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    MetricRow("Validated Candles", "${meta.candleCount} (${"%.1f".format(meta.coveragePct)}% cov)")
                    MetricRow("Duplicates / Gaps", "${meta.duplicateCount} dup / ${meta.missingCandleCount} missing")
                    MetricRow("Invalid OHLC", "${meta.invalidOhlcCount}")
                    MetricRow("Earliest UTC", formatUtcTimestamp(meta.earliestTimestampMs))
                    MetricRow("Latest UTC", formatUtcTimestamp(meta.latestTimestampMs))
                }
            }
        }
    }
}
