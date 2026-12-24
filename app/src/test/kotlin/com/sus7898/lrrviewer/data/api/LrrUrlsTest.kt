package com.sus7898.lrrviewer.data.api

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LrrUrlsTest {

    @Test
    fun `normalize adds scheme and strips trailing slash`() {
        assertEquals("http://192.168.0.10:3000", LrrUrls.normalizeBaseUrl(" 192.168.0.10:3000/ "))
        assertEquals("https://nas.example.com/lrr", LrrUrls.normalizeBaseUrl("HTTPS://nas.example.com/lrr/"))
        assertEquals("http://nas.local", LrrUrls.normalizeBaseUrl("http://nas.local/?x=1#frag"))
        assertEquals("", LrrUrls.normalizeBaseUrl("   "))
    }

    @Test
    fun `page url resolution without sub path`() {
        val url = LrrUrls.resolvePageUrl("http://nas:3000", "./api/archives/abc/page?path=001%20a.jpg")
        assertEquals("http://nas:3000/api/archives/abc/page?path=001%20a.jpg", url)
    }

    @Test
    fun `page url resolution behind reverse proxy sub path`() {
        val url = LrrUrls.resolvePageUrl("https://nas.example.com/lrr", "/lrr/api/archives/abc/page?path=sub/01.png")
        assertEquals("https://nas.example.com/lrr/api/archives/abc/page?path=sub/01.png", url)
    }

    @Test
    fun `an absolute url is used only when it is on this server`() {
        assertEquals("https://nas/y.jpg", LrrUrls.resolvePageUrl("https://nas", "https://nas/y.jpg"))
        assertEquals("https://NAS:443/y.jpg", LrrUrls.resolvePageUrl("https://nas/lrr", "https://NAS:443/y.jpg"))
        for (other in listOf("https://evil/y.jpg", "http://nas/y.jpg", "https://nas:8443/y.jpg", "https://nas@evil/y.jpg", "HTTP://evil/y.jpg")) {
            assertNull(other, LrrUrls.resolvePageUrl("https://nas", other))
        }
    }

    @Test
    fun `odd page paths stay on this server`() {
        for (path in listOf("//evil/y.jpg", "@evil/y.jpg", ".evil/y.jpg", ":80/y.jpg", "file:///etc/hosts", "")) {
            val url = LrrUrls.resolvePageUrl("https://nas", path)
            assertEquals("$path became $url", "nas", url!!.toHttpUrl().host)
        }
        assertNull(LrrUrls.resolvePageUrl("", "./api/x"))
    }
}
