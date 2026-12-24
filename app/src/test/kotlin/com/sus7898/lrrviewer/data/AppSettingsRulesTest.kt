package com.sus7898.lrrviewer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppSettingsRulesTest {

    @Test
    fun `an empty key field keeps the stored key`() {
        val s = AppSettings(apiKey = "stored")
        assertEquals("stored", s.apiKeyOr(""))
        assertEquals("stored", s.apiKeyOr("  "))
        assertEquals("new", s.apiKeyOr(" new "))
        assertEquals("", AppSettings().apiKeyOr(""))
    }

    @Test
    fun `mobile data has its own prefetch count`() {
        val s = AppSettings(prefetchPages = 5, prefetchPagesMetered = 0)
        assertEquals(5, s.prefetchCount(metered = false))
        assertEquals(0, s.prefetchCount(metered = true))
        assertEquals(1, AppSettings().prefetchCount(metered = true))
    }

    @Test
    fun `updates wait for an unmetered network unless the setting is off`() {
        assertTrue(AppSettings().holdsUpdateDownload(metered = true))
        assertFalse(AppSettings().holdsUpdateDownload(metered = false))
        assertFalse(AppSettings(updateOnUnmeteredOnly = false).holdsUpdateDownload(metered = true))
    }
}
