package com.firmament.browser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Browsing history (pages you visited) and recently closed tabs, kept on the phone in a
 * small JSON file. Visits to the same address within 30 minutes count once.
 */
object History {
    class Visit(val id: Long, val url: String, var title: String, var time: Long)
    class Closed(val url: String, val title: String, val session: String, val engine: Engine, val time: Long)

    private var file: File? = null
    private val visits = ArrayList<Visit>()          // oldest first
    val closed = ArrayDeque<Closed>()                // newest first
    private var nextId = 1L
    private var dirty = false
    var enabled = true

    @Synchronized fun init(c: Context) {
        if (file != null) return
        file = File(c.filesDir, "history.json")
        runCatching {
            val j = JSONObject(file!!.readText())
            val a = j.getJSONArray("visits")
            for (i in 0 until a.length()) a.getJSONObject(i).let { visits += Visit(it.getLong("id"), it.getString("u"), it.optString("t"), it.getLong("at")) }
            val c2 = j.optJSONArray("closed") ?: JSONArray()
            for (i in 0 until c2.length()) c2.getJSONObject(i).let { o ->
                closed.addLast(Closed(o.getString("u"), o.optString("t"), o.optString("s", "1"), runCatching { Engine.valueOf(o.optString("e")) }.getOrDefault(Engine.BLINK), o.optLong("at")))
            }
            nextId = (visits.maxOfOrNull { it.id } ?: 0) + 1
        }
    }

    private fun recordable(url: String) = url.startsWith("http://") || url.startsWith("https://")

    @Synchronized fun visit(url: String, title: String) {
        if (!enabled || !recordable(url)) return
        val now = System.currentTimeMillis()
        val last = visits.lastOrNull { it.url == url }
        if (last != null && now - last.time < 30 * 60_000) {
            if (title.isNotBlank() && title != url) last.title = title
            last.time = now; visits.remove(last); visits += last
        } else visits += Visit(nextId++, url, title.ifBlank { url }, now)
        while (visits.size > 5000) visits.removeAt(0)
        dirty = true
    }

    /** Update the title once the page reports it. */
    @Synchronized fun title(url: String, title: String) {
        if (title.isBlank() || title == url) return
        visits.lastOrNull()?.takeIf { it.url == url && it.title != title }?.let { it.title = title; dirty = true }
    }

    @Synchronized fun closedTab(url: String, title: String, session: String, engine: Engine) {
        if (!recordable(url)) return
        closed.removeAll { it.url == url }
        closed.addFirst(Closed(url, title.ifBlank { url }, session, engine, System.currentTimeMillis()))
        while (closed.size > 25) closed.removeLast()
        dirty = true; save()
    }
    @Synchronized fun takeClosed(): Closed? = closed.removeFirstOrNull()?.also { dirty = true; save() }

    @Synchronized fun recent(n: Int): List<Visit> = visits.asReversed().distinctBy { it.url }.take(n)

    @Synchronized fun search(q: String, limit: Int = 500): List<Visit> {
        val w = q.lowercase().split(' ').filter { it.isNotBlank() }
        return visits.asReversed().asSequence().filter { v -> w.all { (v.title + " " + v.url).lowercase().contains(it) } }.take(limit).toList()
    }

    @Synchronized fun remove(id: Long) { visits.removeAll { it.id == id }; dirty = true; save() }
    /** Forgets every visit to these sites (by host name). */
    @Synchronized fun forgetHosts(hosts: Set<String>) { visits.removeAll { android.net.Uri.parse(it.url).host in hosts }; dirty = true; save() }
    @Synchronized fun clear(since: Long) { visits.removeAll { it.time >= since }; if (since <= 0) closed.clear(); dirty = true; save() }

    @Synchronized fun save() {
        if (!dirty) return
        val f = file ?: return
        val j = JSONObject()
            .put("visits", JSONArray(visits.map { JSONObject().put("id", it.id).put("u", it.url).put("t", it.title).put("at", it.time) }))
            .put("closed", JSONArray(closed.map { JSONObject().put("u", it.url).put("t", it.title).put("s", it.session).put("e", it.engine.name).put("at", it.time) }))
        val tmp = File(f.path + ".tmp"); tmp.writeText(j.toString()); tmp.renameTo(f); dirty = false
    }
}
