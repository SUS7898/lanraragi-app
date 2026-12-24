package com.sus7898.lrrviewer.data

import com.sus7898.lrrviewer.data.api.Archive
import com.sus7898.lrrviewer.data.api.LrrApi
import com.sus7898.lrrviewer.data.api.SearchQuery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What to read after an archive: the next volume by the order of its tankoubon, else by the number in its title
 * ([SeriesTitle]), else the next entry of the list it was opened from. Best effort: a lookup that fails or takes too long
 * (GETs are repeated on a bad network) silently falls through to the list. The list may run the other way (newest first), so
 * earlier volumes of the same series are passed over there; with nothing left there is no next archive.
 */
class NextArchiveResolver(private val api: LrrApi, private val timeoutMs: Long = TIMEOUT_MS) {

    data class Next(val archive: Archive, val isVolume: Boolean)

    /** [title] = the archive's title, null when its metadata could not be read. */
    suspend fun resolve(arcid: String, title: String?, queue: List<String>): Next? {
        val current = title?.let(SeriesTitle::parse)
        val earlier = HashSet<String>()
        val volume = withTimeoutOrNull(timeoutMs) {
            attempt { fromTankoubon(arcid, earlier) } ?: current?.let { attempt { fromTitle(arcid, it, earlier) } }
        }
        if (volume != null) return Next(volume, isVolume = true)
        return fromQueue(following(queue, arcid).filter { it !in earlier }, current)?.let { Next(it, isVolume = false) }
    }

    /** [ids] = what comes after this archive in the list. */
    private suspend fun fromQueue(ids: List<String>, current: SeriesTitle?): Archive? {
        if (current == null) {
            val id = ids.firstOrNull() ?: return null
            return withTimeoutOrNull(timeoutMs) { attempt { api.metadata(id) } } ?: Archive(arcid = id)
        }
        return withTimeoutOrNull(timeoutMs) {
            ids.take(MAX_CANDIDATES).firstNotNullOfOrNull { id ->
                // One whose title cannot be read is passed over too: it may be an earlier volume.
                attempt { api.metadata(id) }?.takeUnless { a -> SeriesTitle.parse(a.displayTitle)?.let(current::isPrecededBy) == true }
            }
        }
    }

    /** Collects what comes before [arcid] in [earlier]. */
    private suspend fun fromTankoubon(arcid: String, earlier: MutableSet<String>): Archive? {
        for (tank in api.tankoubonsOf(arcid)) {
            val order = api.tankoubonOrder(tank)
            val next = nextIn(order, arcid)
            if (next != null) return api.metadata(next)
            if (arcid in order) earlier += order.takeWhile { it != arcid }
        }
        return null
    }

    /** Collects the volumes up to [current] in [earlier], as far as it sees them. */
    private suspend fun fromTitle(arcid: String, current: SeriesTitle, earlier: MutableSet<String>): Archive? {
        // Not grouped: volumes inside a tankoubon would be hidden behind it. The server sorts titles naturally (2 before 10).
        val query = SearchQuery(filter = current.searchTerm, sortBy = "title", order = "asc", groupTanks = false)
        var start = 0
        repeat(MAX_PAGES) {
            val page = api.search(query, start)
            val numbered = page.items
                .filter { it.arcid != arcid && !it.isTankoubon }
                .mapNotNull { a -> SeriesTitle.parse(a.displayTitle)?.let { a to it } }
            numbered.forEach { (a, t) -> if (current.isPrecededBy(t)) earlier += a.arcid }
            val next = numbered
                .filter { (_, t) -> current.isFollowedBy(t) }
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

        /** Entries of the list whose titles are looked at. */
        private const val MAX_CANDIDATES = 30

        /** The entry after [current] in [ids], skipping tankoubons; null when there is none or [current] is not in the list. */
        fun nextIn(ids: List<String>, current: String): String? = following(ids, current).firstOrNull()

        private fun following(ids: List<String>, current: String): List<String> {
            val i = ids.indexOf(current)
            return if (i < 0) emptyList() else ids.drop(i + 1).filter { !it.startsWith("TANK_") }
        }

        /**
         * [queue] for the reader that follows [current] with [next]. A volume from outside the list goes in behind [current];
         * when it lies before [current] (a list with the newest first), [current] goes away, or it would come up again after it.
         */
        fun queueWith(queue: List<String>, current: String, next: String): List<String> {
            val i = queue.indexOf(current)
            val n = queue.indexOf(next)
            return when {
                i < 0 -> queue
                n < 0 -> queue.subList(0, i + 1) + next + queue.subList(i + 1, queue.size)
                n < i -> queue - current
                else -> queue
            }
        }
    }
}
