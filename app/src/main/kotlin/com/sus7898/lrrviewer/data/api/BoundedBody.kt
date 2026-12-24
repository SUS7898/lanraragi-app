package com.sus7898.lrrviewer.data.api

import okhttp3.ResponseBody

/** Largest API answer read into memory. The page list or search result of a huge library stays far below. */
const val MAX_API_BODY_BYTES = 64L * 1024 * 1024

/**
 * The body as text, or [LrrException.TooLarge] when it is longer than [maxBytes]. Counts the bytes after decompression and
 * does not trust `Content-Length`, which may be missing.
 */
fun ResponseBody.stringAtMost(maxBytes: Long): String {
    if (contentLength() > maxBytes || source().request(maxBytes + 1)) throw LrrException.TooLarge(maxBytes)
    return string()
}
