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
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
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
    private var pendingCam: android.webkit.PermissionRequest? = null
    private val camPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        val r = pendingCam; pendingCam = null
        if (r != null) { if (ok) r.grant(arrayOf(android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE)) else r.deny() }
        if (!ok) toast("Camera permission is needed for this")
    }
    // Generic pickers for subclasses (results come back on the UI thread).
    private var manyCb: ((List<Uri>) -> Unit)? = null
    private var treeCb: ((Uri?) -> Unit)? = null
    private val manyLauncher = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { manyCb?.invoke(it); manyCb = null }
    private var saveCb: ((Uri?) -> Unit)? = null
    private val saveLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { val f = saveCb; saveCb = null; f?.invoke(it) }
    /** Ask where to save [name]; [cb] gets the chosen file (null = cancelled). */
    protected fun saveAs(name: String, cb: (Uri?) -> Unit) { saveCb = cb; saveLauncher.launch(name) }
    private val treeLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeCb?.invoke(it); treeCb = null }
    protected fun pickMany(mimes: Array<String> = arrayOf("*/*"), cb: (List<Uri>) -> Unit) { manyCb = cb; manyLauncher.launch(mimes) }
    protected fun pickTree(cb: (Uri?) -> Unit) { treeCb = cb; treeLauncher.launch(null) }
    protected fun nameOf(u: Uri): String =
        contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null } ?: (u.lastPathSegment?.substringAfterLast('/') ?: "file")

    /** Copy a picked folder (Storage Access Framework tree) into [dest], recursively. Returns files copied. */
    protected fun copyTree(tree: Uri, dest: File): Int {
        var n = 0
        fun walk(d: androidx.documentfile.provider.DocumentFile, to: File) {
            to.mkdirs()
            for (c in d.listFiles()) {
                val name = c.name ?: continue
                if (c.isDirectory) walk(c, File(to, name))
                else { contentResolver.openInputStream(c.uri)?.use { i -> File(to, name).outputStream().use { i.copyTo(it) } }; n++ }
            }
        }
        walk(androidx.documentfile.provider.DocumentFile.fromTreeUri(this, tree) ?: return 0, dest)
        return n
    }

    /** Text handed to JS by pull (Fm.incoming()) so it never goes through a JS string literal. */
    @Volatile private var incoming: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        Breeze.applyNightMode(this)
        super.onCreate(savedInstanceState)
        TextStore.init(this)
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this)).build()
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        // Previews (the Sandbox's frame of http://127.0.0.1) are third-party to these https pages. WebView
        // blocks third-party cookies *and storage* by default, so a site reading localStorage at load would
        // throw and stop its scripts. Allow them, as Chrome does, so local sites behave as they do online.
        android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        // Tools are https://appassets…; let them frame http://127.0.0.1 (local server previews).
        web.settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(r.url)
            // A tool never turns into another site: links that would leave Firmament's own pages
            // open in a browser tab instead (the tool's bridge stays with the tool).
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                if (!r.isForMainFrame || r.url.host == "appassets.androidplatform.net") return false
                val u = r.url.toString()
                if (u.startsWith("http://") || u.startsWith("https://"))
                    MainActivity.instance?.let { m -> m.runOnUiThread { m.newTab(u, false) } }
                return true
            }
        }
        web.settings.mediaPlaybackRequiresUserGesture = false
        // prompt()/confirm() dialogs, and the camera for our own pages only (Color Studio, scanner)
        web.webChromeClient = object : android.webkit.WebChromeClient() {
            override fun onPermissionRequest(request: android.webkit.PermissionRequest) = runOnUiThread {
                val video = android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE
                if (request.origin.host != "appassets.androidplatform.net" || video !in request.resources) { request.deny(); return@runOnUiThread }
                if (checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) request.grant(arrayOf(video))
                else { pendingCam = request; camPerm.launch(android.Manifest.permission.CAMERA) }
            }
        }
        // The bridge is for Firmament's own pages only. A Java bridge is visible to every frame,
        // so under a random name a script hands it to our pages as "Fm" and removes it from any
        // other frame (a local site in the Sandbox's preview, a page in a device preview, ads…).
        if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
            val name = "Fm_" + java.util.UUID.randomUUID().toString().replace("-", "")
            web.addJavascriptInterface(bridge(), name)
            androidx.webkit.WebViewCompat.addDocumentStartJavaScript(web,
                "(function(){var n='$name',o=window[n];try{delete window[n]}catch(e){}" +
                "if(window[n])try{Object.defineProperty(window,n,{value:undefined})}catch(e){}" +
                "if(o&&location.origin==='https://appassets.androidplatform.net')window.Fm=o;})();", setOf("*"))
        } else web.addJavascriptInterface(bridge(), "Fm")
        // Firmament's own text boxes get spell check too (code editors are left alone).
        if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT))
            runCatching { androidx.webkit.WebViewCompat.addDocumentStartJavaScript(web, assets.open("shared/spellcheck.js").bufferedReader().readText(), setOf("*")) }
        // A WebView ignores its own padding, so inset a container around it instead.
        val root = android.widget.FrameLayout(this).apply { setBackgroundColor(Breeze.pal(this@WebToolActivity).window) }
        web.setBackgroundColor(Breeze.pal(this).window)
        Breeze.systemBars(this)
        root.addView(web, android.widget.FrameLayout.LayoutParams(-1, -1))
        // Developer keyboard (Toolbox): Esc, Tab, Ctrl, Alt, F-keys… along the bottom.
        devKeys = DevKeys(this) { currentFocus ?: web }
        root.addView(devKeys.view, android.widget.FrameLayout.LayoutParams(-1, -2, android.view.Gravity.BOTTOM))
        applyDevKeys()
        setContentView(root)
        applySystemInsets(root)
        web.loadUrl("https://appassets.androidplatform.net/assets/$page" + (intent.getStringExtra("topic")?.let { "#$it" } ?: ""))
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
    override fun onResume() { super.onResume(); Extensions.top = this; if (::devKeys.isInitialized) applyDevKeys() }
    private lateinit var devKeys: DevKeys
    private fun applyDevKeys() {
        val on = DevKeys.enabled(this)
        devKeys.view.visibility = if (on) android.view.View.VISIBLE else android.view.View.GONE
        devKeys.view.post {
            (web.layoutParams as android.view.ViewGroup.MarginLayoutParams).bottomMargin = if (on) devKeys.view.height else 0
            web.requestLayout()
        }
    }

    open inner class BaseBridge {
        @JavascriptInterface fun scratchGet(): String = TextStore.scratchpad
        @JavascriptInterface fun scratchSet(text: String) { TextStore.scratchpad = text; toast("Copied to scratchpad (${text.length / 1024} KB)") }
        @JavascriptInterface fun incoming(): String = incoming.also { incoming = "" }
        @JavascriptInterface fun toastMsg(s: String) = toast(s)
        /** Pages call toastMsg(text, true) for a longer message; Android's JS bridge needs this overload. */
        @JavascriptInterface fun toastMsg(s: String, long: Boolean) = runOnUiThread { notice(s, long) }
        @JavascriptInterface fun close() = runOnUiThread { finish() }
        /** "dark" or "light", for the page's Breeze colours. */
        @JavascriptInterface fun theme(): String = if (Breeze.isDark(this@WebToolActivity)) "dark" else "light"
        /** Open the Help guide at a topic (an anchor id in help/index.html). */
        @JavascriptInterface fun help(topic: String) = runOnUiThread {
            startActivity(Intent(this@WebToolActivity, HelpActivity::class.java).putExtra("topic", topic))
        }

        /** Copy to the system clipboard; [sensitive] hides the preview (Android 13+) for passwords. */
        @JavascriptInterface fun copyText(text: String, sensitive: Boolean) = runOnUiThread {
            val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val clip = android.content.ClipData.newPlainText(if (sensitive) "password" else "text", text)
            if (sensitive) clip.description.extras = android.os.PersistableBundle().apply {
                putBoolean(if (android.os.Build.VERSION.SDK_INT >= 33) android.content.ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE", true) }
            cm.setPrimaryClip(clip)
            if (android.os.Build.VERSION.SDK_INT < 33) toast("Copied")
        }
        /** Save a login (site address, user, password) to Firmament's password store. */
        @JavascriptInterface fun savePassword(site: String, user: String, pass: String): String = runCatching {
            Passwords.init(this@WebToolActivity)
            val origin = Passwords.originOf(if ("://" in site) site else "https://${site.trim()}")
            require(origin.isNotEmpty()) { "Enter the site's address" }
            Passwords.save(origin, user, pass)
        }.getOrElse { "error: " + it.message }
        /** Encrypted storage for small secrets (password maker presets). */
        @JavascriptInterface fun secureGet(name: String): String = runCatching { Passwords.getBlob(this@WebToolActivity, name) }.getOrDefault("")
        @JavascriptInterface fun securePut(name: String, text: String): Boolean = runCatching { Passwords.putBlob(this@WebToolActivity, name, text) }.isSuccess
        @JavascriptInterface fun openColors() = runOnUiThread { startActivity(Intent(this@WebToolActivity, ColorStudioActivity::class.java)) }
        /** The page open in the browser (to suggest a site for saving). */
        @JavascriptInterface fun browserUrl(): String = MainActivity.instance?.tab()?.url ?: ""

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
    /** Sites' file browser in "pick" mode: the file tapped there comes back here to edit. */
    private val browseSite = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { r ->
        val site = r.data?.getStringExtra("site") ?: ""; val rel = r.data?.getStringExtra("rel") ?: ""
        web.evaluateJavascript("window.onSitePick && onSitePick(${JSONObject.quote(site)}, ${JSONObject.quote(rel)})", null)
    }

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
        /**
         * Pick files (html/php/css/js/sql, or a .zip of them) for the playground.
         * Value: [{name, text}]; zips are expanded.
         */
        @JavascriptInterface fun importFiles(cb: String) = runOnUiThread {
            pickMany { uris ->
                if (uris.isEmpty()) cancelled(cb) else async(cb) {
                    val out = org.json.JSONArray()
                    val textExt = Regex("(?i)\\.(html?|php|phtml|css|js|mjs|sql|txt|json|svg|xml)$")
                    for (u in uris) {
                        val name = nameOf(u)
                        contentResolver.openInputStream(u)?.use { input ->
                            if (name.endsWith(".zip", true)) {
                                // Via the central directory: the streaming reader rejects many real-world zips.
                                val tmp = java.io.File.createTempFile("pick", ".zip", cacheDir)
                                try {
                                    tmp.outputStream().use { input.copyTo(it) }
                                    java.util.zip.ZipFile(tmp).use { zf ->
                                        for (e in zf.entries())
                                            if (!e.isDirectory && textExt.containsMatchIn(e.name) && !e.name.startsWith("__MACOSX"))
                                                out.put(JSONObject().put("name", e.name).put("text", zf.getInputStream(e).use { it.readBytes() }.toString(Charsets.UTF_8)))
                                    }
                                } finally { tmp.delete() }
                            } else out.put(JSONObject().put("name", name).put("text", input.readBytes().toString(Charsets.UTF_8)))
                        }
                    }
                    out
                }
            }
        }
        // ---- Projects mode: run a real multi-file project inside the playground ----
        @JavascriptInterface fun projects(): String {
            DevServer.init(this@PlaygroundActivity)
            val a = org.json.JSONArray()
            DevServer.projects().forEach { n -> a.put(JSONObject().put("name", n).put("template", DevServer.settings(n).optString("template"))) }
            return JSONObject().put("projects", a).put("templates", JSONObject(DevServer.TEMPLATES as Map<*, *>)).toString()
        }
        @JavascriptInterface fun createProject(template: String, cb: String) = async(cb) {
            DevServer.init(this@PlaygroundActivity)
            val n = DevServer.freeName(DevServer.defaultSiteName(template))
            DevServer.createFromTemplate(n, template); n
        }
        /** Serve [name] on the local server; value = its URL. */
        @JavascriptInterface fun serveProject(name: String, cb: String) = async(cb) {
            DevServer.init(this@PlaygroundActivity)
            DevServer.start(name)
            runOnUiThread { DevServerService.ensure(this@PlaygroundActivity) }
            val db = runCatching { DevServer.checkSiteDb(name) }.getOrElse { false to "Database check failed: ${it.message}" }
            JSONObject().put("url", "http://127.0.0.1:${DevServer.WEB_PORT}/").put("dbOk", db.first).put("db", db.second)
                .put("docroot", DevServer.docRoot(name).relativeTo(DevServer.projectDir(name)).invariantSeparatorsPath.let { if (it == ".") "" else it })
        }
        /** Editable files in a project (relative paths), skipping big and binary ones. */
        @JavascriptInterface fun projectFiles(name: String): String {
            val root = DevServer.projectDir(name)
            val ok = Regex("(?i)\\.(php|phtml|html?|css|js|mjs|json|sql|md|txt|xml|svg|htaccess|ini|env)$")
            val a = org.json.JSONArray()
            root.walkTopDown().onEnter { it.name != ".git" && it.name != "node_modules" && it.name != "vendor" }
                .filter { it.isFile && it.length() < 2_000_000 && (ok.containsMatchIn(it.name) || it.name == ".htaccess") && it.name != ".firmament.json" }
                .map { it.relativeTo(root).invariantSeparatorsPath }.sorted().take(800).forEach { a.put(it) }
            return a.toString()
        }
        @JavascriptInterface fun readProjectFile(name: String, rel: String): String = DevServer.projectFile(name, rel).readText()
        @JavascriptInterface fun writeProjectFile(name: String, rel: String, text: String): Boolean =
            try { DevServer.projectFile(name, rel).apply { parentFile?.mkdirs() }.writeText(text); true } catch (e: Exception) { toast("Save failed: ${e.message}"); false }
        // ---- /www file manager: every folder in /www is a site ----
        /** Folders and files in /www/<site>/<rel> (site "" = the /www folder itself, listing sites). */
        @JavascriptInterface fun wwwList(site: String, rel: String): String {
            DevServer.init(this@PlaygroundActivity)
            val dir = if (site.isEmpty()) DevServer.projectsDir else DevServer.projectFile(site, rel)
            val a = org.json.JSONArray()
            dir.listFiles()?.filter { it.name != ".firmament.json" }
                ?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))?.forEach {
                    a.put(JSONObject().put("name", it.name).put("dir", it.isDirectory).put("size", it.length()).put("time", it.lastModified()))
                }
            return a.toString()
        }
        /** New empty site folder /www/<name>/ with a starter index.php. Value = the folder name. */
        @JavascriptInterface fun newSite(name: String, cb: String) = async(cb) {
            DevServer.init(this@PlaygroundActivity)
            val n = safeName(name.trim()).trim('.', ' ')
            require(n.isNotBlank()) { "Enter a name, e.g. example.com" }
            require(!DevServer.projectDir(n).exists()) { "/www/$n already exists" }
            DevServer.createProject(n).name
        }
        @JavascriptInterface fun newSample(template: String, cb: String) = async(cb) {
            DevServer.init(this@PlaygroundActivity)
            val n = DevServer.freeName(DevServer.defaultSiteName(template))
            DevServer.createFromTemplate(n, template); n
        }
        @JavascriptInterface fun newPath(site: String, rel: String, dir: Boolean): Boolean = try {
            val f = DevServer.projectFile(site, rel)
            require(!f.exists()) { "${f.name} already exists" }
            if (dir) f.mkdirs() else { f.parentFile?.mkdirs(); f.writeText("") }
            true
        } catch (e: Exception) { toast(e.message ?: "Couldn't create it"); false }
        /** Rename/move inside a site; rel "" renames the site folder itself. */
        @JavascriptInterface fun renamePath(site: String, rel: String, newName: String): String = try {
            if (rel.isEmpty()) DevServer.renameProject(site, newName)
            else {
                val f = DevServer.projectFile(site, rel)
                val to = DevServer.projectFile(site, (rel.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }) + newName.trim())
                require(!to.exists()) { "${to.name} already exists" }
                check(f.renameTo(to)) { "Couldn't rename" }
                to.name
            }
        } catch (e: Exception) { toast(e.message ?: "Couldn't rename"); "" }
        @JavascriptInterface fun deletePath(site: String, rel: String): Boolean {
            val f = if (rel.isEmpty()) DevServer.projectDir(site) else DevServer.projectFile(site, rel)
            return f.deleteRecursively()
        }
        /** Pick files on the phone (any type) and copy them into /www/<site>/<rel>. */
        @JavascriptInterface fun uploadHere(site: String, rel: String, cb: String) = runOnUiThread {
            pickMany { uris -> if (uris.isEmpty()) cancelled(cb) else async(cb) {
                val dir = DevServer.projectFile(site, rel).apply { mkdirs() }
                uris.forEach { u -> contentResolver.openInputStream(u)!!.use { i ->
                    java.io.File(dir, nameOf(u).replace(Regex("[/\\\\:*?\"<>|]"), "_")).outputStream().use { i.copyTo(it) } } }
                "Added ${uris.size} file(s)"
            } }
        }
        /** Pick a folder on the phone and copy it into /www/<site>/<rel> (site "" = a new site). */
        @JavascriptInterface fun uploadFolderHere(site: String, rel: String, cb: String) = runOnUiThread {
            pickTree { t -> if (t == null) cancelled(cb) else async(cb) {
                val label = androidx.documentfile.provider.DocumentFile.fromTreeUri(this@PlaygroundActivity, t)?.name ?: "folder"
                val dest = if (site.isEmpty()) DevServer.projectDir(DevServer.freeName(label))
                    else java.io.File(DevServer.projectFile(site, rel), safeName(label))
                "Added ${copyTree(t, dest)} file(s) in ${dest.name}/"
            } }
        }
        /** The site's own address, if its folder name works as a host name. */
        @JavascriptInterface fun siteHostUrl(site: String): String = DevServer.siteHostUrl(site) ?: ""

        @JavascriptInterface fun openProjects() = runOnUiThread { startActivity(Intent(this@PlaygroundActivity, ProjectsActivity::class.java)) }
        /** The Sandbox's Tools menu: open one of the app's tools over it. */
        @JavascriptInterface fun openTool(name: String) = runOnUiThread {
            val c: Class<*> = when (name) {
                "colors" -> ColorStudioActivity::class.java; "scanner" -> ScannerActivity::class.java
                "builder" -> BuilderActivity::class.java; "toolbox" -> ToolboxActivity::class.java
                "nettools" -> NetToolsActivity::class.java; "sites" -> ProjectsActivity::class.java
                "sql" -> SqlEditorActivity::class.java; "passwords" -> PasswordsActivity::class.java; "design" -> DesignActivity::class.java; "apps" -> AppsActivity::class.java
                else -> return@runOnUiThread
            }
            startActivity(Intent(this@PlaygroundActivity, c))
        }
        /** Open the Sites file browser at /www/<site>/<dir>; a file tapped there opens in the Sandbox. */
        @JavascriptInterface fun browseSite(site: String, dir: String) = runOnUiThread {
            val path = "/www" + (if (site.isNotEmpty()) "/$site" + (if (dir.isNotEmpty()) "/$dir" else "") else "")
            browseSite.launch(Intent(this@PlaygroundActivity, ProjectsActivity::class.java).putExtra("topic", "pick=" + android.net.Uri.encode(path, "/")))
        }
        /** The file a site's front page comes from (home.php, index.php…), relative to the site. */
        @JavascriptInterface fun frontPage(site: String): String = runCatching { DevServer.frontPage(site) }.getOrDefault("")

        /**
         * The simple-form sample as a playground pen: PHP / CSS / JS / SQL panes, built from
         * assets/templates/form so the playground and Projects share one sample.
         */
        @JavascriptInterface fun formPen(): String {
            fun t(f: String) = assets.open("templates/form/$f").bufferedReader().readText()
            val php = t("index.php")
                .replace("require __DIR__ . '/config.php';",
                    "// Playground database (MariaDB on this phone). In a project these live in config.php.\n" +
                    "\$DB_HOST = '127.0.0.1'; \$DB_PORT = 3307; \$DB_NAME = 'playground'; \$DB_USER = 'root'; \$DB_PASS = '';")
                .replace(Regex("\\s*<link rel=\"stylesheet\" href=\"style.css\">"), "")
                .replace(Regex("\\s*<script src=\"script.js\"></script>"), "")
                .replace("style.css → how it looks     script.js → live checks in the browser",
                    "CSS tab → how it looks     JS tab → live checks     SQL tab → the table")
            val sql = t("setup.sql").replace(
                Regex("INSERT INTO messages \\(name, email, message\\) VALUES\\s*\\(([^;]*)\\);"),
                "INSERT INTO messages (name, email, message)\n    SELECT \$1 FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM messages);\n\nSELECT * FROM messages ORDER BY id DESC;")
            return JSONObject().put("mode", "php").put("html", php).put("css", t("style.css")).put("js", t("script.js")).put("sql", sql).toString()
        }

        @JavascriptInterface fun phpAvailable(): Boolean { DevServer.init(this@PlaygroundActivity); return DevServer.available }
        /**
         * A CodePen pen's code: {title, author, html, css, js, url}. Uses CodePen's raw views
         * (<pen>.html / .css / .js) and its oEmbed info for the title.
         */
        @JavascriptInterface fun codepenGet(link: String, cb: String) = async(cb) {
            val m = Regex("codepen\\.io/([^/?#]+)/(?:pen|full|details|embed|debug|live)/([A-Za-z0-9]+)").find(link)
                ?: throw IllegalArgumentException("That doesn't look like a CodePen pen link (codepen.io/name/pen/…)")
            val (user, id) = m.destructured
            val base = "https://codepen.io/$user/pen/$id"
            fun get(u: String): Pair<Int, String> {
                val c = java.net.URL(u).openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 12000; c.readTimeout = 20000
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
                c.setRequestProperty("Accept", "text/plain,text/html,*/*")
                val code = c.responseCode
                return code to ((if (code >= 400) c.errorStream else c.inputStream)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: "")
            }
            val (hc, html) = get("$base.html")
            if (hc == 403 || hc == 503) throw IllegalStateException("CodePen didn't let Firmament download this pen (it may be private, or CodePen asked for a robot check). Open it in a tab and try again later.")
            if (hc == 404) throw IllegalStateException("Pen not found. Is it public?")
            val css = get("$base.css").let { if (it.first < 400) it.second else "" }
            val js = get("$base.js").let { if (it.first < 400) it.second else "" }
            val meta = runCatching { org.json.JSONObject(get("https://codepen.io/api/oembed?format=json&url=" + android.net.Uri.encode(base)).second) }.getOrNull()
            org.json.JSONObject().put("title", meta?.optString("title") ?: id).put("author", meta?.optString("author_name") ?: user)
                .put("html", html).put("css", css).put("js", js).put("url", base)
        }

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

