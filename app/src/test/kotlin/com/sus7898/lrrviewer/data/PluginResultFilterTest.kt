package com.sus7898.lrrviewer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginResultFilterTest {

    @Test
    fun `rating and date_added of a plugin are dropped, everything else is kept`() {
        assertEquals("artist:a, plain, ratings:x", PluginResultFilter.tags("artist:a, rating:5,plain, Date_Added:1, RATING : 1, ratings:x"))
        assertEquals("", PluginResultFilter.tags("rating:5"))
        assertEquals("", PluginResultFilter.tags(""))
    }

    @Test
    fun `overlong tags and everything past the total are dropped`() {
        assertEquals("a:b", PluginResultFilter.tags("x:${"y".repeat(199)}, a:b"))
        assertEquals(200, PluginResultFilter.tags("x:${"y".repeat(198)}").length)
        val many = PluginResultFilter.tags((1..5_000).joinToString(",") { "작가:$it" })
        assertTrue(many.toByteArray().size <= 16 * 1024)
        assertTrue(many.startsWith("작가:1, 작가:2, ") && !many.endsWith(","))
    }

    @Test
    fun `title and summary are cut without breaking a character`() {
        assertEquals("t", PluginResultFilter.title("t"))
        assertNull(PluginResultFilter.title(null))
        assertEquals(499, PluginResultFilter.title("a".repeat(499) + "\uD83D\uDE00")!!.length)
        assertEquals("s", PluginResultFilter.summary("s"))
        assertNull(PluginResultFilter.summary(null))
        val cut = PluginResultFilter.summary("가".repeat(5_000))!!
        assertEquals("가".repeat(2730), cut) // 3 bytes each
        assertEquals(8 * 1024, PluginResultFilter.summary("\uD83D\uDE00".repeat(4_000))!!.toByteArray().size)
    }
}
