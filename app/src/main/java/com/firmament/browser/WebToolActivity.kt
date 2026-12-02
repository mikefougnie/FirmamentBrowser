package com.firmament.browser

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.webkit.WebViewAssetLoader
import org.json.JSONObject
import java.io.File

/**
 * Base for the app's own HTML tools (code editor, playground). Pages load from
 * https://appassets.androidplatform.net/assets/… and talk to Kotlin through "Fm".
 * Big text never touches the clipboard: it moves through TextStore and files.
 */
@SuppressLint("SetJavaScriptEnabled")
abstract class WebToolActivity : AppCompatActivity() {
    protected lateinit var web: WebView
    protected val hasWeb get() = ::web.isInitialized
    protected abstract val page: String

    private var pendingSaveText: String? = null
    private var openCallback: String? = null

    private val createDoc = registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val t = pendingSaveText; pendingSaveText = null
        if (uri != null && t != null) {
            contentResolver.openOutputStream(uri, "wt")?.use { it.write(t.toByteArray()) }
            toast("Saved")
        }
    }
    private val openDoc = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val cb = openCallback; openCallback = null
        if (uri != null && cb != null) {
            val text = contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            val name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
            incoming = text
            web.evaluateJavascript("$cb(${JSONObject.quote(name)})", null)
        }
    }
    /** Text handed to JS by pull (Fm.incoming()) so it never goes through a JS string literal. */
    @Volatile private var incoming: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TextStore.init(this)
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this)).build()
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        // Tools are https://appassets…; let them frame http://127.0.0.1 (local server previews).
        web.settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(r.url)
        }
        web.webChromeClient = android.webkit.WebChromeClient() // enables prompt()/confirm() dialogs
        web.addJavascriptInterface(bridge(), "Fm")
        // A WebView ignores its own padding, so inset a container around it instead.
        val root = android.widget.FrameLayout(this).apply { setBackgroundColor(0xFF16171A.toInt()) }
        root.addView(web, android.widget.FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        applySystemInsets(root)
        web.loadUrl("https://appassets.androidplatform.net/assets/$page")
        onBackPressedDispatcher.addCallback(this) {
            web.evaluateJavascript("window.onAppBack ? onAppBack() : 'close'") { r -> if (r == "\"close\"") finish() }
        }
    }

    protected fun toast(s: String) = notice(s)

    /** Run [work] off the UI thread, then call window.fmDone(cbId, {ok, value|error}) in the page. */
    protected fun async(cb: String, work: () -> Any?) = kotlin.concurrent.thread {
        val res = try { JSONObject().put("ok", true).put("value", work() ?: JSONObject.NULL) }
                  catch (e: Throwable) { JSONObject().put("ok", false).put("error", e.message ?: e.toString()) }
        runOnUiThread { web.evaluateJavascript("fmDone(${JSONObject.quote(cb)}, $res)", null) }
    }
    protected fun cancelled(cb: String) = web.evaluateJavascript("fmDone(${JSONObject.quote(cb)}, {ok:false,error:'Cancelled'})", null)

    /** Shared bridge; subclasses add their own methods by overriding bridge(). */
    protected open fun bridge(): Any = BaseBridge()

    open inner class BaseBridge {
        @JavascriptInterface fun scratchGet(): String = TextStore.scratchpad
        @JavascriptInterface fun scratchSet(text: String) { TextStore.scratchpad = text; toast("Copied to scratchpad (${text.length / 1024} KB)") }
        @JavascriptInterface fun incoming(): String = incoming.also { incoming = "" }
        @JavascriptInterface fun toastMsg(s: String) = toast(s)
        @JavascriptInterface fun close() = runOnUiThread { finish() }

        /** Save text to a file the user picks (any size). */
        @JavascriptInterface fun saveFile(name: String, text: String) = runOnUiThread {
            pendingSaveText = text; createDoc.launch(name)
        }
        /** Pick a file; when loaded, calls window[callback](fileName) and the text is in Fm.incoming(). */
        @JavascriptInterface fun openFile(callback: String) = runOnUiThread {
            openCallback = callback; openDoc.launch(arrayOf("*/*"))
        }
        /** Share as a file attachment, which has no clipboard size limit. */
        @JavascriptInterface fun shareFile(name: String, text: String) = runOnUiThread {
            val dir = File(cacheDir, "share").apply { mkdirs() }
            val f = File(dir, name.ifBlank { "source.txt" }); f.writeText(text)
            val uri: Uri = FileProvider.getUriForFile(this@WebToolActivity, "$packageName.files", f)
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share $name"))
        }
    }
}

/** Full-screen CodeMirror editor for a page source, a blank page, or any file. */
class EditorActivity : WebToolActivity() {
    override val page = "editor/index.html"
    private val docId get() = intent.getStringExtra(EXTRA_DOC)
    private val doc get() = TextStore.get(docId)

