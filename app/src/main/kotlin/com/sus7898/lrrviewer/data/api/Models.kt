package com.sus7898.lrrviewer.data.api

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

object LrrJson {
    val instance: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
    }
}

data class Tag(val namespace: String, val value: String) {
    val raw: String get() = if (namespace.isEmpty()) value else "$namespace:$value"
    override fun toString(): String = raw
}

data class TocEntry(val name: String, val page: Int)

@Serializable
data class Archive(
    val arcid: String,
    @Serializable(with = LenientStringSerializer::class) val title: String = "",
    @Serializable(with = LenientStringSerializer::class) val filename: String = "",
    val tags: String? = null,
    val summary: String? = null,
    @Serializable(with = LenientBooleanSerializer::class) val isnew: Boolean = false,
    val extension: String? = null,
    @Serializable(with = LenientIntSerializer::class) val progress: Int = 0,
    @Serializable(with = LenientIntSerializer::class) val pagecount: Int = 0,
    @Serializable(with = LenientLongSerializer::class) val lastreadtime: Long = 0L,
    @Serializable(with = LenientLongSerializer::class) val size: Long = 0L,
    val toc: JsonElement? = null,
) {
    val isTankoubon: Boolean get() = arcid.startsWith("TANK_")

    /** Never blank: the title, else the file name, else the id. */
    val displayTitle: String get() = title.ifBlank { filename.ifBlank { arcid } }

    val tagList: List<Tag>
        get() = parseTags(tags)

    /** Unix seconds from the `date_added` tag, or null when absent/garbled (never throws). */
    val dateAdded: Long?
        get() = tagList.firstOrNull { it.namespace == "date_added" }?.value?.trim()?.toLongOrNull()

    /** 1..5 from the `rating:N` tag (the rating convention of this app), or null when unrated. */
    val rating: Int? get() = ratingFromTags(tags)

    val isCompleted: Boolean get() = pagecount > 0 && progress >= pagecount

    /** What the server's `hidecompleted` hides: more than 85 % read. Tankoubons are never hidden. */
    val countsAsRead: Boolean get() = !isTankoubon && pagecount > 0 && progress > pagecount * 0.85

    val tocEntries: List<TocEntry>
        get() = (toc as? JsonArray)?.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            // `as?`, not `.jsonPrimitive`: that throws on an object or array, and one odd entry must not break the archive.
            val name = (o["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val pageValue = o["page"] as? JsonPrimitive
            val page = pageValue?.intOrNull ?: pageValue?.contentOrNull?.trim()?.toIntOrNull() ?: return@mapNotNull null
            TocEntry(name, page)
        }?.sortedBy { it.page } ?: emptyList()

    companion object {
        /** Tag namespace used to store the rating on the server (`rating:1` .. `rating:5`). */
        const val RATING_NAMESPACE = "rating"

        fun parseTags(tags: String?): List<Tag> =
            tags.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.map { raw ->
                val idx = raw.indexOf(':')
                if (idx > 0) Tag(raw.substring(0, idx).trim(), raw.substring(idx + 1).trim()) else Tag("", raw)
            }

        fun ratingFromTags(tags: String?): Int? =
            parseTags(tags).firstOrNull { it.namespace == RATING_NAMESPACE }?.value?.trim()?.toIntOrNull()?.takeIf { it in 1..5 }

        /** Returns the tag string with every `rating:*` tag removed and, when [rating] is 1..5, `rating:N` appended. */
        fun tagsWithRating(tags: String?, rating: Int?): String {
            val kept = parseTags(tags).filter { it.namespace != RATING_NAMESPACE }.map { it.raw }
            val all = if (rating != null && rating in 1..5) kept + "$RATING_NAMESPACE:$rating" else kept
            return all.joinToString(", ")
        }
    }
}

/** Raw search payload; items are decoded one-by-one so a single malformed entry cannot break the list. */
@Serializable
data class RawSearchResult(
    val data: List<JsonElement> = emptyList(),
    @Serializable(with = LenientIntSerializer::class) val draw: Int = 0,
    @Serializable(with = LenientIntSerializer::class) val recordsFiltered: Int = 0,
    @Serializable(with = LenientIntSerializer::class) val recordsTotal: Int = 0,
)

/**
 * One page of search results. [fetched] is the number of raw server rows this page covered
 * (decoded + skipped), i.e. what the next `start` offset must advance by.
 */
data class SearchPage(val items: List<Archive>, val filtered: Int, val total: Int, val skipped: Int) {
    val fetched: Int get() = items.size + skipped
}

@Serializable
data class ServerInfo(
    @Serializable(with = LenientStringSerializer::class) val name: String = "LANraragi",
    @Serializable(with = LenientStringSerializer::class) val motd: String = "",
    @Serializable(with = LenientStringSerializer::class) val version: String = "",
    @Serializable(with = LenientStringSerializer::class) val version_name: String = "",
    @Serializable(with = LenientBooleanSerializer::class) val has_password: Boolean = false,
    @Serializable(with = LenientBooleanSerializer::class) val nofun_mode: Boolean = false,
    @Serializable(with = LenientIntSerializer::class) val archives_per_page: Int = 100,
    @Serializable(with = LenientBooleanSerializer::class) val server_resizes_images: Boolean = false,
    @Serializable(with = LenientBooleanSerializer::class) val server_tracks_progress: Boolean = false,
    @Serializable(with = LenientBooleanSerializer::class) val authenticated_progress: Boolean = false,
    @Serializable(with = LenientIntSerializer::class) val total_archives: Int = 0,
    @Serializable(with = LenientIntSerializer::class) val total_pages_read: Int = 0,
)

@Serializable
data class FilesResponse(
    val pages: List<String> = emptyList(),
    @Serializable(with = LenientIntSerializer::class) val job: Int = -1,
)

@Serializable
data class MinionJob(
    @Serializable(with = LenientStringSerializer::class) val state: String = "",
    @Serializable(with = LenientStringSerializer::class) val task: String = "",
    val error: String? = null,
)

/** `GET /api/shinobu` 🔑 — the file watcher. `is_alive` is 0/1. */
@Serializable
data class ShinobuStatus(
    @Serializable(with = LenientBooleanSerializer::class) val is_alive: Boolean = false,
    @Serializable(with = LenientIntSerializer::class) val pid: Int = 0,
    @Serializable(with = LenientBooleanSerializer::class) val success: Boolean = false,
)

/**
 * `POST /api/shinobu/restart|rescan` 🔑. The server can answer HTTP 200 with `success: 0` (watcher not started). A body
 * without `success` counts as done.
 */
@Serializable
data class ShinobuAction(
    @Serializable(with = LenientBooleanSerializer::class) val success: Boolean = true,
    @Serializable(with = LenientStringSerializer::class) val error: String = "",
)

/** `GET /api/plugins/{type}` 🔑 row; unknown keys (icon, parameters, registry, …) are ignored. */
@Serializable
data class PluginInfo(
    @Serializable(with = LenientStringSerializer::class) val namespace: String = "",
    @Serializable(with = LenientStringSerializer::class) val name: String = "",
    @Serializable(with = LenientStringSerializer::class) val description: String = "",
    @Serializable(with = LenientStringSerializer::class) val author: String = "",
    @Serializable(with = LenientStringSerializer::class) val version: String = "",
    @Serializable(with = LenientStringSerializer::class) val type: String = "",
    /** Description of the optional one-shot argument (e.g. a gallery URL); "" when the plugin takes none. */
    @Serializable(with = LenientStringSerializer::class) val oneshot_arg: String = "",
)

/**
 * `GET /api/minion/{job}/detail` 🔑 — the full Minion job, of which only the state and the result matter here.
 * A plugin run (`run_plugin`) always ends `finished`; whether the plugin worked is in `result.success`
 * and its output (`new_tags`, `title`, `summary`) in `result.data`. The server does **not** write those to the archive.
 */
@Serializable
data class MinionJobDetail(
    @Serializable(with = LenientStringSerializer::class) val state: String = "",
    @Serializable(with = LenientStringSerializer::class) val task: String = "",
    /** Job arguments; for `run_plugin`: [namespace, arcid, one-shot arg]. */
    val args: List<JsonElement> = emptyList(),
    val result: JsonElement? = null,
) {
    /** Argument [i] as text, or null. */
    fun arg(i: Int): String? = (args.getOrNull(i) as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content

    /** True when this is the plugin run of [arcid] (guards against applying another job's result). */
    fun isPluginRunFor(arcid: String): Boolean = task == "run_plugin" && arg(1) == arcid

    private val resultObject: JsonObject? get() = result as? JsonObject
    private val data: JsonObject? get() = resultObject?.get("data") as? JsonObject

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content

    /** `result.success` (0/1, "1", true); false when absent. */
    val pluginSucceeded: Boolean
        get() = when (resultObject?.text("success")?.trim()?.lowercase()) {
            "1", "true" -> pluginError == null
            else -> false
        }

    val pluginError: String?
        get() = resultObject?.text("error")?.takeIf { it.isNotBlank() } ?: data?.text("error")?.takeIf { it.isNotBlank() }

    /** Tags the plugin found that the archive does not have yet ("" = none). */
    val newTags: String get() = data?.text("new_tags").orEmpty().trim().trim(',').trim()
    val newTitle: String? get() = data?.text("title")?.trim()?.takeIf { it.isNotEmpty() }
    val newSummary: String? get() = data?.text("summary")
}

@Serializable
data class Category(
    val id: String,
    @Serializable(with = LenientStringSerializer::class) val name: String = "",
    @Serializable(with = LenientBooleanSerializer::class) val pinned: Boolean = false,
    val search: String? = null,
    val archives: List<String> = emptyList(),
) {
    val isDynamic: Boolean get() = !search.isNullOrBlank()
}

/** `GET /api/categories/bookmark_link`: `category_id` is "" when the bookmark feature is not linked to a category. */
@Serializable
data class BookmarkLinkResponse(
    @Serializable(with = LenientStringSerializer::class) val category_id: String = "",
    @Serializable(with = LenientBooleanSerializer::class) val success: Boolean = false,
)

/** `GET /api/database/stats` row. */
@Serializable
data class TagStat(
    @Serializable(with = LenientStringSerializer::class) val namespace: String = "",
    @Serializable(with = LenientStringSerializer::class) val text: String = "",
    @Serializable(with = LenientIntSerializer::class) val weight: Int = 0,
) {
    val raw: String get() = if (namespace.isBlank()) text else "$namespace:$text"
}

/** 202 responses that queue a minion job (`{job, operation, success}`); `job` < 0 when nothing was queued. */
@Serializable
data class JobResponse(
    @Serializable(with = LenientIntSerializer::class) val job: Int = -1,
    @Serializable(with = LenientBooleanSerializer::class) val success: Boolean = false,
)

/** Response of `PUT /api/categories` (create). */
@Serializable
data class CategoryIdResponse(
    @Serializable(with = LenientStringSerializer::class) val category_id: String = "",
    @Serializable(with = LenientBooleanSerializer::class) val success: Boolean = false,
    val error: String? = null,
)

@Serializable
data class TankoubonFullResponse(val result: TankoubonFull? = null)

@Serializable
data class TankoubonFull(
    @Serializable(with = LenientStringSerializer::class) val id: String = "",
    @Serializable(with = LenientStringSerializer::class) val name: String = "",
    val summary: String? = null,
    val tags: String? = null,
    val archives: List<String> = emptyList(),
    val full_data: List<JsonElement> = emptyList(),
)

/** `GET /api/archives/{id}/tankoubons`: ids of the tankoubons that contain the archive. */
@Serializable
data class ArchiveTankoubons(val tankoubons: List<String> = emptyList())

/** `GET /api/tankoubons/{id}`: only the archive order matters here. Older servers wrap everything in `result`. */
@Serializable
data class TankoubonOrder(val archives: List<String> = emptyList(), val result: TankoubonFull? = null)

@Serializable
data class OperationResponse(
    @Serializable(with = LenientStringSerializer::class) val operation: String = "",
    @Serializable(with = LenientBooleanSerializer::class) val success: Boolean = false,
    val error: String? = null,
    val successMessage: String? = null,
)

/** Parameters of `GET /api/search`. */
data class SearchQuery(
    val filter: String = "",
    val category: String = "",
    val sortBy: String = "date_added",
    val order: String = "desc",
    val newOnly: Boolean = false,
    val untaggedOnly: Boolean = false,
    val hideCompleted: Boolean = false,
    val groupTanks: Boolean = true,
    /** 0 = off; otherwise only archives whose `rating:N` tag is >= this value are returned (filtered client-side). */
    val minRating: Int = 0,
) {
    val hasRatingFilter: Boolean get() = minRating in 1..5

    companion object {
        /**
         * `sortby` accepts the special keys `title` / `lastread` / `date_added` and otherwise any tag namespace;
         * [SORT_OPTIONS] lists the built-in choices, any other namespace can be typed by the user.
         */
        val SORT_OPTIONS: List<Pair<String, String>> = listOf(
            "date_added" to "추가일",
            "title" to "제목",
            "lastread" to "최근 읽음",
            Archive.RATING_NAMESPACE to "평점",
            "artist" to "작가",
            "series" to "시리즈",
            "group" to "그룹",
        )

        fun sortLabel(key: String): String = SORT_OPTIONS.firstOrNull { it.first == key }?.second ?: key
    }
}
