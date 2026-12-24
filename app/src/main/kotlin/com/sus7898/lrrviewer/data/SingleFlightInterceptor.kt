package com.sus7898.lrrviewer.data

import coil3.Extras
import coil3.getExtra
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.ImageResult
import com.sus7898.lrrviewer.data.api.LrrException
import com.sus7898.lrrviewer.data.api.LrrUrls
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.io.IOException

/** One holder per key at a time. A key's lock exists only while someone holds or waits for it. */
class KeyedMutex {
    private class Entry {
        val mutex = Mutex()
        var users = 0

        /** Failure of an earlier holder, for those who were waiting behind it. Guarded by [mutex]. */
        var failure: Throwable? = null
    }

    private val entries = HashMap<String, Entry>()

    /** Number of keys currently held or waited for. */
    val activeKeys: Int get() = synchronized(entries) { entries.size }

    suspend fun <T> withLock(key: String, block: suspend () -> T): T = withLock<T>(key, { null }, { throw it }, block)

    /**
     * Like the plain version, but when [failureOf] finds a failure in a holder's result, everyone waiting for [key] at that
     * moment gets [failed] of it instead of running [block]. Whoever comes after they are gone starts afresh.
     */
    suspend fun <T> withLock(key: String, failureOf: (T) -> Throwable?, failed: (Throwable) -> T, block: suspend () -> T): T {
        val entry = synchronized(entries) { entries.getOrPut(key) { Entry() }.also { it.users++ } }
        try {
            return entry.mutex.withLock {
                val earlier = entry.failure
                if (earlier != null) failed(earlier) else block().also { entry.failure = failureOf(it) }
            }
        } finally {
            synchronized(entries) { if (--entry.users == 0) entries.remove(key) }
        }
    }
}

/**
 * Order of the image requests, free of Coil types for the tests:
 * - Requests for the same URL run one after another ([KeyedMutex]). When the first one fails, those waiting fail with it:
 *   each would wait for the same dead connection again, minutes in total.
 * - At most [prefetchLimit] prefetches run at once, so pages ahead leave connections (OkHttp: five per host) and
 *   bandwidth to the page on screen. A prefetch waits for its turn **before** it takes the URL: a page the reader turns to
 *   while its prefetch is still queued loads at once.
 */
class PageRequestQueue(prefetchLimit: Int = 2) {
    private val urls = KeyedMutex()
    private val prefetches = Semaphore(prefetchLimit)

    suspend fun <T> run(url: String, prefetch: Boolean, failureOf: (T) -> Throwable?, failed: (Throwable) -> T, block: suspend () -> T): T =
        if (prefetch) prefetches.withPermit { urls.withLock(url, failureOf, failed, block) } else urls.withLock(url, failureOf, failed, block)
}

private val prefetchKey = Extras.Key(default = false)

/** Marks a request for a page nobody looks at yet. The mark stays inside the app; it is not an HTTP header. */
fun ImageRequest.Builder.markPrefetch(): ImageRequest.Builder = apply { extras[prefetchKey] = true }

/**
 * Runs image requests for the same URL one after another. The reader, the prefetch and the size probe often want the
 * same page at once and Coil does not merge them: each would download the whole file, and a late response re-opens the
 * finished disk cache entry for writing. While it is open, telephoto's openSnapshot() right after a successful load
 * returns null (docs/TROUBLESHOOTING.md I-2). Waiting here turns the later requests into plain disk cache hits.
 * The rules are in [PageRequestQueue].
 */
class SingleFlightInterceptor : Interceptor {
    private val queue = PageRequestQueue()

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        fun failed(e: Throwable): ImageResult = ErrorResult(image = null, request = chain.request, throwable = e)
        val url = chain.request.data.toString()
        if (url == LrrUrls.BLOCKED_PAGE) return failed(LrrException.Blocked("다른 서버를 가리키는 페이지 주소라 열지 않았습니다."))
        return queue.run(
            url = url,
            prefetch = chain.request.getExtra(prefetchKey),
            // Only the network: a file that one decoder rejects may be fine for the next request.
            failureOf = { result -> (result as? ErrorResult)?.throwable as? IOException },
            failed = ::failed,
            block = { chain.proceed() },
        )
    }
}
