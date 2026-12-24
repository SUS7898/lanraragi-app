package com.sus7898.lrrviewer.data.api

import com.sus7898.lrrviewer.data.AppSettings
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromJsonElement
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Thin client for the LANraragi HTTP API (https://sugoi.gitbook.io/lanraragi/api-documentation).
 * All numeric fields are parsed leniently; see [LenientSerializers.kt].
 */
class LrrApi(
    private val client: OkHttpClient,
    private val settings: StateFlow<AppSettings>,
    private val json: Json = LrrJson.instance,
) {

    // ------------------------------------------------------------------ URL helpers

    val baseUrl: String get() = LrrUrls.normalizeBaseUrl(settings.value.serverUrl)

    private fun base(): HttpUrl =
        LrrUrls.parseBase(settings.value.serverUrl) ?: throw LrrException.NotConfigured()

    private fun api(vararg segments: String): HttpUrl.Builder =
        base().newBuilder().addPathSegment("api").apply { segments.forEach { addPathSegment(it) } }

    private fun thumbSegment(id: String) = if (id.startsWith("TANK_")) "tankoubons" else "archives"

    fun thumbnailUrl(id: String): String =
        runCatching { api(thumbSegment(id), id, "thumbnail").build().toString() }.getOrDefault("")

    fun webReaderUrl(id: String): String =
        runCatching { base().newBuilder().addPathSegment("reader").addQueryParameter("id", id).build().toString() }
            .getOrDefault("")

    /** Absolute page URLs; [LrrUrls.BLOCKED_PAGE] for an address outside this server (that page shows an error). */
    fun resolvePages(paths: List<String>): List<String> = paths.map { LrrUrls.resolvePageUrl(baseUrl, it) ?: LrrUrls.BLOCKED_PAGE }

    /**
     * Small server-side thumbnail of page [page1] (1-based). `no_fallback=true` so a missing thumbnail answers 202
     * instead of a placeholder image that would get cached as if it were the page; call [queuePageThumbnails] first.
     */
    fun pageThumbnailUrl(id: String, page1: Int): String =
        runCatching {
            api("archives", id, "thumbnail").addQueryParameter("page", page1.toString()).addQueryParameter("no_fallback", "true").build().toString()
        }.getOrDefault("")

    // ------------------------------------------------------------------ transport

    /**
     * `execute()`, not `enqueue()`: queued calls would share the five connections per host with the images. A cancelled
     * coroutine cancels its GET, so a screen that is gone does not keep retrying (RetryInterceptor). Writes always run to
     * the end once started.
     */
    private suspend fun fetchText(request: Request): String = withContext(Dispatchers.IO) {
        val call = client.newCall(request)
        val canceller = if (request.method != "GET") null else launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            call.execute().use { response ->
                val body = response.body?.stringAtMost(MAX_API_BODY_BYTES).orEmpty()
                if (!response.isSuccessful) throw mapError(response.code, body)
                body
            }
        } catch (e: IOException) {
            ensureActive() // "Canceled" because of our own cancellation is not a network error
            throw e
        } finally {
            canceller?.cancel()
        }
    }

    private fun mapError(code: Int, body: String): LrrException {
        if (code == 401) return LrrException.Unauthorized()
        val detail = runCatching { json.decodeFromString<OperationResponse>(body).error }.getOrNull()
            ?: body.takeIf { it.isNotBlank() && it.length < 300 }
        return LrrException.HttpError(code, detail)
    }

    private suspend inline fun <reified T> getJson(url: HttpUrl): T =
        json.decodeFromString(fetchText(Request.Builder().url(url).get().build()))

    private suspend fun send(url: HttpUrl, method: String, body: RequestBody? = null): String {
        val requestBody = body ?: if (method == "GET") null else ByteArray(0).toRequestBody(null)
        return fetchText(Request.Builder().url(url).method(method, requestBody).build())
    }

    private fun decodeArchives(elements: List<JsonElement>): Pair<List<Archive>, Int> {
        var skipped = 0
        val items = elements.mapNotNull { el ->
            runCatching { json.decodeFromJsonElement<Archive>(el) }.getOrElse { skipped++; null }
        }
        return items to skipped
    }

    // ------------------------------------------------------------------ endpoints

    suspend fun info(): ServerInfo = getJson(api("info").build())

    /**
     * One page of results starting at server offset [start]. With a rating filter the server has no way to
     * express "rating >= N" (no OR in the filter syntax), so the full result set is requested (`start=-1`,
     * LANraragi 0.8.2+) and filtered here; such a page is always the last one.
     */
    suspend fun search(query: SearchQuery, start: Int): SearchPage {
        val url = api("search").apply {
            if (query.filter.isNotBlank()) addQueryParameter("filter", query.filter)
            if (query.category.isNotBlank()) addQueryParameter("category", query.category)
            addQueryParameter("start", if (query.hasRatingFilter) "-1" else start.toString())
            addQueryParameter("sortby", query.sortBy)
            addQueryParameter("order", query.order)
            addQueryParameter("newonly", query.newOnly.toString())
            addQueryParameter("untaggedonly", query.untaggedOnly.toString())
            addQueryParameter("hidecompleted", query.hideCompleted.toString())
            addQueryParameter("groupby_tanks", query.groupTanks.toString())
        }.build()
        val raw: RawSearchResult = getJson(url)
        val (items, skipped) = decodeArchives(raw.data)
        if (query.hasRatingFilter) {
            val rated = items.filter { (it.rating ?: 0) >= query.minRating }
            return SearchPage(rated, rated.size, raw.recordsTotal, skipped)
        }
        return SearchPage(items, raw.recordsFiltered, raw.recordsTotal, skipped)
    }

    suspend fun random(query: SearchQuery, count: Int = 1): List<Archive> {
        val url = api("search", "random").apply {
            addQueryParameter("count", count.toString())
            if (query.filter.isNotBlank()) addQueryParameter("filter", query.filter)
            if (query.category.isNotBlank()) addQueryParameter("category", query.category)
            addQueryParameter("newonly", query.newOnly.toString())
            addQueryParameter("untaggedonly", query.untaggedOnly.toString())
            addQueryParameter("hidecompleted", query.hideCompleted.toString())
            addQueryParameter("groupby_tanks", query.groupTanks.toString())
        }.build()
        val raw: RawSearchResult = getJson(url)
        return decodeArchives(raw.data).first
    }

    suspend fun metadata(id: String): Archive = getJson(api("archives", id, "metadata").build())

    /**
     * 🔑 Overwrites title/tags/summary. All three are always sent (from a fresh [metadata] read) so the server
     * cannot blank a field that was omitted; the values travel in a form body to avoid URL length limits.
     */
    suspend fun updateMetadata(id: String, title: String, tags: String, summary: String) {
        val body = FormBody.Builder()
            .add("title", title)
            .add("tags", tags)
            .add("summary", summary)
            .build()
        send(api("archives", id, "metadata").build(), "PUT", body)
    }

    /** 🔑 Sets the cover thumbnail to page [page1] (1-based). */
    suspend fun setThumbnail(id: String, page1: Int) =
        send(api("archives", id, "thumbnail").addQueryParameter("page", page1.coerceAtLeast(1).toString()).build(), "PUT")

    /**
     * Queues generation of every page thumbnail. Returns the minion job id, or null when they all exist already.
     * Throws [LrrException.HttpError] 404 on servers without page thumbnails.
     */
    suspend fun queuePageThumbnails(id: String): Int? {
        val body = send(api("archives", id, "files", "thumbnails").build(), "POST")
        return runCatching { json.decodeFromString<JobResponse>(body).job }.getOrDefault(-1).takeIf { it >= 0 }
    }

    /** Tag statistics for search suggestions (`minweight` drops one-off tags on big libraries). */
    suspend fun tagStats(minWeight: Int = 1): List<TagStat> =
        getJson(api("database", "stats").addQueryParameter("minweight", minWeight.toString()).addQueryParameter("hide_excluded_namespaces", "true").build())

    /** 🔑 Stores [rating] (1..5, null = clear) as a `rating:N` tag; title/summary are re-sent from a fresh read (overwrite API). */
    suspend fun setRating(id: String, rating: Int?) {
        val fresh = metadata(id)
        updateMetadata(id, fresh.title, Archive.tagsWithRating(fresh.tags, rating), fresh.summary.orEmpty())
    }

    /** Page list; also triggers server-side extraction when needed. */
    suspend fun files(id: String, force: Boolean = false): FilesResponse =
        getJson(api("archives", id, "files").apply { if (force) addQueryParameter("force", "true") }.build())

    suspend fun minionJob(jobId: Int): MinionJob = getJson(api("minion", jobId.toString()).build())

    suspend fun categories(): List<Category> = getJson(api("categories").build())

    /** ID of the static category linked to the bookmark (favourite) feature, or null when none is linked. */
    suspend fun bookmarkCategoryId(): String? =
        getJson<BookmarkLinkResponse>(api("categories", "bookmark_link").build()).category_id.takeIf { it.isNotBlank() }

    /** 🔑 Links the bookmark feature to a static category. */
    suspend fun setBookmarkCategory(categoryId: String) =
        send(api("categories", "bookmark_link", categoryId).build(), "PUT")

    /** 🔑 Creates a static category and returns its ID. */
    suspend fun createCategory(name: String, pinned: Boolean = false): String {
        val url = api("categories").apply {
            addQueryParameter("name", name)
            if (pinned) addQueryParameter("pinned", "1")
        }.build()
        val resp = json.decodeFromString<CategoryIdResponse>(send(url, "PUT"))
        if (resp.category_id.isBlank()) throw LrrException.HttpError(200, resp.error ?: "카테고리를 만들지 못했습니다.")
        return resp.category_id
    }

    /** 🔑 */
    suspend fun addToCategory(categoryId: String, arcid: String) =
        send(api("categories", categoryId, arcid).build(), "PUT")

    /** 🔑 */
    suspend fun removeFromCategory(categoryId: String, arcid: String) =
        send(api("categories", categoryId, arcid).build(), "DELETE")

    /** [page] is 1-based, as LANraragi counts pages read. */
    suspend fun updateProgress(id: String, page: Int) =
        send(api("archives", id, "progress", page.coerceAtLeast(1).toString()).build(), "PUT")

    suspend fun clearNew(id: String) = send(api("archives", id, "isnew").build(), "DELETE")

    suspend fun setNew(id: String) = send(api("archives", id, "isnew").build(), "PUT")

    // ------------------------------------------------------------------ server scan / maintenance (docs/design/2026-12-server-scan.md)

    /** 🔑 File watcher status. 404 on servers without the Shinobu API. */
    suspend fun shinobuStatus(): ShinobuStatus = getJson(api("shinobu").build())

    /** 🔑 Clears the filemap and restarts the watcher: every file of the content folder is checked again. */
    suspend fun shinobuRescan() = shinobuAction("rescan")

    /** 🔑 Restarts the watcher, which registers the files its filemap does not know yet (a differential scan). */
    suspend fun shinobuRestart() = shinobuAction("restart")

    private suspend fun shinobuAction(name: String) {
        val body = send(api("shinobu", name).build(), "POST")
        val r = json.decodeFromString<ShinobuAction>(body)
        if (!r.success) throw LrrException.HttpError(200, r.error.ifBlank { "서버가 파일 감시자를 시작하지 못했습니다." })
    }

    /** IDs of archives without tags (same rule as the web UI's batch tagging). */
    suspend fun untaggedIds(): List<String> = getJson(api("archives", "untagged").build())

    /** 🔑 Installed metadata plugins. */
    suspend fun metadataPlugins(): List<PluginInfo> = getJson(api("plugins", "metadata").build())

    /**
     * 🔑 Queues a run of plugin [namespace] on [arcid] and returns the Minion job id. The job only computes metadata
     * (see [MinionJobDetail]); applying it is up to the caller.
     */
    suspend fun queuePlugin(namespace: String, arcid: String): Int {
        val url = api("plugins", "queue")
            .addQueryParameter("plugin", namespace)
            .addQueryParameter("id", arcid)
            .addQueryParameter("priority", "0")
            .build()
        // send() outside runCatching: 401/404/405 and cancellation must reach the caller as they are.
        val body = send(url, "POST")
        val job = runCatching { json.decodeFromString<JobResponse>(body).job }.getOrDefault(-1)
        if (job < 0) throw LrrException.HttpError(200, "플러그인 작업을 만들지 못했습니다.")
        return job
    }

    /** 🔑 Full job info including the result (plugin output). */
    suspend fun minionJobDetail(jobId: Int): MinionJobDetail = getJson(api("minion", jobId.toString(), "detail").build())

    /** 🔑 Queues regeneration of missing ([force] = false) or all thumbnails; returns the Minion job id. */
    suspend fun regenThumbnails(force: Boolean): Int {
        val body = send(api("regen_thumbs").addQueryParameter("force", force.toString()).build(), "POST")
        val job = runCatching { json.decodeFromString<JobResponse>(body).job }.getOrDefault(-1)
        if (job < 0) throw LrrException.HttpError(200, "썸네일 작업을 만들지 못했습니다.")
        return job
    }

    /** 🔑 Discards the server's search cache. */
    suspend fun clearSearchCache() { send(api("search", "cache").build(), "DELETE") }

    /** Number of archives flagged NEW (`recordsFiltered` of a `newonly` search, one page). */
    suspend fun newCount(): Int = search(SearchQuery(newOnly = true, groupTanks = false), start = 0).filtered

    /** Ids of the tankoubons that contain archive [id]. Throws 404 on servers without this endpoint. */
    suspend fun tankoubonsOf(id: String): List<String> = getJson<ArchiveTankoubons>(api("archives", id, "tankoubons").build()).tankoubons

    /** Archive ids of tankoubon [id] in its own order, without their metadata. */
    suspend fun tankoubonOrder(id: String): List<String> {
        val r: TankoubonOrder = getJson(api("tankoubons", id).build())
        return r.result?.archives ?: r.archives
    }

    suspend fun tankoubon(id: String): Pair<TankoubonFull, List<Archive>> {
        val resp: TankoubonFullResponse = getJson(api("tankoubons", id, "full").build())
        val tank = resp.result ?: throw LrrException.HttpError(200, "묶음 정보가 비어 있습니다.")
        var archives = decodeArchives(tank.full_data).first
        if (archives.isEmpty() && tank.archives.isNotEmpty()) {
            archives = tank.archives.mapNotNull { aid -> runCatching { metadata(aid) }.getOrNull() }
        }
        return tank to archives
    }

    companion object {
        /**
         * One-off connection test with explicit credentials (used before settings are saved). Goes through the same checks as
         * every other request: "평문 HTTP 허용" off refuses an http address here too.
         */
        suspend fun probe(serverUrl: String, apiKey: String, allowCleartext: Boolean): ServerInfo = withContext(Dispatchers.IO) {
            val base = LrrUrls.parseBase(serverUrl)
                ?: throw IllegalArgumentException("서버 주소 형식이 올바르지 않습니다. 예: http://192.168.0.10:3000")
            val settings = MutableStateFlow(AppSettings(serverUrl = serverUrl, apiKey = apiKey, allowCleartext = allowCleartext))
            val client = OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .addInterceptor(LrrAuthInterceptor(settings))
                .addNetworkInterceptor(ServerGuardInterceptor(settings))
                .build()
            val req = Request.Builder()
                .url(base.newBuilder().addPathSegment("api").addPathSegment("info").build())
                .build()
            client.newCall(req).execute().use { r ->
                val body = r.body?.stringAtMost(MAX_API_BODY_BYTES).orEmpty()
                if (r.code == 401) throw LrrException.Unauthorized()
                if (!r.isSuccessful) throw LrrException.HttpError(r.code, body.take(200))
                LrrJson.instance.decodeFromString<ServerInfo>(body)
            }
        }
    }
}
