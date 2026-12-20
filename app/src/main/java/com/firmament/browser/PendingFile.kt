package com.firmament.browser

/** Text of a file another app handed to Firmament. The tool it opens in reads it once with Fm.incoming(). */
object PendingFile {
    @Volatile var text: String = ""
    fun take(): String { val t = text; text = ""; return t }
}
