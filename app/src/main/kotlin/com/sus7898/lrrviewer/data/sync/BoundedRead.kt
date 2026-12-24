package com.sus7898.lrrviewer.data.sync

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/** Largest sync / backup file that is read: about 20,000 history rows. */
const val MAX_SYNC_FILE_BYTES = 5 * 1024 * 1024

/** Everything in the stream, or an [IOException] once it is longer than [maxBytes] (a wrong file was picked, or a damaged one). */
fun InputStream.readAtMost(maxBytes: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val n = read(buffer)
        if (n < 0) return out.toByteArray()
        if (out.size() + n > maxBytes) throw IOException("파일이 너무 큽니다 (${maxBytes / 1024 / 1024} MB 초과). 동기화 파일이 맞는지 확인하세요.")
        out.write(buffer, 0, n)
    }
}
