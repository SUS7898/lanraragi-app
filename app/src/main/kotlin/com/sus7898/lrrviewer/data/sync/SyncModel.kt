package com.sus7898.lrrviewer.data.sync

import com.sus7898.lrrviewer.data.AppSettings
import com.sus7898.lrrviewer.data.CategorySort
import com.sus7898.lrrviewer.data.ColorFilterMode
import com.sus7898.lrrviewer.data.FitMode
import com.sus7898.lrrviewer.data.MAX_RECENT_SEARCHES
import com.sus7898.lrrviewer.data.ReaderBackground
import com.sus7898.lrrviewer.data.ReadingMode
import com.sus7898.lrrviewer.data.ThemeMode
import kotlinx.serialization.Serializable

/**
 * The settings that travel between devices. Deliberately excluded: server URL setting and API key (secret; a phone
 * may use the LAN address and a tablet the HTTPS one — which is also why "allow plain HTTP" stays per device), cache size, grid width, list/grid view, library sort and brightness
 * (per device), app lock / hide-in-recents and the automatic update check (security, per device: a sync file must not be able
 * to switch updates off), update/sync bookkeeping. Files of older versions still hold `autoCheckUpdates`; it is ignored.
 */
@Serializable
data class SyncedSettings(
    val readingMode: String = ReadingMode.RTL.name,
    val fitMode: String = FitMode.FIT.name,
    val background: String = ReaderBackground.BLACK.name,
    val tapNavigation: Boolean = true,
    val volumeKeyNavigation: Boolean = true,
    val keepScreenOn: Boolean = true,
    val showPageNumber: Boolean = true,
    val prefetchPages: Int = 3,
    val prefetchPagesMetered: Int = 1,
    val syncProgress: Boolean = true,
    val clearNewOnRead: Boolean = true,
    val themeMode: String = ThemeMode.SYSTEM.name,
    val groupByTankoubon: Boolean = true,
    val categorySort: String = CategorySort.NAME.name,
    val spreadInLandscape: Boolean = true,
    val spreadCoverAlone: Boolean = true,
    val colorFilter: String = ColorFilterMode.NONE.name,
    val animatePageTurn: Boolean = true,
    val showContinueReading: Boolean = true,
    val updateOnUnmeteredOnly: Boolean = true,
    val webtoonGapDp: Int = 0,
    val autoScrollSpeed: Int = 3,
) {
    fun applyTo(s: AppSettings): AppSettings = s.copy(
        readingMode = enumOr(readingMode, s.readingMode),
        fitMode = enumOr(fitMode, s.fitMode),
        background = enumOr(background, s.background),
        tapNavigation = tapNavigation,
        volumeKeyNavigation = volumeKeyNavigation,
        keepScreenOn = keepScreenOn,
        showPageNumber = showPageNumber,
        prefetchPages = prefetchPages.coerceIn(0, 10),
        prefetchPagesMetered = prefetchPagesMetered.coerceIn(0, 10),
        syncProgress = syncProgress,
        clearNewOnRead = clearNewOnRead,
        themeMode = enumOr(themeMode, s.themeMode),
        groupByTankoubon = groupByTankoubon,
        categorySort = enumOr(categorySort, s.categorySort),
        spreadInLandscape = spreadInLandscape,
        spreadCoverAlone = spreadCoverAlone,
        colorFilter = enumOr(colorFilter, s.colorFilter),
        animatePageTurn = animatePageTurn,
        showContinueReading = showContinueReading,
        updateOnUnmeteredOnly = updateOnUnmeteredOnly,
        webtoonGapDp = webtoonGapDp.coerceIn(0, 32),
        autoScrollSpeed = autoScrollSpeed.coerceIn(1, 10),
    )

    companion object {
        fun from(s: AppSettings) = SyncedSettings(
            readingMode = s.readingMode.name,
            fitMode = s.fitMode.name,
            background = s.background.name,
            tapNavigation = s.tapNavigation,
            volumeKeyNavigation = s.volumeKeyNavigation,
            keepScreenOn = s.keepScreenOn,
            showPageNumber = s.showPageNumber,
            prefetchPages = s.prefetchPages,
            prefetchPagesMetered = s.prefetchPagesMetered,
            syncProgress = s.syncProgress,
            clearNewOnRead = s.clearNewOnRead,
            themeMode = s.themeMode.name,
            groupByTankoubon = s.groupByTankoubon,
            categorySort = s.categorySort.name,
            spreadInLandscape = s.spreadInLandscape,
            spreadCoverAlone = s.spreadCoverAlone,
            colorFilter = s.colorFilter.name,
            animatePageTurn = s.animatePageTurn,
            showContinueReading = s.showContinueReading,
            updateOnUnmeteredOnly = s.updateOnUnmeteredOnly,
            webtoonGapDp = s.webtoonGapDp,
            autoScrollSpeed = s.autoScrollSpeed,
        )

        private inline fun <reified E : Enum<E>> enumOr(name: String, fallback: E): E =
            enumValues<E>().firstOrNull { it.name == name } ?: fallback
    }
}

