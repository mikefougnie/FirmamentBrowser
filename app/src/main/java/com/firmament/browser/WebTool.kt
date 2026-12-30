package com.firmament.browser

import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File

/**
 * One of Firmament's own tools (Server files, SQL Editor, …) as a page that can live in a browser
 * tab, so the browser, IDE, mail and server tools are all tabs in one window.
 *
 * A tool is a Context (it wraps the browser's activity), so its code reads the same as before:
 * contentResolver, startActivity, runOnUiThread, toast… Its page loads from
 * https://appassets.androidplatform.net/assets/[page] and reaches Kotlin through window.Fm.
 * The same tool can also run in its own window ([ToolActivity]) when it's opened to pick
 * something for another tool.
 */
abstract class WebTool(val act: AppCompatActivity) : ContextWrapper(act) {
    lateinit var web: WebView
    val hasWeb get() = ::web.isInitialized
    /** The page under assets/. */
    abstract val page: String
    /** Extras it was opened with (e.g. "topic"). */
    var intent: Intent = Intent()
    /** Closes the tab or window. */
    var closer: () -> Unit = {}
    /** Set by a window host: hand a result back to the tool that opened this one. */
    var resultSink: ((Intent) -> Unit)? = null

    /**
     * The tool's own toolbar, shown in place of the navigation bar while its tab is in front
     * (null = the normal bar). Items: {id, glyph, label, disabled?, on?, color?} or {text} for
     * the title. Taps call window.fmToolbar(id) in the page.
     */
    @Volatile var toolbar: org.json.JSONArray? = null
    /** Which tool (Tools.Def id) this is: several share a page (the Toolbox's tools). */
    var defId = ""
    /** Running as a browser tab (not a window of its own). */
    var inTab = false

    /** The page has a web view (before it loads). */
    open fun onAttached() {}
    /** The tool came to the front (its tab was switched to, or the app came back). */
    open fun onShown() {}
    /** Another tab came to the front, or the app went to the background. */
    open fun onHidden() {}
    /** Opened again while already open (new extras: a tab to show, files to send…). */
    open fun onNewIntent(intent: Intent) { this.intent = intent }
    open fun bridge(): Any = BaseBridge()

    fun runOnUiThread(r: () -> Unit) = act.runOnUiThread(r)
    fun finish() = act.runOnUiThread { closer() }
    fun setResultAndFinish(data: Intent) { resultSink?.invoke(data); finish() }
    fun toast(s: String) = act.notice(s)
    fun notice(s: String, long: Boolean = false) = act.notice(s, long)

    /** Run [work] off the UI thread, then call window.fmDone(cbId, {ok, value|error}) in the page. */
    fun async(cb: String, work: () -> Any?) = kotlin.concurrent.thread {
        val res = try { JSONObject().put("ok", true).put("value", work() ?: JSONObject.NULL) }
                  catch (e: Throwable) { JSONObject().put("ok", false).put("error", e.message ?: e.toString()) }
        runOnUiThread { if (hasWeb) web.evaluateJavascript("fmDone(${JSONObject.quote(cb)}, $res)", null) }
    }
    /**
     * A page's action menu, shown as the browser's context menu (CtxMenu): the same top bar and rows everywhere.
     * A pick calls fmMenuPick(id, index) in the page (see shared/nmenu.js).
     */
    fun showActionMenu(json: String) {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return
        val id = o.optString("id")
        fun pick(i: Int) { if (hasWeb) web.evaluateJavascript("fmMenuPick(${JSONObject.quote(id)}, $i)", null) }
        val bar = o.optJSONArray("bar")?.let { arr -> (0 until arr.length()).map { k ->
            val b = arr.getJSONObject(k)
            CtxMenu.Act(b.optString("g"), b.optString("l")) { pick(b.optInt("i")) }
        } } ?: emptyList()
        val rows = o.optJSONArray("rows")?.let { arr -> (0 until arr.length()).map { k ->
            val r = arr.getJSONObject(k)
            if (r.optBoolean("h")) CtxMenu.header(r.optString("l"))
            else CtxMenu.Row(r.optString("l"), glyph = r.optString("g").ifEmpty { null }, danger = r.optBoolean("d")) { pick(r.optInt("i")) }
        } } ?: emptyList()
        CtxMenu.show(act, web, 0, 0, bar, rows)
    }

    fun cancelled(cb: String) = web.evaluateJavascript("fmDone(${JSONObject.quote(cb)}, {ok:false,error:'Cancelled'})", null)

    // ---- Pickers: registered on the activity's result registry (works for a tab or a window) ----
    private val launchers = mutableListOf<ActivityResultLauncher<*>>()
    fun <I, O> registerForActivityResult(contract: ActivityResultContract<I, O>, cb: (O) -> Unit): ActivityResultLauncher<I> =
        act.activityResultRegistry.register("tool-" + java.util.UUID.randomUUID(), contract) { cb(it) }.also { launchers += it }

