package com.example.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.model.Candle
import com.example.data.model.DataSourceType
import com.example.data.model.LiveTickerSnapshot
import kotlinx.coroutines.flow.Flow

@Entity(
    tableName = "candles",
    primaryKeys = ["symbol", "timeframeCode", "timestampMs", "sourceType"],
    indices = [
        Index(value = ["symbol", "timeframeCode", "timestampMs"]),
        Index(value = ["symbol", "timeframeCode", "sourceType"])
    ]
)
data class CandleEntity(
    val symbol: String,
    val timeframeCode: String,
    val timestampMs: Long,
    val sourceType: String,
    val exchange: String,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double,
    val isClosed: Boolean
) {
    fun toDomain(): Candle = Candle(
        timestampMs = timestampMs,
        open = open,
        high = high,
        low = low,
        close = close,
        volume = volume,
        source = DataSourceType.entries.firstOrNull { it.name == sourceType }
            ?: DataSourceType.HISTORICAL_UPLOAD,
        exchange = exchange,
        isClosed = isClosed
    )
}

@Entity(
    tableName = "dataset_metadata",
    primaryKeys = ["symbol", "timeframeCode", "exchange"]
)
data class DatasetMetaEntity(
    val symbol: String,
    val timeframeCode: String,
    val exchange: String,
    val fileName: String,
    val preservedFilePath: String,
    val candleCount: Int,
    val duplicateCount: Int,
    val missingCandleCount: Int,
    val irregularIntervalCount: Int,
    val invalidOhlcCount: Int,
    val coveragePct: Double,
    val earliestTimestampMs: Long?,
    val latestTimestampMs: Long?,
    val healthState: String,
    val issuesSummary: String,
    val updatedAtMs: Long
)

@Entity(tableName = "live_tickers")
data class LiveTickerEntity(
    @PrimaryKey val symbol: String,
    val lastPrice: Double,
    val priceChangePct24h: Double,
    val volume24h: Double,
    val quoteVolume24h: Double,
    val high24h: Double,
    val low24h: Double,
    val exchange: String,
    val fetchedAtMs: Long
) {
    fun toDomain(): LiveTickerSnapshot = LiveTickerSnapshot(
        symbol = symbol,
        lastPrice = lastPrice,
        priceChangePct24h = priceChangePct24h,
        volume24h = volume24h,
        quoteVolume24h = quoteVolume24h,
        high24h = high24h,
        low24h = low24h,
        exchange = exchange,
        fetchedAtMs = fetchedAtMs
    )
}

@Entity(tableName = "backtest_records")
data class BacktestRecordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val symbol: String,
    val timeframeCode: String,
    val strategyName: String,
    val tradeCount: Int,
    val winRatePct: Double,
    val profitFactor: Double,
    val maxDrawdownPct: Double,
    val expectancyPct: Double,
    val totalReturnPct: Double,
    val benchmarkReturnPct: Double,
    val runAtMs: Long
)

@Entity(
    tableName = "tracked_signals",
    indices = [
        Index(value = ["symbol", "status"]),
        Index(value = ["systemCode", "status"])
    ]
)
data class TrackedSignalEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val symbol: String,
    val direction: String, // "LONG_BIAS" or "SHORT_BIAS"
    val isAutoLogged: Boolean,
    val entryPrice: Double,
    val stopLossPrice: Double,
    val target1Price: Double,
    val target2Price: Double,
    val supportingProbPct: Double,
    val mtfScore: Int,
    val status: String, // "OPEN", "HIT_TP1", "HIT_TP2", "HIT_SL", "EXPIRED", "CLOSED_MANUAL"
    val openedAtMs: Long,
    val lastCheckedAtMs: Long,
    val closedAtMs: Long? = null,
    val exitPrice: Double? = null,
    val bestPriceSeen: Double,
    val worstPriceSeen: Double,
    val unrealizedPnlPct: Double = 0.0,
    val realizedPnlPct: Double? = null,
    val systemCode: String = "S1_INST"
)

data class CandleGroupStat(
    val symbol: String,
    val timeframeCode: String,
    val exchange: String,
    val candleCount: Int
)

@Dao
interface QuantDao {
    @Query("SELECT * FROM candles WHERE symbol = :symbol AND timeframeCode = :timeframeCode ORDER BY timestampMs ASC")
    suspend fun getCandlesForPairTimeframe(symbol: String, timeframeCode: String): List<CandleEntity>

    @Query("SELECT * FROM candles WHERE symbol = :symbol AND timeframeCode = :timeframeCode AND sourceType = :sourceType ORDER BY timestampMs ASC")
    suspend fun getCandlesBySource(symbol: String, timeframeCode: String, sourceType: String): List<CandleEntity>

    @Query("SELECT * FROM candles WHERE symbol = :symbol AND timeframeCode = :timeframeCode AND sourceType = :sourceType ORDER BY timestampMs DESC LIMIT :limit")
    suspend fun getRecentCandlesBySource(symbol: String, timeframeCode: String, sourceType: String, limit: Int): List<CandleEntity>

    @Query("SELECT * FROM candles WHERE symbol = :symbol AND timeframeCode = :timeframeCode AND sourceType != :excludedSource ORDER BY timestampMs DESC LIMIT :limit")
    suspend fun getRecentLiveCandles(symbol: String, timeframeCode: String, excludedSource: String = "HISTORICAL_UPLOAD", limit: Int): List<CandleEntity>

