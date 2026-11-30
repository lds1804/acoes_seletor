package com.lynchscreener.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.lynchscreener.data.local.dao.AssetDao
import com.lynchscreener.data.local.dao.CompanyDao
import com.lynchscreener.data.local.dao.FinancialPeriodDao
import com.lynchscreener.data.local.dao.FundamentalsDao
import com.lynchscreener.data.local.dao.MarketSnapshotDao
import com.lynchscreener.data.local.dao.PortfolioPositionDao
import com.lynchscreener.data.local.dao.ScreenerResultDao
import com.lynchscreener.data.local.dao.SyncHttpCacheDao
import com.lynchscreener.data.local.entity.AssetEntity
import com.lynchscreener.data.local.entity.CompanyEntity
import com.lynchscreener.data.local.entity.FinancialPeriodEntity
import com.lynchscreener.data.local.entity.FundamentalsEntity
import com.lynchscreener.data.local.entity.MarketSnapshotEntity
import com.lynchscreener.data.local.entity.PortfolioPositionEntity
import com.lynchscreener.data.local.entity.ScreenerResultEntity
import com.lynchscreener.data.local.entity.SyncHttpCacheEntity

@Database(
    entities = [
        AssetEntity::class,
        FundamentalsEntity::class,
        PortfolioPositionEntity::class,
        CompanyEntity::class,
        FinancialPeriodEntity::class,
        MarketSnapshotEntity::class,
        ScreenerResultEntity::class,
        SyncHttpCacheEntity::class,
    ],
    version = 7,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun assetDao(): AssetDao
    abstract fun fundamentalsDao(): FundamentalsDao
    abstract fun portfolioPositionDao(): PortfolioPositionDao

    // Phase 1 raw-accounting schema DAOs
    abstract fun companyDao(): CompanyDao
    abstract fun financialPeriodDao(): FinancialPeriodDao
    abstract fun marketSnapshotDao(): MarketSnapshotDao
    abstract fun screenerResultDao(): ScreenerResultDao
    abstract fun syncHttpCacheDao(): SyncHttpCacheDao

    companion object {
        const val NAME = "lynch_screener.db"

        /** Etapa 2: adds sharesOutstanding + dividendPerShare to `fundamentals`. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE fundamentals ADD COLUMN sharesOutstanding REAL")
                db.execSQL("ALTER TABLE fundamentals ADD COLUMN dividendPerShare REAL")
            }
        }

        /** CVM earnings history: 5-year net-income CAGR + consistency + history JSON. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE fundamentals ADD COLUMN earningsCagr5y REAL")
                db.execSQL("ALTER TABLE fundamentals ADD COLUMN earningsConsistent INTEGER")
                db.execSQL("ALTER TABLE fundamentals ADD COLUMN earningsHistoryJson TEXT")
            }
        }

        /** Parent-company basis: equity attributable to controllers and earnings basis. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE fundamentals ADD COLUMN equityControllers REAL")
                db.execSQL("ALTER TABLE fundamentals ADD COLUMN earningsBasis TEXT")
            }
        }

        /** Ranking v3: earnings momentum (YoY) and alert flags. */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE fundamentals ADD COLUMN earningsYoy REAL")
                db.execSQL("ALTER TABLE fundamentals ADD COLUMN alertFlags TEXT")
            }
        }

        /** Real trailing-twelve-month earnings from quarterly (ITR) filings. */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE fundamentals ADD COLUMN quarterlyJson TEXT")
                db.execSQL("ALTER TABLE fundamentals ADD COLUMN ttmNetIncome REAL")
                db.execSQL("ALTER TABLE fundamentals ADD COLUMN ttmPrevious REAL")
                db.execSQL("ALTER TABLE fundamentals ADD COLUMN ttmQuarter TEXT")
            }
        }

        /**
         * Phase 1 raw-accounting schema: adds `companies`, `financial_periods`,
         * `market_snapshots`, `screener_results`, and `sync_http_cache`.
         *
         * Non-destructive: `portfolio_positions` is untouched and existing catalog/price
         * metadata from `assets` is copied forward into `companies` and `market_snapshots`.
         */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `companies` (
                        `ticker` TEXT NOT NULL,
                        `market` TEXT NOT NULL,
                        `name` TEXT,
                        `cik` TEXT,
                        `cvmCode` TEXT,
                        `cnpj` TEXT,
                        `sector` TEXT,
                        `industry` TEXT,
                        `assetClass` TEXT NOT NULL,
                        `currency` TEXT NOT NULL,
                        `liquidity` REAL,
                        `lastFundamentalsSyncAt` INTEGER,
                        `lastPriceSyncAt` INTEGER,
                        `syncStatus` TEXT NOT NULL,
                        `lastError` TEXT,
                        PRIMARY KEY(`ticker`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_companies_market` ON `companies` (`market`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_companies_syncStatus` ON `companies` (`syncStatus`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_companies_cnpj` ON `companies` (`cnpj`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_companies_cik` ON `companies` (`cik`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `financial_periods` (
                        `ticker` TEXT NOT NULL,
                        `periodEnd` TEXT NOT NULL,
                        `periodType` TEXT NOT NULL,
                        `periodStart` TEXT,
                        `filingDate` TEXT NOT NULL,
                        `filingVersion` TEXT,
                        `accountingBasis` TEXT NOT NULL,
                        `revenue` REAL,
                        `ebit` REAL,
                        `netIncome` REAL,
                        `operatingCashFlow` REAL,
                        `capex` REAL,
                        `stockBasedCompensation` REAL,
                        `totalDebt` REAL,
                        `cashAndEquivalents` REAL,
                        `shareholdersEquity` REAL,
                        `minorityInterest` REAL,
                        `periodEndShares` REAL,
                        `dilutedShares` REAL,
                        `dividendsPaid` REAL,
                        `taxExpense` REAL,
                        `pretaxIncome` REAL,
                        `source` TEXT NOT NULL,
                        PRIMARY KEY(`ticker`, `periodEnd`, `periodType`),
                        FOREIGN KEY(`ticker`) REFERENCES `companies`(`ticker`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_financial_periods_ticker_periodType_periodEnd` " +
                        "ON `financial_periods` (`ticker`, `periodType`, `periodEnd`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_financial_periods_ticker_filingDate` " +
                        "ON `financial_periods` (`ticker`, `filingDate`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `market_snapshots` (
                        `ticker` TEXT NOT NULL,
                        `price` REAL,
                        `adjustedPriceHistoryJson` TEXT,
                        `sharesOutstanding` REAL,
                        `marketCap` REAL,
                        `dividendYieldTtm` REAL,
                        `lastSplitFactor` REAL,
                        `lastSplitDate` TEXT,
                        `updatedAt` INTEGER,
                        PRIMARY KEY(`ticker`),
                        FOREIGN KEY(`ticker`) REFERENCES `companies`(`ticker`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `screener_results` (
                        `ticker` TEXT NOT NULL,
                        `score` INTEGER NOT NULL,
                        `category` TEXT NOT NULL,
                        `qualityStatus` TEXT NOT NULL,
                        `qualityFlags` TEXT,
                        `valuationPercentile` REAL,
                        `profitabilityPercentile` REAL,
                        `growthPercentile` REAL,
                        `qualityPercentile` REAL,
                        `metricCoverage` REAL NOT NULL,
                        `pe` REAL,
                        `pb` REAL,
                        `evToEbit` REAL,
                        `fcfYield` REAL,
                        `roic` REAL,
                        `roe` REAL,
                        `cashConversion` REAL,
                        `robustGrowth` REAL,
                        `pegy` REAL,
                        `revenueYoY` REAL,
                        `marginDeltaYoY` REAL,
                        `netDebtToEbit` REAL,
                        `netCashToMarketCap` REAL,
                        `shareDilution3y` REAL,
                        `normalizedEbit` REAL,
                        `ttmQuarter` TEXT,
                        `ttmNetIncome` REAL,
                        `ttmPreviousNetIncome` REAL,
                        `earningsYoy` REAL,
                        `earningsHistoryJson` TEXT,
                        `breakdownJson` TEXT,
                        `computedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`ticker`),
                        FOREIGN KEY(`ticker`) REFERENCES `companies`(`ticker`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_screener_results_qualityStatus_score` " +
                        "ON `screener_results` (`qualityStatus`, `score`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `sync_http_cache` (
                        `url` TEXT NOT NULL,
                        `etag` TEXT,
                        `lastModified` TEXT,
                        `checkedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`url`)
                    )
                    """.trimIndent(),
                )

                // Carry forward existing catalog & market snapshots from `assets`
                db.execSQL(
                    """
                    INSERT OR IGNORE INTO `companies` (
                        `ticker`, `market`, `name`, `cik`, `cvmCode`, `cnpj`,
                        `sector`, `industry`, `assetClass`, `currency`, `liquidity`,
                        `lastFundamentalsSyncAt`, `lastPriceSyncAt`, `syncStatus`, `lastError`
                    )
                    SELECT
                        a.`ticker`,
                        CASE WHEN a.`market` = 'BR' THEN 'B3' ELSE a.`market` END,
                        a.`name`,
                        a.`cik`,
                        NULL,
                        NULL,
                        a.`sector`,
                        a.`subsector`,
                        'NON_FINANCIAL',
                        CASE WHEN a.`market` = 'US' THEN 'USD' ELSE 'BRL' END,
                        f.`liquidity`,
                        NULL,
                        a.`priceUpdatedAt`,
                        'PENDING',
                        NULL
                    FROM `assets` a
                    LEFT JOIN `fundamentals` f ON a.`ticker` = f.`ticker`
                    """.trimIndent(),
                )

                db.execSQL(
                    """
                    INSERT OR IGNORE INTO `market_snapshots` (
                        `ticker`, `price`, `adjustedPriceHistoryJson`, `sharesOutstanding`,
                        `marketCap`, `dividendYieldTtm`, `lastSplitFactor`, `lastSplitDate`, `updatedAt`
                    )
                    SELECT
                        a.`ticker`,
                        a.`price`,
                        NULL,
                        f.`sharesOutstanding`,
                        a.`marketCap`,
                        f.`dividendYield`,
                        NULL,
                        NULL,
                        a.`priceUpdatedAt`
                    FROM `assets` a
                    LEFT JOIN `fundamentals` f ON a.`ticker` = f.`ticker`
                    """.trimIndent(),
                )
            }
        }
    }
}
