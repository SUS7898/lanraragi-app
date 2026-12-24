package com.sus7898.lrrviewer.ui.reader

import com.sus7898.lrrviewer.data.PageSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WebtoonLayoutTest {

    @Test
    fun `unknown pages are pending, normal pages whole, tall strips tiled`() {
        val sizes = mapOf(0 to PageSize(800, 1200), 2 to PageSize(800, 5000))
        val items = buildWebtoonItems(pageCount = 3, sizes = sizes, maxTileHeight = 2048)

        assertEquals(listOf("0_0", "1_0", "2_0", "2_1", "2_2"), items.map { it.key })
        assertTrue(items[0] is WebtoonItem.Whole)
        assertTrue(items[1] is WebtoonItem.Pending)
        val tiles = items.filterIsInstance<WebtoonItem.Tile>()
        assertEquals(listOf(0, 2048, 4096), tiles.map { it.top })
        assertEquals(listOf(2048, 2048, 904), tiles.map { it.height })
        assertEquals(3, tiles.first().count)
        assertEquals(800f / 2048f, tiles.first().aspect, 1e-6f)
        assertEquals(800f / 904f, tiles.last().aspect, 1e-6f)
    }

    @Test
    fun `tile zero keeps the pending key so the scroll anchor survives size discovery`() {
        assertEquals(WebtoonItem.Pending(4).key, WebtoonItem.Tile(4, 0, 2, 0, 2048, 800).key)
        assertEquals(WebtoonItem.Pending(4).key, WebtoonItem.Whole(4, PageSize(800, 1000)).key)
    }

    @Test
    fun `no row is too tall or too flat for Compose, and no part of a page is lost`() {
        val sizes = listOf(300 to 9000, 100 to 65_535, 40 to 2000, 9000 to 500, 60_000 to 1, 1 to 1, 1 to Int.MAX_VALUE, Int.MAX_VALUE to 1)
        for ((w, h) in sizes) {
            val items = buildWebtoonItems(1, mapOf(0 to PageSize(w, h)))
            assertTrue("$w x $h: ${items.size} rows", items.size in 1..500)
            for (item in items) assertTrue("$w x $h: ${item.aspect}", item.aspect in MIN_ROW_ASPECT..MAX_ROW_ASPECT || item is WebtoonItem.Tile && item.aspect >= MIN_ROW_ASPECT)
            val tiles = items.filterIsInstance<WebtoonItem.Tile>()
            if (tiles.isNotEmpty()) {
                assertEquals(h, tiles.sumOf { it.height })
                assertEquals(tiles.map { it.top }, tiles.runningFold(0) { top, t -> top + t.height }.dropLast(1))
            }
            assertTrue(PageSize(w, h).stripAspect in 0.02f..MAX_ROW_ASPECT)
        }
        // Ordinary webtoon strips keep the full band height.
        assertEquals(2048, buildWebtoonItems(1, mapOf(0 to PageSize(800, 20_000))).filterIsInstance<WebtoonItem.Tile>().first().height)
    }

    @Test
    fun `a narrow page that fits in one bitmap is not split`() {
        for ((w, h) in listOf(300 to 2000, 300 to 2048, 40 to 2000)) {
            val item = buildWebtoonItems(1, mapOf(0 to PageSize(w, h))).single()
            assertTrue("$w x $h", item is WebtoonItem.Whole)
            assertTrue("$w x $h: ${item.aspect}", item.aspect >= MIN_ROW_ASPECT)
        }
        val tiles = buildWebtoonItems(1, mapOf(0 to PageSize(300, 2049))).filterIsInstance<WebtoonItem.Tile>()
        assertEquals(listOf(1500, 549), tiles.map { it.height })
    }

    @Test
    fun `page to row mapping`() {
        val items = buildWebtoonItems(3, mapOf(1 to PageSize(800, 4100)))
        assertEquals(0, items.firstIndexOfPage(0))
        assertEquals(1, items.firstIndexOfPage(1))
        assertEquals(4, items.firstIndexOfPage(2))
        assertEquals(items.lastIndex, items.firstIndexOfPage(99))
        assertEquals(null, emptyList<WebtoonItem>().firstIndexOfPage(0))
    }

    @Test
    fun `sample size is the largest power of two that still covers the target width`() {
        assertEquals(1, sampleSizeFor(800, 1080))
        assertEquals(1, sampleSizeFor(2000, 1080))
        assertEquals(2, sampleSizeFor(2160, 1080))
        assertEquals(4, sampleSizeFor(5000, 1080))
        assertEquals(1, sampleSizeFor(0, 1080))
    }
}
