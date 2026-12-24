package com.sus7898.lrrviewer.data

import com.sus7898.lrrviewer.data.api.Archive
import com.sus7898.lrrviewer.data.api.LrrApi
import com.sus7898.lrrviewer.data.api.SearchQuery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What to read after an archive: the next volume by the order of its tankoubon, else by the number in its title
 * ([SeriesTitle]), else the next entry of the list it was opened from. Best effort: a lookup that fails or takes too long
 * (GETs are repeated on a bad network) silently falls through to the list.
 */
class NextArchiveResolver(private val api: LrrApi, private val timeoutMs: Long = TIMEOUT_MS) {

    data class Next(val archive: Archive, val isVolume: Boolean)

    /** [title] = the archive's title, null when its metadata could not be read. */
    suspend fun resolve(arcid: String, title: String?, queue: List<String>): Next? {
        val volume = withTimeoutOrNull(timeoutMs) {
            attempt { fromTankoubon(arcid) } ?: title?.let { attempt { fromTitle(arcid, it) } }
        }
        if (volume != null) return Next(volume, isVolume = true)
        val nextId = nextIn(queue, arcid) ?: return null
        val archive = withTimeoutOrNull(timeoutMs) { attempt { api.metadata(nextId) } }
        return Next(archive ?: Archive(arcid = nextId), isVolume = false)
    }

    private suspend fun fromTankoubon(arcid: String): Archive? {
        for (tank in api.tankoubonsOf(arcid)) {
            val next = nextIn(api.tankoubonOrder(tank), arcid) ?: continue
            return api.metadata(next)
        }
        return null
    }

    private suspend fun fromTitle(arcid: String, title: String): Archive? {
        val current = SeriesTitle.parse(title) ?: return null
        // Not grouped: volumes inside a tankoubon would be hidden behind it. The server sorts titles naturally (2 before 10).
        val query = SearchQuery(filter = current.searchTerm, sortBy = "title", order = "asc", groupTanks = false)
        var start = 0
        repeat(MAX_PAGES) {
            val page = api.search(query, start)
            val next = page.items
                .filter { it.arcid != arcid && !it.isTankoubon }
                .mapNotNull { a -> SeriesTitle.parse(a.displayTitle)?.takeIf(current::isFollowedBy)?.let { a to it } }
                // The same number twice, e.g. two translations: rather the one labelled like this book.
                .minWithOrNull(compareBy({ it.second.number }, { it.second.tail != current.tail }))
            if (next != null) return next.first
            start += page.fetched
            if (page.fetched == 0 || start >= page.filtered) return null
        }
        return null
    }

    private suspend fun <T> attempt(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e // also the timeout
    } catch (e: Exception) {
        null
    }

    companion object {
        private const val TIMEOUT_MS = 8_000L

        /** Result pages looked through; a series is rarely longer than one (`archives_per_page`, usually 100). */
        private const val MAX_PAGES = 3

        /** The entry after [current] in [ids], skipping tankoubons; null when there is none or [current] is not in the list. */
        fun nextIn(ids: List<String>, current: String): String? {
            val i = ids.indexOf(current)
            if (i < 0) return null
            return ids.drop(i + 1).firstOrNull { !it.startsWith("TANK_") }
        }

        /** [queue] for the reader that follows [current] with [next]: a volume from outside the list goes in behind [current]. */
        fun queueWith(queue: List<String>, current: String, next: String): List<String> {
            val i = queue.indexOf(current)
            return if (next in queue || i < 0) queue else queue.subList(0, i + 1) + next + queue.subList(i + 1, queue.size)
        }
    }
}
