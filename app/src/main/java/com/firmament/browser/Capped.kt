package com.firmament.browser

import java.io.InputStream

/** Largest response the app reads into memory (8 MB). Bigger replies fail with a message instead of exhausting memory. */
const val MAX_RESPONSE = 8 shl 20

/** Read a whole HTTP body as text, refusing anything over [max] bytes. */
fun InputStream.readCapped(max: Int = MAX_RESPONSE): String {
    val buf = java.io.ByteArrayOutputStream()
    val chunk = ByteArray(8192)
    while (true) {
        val n = read(chunk)
        if (n < 0) break
        if (buf.size() + n > max) throw IllegalStateException("The server sent more than ${max shr 20} MB, which is too much to load here.")
        buf.write(chunk, 0, n)
    }
    return buf.toString(Charsets.UTF_8.name())
}