    @Query("SELECT * FROM candles WHERE symbol = :symbol AND timeframeCode = :timeframeCode AND sourceType != :excludedSource ORDER BY timestampMs ASC")
    suspend fun getLiveCandles(symbol: String, timeframeCode: String, excludedSource: String = "HISTORICAL_UPLOAD"): List<CandleEntity>

    @Query("SELECT symbol, timeframeCode, exchange, COUNT(*) as candleCount FROM candles GROUP BY symbol, timeframeCode, exchange")
    suspend fun getCandleGroupStats(): List<CandleGroupStat>

    @Query("SELECT COUNT(*) FROM candles")
    fun observeTotalCandleCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCandles(candles: List<CandleEntity>)

    @Query("DELETE FROM candles WHERE symbol = :symbol AND timeframeCode = :timeframeCode AND sourceType = :sourceType")
    suspend fun deleteCandlesBySource(symbol: String, timeframeCode: String, sourceType: String)

    @Query("DELETE FROM candles WHERE symbol = :symbol AND timeframeCode = :timeframeCode AND sourceType = :sourceType AND exchange = :exchange")
    suspend fun deleteCandlesBySourceAndExchange(symbol: String, timeframeCode: String, sourceType: String, exchange: String)

    @Query("SELECT * FROM dataset_metadata ORDER BY symbol ASC, timeframeCode ASC")
    fun observeDatasetMetadata(): Flow<List<DatasetMetaEntity>>

    @Query("SELECT * FROM dataset_metadata ORDER BY symbol ASC, timeframeCode ASC")
    suspend fun getAllDatasetMetadata(): List<DatasetMetaEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDatasetMeta(meta: DatasetMetaEntity)

    @Query("DELETE FROM dataset_metadata WHERE symbol = :symbol AND timeframeCode = :timeframeCode AND exchange = :exchange")
    suspend fun deleteDatasetMeta(symbol: String, timeframeCode: String, exchange: String)

    @Query("DELETE FROM dataset_metadata WHERE symbol = :symbol AND timeframeCode = :timeframeCode")
    suspend fun deleteAllDatasetMetaForPairTf(symbol: String, timeframeCode: String)

    @Query("SELECT * FROM live_tickers")
    fun observeLiveTickers(): Flow<List<LiveTickerEntity>>

    @Query("SELECT * FROM live_tickers")
    suspend fun getLiveTickers(): List<LiveTickerEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLiveTickers(tickers: List<LiveTickerEntity>)

    @Query("SELECT * FROM backtest_records ORDER BY runAtMs DESC LIMIT 25")
    fun observeBacktestRecords(): Flow<List<BacktestRecordEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBacktestRecord(record: BacktestRecordEntity)

    @Query("SELECT * FROM tracked_signals ORDER BY openedAtMs DESC")
    fun observeTrackedSignals(): Flow<List<TrackedSignalEntity>>

    @Query("SELECT * FROM tracked_signals ORDER BY openedAtMs DESC")
    suspend fun getAllTrackedSignals(): List<TrackedSignalEntity>

    @Query("SELECT * FROM tracked_signals WHERE status = 'OPEN'")
    suspend fun getOpenTrackedSignals(): List<TrackedSignalEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTrackedSignal(signal: TrackedSignalEntity): Long

    @Update
    suspend fun updateTrackedSignals(signals: List<TrackedSignalEntity>)

    @Query("DELETE FROM tracked_signals WHERE id = :id")
    suspend fun deleteTrackedSignal(id: Long)

    @Query("DELETE FROM tracked_signals WHERE status != 'OPEN'")
    suspend fun clearResolvedSignals()
}

@Database(
    entities = [
        CandleEntity::class,
        DatasetMetaEntity::class,
        LiveTickerEntity::class,
        BacktestRecordEntity::class,
        TrackedSignalEntity::class
    ],
    version = 3,
    exportSchema = false
)
abstract class QuantDatabase : RoomDatabase() {
    abstract fun quantDao(): QuantDao

    companion object {
        @Volatile
        private var INSTANCE: QuantDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `tracked_signals` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `symbol` TEXT NOT NULL,
                        `direction` TEXT NOT NULL,
                        `isAutoLogged` INTEGER NOT NULL,
                        `entryPrice` REAL NOT NULL,
                        `stopLossPrice` REAL NOT NULL,
                        `target1Price` REAL NOT NULL,
                        `target2Price` REAL NOT NULL,
                        `supportingProbPct` REAL NOT NULL,
                        `mtfScore` INTEGER NOT NULL,
                        `status` TEXT NOT NULL,
                        `openedAtMs` INTEGER NOT NULL,
                        `lastCheckedAtMs` INTEGER NOT NULL,
                        `closedAtMs` INTEGER,
                        `exitPrice` REAL,
                        `bestPriceSeen` REAL NOT NULL,
                        `worstPriceSeen` REAL NOT NULL,
                        `unrealizedPnlPct` REAL NOT NULL,
                        `realizedPnlPct` REAL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_tracked_signals_symbol_status` ON `tracked_signals` (`symbol`, `status`)")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `tracked_signals` ADD COLUMN `systemCode` TEXT NOT NULL DEFAULT 'S1_INST'")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_tracked_signals_systemCode_status` ON `tracked_signals` (`systemCode`, `status`)")
            }
        }

        fun getInstance(context: Context): QuantDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    QuantDatabase::class.java,
                    "quantpulse.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
