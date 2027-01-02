package com.example.analysis

import java.time.Instant
import java.util.Locale
import kotlin.math.abs

data class MacroEvent(
    val id: String,
    val type: String, // "CPI" or "FOMC"
    val label: String,
    val utcIso: String,
    val note: String,
    val timestampMs: Long,
    val hoursAway: Double = 0.0,
    val inWindow: Boolean = false
)

data class MacroStatus(
    val inPauseWindow: Boolean,
    val activeEvent: MacroEvent?,
    val nextEvent: MacroEvent?,
    val upcomingEvents: List<MacroEvent>,
    val updatedAtMs: Long
)

data class CryptoDerivativesSnapshot(
    val symbol: String,
    val fundingRatePct: Double?,
    val oiUsd: Double?,
    val oiChange24hPct: Double?,
    val nextFundingMs: Long?,
    val crowdingFlag: String, // "CROWDED_LONG", "CROWDED_SHORT", "NEUTRAL"
    val source: String
)

data class EarningsEvent(
    val symbol: String,
    val exchange: String,
    val timestampMs: Long,
    val utcDate: String,
    val daysAway: Double,
    val affectsOpen: Boolean
)

data class NewsHeadline(
    val title: String,
    val url: String,
    val source: String,
    val publishedAtMs: Long,
    val symbols: List<String>,
    val tags: List<String>, // SECURITY, MACRO, REGULATORY, EARNINGS, EXCHANGE
    val severity: String, // HIGH, MEDIUM, INFO
    val affectsOpen: Boolean
)

/**
 * Official 2027-Jan 2028 US CPI (BLS, 8:30 AM ET) and Federal Reserve FOMC
 * rate decision (2:00 PM ET) release timestamps in UTC.
 * Observe & tag only: never blocks or alters trading signals.
 */
object MacroCalendar {
    const val PAUSE_WINDOW_MS = 30L * 60_000L

    private data class RawEvent(
        val id: String,
        val type: String,
        val label: String,
        val utcIso: String,
        val note: String
    )

    private val rawEvents = listOf(
        // 2027 CPI releases (8:30 AM ET)
        RawEvent("CPI_2027_01", "CPI", "US CPI (Dec 2026)", "2027-01-13T13:30:00Z", "8:30 AM ET"),
        RawEvent("CPI_2027_02", "CPI", "US CPI (Jan 2027)", "2027-02-10T13:30:00Z", "8:30 AM ET"),
        RawEvent("CPI_2027_03", "CPI", "US CPI (Feb 2027)", "2027-03-10T13:30:00Z", "8:30 AM ET"),
        RawEvent("CPI_2027_04", "CPI", "US CPI (Mar 2027)", "2027-04-14T12:30:00Z", "8:30 AM ET"),
        RawEvent("CPI_2027_05", "CPI", "US CPI (Apr 2027)", "2027-05-12T12:30:00Z", "8:30 AM ET"),
        RawEvent("CPI_2027_06", "CPI", "US CPI (May 2027)", "2027-06-10T12:30:00Z", "8:30 AM ET"),
        RawEvent("CPI_2027_07", "CPI", "US CPI (Jun 2027)", "2027-07-14T12:30:00Z", "8:30 AM ET"),
        RawEvent("CPI_2027_08", "CPI", "US CPI (Jul 2027)", "2027-08-11T12:30:00Z", "8:30 AM ET"),
        RawEvent("CPI_2027_09", "CPI", "US CPI (Aug 2027)", "2027-09-14T12:30:00Z", "8:30 AM ET"),
        RawEvent("CPI_2027_10", "CPI", "US CPI (Sep 2027)", "2027-10-13T12:30:00Z", "8:30 AM ET"),
        RawEvent("CPI_2027_11", "CPI", "US CPI (Oct 2027)", "2027-11-10T13:30:00Z", "8:30 AM ET"),
        RawEvent("CPI_2027_12", "CPI", "US CPI (Nov 2027)", "2027-12-10T13:30:00Z", "8:30 AM ET"),
        // 2027 FOMC rate decisions (2:00 PM ET)
        RawEvent("FOMC_2027_01", "FOMC", "FOMC Rate Decision", "2027-01-27T19:00:00Z", "2:00 PM ET"),
        RawEvent("FOMC_2027_03", "FOMC", "FOMC Rate Decision", "2027-03-17T18:00:00Z", "2:00 PM ET"),
        RawEvent("FOMC_2027_04", "FOMC", "FOMC Rate Decision", "2027-04-28T18:00:00Z", "2:00 PM ET"),
        RawEvent("FOMC_2027_06", "FOMC", "FOMC Rate Decision", "2027-06-09T18:00:00Z", "2:00 PM ET"),
        RawEvent("FOMC_2027_07", "FOMC", "FOMC Rate Decision", "2027-07-28T18:00:00Z", "2:00 PM ET"),
        RawEvent("FOMC_2027_09", "FOMC", "FOMC Rate Decision", "2027-09-15T18:00:00Z", "2:00 PM ET"),
        RawEvent("FOMC_2027_12", "FOMC", "FOMC Rate Decision", "2027-12-08T19:00:00Z", "2:00 PM ET"),
        // Early Jan 2028 buffer
        RawEvent("CPI_2028_01", "CPI", "US CPI (Dec 2027)", "2028-01-12T13:30:00Z", "8:30 AM ET")
    )

