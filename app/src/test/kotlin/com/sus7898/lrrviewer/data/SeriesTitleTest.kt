package com.sus7898.lrrviewer.data

import com.sus7898.lrrviewer.data.SeriesTitle.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Normalizer

/** docs/design/2026-12-bundle-b.md B3. */
class SeriesTitleTest {

    private data class Case(val title: String, val key: String, val kind: Kind, val number: Double)

    @Test
    fun `titles with a volume or chapter number`() {
        val cases = listOf(
            Case("제목 3권", "제목", Kind.VOLUME, 3.0),
            Case("제목3권", "제목", Kind.VOLUME, 3.0),
            Case("제목 제3권", "제목", Kind.VOLUME, 3.0),
            Case("제목 03권 (완)", "제목", Kind.VOLUME, 3.0),
            Case("제목 12권 완결", "제목", Kind.VOLUME, 12.0),
            Case("제목 3화", "제목", Kind.CHAPTER, 3.0),
            Case("제목 12.5화", "제목", Kind.CHAPTER, 12.5),
            Case("원피스 1080화", "원피스", Kind.CHAPTER, 1080.0),
            Case("제목 2부 7화", "제목 2부", Kind.CHAPTER, 7.0),
            Case("20세기 소년 5권", "20세기 소년", Kind.VOLUME, 5.0),
            Case("[작가] 제목 3권 [한글]", "[작가] 제목", Kind.VOLUME, 3.0),
            Case("제목 3권 (1)", "제목", Kind.VOLUME, 3.0),
            Case("제목　３권", "제목", Kind.VOLUME, 3.0),
            Case("タイトル 第3巻", "タイトル", Kind.VOLUME, 3.0),
            Case("Title v03", "title", Kind.VOLUME, 3.0),
            Case("Title v03 (2020) (Digital)", "title", Kind.VOLUME, 3.0),
            Case("Title Vol.3", "title", Kind.VOLUME, 3.0),
            Case("Title, Volume 3", "title", Kind.VOLUME, 3.0),
            Case("Title Vol.3 Ch.12", "title vol.3", Kind.CHAPTER, 12.0),
            Case("Title Chapter 12", "title", Kind.CHAPTER, 12.0),
            Case("Title 12", "title", Kind.PLAIN, 12.0),
            Case("My  Title_012", "my title", Kind.PLAIN, 12.0),
            Case("Title - 03", "title", Kind.PLAIN, 3.0),
            Case("Title (3)", "title", Kind.PLAIN, 3.0),
            Case("Title （３）", "title", Kind.PLAIN, 3.0),
            Case("Title #3", "title", Kind.PLAIN, 3.0),
            Case("Title 3 (2020)", "title", Kind.PLAIN, 3.0),
        )
        for (c in cases) {
            val s = SeriesTitle.parse(c.title)
            assertNotNull(c.title, s)
            assertEquals(c.title, c, Case(c.title, s!!.key, s.kind, s.number))
        }
    }

    @Test
    fun `titles without a clear number of a series`() {
        val titles = listOf(
            "", "제목", "3권", "제3권", "12", "#3",
            "Best of 2024", "Title (2024)", "제목 2024", // years
            "Title 1080p", "Title 1080", "Title [1080p]", "01 portrait 1400x2000", // resolutions
            "제목 1-5권", "제목 1권~5권", "Title 1 - 5", "Title 2024-12", "Title 2024-12-05", // ranges, dates
            "Se7en", "Title3", "제목 상권", "제목 3권 부록", "Title 3rd", "Rev3", "100%",
        )
        for (t in titles) assertNull(t, SeriesTitle.parse(t))
    }

    private fun follows(a: String, b: String) = SeriesTitle.parse(a)!!.isFollowedBy(SeriesTitle.parse(b)!!)

    @Test
    fun `only a later number of the same kind and series follows`() {
        assertTrue(follows("제목 3권", "제목 04권 (완)"))
        assertTrue(follows("Title 9", "TITLE  10"))
        assertTrue(follows("제목 3화", "제목 3.5화"))
        assertTrue(!follows("제목 3권", "제목 2권"))
        assertTrue(!follows("제목 3권", "제목 3권"))
        assertTrue(!follows("제목 3권", "제목 4화"))
        assertTrue(!follows("제목 3권", "제목 외전 4권"))
        assertTrue(!follows("Area 51", "Apollo 13"))
    }

    @Test
    fun `a decomposed title from a Mac is the same title`() {
        val decomposed = Normalizer.normalize("제목 3권", Normalizer.Form.NFD)
        assertEquals(SeriesTitle.parse("제목 3권"), SeriesTitle.parse(decomposed))
    }

    @Test
    fun `the search term has no search syntax in it`() {
        assertEquals("Who? What? Why?", SeriesTitle.searchTerm("Who, What? Why*"))
        assertEquals("?quoted? ?tag? A?B", SeriesTitle.searchTerm("\"quoted\" [tag] A%B"))
        assertEquals("?minus", SeriesTitle.searchTerm(" -minus "))
        assertEquals("money?", SeriesTitle.searchTerm("money$"))
        assertEquals(100, SeriesTitle.searchTerm("가".repeat(300)).length)
        assertEquals("?작가? 제목? 부제", SeriesTitle.parse("[작가] 제목, 부제 3권")!!.searchTerm)
    }
}