    private var manyCb: ((List<Uri>) -> Unit)? = null
    private var treeCb: ((Uri?) -> Unit)? = null
    private var saveCb: ((Uri?) -> Unit)? = null
    private val manyLauncher by lazy { registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { manyCb?.invoke(it); manyCb = null } }
    private val saveLauncher by lazy { registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { val f = saveCb; saveCb = null; f?.invoke(it) } }
    private val treeLauncher by lazy { registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeCb?.invoke(it); treeCb = null } }
    fun saveAs(name: String, cb: (Uri?) -> Unit) { saveCb = cb; saveLauncher.launch(name) }
    fun pickMany(mimes: Array<String> = arrayOf("*/*"), cb: (List<Uri>) -> Unit) { manyCb = cb; manyLauncher.launch(mimes) }
    fun pickTree(cb: (Uri?) -> Unit) { treeCb = cb; treeLauncher.launch(null) }
    fun nameOf(u: Uri): String =
        contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null } ?: (u.lastPathSegment?.substringAfterLast('/') ?: "file")

    /** Copy a picked folder (Storage Access Framework tree) into [dest], recursively. Returns files copied. */
    fun copyTree(tree: Uri, dest: File): Int {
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

    private var pendingSaveText: String? = null
    private var openCallback: String? = null
    private val createDoc by lazy { registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val t = pendingSaveText; pendingSaveText = null
        if (uri != null && t != null) { contentResolver.openOutputStream(uri, "wt")?.use { it.write(t.toByteArray()) }; toast("Saved") }
    } }
    private val openDoc by lazy { registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val cb = openCallback; openCallback = null
        if (uri != null && cb != null) {
            incoming = contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            web.evaluateJavascript("$cb(${JSONObject.quote(uri.lastPathSegment?.substringAfterLast('/') ?: "file")})", null)
        }
    } }
    /** Text handed to JS by pull (Fm.incoming()) so it never goes through a JS string literal. */
    @Volatile private var incoming: String = ""

    /**
     * Give [w] this tool's bridge (before its page loads). A Java bridge is visible to every frame,
     * so under a random name a script hands it to Firmament's own pages as "Fm" and removes it
     * from any other frame (a local site in a preview, ads…).
     */
    fun attach(w: WebView) {
        web = w
        if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
            val name = "Fm_" + java.util.UUID.randomUUID().toString().replace("-", "")
            w.addJavascriptInterface(bridge(), name)
            androidx.webkit.WebViewCompat.addDocumentStartJavaScript(w,
                "(function(){var n='$name',o=window[n];try{delete window[n]}catch(e){}" +
                "if(window[n])try{Object.defineProperty(window,n,{value:undefined})}catch(e){}" +
                "if(o&&location.origin==='https://appassets.androidplatform.net')window.Fm=o;})();", setOf("*"))
        } else w.addJavascriptInterface(bridge(), "Fm")
        // In a tab the page's own "close" button isn't needed: the tab closes like any other.
        if (inTab && androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT))
            androidx.webkit.WebViewCompat.addDocumentStartJavaScript(w,
                "(function(){if(location.origin!=='https://appassets.androidplatform.net')return;" +
                "document.documentElement.classList.add('fm-tab');var st=document.createElement('style');" +
                "st.textContent='html.fm-tab [onclick=\"Fm.close()\"],html.fm-tab .fm-close{display:none!important}';" +
                "document.documentElement.appendChild(st);" +
                "document.addEventListener('DOMContentLoaded',function(){document.querySelectorAll('[onclick]').forEach(function(b){" +
                "if((b.getAttribute('onclick')||'').trim()==='Fm.close()')b.remove();});});})();", setOf("*"))
        onAttached()
    }

    /** The page's address, with the "topic" it was opened at. */
    fun startUrl() = "https://appassets.androidplatform.net/assets/$page" + (intent.getStringExtra("topic")?.let { "#$it" } ?: "")

    /** Ask the page to handle Back; [done] gets true if it did (false = close the tool). */
    fun back(done: (Boolean) -> Unit) {
        if (!hasWeb) return done(false)
        web.evaluateJavascript("window.onAppBack ? onAppBack() : 'close'") { r -> done(r != "\"close\"") }
    }

    open fun destroy() { launchers.forEach { runCatching { it.unregister() } }; launchers.clear() }

    open inner class BaseBridge {
        /** True in a browser tab: the page drops its own title bar and uses [setToolbar]. */
        @JavascriptInterface fun inTab(): Boolean = inTab
        /** Busy work in the page: the address bar shows it (no loading line inside the page). */
        @JavascriptInterface fun busy(on: Boolean) = runOnUiThread { MainActivity.instance?.toolBusy(this@WebTool, on) }
        /** A tool reports a failed request: the address bar's load bar turns the problem colour. */
        @JavascriptInterface fun problem() = runOnUiThread { MainActivity.instance?.toolProblem(this@WebTool) }
        @JavascriptInterface fun setToolbar(json: String) {
            toolbar = runCatching { if (json.isBlank() || json == "null") null else org.json.JSONArray(json) }.getOrNull()
            runOnUiThread { MainActivity.instance?.toolbarChanged(this@WebTool) }
        }
        @JavascriptInterface fun scratchGet(): String = TextStore.scratchpad
        @JavascriptInterface fun scratchSet(text: String) { TextStore.scratchpad = text; toast("Copied to scratchpad (${text.length / 1024} KB)") }
        @JavascriptInterface fun incoming(): String = incoming.ifEmpty { PendingFile.take() }.also { incoming = "" }
        @JavascriptInterface fun toastMsg(s: String) = toast(s)
        /** A page's action menu, drawn as the browser's context menu. */
        @JavascriptInterface fun actionMenu(json: String) = runOnUiThread { showActionMenu(json) }
        @JavascriptInterface fun toastMsg(s: String, long: Boolean) = runOnUiThread { notice(s, long) }
        @JavascriptInterface fun close() = finish()
        @JavascriptInterface fun theme(): String = if (Breeze.isDark(act)) "dark" else "light"
        @JavascriptInterface fun version(): String = runCatching { act.packageManager.getPackageInfo(act.packageName, 0).versionName }.getOrNull() ?: ""
        /** The app's theme name ("qeholia-dark", "qeholia-light", "dark", ...): pages add a Qeholia skin on top. */
        @JavascriptInterface fun skin(): String = Settings.theme(act)
        /** The current palette's colours as JSON (used by the Custom and CRT skins). */
        @JavascriptInterface fun palette(): String = Settings.customJson(act)
        @JavascriptInterface fun help(topic: String) = runOnUiThread { startActivity(Intent(act, HelpActivity::class.java).putExtra("topic", topic)) }
        @JavascriptInterface fun copyText(text: String, sensitive: Boolean) = runOnUiThread {
            val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val clip = android.content.ClipData.newPlainText(if (sensitive) "password" else "text", text)
            if (sensitive) clip.description.extras = android.os.PersistableBundle().apply {
                putBoolean(if (android.os.Build.VERSION.SDK_INT >= 33) android.content.ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE", true) }
            cm.setPrimaryClip(clip)
            if (android.os.Build.VERSION.SDK_INT < 33) toast("Copied")
        }
        @JavascriptInterface fun savePassword(site: String, user: String, pass: String): String = runCatching {
            Passwords.init(act)
            val origin = Passwords.originOf(if ("://" in site) site else "https://${site.trim()}")
            require(origin.isNotEmpty()) { "Enter the site's address" }
            Passwords.save(origin, user, pass)
        }.getOrElse { "error: " + it.message }
        @JavascriptInterface fun secureGet(name: String): String = runCatching { Passwords.getBlob(act, name) }.getOrDefault("")
        @JavascriptInterface fun securePut(name: String, text: String): Boolean = runCatching { Passwords.putBlob(act, name, text) }.isSuccess
        @JavascriptInterface fun openColors() = runOnUiThread { startActivity(Intent(act, ColorStudioActivity::class.java)) }
        @JavascriptInterface fun browserUrl(): String = MainActivity.instance?.let { m -> m.tabs.lastOrNull { !Tools.isTool(it.url) && it.url.startsWith("http") }?.url } ?: ""
        @JavascriptInterface fun saveFile(name: String, text: String) = runOnUiThread { pendingSaveText = text; createDoc.launch(name) }
        @JavascriptInterface fun openFile(callback: String) = runOnUiThread { openCallback = callback; openDoc.launch(arrayOf("*/*")) }
        @JavascriptInterface fun shareFile(name: String, text: String) = runOnUiThread {
            val dir = File(cacheDir, "share").apply { mkdirs() }
            val f = File(dir, name.ifBlank { "source.txt" }); f.writeText(text)
            val uri: Uri = FileProvider.getUriForFile(act, "$packageName.files", f)
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share $name"))
        }
    }
}

/**
 * The tools that open as tabs, by their firmament:// name. A tab shows "firmament://files" while
 * its page is https://appassets.androidplatform.net/assets/projects/index.html.
 */
object Tools {
    /** [multi]: each opening gets a tab of its own (a document); otherwise the open tab is reused. */
    class Def(val id: String, val title: String, val glyph: String, val page: String, val cls: Class<*>, val multi: Boolean = false,
              val group: String = "Other", /** A tool that is one part of a shared page (the Toolbox's tools). */ val topic: String? = null,
              /** A page made of parts: opened bare, it shows All tools at this group instead. */ val partsGroup: String? = null,
              val make: (AppCompatActivity) -> WebTool)
    val all: List<Def> = listOf(
        Def("files", "Server files", "\uf07c", "projects/index.html", ProjectsActivity::class.java, group = "Develop") { ProjectsTool(it) },
        Def("sql", "SQL Editor", "\uf1c0", "sqleditor/index.html", SqlEditorActivity::class.java, group = "Develop") { SqlEditorTool(it) },
        Def("sandbox", "Dev Studio", "\uf121", "playground/index.html", PlaygroundActivity::class.java, group = "Develop") { PlaygroundTool(it) },
        Def("editor", "Source editor", "\uf044", "editor/index.html", EditorActivity::class.java, group = "Develop", multi = true) { EditorTool(it) },
        Def("mail", "Email", "\uf0e0", "mail/index.html", MailActivity::class.java, group = "Communicate") { MailTool(it) },
        Def("bookmarks", "Bookmarks", "\uf02e", "bookmarks/index.html", BookmarksActivity::class.java, group = "Browse") { BookmarksTool(it) },
        Def("history", "History", "\uf1da", "history/index.html", HistoryActivity::class.java, group = "Browse") { HistoryTool(it) },
        Def("passwords", "Passwords", "\uf084", "passwords/index.html", PasswordsActivity::class.java, group = "Browse") { PasswordsTool(it) },
        Def("toolbox", "All tools", "\uf7d9", "launcher/index.html", ToolboxActivity::class.java, group = "Toolbox") { LauncherTool(it) },
        Def("learn-forum", "Build a forum", "\uf19d", "learn/forum/index.html", LearnForumActivity::class.java, group = "Develop") { LearnForumTool(it) },
        Def("help", "Help", "\uf059", "help/index.html", HelpActivity::class.java, group = "Media") { HelpTool(it) },
        Def("about", "About Firmament", "\uf05a", "about/index.html", AboutActivity::class.java, group = "Other") { AboutTool(it) },
        Def("legal", "Legal & licences", "\uf24e", "legal/index.html", LegalActivity::class.java, group = "Other") { LegalTool(it) },
        Def("apps", "App installer", "\uf3ab", "apps/index.html", AppsActivity::class.java, group = "Media") { AppsTool(it) },
        Def("git", "Git", "\uf1d3", "git/index.html", GitActivity::class.java, group = "Develop") { GitTool(it) },
        Def("share", "Send / Receive Files", "\uf1e0", "share/index.html", ShareActivity::class.java, group = "Communicate") { ShareTool(it) },
        Def("pixel", "Pixel editor", "\uf1fc", "pixel/index.html", PixelActivity::class.java, group = "Media") { PixelTool(it) },
        Def("feeds", "Feeds", "\uf09e", "feeds/index.html", FeedsActivity::class.java, group = "Communicate") { FeedsTool(it) },
        Def("chat", "Qeholia Chat", "\uf086", "qeholia/index.html", QeholiaActivity::class.java, group = "Communicate") { QeholiaTool(it) },
        Def("account", "Account", "\uf007", "account/index.html", AccountActivity::class.java, group = "Communicate") { AccountTool(it) },
        Def("notes", "Notes", "\uf249", "notes/index.html", NotesActivity::class.java, group = "Browse") { NotesTool(it) },
        Def("reader", "Reader view", "\uf02d", "reader/index.html", ReaderActivity::class.java, group = "Browse", multi = true) { ReaderTool(it) },
        Def("design", "Design Tools", "\uf53f", "design/index.html", DesignActivity::class.java, group = "Design", partsGroup = "Design") { DesignTool(it) },
        Def("extensions", "Extensions", "\uf12e", "extensions/index.html", ExtensionsActivity::class.java, group = "Develop") { ExtensionsTool(it) },
        Def("colors", "Color Studio", "\uf1fb", "colors/index.html", ColorStudioActivity::class.java, group = "Media") { ColorStudioTool(it) },
        Def("scanner", "Scanner", "\uf02a", "scanner/index.html", ScannerActivity::class.java, group = "Media") { ScannerTool(it) },
        Def("builder", "Site Builder", "\uf553", "builder/index.html", BuilderActivity::class.java, group = "Develop") { BuilderTool(it) },
        Def("nettools", "Network Tools", "\uf6ff", "nettools/index.html", NetToolsActivity::class.java, group = "Network", partsGroup = "Network") { NetToolsTool(it) },
        Def("http-client", "HTTP client", "\uf0ec", "toolbox/index.html", ToolboxActivity::class.java, group = "Toolbox", topic = "http") { ToolboxTool(it) },
        Def("json", "JSON formatter", "\uf1c9", "toolbox/index.html", ToolboxActivity::class.java, group = "Toolbox", topic = "json") { ToolboxTool(it) },
        Def("base64", "Base64", "\uf1c9", "toolbox/index.html", ToolboxActivity::class.java, group = "Toolbox", topic = "b64") { ToolboxTool(it) },
        Def("url-encoder", "URL encode / parse", "\uf0c1", "toolbox/index.html", ToolboxActivity::class.java, group = "Toolbox", topic = "url") { ToolboxTool(it) },
        Def("jwt", "JWT decoder", "\uf084", "toolbox/index.html", ToolboxActivity::class.java, group = "Toolbox", topic = "jwt") { ToolboxTool(it) },
        Def("hashes", "Hashes", "\uf292", "toolbox/index.html", ToolboxActivity::class.java, group = "Toolbox", topic = "hash") { ToolboxTool(it) },
        Def("regex", "Regex tester", "\uf002", "toolbox/index.html", ToolboxActivity::class.java, group = "Toolbox", topic = "regex") { ToolboxTool(it) },
        Def("timestamps", "Timestamps", "\uf017", "toolbox/index.html", ToolboxActivity::class.java, group = "Toolbox", topic = "time") { ToolboxTool(it) },
        Def("uuid", "UUIDs", "\uf2c2", "toolbox/index.html", ToolboxActivity::class.java, group = "Toolbox", topic = "uuid") { ToolboxTool(it) },
        Def("text-diff", "Text diff", "\uf0db", "toolbox/index.html", ToolboxActivity::class.java, group = "Toolbox", topic = "diff") { ToolboxTool(it) },
        Def("html-entities", "HTML entities", "\uf121", "toolbox/index.html", ToolboxActivity::class.java, group = "Toolbox", topic = "entities") { ToolboxTool(it) },
        Def("case-converter", "Case converter", "\uf034", "toolbox/index.html", ToolboxActivity::class.java, group = "Toolbox", topic = "cases") { ToolboxTool(it) },
        Def("css-units", "CSS units", "\uf545", "toolbox/index.html", ToolboxActivity::class.java, group = "Toolbox", topic = "units") { ToolboxTool(it) },
        Def("password-maker", "Password maker", "\uf084", "toolbox/index.html", ToolboxActivity::class.java, group = "Toolbox", topic = "adder") { ToolboxTool(it) },
        Def("lorem-ipsum", "Lorem ipsum", "\uf15c", "toolbox/index.html", ToolboxActivity::class.java, group = "Toolbox", topic = "lorem") { ToolboxTool(it) },
        Def("page-audit", "Page audit", "\uf00c", "design/index.html", DesignActivity::class.java, group = "Design", topic = "audit") { DesignTool(it) },
        Def("measure", "Measure & pick colours", "\uf545", "design/index.html", DesignActivity::class.java, group = "Design", topic = "measure") { DesignTool(it) },
        Def("code-checks", "Code checks", "\uf121", "design/index.html", DesignActivity::class.java, group = "Design", topic = "code") { DesignTool(it) },
        Def("device-screenshots", "Device screenshots", "\uf3fa", "design/index.html", DesignActivity::class.java, group = "Design", topic = "devices") { DesignTool(it) },
        Def("css-generators", "CSS generators", "\uf53f", "design/index.html", DesignActivity::class.java, group = "Design", topic = "css") { DesignTool(it) },
        Def("fonts-icons", "Fonts, icons & SVG", "\uf031", "design/index.html", DesignActivity::class.java, group = "Design", topic = "fonts") { DesignTool(it) },
        Def("images-favicons", "Images & favicons", "\uf03e", "design/index.html", DesignActivity::class.java, group = "Design", topic = "images") { DesignTool(it) },
        Def("social-seo", "Social & SEO", "\uf1e0", "design/index.html", DesignActivity::class.java, group = "Design", topic = "seo") { DesignTool(it) },
        Def("network-status", "Network status", "\uf1eb", "nettools/index.html", NetToolsActivity::class.java, group = "Network", topic = "info") { NetToolsTool(it) },
        Def("speed-test", "Speed test", "\uf3fd", "nettools/index.html", NetToolsActivity::class.java, group = "Network", topic = "speed") { NetToolsTool(it) },
        Def("ping", "Ping", "\uf7c0", "nettools/index.html", NetToolsActivity::class.java, group = "Network", topic = "ping") { NetToolsTool(it) },
        Def("traceroute", "Traceroute", "\uf4d7", "nettools/index.html", NetToolsActivity::class.java, group = "Network", topic = "trace") { NetToolsTool(it) },
        Def("dns-lookup", "DNS lookup", "\uf0ac", "nettools/index.html", NetToolsActivity::class.java, group = "Network", topic = "dns") { NetToolsTool(it) },
        Def("http-timing", "HTTP timing", "\uf017", "nettools/index.html", NetToolsActivity::class.java, group = "Network", topic = "http") { NetToolsTool(it) },
        Def("port-check", "Port check", "\uf6ff", "nettools/index.html", NetToolsActivity::class.java, group = "Network", topic = "ports") { NetToolsTool(it) },
        Def("traffic-capture", "Traffic capture", "\uf0ec", "nettools/index.html", NetToolsActivity::class.java, group = "Network", topic = "traffic") { NetToolsTool(it) },
    )
    /** The tool an old activity class stands for. */
    fun byActivity(c: Class<*>) = all.firstOrNull { it.cls == c }
    private const val BASE = "https://appassets.androidplatform.net/assets/"

    /** The address each tool shows (firmament://pixel-editor), and other names that also reach it. */
    private val NAMES: Map<String, List<String>> = mapOf(
        "files" to listOf("server-files", "files", "file-manager", "www", "sites", "server"),
        "sql" to listOf("sql-editor", "sql", "database", "databases", "phpmyadmin", "db"),
        "sandbox" to listOf("sandbox", "playground", "ide", "code", "codepen"),
        "editor" to listOf("source-editor", "editor", "view-source", "source"),
        "mail" to listOf("email", "mail", "inbox", "e-mail"),
        "bookmarks" to listOf("bookmarks", "favorites", "favourites"),
        "history" to listOf("history"),
        "passwords" to listOf("passwords", "password-manager", "logins"),
        "toolbox" to listOf("toolbox", "tools", "all-tools", "launcher", "dev-tools"),
        "password-maker" to listOf("password-maker", "letter-adder", "password-generator"),
        "http-client" to listOf("http-client", "rest-client", "api-tester", "http"),
        "json" to listOf("json", "json-formatter"), "base64" to listOf("base64", "b64"), "url-encoder" to listOf("url-encoder", "url-parser"),
        "jwt" to listOf("jwt", "jwt-decoder"), "hashes" to listOf("hashes", "hash", "md5", "sha256"), "regex" to listOf("regex", "regex-tester"),
        "timestamps" to listOf("timestamps", "unix-time", "epoch"), "uuid" to listOf("uuid", "uuids", "guid"), "text-diff" to listOf("text-diff", "diff"),
        "html-entities" to listOf("html-entities", "entities"), "case-converter" to listOf("case-converter", "cases"), "css-units" to listOf("css-units", "units"),
        "lorem-ipsum" to listOf("lorem-ipsum", "lorem"),
        "help" to listOf("help", "guide", "manual", "about"),
        "apps" to listOf("app-installer", "apps", "apk"),
        "git" to listOf("git", "github"),
        "share" to listOf("send-receive-files", "share", "send", "receive", "localsend", "nearby"),
        "pixel" to listOf("pixel-editor", "pixel", "pixel-art", "sprites"),
        "feeds" to listOf("feeds", "rss", "news", "atom"),
        "chat" to listOf("chat", "qeholia", "qeholia-chat"),
        "account" to listOf("account", "sign-in", "login", "accounts"),
        "notes" to listOf("notes", "notepad"),
        "reader" to listOf("reader", "reader-view", "read"),
        "design" to listOf("design-tools", "design"),
        "page-audit" to listOf("page-audit", "audit"), "measure" to listOf("measure", "ruler", "eyedropper"), "code-checks" to listOf("code-checks", "validator"),
        "device-screenshots" to listOf("device-screenshots", "screenshots", "mockups"), "css-generators" to listOf("css-generators", "gradient", "box-shadow"),
        "fonts-icons" to listOf("fonts-icons", "fonts", "icons", "svg"), "images-favicons" to listOf("images-favicons", "favicons", "images"),
        "social-seo" to listOf("social-seo", "seo", "open-graph"),
        "extensions" to listOf("extensions", "add-ons", "addons", "userscripts"),
        "colors" to listOf("color-studio", "colors", "colours", "color-picker", "palette"),
        "scanner" to listOf("scanner", "qr", "qr-scanner", "barcode", "barcode-scanner"),
        "builder" to listOf("site-builder", "builder", "website-builder"),
        "nettools" to listOf("network-tools", "nettools", "network"),
        "network-status" to listOf("network-status", "my-ip", "ip", "wifi"), "speed-test" to listOf("speed-test", "speedtest"), "ping" to listOf("ping"),
        "traceroute" to listOf("traceroute", "tracert"), "dns-lookup" to listOf("dns-lookup", "dns", "dig", "nslookup"), "http-timing" to listOf("http-timing", "waterfall"),
        "port-check" to listOf("port-check", "ports", "port-scan"), "traffic-capture" to listOf("traffic-capture", "packet-capture", "pcap", "traffic"),
    )
    /** Names for one tool inside another: firmament://password-maker is the Toolbox at its Password maker. */
    private val SUB: Map<String, Pair<String, String>> = mapOf(
        "server-logs" to ("files" to "logs"), "logs" to ("files" to "logs"), "deploy" to ("files" to "deploy"),
        "mail-server" to ("mail" to "server"), "local-mail" to ("mail" to "local"),
        "design-tools" to ("toolbox" to "Design"), "network-tools" to ("toolbox" to "Network"),
    )
    fun byId(id: String) = all.firstOrNull { it.id == id }
    /** The address shown for a tool. */
    fun name(d: Def) = NAMES[d.id]?.first() ?: d.id
    private fun norm(n: String) = n.trim().lowercase().replace(Regex("[\\s_+./]+"), "-").trim('-')

    /** firmament://<name>[#topic] or the tool's page address → the tool and the topic to open it at. */
    fun resolve(u: String?): Pair<Def, String?>? {
        if (u == null) return null
        val frag = u.substringAfter('#', "").ifEmpty { null }
        if (u.startsWith("firmament:", true)) {
            val n = norm(u.substringAfter(':').trimStart('/').substringBefore('#').substringBefore('?').substringBefore('/'))
            byId(n)?.let { return it to frag }
            NAMES.entries.firstOrNull { n in it.value }?.let { e -> return byId(e.key)!! to frag }
            SUB[n]?.let { (id, topic) -> return byId(id)!! to (frag ?: topic) }
            return null
        }
        if (!u.startsWith(BASE)) return null
        val path = u.removePrefix(BASE).substringBefore('#').substringBefore('?')
        val key = frag?.substringBefore('&')
        all.firstOrNull { it.page == path && it.topic != null && key != null && (key == it.topic || key.startsWith(it.topic + "-")) }?.let { return it to frag }
        return all.firstOrNull { it.page == path && it.topic == null }?.let { it to frag }
    }
    /** A tool opened at [topic] that is really one of its parts (the Toolbox at "adder" → Password maker). */
    fun part(d: Def, topic: String?): Def? = if (topic == null) null else all.firstOrNull { it.cls == d.cls && it !== d && it.topic != null && (topic == it.topic || topic.startsWith(it.topic + "-")) }
    /** The tool a page address belongs to (null for anything else). */
    fun forUrl(u: String?): Def? = resolve(u)?.first
    fun isTool(u: String?) = forUrl(u) != null
    /** What the address bar shows: firmament://pixel-editor, firmament://password-maker… */
    fun display(u: String): String {
        val (d, topic0) = resolve(u) ?: return u
        val topic = topic0?.takeIf { it != d.topic }
        if (topic != null) SUB.entries.firstOrNull { it.value == (d.id to topic) }?.let { return "firmament://${it.key}" }
        return "firmament://${name(d)}" + (topic?.let { "#$it" } ?: "")
    }
    /** firmament://… → the page address. */
    fun pageUrl(u: String): String? {
        val (d, topic) = resolve(u) ?: return null
        return BASE + d.page + ((topic ?: d.topic)?.let { "#$it" } ?: "")
    }
    /** For the All tools page. */
    fun listJson(): String = org.json.JSONArray(all.filter { it.partsGroup == null }.map { d -> org.json.JSONObject().put("id", d.id).put("title", d.title).put("glyph", d.glyph)
        .put("group", d.group).put("name", "firmament://" + name(d)).put("aliases", org.json.JSONArray(NAMES[d.id] ?: emptyList<String>())) }).toString()
    /** Every name, for the address bar's suggestions and Help. */
    fun allNames(): List<String> = NAMES.values.map { it.first() } + SUB.keys

}

/**
 * The old way into a tool (an Intent to ProjectsActivity…): opens it as a tab in the browser.
 * Only when another tool asks it to pick something ("pick=…", for a result) does it run in a
 * window of its own, which closes with the answer.
 */
@android.annotation.SuppressLint("SetJavaScriptEnabled")
open class ToolActivity(private val toolId: String) : AppCompatActivity() {
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        Fa.fixIcons(this, window.decorView)
    }
    companion object {
        /** Open (or switch to) tool [id] as a browser tab. */
        fun open(from: android.content.Context, id: String, topic: String? = null, extras: android.os.Bundle? = null) {
            val m = MainActivity.instance
            if (m != null && !m.isFinishing && !m.isDestroyed) {
                m.runOnUiThread { m.openTool(id, topic, extras) }
                if (from !== m) from.startActivity(Intent(from, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    (if (from is android.app.Activity) 0 else Intent.FLAG_ACTIVITY_NEW_TASK)))
            } else from.startActivity(Intent(from, MainActivity::class.java).putExtra("openTool", id).putExtra("topic", topic).putExtra("toolExtras", extras)
                .addFlags(if (from is android.app.Activity) 0 else Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
    private var tool: WebTool? = null
    /** Run in a window of its own (to hand a result back, or for files another app shared). */
    open fun windowed(i: Intent): Boolean = i.getStringExtra("topic")?.startsWith("pick=") == true

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        Breeze.applyNightMode(this)
        super.onCreate(savedInstanceState)
        val topic = intent.getStringExtra("topic")
        val def = Tools.byId(toolId)
        if (def == null || !windowed(intent)) { open(this, toolId, topic, intent.extras); finish(); return }
        // Picking for another tool: a window of its own.
        TextStore.init(this)
        val t = def.make(this).also { tool = it }
        t.intent = intent; t.closer = { finish() }; t.resultSink = { setResult(RESULT_OK, it) }
        val loader = androidx.webkit.WebViewAssetLoader.Builder().addPathHandler("/assets/", androidx.webkit.WebViewAssetLoader.AssetsPathHandler(this)).build()
        val w = android.webkit.WebView(this)
        w.settings.javaScriptEnabled = true; w.settings.domStorageEnabled = true
        w.webViewClient = object : android.webkit.WebViewClient() {
            override fun shouldInterceptRequest(v: android.webkit.WebView, r: android.webkit.WebResourceRequest) = loader.shouldInterceptRequest(r.url)
            override fun shouldOverrideUrlLoading(v: android.webkit.WebView, r: android.webkit.WebResourceRequest) =
                r.isForMainFrame && r.url.host != "appassets.androidplatform.net"
        }
        // The tools' own confirm, prompt and alert (Delete, Rename, "Run it?"): shown natively so they get an answer.
        // Without this, Android answers every confirm with "no" and every prompt with nothing, and the action silently does nothing.
        val dialogTitle: (String?) -> String = { url -> runCatching { android.net.Uri.parse(url).host }.getOrNull() ?: "This page" }
        w.webChromeClient = object : android.webkit.WebChromeClient() {
            override fun onJsAlert(v: android.webkit.WebView, url: String?, msg: String?, r: android.webkit.JsResult): Boolean {
                android.app.AlertDialog.Builder(this@ToolActivity).setTitle(dialogTitle(url)).setMessage(msg)
                    .setPositiveButton("OK") { _, _ -> r.confirm() }.setOnCancelListener { r.confirm() }.show()
                return true
            }
            override fun onJsConfirm(v: android.webkit.WebView, url: String?, msg: String?, r: android.webkit.JsResult): Boolean {
                android.app.AlertDialog.Builder(this@ToolActivity).setTitle(dialogTitle(url)).setMessage(msg)
                    .setPositiveButton("OK") { _, _ -> r.confirm() }.setNegativeButton("Cancel") { _, _ -> r.cancel() }
                    .setOnCancelListener { r.cancel() }.show()
                return true
            }
            override fun onJsPrompt(v: android.webkit.WebView, url: String?, msg: String?, def: String?, r: android.webkit.JsPromptResult): Boolean {
                val input = android.widget.EditText(this@ToolActivity).apply { setText(def ?: ""); setSelection(text.length) }
                val pad = (resources.displayMetrics.density * 16).toInt()
                input.setPadding(pad, pad / 2, pad, pad / 2)
                android.app.AlertDialog.Builder(this@ToolActivity).setTitle(dialogTitle(url)).setMessage(msg).setView(input)
                    .setPositiveButton("OK") { _, _ -> r.confirm(input.text.toString()) }
                    .setNegativeButton("Cancel") { _, _ -> r.cancel() }.setOnCancelListener { r.cancel() }.show()
                return true
            }
        }
        t.attach(w)
        val root = android.widget.FrameLayout(this).apply { setBackgroundColor(Breeze.pal(this@ToolActivity).window) }
        w.setBackgroundColor(Breeze.pal(this).window)
        Breeze.systemBars(this)
        root.addView(w, android.widget.FrameLayout.LayoutParams(-1, -1))
        setContentView(root); applySystemInsets(root)
        w.loadUrl(t.startUrl())
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { t.back { handled -> if (!handled) finish() } }
        })
    }
    override fun onResume() { super.onResume(); tool?.onShown() }
    override fun onPause() { tool?.onHidden(); super.onPause() }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); tool?.onNewIntent(intent) }
    override fun onDestroy() { tool?.let { t -> t.destroy(); if (t.hasWeb) runCatching { t.web.destroy() } }; super.onDestroy() }
}

/** firmament://toolbox: every tool, Speed Dial style; each opens in a tab of its own. */
class LauncherTool(act: AppCompatActivity) : WebTool(act) {
    override val page = "launcher/index.html"
    override fun bridge(): Any = object : BaseBridge() {
        @JavascriptInterface fun toolList(): String = Tools.listJson()
        @JavascriptInterface fun openTool(id: String) = runOnUiThread { ToolActivity.open(act, id) }
    }
}
