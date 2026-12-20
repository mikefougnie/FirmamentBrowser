package com.firmament.browser

import android.content.Context
import android.webkit.JavascriptInterface
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Notes: plain-text notes, optionally tied to the page you were on. Saved in the app's files. */
class NotesTool(act: androidx.appcompat.app.AppCompatActivity) : WebTool(act) {
    override val page = "notes/index.html"
    override fun bridge(): Any = NotesBridge()

    private fun load(): JSONArray = NoteSync.load(this)
    private fun store(a: JSONArray) = NoteSync.store(this, a)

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
            NoteSync.tomb(this@NotesTool, id)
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

/** Notes on this phone (notes.json), and their sync with the account (see FirmSync). */
object NoteSync {
    private const val PREFS = "fmsync"
    private fun file(c: Context) = File(c.filesDir, "notes.json")
    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(c: Context): JSONArray = runCatching { JSONArray(file(c).readText()) }.getOrDefault(JSONArray())

    @Synchronized fun store(c: Context, a: JSONArray) {
        val tmp = File(c.filesDir, "notes.json.tmp"); tmp.writeText(a.toString()); tmp.renameTo(file(c))
    }

    /** Remember a deleted note, so the other phones delete it too. */
    @Synchronized fun tomb(c: Context, id: String) {
        val t = JSONArray(prefs(c).getString("note_tombs", "[]"))
        t.put(JSONObject().put("id", id).put("at", System.currentTimeMillis()))
        prefs(c).edit().putString("note_tombs", t.toString()).apply()
    }

    /** Notes edited after [since] (local clock), and deletions after it, for the server. */
    fun outgoing(c: Context, since: Long): JSONArray {
        val out = JSONArray()
        val a = load(c)
        for (i in 0 until a.length()) {
            val n = a.getJSONObject(i)
            if (n.optLong("updated") > since) out.put(JSONObject()
                .put("id", n.optString("id")).put("title", n.optString("title")).put("body", n.optString("body"))
                .put("url", n.optString("url")).put("pageTitle", n.optString("pageTitle")).put("updated", n.optLong("updated")))
        }
        val t = JSONArray(prefs(c).getString("note_tombs", "[]"))
        for (i in 0 until t.length()) {
            val o = t.getJSONObject(i)
            if (o.optLong("at") > since) out.put(JSONObject().put("id", o.optString("id")).put("deleted", true))
        }
        return out
    }

    /** Apply the account's notes to this phone. Remote items win; local edits were pushed just before. */
    @Synchronized fun applyRemote(c: Context, items: JSONArray) {
        val list = mutableListOf<JSONObject>()
        val a = load(c)
        for (i in 0 until a.length()) list += a.getJSONObject(i)
        for (i in 0 until items.length()) {
            val o = items.getJSONObject(i)
            val id = o.optString("id")
            if (id.isEmpty()) continue
            list.removeAll { it.optString("id") == id }
            if (!o.optBoolean("deleted")) list += JSONObject().put("id", id).put("title", o.optString("title"))
                .put("body", o.optString("body")).put("url", o.optString("url"))
                .put("pageTitle", o.optString("pageTitle")).put("updated", o.optLong("updated"))
        }
        val out = JSONArray(); list.forEach { out.put(it) }
        store(c, out)
    }
}

/** The old way in: opens the tab. */
class NotesActivity : ToolActivity("notes")