/** Searchable guide to every feature. */
class HelpActivity : WebToolActivity() {
    override val page = "help/index.html"
}

/** Everyday developer utilities, plus an HTTP client that isn't limited by CORS. */
class ToolboxActivity : WebToolActivity() {
    override val page = "toolbox/index.html"
    private val http by lazy { okhttp3.OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).build() }

    override fun bridge(): Any = ToolboxBridge()

    inner class ToolboxBridge : BaseBridge() {
        /** req: {method, url, headers:{…}, body}. Value: {status, statusText, headers:[[k,v]], body, ms, size}. */
        @JavascriptInterface fun http(reqJson: String, cb: String) = async(cb) {
            val r = JSONObject(reqJson)
            val method = r.optString("method", "GET").uppercase()
            val b = okhttp3.Request.Builder().url(r.getString("url"))
            val h = r.optJSONObject("headers") ?: JSONObject()
            h.keys().forEach { k -> b.header(k, h.getString(k)) }
            val ct = h.optString("Content-Type", h.optString("content-type", "text/plain"))
            val body = if (method in setOf("GET", "HEAD")) null
                else r.optString("body").toRequestBody(ct.toMediaTypeOrNull())
            b.method(method, body)
            val t0 = System.currentTimeMillis()
            http.newCall(b.build()).execute().use { res ->
                val bytes = res.body?.bytes() ?: ByteArray(0)
                val hs = org.json.JSONArray()
                for (i in 0 until res.headers.size) hs.put(org.json.JSONArray().put(res.headers.name(i)).put(res.headers.value(i)))
                JSONObject().put("status", res.code).put("statusText", res.message).put("headers", hs)
                    .put("body", String(bytes, Charsets.UTF_8).take(2_000_000)).put("size", bytes.size)
                    .put("ms", System.currentTimeMillis() - t0)
            }
        }
    }
}
