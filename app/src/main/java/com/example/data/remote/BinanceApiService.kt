package com.example.data.remote

import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Query

data class BinanceTicker24hrDto(
    val symbol: String,
    val priceChangePercent: String?,
    val lastPrice: String?,
    val highPrice: String?,
    val lowPrice: String?,
    val volume: String?,
    val quoteVolume: String?
)

data class OkxTickerResponse(
    val code: String?,
    val data: List<OkxTickerDto>?
)

data class OkxTickerDto(
    val instId: String?,
    val last: String?,
    val open24h: String?,
    val high24h: String?,
    val low24h: String?,
    val vol24h: String?,
    val volCcy24h: String?
)

data class OkxCandlesResponse(
    val code: String?,
    val data: List<List<String>>?
)

data class GateTickerDto(
    val currency_pair: String?,
    val last: String?,
    val change_percentage: String?,
    val high_24h: String?,
    val low_24h: String?,
    val base_volume: String?,
    val quote_volume: String?
)

interface BinanceApiService {
    @GET("api/v3/ticker/24hr")
    suspend fun getTickers24hr(
        @Query("symbols") symbolsJson: String
    ): Response<List<BinanceTicker24hrDto>>

    @GET("api/v3/ticker/24hr")
    suspend fun getSingleTicker24hr(
        @Query("symbol") symbol: String
    ): Response<BinanceTicker24hrDto>

    @GET("api/v3/klines")
    suspend fun getKlines(
        @Query("symbol") symbol: String,
        @Query("interval") interval: String,
        @Query("limit") limit: Int = 500
    ): Response<List<List<Any>>>
}

interface OkxApiService {
    @GET("api/v5/market/tickers")
    suspend fun getSpotTickers(
        @Query("instType") instType: String = "SPOT"
    ): Response<OkxTickerResponse>

    @GET("api/v5/market/candles")
    suspend fun getCandles(
        @Query("instId") instId: String,
        @Query("bar") bar: String,
        @Query("limit") limit: Int = 300
    ): Response<OkxCandlesResponse>
}

interface GateApiService {
    @GET("api/v4/spot/tickers")
    suspend fun getTickers(): Response<List<GateTickerDto>>

    @GET("api/v4/spot/candlesticks")
    suspend fun getCandlesticks(
        @Query("currency_pair") currencyPair: String,
        @Query("interval") interval: String,
        @Query("limit") limit: Int = 300
    ): Response<List<List<String>>>
}
