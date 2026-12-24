package com.sus7898.lrrviewer.data.api

import com.sus7898.lrrviewer.data.AppSettings
import kotlinx.coroutines.flow.StateFlow
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Checks where redirects lead. An OkHttp **network** interceptor sees every hop; [LrrAuthInterceptor] sees only the first
 * address. The `Location` is checked before OkHttp follows it, so the refused host is not even connected to.
 *
 * Requests of the updater start at GitHub, not at the configured server: their redirects to another host stay possible.
 */
class ServerGuardInterceptor(private val settings: StateFlow<AppSettings>) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.call().request().url
        violation(settings.value, original, chain.request().url)?.let { throw LrrException.Blocked(it) }
        val response = chain.proceed(chain.request())
        if (response.isRedirect) {
            val next = response.header("Location")?.let { chain.request().url.resolve(it) }
            val refused = next?.let { violation(settings.value, original, it) }
            if (refused != null) {
                response.close()
                throw LrrException.Blocked(refused)
            }
        }
        return response
    }

    companion object {
        /** Why a request that started at [original] must not go to [hop], or null when it may. */
        fun violation(settings: AppSettings, original: HttpUrl, hop: HttpUrl): String? {
            val base = LrrUrls.parseBase(settings.serverUrl)
            return when {
                !settings.allowCleartext && !hop.isHttps -> LrrAuthInterceptor.cleartextMessage(hop.host)
                original.isHttps && !hop.isHttps -> "암호화되지 않은 http 주소로 넘어가려는 응답을 막았습니다: ${hop.host}"
                // Same host only. Another port or http → https stays possible (a server that moves its visitors to HTTPS).
                base != null && LrrUrls.isSameServer(base, original) && hop.host != original.host ->
                    "서버가 다른 주소로 넘기려는 응답을 막았습니다: ${hop.host}"
                else -> null
            }
        }
    }
}
