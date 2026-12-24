package com.sus7898.lrrviewer.data

import com.sus7898.lrrviewer.data.api.ServerInfo
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Whether the app may ask the server to change something (rating, favourites, categories, NEW, cover, scan): one rule for
 * every screen. Holds the server info last read, whoever read it ([onServerInfo]).
 */
class WriteAccess(private val settings: StateFlow<AppSettings>) {

    private data class Known(val serverUrl: String, val info: ServerInfo)

    private val known = MutableStateFlow<Known?>(null)

    /** Null until the info of the server in the settings has been read. */
    val info: ServerInfo? get() = infoFor(settings.value, known.value)

    /** Without the server info an API key decides alone. */
    val allowed: Boolean get() = canWrite(settings.value, info)

    /** [allowed] now and after every change. */
    val changes: Flow<Boolean> = combine(settings, known) { s, k -> canWrite(s, infoFor(s, k)) }.distinctUntilChanged()

    /** [info] was read from [serverUrl], the `serverUrl` setting at the time of the request. */
    fun onServerInfo(serverUrl: String, info: ServerInfo) {
        // A late answer of a server that is no longer set must not push out what is known about the new one.
        if (serverUrl == settings.value.serverUrl) known.value = Known(serverUrl, info)
    }

    private fun infoFor(settings: AppSettings, known: Known?): ServerInfo? = known?.takeIf { it.serverUrl == settings.serverUrl }?.info

    companion object {
        const val NEEDS_KEY = "이 서버의 내용을 바꾸려면 API 키가 필요합니다. 설정 → 서버에서 입력하세요."

        /** A key, or a server without a password. An unknown server counts as protected. */
        fun canWrite(settings: AppSettings, info: ServerInfo?): Boolean =
            settings.apiKey.isNotBlank() || (info != null && !info.has_password)
    }
}
