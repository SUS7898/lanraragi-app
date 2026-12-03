package com.sus7898.lrrviewer.data

import coil3.intercept.Interceptor
import coil3.request.ImageResult
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One holder per key at a time. A key's lock exists only while someone holds or waits for it. */
class KeyedMutex {
    private class Entry {
        val mutex = Mutex()
        var users = 0
    }

    private val entries = HashMap<String, Entry>()

    /** Number of keys currently held or waited for. */
    val activeKeys: Int get() = synchronized(entries) { entries.size }

    suspend fun <T> withLock(key: String, block: suspend () -> T): T {
        val entry = synchronized(entries) { entries.getOrPut(key) { Entry() }.also { it.users++ } }
        try {
            return entry.mutex.withLock { block() }
        } finally {
            synchronized(entries) { if (--entry.users == 0) entries.remove(key) }
        }
    }
}

/**
 * Runs image requests for the same URL one after another. The reader, the prefetch and the size probe often want the
 * same page at once and Coil does not merge them: each would download the whole file, and a late response re-opens the
 * finished disk cache entry for writing. While it is open, telephoto's openSnapshot() right after a successful load
 * returns null (docs/TROUBLESHOOTING.md I-2). Waiting here turns the later requests into plain disk cache hits.
 */
class SingleFlightInterceptor : Interceptor {
    private val locks = KeyedMutex()

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult =
        locks.withLock(chain.request.data.toString()) { chain.proceed() }
}
