package com.sus7898.lrrviewer.data

import com.sus7898.lrrviewer.data.api.LrrException
import com.sus7898.lrrviewer.data.api.LrrUrls
import kotlinx.coroutines.flow.StateFlow
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ProtocolException
import java.net.SocketTimeoutException
import java.net.UnknownServiceException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/**
 * Repeats a failed **GET** to the configured server: a NAS waking up, a train tunnel, a reverse proxy without its backend.
 * Other methods and other hosts pass through untouched: a PUT/POST/DELETE may have reached the server although the answer
 * was lost.
 *
 * OkHttp application interceptor, added after [LrrAuthInterceptor][com.sus7898.lrrviewer.data.api.LrrAuthInterceptor] (a
 * request refused there never gets here). OkHttp's own `retryOnConnectionFailure` works below: it only moves on to another
 * address of the host or replaces a stale pooled connection, and never repeats a request that timed out waiting for an answer.
 *
 * [budgetMs] keeps the waits from adding up: after that much time since the first attempt no new one starts. So a
 * connection that never opens (15 s each) is tried three times (15+1+15+3+15 = 49 s), while an answer that never comes (60 s
 * read timeout) is not asked for again. Longest possible wait: docs/TROUBLESHOOTING.md §M-1.
 */
class RetryInterceptor(
    private val settings: StateFlow<AppSettings>,
    private val tracker: NetworkStatusTracker,
    private val delaysMs: List<Long> = listOf(1_000, 3_000),
    private val budgetMs: Long = 45_000,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val base = LrrUrls.parseBase(settings.value.serverUrl)
        if (request.method != "GET" || base == null || !LrrUrls.isSameServer(base, request.url)) return chain.proceed(request)

        val token = Any()
        val startedAt = nowMs()
        var retries = 0
        try {
            while (true) {
                var response: Response? = null
                var failure: IOException? = null
                try {
                    response = chain.proceed(request)
                } catch (e: IOException) {
                    failure = e
                }
                val temporary = if (failure != null) isTemporary(failure) else isTemporary(response!!)
                val mayRetry = retries < delaysMs.size && nowMs() - startedAt < budgetMs && !chain.call().isCanceled()
                if (!temporary || !mayRetry) return response ?: throw failure!!

                response?.close()
                retries++
                tracker.retrying(token, retries, delaysMs.size)
                pause(chain.call(), delaysMs[retries - 1])
            }
        } finally {
            tracker.finished(token)
        }
    }

    private fun isTemporary(response: Response): Boolean =
        // Without a network response OkHttp made the 504 up itself (`only-if-cached`): nothing was asked, nothing will change.
        response.code in 502..504 && response.networkResponse != null

    private fun isTemporary(e: IOException): Boolean = when (e) {
        is LrrException -> false // refused by the app itself
        is ProtocolException, is UnknownServiceException, is SSLPeerUnverifiedException -> false
        is SSLHandshakeException -> e.cause !is CertificateException
        is InterruptedIOException -> e is SocketTimeoutException
        else -> true
    }

    /** Sleeps in short steps, so a cancelled request (page scrolled away, screen left) gives its thread back at once. */
    private fun pause(call: Call, ms: Long) {
        val until = nowMs() + ms
        while (true) {
            if (call.isCanceled()) throw IOException("Canceled")
            val left = until - nowMs()
            if (left <= 0) return
            try {
                Thread.sleep(minOf(left, 50))
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException("interrupted")
            }
        }
    }
}
