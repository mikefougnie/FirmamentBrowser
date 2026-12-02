package com.firmament.browser

import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Process
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * EXPERIMENTAL "precise mode" for the Blink engine.
 *
 * With WebView.setWebContentsDebuggingEnabled(true), Chromium listens on the abstract
 * socket "webview_devtools_remote_<pid>". Only our own app (same uid) and adb can connect.
 * We connect to ourselves and speak the Chrome DevTools Protocol (CDP), which gives:
 *   - Network.getResponseBody -> the exact source the server sent (logged for the session)
 *   - Emulation.setDeviceMetricsOverride -> real engine-level screen emulation
 *   - Page.reload(ignoreCache) / Network.setCacheDisabled
 *
 * Nothing here is an official Android API, so treat it as best effort.
 */
class CdpBridge(private val tabId: String) {
    private var ws: LocalWs? = null
    private val nextId = AtomicInteger(1)
    private val pending = ConcurrentHashMap<Int, (JSONObject) -> Unit>()
    private val responses = ConcurrentHashMap<String, JSONObject>()
    val captured: MutableList<SourceEntry> = java.util.Collections.synchronizedList(mutableListOf())
    @Volatile var connected = false; private set

    private val socketName get() = "webview_devtools_remote_${Process.myPid()}"

    /** Find the DevTools target whose page has window.__pdTab == tabId, then attach. */
    fun connect(onReady: (Boolean) -> Unit) = thread(name = "cdp-$tabId") {
        try {
            val targets = JSONArray(httpGet("/json/list"))
            for (i in 0 until targets.length()) {
                val t = targets.getJSONObject(i)
                if (t.optString("type") != "page") continue
                val path = t.optString("webSocketDebuggerUrl").substringAfter("ws://").substringAfter("/")
                val candidate = LocalWs(socketName, "/$path")
                val r = candidate.call(JSONObject().put("id", 0).put("method", "Runtime.evaluate")
                    .put("params", JSONObject().put("expression", "window.__pdTab").put("returnByValue", true)))
                val v = r?.optJSONObject("result")?.optJSONObject("result")?.optString("value")
                if (v == tabId) { ws = candidate; break } else candidate.close()
            }
            val sock = ws ?: run { onReady(false); return@thread }
            connected = true
            thread(name = "cdp-read-$tabId") { readLoop(sock) }
            send("Network.enable", JSONObject().put("maxTotalBufferSize", 50_000_000).put("maxResourceBufferSize", 10_000_000))
            send("Page.enable")
            send("DOM.enable")
            send("CSS.enable")          // lets us live-edit stylesheets
            if (overrides.isNotEmpty()) enableFetch()
            com.firmament.browser.net.NetLog.bodyFetchers[tabId] = { rid, cb ->
                send("Network.getResponseBody", JSONObject().put("requestId", rid)) { r ->
                    val res = r.optJSONObject("result")
                    if (res == null) cb(null, false) else cb(res.optString("body"), res.optBoolean("base64Encoded"))
                }
            }
            onReady(true)
        } catch (e: Exception) {
            Log.w("CdpBridge", "connect failed", e); onReady(false)
        }
    }

    fun send(method: String, params: JSONObject = JSONObject(), cb: ((JSONObject) -> Unit)? = null) {
        val id = nextId.incrementAndGet()
        if (cb != null) pending[id] = cb
        try { ws?.send(JSONObject().put("id", id).put("method", method).put("params", params).toString()) }
        catch (e: Exception) { connected = false }
    }

    /** Engine-level fake screen. fitScale = how much to shrink it to fit the phone frame. */
    fun applyScreen(s: FakeScreen, fitScale: Double) {
        if (s == FakeScreen.OFF) { send("Emulation.clearDeviceMetricsOverride"); return }
        send("Emulation.setDeviceMetricsOverride", JSONObject()
            .put("width", s.cssW).put("height", s.cssH)
            .put("deviceScaleFactor", 0)              // keep real pixel density for sharp text; JS layer reports osScale
            .put("mobile", false)
            .put("scale", fitScale)
            .put("screenWidth", s.cssW).put("screenHeight", s.cssH))
        send("Emulation.setTouchEmulationEnabled", JSONObject().put("enabled", false))
    }

    fun hardReload() {
        send("Network.setCacheDisabled", JSONObject().put("cacheDisabled", true))
        send("Page.reload", JSONObject().put("ignoreCache", true))
    }

