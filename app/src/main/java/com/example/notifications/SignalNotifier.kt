package com.example.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.analysis.CoinAnalysisBundle
import com.example.analysis.SignalTrackStatus
import com.example.analysis.TradeBias
import com.example.analysis.TradingSystem
import com.example.analysis.WorkstationScanOutput
import com.example.data.local.TrackedSignalEntity
import java.util.Locale

data class BackgroundScanStatus(
    val lastScanMs: Long? = null,
    val summary: String = "Background scanner idle"
)

object SignalNotifier {

    const val CHANNEL_ID = "quantpulse_trade_signals"
    const val EXTRA_SIGNAL_SYMBOL = "extra_signal_symbol"
    private const val PREFS_NAME = "quantpulse_signal_alerts"
    private const val KEY_LAST_SCAN_MS = "last_bg_scan_ms"
    private const val KEY_LAST_SCAN_SUMMARY = "last_bg_scan_summary"
    private const val KEY_OPEN_ALERT_PREFIX = "open_trade_alert_"
    private const val KEY_CLOSE_ALERT_PREFIX = "close_trade_alert_"

    fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val existing = manager.getNotificationChannel(CHANNEL_ID)
            if (existing == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Trade Signals (Long & Short)",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Alerts once when a LONG/SHORT trade activates and once when it hits SL or TP."
                    enableVibration(true)
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    fun recordBackgroundScan(context: Context, timestampMs: Long, summary: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_LAST_SCAN_MS, timestampMs)
            .putString(KEY_LAST_SCAN_SUMMARY, summary)
            .apply()
    }

    fun readLastBackgroundScan(context: Context): BackgroundScanStatus {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val ts = prefs.getLong(KEY_LAST_SCAN_MS, 0L).takeIf { it > 0L }
        val summary = prefs.getString(KEY_LAST_SCAN_SUMMARY, null) ?: "No background scan recorded yet."
        return BackgroundScanStatus(lastScanMs = ts, summary = summary)
    }

    /**
     * Lifecycle-aware notifications:
     * 1. Notifies ONCE when an auto-logged LONG/SHORT trade opens (keyed by openedAtMs) and stays silent
     *    for that symbol across all subsequent refreshes while the trade remains OPEN.
     * 2. Notifies ONCE when an open tracked trade closes (HIT TP1, HIT TP2, HIT SL, or EXPIRED),
     *    and unlocks the symbol for future new setups.
     */
    fun notifyTradeEvents(
        context: Context,
        scanOutput: WorkstationScanOutput
    ): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        var sentCount = 0
        val canPost = hasNotificationPermission(context)
        if (canPost) ensureChannel(context)

        val bundleBySymbol = scanOutput.bundles.associateBy { it.symbol }

        // 1. Outcome alerts for trades that just hit SL / TP1 / TP2 / Expired
        for (closed in scanOutput.closedSignals) {
            val pairSysKey = "${closed.symbol}_${closed.systemCode}"
            val closeKey = "$KEY_CLOSE_ALERT_PREFIX$pairSysKey"
            val openKey = "$KEY_OPEN_ALERT_PREFIX$pairSysKey"
            val tradeToken = "${closed.openedAtMs}"
            if (prefs.getString(closeKey, null) != tradeToken) {
                if (canPost) {
                    postTradeClosedNotification(context, closed)
                    sentCount++
                }
                editor.putString(closeKey, tradeToken)
            }
            editor.remove(openKey)
        }

        // 2. Entry alerts ONLY for newly activated open auto-signals not yet notified
        val openAutoByKey = scanOutput.openSignals
            .filter { it.isAutoLogged && it.status == SignalTrackStatus.OPEN.code }
            .groupBy { "${it.symbol}_${it.systemCode}" }

        for ((pairSysKey, openList) in openAutoByKey) {
            val sig = openList.maxByOrNull { it.openedAtMs } ?: continue
            val openKey = "$KEY_OPEN_ALERT_PREFIX$pairSysKey"
            val tradeToken = "${sig.openedAtMs}"
            if (prefs.getString(openKey, null) == tradeToken) {
                // Already notified for this active trade — stay silent until it closes!
                continue
            }
            val bundle = bundleBySymbol[sig.symbol]
            if (canPost && bundle != null && bundle.currentPrice > 0.0) {
                postSignalNotification(context, bundle, sig)
                sentCount++
            }
            editor.putString(openKey, tradeToken)
        }

