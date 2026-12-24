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
        val done = repo.markCompleted("a", "other title", pageCountHint = null)!!
        assertEquals(before, done.previous)
        assertEquals(10, done.pageCount)
        val now = repo.get("a")!!
        assertEquals(9, now.page)
        assertEquals("A", now.title)
        assertTrue(now.isCompleted)
        assertEquals(ReadingMode.WEBTOON, now.readingModeOverride)
    }

    @Test
    fun `markCompleted uses the hint when the row has no page count`() = runBlocking {
        repo.record("a", "A", 0, 0)
        repo.markCompleted("a", "A", pageCountHint = 12)
        assertEquals(11, repo.get("a")!!.page)
        assertEquals(12, repo.get("a")!!.pageCount)
    }

    @Test
    fun `markCompleted changes nothing without a page count`() = runBlocking {
        assertNull(repo.markCompleted("missing", "M", null))
        assertNull(repo.markCompleted("missing", "M", 0))
        assertNull(repo.get("missing"))
        repo.record("a", "A", 2, 0)
        assertNull(repo.markCompleted("a", "A", null))
        assertEquals(2, repo.get("a")!!.page)
    }

    @Test
    fun `a book never read here gets a finished row, and undo removes it without a tombstone`() = runBlocking {
        val done = repo.markCompleted("new", "New", pageCountHint = 5)!!
        assertNull(done.previous)
        val row = repo.get("new")!!
        assertEquals("New", row.title)
        assertTrue(row.isCompleted)
        repo.undoCompletion(done)
        assertNull(repo.get("new"))
        assertTrue(repo.tombstones().isEmpty()) // else the sync would delete the other device's row
    }

    @Test
    fun `undo writes the previous position back`() = runBlocking {
        repo.record("a", "A", 3, 10)
        repo.setReadingModeOverride("a", ReadingMode.RTL)
        val done = repo.markCompleted("a", "A", null)!!
        repo.undoCompletion(done)
        val now = repo.get("a")!!
        assertEquals(3, now.page)
        assertEquals(10, now.pageCount)
        assertEquals(ReadingMode.RTL, now.readingModeOverride)
        assertTrue(now.lastReadAt >= done.previous!!.lastReadAt)
    }

    @Test
    fun `where reading goes on`() {
        // count, local page (0-based), server progress (1-based) -> page
        val table = listOf(
            listOf(20, null, 0) to 0,
            listOf(20, null, 5) to 4,
            listOf(20, null, 20) to 0,
            listOf(20, 3, 0) to 3,
            listOf(20, 3, 9) to 8,
            listOf(20, 9, 4) to 9,
            listOf(20, 19, 4) to 0,
            listOf(20, 3, 20) to 19,
            listOf(0, 3, 0) to 3, // the page count is unknown
            listOf(0, null, 0) to 0,
        )
        for ((args, expected) in table) assertEquals("$args", expected, resumePage(args[0]!!, args[1], args[2]!!))
    }
}
