package com.firmament.browser

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Bookmarks: a tree of folders and links, saved as JSON in the app's files.
 * Import/export use the Netscape bookmarks HTML format that Chrome, Firefox, Edge,
 * Safari and Brave all read and write.
 */
object Bookmarks {
    class Node(var id: Long, var title: String, var url: String?, var icon: String? = null, var added: Long = System.currentTimeMillis()) {
        val children = mutableListOf<Node>()
        val isFolder get() = url == null
        var parent: Node? = null
        /** Id that is the same on every phone (sync). Local numeric ids differ per phone. */
        var uid: String = java.util.UUID.randomUUID().toString()
        /** When this was last changed on this phone (ms). 0 = never. */
        var changed = 0L
    }

    private var root: Node? = null
    private var file: File? = null
    private var nextId = 1L
    const val ROOT = 0L
    /** Removed items (uid, when), so other phones learn about the deletion. */
    private val tombs = mutableListOf<Pair<String, Long>>()
    /** Default bookmarks keep the same id on every phone, so two fresh phones do not add copies. */
    private val SEED_URLS = mapOf(
        "https://developer.mozilla.org/" to "seed-mdn",
        "https://www.php.net/manual/en/" to "seed-php",
        "https://dev.mysql.com/doc/refman/8.4/en/" to "seed-mysql",
        "https://caniuse.com/" to "seed-caniuse",
        "https://github.com/mikefougnie/FirmamentBrowser" to "seed-firmament",
        "https://www.codepen.io/" to "seed-codepen",
        "https://www.qeholia.org/" to "seed-qeholia",
    )
    private fun now() = System.currentTimeMillis()

    @Synchronized fun init(c: Context) {
        if (root != null) return
        file = File(c.filesDir, "bookmarks.json")
        root = Node(ROOT, "Bookmarks", null)
        runCatching { file!!.takeIf { it.exists() }?.readText()?.let { load(JSONObject(it)) } }
        if (root!!.children.isEmpty() && file?.exists() != true) seed()
        // The Qeholia site moved from godskingdomnow.com to qeholia.org: saved links follow it.
        var moved = false
        fun rehome(n: Node) { n.url?.let { if ("godskingdomnow.com" in it) { n.url = it.replace("godskingdomnow.com", "qeholia.org"); moved = true } }; n.children.forEach { rehome(it) } }
        rehome(root!!)
        if (moved) save()
        // Existing copies of the defaults take the shared ids, so sync does not duplicate them.
        all().forEach { n -> n.url?.let { u -> SEED_URLS[u]?.let { n.uid = it } } }
        // One-time additions for existing users (kept separate from the first-run set).
        val prefs = c.getSharedPreferences("prefs", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("bm_added_v2", false)) {
            listOf("Qeholia" to "https://www.qeholia.org/", "CodePen" to "https://www.codepen.io/").forEach { (t, u) ->
                if (findByUrl(u) == null) { val n = Node(nextId++, t, u); n.uid = SEED_URLS[u] ?: n.uid; n.changed = now(); n.parent = root; root!!.children += n }
            }
            save(); prefs.edit().putBoolean("bm_added_v2", true).apply()
        }
    }

    private fun seed() {
        val dev = folder(ROOT, "Developer").also { it.uid = "seed-developer" }
        add(dev.id, "MDN Web Docs", "https://developer.mozilla.org/")
        add(dev.id, "PHP manual", "https://www.php.net/manual/en/")
        add(dev.id, "MySQL reference", "https://dev.mysql.com/doc/refman/8.4/en/")
        add(dev.id, "Can I use", "https://caniuse.com/")
        add(dev.id, "Firmament on GitHub", "https://github.com/mikefougnie/FirmamentBrowser")
        add(dev.id, "CodePen", "https://www.codepen.io/")
        add(ROOT, "Qeholia", "https://www.qeholia.org/")
        all().forEach { n -> n.url?.let { u -> SEED_URLS[u]?.let { n.uid = it } } }
        save()
    }