    private val parsedEvents: List<MacroEvent> by lazy {
        rawEvents.mapNotNull { raw ->
            runCatching {
                MacroEvent(
                    id = raw.id,
                    type = raw.type,
                    label = raw.label,
                    utcIso = raw.utcIso,
                    note = raw.note,
                    timestampMs = Instant.parse(raw.utcIso).toEpochMilli()
                )
            }.getOrNull()
        }.sortedBy { it.timestampMs }
    }

    fun evaluate(nowMs: Long = System.currentTimeMillis()): MacroStatus {
        var active: MacroEvent? = null
        val upcoming = mutableListOf<MacroEvent>()
        for (ev in parsedEvents) {
            val diffMs = ev.timestampMs - nowMs
            val hoursAway = diffMs / 3_600_000.0
            val inWin = abs(diffMs) <= PAUSE_WINDOW_MS
            val enriched = ev.copy(hoursAway = hoursAway, inWindow = inWin)
            if (inWin && active == null) {
                active = enriched
            }
            if (diffMs >= -PAUSE_WINDOW_MS) {
                upcoming.add(enriched)
            }
        }
        val limited = upcoming.take(6)
        return MacroStatus(
            inPauseWindow = active != null,
            activeEvent = active,
            nextEvent = limited.firstOrNull(),
            upcomingEvents = limited,
            updatedAtMs = nowMs
        )
    }
}

fun formatMacroCountdown(targetMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    val diffMs = targetMs - nowMs
    val absMins = (abs(diffMs) / 60_000L).coerceAtLeast(0L)
    if (absMins == 0L) return "now"
    val days = absMins / 1440L
    val hours = (absMins % 1440L) / 60L
    val mins = absMins % 60L
    val core = when {
        days >= 1L -> "${days}d ${hours}h"
        hours >= 1L -> "${hours}h ${mins}m"
        else -> "${mins}m"
    }
    return if (diffMs >= 0L) "in $core" else "${core} ago"
}

fun formatRelativeAge(publishedAtMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    val mins = ((nowMs - publishedAtMs) / 60_000L).coerceAtLeast(0L)
    return when {
        mins < 60L -> "${mins}m ago"
        mins < 1440L -> "${mins / 60L}h ago"
        else -> "${mins / 1440L}d ago"
    }
}

fun formatFundingPct(fundingPct: Double?): String {
    if (fundingPct == null || !fundingPct.isFinite()) return "—"
    return String.format(Locale.US, "%+.4f%%", fundingPct)
}

fun formatOiChangePct(oiChangePct: Double?): String {
    if (oiChangePct == null || !oiChangePct.isFinite()) return "—"
    return String.format(Locale.US, "%+.2f%%", oiChangePct)
}

fun formatUsdCompact(value: Double?): String {
    if (value == null || !value.isFinite() || value <= 0.0) return "—"
    return when {
        value >= 1_000_000_000.0 -> String.format(Locale.US, "$%.2fB", value / 1_000_000_000.0)
        value >= 1_000_000.0 -> String.format(Locale.US, "$%.1fM", value / 1_000_000.0)
        else -> String.format(Locale.US, "$%.0f", value)
    }
}

fun isSafeWebUrl(rawUrl: String?): Boolean {
    if (rawUrl.isNullOrBlank()) return false
    val lower = rawUrl.trim().lowercase(Locale.US)
    return lower.startsWith("https://") || lower.startsWith("http://")
}
