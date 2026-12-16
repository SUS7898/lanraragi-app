package com.sus7898.lrrviewer.data

import com.sus7898.lrrviewer.data.api.LrrApi
import com.sus7898.lrrviewer.data.api.LrrException
import com.sus7898.lrrviewer.data.api.PluginInfo
import com.sus7898.lrrviewer.data.api.ServerInfo
import com.sus7898.lrrviewer.data.api.ShinobuStatus
import com.sus7898.lrrviewer.data.api.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * "서버 스캔·정리" (docs/design/2026-12-server-scan.md): content-folder rescan, metadata plugins on untagged archives,
 * thumbnail regeneration, search cache. Every job runs on the server; this class triggers them and follows their progress.
 *
 * Lives in AppGraph so the state survives leaving the screen. Status polling (rescan count, thumbnail job) runs only while
 * the screen is visible ([pollWhileVisible]); a tagging run keeps going on [scope] because the server only computes the
 * tags and this class writes them (see [MinionJobDetail][com.sus7898.lrrviewer.data.api.MinionJobDetail]).
 * Pure Kotlin + coroutines (no Android) so it runs in JVM tests.
 */
class ServerScanController(
    private val api: LrrApi,
    private val settings: StateFlow<AppSettings>,
    private val scope: CoroutineScope,
    private val rescanIntervalMs: Long = 3_000,
    private val jobIntervalMs: Long = 2_000,
    private val rescanTimeoutMs: Long = 10 * 60_000L,
    private val tagJobTimeoutMs: Long = 5 * 60_000L,
    private val now: () -> Long = System::currentTimeMillis,
) {
    sealed interface Watcher {
        data object Unknown : Watcher
        /** Old server: no `/api/shinobu`. */
        data object Unsupported : Watcher
        data class Status(val alive: Boolean, val pid: Int) : Watcher
        data class Failed(val message: String) : Watcher
    }

    sealed interface Rescan {
        data object Idle : Rescan
        data object Requesting : Rescan
        /** Waiting for the archive count to settle; [latest] is the last count seen. */
        data class Requested(val startedAt: Long, val before: Int, val latest: Int) : Rescan
        /** [newCount]: archives flagged NEW afterwards (null when unknown). [timedOut]: gave up waiting, may still run. */
        data class Done(val before: Int, val after: Int, val newCount: Int?, val timedOut: Boolean = false) : Rescan
        data class Failed(val message: String) : Rescan
        data object Unsupported : Rescan
    }

    data class TagRun(
        val plugin: String,
        val total: Int,
        val done: Int = 0,
        val failed: Int = 0,
        /** Archives that got at least one new tag / title / summary. */
        val changed: Int = 0,
        val running: Boolean = true,
        val stopRequested: Boolean = false,
        val lastError: String? = null,
    ) {
        val finished: Int get() = done + failed
    }

    sealed interface JobOp {
        data object Idle : JobOp
        data object Requesting : JobOp
        data class Running(val jobId: Int, val state: String) : JobOp
        data object Done : JobOp
        data class Failed(val message: String) : JobOp
    }

    data class ScanState(
        val info: ServerInfo? = null,
        val infoError: String? = null,
        val watcher: Watcher = Watcher.Unknown,
        val rescan: Rescan = Rescan.Idle,
        /** Untagged archive IDs; null = not counted yet. */
        val untagged: List<String>? = null,
        val untaggedError: String? = null,
        val plugins: List<PluginInfo> = emptyList(),
        /** False when `/api/plugins/metadata` or `/api/plugins/queue` is missing (old server). */
        val taggingSupported: Boolean = true,
        val tagRun: TagRun? = null,
        val thumbs: JobOp = JobOp.Idle,
        val cache: JobOp = JobOp.Idle,
        val loadingStatus: Boolean = false,
        /** One-off line for a snackbar. */
        val message: String? = null,
    )

    private val _state = MutableStateFlow(ScanState())
    val state: StateFlow<ScanState> = _state.asStateFlow()

    private var tagJob: Job? = null

    /** Consecutive identical archive counts seen since a rescan request (rescan poll only). */
    private var sameCount = 0

    /** Write actions need the API key (all of them are 🔑 on the server). */
    val hasKey: Boolean get() = settings.value.apiKey.isNotBlank()

    fun consumeMessage() = _state.update { it.copy(message = null) }

    // ------------------------------------------------------------------ status

    /** Server info, watcher, untagged count and plugin list. Each part fails on its own. */
    suspend fun loadStatus() {
        _state.update { it.copy(loadingStatus = true) }
        try {
            val info = attempt { api.info() }
            _state.update { it.copy(info = info.getOrNull() ?: it.info, infoError = info.exceptionOrNull()?.userMessage()) }

            val watcher: Watcher = if (!hasKey) {
                Watcher.Unknown
            } else {
                val r = attempt { api.shinobuStatus() }
                r.fold({ s: ShinobuStatus -> Watcher.Status(s.is_alive, s.pid) }, { e -> if (e.isMissingEndpoint()) Watcher.Unsupported else Watcher.Failed(e.userMessage()) })
            }
            _state.update { it.copy(watcher = watcher) }

            countUntagged()

            if (hasKey) {
                val plugins = attempt { api.metadataPlugins() }
                _state.update { s ->
                    plugins.fold(
                        { list -> s.copy(plugins = list.filter { p -> p.type.isBlank() || p.type == "metadata" }.filter { p -> p.namespace.isNotBlank() }) },
                        { e -> if (e.isMissingEndpoint()) s.copy(taggingSupported = false) else s.copy(message = "플러그인 목록: ${e.userMessage()}") },
                    )
                }
            }
        } finally {
            _state.update { it.copy(loadingStatus = false) }
        }
    }

    fun refreshStatus() {
        scope.launch { loadStatus() }
    }

    private suspend fun countUntagged() {
        val r = attempt { api.untaggedIds() }
        _state.update { s -> s.copy(untagged = r.getOrNull() ?: s.untagged, untaggedError = r.exceptionOrNull()?.userMessage()) }
    }

    fun recountUntagged() {
        scope.launch { countUntagged() }
    }

    // ------------------------------------------------------------------ actions

    /** 🔑 Content-folder rescan: remembers the archive count, then [pollWhileVisible] watches it grow. */
    fun rescan() {
        if (!hasKey || _state.value.rescan is Rescan.Requesting || _state.value.rescan is Rescan.Requested) return
        _state.update { it.copy(rescan = Rescan.Requesting) }
        sameCount = 0
        scope.launch {
            val before = attempt { api.info() }.getOrNull()?.total_archives ?: _state.value.info?.total_archives ?: 0
            val r = attempt { api.shinobuRescan() }
            _state.update { s ->
                r.fold(
                    { s.copy(rescan = Rescan.Requested(now(), before, before)) },
                    { e -> s.copy(rescan = if (e.isMissingEndpoint()) Rescan.Unsupported else Rescan.Failed(e.userMessage())) },
                )
            }
        }
    }

    /** 🔑 Restarts the file watcher (no rescan). */
    fun restartWatcher() {
        if (!hasKey) return
        scope.launch {
            attempt { api.shinobuRestart() }.fold(
                { _state.update { it.copy(message = "파일 감시자를 다시 시작했습니다") } },
                { e -> _state.update { it.copy(message = "재시작 실패: ${e.userMessage()}") } },
            )
            val r = attempt { api.shinobuStatus() }
            r.getOrNull()?.let { s -> _state.update { it.copy(watcher = Watcher.Status(s.is_alive, s.pid)) } }
        }
    }

    /**
     * 🔑 Runs metadata plugin [namespace] on every untagged archive: at most [TAG_WINDOW] jobs at a time on the server,
     * and each result is written back (tags appended, title/summary when the plugin returns them). [stopTagging] stops
     * queueing; jobs already queued still finish and are applied.
     */
    fun startTagging(namespace: String) {
        val ids = _state.value.untagged ?: return
        if (!hasKey || ids.isEmpty() || tagJob?.isActive == true) return
        _state.update { it.copy(tagRun = TagRun(plugin = namespace, total = ids.size)) }
        tagJob = scope.launch { runTagging(namespace, ids) }
    }

    fun stopTagging() {
        _state.update { s -> s.copy(tagRun = s.tagRun?.copy(stopRequested = true)) }
    }

    private suspend fun runTagging(namespace: String, ids: List<String>) {
        val pending = ArrayDeque(ids)
        // arcid -> (job id, queued at)
        val active = LinkedHashMap<String, Pair<Int, Long>>()
        fun record(ok: Boolean, changed: Boolean = false, error: String? = null) = _state.update { s ->
            val run = s.tagRun ?: return@update s
            s.copy(
                tagRun = run.copy(
                    done = run.done + if (ok) 1 else 0,
                    failed = run.failed + if (ok) 0 else 1,
                    changed = run.changed + if (changed) 1 else 0,
                    lastError = error ?: run.lastError,
                ),
            )
        }
        try {
            while (true) {
                while (_state.value.tagRun?.stopRequested != true && active.size < TAG_WINDOW && pending.isNotEmpty()) {
                    val id = pending.removeAt(0)
                    try {
                        active[id] = api.queuePlugin(namespace, id) to now()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (e.isMissingEndpoint()) {
                            // Old server without /api/plugins/queue: nothing else will work either.
                            _state.update { it.copy(taggingSupported = false) }
                            record(false, error = "이 서버 버전은 플러그인 큐를 지원하지 않습니다")
                            repeat(pending.size) { record(false) }
                            pending.clear()
                        } else {
                            record(false, error = e.userMessage())
                        }
                    }
                }
                if (active.isEmpty()) break
                delay(jobIntervalMs)
                for ((id, queued) in active.entries.toList()) {
                    val (jobId, queuedAt) = queued
                    val detail = try {
                        api.minionJobDetail(jobId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null // try again next round (until the timeout)
                    }
                    when {
                        detail != null && detail.state == "finished" -> {
                            active.remove(id)
                            if (!detail.pluginSucceeded) {
                                record(false, error = detail.pluginError ?: "플러그인 실패")
                            } else {
                                try {
                                    record(true, changed = applyPluginResult(id, detail.newTags, detail.newTitle, detail.newSummary))
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    record(false, error = "저장 실패: ${e.userMessage()}")
                                }
                            }
                        }
                        detail != null && detail.state == "failed" -> {
                            active.remove(id)
                            record(false, error = "작업 실패")
                        }
                        else -> if (now() - queuedAt > tagJobTimeoutMs) {
                            active.remove(id)
                            record(false, error = "시간 초과 (서버에서 계속 진행 중일 수 있음)")
                        }
                    }
                }
            }
        } finally {
            _state.update { s -> s.copy(tagRun = s.tagRun?.copy(running = false)) }
        }
        countUntagged()
    }

    /**
     * Writes a plugin result to the archive the way the web UI's batch tagging does: new tags appended, title and summary
     * replaced when given. The metadata API overwrites all three, so they are re-sent from a fresh read. Returns true when
     * something changed.
     */
    private suspend fun applyPluginResult(arcid: String, newTags: String, newTitle: String?, newSummary: String?): Boolean {
        if (newTags.isBlank() && newTitle == null && newSummary == null) return false
        val fresh = api.metadata(arcid)
        val tags = listOf(fresh.tags.orEmpty().trim().trim(','), newTags).filter { it.isNotBlank() }.joinToString(", ")
        val title = newTitle ?: fresh.title
        val summary = newSummary ?: fresh.summary.orEmpty()
        if (tags == fresh.tags.orEmpty() && title == fresh.title && summary == fresh.summary.orEmpty()) return false
        api.updateMetadata(arcid, title, tags, summary)
        return true
    }

    /** 🔑 Queues thumbnail regeneration ([force] = all, else only missing); [pollWhileVisible] follows the job. */
    fun regenThumbnails(force: Boolean) {
        val t = _state.value.thumbs
        if (!hasKey || t is JobOp.Requesting || t is JobOp.Running) return
        _state.update { it.copy(thumbs = JobOp.Requesting) }
        scope.launch {
            val r = attempt { api.regenThumbnails(force) }
            _state.update { s -> s.copy(thumbs = r.fold({ JobOp.Running(it, "inactive") }, { e -> JobOp.Failed(e.userMessage()) })) }
        }
    }

    /** 🔑 */
    fun clearSearchCache() {
        if (!hasKey || _state.value.cache is JobOp.Requesting) return
        _state.update { it.copy(cache = JobOp.Requesting) }
        scope.launch {
            val r = attempt { api.clearSearchCache() }
            _state.update { s ->
                r.fold(
                    { s.copy(cache = JobOp.Done, message = "검색 캐시를 비웠습니다") },
                    { e -> s.copy(cache = JobOp.Failed(e.userMessage()), message = "검색 캐시: ${e.userMessage()}") },
                )
            }
        }
    }

    // ------------------------------------------------------------------ polling

    /** Follows a rescan (archive count) and a thumbnail job; the screen runs this while visible and cancels it on leave. */
    suspend fun pollWhileVisible() {
        coroutineScope {
            launch {
                while (true) {
                    if (_state.value.rescan is Rescan.Requested) pollRescanOnce()
                    delay(rescanIntervalMs)
                }
            }
            launch {
                while (true) {
                    if (_state.value.thumbs is JobOp.Running) pollThumbsOnce()
                    delay(jobIntervalMs)
                }
            }
        }
    }

    private suspend fun pollRescanOnce() {
        val r = _state.value.rescan as? Rescan.Requested ?: return
        val count = attempt { api.info() }.getOrNull()?.total_archives
        if (count == null) {
            if (now() - r.startedAt > rescanTimeoutMs) finishRescan(r, r.latest, timedOut = true)
            return
        }
        sameCount = if (count == r.latest) sameCount + 1 else 1
        _state.update { s -> if (s.rescan == r) s.copy(rescan = r.copy(latest = count)) else s }
        // Settled: the count grew and then stayed the same for 3 polls; or it never moved for 10 polls (no new files).
        val settled = (count != r.before && sameCount >= 3) || (count == r.before && sameCount >= 10)
        when {
            settled -> finishRescan(r, count, timedOut = false)
            now() - r.startedAt > rescanTimeoutMs -> finishRescan(r, count, timedOut = true)
        }
    }

    private suspend fun finishRescan(r: Rescan.Requested, after: Int, timedOut: Boolean) {
        sameCount = 0
        val newCount = attempt { api.newCount() }.getOrNull()
        val info = attempt { api.info() }.getOrNull()
        _state.update { s ->
            s.copy(rescan = Rescan.Done(r.before, after, newCount, timedOut), info = info ?: s.info)
        }
        countUntagged()
    }

    private suspend fun pollThumbsOnce() {
        val t = _state.value.thumbs as? JobOp.Running ?: return
        val job = attempt { api.minionJob(t.jobId) }.getOrNull() ?: return
        val next = when (job.state) {
            "finished" -> JobOp.Done
            "failed" -> JobOp.Failed(job.error?.takeIf { it.isNotBlank() } ?: "작업 실패")
            else -> t.copy(state = job.state)
        }
        _state.update { s -> if (s.thumbs == t) s.copy(thumbs = next) else s }
    }

    // ------------------------------------------------------------------ helpers

    /** runCatching that never swallows cancellation. */
    private suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private fun Throwable.isMissingEndpoint(): Boolean = this is LrrException.HttpError && (code == 404 || code == 405)

    private companion object {
        /** Plugin jobs in flight on the server at once. */
        const val TAG_WINDOW = 3
    }
}
