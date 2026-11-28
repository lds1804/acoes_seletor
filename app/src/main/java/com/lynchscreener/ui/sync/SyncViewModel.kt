package com.lynchscreener.ui.sync

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lynchscreener.data.repository.AssetRepository
import com.lynchscreener.data.repository.SyncSettings
import com.lynchscreener.data.repository.SyncSnapshot
import com.lynchscreener.data.repository.ThemeMode
import com.lynchscreener.worker.DeviceConditions
import com.lynchscreener.worker.SyncEventLog
import com.lynchscreener.worker.SyncMonitor
import com.lynchscreener.worker.SyncProgress
import com.lynchscreener.worker.SyncScheduler
import com.lynchscreener.worker.SyncStatus
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive

data class SyncUiState(
    val wifiOnly: Boolean = true,
    val chargingOnly: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.DARK,
    val snapshot: SyncSnapshot? = null,
    val syncStatus: SyncStatus = SyncStatus(),
    val logLines: List<String> = emptyList(),
    /** Live byte progress of the heavy CVM download, if any. */
    val download: SyncProgress.State = SyncProgress.State(),
    /** Battery / network state, so a stalled queue can explain itself. */
    val conditions: DeviceConditions? = null,
)

class SyncViewModel(
    repository: AssetRepository,
    private val syncSettings: SyncSettings,
    syncMonitor: SyncMonitor,
    private val app: Application,
) : ViewModel() {

    private val wifiOnly = MutableStateFlow(syncSettings.wifiOnly)
    private val chargingOnly = MutableStateFlow(syncSettings.chargingOnly)

    private val logLinesFlow = combine(SyncEventLog.events, repository.observeErrors()) { events, errs ->
        val errLines = errs.map { "${it.ticker}: ${it.lastError ?: "erro"}" }
        (events + errLines).distinct().take(30)
    }

    /** Only reads battery/network while the Sync screen is actively observed. */
    private val conditionsFlow = flow {
        while (currentCoroutineContext().isActive) {
            emit(runCatching { DeviceConditions.read(app) }.getOrNull())
            delay(4_000)
        }
    }

    val uiState: StateFlow<SyncUiState> =
        combine(
            combine(wifiOnly, chargingOnly, syncSettings.themeMode) { w, c, t -> Triple(w, c, t) },
            combine(repository.observeSyncSnapshot(), syncMonitor.status, SyncProgress.state) { s, status, download ->
                Triple(s, status, download)
            },
            logLinesFlow,
            conditionsFlow,
        ) { (w, c, theme), (s, status, download), log, cond ->
            SyncUiState(
                wifiOnly = w,
                chargingOnly = c,
                themeMode = theme,
                snapshot = s,
                syncStatus = status,
                logLines = log,
                download = download,
                conditions = cond,
            )
        }.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            SyncUiState(
                wifiOnly = syncSettings.wifiOnly,
                chargingOnly = syncSettings.chargingOnly,
                themeMode = syncSettings.themeMode.value,
            ),
        )

    fun setWifiOnly(value: Boolean) {
        wifiOnly.value = value
        syncSettings.wifiOnly = value
        SyncScheduler.scheduleAll(app, syncSettings, updateExisting = true)
    }

    fun setChargingOnly(value: Boolean) {
        chargingOnly.value = value
        syncSettings.chargingOnly = value
        SyncScheduler.scheduleAll(app, syncSettings, updateExisting = true)
    }

    fun setThemeMode(mode: ThemeMode) {
        syncSettings.setThemeMode(mode)
    }

    fun triggerNow() {
        SyncScheduler.triggerNow(app)
    }
}