/** One reading-history row (local DB `reading_progress`), including the per-archive reading mode. */
@Serializable
data class SyncedProgress(
    val arcid: String,
    val title: String = "",
    val page: Int = 0,
    val pageCount: Int = 0,
    val lastReadAt: Long = 0L,
    val readingModeOverride: String? = null,
)

/**
 * Contents of the sync / backup file. Ratings and favourites are not here: they already live on the
 * LANraragi server (`rating:N` tags, bookmark category) and are shared by every device that uses it.
 */
@Serializable
data class SyncSnapshot(
    val app: String = APP_ID,
    val format: Int = FORMAT,
    val exportedAt: Long = 0L,
    val device: String = "",
    /** Identifies the server the history belongs to (normalised host[:port][/path]); history of another server is not merged. */
    val server: String = "",
    val settings: SyncedSettings = SyncedSettings(),
    val settingsChangedAt: Long = 0L,
    val categoryOrder: List<String> = emptyList(),
    val categoryOrderChangedAt: Long = 0L,
    val recentSearches: List<String> = emptyList(),
    val searchesChangedAt: Long = 0L,
    val progress: List<SyncedProgress> = emptyList(),
    /** arcid → time the history row was deleted (tombstones, kept 90 days), so deletions reach the other device. */
    val deletedProgress: Map<String, Long> = emptyMap(),
) {
    companion object {
        const val APP_ID = "lrrviewer"
        const val FORMAT = 1
    }
}

/** What a merge changed locally (for the UI message). */
data class MergeResult(
    val settingsApplied: Boolean = false,
    val categoryOrderApplied: Boolean = false,
    val progressUpdated: Int = 0,
    val progressDeleted: Int = 0,
    val searchesApplied: Boolean = false,
    val skippedOtherServer: Boolean = false,
) {
    val changedAnything: Boolean get() = settingsApplied || categoryOrderApplied || progressUpdated > 0 || progressDeleted > 0 || searchesApplied

    fun describe(): String = buildList {
        if (settingsApplied) add("설정")
        if (categoryOrderApplied) add("카테고리 순서")
        if (progressUpdated > 0) add("읽기 기록 ${progressUpdated}건")
        if (progressDeleted > 0) add("지운 기록 ${progressDeleted}건")
        if (searchesApplied) add("검색 기록")
    }.joinToString(", ").ifEmpty { "변경 없음" } + if (skippedOtherServer) " (다른 서버의 기록은 건너뜀)" else ""
}

/** Pure merge rules, kept free of Android types so they are unit-tested. */
object SyncMerge {
    /** Clocks of two devices may differ; a day covers a wrong time zone too. */
    const val FUTURE_TOLERANCE_MS = 24L * 60 * 60 * 1000

    /**
     * Newer side wins for settings, category order and the recent-search list; each history row keeps the newer
     * lastReadAt; a deletion (tombstone) removes a row unless that row was read again after the deletion.
     *
     * Times more than [FUTURE_TOLERANCE_MS] after [now] come from a wrong clock or a tampered file. They would win every merge
     * for good, so such an entry of [remote] is ignored. On this device such a change time counts as [now] and a tombstone is
     * ignored; a history row keeps its time until the book is read again.
     */
    fun plan(
        local: SyncSnapshot,
        remote: SyncSnapshot,
        now: Long = System.currentTimeMillis(),
    ): Pair<MergeResult, SyncSnapshot> = planTrusted(withoutFutureTimes(local, now, instead = now).copy(progress = local.progress), withoutFutureTimes(remote, now, instead = 0L))