    fun close() { connected = false; ws?.close(); ws = null; com.firmament.browser.net.NetLog.bodyFetchers.remove(tabId) }

    // ---------------- Live editing ----------------

    /** sourceURL -> styleSheetId, filled from CSS.styleSheetAdded events. */
    private val sheets = ConcurrentHashMap<String, String>()

    /** Replace a stylesheet's text in the running page. Returns false if we don't know that sheet. */
    fun setStylesheetText(url: String, text: String): Boolean {
        val sid = sheets[url] ?: return false
        send("CSS.setStyleSheetText", JSONObject().put("styleSheetId", sid).put("text", text))
        return true
    }

    /** Run JavaScript in the page's main world. */
    fun evaluate(js: String, cb: ((JSONObject) -> Unit)? = null) =
        send("Runtime.evaluate", JSONObject().put("expression", js).put("returnByValue", true).put("awaitPromise", true), cb)

    // ---------------- Response overrides ----------------

    /** url -> (mime, body). Every load of that URL is answered with the body instead of the network. */
    val overrides = ConcurrentHashMap<String, Pair<String, String>>()

    fun setOverride(url: String, mime: String, body: String?) {
        if (body == null) overrides.remove(url) else overrides[url] = mime to body
        enableFetch()
    }

    private fun enableFetch() {
        if (overrides.isEmpty()) { send("Fetch.disable"); return }
        val patterns = org.json.JSONArray()
        overrides.keys.forEach { patterns.put(JSONObject().put("urlPattern", it).put("requestStage", "Request")) }
        send("Fetch.enable", JSONObject().put("patterns", patterns))
    }

    private fun onRequestPaused(p: JSONObject) {
        val reqId = p.getString("requestId")
        val url = p.getJSONObject("request").optString("url")
        val o = overrides[url]
        if (o == null) { send("Fetch.continueRequest", JSONObject().put("requestId", reqId)); return }
        val headers = org.json.JSONArray()
            .put(JSONObject().put("name", "Content-Type").put("value", o.first.ifBlank { "text/plain" }))
            .put(JSONObject().put("name", "Cache-Control").put("value", "no-store"))
            .put(JSONObject().put("name", "X-Firmament-Override").put("value", "1"))
        send("Fetch.fulfillRequest", JSONObject().put("requestId", reqId).put("responseCode", 200)
            .put("responseHeaders", headers)
            .put("body", Base64.encodeToString(o.second.toByteArray(), Base64.NO_WRAP)))
    }

    private fun readLoop(sock: LocalWs) {
        while (connected) {
            val msg = try { sock.read() } catch (e: Exception) { null } ?: break
            val j = JSONObject(msg)
            if (j.has("id")) { pending.remove(j.getInt("id"))?.invoke(j); continue }
            val p = j.optJSONObject("params") ?: continue
            val m = j.optString("method")
            if (m.startsWith("Network.") && com.firmament.browser.net.NetLog.observing) com.firmament.browser.net.NetLog.onCdp(tabId, m, p)
            when (m) {
                "CSS.styleSheetAdded" -> {
                    val h = p.getJSONObject("header")
                    val src = h.optString("sourceURL")
                    if (src.isNotEmpty()) sheets[src] = h.getString("styleSheetId")
                }
                "Fetch.requestPaused" -> onRequestPaused(p)
                "Network.responseReceived" -> {
                    val type = p.optString("type")
                    if (type in KEEP_TYPES) responses[p.getString("requestId")] = p
                }
                "Network.loadingFinished" -> {
                    val meta = responses.remove(p.getString("requestId")) ?: continue
                    val resp = meta.getJSONObject("response")
                    send("Network.getResponseBody", JSONObject().put("requestId", p.getString("requestId"))) { r ->
                        val res = r.optJSONObject("result") ?: return@send
                        var body = res.optString("body")
                        if (res.optBoolean("base64Encoded")) {
                            body = try { String(Base64.decode(body, Base64.DEFAULT)) } catch (e: Exception) { "[binary]" }
                        }
                        captured.add(SourceEntry(resp.optString("url"), resp.optString("mimeType"),
                            resp.optInt("status"), body, raw = true))
                        while (captured.size > 400) captured.removeAt(0)
                    }
                }
            }
        }
        connected = false
    }