    private fun load(j: JSONObject) {
        nextId = j.optLong("nextId", 1)
        j.optJSONArray("tombs")?.let { a -> for (i in 0 until a.length()) a.getJSONObject(i).let { tombs += (it.optString("uid") to it.optLong("at")) } }
        fun read(o: JSONObject, into: Node) {
            val a = o.optJSONArray("children") ?: return
            for (i in 0 until a.length()) {
                val c = a.getJSONObject(i)
                val n = Node(c.getLong("id"), c.optString("title"), if (c.has("url")) c.getString("url") else null,
                    c.optString("icon").ifEmpty { null }, c.optLong("added"))
                c.optString("uid").takeIf { it.isNotEmpty() }?.let { n.uid = it }
                n.changed = c.optLong("changed")
                n.parent = into; into.children += n
                if (n.isFolder) read(c, n)
                if (n.id >= nextId) nextId = n.id + 1
            }
        }
        read(j.getJSONObject("root"), root!!)
    }

    @Synchronized fun save() {
        fun w(n: Node): JSONObject = JSONObject().put("id", n.id).put("uid", n.uid).put("changed", n.changed).put("title", n.title).put("added", n.added).apply {
            if (n.url != null) put("url", n.url) else put("children", JSONArray(n.children.map { w(it) }))
            n.icon?.let { put("icon", it) }
        }
        val f = file ?: return
        val tmp = File(f.path + ".tmp")
        tmp.writeText(JSONObject().put("version", 1).put("nextId", nextId).put("root", w(root!!))
            .put("tombs", JSONArray(tombs.map { JSONObject().put("uid", it.first).put("at", it.second) })).toString())
        tmp.renameTo(f)
    }

    private fun find(id: Long, n: Node = root!!): Node? {
        if (n.id == id) return n
        for (c in n.children) find(id, c)?.let { return it }
        return null
    }
    private fun all(n: Node = root!!): Sequence<Node> = sequence { for (c in n.children) { yield(c); if (c.isFolder) yieldAll(all(c)) } }

    private fun norm(u: String) = u.trim().removeSuffix("/").substringBefore('#')

    @Synchronized fun findByUrl(url: String): Node? = if (url.isBlank()) null else all().firstOrNull { it.url != null && norm(it.url!!) == norm(url) }
    @Synchronized fun isBookmarked(url: String) = findByUrl(url) != null

    @Synchronized fun add(parent: Long, title: String, url: String, icon: Bitmap? = null): Node {
        val p = find(parent)?.takeIf { it.isFolder } ?: root!!
        val n = Node(nextId++, title.ifBlank { url }, url, icon?.let { encode(it) })
        n.changed = now(); n.parent = p; p.children += n; save(); return n
    }

    @Synchronized fun folder(parent: Long, title: String): Node {
        val p = find(parent)?.takeIf { it.isFolder } ?: root!!
        val n = Node(nextId++, title.ifBlank { "New folder" }, null)
        n.changed = now(); n.parent = p; p.children += n; save(); return n
    }

    @Synchronized fun update(id: Long, title: String?, url: String?): Boolean {
        val n = find(id) ?: return false
        title?.let { n.title = it.ifBlank { n.title } }
        if (!n.isFolder && !url.isNullOrBlank()) n.url = url.trim()
        n.changed = now(); save(); return true
    }

    @Synchronized fun setIcon(url: String, icon: Bitmap) {
        val n = findByUrl(url) ?: return
        if (n.icon == null) { n.icon = encode(icon); save() }
    }

    @Synchronized fun remove(id: Long) { val n = find(id) ?: return; if (n === root) return; tomb(n); n.parent?.children?.remove(n); save() }
    private fun tomb(n: Node) { tombs += (n.uid to now()); n.children.forEach { tomb(it) } }

