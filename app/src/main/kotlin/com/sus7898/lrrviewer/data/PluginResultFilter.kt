package com.sus7898.lrrviewer.data

import com.sus7898.lrrviewer.data.api.Archive

/**
 * What of a metadata plugin's result may be written to an archive. The texts come from web sites, so their size is limited,
 * and a plugin must not set the tags this app gives a meaning: the user's rating and the date the archive was added.
 */
object PluginResultFilter {
    private const val MAX_TAG_CHARS = 200
    private const val MAX_TAGS_BYTES = 16 * 1024
    private const val MAX_TITLE_CHARS = 500
    private const val MAX_SUMMARY_BYTES = 8 * 1024
    private val RESERVED = setOf(Archive.RATING_NAMESPACE, "date_added")

    /** Reserved and overlong tags are left out; so is everything after the total limit. */
    fun tags(newTags: String): String {
        val kept = StringBuilder()
        var bytes = 0
        for (tag in Archive.parseTags(newTags)) {
            if (tag.namespace.lowercase() in RESERVED || tag.raw.length > MAX_TAG_CHARS) continue
            val piece = if (kept.isEmpty()) tag.raw else ", ${tag.raw}"
            bytes += piece.toByteArray().size
            if (bytes > MAX_TAGS_BYTES) break
            kept.append(piece)
        }
        return kept.toString()
    }

    fun title(title: String?): String? = title?.let { if (it.length <= MAX_TITLE_CHARS) it else it.take(MAX_TITLE_CHARS).dropHalfPair() }

    fun summary(summary: String?): String? {
        if (summary == null || summary.toByteArray().size <= MAX_SUMMARY_BYTES) return summary
        var bytes = 0
        var end = 0
        while (end < summary.length) {
            val cp = summary.codePointAt(end)
            bytes += if (cp < 0x80) 1 else if (cp < 0x800) 2 else if (cp < 0x10000) 3 else 4
            if (bytes > MAX_SUMMARY_BYTES) break
            end += Character.charCount(cp)
        }
        return summary.substring(0, end)
    }

    /** Cutting between the two halves of an emoji would leave a broken character. */
    private fun String.dropHalfPair(): String = if (isNotEmpty() && last().isHighSurrogate()) dropLast(1) else this
}
