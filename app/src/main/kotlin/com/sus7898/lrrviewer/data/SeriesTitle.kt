package com.sus7898.lrrviewer.data

import java.text.Normalizer

/**
 * A title that ends in a volume or chapter number: "제목 3권", "Title v03 [Korean]", "Title (3)". Guessing wrong would offer
 * the wrong book as "다음 권", so whatever is not clearly a number of a series gives null: years, resolutions, ranges.
 */
data class SeriesTitle(
    /** The part before the number, for comparing: lower case, single spaces, half-width characters. */
    val key: String,
    val kind: Kind,
    val number: Double,
    /** What follows the number, e.g. "[korean]". */
    val tail: String,
    /** The part before the number, safe to use as a term of the server's search ([searchTerm]). */
    val searchTerm: String,
) {
    /** "3권" and "3화" count different things; [PLAIN] = a bare number. */
    enum class Kind { VOLUME, CHAPTER, PLAIN }

    /** [other] is a later number of the same series. */
    fun isFollowedBy(other: SeriesTitle): Boolean = key == other.key && kind == other.kind && other.number > number

    /** [other] is this number or an earlier one of the same series: read already by whoever is at this one. */
    fun isPrecededBy(other: SeriesTitle): Boolean = key == other.key && kind == other.kind && other.number <= number

    companion object {
        // [0-9], not \d: on Android that also means other scripts' digits, which toDouble() rejects.
        private const val NUMBER = """([0-9]{1,4}(?:\.[0-9]{1,2})?)"""
        private const val VOLUMES = "권|卷|巻"
        private const val CHAPTERS = "화|話|话|회|回"

        /** Titles end in one of these; group 1 = everything before the number. */
        private val UNIT_AFTER = Regex("""^(.*?)(?<![0-9.])$NUMBER\s*($VOLUMES|$CHAPTERS)(?:\s*(?:완결|완|完))?$""")
        private val MARK_BEFORE = Regex(
            """^(.*?)(?<![\p{L}0-9])(vol(?:ume)?|v|ch(?:apter|ap)?|c|ep(?:isode)?)\.?\s*$NUMBER$""",
            RegexOption.IGNORE_CASE,
        )
        private val HASH = Regex("""^(.*?)#\s*$NUMBER$""")

        /** At most three digits: "(2020)" and "Title 2024" are years, "Title 1080" may be a resolution. */
        private val BRACKETS = Regex("""^(.*?)[(\[]\s*([0-9]{1,3})\s*[)\]]$""")
        private val BARE = Regex("""^(.*?[\s_\-])([0-9]{1,3}(?:\.[0-9]{1,2})?)$""")

        /** "[Korean]", "(완)", "【DL판】" at the end. */
        private val TRAILING_GROUP = Regex("""\s*(?:\[[^\[\]]*\]|\([^()]*\)|\{[^\{\}]*\}|【[^【】]*】)$""")

        /** "1-5권", "1권~5", "2024-12": a range or a date, not one volume. */
        private val RANGE_START = Regex("""[0-9]\s*(?:$VOLUMES|$CHAPTERS)?\s*[\-~–—]\s*$""")
        private val ORDINAL_MARK = Regex("""(?:^|\s)[제第]\s*$""")
        private const val SEPARATORS = " \t_-–—:.,~·#"
        private val SPACES = Regex("""[\s_]+""")

        fun parse(title: String): SeriesTitle? {
            val text = Normalizer.normalize(title, Normalizer.Form.NFC).halfWidth().trim()
            var head = text
            while (head.isNotEmpty()) {
                match(head)?.let { (prefix, kind, number) -> return build(prefix, kind, number, text.substring(head.length)) }
                val group = TRAILING_GROUP.find(head) ?: return null
                head = head.substring(0, group.range.first).trimEnd()
            }
            return null
        }

        private fun match(s: String): Triple<String, Kind, Double>? {
            UNIT_AFTER.find(s)?.let { m ->
                val (prefix, number, unit) = m.destructured
                return Triple(prefix, if (Regex(VOLUMES).matches(unit)) Kind.VOLUME else Kind.CHAPTER, number.toDouble())
            }
            MARK_BEFORE.find(s)?.let { m ->
                val (prefix, mark, number) = m.destructured
                return Triple(prefix, if (mark.startsWith("v", ignoreCase = true)) Kind.VOLUME else Kind.CHAPTER, number.toDouble())
            }
            // "제목 3권 (1)": a second copy of volume 3, not number 1 of something. The caller drops the "(1)" and looks again.
            val brackets = BRACKETS.find(s)?.takeIf { m ->
                val before = m.groupValues[1].trimEnd()
                UNIT_AFTER.find(before) == null && MARK_BEFORE.find(before) == null
            }
            val m = HASH.find(s) ?: brackets ?: BARE.find(s) ?: return null
            val (prefix, number) = m.destructured
            return Triple(prefix, Kind.PLAIN, number.toDouble())
        }

        private fun build(rawPrefix: String, kind: Kind, number: Double, rawTail: String): SeriesTitle? {
            if (RANGE_START.containsMatchIn(rawPrefix)) return null
            val prefix = rawPrefix.replace(ORDINAL_MARK, "").trim { it in SEPARATORS }
            // "3권" alone, or only digits and signs before it, names no series.
            if (prefix.count { it.isLetter() } < 1 || prefix.count { it.isLetterOrDigit() } < 2) return null
            return SeriesTitle(prefix.normalized(), kind, number, rawTail.normalized(), searchTerm(prefix))
        }

        private fun String.normalized(): String = lowercase().replace(SPACES, " ").trim()

        /** Full-width digits, letters and signs, and the ideographic space. */
        private fun String.halfWidth(): String = buildString(length) {
            for (c in this@halfWidth) append(
                when (c) {
                    in '\uFF01'..'\uFF5E' -> c - 0xFEE0
                    '\u3000' -> ' '
                    else -> c
                },
            )
        }

        /**
         * [text] as one term of a LANraragi search. Not in quotes: a quoted term matches whole titles only (Search.pm). The
         * characters with a meaning there (comma, quote, wildcards, `$`, a leading `-`) become `?`, "any one character".
         */
        fun searchTerm(text: String): String {
            val safe = text.trim().take(MAX_TERM).map { if (it in ",\"*%$?[]^\\") '?' else it }.joinToString("").trimEnd()
            return if (safe.startsWith("-")) "?" + safe.drop(1) else safe
        }

        /** The term matches anywhere in a title, so a cut one only finds more. */
        private const val MAX_TERM = 100
    }
}