        editor.apply()
        return sentCount
    }

    fun sendTestNotification(context: Context): Boolean {
        if (!hasNotificationPermission(context)) return false
        ensureChannel(context)
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            9901,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_signal)
            .setColor(0xFFE5B84B.toInt())
            .setContentTitle("QuantPulse Signal Alerts Active")
            .setContentText("You'll be notified once per signal open and once when SL/TP hits.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()
        return try {
            NotificationManagerCompat.from(context).notify(9901, notification)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    private fun postSignalNotification(
        context: Context,
        bundle: CoinAnalysisBundle,
        tracked: TrackedSignalEntity
    ) {
        val isLong = tracked.direction == TradeBias.LONG_BIAS.name
        val dirLabel = if (isLong) "LONG BIAS" else "SHORT BIAS"
        val accentColor = if (isLong) 0xFF10B981.toInt() else 0xFFEF4444.toInt()
        val probPct = "${"%.0f".format(Locale.US, tracked.supportingProbPct)}%"
        val slPct = ((kotlin.math.abs(tracked.stopLossPrice - tracked.entryPrice) / tracked.entryPrice) * 100.0)
        val tp1Pct = ((kotlin.math.abs(tracked.target1Price - tracked.entryPrice) / tracked.entryPrice) * 100.0)

        val priceText = formatAlertPrice(tracked.entryPrice, bundle.symbol)
        val slText = formatAlertPrice(tracked.stopLossPrice, bundle.symbol)
        val tp1Text = formatAlertPrice(tracked.target1Price, bundle.symbol)
        val tp2Text = formatAlertPrice(tracked.target2Price, bundle.symbol)

        val sysBadge = TradingSystem.fromCode(tracked.systemCode).badgeLabel
        val title = "[$sysBadge] $dirLabel: ${bundle.symbol} @ $priceText"
        val shortSummary = "Score $probPct • SL $slText (-${"%.1f".format(Locale.US, slPct)}%) • TP1 $tp1Text (+${"%.1f".format(Locale.US, tp1Pct)}%)"
        val archiveLine = bundle.archiveComparison?.let { arc ->
            val p = if (isLong) arc.probUp24hPct else arc.probDown24hPct
            "\n9Y Archive Match: ${"%.0f".format(Locale.US, p)}% over ${arc.matchedSampleCount} similar 4H setups"
        }.orEmpty()
        val bigText = "$shortSummary\nTP2: $tp2Text • MTF ${tracked.mtfScore}%$archiveLine\nNo repeat alerts until this trade hits SL or TP."

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_SIGNAL_SYMBOL, bundle.symbol)
        }
        val notifId = 4000 + ("${bundle.symbol}_${tracked.systemCode}".hashCode() and 0x0FFF)
        val pendingIntent = PendingIntent.getActivity(
            context,
            notifId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_signal)
            .setColor(accentColor)
            .setContentTitle(title)
            .setContentText(shortSummary)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        try {
            NotificationManagerCompat.from(context).notify(notifId, notification)
        } catch (_: SecurityException) {
            // Permission revoked concurrently; ignore cleanly
        }
    }

    private fun postTradeClosedNotification(context: Context, closed: TrackedSignalEntity) {
        val statusEnum = SignalTrackStatus.fromCode(closed.status)
        val pnl = closed.realizedPnlPct ?: 0.0
        val isWin = pnl > 0.0
        val accentColor = when {
            statusEnum == SignalTrackStatus.BREAKEVEN -> 0xFFE5B84B.toInt()
            isWin -> 0xFF10B981.toInt()
            else -> 0xFFEF4444.toInt()
        }
        val pnlText = if (pnl >= 0.0) "+${"%.2f".format(Locale.US, pnl)}%" else "${"%.2f".format(Locale.US, pnl)}%"
        val dirTag = if (closed.direction == TradeBias.LONG_BIAS.name) "LONG" else "SHORT"
        val exitStr = formatAlertPrice(closed.exitPrice ?: closed.entryPrice, closed.symbol)
        val entryStr = formatAlertPrice(closed.entryPrice, closed.symbol)

        val sysBadge = TradingSystem.fromCode(closed.systemCode).badgeLabel
        val title = "[$sysBadge] ${statusEnum.label}: ${closed.symbol} ($pnlText)"
        val body = when (statusEnum) {
            SignalTrackStatus.HIT_TP2 -> "$dirTag hit full TP2 (50% banked TP1 + 50% at $exitStr). Watching for next setup."
            SignalTrackStatus.HIT_TP1 -> "$dirTag banked 50% at TP1; runner stopped at $exitStr (Entry $entryStr)."
            else -> "$dirTag trade closed at $exitStr (Entry $entryStr). Watching for next setup."
        }

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_SIGNAL_SYMBOL, closed.symbol)
        }
        val notifId = 6000 + ("${closed.symbol}_${closed.systemCode}".hashCode() and 0x0FFF)
        val pendingIntent = PendingIntent.getActivity(
            context,
            notifId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_signal)
            .setColor(accentColor)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        try {
            NotificationManagerCompat.from(context).notify(notifId, notification)
        } catch (_: SecurityException) {
            // Permission revoked concurrently; ignore cleanly
        }
    }

    private fun formatAlertPrice(price: Double, symbol: String = ""): String {
        if (price <= 0.0) return "$0.00"
        val isStock = symbol.isNotBlank() && !symbol.endsWith("USDT") && !symbol.endsWith("USD")
        return when {
            price >= 1000.0 -> "$${"%,.2f".format(Locale.US, price)}"
            isStock && price >= 1.0 -> "$${"%.2f".format(Locale.US, price)}"
            price >= 1.0 -> "$${"%.4f".format(Locale.US, price)}"
            else -> "$${"%.5f".format(Locale.US, price)}"
        }
    }
}
