package com.sus7898.lrrviewer.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Whether requests to the LANraragi server are being repeated right now ([RetryInterceptor]). */
data class NetworkStatus(
    /** Highest repetition running at the moment: 0 = none, 1 = first retry. */
    val attempt: Int = 0,
    val maxAttempts: Int = 0,
) {
    val retrying: Boolean get() = attempt > 0

    /** Text of a loading screen: [normal], or that the server does not answer yet. */
    fun loadingText(normal: String): String =
        if (retrying) "서버 응답을 기다리는 중…(다시 시도 $attempt/$maxAttempts)" else normal
}

/** Collects the retries of all running requests into one [NetworkStatus]. Called from OkHttp threads. */
class NetworkStatusTracker {
    private val running = HashMap<Any, Int>()
    private val _status = MutableStateFlow(NetworkStatus())
    val status: StateFlow<NetworkStatus> = _status.asStateFlow()

    /** The request identified by [request] starts its repetition number [attempt] of at most [max]. */
    fun retrying(request: Any, attempt: Int, max: Int) = synchronized(running) {
        running[request] = attempt
        _status.value = NetworkStatus(running.values.max(), max)
    }

    /** [request] ended, with or without retries. */
    fun finished(request: Any) = synchronized(running) {
        if (running.remove(request) != null) {
            _status.value = if (running.isEmpty()) NetworkStatus() else NetworkStatus(running.values.max(), _status.value.maxAttempts)
        }
    }
}
