package com.lynchscreener.worker

import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * Thread-safe in-memory ring buffer of the last 20 sync events (triggers +
 * network errors), mirrored to Logcat under [TAG].
 */
object SyncEventLog {

    private const val TAG = "lynch_sync"

    private val _events = MutableStateFlow<List<String>>(emptyList())
    val events: StateFlow<List<String>> = _events

    private val timeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")

    fun log(message: String) {
        val stamp = LocalTime.now().format(timeFormatter)
        _events.update { current ->
            (listOf("[$stamp] $message") + current).take(20)
        }
        runCatching { android.util.Log.i(TAG, message) }
    }
}