    /** Move [id] into folder [parent] at [index] (-1 = end). Refuses to move a folder into itself. */
    @Synchronized fun move(id: Long, parent: Long, index: Int): Boolean {
        val n = find(id) ?: return false
        val p = find(parent)?.takeIf { it.isFolder } ?: return false
        var x: Node? = p; while (x != null) { if (x === n) return false; x = x.parent }
        val old = n.parent!!
        val oldIdx = old.children.indexOf(n)
        old.children.remove(n)
        var i = if (index < 0 || index > p.children.size) p.children.size else index
        if (old === p && oldIdx < i && index >= 0) i = (i - 1).coerceAtLeast(0)
        p.children.add(i.coerceIn(0, p.children.size), n); n.parent = p
        n.changed = now(); save(); return true
    }

    /** Items changed on this phone after [since] (local clock), and removals, for the server. */
    @Synchronized fun outgoing(since: Long): JSONArray {
        val out = JSONArray()
        fun walk(n: Node) {
            n.children.forEachIndexed { i, c ->
                if (c.changed > since) out.put(JSONObject().put("id", c.uid).put("parent", if (n === root) "" else n.uid)
                    .put("title", c.title).put("url", c.url ?: "").put("pos", i))
                if (c.isFolder) walk(c)
            }
        }
        walk(root!!)
        tombs.filter { it.second > since }.forEach { out.put(JSONObject().put("id", it.first).put("deleted", true)) }
        return out
    }

    /**
     * Apply the account's bookmarks to this phone. Remote items are authoritative: local changes were pushed
     * just before. Returns true when anything changed.
     */
    @Synchronized fun applyRemote(items: JSONArray): Boolean {
        var any = false
        fun index(n: Node, m: MutableMap<String, Node>) { m[n.uid] = n; n.children.forEach { index(it, m) } }
        val list = (0 until items.length()).map { items.getJSONObject(it) }
        // Removals first, so children of a removed folder are not placed again below.
        val map = HashMap<String, Node>(); index(root!!, map)
        for (o in list) {
            if (!o.optBoolean("deleted")) continue
            val n = map[o.optString("id")] ?: continue
            n.parent?.children?.remove(n); any = true
        }
        map.clear(); index(root!!, map)
        // Create or update every item, then place them in their folders in their saved order.
        val placed = mutableListOf<Pair<Node, JSONObject>>()
        for (o in list.filter { !it.optBoolean("deleted") }.sortedBy { it.optInt("pos") }) {
            val uid = o.optString("id")
            if (uid.isEmpty()) continue
            val url = o.optString("url")
            val folder = url.isEmpty()
            val n = map[uid] ?: Node(nextId++, "", null).also { it.uid = uid; it.parent = root; root!!.children += it; map[uid] = it }
            n.title = o.optString("title").ifBlank { if (folder) "New folder" else url }
            n.url = if (folder) null else url
            placed += (n to o); any = true
        }
        for ((n, o) in placed) {
            val pUid = o.optString("parent")
            val p = (if (pUid.isEmpty()) null else map[pUid])?.takeIf { it.isFolder } ?: root!!
            var x: Node? = p
            var cycle = false
            while (x != null) { if (x === n) { cycle = true; break }; x = x.parent }
            if (cycle) continue
            n.parent?.children?.remove(n)
            p.children.add(o.optInt("pos").coerceIn(0, p.children.size), n); n.parent = p
        }
        if (any) save()
        return any
    }

    /** Folder chain from the root to [id], for breadcrumbs. */
    @Synchronized fun path(id: Long): List<Node> { val out = mutableListOf<Node>(); var n = find(id); while (n != null) { out.add(0, n); n = n.parent }; return out }

    @Synchronized fun children(id: Long): List<Node> = find(id)?.children?.toList() ?: emptyList()

    /** Every folder, depth-first, with its depth (for "move to" pickers). */
    @Synchronized fun folders(): List<Pair<Node, Int>> {
        val out = mutableListOf(root!! to 0)
        fun walk(n: Node, d: Int) { n.children.filter { it.isFolder }.forEach { out += it to d; walk(it, d + 1) } }
        walk(root!!, 1); return out
    }

    @Synchronized fun search(q: String): List<Node> {
        val w = q.lowercase().split(' ').filter { it.isNotBlank() }
        return all().filter { n -> !n.isFolder && w.all { (n.title + " " + n.url).lowercase().contains(it) } }.take(300).toList()
    }

