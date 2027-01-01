package com.example.ai

import android.util.Log
import com.example.analysis.CoinAnalysisBundle
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout

private const val TAG = "QuantAiRepo"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable", "overloaded", "high demand", "resource exhausted",
    "resource_exhausted", "quota", "rate limit", "too many requests", "deadline exceeded"
)

class QuantAiRepository {

    private val primaryTextModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = generationConfig {
                thinkingConfig = thinkingConfig { thinkingLevel = ThinkingLevel.LOW }
            }
        )
    }

    private val fallbackTextModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = generationConfig {
                thinkingConfig = thinkingConfig { thinkingLevel = ThinkingLevel.MINIMAL }
            }
        )
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { it in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) throw e
            Log.w(TAG, "Primary model hit transient failure; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
    }

    fun streamQuantitativeExplanation(bundle: CoinAnalysisBundle): Flow<String> = flow {
        val f4 = bundle.probabilities.primary4h
        val f24 = bundle.probabilities.primary24h
        val snap1h = bundle.snap1h
        val snap4h = bundle.snap4h

        val groundedFacts = """
            Explain the following calculated quantitative analysis for ${bundle.symbol} in concise, plain English (4-6 sentences).
            STRICT RULES:
            - Use ONLY the exact numbers provided below. Never invent prices, percentages, or probabilities.
            - Never claim certainty or promise trade profits.
            - Explicitly surface any conflicting timeframes, small sample sizes, or data warnings.
            - Explain WHY the decision engine chose ${bundle.decision.bias.label} and what would invalidate or confirm it.

            CALCULATED FACTS:
            - Current Price: ${bundle.currentPrice} (Source: ${bundle.exchangeSource}, Live=${bundle.isLivePrice})
            - MTF Hierarchy: 4H=${bundle.mtf.trend4h?.label ?: "Missing"}, 1H=${bundle.mtf.trend1h?.label ?: "Missing"}, 15m=${bundle.mtf.trend15m?.label ?: "Missing"}, Alignment Score=${bundle.mtf.alignmentScore}/100
            - MTF Notes: ${bundle.mtf.interpretation}
            - 4H Structure: ${snap4h?.structure?.bias?.label ?: "Missing"} (Last BOS: ${snap4h?.structure?.lastBosType?.label ?: "None"}, Last CHoCH: ${snap4h?.structure?.lastChochType?.label ?: "None"})
            - 1H Indicators: RSI=${snap1h?.currentRsi?.let { "%.1f".format(it) } ?: "N/A"}, ADX=${snap1h?.currentAdx?.let { "%.1f".format(it) } ?: "N/A"}, RVOL=${snap1h?.currentRvol?.let { "%.2f".format(it) } ?: "N/A"}x, Supertrend=${snap1h?.currentSupertrendDir?.let { if (it > 0) "Bullish" else "Bearish" } ?: "N/A"}
            - 4h Horizon Forecast: Up=${f4?.probUpPct?.let { "%.1f".format(it) } ?: "N/A"}%, Down=${f4?.probDownPct?.let { "%.1f".format(it) } ?: "N/A"}%, Sideways=${f4?.probSidewaysPct?.let { "%.1f".format(it) } ?: "N/A"}%, Expected=${f4?.expectedReturnPct?.let { "%.2f".format(it) } ?: "N/A"}%, Samples=${f4?.comparableSamplesCount ?: 0}
            - 24h Horizon Forecast: Up=${f24?.probUpPct?.let { "%.1f".format(it) } ?: "N/A"}%, Down=${f24?.probDownPct?.let { "%.1f".format(it) } ?: "N/A"}%, Sideways=${f24?.probSidewaysPct?.let { "%.1f".format(it) } ?: "N/A"}%, Expected=${f24?.expectedReturnPct?.let { "%.2f".format(it) } ?: "N/A"}%, Median=${f24?.medianReturnPct?.let { "%.2f".format(it) } ?: "N/A"}%, Samples=${f24?.comparableSamplesCount ?: 0}, Warning=${f24?.warningMessage ?: "None"}
            - Decision: ${bundle.decision.bias.label} (Supporting=${"%.1f".format(bundle.decision.supportingProbabilityPct)}%)
            - Wick Cluster Strategy: Signal=${bundle.wickSetup?.signal?.label ?: "None"}, Status=${bundle.wickSetup?.status?.label ?: "N/A"}, ActiveZone=${bundle.wickSetup?.activeZone?.let { "${it.type.label} [${it.zoneLow}..${it.zoneHigh}] (${it.wickCount} wicks, strength=${it.clusterStrength}/100)" } ?: "None"}, 15M Trigger=${bundle.wickSetup?.confirmation15m ?: "N/A"}
            - Reasons For: ${bundle.decision.reasonsFor.joinToString("; ")}
            - Reasons Against: ${bundle.decision.reasonsAgainst.joinToString("; ")}
            - Required Confirmations: ${bundle.decision.requiredConfirmations.joinToString("; ")}
            - Invalidation Conditions: ${bundle.decision.invalidationConditions.joinToString("; ")}
        """.trimIndent()

        val accumulated = StringBuilder()
        runWithFallback(primaryTextModel, fallbackTextModel) { model ->
            accumulated.clear()
            model.generateContentStream(groundedFacts).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    accumulated.append(delta)
                    emit(accumulated.toString())
                }
            }
        }
        if (accumulated.isBlank()) {
            throw IllegalStateException("AI explanation model returned an empty response.")
        }
    }
}
