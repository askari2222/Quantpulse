package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.config.ProbabilityModelType
import com.example.config.WorkstationSettings
import com.example.notifications.BackgroundScanStatus
import com.example.ui.components.formatUtcTimestamp
import com.example.ui.theme.BullishText
import com.example.ui.theme.CautionAmber
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanDim
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

@Composable
fun SettingsScreen(
    settings: WorkstationSettings,
    hasNotificationPermission: Boolean = true,
    backgroundScanStatus: BackgroundScanStatus = BackgroundScanStatus(),
    onUpdateSettings: ((WorkstationSettings) -> WorkstationSettings) -> Unit,
    onRequestNotificationPermission: () -> Unit = {},
    onOpenNotificationSettings: () -> Unit = {},
    onSendTestAlert: () -> Boolean = { false },
    onTriggerBackgroundScan: () -> Unit = {}
) {
    var newPairInput by remember { mutableStateOf("") }
    var exchangeUrlInput by remember(settings.exchangeBaseUrl) { mutableStateOf(settings.exchangeBaseUrl) }
    var alertFeedback by remember { mutableStateOf<String?>(null) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBg),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Background Signal Alerts", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                        Text(
                            "Auto-refresh market candles periodically and push a phone notification whenever any coin flips to LONG BIAS or SHORT BIAS.",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Switch(
                        checked = settings.backgroundMonitorEnabled,
                        onCheckedChange = { enabled ->
                            onUpdateSettings { it.copy(backgroundMonitorEnabled = enabled) }
                        },
                        modifier = Modifier.testTag("bg_monitor_switch")
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))
                Text("Check Frequency (Android WorkManager minimum is 15m)", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(15 to "15m", 30 to "30m", 60 to "1H", 240 to "4H").forEach { (mins, label) ->
                        FilterChip(
                            selected = settings.backgroundIntervalMinutes == mins,
                            onClick = { onUpdateSettings { it.copy(backgroundIntervalMinutes = mins) } },
                            label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ElectricCyanDim,
                                selectedLabelColor = ElectricCyan
                            ),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = if (hasNotificationPermission) {
                        "Notifications: Permitted • Channel active"
                    } else {
                        "Notifications: Blocked / Not granted yet"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (hasNotificationPermission) BullishText else CautionAmber
                )
                Text(
                    text = "Last background scan: ${formatUtcTimestamp(backgroundScanStatus.lastScanMs)} • ${backgroundScanStatus.summary}",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextMuted
                )

                if (!hasNotificationPermission) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onRequestNotificationPermission,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ElectricCyan,
                                contentColor = ObsidianBg
                            ),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Allow Alerts")
                        }
                        OutlinedButton(
                            onClick = onOpenNotificationSettings,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Phone Settings")
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val ok = onSendTestAlert()
                            alertFeedback = if (ok) {
                                "Test notification sent! Check your status bar."
                            } else {
                                "Notification permission is needed first — tap Allow Alerts."
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("test_alert_button")
                    ) {
                        Text("Test Alert")
                    }
                    Button(
                        onClick = {
                            onTriggerBackgroundScan()
                            alertFeedback = "Background refresh & signal scan triggered."
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ElectricCyan,
                            contentColor = ObsidianBg
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("scan_now_button")
                    ) {
                        Text("Scan Now")
                    }
                }

                alertFeedback?.let { msg ->
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.labelSmall,
                        color = ElectricCyan
                    )
                }
            }
        }

        item {
            SectionCard {
                Text("Quantitative Model Selection", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                Text(
                    "Choose the probability estimation model used across all horizons (chronologically validated, zero lookahead).",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
                Spacer(modifier = Modifier.height(8.dp))
                ProbabilityModelType.entries.forEach { model ->
                    FilterChip(
                        selected = settings.probabilityModelType == model,
                        onClick = { onUpdateSettings { it.copy(probabilityModelType = model) } },
                        label = { Text(model.label, style = MaterialTheme.typography.labelSmall) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = ElectricCyanDim,
                            selectedLabelColor = ElectricCyan
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        item {
            SectionCard {
                Text("Decision & Risk Thresholds", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                Spacer(modifier = Modifier.height(6.dp))

                Text("Min Directional Probability: ${"%.0f".format(settings.minDirectionalProbabilityPct)}%", style = MaterialTheme.typography.labelSmall, color = TextPrimary)
                Slider(
                    value = settings.minDirectionalProbabilityPct.toFloat(),
                    onValueChange = { v -> onUpdateSettings { it.copy(minDirectionalProbabilityPct = v.toDouble()) } },
                    valueRange = 45f..80f
                )

                Text("Min Probability Edge (|P_up - P_down|): ${"%.0f".format(settings.minProbabilityEdgePct)}%", style = MaterialTheme.typography.labelSmall, color = TextPrimary)
                Slider(
                    value = settings.minProbabilityEdgePct.toFloat(),
                    onValueChange = { v -> onUpdateSettings { it.copy(minProbabilityEdgePct = v.toDouble()) } },
                    valueRange = 5f..35f
                )

                Text("Minimum Risk/Reward Ratio: ${"%.1f".format(settings.minRiskRewardRatio)} : 1", style = MaterialTheme.typography.labelSmall, color = TextPrimary)
                Slider(
                    value = settings.minRiskRewardRatio.toFloat(),
                    onValueChange = { v -> onUpdateSettings { it.copy(minRiskRewardRatio = v.toDouble()) } },
                    valueRange = 1.0f..3.5f
                )

                Text("Max Acceptable ATR Volatility: ${"%.1f".format(settings.maxAcceptableVolatilityPct)}%", style = MaterialTheme.typography.labelSmall, color = TextPrimary)
                Slider(
                    value = settings.maxAcceptableVolatilityPct.toFloat(),
                    onValueChange = { v -> onUpdateSettings { it.copy(maxAcceptableVolatilityPct = v.toDouble()) } },
                    valueRange = 2.0f..15.0f
                )

                Text("Trading Fee per Side: ${"%.2f".format(settings.tradingFeePct)}%", style = MaterialTheme.typography.labelSmall, color = TextPrimary)
                Slider(
                    value = settings.tradingFeePct.toFloat(),
                    onValueChange = { v -> onUpdateSettings { it.copy(tradingFeePct = v.toDouble()) } },
                    valueRange = 0.0f..0.50f
                )

                Text("Slippage Assumption per Side: ${"%.2f".format(settings.slippagePct)}%", style = MaterialTheme.typography.labelSmall, color = TextPrimary)
                Slider(
                    value = settings.slippagePct.toFloat(),
                    onValueChange = { v -> onUpdateSettings { it.copy(slippagePct = v.toDouble()) } },
                    valueRange = 0.0f..0.50f
                )
            }
        }

        item {
            SectionCard {
                Text("Indicator Parameters", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                Spacer(modifier = Modifier.height(6.dp))

                Text("RSI Period: ${settings.rsiPeriod}", style = MaterialTheme.typography.labelSmall, color = TextPrimary)
                Slider(
                    value = settings.rsiPeriod.toFloat(),
                    onValueChange = { v -> onUpdateSettings { it.copy(rsiPeriod = v.toInt()) } },
                    valueRange = 7f..28f
                )

                Text("Supertrend ATR(${settings.supertrendAtrPeriod}) Mult: ${"%.1f".format(settings.supertrendMultiplier)}", style = MaterialTheme.typography.labelSmall, color = TextPrimary)
                Slider(
                    value = settings.supertrendMultiplier.toFloat(),
                    onValueChange = { v -> onUpdateSettings { it.copy(supertrendMultiplier = v.toDouble()) } },
                    valueRange = 1.5f..5.0f
                )

                Text("Market Structure Pivot Confirmation Bars: ${settings.pivotLeftRightBars}", style = MaterialTheme.typography.labelSmall, color = TextPrimary)
                Slider(
                    value = settings.pivotLeftRightBars.toFloat(),
                    onValueChange = { v -> onUpdateSettings { it.copy(pivotLeftRightBars = v.toInt()) } },
                    valueRange = 2f..6f
                )
            }
        }

        item {
            SectionCard {
                Text("Exchange API & Custom Pairs", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedTextField(
                    value = exchangeUrlInput,
                    onValueChange = { exchangeUrlInput = it },
                    label = { Text("Exchange Public REST Base URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(6.dp))
                Button(
                    onClick = { onUpdateSettings { it.copy(exchangeBaseUrl = exchangeUrlInput.trim()) } },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Save Exchange Endpoint")
                }

                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    "Active Pairs: ${settings.allSupportedPairs().joinToString { it.symbol }}",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextMuted
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = newPairInput,
                        onValueChange = { newPairInput = it.uppercase() },
                        label = { Text("Add Pair (e.g. AVAXUSDT)") },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("add_custom_pair_input")
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            val clean = newPairInput.trim().uppercase()
                            if (clean.length >= 5) {
                                onUpdateSettings { s ->
                                    val updated = (s.customPairsCsv.split(",") + clean)
                                        .map { it.trim() }.filter { it.isNotBlank() }.distinct().joinToString(",")
                                    s.copy(customPairsCsv = updated)
                                }
                                newPairInput = ""
                            }
                        },
                        modifier = Modifier.testTag("add_custom_pair_button")
                    ) {
                        Text("Add")
                    }
                }
            }
        }
    }
}
