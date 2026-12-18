package com.auravpn.app.data

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** قراءة محدودة: لا تُحمّل ملفاً ضخماً كاملاً في الذاكرة قبل فحص حجمه. */
fun InputStream.readBytesBounded(maxBytes: Int): ByteArray {
    require(maxBytes >= 0)
    val out = ByteArrayOutputStream(minOf(maxBytes, 64 * 1024))
    val buffer = ByteArray(16 * 1024)
    var total = 0
    while (true) {
        val want = minOf(buffer.size, maxBytes + 1 - total)
        if (want <= 0) break
        val read = read(buffer, 0, want)
        if (read < 0) break
        total += read
        require(total <= maxBytes) { "too large" }
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}
