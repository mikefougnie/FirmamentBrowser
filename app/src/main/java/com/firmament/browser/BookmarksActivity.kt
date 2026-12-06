package com.firmament.browser

import android.content.Intent
import android.os.Bundle
import android.webkit.JavascriptInterface
import org.json.JSONArray
import org.json.JSONObject

/** Bookmarks manager: folders, search, edit, move, import/export. */
class BookmarksTool(act: androidx.appcompat.app.AppCompatActivity) : WebTool(act) {
    override val page = "bookmarks/index.html"
    override fun bridge(): Any = BookmarksBridge()

    override fun onAttached() {
        Bookmarks.init(this)
    }

    private fun openInBrowser(url: String, mode: String) {
        val m = MainActivity.instance
        if (m == null) {
            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url), this, MainActivity::class.java)); finish(); return
        }
        m.runOnUiThread {
            when (mode) {
                "new" -> m.newTab(url, newSession = false)
                "session" -> m.newTab(url, newSession = true)
                else -> m.tab()?.load(url) ?: m.newTab(url, newSession = false)
            }
        }
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        finish()
    }

    inner class BookmarksBridge : BaseBridge() {
        @JavascriptInterface fun list(folder: Long): String = JSONObject()
            .put("path", JSONArray(Bookmarks.path(folder).map { JSONObject().put("id", it.id).put("title", it.title) }))
            .put("items", JSONArray(Bookmarks.children(folder).map { Bookmarks.toJson(it) })).toString()
        @JavascriptInterface fun search(q: String): String = JSONArray(Bookmarks.search(q).map { n ->
            Bookmarks.toJson(n).put("where", Bookmarks.path(n.parent?.id ?: 0).drop(1).joinToString(" › ") { it.title })
        }).toString()
        @JavascriptInterface fun folders(): String = JSONArray(Bookmarks.folders().map { (n, d) -> JSONObject().put("id", n.id).put("title", n.title).put("depth", d) }).toString()
        @JavascriptInterface fun addFolder(parent: Long, title: String): Long = Bookmarks.folder(parent, title).id
        @JavascriptInterface fun addBookmark(parent: Long, title: String, url: String): Long =
            Bookmarks.add(parent, title, url.trim().let { if ("://" in it || it.startsWith("about:")) it else "https://$it" }).id
        @JavascriptInterface fun update(id: Long, title: String, url: String): Boolean = Bookmarks.update(id, title, url.ifBlank { null })
        @JavascriptInterface fun remove(id: Long) = Bookmarks.remove(id)
        @JavascriptInterface fun move(id: Long, parent: Long, index: Int): Boolean = Bookmarks.move(id, parent, index)
        @JavascriptInterface fun open(url: String, mode: String) = runOnUiThread { openInBrowser(url, mode) }
        @JavascriptInterface fun exportHtml() {
            val stamp = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
            saveFile("firmament-bookmarks-$stamp.html", Bookmarks.exportHtml())
        }
        /** After Fm.openFile(cb): import the picked bookmarks HTML. Returns "links folders". */
        @JavascriptInterface fun importPicked(name: String): String {
            val text = incoming()
            val (l, f) = Bookmarks.importHtml(text, "Imported " + java.text.SimpleDateFormat("MMM d", java.util.Locale.US).format(java.util.Date()))
            return "$l $f"
        }
        /** The page the browser is showing now, to bookmark from here. */
        @JavascriptInterface fun currentPage(): String = MainActivity.instance?.tab()?.let { JSONObject().put("title", it.title).put("url", it.url).toString() } ?: "{}"
    }
}

/** The old way in: opens the tab. */
class BookmarksActivity : ToolActivity("bookmarks")