    /** [snapshot] with the change times after the limit set to [instead]; history rows and tombstones from the future are left out. */
    private fun withoutFutureTimes(snapshot: SyncSnapshot, now: Long, instead: Long): SyncSnapshot {
        val limit = now + FUTURE_TOLERANCE_MS
        fun time(t: Long) = if (t > limit) instead else t
        return snapshot.copy(
            settingsChangedAt = time(snapshot.settingsChangedAt),
            categoryOrderChangedAt = time(snapshot.categoryOrderChangedAt),
            searchesChangedAt = time(snapshot.searchesChangedAt),
            progress = snapshot.progress.filter { it.lastReadAt <= limit },
            deletedProgress = snapshot.deletedProgress.filterValues { it <= limit },
        )
    }

    private fun planTrusted(local: SyncSnapshot, remote: SyncSnapshot): Pair<MergeResult, SyncSnapshot> {
        // Files written before userinfo was stripped may still hold `user:pass@host`; plan() must see the same server.
        val remoteServer = serverId(remote.server)
        val localServer = serverId(local.server)
        val sameServer = remoteServer.isEmpty() || localServer.isEmpty() || remoteServer == localServer
        val settingsWin = remote.settingsChangedAt > local.settingsChangedAt
        val orderWin = remote.categoryOrderChangedAt > local.categoryOrderChangedAt && sameServer
        val searchesWin = remote.searchesChangedAt > local.searchesChangedAt

        val tombstones = HashMap(local.deletedProgress)
        if (sameServer) remote.deletedProgress.forEach { (id, at) -> tombstones[id] = maxOf(at, tombstones[id] ?: 0L) }

        val localRows = local.progress.associateBy { it.arcid }
        val newerRemoteRows = if (!sameServer) emptyList() else remote.progress.filter { r ->
            val l = localRows[r.arcid]
            (l == null || r.lastReadAt > l.lastReadAt) && r.lastReadAt > (tombstones[r.arcid] ?: Long.MIN_VALUE)
        }
        val deletedLocally = local.progress.count { l -> (tombstones[l.arcid] ?: Long.MIN_VALUE) >= l.lastReadAt }
        val mergedRows = (localRows + newerRemoteRows.associateBy { it.arcid }).values
            .filter { row -> row.lastReadAt > (tombstones[row.arcid] ?: Long.MIN_VALUE) }
            .sortedByDescending { it.lastReadAt }

        val merged = local.copy(
            settings = if (settingsWin) remote.settings else local.settings,
            settingsChangedAt = maxOf(local.settingsChangedAt, remote.settingsChangedAt),
            categoryOrder = if (orderWin) remote.categoryOrder else local.categoryOrder,
            categoryOrderChangedAt = if (orderWin) remote.categoryOrderChangedAt else local.categoryOrderChangedAt,
            recentSearches = if (searchesWin) remote.recentSearches.take(MAX_RECENT_SEARCHES) else local.recentSearches,
            searchesChangedAt = maxOf(local.searchesChangedAt, remote.searchesChangedAt),
            server = localServer,
            progress = mergedRows,
            deletedProgress = tombstones,
        )
        val result = MergeResult(
            settingsApplied = settingsWin && remote.settings != local.settings,
            categoryOrderApplied = orderWin && remote.categoryOrder != local.categoryOrder,
            progressUpdated = newerRemoteRows.size,
            progressDeleted = deletedLocally,
            searchesApplied = searchesWin && remote.recentSearches != local.recentSearches,
            skippedOtherServer = !sameServer && (remote.progress.isNotEmpty() || remote.deletedProgress.isNotEmpty()),
        )
        return result to merged
    }

    /**
     * Server identity used to avoid mixing histories of different LANraragi instances: host + port + path, scheme-agnostic.
     * It is written to the sync file, so credentials in the URL (`user:pass@`) are dropped.
     */
    fun serverId(serverUrl: String): String {
        val rest = serverUrl.trim().substringAfter("://").trimEnd('/').lowercase()
        val authority = rest.substringBefore('/')
        return authority.substringAfterLast('@') + rest.substring(authority.length)
    }
}
