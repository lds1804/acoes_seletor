package com.lynchscreener.di

import android.content.Context
import androidx.room.Room
import androidx.work.WorkManager
import com.lynchscreener.data.local.AppDatabase
import com.lynchscreener.data.remote.CvmClient
import com.lynchscreener.data.remote.FundamentusClient
import com.lynchscreener.data.remote.PriceClient
import com.lynchscreener.data.remote.SecClient
import com.lynchscreener.data.repository.AssetRepository
import com.lynchscreener.data.repository.PortfolioRepository
import com.lynchscreener.data.repository.ScreenerRepository
import com.lynchscreener.data.repository.SyncSettings
import com.lynchscreener.domain.LynchScoringEngine
import com.lynchscreener.worker.SyncMonitor
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient

/**
 * Lightweight manual dependency graph. No framework, no codegen — plain
 * `by lazy` singletons. Exposes everything the workers and (in Etapa 3) the
 * ViewModels need.
 */
class AppContainer(context: Context) {

    private val appContext = context.applicationContext

    val database: AppDatabase by lazy {
        Room.databaseBuilder(appContext, AppDatabase::class.java, AppDatabase.NAME)
            .addMigrations(
                AppDatabase.MIGRATION_1_2,
                AppDatabase.MIGRATION_2_3,
                AppDatabase.MIGRATION_3_4,
                AppDatabase.MIGRATION_4_5,
                AppDatabase.MIGRATION_5_6,
                AppDatabase.MIGRATION_6_7,
            )
            .build()
    }

    val okHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    val scoringEngine: LynchScoringEngine by lazy { LynchScoringEngine() }

    val fundamentusClient: FundamentusClient by lazy { FundamentusClient(okHttp) }
    val secClient: SecClient by lazy { SecClient(okHttp) }
    val priceClient: PriceClient by lazy { PriceClient(okHttp) }
    val cvmClient: CvmClient by lazy { CvmClient(okHttp, appContext.cacheDir) }

    val repository: AssetRepository by lazy {
        AssetRepository(database.assetDao(), database.fundamentalsDao(), scoringEngine, database)
    }

    val screenerRepository: ScreenerRepository by lazy {
        ScreenerRepository(
            companyDao = database.companyDao(),
            periodDao = database.financialPeriodDao(),
            snapshotDao = database.marketSnapshotDao(),
            resultDao = database.screenerResultDao(),
            httpCacheDao = database.syncHttpCacheDao(),
            engine = scoringEngine,
            database = database,
        )
    }

    val portfolioRepository: PortfolioRepository by lazy {
        PortfolioRepository(database.portfolioPositionDao())
    }

    val syncSettings: SyncSettings by lazy { SyncSettings(appContext) }

    val syncMonitor: SyncMonitor by lazy { SyncMonitor(WorkManager.getInstance(appContext)) }
}
