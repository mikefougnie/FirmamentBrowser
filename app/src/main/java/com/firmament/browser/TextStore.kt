package com.firmament.browser

import android.content.Context
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * In-memory home for big text: page sources, pasted code, the scratchpad.
 *
 * Android's clipboard and Intent extras go through Binder, which fails somewhere around
 * 1 MB. Nothing large in Firmament travels that way: screens pass a short document ID,
 * and the text itself stays here. The scratchpad is also mirrored to a file so it
 * survives the app being killed.
 */
object TextStore {
    enum class Mode { SOURCE, BLANK, PICKED, FILE }

    class Doc(
        val title: String,
        @Volatile var text: String,
        val url: String = "",
        val mime: String = "",
        val tabId: String? = null,
        val raw: Boolean = false,
        val mode: Mode = Mode.SOURCE,
        @Volatile var css: String = "",   // for PICKED (element + its CSS)
        val path: String? = null,          // file on disk (project files): editor gets a Save button
    )

    private val docs = ConcurrentHashMap<String, Doc>()
    fun put(d: Doc): String = UUID.randomUUID().toString().also { docs[it] = d }
    fun get(id: String?): Doc? = id?.let { docs[it] }
    fun remove(id: String?) { id?.let { docs.remove(it) } }

    // ---------------- Scratchpad ----------------
    private var file: File? = null
    @Volatile private var pad: String? = null

    fun init(ctx: Context) {
        if (file == null) file = File(ctx.filesDir, "scratchpad.txt")
    }

    var scratchpad: String
        get() = pad ?: (file?.takeIf { it.exists() }?.readText() ?: "").also { pad = it }
        set(v) { pad = v; val f = file; if (f != null) thread { f.writeText(v) } }
}

/**
 * Lets the editor act on the tab it came from while staying open (live edit loop).
 * MainActivity installs the handler.
 */
object EditorBus {
    /** action: live | override | unoverride | preview | newtab | playground. cb gets a status message. */
    var handler: ((docId: String, action: String, text: String, cb: (String) -> Unit) -> Unit)? = null
}

/** Keep content out from under the status bar, nav bar and keyboard (edge-to-edge on Android 15+). */
fun applySystemInsets(v: android.view.View) {
    androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(v) { view, insets ->
        val t = androidx.core.view.WindowInsetsCompat.Type.systemBars() or
            androidx.core.view.WindowInsetsCompat.Type.ime() or androidx.core.view.WindowInsetsCompat.Type.displayCutout()
        val b = insets.getInsets(t)
        view.setPadding(b.left, b.top, b.right, b.bottom)
        androidx.core.view.WindowInsetsCompat.CONSUMED
    }
}