    private fun httpGet(path: String): String {
        val s = LocalSocket().apply { connect(LocalSocketAddress(socketName, LocalSocketAddress.Namespace.ABSTRACT)) }
        s.use {
            s.outputStream.write("GET $path HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray())
            val ins = BufferedInputStream(s.inputStream)
            val headers = readHeaders(ins)
            val len = Regex("(?i)content-length:\\s*(\\d+)").find(headers)?.groupValues?.get(1)?.toInt() ?: 0
            return String(readExactly(ins, len))
        }
    }

    companion object {
        val KEEP_TYPES = setOf("Document", "Script", "Stylesheet", "XHR", "Fetch", "Other")
    }
}

/** Minimal WebSocket client over an Android abstract LocalSocket. */
private class LocalWs(name: String, path: String) {
    private val sock = LocalSocket().apply { connect(LocalSocketAddress(name, LocalSocketAddress.Namespace.ABSTRACT)) }
    private val ins: InputStream = BufferedInputStream(sock.inputStream)
    private val out: OutputStream = sock.outputStream
    private val rnd = SecureRandom()

    init {
        val key = Base64.encodeToString(ByteArray(16).also { rnd.nextBytes(it) }, Base64.NO_WRAP)
        out.write(("GET $path HTTP/1.1\r\nHost: localhost\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
            "Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n\r\n").toByteArray())
        val h = readHeaders(ins)
        require(h.startsWith("HTTP/1.1 101")) { "WebSocket upgrade failed: ${h.lineSequence().first()}" }
    }

    /** Synchronous request/response, only used before the read loop starts. */
    fun call(msg: JSONObject): JSONObject? {
        send(msg.toString())
        repeat(50) { val r = read() ?: return null; val j = JSONObject(r); if (j.optInt("id", -1) == msg.getInt("id")) return j }
        return null
    }

    @Synchronized fun send(text: String) = sendFrame(0x1, text.toByteArray())

    @Synchronized private fun sendFrame(opcode: Int, data: ByteArray) {
        val f = ByteArrayOutputStream()
        f.write(0x80 or opcode)
        when {
            data.size < 126 -> f.write(0x80 or data.size)
            data.size < 65536 -> { f.write(0x80 or 126); f.write(data.size shr 8); f.write(data.size and 0xFF) }
            else -> { f.write(0x80 or 127); for (i in 7 downTo 0) f.write(((data.size.toLong() shr (8 * i)) and 0xFF).toInt()) }
        }
        val mask = ByteArray(4).also { rnd.nextBytes(it) }
        f.write(mask)
        for (i in data.indices) f.write(data[i].toInt() xor mask[i % 4].toInt())
        out.write(f.toByteArray()); out.flush()
    }

    /** Returns the next text message, or null when closed. */
    fun read(): String? {
        val msg = ByteArrayOutputStream()
        while (true) {
            val b0 = ins.read(); if (b0 < 0) return null
            val b1 = ins.read(); if (b1 < 0) return null
            val fin = b0 and 0x80 != 0
            val opcode = b0 and 0x0F
            var len = (b1 and 0x7F).toLong()
            if (len == 126L) len = ((ins.read() shl 8) or ins.read()).toLong()
            else if (len == 127L) { len = 0; repeat(8) { len = (len shl 8) or ins.read().toLong() } }
            val mask = if (b1 and 0x80 != 0) readExactly(ins, 4) else null
            val data = readExactly(ins, len.toInt())
            if (mask != null) for (i in data.indices) data[i] = (data[i].toInt() xor mask[i % 4].toInt()).toByte()
            when (opcode) {
                0x8 -> return null
                0x9 -> { sendFrame(0xA, data); continue }
                0xA -> continue
                else -> { msg.write(data); if (fin) return msg.toString(Charsets.UTF_8.name()) }
            }
        }
    }

    fun close() = try { sock.close() } catch (_: Exception) {}
}

private fun readHeaders(ins: InputStream): String {
    val sb = StringBuilder()
    while (!sb.endsWith("\r\n\r\n")) { val c = ins.read(); if (c < 0) break; sb.append(c.toChar()) }
    return sb.toString()
}

private fun readExactly(ins: InputStream, n: Int): ByteArray {
    val buf = ByteArray(n); var off = 0
    while (off < n) { val r = ins.read(buf, off, n - off); if (r < 0) break; off += r }
    return buf
}
