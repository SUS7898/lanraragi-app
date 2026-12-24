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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * "서버 스캔·정리" (docs/design/2026-12-server-scan.md, 2026-12-bundle-a.md A4): find new files, metadata plugins on untagged
 * archives, thumbnail regeneration, search cache. Every job runs on the server; this class triggers them and follows their
 * progress.
 *
 * Lives in AppGraph so the state survives leaving the screen and the library can show it. Status polling (scan, thumbnail
 * job) runs only while a screen that shows it is visible ([pollWhileVisible]); a tagging run keeps going on [scope] because the server only computes the
 * tags and this class writes them (see [MinionJobDetail][com.sus7898.lrrviewer.data.api.MinionJobDetail]).
 * Pure Kotlin + coroutines (no Android) so it runs in JVM tests.
 */
class ServerScanController(
    private val api: LrrApi,
    private val settings: StateFlow<AppSettings>,
    private val scope: CoroutineScope,
    private val scanIntervalMs: Long = 3_000,
    private val jobIntervalMs: Long = 2_000,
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

    enum class ScanKind {
        /** Watcher restart: registers only files the server does not know yet. */
        Quick,

        /** Clears the server's file list and checks every file again. */
        Full,
    }

    sealed interface ScanResult {
        /** [count] new archives; null when the count before the scan could not be read. */
        data class Added(val count: Int?) : ScanResult

        /** Nothing so far. The server has no "scan finished" signal, so it may still be checking. */
        data object NoneYet : ScanResult

        /** Gave up watching while archives were still coming in, or without ever reading the count. */
        data object StillRunningMaybe : ScanResult
    }

    /** A scan of the content folder, quick or full: one state for both, so they cannot run over each other. */
    sealed interface Scan {
        data object Idle : Scan

        /**
         * [before] / [latest]: archive count before the request (null = could not be read) and in the last poll.
         * [changedAtPoll]: poll number of the last change. [polls]: polls so far. Limits count polls, not elapsed time: polling
         * pauses while no screen shows it. [accepted]: the server took the request; until then there is nothing to poll.
         */
        data class Running(
            val kind: ScanKind,
            val before: Int? = null,
            val latest: Int? = null,
            val changedAtPoll: Int? = null,
            val polls: Int = 0,
            val accepted: Boolean = false,
        ) : Scan {
            val added: Int? get() = if (before != null && latest != null) (latest - before).coerceAtLeast(0) else null
        }

        /** [watcherAlive]: file watcher state at the end (null = unknown). [newTotal]: all archives flagged NEW, not only this scan's. */
        data class Finished(
            val kind: ScanKind,
            val before: Int?,
            val after: Int?,
            val result: ScanResult,
            val watcherAlive: Boolean? = null,
            val newTotal: Int? = null,
        ) : Scan {
            /** Archives added as far as the counts tell; null when the count before the scan is unknown. */
            val added: Int? get() = if (before != null && after != null) (after - before).coerceAtLeast(0) else null

            /** There is something to show under "신규". */
            val foundNew: Boolean get() = result is ScanResult.Added || (added ?: 0) > 0
        }

        data class Failed(val message: String) : Scan

        /** Old server: no `/api/shinobu`. */
        data object Unsupported : Scan
    }

    /** A finished scan to announce once in a snackbar ([consumeScanNotice]). */
    data class ScanNotice(val id: Long, val scan: Scan.Finished)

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
        /** Why the run ended early (wrong key, old server, network, server changed); null when it ran to the end or was stopped. */
        val aborted: String? = null,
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
        val scan: Scan = Scan.Idle,
        /** The library banner of the current [scan] was closed; a new scan shows it again. */
        val bannerDismissed: Boolean = false,
        val scanNotice: ScanNotice? = null,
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

    private var scanJob: Job? = null

    /** When the last scan was given up watching (it may still run on the server); 0 = never. */
    @Volatile private var scanEndedAt = 0L

    /** One polling loop at a time, however many screens ask ([pollWhileVisible]). */
    private val pollLock = Mutex()

    /** A thumbnail job finished and the screen has not cleared the image memory cache for it yet ([takeThumbsDone]). */
    @Volatile private var thumbsDoneUnseen = false

    /** Write actions (all 🔑 on the server) are possible right now; see [canWrite]. */
    val canWriteNow: Boolean get() = canWrite(settings.value, _state.value.info)

    init {
        // Another server or key: stop a tagging run (its job ids and results belong to the old server) and forget everything.
        scope.launch {
            settings
                .map { it.serverUrl to it.apiKey }
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    tagJob?.cancel()
                    tagJob = null
                    scanJob?.cancel()
                    scanJob = null
                    scanEndedAt = 0L
                    _state.value = ScanState()
                }
        }
    }

    /** Clears the snackbar line; with [shown], only when it is still that line (a newer one stays). */
    fun consumeMessage(shown: String? = null) = _state.update { if (shown == null || it.message == shown) it.copy(message = null) else it }

    /** True once per finished thumbnail job: the screen clears the decoded covers then, not on every visit. */
    fun takeThumbsDone(): Boolean {
        val v = thumbsDoneUnseen
        thumbsDoneUnseen = false
        return v
    }

    /** The snackbar of notice [id] is gone (shown or cancelled); called from a `finally` (§K-6). */
    fun consumeScanNotice(id: Long) = _state.update { if (it.scanNotice?.id == id) it.copy(scanNotice = null) else it }

    fun dismissBanner() = _state.update { it.copy(bannerDismissed = true) }

    // ------------------------------------------------------------------ status

    /** [canWriteNow], after reading the server info when that alone decides (no API key yet, info not loaded). */
    suspend fun checkWritable(): Boolean {
        if (!canWriteNow && _state.value.info == null) {
            val server = settings.value.serverUrl
            attempt { api.info() }.getOrNull()?.let { i -> if (settings.value.serverUrl == server) _state.update { it.copy(info = i) } }
        }
        return canWriteNow
    }

    /** Server info, watcher, untagged count and plugin list. Each part fails on its own. */
    suspend fun loadStatus() {
        _state.update { it.copy(loadingStatus = true) }
        try {
            val info = attempt { api.info() }
            _state.update { it.copy(info = info.getOrNull() ?: it.info, infoError = info.exceptionOrNull()?.userMessage()) }

            val watcher: Watcher = if (!canWriteNow) {
                Watcher.Unknown
            } else {
                val r = attempt { api.shinobuStatus() }
                r.fold({ s: ShinobuStatus -> Watcher.Status(s.is_alive, s.pid) }, { e -> if (e.isMissingEndpoint()) Watcher.Unsupported else Watcher.Failed(e.userMessage()) })
            }
            _state.update { it.copy(watcher = watcher) }

            countUntagged()

            if (canWriteNow) {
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
        // On failure the old list is dropped: it may belong to another server, and tagging must not run on a stale list.
        _state.update { s -> s.copy(untagged = r.getOrNull(), untaggedError = r.exceptionOrNull()?.userMessage()) }
    }

    fun recountUntagged() {
        scope.launch { countUntagged() }
    }

    // ------------------------------------------------------------------ actions

    /**
     * 🔑 Asks the server to look for files ([ScanKind]) and remembers the archive count; [pollWhileVisible] then watches it.
     * Refused (false) while a scan is being watched, because a second request restarts the watcher and kills the first scan,
     * and without write access.
     */
    fun startScan(kind: ScanKind): Boolean {
        if (!canWriteNow) return false
        val started = Scan.Running(kind)
        while (true) {
            val s = _state.value
            if (s.scan is Scan.Running) return false
            if (_state.compareAndSet(s, s.copy(scan = started, bannerDismissed = false, scanNotice = null))) break
        }
        scanJob = scope.launch {
            // Only a count read now: an older one would report files added since then as found by this scan.
            val before = attempt { api.info() }.getOrNull()?.total_archives
            val r = attempt { if (kind == ScanKind.Quick) api.shinobuRestart() else api.shinobuRescan() }
            _state.update { s ->
                // Not when the state was reset meanwhile (server changed).
                if (s.scan != started) s else s.copy(
                    scan = r.fold(
                        { started.copy(before = before, latest = before, accepted = true) },
                        { e -> if (e.isMissingEndpoint()) Scan.Unsupported else Scan.Failed(e.userMessage()) },
                    ),
                )
            }
        }
        return true
    }

    /** The last scan ended (for this app) less than five minutes ago: a new one may cut off what the server still does. */
    fun scanEndedRecently(): Boolean = scanEndedAt > 0 && now() - scanEndedAt in 0 until RECENT_SCAN_MS

    /**
     * 🔑 Runs metadata plugin [namespace] on every untagged archive: at most [TAG_WINDOW] jobs at a time on the server,
     * and each result is written back (tags appended, title/summary when the plugin returns them). [stopTagging] stops
     * queueing; jobs already queued still finish and are applied. Refused while a scan runs: the server's own plugins write
     * the metadata of new archives then, and the metadata API overwrites.
     */
    fun startTagging(namespace: String) {
        val ids = _state.value.untagged ?: return
        if (!canWriteNow || ids.isEmpty() || tagJob?.isActive == true || _state.value.scan is Scan.Running) return
        _state.update { it.copy(tagRun = TagRun(plugin = namespace, total = ids.size)) }
        val serverUrl = settings.value.serverUrl
        tagJob = scope.launch { runTagging(namespace, ids, serverUrl) }
    }

    fun stopTagging() {
        _state.update { s -> s.copy(tagRun = s.tagRun?.copy(stopRequested = true)) }
    }

    private suspend fun runTagging(namespace: String, ids: List<String>, serverUrl: String) {
        val pending = ArrayDeque(ids)
        // arcid -> (job id, queued at)
        val active = LinkedHashMap<String, Pair<Int, Long>>()
        var queueFailuresInARow = 0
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
        /** Ends the run early: no more queueing; archives not yet queued are left alone (not counted as failed). */
        fun abort(reason: String) {
            pending.clear()
            _state.update { s -> s.copy(tagRun = s.tagRun?.copy(stopRequested = true, aborted = reason, lastError = reason)) }
        }
        try {
            while (true) {
                // Another server (or key) now: nothing of this run may be written there (the controller also cancels us).
                if (settings.value.serverUrl != serverUrl) {
                    abort("서버 설정이 바뀌어 중단했습니다")
                    break
                }
                while (_state.value.tagRun?.stopRequested != true && active.size < TAG_WINDOW && pending.isNotEmpty()) {
                    val id = pending.removeAt(0)
                    try {
                        active[id] = api.queuePlugin(namespace, id) to now()
                        queueFailuresInARow = 0
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        when {
                            e.isMissingEndpoint() -> {
                                // Old server without /api/plugins/queue: nothing else will work either.
                                _state.update { it.copy(taggingSupported = false) }
                                abort("이 서버 버전은 플러그인 큐를 지원하지 않습니다")
                            }
                            // Wrong key: every other archive would fail the same way.
                            e is LrrException.Unauthorized -> abort(e.userMessage())
                            else -> {
                                queueFailuresInARow++
                                // Network gone / server down: stop instead of failing thousands of archives against the NAS.
                                if (queueFailuresInARow >= MAX_QUEUE_FAILURES) abort("연속 ${queueFailuresInARow}번 실패해 중단했습니다: ${e.userMessage()}")
                                else record(false, error = e.userMessage())
                            }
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
                            when {
                                // Job ids are per server: never write a result that is not this archive's plugin run.
                                !detail.isPluginRunFor(id) -> record(false, error = "다른 작업의 결과라 저장하지 않았습니다")
                                !detail.pluginSucceeded -> record(false, error = detail.pluginError ?: "플러그인 실패")
                                settings.value.serverUrl != serverUrl -> abort("서버 설정이 바뀌어 중단했습니다")
                                else -> try {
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
        if (settings.value.serverUrl == serverUrl) countUntagged()
    }

    /**
     * Writes a plugin result to the archive the way the web UI's batch tagging does: new tags appended, title and summary
     * replaced when given. The metadata API overwrites all three, so they are re-sent from a fresh read. Returns true when
     * something changed. HTTP 423 = the server has the archive locked (it is writing it itself): read again and retry.
     */
    private suspend fun applyPluginResult(arcid: String, newTags: String, newTitle: String?, newSummary: String?): Boolean {
        var retries = 0
        while (true) {
            try {
                return writePluginResult(arcid, newTags, newTitle, newSummary)
            } catch (e: LrrException.HttpError) {
                if (e.code != HTTP_LOCKED || retries >= MAX_LOCK_RETRIES) throw e
                retries++
                delay(jobIntervalMs)
            }
        }
    }

    private suspend fun writePluginResult(arcid: String, rawTags: String, rawTitle: String?, rawSummary: String?): Boolean {
        val newTags = PluginResultFilter.tags(rawTags)
        val newTitle = PluginResultFilter.title(rawTitle)
        val newSummary = PluginResultFilter.summary(rawSummary)
        if (newTags.isBlank() && newTitle == null && newSummary.isNullOrBlank()) return false
        val fresh = api.metadata(arcid)
        val tags = listOf(fresh.tags.orEmpty().trim().trim(','), newTags).filter { it.isNotBlank() }.joinToString(", ")
        val title = newTitle ?: fresh.title
        // A blank summary from a plugin must not blank the existing one.
        val summary = newSummary?.takeIf { it.isNotBlank() } ?: fresh.summary.orEmpty()
        if (tags == fresh.tags.orEmpty() && title == fresh.title && summary == fresh.summary.orEmpty()) return false
        api.updateMetadata(arcid, title, tags, summary)
        return true
    }

    /** 🔑 Queues thumbnail regeneration ([force] = all, else only missing); [pollWhileVisible] follows the job. */
    fun regenThumbnails(force: Boolean) {
        val t = _state.value.thumbs
        if (!canWriteNow || t is JobOp.Requesting || t is JobOp.Running) return
        _state.update { it.copy(thumbs = JobOp.Requesting) }
        scope.launch {
            val r = attempt { api.regenThumbnails(force) }
            _state.update { s -> s.copy(thumbs = r.fold({ JobOp.Running(it, "inactive") }, { e -> JobOp.Failed(e.userMessage()) })) }
        }
    }

    /** 🔑 */
    fun clearSearchCache() {
        if (!canWriteNow || _state.value.cache is JobOp.Requesting) return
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

    /**
     * Follows a scan (archive count) and a thumbnail job; a screen runs this while visible and cancels it on leave. A second
     * caller waits until the first is gone, so two screens (during a transition) never poll twice.
     */
    suspend fun pollWhileVisible() {
        pollLock.withLock {
            coroutineScope {
                launch {
                    while (true) {
                        pollScanOnce()
                        delay(scanIntervalMs)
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
    }

    private suspend fun pollScanOnce() {
        val r = _state.value.scan as? Scan.Running ?: return
        if (!r.accepted) return
        val count = attempt { api.info() }.getOrNull()?.total_archives
        val polls = r.polls + 1
        val next = when {
            // Not read: says nothing about the scan, so the quiet time does not advance either.
            count == null -> r.copy(polls = polls, changedAtPoll = r.changedAtPoll?.plus(1))
            r.latest != null && count != r.latest -> r.copy(polls = polls, latest = count, changedAtPoll = polls)
            else -> r.copy(polls = polls, latest = count)
        }
        val current = _state.updateAndGet { s -> if (s.scan == r) s.copy(scan = next) else s }
        if (current.scan != next) return // reset meanwhile (server changed)
        val changedAt = next.changedAtPoll
        val quietLimit = if (next.kind == ScanKind.Quick) QUICK_NONE_POLLS else FULL_NONE_POLLS
        val result = when {
            changedAt != null && polls - changedAt >= SETTLED_POLLS -> settledResult(next)
            changedAt == null && polls >= quietLimit -> if (next.latest == null) ScanResult.StillRunningMaybe else ScanResult.NoneYet
            polls >= MAX_POLLS -> ScanResult.StillRunningMaybe
            else -> return
        }
        finishScan(next, result)
    }

    /** The count changed and then stayed: how many were added. A lower or equal count is "nothing new", not "+0". */
    private fun settledResult(r: Scan.Running): ScanResult {
        val before = r.before ?: return ScanResult.Added(null)
        val added = (r.latest ?: before) - before
        return if (added > 0) ScanResult.Added(added) else ScanResult.NoneYet
    }

    private suspend fun finishScan(r: Scan.Running, result: ScanResult) {
        val watcher = attempt { api.shinobuStatus() }.getOrNull()
        val newTotal = attempt { api.newCount() }.getOrNull()
        val finished = Scan.Finished(r.kind, r.before, r.latest, result, watcher?.is_alive, newTotal)
        val current = _state.updateAndGet { s ->
            if (s.scan != r) s else s.copy(
                scan = finished,
                scanNotice = ScanNotice(System.nanoTime(), finished),
                watcher = watcher?.let { Watcher.Status(it.is_alive, it.pid) } ?: s.watcher,
                info = s.info?.copy(total_archives = r.latest ?: s.info.total_archives),
            )
        }
        if (current.scan != finished) return
        scanEndedAt = now()
        // On the app scope: the caller's polling loop may end with the scan.
        recountUntagged()
    }

    private suspend fun pollThumbsOnce() {
        val t = _state.value.thumbs as? JobOp.Running ?: return
        val job = attempt { api.minionJob(t.jobId) }.getOrNull() ?: return
        val next = when (job.state) {
            "finished" -> JobOp.Done.also { thumbsDoneUnseen = true }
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

    companion object {
        /**
         * 🔑 actions work with an API key, or on a server without a password. Without a key the server info must have been read:
         * an unknown server counts as protected.
         */
        fun canWrite(settings: AppSettings, info: ServerInfo?): Boolean = settings.apiKey.isNotBlank() || (info != null && !info.has_password)

        /** Polls without any change before a scan counts as "nothing yet": 60 s for a quick scan, 3 min for a full one. */
        internal const val QUICK_NONE_POLLS = 20
        internal const val FULL_NONE_POLLS = 60

        /** Polls without a further change after the first one (30 s): slow plugins leave gaps between new archives. */
        internal const val SETTLED_POLLS = 10

        /** Upper limit (10 min). */
        internal const val MAX_POLLS = 200

        private const val RECENT_SCAN_MS = 5 * 60_000L

        /** Plugin jobs in flight on the server at once. */
        private const val TAG_WINDOW = 3

        /** Queue requests failing in a row (network, server down) before the run ends. */
        private const val MAX_QUEUE_FAILURES = 3

        private const val HTTP_LOCKED = 423
        private const val MAX_LOCK_RETRIES = 2
    }
}
