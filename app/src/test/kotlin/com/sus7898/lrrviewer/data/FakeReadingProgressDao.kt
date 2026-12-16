package com.sus7898.lrrviewer.data

import com.sus7898.lrrviewer.data.db.HistoryTombstoneEntity
import com.sus7898.lrrviewer.data.db.ReadingProgressDao
import com.sus7898.lrrviewer.data.db.ReadingProgressEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/** In-memory [ReadingProgressDao] for JVM tests (the @Transaction default methods run as written). */
class FakeReadingProgressDao : ReadingProgressDao {
    val rows = MutableStateFlow<Map<Pair<String, String>, ReadingProgressEntity>>(emptyMap())
    val tombstoneRows = MutableStateFlow<Map<Pair<String, String>, HistoryTombstoneEntity>>(emptyMap())

    override fun observeRecent(serverId: String, limit: Int): Flow<List<ReadingProgressEntity>> =
        rows.map { m -> m.values.filter { it.serverId == serverId }.sortedByDescending { it.lastReadAt }.take(limit) }

    override suspend fun all(serverId: String) = rows.value.values.filter { it.serverId == serverId }

    override suspend fun get(serverId: String, arcid: String) = rows.value[serverId to arcid]

    override suspend fun upsert(entity: ReadingProgressEntity) = rows.update { it + ((entity.serverId to entity.arcid) to entity) }

    override suspend fun setReadingModeOverride(serverId: String, arcid: String, mode: String?) = rows.update { m ->
        val e = m[serverId to arcid] ?: return@update m
        m + ((serverId to arcid) to e.copy(readingModeOverride = mode))
    }

    override suspend fun delete(serverId: String, arcid: String) = rows.update { it - (serverId to arcid) }

    override suspend fun deleteAll(serverId: String) = rows.update { m -> m.filterKeys { it.first != serverId } }

    override suspend fun updatePosition(serverId: String, arcid: String, title: String, page: Int, pageCount: Int, at: Long): Int {
        val e = rows.value[serverId to arcid] ?: return 0
        upsert(e.copy(title = title.ifEmpty { e.title }, page = page, pageCount = pageCount, lastReadAt = at))
        return 1
    }

    override suspend fun upsertTombstones(rows: List<HistoryTombstoneEntity>) =
        tombstoneRows.update { m -> m + rows.associateBy { it.serverId to it.arcid } }

    override suspend fun tombstones(serverId: String) = tombstoneRows.value.values.filter { it.serverId == serverId }

    override suspend fun pruneTombstones(serverId: String, before: Long) =
        tombstoneRows.update { m -> m.filterValues { it.serverId != serverId || it.deletedAt >= before } }

    override suspend fun deleteMany(serverId: String, arcids: List<String>) =
        rows.update { m -> m.filterKeys { !(it.first == serverId && it.second in arcids) } }
}
