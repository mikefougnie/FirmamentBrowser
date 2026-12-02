package com.firmament.browser.net

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Firmament's own tab traffic, like a browser's Network panel. Filled from the DevTools
 * protocol (full detail, HTTPS decrypted because it's inside the browser), or, when that
 * isn't available, from WebView's request hook (address, method and headers only).
 */
object NetLog {
    class Entry(val id: String, val tabId: String, val method: String, val url: String, val start: Long, val detailed: Boolean) {
        var type = ""; var status = 0; var statusText = ""; var mime = ""; var protocol = ""; var remote = ""
        var reqHeaders = JSONObject(); var respHeaders = JSONObject(); var postData: String? = null
        var size = 0L; var end = 0L; var error: String? = null; var fromCache = false
        var timing: JSONObject? = null; var initiator = ""
    }

    /** true while a Network panel is open: Blink tabs then keep a DevTools connection. */
    @Volatile var observing = false
    private val entries = LinkedHashMap<String, Entry>()
    private var seq = 0L
    private val order = ConcurrentHashMap<String, Long>()
    /** tabId -> function that fetches a response body by requestId. */
    val bodyFetchers = ConcurrentHashMap<String, (String, (String?, Boolean) -> Unit) -> Unit>()

    @Synchronized fun clear() { entries.clear(); order.clear() }

    @Synchronized private fun put(e: Entry) {
        entries[e.id] = e; order[e.id] = ++seq
        while (entries.size > 3000) entries.remove(entries.keys.first())
    }

    /** From CDP events. */
    @Synchronized fun onCdp(tabId: String, method: String, p: JSONObject) {
        val rid = p.optString("requestId"); if (rid.isEmpty()) return
        val key = "$tabId:$rid"
        when (method) {
            "Network.requestWillBeSent" -> {
                val r = p.getJSONObject("request")
                // Redirect: keep the previous hop as its own row.
                entries[key]?.let { old -> p.optJSONObject("redirectResponse")?.let { rr -> fill(old, rr); old.end = now(); entries.remove(key); put(Entry("$key#${seq}", tabId, old.method, old.url, old.start, true).also { copy(old, it) }) } }
                val e = Entry(key, tabId, r.optString("method"), r.optString("url"), now(), true)
                e.reqHeaders = r.optJSONObject("headers") ?: JSONObject(); e.postData = r.optString("postData").ifEmpty { null }
                e.type = p.optString("type"); e.initiator = p.optJSONObject("initiator")?.optString("type") ?: ""
                put(e)
            }
            "Network.responseReceived" -> entries[key]?.let { e -> e.type = p.optString("type", e.type); fill(e, p.getJSONObject("response")) }
            "Network.dataReceived" -> entries[key]?.let { it.size += p.optLong("dataLength") }
            "Network.loadingFinished" -> entries[key]?.let { e -> e.end = now(); p.optLong("encodedDataLength").takeIf { it > 0 }?.let { e.size = it } }
            "Network.loadingFailed" -> entries[key]?.let { e -> e.end = now(); e.error = p.optString("errorText") + (if (p.optBoolean("canceled")) " (cancelled)" else "") }
            "Network.requestServedFromCache" -> entries[key]?.fromCache = true
        }
        order[key] = ++seq
    }

    private fun copy(a: Entry, b: Entry) {
        b.type = a.type; b.status = a.status; b.statusText = a.statusText; b.mime = a.mime; b.protocol = a.protocol; b.remote = a.remote
        b.reqHeaders = a.reqHeaders; b.respHeaders = a.respHeaders; b.size = a.size; b.end = a.end; b.timing = a.timing; b.initiator = a.initiator
    }

    private fun fill(e: Entry, r: JSONObject) {
        e.status = r.optInt("status"); e.statusText = r.optString("statusText"); e.mime = r.optString("mimeType")
        e.protocol = r.optString("protocol"); e.respHeaders = r.optJSONObject("headers") ?: JSONObject()
        e.remote = r.optString("remoteIPAddress").let { if (it.isEmpty()) "" else it + ":" + r.optInt("remotePort") }
        e.timing = r.optJSONObject("timing"); e.fromCache = e.fromCache || r.optBoolean("fromDiskCache")
        r.optJSONObject("securityDetails")?.let { s -> e.respHeaders = JSONObject(e.respHeaders.toString()).put(":tls", s.optString("protocol") + " " + s.optString("cipher") + " · " + s.optString("subjectName")) }
    }

    /** Fallback when DevTools isn't connected: what WebView's request hook can see. */
    fun onBasic(tabId: String, method: String, url: String, headers: Map<String, String>) {
        val e = Entry("$tabId:b${System.nanoTime()}", tabId, method, url, now(), false)
        e.reqHeaders = JSONObject(headers as Map<*, *>)
        synchronized(this) { put(e) }
    }

    @Synchronized fun json(after: Long): JSONObject {
        val a = JSONArray()
        var max = after
        for (e in entries.values) {
            val s = order[e.id] ?: continue
            if (s <= after) continue
            if (s > max) max = s
            a.put(JSONObject().put("id", e.id).put("tab", e.tabId).put("method", e.method).put("url", e.url).put("type", e.type)
                .put("status", e.status).put("statusText", e.statusText).put("mime", e.mime).put("protocol", e.protocol)
                .put("remote", e.remote).put("size", e.size).put("start", e.start).put("end", e.end).put("error", e.error ?: "")
                .put("cache", e.fromCache).put("detailed", e.detailed).put("initiator", e.initiator))
        }
        return JSONObject().put("rows", a).put("seq", max)
    }

    @Synchronized fun detail(id: String): String {
        val e = entries[id] ?: return "{}"
        return JSONObject().put("id", e.id).put("url", e.url).put("method", e.method).put("status", e.status).put("statusText", e.statusText)
            .put("req", e.reqHeaders).put("resp", e.respHeaders).put("post", e.postData ?: "").put("timing", e.timing ?: JSONObject())
            .put("protocol", e.protocol).put("remote", e.remote).put("detailed", e.detailed).toString()
    }

    fun body(id: String, cb: (String?, Boolean) -> Unit) {
        val tab = id.substringBefore(':'); val rid = id.substringAfter(':').substringBefore('#')
        val f = bodyFetchers[tab] ?: return cb(null, false)
        f(rid, cb)
    }

    /** HTTP Archive (HAR 1.2), opens in browser dev tools and HAR viewers. */
    @Synchronized fun har(): String {
        val iso = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", java.util.Locale.US)
        fun hdrs(o: JSONObject) = JSONArray().apply { o.keys().forEach { k -> if (!k.startsWith(":")) put(JSONObject().put("name", k).put("value", o.optString(k))) } }
        val list = JSONArray()
        for (e in entries.values) {
            val time = if (e.end > 0) (e.end - e.start).toDouble() else 0.0
            list.put(JSONObject().put("startedDateTime", iso.format(java.util.Date(e.start))).put("time", time)
                .put("request", JSONObject().put("method", e.method).put("url", e.url).put("httpVersion", e.protocol.ifEmpty { "HTTP/1.1" })
                    .put("headers", hdrs(e.reqHeaders)).put("queryString", JSONArray()).put("cookies", JSONArray()).put("headersSize", -1).put("bodySize", e.postData?.length ?: 0)
                    .apply { e.postData?.let { put("postData", JSONObject().put("mimeType", e.reqHeaders.optString("Content-Type")).put("text", it)) } })
                .put("response", JSONObject().put("status", e.status).put("statusText", e.statusText).put("httpVersion", e.protocol.ifEmpty { "HTTP/1.1" })
                    .put("headers", hdrs(e.respHeaders)).put("cookies", JSONArray()).put("content", JSONObject().put("size", e.size).put("mimeType", e.mime))
                    .put("redirectURL", e.respHeaders.optString("location", e.respHeaders.optString("Location"))).put("headersSize", -1).put("bodySize", e.size))
                .put("cache", JSONObject()).put("timings", JSONObject().put("send", 0).put("wait", time).put("receive", 0))
                .put("serverIPAddress", e.remote.substringBeforeLast(':')))
        }
        return JSONObject().put("log", JSONObject().put("version", "1.2").put("creator", JSONObject().put("name", "Firmament").put("version", "1"))
            .put("pages", JSONArray()).put("entries", list)).toString(1)
    }

    private fun now() = System.currentTimeMillis()
}