    var lastFolder = ROOT

    fun toJson(n: Node): JSONObject = JSONObject().put("id", n.id).put("title", n.title).put("folder", n.isFolder)
        .put("url", n.url ?: "").put("icon", n.icon ?: "").put("added", n.added)
        .apply { if (n.isFolder) put("count", n.children.size) }

    private fun encode(b: Bitmap): String {
        val s = Bitmap.createScaledBitmap(b, 32, 32, true)
        val o = java.io.ByteArrayOutputStream(); s.compress(Bitmap.CompressFormat.PNG, 100, o)
        return "data:image/png;base64," + Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP)
    }

    // ------------------------------------------------------------ import / export

    @Synchronized fun exportHtml(): String {
        fun e(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        val sb = StringBuilder("<!DOCTYPE NETSCAPE-Bookmark-file-1>\n<!-- This is an automatically generated file.\n     It will be read and overwritten.\n     DO NOT EDIT! -->\n" +
            "<META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">\n<TITLE>Bookmarks</TITLE>\n<H1>Bookmarks</H1>\n")
        fun w(n: Node, ind: String) {
            sb.append(ind).append("<DL><p>\n")
            for (c in n.children) {
                val t = c.added / 1000
                if (c.isFolder) { sb.append(ind).append("    <DT><H3 ADD_DATE=\"$t\">").append(e(c.title)).append("</H3>\n"); w(c, "$ind    ") }
                else sb.append(ind).append("    <DT><A HREF=\"").append(e(c.url!!)).append("\" ADD_DATE=\"$t\"")
                    .append(c.icon?.let { " ICON=\"$it\"" } ?: "").append(">").append(e(c.title)).append("</A>\n")
            }
            sb.append(ind).append("</DL><p>\n")
        }
        w(root!!, ""); return sb.toString()
    }

    /** Import a bookmarks HTML file into a new folder. Returns (links, folders) added. */
    @Synchronized fun importHtml(html: String, folderName: String): Pair<Int, Int> {
        fun un(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&").trim()
        fun attr(tag: String, name: String) = Regex("""\b$name\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE).find(tag)?.groupValues?.get(1)
        /** ADD_DATE is seconds (Chrome) or microseconds (Firefox); returns milliseconds. */
        fun date(tag: String): Long { var v = attr(tag, "ADD_DATE")?.toLongOrNull() ?: return System.currentTimeMillis(); while (v > 100_000_000_000L) v /= 1000; return v * 1000 }
        val top = Node(nextId++, folderName, null); top.parent = root
        val stack = ArrayDeque<Node>(); stack.addLast(top)
        var pending: Node? = null; var links = 0; var folders = 0
        val tok = Regex("""<DL\b[^>]*>|</DL\s*>|<H3\b([^>]*)>(.*?)</H3\s*>|<A\b([^>]*)>(.*?)</A\s*>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        var first = true
        for (m in tok.findAll(html)) {
            val t = m.value
            when {
                t.startsWith("<DL", true) -> { if (first) { first = false; pending = null; continue }; pending?.let { stack.addLast(it) }; pending = null }
                t.startsWith("</DL", true) -> { if (stack.size > 1) stack.removeLast() }
                t.startsWith("<H3", true) -> {
                    val f = Node(nextId++, un(m.groupValues[2].replace(Regex("<[^>]+>"), "")), null, null, date(t))
                    f.parent = stack.last(); stack.last().children += f; pending = f; folders++
                }
                else -> {
                    val href = attr(t, "HREF")?.let(::un) ?: continue
                    if (href.startsWith("javascript:", true) || href.startsWith("place:", true)) continue
                    val n = Node(nextId++, un(m.groupValues[4].replace(Regex("<[^>]+>"), "")).ifBlank { href }, href,
                        attr(t, "ICON")?.takeIf { it.startsWith("data:image") && it.length < 20_000 }, date(t))
                    n.parent = stack.last(); stack.last().children += n; links++
                }
            }
        }
        if (links + folders > 0) { root!!.children += top; save() }
        return links to folders
    }
}
