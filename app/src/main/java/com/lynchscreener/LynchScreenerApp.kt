package com.lynchscreener

import android.app.Application
import androidx.work.Configuration
import androidx.work.WorkManager
import com.lynchscreener.di.AppContainer
import com.lynchscreener.domain.LynchScoringEngine
import com.lynchscreener.domain.model.Market
import com.lynchscreener.worker.LynchWorkerFactory
import com.lynchscreener.worker.SyncEventLog
import com.lynchscreener.worker.SyncScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Application entry point.
 *
 * Builds the manual DI container ([AppContainer]) and initializes WorkManager
 * with a custom [LynchWorkerFactory] so workers receive their dependencies.
 * The default initializer is disabled in AndroidManifest.xml.
 */
class LynchScreenerApp : Application() {

    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)

        WorkManager.initialize(
            this,
            Configuration.Builder()
                .setWorkerFactory(LynchWorkerFactory(container))
                .build()
        )

        SyncScheduler.scheduleAll(this, container.syncSettings)
        startInitialSyncIfNeeded()
        migrateScoringIfNeeded()
    }

    private fun startInitialSyncIfNeeded() {
        appScope.launch {
            runCatching { container.repository.resetStuckSyncing() }
            val brWithPrice = runCatching {
                container.repository.countWithPrice(Market.BR)
            }.getOrDefault(0)
            SyncScheduler.triggerInitialIfNeeded(this@LynchScreenerApp, dataPresent = brWithPrice > 0)
        }
    }

    private fun migrateScoringIfNeeded() {
        val prefs = getSharedPreferences("sync_state", MODE_PRIVATE)
        val stored = prefs.getInt(KEY_SCORING_VERSION, 0)
        val current = LynchScoringEngine.SCORING_ENGINE_VERSION
        if (stored >= current) return

        appScope.launch {
            val rescored = runCatching { container.repository.rescoreAll() }.getOrNull() ?: return@launch
            SyncEventLog.log("Motor de score v$current: $rescored ativos recalculados")
            prefs.edit().putInt(KEY_SCORING_VERSION, current).apply()

            val pending = runCatching {
                container.repository.countPendingEarnings()
            }.getOrDefault(0)
            if (pending > 0) {
                SyncEventLog.log("CVM: $pending ativos pendentes — reingestão agendada")
                SyncScheduler.continueCvm(this@LynchScreenerApp)
            }
        }
    }

    private companion object {
        const val KEY_SCORING_VERSION = "scoring_engine_version"
    }
}
