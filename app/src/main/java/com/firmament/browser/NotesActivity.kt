package com.firmament.browser

import android.webkit.JavascriptInterface
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Notes: plain-text notes, optionally tied to the page you were on. Saved in the app's files. */
class NotesTool(act: androidx.appcompat.app.AppCompatActivity) : WebTool(act) {
    override val page = "notes/index.html"
    override fun bridge(): Any = NotesBridge()

    private val file get() = File(filesDir, "notes.json")
    private fun load(): JSONArray = runCatching { JSONArray(file.readText()) }.getOrDefault(JSONArray())
    @Synchronized private fun store(a: JSONArray) { val tmp = File(filesDir, "notes.json.tmp"); tmp.writeText(a.toString()); tmp.renameTo(file) }

    inner class NotesBridge : BaseBridge() {
        @JavascriptInterface fun list(): String = load().toString()
        /** Insert or update one note {id, title, body, url, pageTitle, updated}. */
        @JavascriptInterface fun save(json: String): Boolean = runCatching {
            val n = JSONObject(json); val a = load(); val out = JSONArray(); var found = false
            for (i in 0 until a.length()) { val o = a.getJSONObject(i); if (o.optString("id") == n.optString("id")) { out.put(n); found = true } else out.put(o) }
            if (!found) out.put(n)
            store(out)
        }.isSuccess
        @JavascriptInterface fun remove(id: String): Boolean = runCatching {
            val a = load(); val out = JSONArray()
            for (i in 0 until a.length()) a.getJSONObject(i).let { if (it.optString("id") != id) out.put(it) }
            store(out)
        }.isSuccess
        /** The page open in the browser: {url, title} (empty if it isn't a web page). */
        @JavascriptInterface fun currentPage(): String {
            val t = MainActivity.instance?.tab()
            return JSONObject().put("url", t?.url?.takeIf { it.startsWith("http") } ?: "").put("title", t?.title ?: "").toString()
        }
        @JavascriptInterface fun openUrl(url: String) = runOnUiThread {
            MainActivity.instance?.let { m -> m.runOnUiThread { m.newTab(url, false) } }; finish()
        }
        @JavascriptInterface fun share(title: String, text: String) = runOnUiThread {
            startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                .putExtra(android.content.Intent.EXTRA_SUBJECT, title).putExtra(android.content.Intent.EXTRA_TEXT, text), "Share note"))
        }
    }
}

/** The old way in: opens the tab. */
class NotesActivity : ToolActivity("notes")
