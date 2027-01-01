package com.example.data.remote

import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query

data class YahooChartResponse(
    val chart: YahooChartPayload?
)

data class YahooChartPayload(
    val result: List<YahooChartResult>?,
    val error: YahooChartError?
)

data class YahooChartError(
    val code: String?,
    val description: String?
)

data class YahooChartResult(
    val meta: YahooChartMeta?,
    val timestamp: List<Long?>?,
    val indicators: YahooChartIndicators?
)

data class YahooChartMeta(
    val symbol: String?,
    val currency: String?,
    val exchangeName: String?,
    val regularMarketPrice: Double?,
    val chartPreviousClose: Double?,
    val previousClose: Double?,
    val regularMarketDayHigh: Double?,
    val regularMarketDayLow: Double?,
    val regularMarketVolume: Double?,
    val regularMarketTime: Long?
)

data class YahooChartIndicators(
    val quote: List<YahooChartQuote>?
)

data class YahooChartQuote(
    val open: List<Double?>?,
    val high: List<Double?>?,
    val low: List<Double?>?,
    val close: List<Double?>?,
    val volume: List<Long?>?
)

interface YahooFinanceApiService {
    @GET("v8/finance/chart/{symbol}")
    suspend fun getChart(
        @Path("symbol") symbol: String,
        @Query("interval") interval: String,
        @Query("range") range: String,
        @Query("includePrePost") includePrePost: Boolean = false
    ): Response<YahooChartResponse>
}
