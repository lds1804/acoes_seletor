package com.lynchscreener.worker

import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Live snapshot of the background sync queues. */
data class SyncStatus(
    val runningTasks: Int = 0,
    val enqueuedTasks: Int = 0,
) {
    val isSyncing: Boolean get() = runningTasks > 0
    val hasWork: Boolean get() = runningTasks + enqueuedTasks > 0

    /**
     * One-time work exists in the queue but none is running — usually waiting
     * for Wi-Fi (CVM) or charging. Sleeping periodic schedules are ignored.
     */
    val isWaiting: Boolean get() = runningTasks == 0 && enqueuedTasks > 0
}

/**
 * Observes WorkManager to expose a reactive [SyncStatus] for the UI.
 *
 * IMPORTANT: Periodic workers (`b3_table`, `prices`, etc.) remain in `ENQUEUED`
 * state forever between their 3h/6h/24h intervals. Counting them made the UI
 * permanently display "Aguardando condições — 5 tarefas na fila". Only non-periodic
 * (`periodicityInfo == null`) queued requests represent active pending sync batches.
 */
class SyncMonitor(workManager: WorkManager) {

    val status: Flow<SyncStatus> = workManager.getWorkInfosByTagFlow(SYNC_TAG)
        .map { infos ->
            SyncStatus(
                runningTasks = infos.count { it.state == WorkInfo.State.RUNNING },
                enqueuedTasks = infos.count { info ->
                    info.periodicityInfo == null &&
                        (info.state == WorkInfo.State.ENQUEUED || info.state == WorkInfo.State.BLOCKED)
                },
            )
        }
        .distinctUntilChanged()

    companion object {
        const val SYNC_TAG = "lynch_sync"
    }
}
