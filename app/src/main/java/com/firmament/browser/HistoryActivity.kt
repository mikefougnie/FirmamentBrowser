package com.firmament.browser

import android.content.Intent
import android.os.Bundle
import android.webkit.JavascriptInterface
import org.json.JSONArray
import org.json.JSONObject

/** Full browsing history: search, grouped by day, delete, clear. */
class HistoryTool(act: androidx.appcompat.app.AppCompatActivity) : WebTool(act) {
    override val page = "history/index.html"
    override fun bridge(): Any = HistBridge()

    override fun onAttached() { History.init(this); }

    inner class HistBridge : BaseBridge() {
        @JavascriptInterface fun list(q: String): String = JSONArray(History.search(q).map { v ->
            JSONObject().put("id", v.id).put("url", v.url).put("title", v.title).put("at", v.time)
        }).toString()
        @JavascriptInterface fun closed(): String = JSONArray(History.closed.toList().map { c ->
            JSONObject().put("url", c.url).put("title", c.title).put("at", c.time)
        }).toString()
        @JavascriptInterface fun remove(id: Long) = History.remove(id)
        @JavascriptInterface fun clear(sinceMs: Long) = History.clear(sinceMs)
        @JavascriptInterface fun open(url: String, mode: String) = runOnUiThread {
            val m = MainActivity.instance
            if (m != null) m.runOnUiThread {
                when (mode) { "new" -> m.newTab(url, newSession = false); "session" -> m.newTab(url, newSession = true); else -> m.tab()?.load(url) ?: m.newTab(url, newSession = false) }
            }
            startActivity(Intent(this@HistoryTool, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)); finish()
        }
        @JavascriptInterface fun bookmark(url: String, title: String) { Bookmarks.init(this@HistoryTool); Bookmarks.add(Bookmarks.lastFolder, title, url); toast("Bookmarked") }
    }
}

/** The old way in: opens the tab. */
class HistoryActivity : ToolActivity("history")
