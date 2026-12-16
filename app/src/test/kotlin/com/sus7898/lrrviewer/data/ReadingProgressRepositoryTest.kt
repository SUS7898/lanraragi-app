package com.sus7898.lrrviewer.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingProgressRepositoryTest {

    private val dao = FakeReadingProgressDao()
    private val repo = ReadingProgressRepository(dao)

    @Test
    fun `markCompleted moves to the last page and returns the previous row`() = runBlocking {
        repo.record("a", "A", 3, 10)
        repo.setReadingModeOverride("a", ReadingMode.WEBTOON)
        val before = repo.get("a")!!
        val previous = repo.markCompleted("a", pageCountHint = null)
        assertEquals(before, previous)
        val now = repo.get("a")!!
        assertEquals(9, now.page)
        assertTrue(now.isCompleted)
        assertEquals(ReadingMode.WEBTOON, now.readingModeOverride)
    }

    @Test
    fun `markCompleted uses the hint when the row has no page count`() = runBlocking {
        repo.record("a", "A", 0, 0)
        repo.markCompleted("a", pageCountHint = 12)
        assertEquals(11, repo.get("a")!!.page)
        assertEquals(12, repo.get("a")!!.pageCount)
    }

    @Test
    fun `markCompleted changes nothing without a row or a page count`() = runBlocking {
        assertNull(repo.markCompleted("missing", 10))
        repo.record("a", "A", 2, 0)
        assertNull(repo.markCompleted("a", null))
        assertEquals(2, repo.get("a")!!.page)
    }

    @Test
    fun `restore writes the previous position back`() = runBlocking {
        repo.record("a", "A", 3, 10)
        repo.setReadingModeOverride("a", ReadingMode.RTL)
        val previous = repo.markCompleted("a", null)!!
        repo.restore(previous)
        val now = repo.get("a")!!
        assertEquals(3, now.page)
        assertEquals(10, now.pageCount)
        assertEquals(ReadingMode.RTL, now.readingModeOverride)
        assertTrue(now.lastReadAt >= previous.lastReadAt)
    }
}
