package com.sus7898.lrrviewer.data

import com.sus7898.lrrviewer.data.api.ServerInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WriteAccessTest {

    @Test
    fun `a key or a server without a password, and an unknown server needs the key`() {
        val open = ServerInfo(has_password = false)
        val protected = ServerInfo(has_password = true)
        val table = listOf(
            Triple("key", null, true),
            Triple("key", open, true),
            Triple("key", protected, true),
            Triple("", null, false),
            Triple("  ", null, false),
            Triple("", protected, false),
            Triple("", open, true),
        )
        for ((key, info, expected) in table) assertEquals("$key / $info", expected, WriteAccess.canWrite(AppSettings(apiKey = key), info))
    }

    @Test
    fun `the info counts only for the server it was read from`() = runBlocking<Unit> {
        val settings = MutableStateFlow(AppSettings(serverUrl = "http://a"))
        val access = WriteAccess(settings)
        suspend fun check(expected: Boolean) {
            assertEquals(expected, access.allowed)
            assertEquals(expected, access.changes.first())
        }
        check(false)
        access.onServerInfo("http://a", ServerInfo(has_password = false))
        check(true)
        settings.value = settings.value.copy(serverUrl = "http://b")
        assertNull(access.info)
        check(false)
        access.onServerInfo("http://a", ServerInfo(has_password = false)) // a late answer of the old server
        check(false)
        settings.value = settings.value.copy(apiKey = "k")
        check(true)
    }

    @Test
    fun `changed archives are handed over once and tankoubons never`() {
        val changed = ChangedArchives()
        changed.add("a")
        changed.add("TANK_1")
        changed.add("b")
        changed.add("a")
        assertEquals(setOf("a", "b"), changed.take())
        assertEquals(emptySet<String>(), changed.take())
    }
}