    override fun bridge(): Any = EditorBridge()

    inner class EditorBridge : BaseBridge() {
        @JavascriptInterface fun meta(): String {
            val d = doc ?: return "{}"
            return JSONObject().put("title", d.title).put("url", d.url).put("mime", d.mime)
                .put("raw", d.raw).put("mode", d.mode.name).put("hasTab", d.tabId != null)
                .put("path", d.path ?: "").toString()
        }
        @JavascriptInterface fun text(): String = doc?.text ?: ""
        @JavascriptInterface fun update(text: String) { doc?.text = text }

        /** Project files: write back to disk. */
        @JavascriptInterface fun saveToDisk(text: String): Boolean {
            val p = doc?.path ?: return false
            return try { java.io.File(p).writeText(text); doc?.text = text; toast("Saved"); true }
                   catch (e: Exception) { toast("Save failed: ${e.message}"); false }
        }

        /** Act on the source tab. Editor stays open for live actions; closes for preview/newtab. */
        @JavascriptInterface fun action(name: String, text: String) {
            val id = docId ?: return
            doc?.text = text
            runOnUiThread {
                val h = EditorBus.handler ?: return@runOnUiThread toast("Browser not running")
                h(id, name, text) { msg -> toast(msg) }
                if (name == "preview" || name == "newtab") finish()
            }
        }
    }

    companion object { const val EXTRA_DOC = "doc" }
}

/** CodePen-style HTML/CSS/JS playground. */
class PlaygroundActivity : WebToolActivity() {
    override val page = "playground/index.html"
    private val pensDir by lazy { File(filesDir, "pens").apply { mkdirs() } }

    override fun bridge(): Any = PlaygroundBridge()

    inner class PlaygroundBridge : BaseBridge() {
        /** A picked element waiting to be loaded: {html, css, url} or "". */
        @JavascriptInterface fun takePicked(): String {
            val id = intent.getStringExtra(EditorActivity.EXTRA_DOC) ?: return ""
            val d = TextStore.get(id) ?: return ""
            TextStore.remove(id); intent.removeExtra(EditorActivity.EXTRA_DOC)
            return JSONObject().put("html", d.text).put("css", d.css).put("url", d.url).toString()
        }
        @JavascriptInterface fun listPens(): String {
            val arr = org.json.JSONArray()
            pensDir.listFiles { f -> f.name.endsWith(".json") }?.sortedByDescending { it.lastModified() }?.forEach {
                arr.put(JSONObject().put("name", it.nameWithoutExtension).put("modified", it.lastModified()))
            }
            return arr.toString()
        }
        @JavascriptInterface fun loadPen(name: String): String = File(pensDir, safeName(name) + ".json").takeIf { it.exists() }?.readText() ?: ""
        @JavascriptInterface fun savePen(name: String, json: String) { File(pensDir, safeName(name) + ".json").writeText(json); toast("Saved “$name”") }
        @JavascriptInterface fun deletePen(name: String) { File(pensDir, safeName(name) + ".json").delete() }
        /** Open the combined page in a real browser tab (fake screen, inspector, everything). */
        /** PHP mode: write the pen, start the server, return the URL to load in the preview. */
        @JavascriptInterface fun runPen(php: String, head: String, tail: String, cb: String) = async(cb) {
            DevServer.init(this@PlaygroundActivity)
            val url = DevServer.writePen(php, head, tail)
            runOnUiThread { DevServerService.ensure(this@PlaygroundActivity) }
            url
        }
        /** Run SQL against the "playground" database; MariaDB XML out. */
        @JavascriptInterface fun runSql(sql: String, cb: String) = async(cb) {
            DevServer.init(this@PlaygroundActivity)
            DevServer.query("CREATE DATABASE IF NOT EXISTS playground CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci")
            runOnUiThread { DevServerService.ensure(this@PlaygroundActivity) }
            DevServer.query(sql, "playground", 4_000_000, xml = true)
        }
        @JavascriptInterface fun phpAvailable(): Boolean { DevServer.init(this@PlaygroundActivity); return DevServer.available }
        @JavascriptInterface fun openUrlInTab(url: String) = runOnUiThread {
            val m = MainActivity.instance ?: return@runOnUiThread toast("Open the browser first")
            m.newTab(url, newSession = false, engine = Engine.BLINK); finish()
        }
        @JavascriptInterface fun openInTab(html: String) = runOnUiThread {
            val id = TextStore.put(TextStore.Doc("Playground", html, mode = TextStore.Mode.BLANK))
            EditorBus.handler?.invoke(id, "newtab", html) { toast(it) }
            finish()
        }
    }
}
