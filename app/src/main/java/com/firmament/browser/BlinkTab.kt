package com.firmament.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.print.PrintAttributes
import android.print.PrintManager
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.view.menu.MenuBuilder
import androidx.webkit.ProfileStore
import androidx.webkit.ScriptHandler
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File

/** Chromium/Blink engine via Android System WebView. */
@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
class BlinkTab(host: TabHost, id: String, session: String) : BrowserTab(host, id, session) {
    override val engine = Engine.BLINK
    val web: WebView = object : WebView(host.activity) {
        // WebView pauses a page's media as soon as its window goes hidden (another tab, another app, the screen
        // off). While this tab's media is playing, the window is reported as still visible.
        override fun onWindowVisibilityChanged(visibility: Int) {
            // A video that stalls to buffer can report "not playing" for a while: keep the window up for that long too.
            val keep = visibility != VISIBLE && (Playback.isPlaying(this@BlinkTab.id) || Playback.playedRecently(this@BlinkTab.id))
            super.onWindowVisibilityChanged(if (keep) VISIBLE else visibility)
        }

        // Text selection shows Firmament's own menu (CtxMenu) instead of the system's floating toolbar. The
        // WebView drops a selection whose toolbar came back null, so it gets a silent stand-in instead.
        override fun startActionMode(callback: android.view.ActionMode.Callback?, type: Int): android.view.ActionMode? {
            // With Firmament's menus on, a selection shows Firmament's menu; off, the system's own toolbar comes back.
            if (type == android.view.ActionMode.TYPE_FLOATING && NoSelectionMenu.enabled(context)) { this@BlinkTab.selectionStarted(); return QuietActionMode(context) }
            return super.startActionMode(callback, type)
        }
    }
    /** Where the last touch went down, in the WebView's own coordinates. */
    private var touchX = 0
    private var touchY = 0
    /** Set by the page script (press.js) when a finger goes down: the frame it is in, and whether it is on text. */
    @Volatile private var pressFrame: String? = null
    @Volatile private var pressText = false
    @Volatile private var pressLink = ""
    @Volatile private var pressOwn = false
    @Volatile private var videoShown = false
    private var selectionTick = 0
    /** Counts only real selections (non-blank text), so an insertion toolbar on an empty box does not count. */
    private var selTextTick = 0
    /** True while Firmament's selection menu is showing for this tab. */
    var selectionMenuUp = false
    private val pressBridge = object {
        @JavascriptInterface fun set(frame: String, text: Boolean, link: String, own: Boolean) { pressFrame = frame; pressText = text; pressLink = link; pressOwn = own }
        /** The selected text changed (from the page or a message frame): keep the selection menu in step with it. */
        @JavascriptInterface fun sel(text: String, editable: Boolean, fromTop: Boolean) { web.post { onSelectionChanged(text, editable, fromTop) } }
    }
    /**
     * Whether this tab's page has video or audio playing. Asked of the page every second and a half
     * (the page script's reports can arrive before the app is listening, so they are not relied on).
     */
    private var mediaPolling = true
    private val mediaOn = BenchFlags.on(activity, "media")
    private val mediaPoll = object : Runnable {
        override fun run() {
            if (!mediaPolling || !mediaOn) return
            runCatching {
                // Also keeps this tab's volume on media the page loads later (YouTube's next video, say).
                val enforce = if (volume < 1f || muted) "m.forEach(function(x){x.volume=$volume;x.muted=$muted;});" else ""
                web.evaluateJavascript("(function(){try{var m=[].slice.call(document.querySelectorAll('video,audio'));" + enforce +
                    "if(!m.length)return 'none';return m.some(function(x){return !x.paused&&!x.ended&&x.readyState>2;})?'playing':'paused'}catch(e){return 'none'}})()") { raw ->
                    val playing = raw == "\"playing\""
                    // A page with media keeps its speaker, paused or not, so it can play again without reopening the tab.
                    Playback.hasMedia(id, raw != "\"none\"")
                    // Only tabs that have media (or had it, to report that it stopped) go to the playback list.
                    if (playing || Playback.isPlaying(id)) runCatching { Playback.update(activity, id, playing, title, runCatching { android.net.Uri.parse(url).host }.getOrNull() ?: "") }
                }
            }
            // In use: the tab in front, or one with sound, checks every 1.5 s; a hidden silent tab every 5 s.
            // Away from the app: a tab with sound checks every 3 s (its notification stays right), a silent one every 30 s
            // (fewer wake-ups for the battery). Coming back runs a check at once (pollNow).
            val main = activity as? MainActivity
            val shown = main?.isResumedNow != false
            val front = main?.tab()?.id == id
            val delay = when {
                Playback.isPlaying(id) -> if (shown) 1500L else 3000L
                front -> 1500L
                shown -> 5000L
                else -> 30_000L
            }
            web.postDelayed(this, delay)
        }
    }
    private fun pageHost(url: String?): String = runCatching { android.net.Uri.parse(url).host }.getOrNull() ?: "This page"
    /** Check this tab's media state now (when the app comes back to the front). */
    fun pollNow() { web.removeCallbacks(mediaPoll); web.post(mediaPoll) }
    init { web.postDelayed(mediaPoll, 1500) }
    /** Shows the reason in a notice, but only when this tab is the one in front. */
    private fun reportLoadFailure(reason: String) {
        if ((activity as? MainActivity)?.tab()?.id == id) activity.notice("Couldn't load this page: $reason", true)
    }

    /** Set for a tool tab: return true to stop a main-frame navigation (it was opened elsewhere). */
    var navGuard: ((String) -> Boolean)? = null
    override val view: View get() = web

    /** The page's recent console messages (newest last). */
    val consoleLog = ArrayDeque<String>()
    private var startScript: ScriptHandler? = null
    private val assetLoader by lazy {
        androidx.webkit.WebViewAssetLoader.Builder().addPathHandler("/assets/", androidx.webkit.WebViewAssetLoader.AssetsPathHandler(activity)).build()
    }
    private val extScripts = ArrayList<ScriptHandler>()

    /** Userscripts and Chrome content scripts (Extensions), re-registered when the set changes. */
    fun applyExtensions() {
        extScripts.forEach { runCatching { it.remove() } }; extScripts.clear()
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        Extensions.pageScripts(activity).forEach { js -> runCatching { extScripts += WebViewCompat.addDocumentStartJavaScript(web, js, setOf("*")) } }
    }
    private var restoreCacheAfterLoad = false

    /** Precise mode (experimental CDP): raw source capture, engine-level screen emulation, live CSS, overrides. */
    var precise = false
    var cdp: CdpBridge? = null; private set
    /** Width of the frame in CSS px, set by MainActivity, used for the CDP fit scale. */
    var frameCssWidth = 400

    private var pickerActive = false

    init {
        // Must happen before anything else touches the WebView.
        if (profilesSupported) {
            val name = profileName(session)
            ProfileStore.getInstance().getOrCreateProfile(name)
            WebViewCompat.setProfile(web, name)
        }
        // DevTools access (chrome://inspect over USB) only when asked for; Precise mode and the
        // network panel switch it on for themselves when they start.
        WebView.setWebContentsDebuggingEnabled(activity.getSharedPreferences("prefs", android.content.Context.MODE_PRIVATE).getBoolean("remoteDebug", false))

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            builtInZoomControls = true      // pinch zoom around the scaled "monitor"
            displayZoomControls = false
            useWideViewPort = true          // honour <meta viewport width=…>
            loadWithOverviewMode = true     // zoom out so the whole fake width fits
            layoutAlgorithm = WebSettings.LayoutAlgorithm.NORMAL // no font boosting
            textZoom = 100
            setGeolocationEnabled(true)
            mediaPlaybackRequiresUserGesture = true
            allowFileAccess = false
            // Google Safe Browsing: warns before known phishing and malware pages load. Pages cannot switch it off.
            if (android.os.Build.VERSION.SDK_INT >= 26) safeBrowsingEnabled = true
            setSupportMultipleWindows(true)  // window.open / OAuth popups become tabs
            javaScriptCanOpenWindowsAutomatically = true
        }
        cookieManager().setAcceptThirdPartyCookies(web, !Privacy.blockThirdParty(activity))

        web.addJavascriptInterface(PickerBridge(), "FirmamentPicker")
        web.addJavascriptInterface(Dial.Bridge(this), "FmDial")   // answers only while this tab shows the Speed Dial
        // Web notifications (WebView has none): the page's Notification comes from shared/notify.js.
        web.addJavascriptInterface(NotifyBridge(), "FmNotify")
        // chrome.* for Chrome extension pages opened in this tab (answers only on their origin).
        web.addJavascriptInterface(ChromeExt.Bridge(activity, web) { ChromeExt.idOf(runCatching { android.net.Uri.parse(url).host }.getOrNull()) }, "FmExt")
        // Background playback: pages stay "visible", and play/pause drives the media notification.
        web.addJavascriptInterface(object {
            @android.webkit.JavascriptInterface fun state(playing: Boolean, title: String) {
                if (isPrivate && !playing) return
                Playback.update(activity, id, playing, title, runCatching { android.net.Uri.parse(url).host }.getOrNull() ?: "")
            }
        }, "FmMedia")
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
            if (BenchFlags.on(activity, "bgplay")) runCatching { WebViewCompat.addDocumentStartJavaScript(web, asset(activity, "shared/bgplay.js"), setOf("*")) }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) runCatching { WebViewCompat.addDocumentStartJavaScript(web, asset(activity, "shared/privacy.js"), setOf("*")) }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
            if (BenchFlags.on(activity, "notify")) runCatching { WebViewCompat.addDocumentStartJavaScript(web, asset(activity, "shared/notify.js"), setOf("https://*", "http://*")) }
        // Pull-to-refresh only when the touch didn't start in something scrolled down (innerscroll.js).
        web.addJavascriptInterface(object { @android.webkit.JavascriptInterface fun t(inner: Boolean) { innerScrolled = inner } }, "FmScroll")
        // Files a page makes in memory (blob: downloads, such as Claude's): the page script hands them here as data.
        web.addJavascriptInterface(object {
            @android.webkit.JavascriptInterface fun save(dataUrl: String, name: String, mime: String) {
                val cd = "attachment; filename=\"" + name.replace("\"", "").replace("/", "_") + "\""
                activity.runOnUiThread { host.download(dataUrl, web.settings.userAgentString ?: "", cd, mime.ifEmpty { null }, null, url) }
            }
        }, "FmBlob")
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) runCatching {
            WebViewCompat.addDocumentStartJavaScript(web, asset(activity, "shared/blobdl.js"), setOf("*"))
        }
        // A Java bridge is visible to every frame, so ads and other embedded sites in a page must not reach the
        // browser's own bridges. Only the page itself keeps them; embedded video keeps FmMedia (background play).
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) runCatching {
            WebViewCompat.addDocumentStartJavaScript(web,
                "(function(){if(window.top===window)return;" +
                "['FirmamentPicker','FmDial','FmExt','FmScroll'].forEach(function(n){" +
                "try{delete window[n]}catch(e){}if(window[n])try{Object.defineProperty(window,n,{value:undefined})}catch(e){}});})();",
                setOf("*"))
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
            if (BenchFlags.on(activity, "inner")) runCatching { WebViewCompat.addDocumentStartJavaScript(web, asset(activity, "shared/innerscroll.js"), setOf("*")) }
        setupPasswords()
        // Spell check in page text boxes (WebView leaves it off unless a page asks for it).
        if (BenchFlags.on(activity, "spell") && activity.getSharedPreferences("prefs", android.content.Context.MODE_PRIVATE).getBoolean("spellcheck", true) &&
            WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
            runCatching { WebViewCompat.addDocumentStartJavaScript(web, activity.assets.open("shared/spellcheck.js").bufferedReader().readText(), setOf("*")) }

        Extensions.attach(this); applyExtensions()

        web.webViewClient = object : WebViewClient() {
            override fun onPageStarted(v: WebView, u: String, favicon: Bitmap?) {
                if (Favicons.origin(u) != Favicons.origin(url)) icon = favicon ?: Favicons.cached(u)
                loginOrigin = null; innerScrolled = false
                url = u; progress = 0; loadProblem = false; changed()
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
                    v.evaluateJavascript(screen.pageScript(id, scrolled), null) // late fallback for very old WebView
            }
            override fun onPageFinished(v: WebView, u: String) {
                url = u; title = v.title ?: u; progress = 100; changed()
                web.evaluateJavascript("!!document.querySelector('.bar')") { pageHasHeader = it == "true"; changed() }
                readThemeColor(v)
                v.evaluateJavascript(VIDEO_TRACK, null)
                if (icon == null) Favicons.load(u, userAgent) { b -> activity.runOnUiThread { if (Favicons.origin(url) == Favicons.origin(u)) { icon = b; changed() } } }
                if (restoreCacheAfterLoad) { v.settings.cacheMode = WebSettings.LOAD_DEFAULT; restoreCacheAfterLoad = false }
                if ((precise || com.firmament.browser.net.NetLog.observing) && cdp?.connected != true) startCdp(quiet = !precise)
            }
            override fun doUpdateVisitedHistory(v: WebView, u: String, isReload: Boolean) { url = u; changed() }
            // A page that fails to load (or returns an error status) shows the load bar in the problem colour.
            override fun onReceivedError(v: WebView, r: android.webkit.WebResourceRequest, e: android.webkit.WebResourceError) {
                if (r.isForMainFrame) { loadProblem = true; changed(); reportLoadFailure(e.description?.toString() ?: "error") }
            }
            override fun onReceivedHttpError(v: WebView, r: android.webkit.WebResourceRequest, res: android.webkit.WebResourceResponse) {
                if (r.isForMainFrame && res.statusCode >= 400) { loadProblem = true; changed(); reportLoadFailure("HTTP ${res.statusCode}") }
            }
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): android.webkit.WebResourceResponse? {
                // The app's own pages (Speed Dial, reader view…) come from its assets.
                if (r.url.host == "appassets.androidplatform.net") return assetLoader.shouldInterceptRequest(r.url)
                // Pretend HTTPS: a local page's https:// images, styles and scripts come over http.
                if (r.url.scheme == "https" && !r.isForMainFrame && r.method == "GET") DevServer.localHttp(r.url.toString())?.let { return localFetch(it, r) }
                // A Chrome extension's own pages (popup, options, games…) come from its files.
                ChromeExt.serve(activity, r.url)?.let { return it }
                // Ad & tracker blocker: known ad/tracking hosts get an empty answer.
                if (r.isForMainFrame) Blocker.reset(id)
                else if (Blocker.shouldBlock(activity, r.url.host, runCatching { android.net.Uri.parse(url).host }.getOrNull())) {
                    Blocker.bump(id)
                    return android.webkit.WebResourceResponse("text/plain", "utf-8", 204, "No Content", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)))
                }
                // Fallback for the Network panel when DevTools isn't connected: log, don't intercept.
                if (com.firmament.browser.net.NetLog.observing && cdp?.connected != true)
                    com.firmament.browser.net.NetLog.onBasic(id, r.method, r.url.toString(), r.requestHeaders ?: emptyMap())
                return null
            }
            // The page's process was stopped (memory) or crashed: replace this tab's view instead of
            // letting the whole app close, and reload the page.
            override fun onRenderProcessGone(v: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                (host as? MainActivity)?.replaceDeadTab(this@BlinkTab)
                return true
            }
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                // A tool tab (firmament://…) keeps to its own page; other addresses open elsewhere.
                if (r.isForMainFrame) navGuard?.let { g -> if (g(r.url.toString())) return true }
                val s = r.url.scheme ?: return false
                // firmament://pixel-editor and friends: Firmament's own tools (from a link, a bookmark, Speed Dial…).
                if (s == "firmament") { (host.activity as? MainActivity)?.let { m -> m.runOnUiThread { m.openFirmament(r.url.toString()) } }; return true }
                // A userscript link (Greasy Fork's "Install" button): offer to install it.
                if ((s == "http" || s == "https") && r.isForMainFrame && r.url.path?.endsWith(".user.js") == true) {
                    Extensions.offerUserscript(activity, r.url.toString()); return true
                }
                // Pretend HTTPS on this phone's own server: load https:// local pages over http.
                if (s == "https" && r.isForMainFrame) DevServer.localHttp(r.url.toString())?.let { v.loadUrl(it); return true }
                if (s == "http" && r.isForMainFrame) Privacy.upgrade(activity, r.url.toString())?.let { v.loadUrl(it); return true }
                if (s == "view-source") { host.viewSource(this@BlinkTab, r.url.toString().removePrefix("view-source:")); return true }
                if (s == "http" || s == "https" || s == "about" || s == "data" || s == "blob" || s == "javascript") return false
                // intent:, mailto:, tel:, market: … hand to Android
                try {
                    val i = if (s == "intent") android.content.Intent.parseUri(r.url.toString(), android.content.Intent.URI_INTENT_SCHEME)
                            else android.content.Intent(android.content.Intent.ACTION_VIEW, r.url)
                    i.addCategory(android.content.Intent.CATEGORY_BROWSABLE); i.component = null; i.selector = null
                    activity.startActivity(i)
                } catch (_: Exception) {}
                return true
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onReceivedTitle(v: WebView, t: String?) { title = t ?: title; changed() }
            // A video's own full-screen button (YouTube's ⛶): the player fills the screen.
            override fun onShowCustomView(view: View, cb: CustomViewCallback) { (host as? MainActivity)?.showCustomView(view, cb) ?: cb.onCustomViewHidden() }
            override fun onHideCustomView() { (host as? MainActivity)?.hideCustomView() }
            // Console output, kept for the Claude connector's read_console tool.
            override fun onConsoleMessage(m: android.webkit.ConsoleMessage): Boolean {
                synchronized(consoleLog) {
                    consoleLog.addLast("[${m.messageLevel().name.lowercase()}] ${m.message()}" + (m.sourceId()?.takeIf { it.isNotBlank() }?.let { " (${it.substringAfterLast('/')}:${m.lineNumber()})" } ?: ""))
                    while (consoleLog.size > 300) consoleLog.removeFirst()
                }
                return false
            }
            // A page's own alert, confirm and prompt dialogs (Delete, Rename, "Run it?"): shown natively, so they get an answer.
            // Without this, Android answers every confirm with "no" and every prompt with nothing.
            override fun onJsAlert(v: WebView, url: String?, msg: String?, r: android.webkit.JsResult): Boolean {
                android.app.AlertDialog.Builder(activity).setTitle(pageHost(url)).setMessage(msg)
                    .setPositiveButton("OK") { _, _ -> r.confirm() }.setOnCancelListener { r.confirm() }.show()
                return true
            }
            override fun onJsConfirm(v: WebView, url: String?, msg: String?, r: android.webkit.JsResult): Boolean {
                android.app.AlertDialog.Builder(activity).setTitle(pageHost(url)).setMessage(msg)
                    .setPositiveButton("OK") { _, _ -> r.confirm() }.setNegativeButton("Cancel") { _, _ -> r.cancel() }
                    .setOnCancelListener { r.cancel() }.show()
                return true
            }
            override fun onJsPrompt(v: WebView, url: String?, msg: String?, def: String?, r: android.webkit.JsPromptResult): Boolean {
                val input = android.widget.EditText(activity).apply { setText(def ?: ""); setSelection(text.length) }
                val pad = (activity.resources.displayMetrics.density * 16).toInt()
                input.setPadding(pad, pad / 2, pad, pad / 2)
                android.app.AlertDialog.Builder(activity).setTitle(pageHost(url)).setMessage(msg).setView(input)
                    .setPositiveButton("OK") { _, _ -> r.confirm(input.text.toString()) }
                    .setNegativeButton("Cancel") { _, _ -> r.cancel() }.setOnCancelListener { r.cancel() }.show()
                return true
            }
            // Camera and microphone (getUserMedia): ask, remember per site.
            override fun onPermissionRequest(req: android.webkit.PermissionRequest) {
                val kinds = req.resources.mapNotNull {
                    when (it) { android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE -> SitePerms.CAMERA
                                android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE -> SitePerms.MIC; else -> null } }
                val host = req.origin.host?.let { if (it == "appassets.androidplatform.net" && navGuard != null) "Firmament" else it }
                if (kinds.isEmpty() || host == null) { req.deny(); return }
                SitePerms.decide(activity, host, kinds) { ok ->
                    runCatching { if (ok) req.grant(req.resources.filter { it == android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE || it == android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE }.toTypedArray()) else req.deny() }
                }
            }
            override fun onGeolocationPermissionsShowPrompt(origin: String, cb: android.webkit.GeolocationPermissions.Callback) {
                val host = android.net.Uri.parse(origin).host ?: return cb.invoke(origin, false, false)
                SitePerms.decide(activity, host, listOf(SitePerms.LOCATION)) { ok -> cb.invoke(origin, ok, false) }
            }
            override fun onProgressChanged(v: WebView, p: Int) { progress = p; changed() }
            override fun onReceivedIcon(v: WebView, b: Bitmap) { icon = b; Favicons.remember(url, b); changed() }

            override fun onCreateWindow(v: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                val popup = host.openPopup(this@BlinkTab)
                (resultMsg.obj as WebView.WebViewTransport).webView = popup.web
                resultMsg.sendToTarget()
                return true
            }
            override fun onCloseWindow(window: WebView) { host.closeTab(this@BlinkTab) }

            override fun onShowFileChooser(v: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
                host.pickFiles(p.acceptTypes ?: emptyArray(), p.mode == FileChooserParams.MODE_OPEN_MULTIPLE) { cb.onReceiveValue(it) }
                return true
            }
        }
        web.setDownloadListener { dUrl, ua, cd, mime, _ ->
            if (dUrl.startsWith("blob:")) {
                // The file exists only inside the page: have the page read it and hand it over (see blobdl.js).
                val name = cd?.substringAfter("filename=", "")?.trim()?.trim('"') ?: ""
                web.evaluateJavascript("window.__fmBlobSave&&window.__fmBlobSave(${org.json.JSONObject.quote(dUrl)},${org.json.JSONObject.quote(name)})", null)
            } else host.download(dUrl, ua, cd, mime, cookieManager().getCookie(dUrl), url)
        }
        web.setFindListener { active, total, done -> if (done) host.onFindResult(if (total == 0) 0 else active + 1, total) }
        web.addJavascriptInterface(pressBridge, "FmPress")
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
            if (BenchFlags.on(activity, "press")) runCatching { WebViewCompat.addDocumentStartJavaScript(web, asset(activity, "shared/press.js"), setOf("*")) }
        // Where a finger went down (for the long-press menu), and a check after a selection ends.
        web.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { touchX = e.x.toInt(); touchY = e.y.toInt() }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
                    if (selectionMenuUp) web.postDelayed({ probeSelection { t, _ -> if (t.isBlank()) (host as? MainActivity)?.hideSelectionMenu() } }, 300)
            }
            false
        }
        web.setOnLongClickListener {
            // The start page has its own long-press menu for its tiles (move, edit, remove).
            if (Dial.isDial(url)) return@setOnLongClickListener false
            val h = web.hitTestResult
            when (h.type) {
                // A text box: WebView selects a word and its selection menu follows. Nothing selected: Firmament's
                // field menu (paste from the clipboard, select all) with the page's rows.
                WebView.HitTestResult.EDIT_TEXT_TYPE -> {
                    val mark = selTextTick
                    web.postDelayed({
                        if (selTextTick != mark) return@postDelayed
                        probeSelection { t, _ -> if (t.isBlank() && selTextTick == mark) host.showFieldMenu(this) }
                    }, 600)
                    false
                }
                WebView.HitTestResult.SRC_ANCHOR_TYPE -> { host.showLinkMenu(this, h.extra, null); true }
                WebView.HitTestResult.IMAGE_TYPE -> { host.showLinkMenu(this, null, h.extra); true }
                WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                    val img = h.extra
                    val msg = Handler(Looper.getMainLooper()) { m ->
                        host.showLinkMenu(this, m.data.getString("url"), img); true
                    }.obtainMessage()
                    web.requestFocusNodeHref(msg); true
                }
                else -> {
                    // Nothing special under the finger: WebView selects text on a long press. If no text got
                    // selected, the page menu comes up (bookmark, speed dial, reload…). Any stale selection
                    // menu is taken down first, so the page menu is not blocked by an earlier one.
                    // (Checked after the selection has had time to start, so the page menu doesn't cover it.)
                    val mark = selTextTick
                    // A video under the finger gets the video menu (with the page rows) instead of the page menu.
                    videoShown = false
                    web.evaluateJavascript(VIDEO_PROBE) { r -> if (!r.isNullOrEmpty() && r != "null") { videoShown = true; host.showVideoMenu(this, r) } }
                    if (!pressOwn) web.postDelayed({
                        if (selTextTick != mark || videoShown) return@postDelayed
                        probeSelection { t, _ ->
                            if (t.isBlank() && selTextTick == mark) {
                                if (selectionMenuUp) (host as? MainActivity)?.hideSelectionMenu()
                                host.showLinkMenu(this, null, null)
                            }
                        }
                    }, 600)
                    false
                }
            }
        }
    }

    /** The WebView asked for a selection toolbar: the text is selected, so show Firmament's menu for it. */
    private fun selectionStarted() {
        selectionTick++
        probeSelection { t, editable -> onSelectionChanged(t, editable) }
    }

    private var lastSelection = ""

    /** The selection changed: show (or refresh) Firmament's menu for it, or take it down when nothing is selected. */
    private fun onSelectionChanged(text: String, editable: Boolean, fromTop: Boolean = true) {
        val m = host as? MainActivity ?: return
        // A message frame reporting no selection says nothing about the page's own selection.
        if (text.isBlank() && !fromTop) return
        if (text.isBlank()) { lastSelection = ""; if (selectionMenuUp) m.hideSelectionMenu(); return }
        if (text == lastSelection && selectionMenuUp) return   // same text: keep the menu as it is
        selTextTick++
        lastSelection = text
        m.showSelectionMenu(this, text, editable)
    }

    /** The selected text, and whether the focused box is editable (for the selection menu). */
    fun probeSelection(then: (text: String, editable: Boolean) -> Unit) {
        // The page's selection, or else the selection inside a message frame (same-origin iframes).
        web.evaluateJavascript("(function(){function st(w){try{var s=w.getSelection();if(!s)return '';var n=s.anchorNode;var h=n&&(n.nodeType===1?n:n.parentElement);if(h&&h.closest&&h.closest('[data-own-press]'))return '';return s.toString()}catch(e){return ''}}" +
            "var t=st(window);if(!t){var fs=document.querySelectorAll('iframe');for(var i=0;i<fs.length;i++){try{t=st(fs[i].contentWindow);if(t)break;}catch(e){}}}" +
            "var a=document.activeElement;return JSON.stringify({t:t,e:!!(a&&(a.isContentEditable||/^(input|textarea)$/i.test(a.tagName)))});})()") { raw ->
            val (t, e) = runCatching {
                val o = JSONObject(JSONTokener(raw).nextValue() as String)
                o.getString("t") to o.getBoolean("e")
            }.getOrDefault("" to false)
            then(t, e)
        }
    }

    /** The frame the last long press was in (its address), if it was in a frame. */
    fun pressedFrame(): String? = pressFrame?.takeIf { it.isNotBlank() }

    /** The text of the link the last long press was on, if it was on a link. */
    fun pressedLinkText(): String? = pressLink.takeIf { it.isNotBlank() }

    /** Where the last touch went down, in window coordinates (for placing a menu). */
    fun lastTouch(): Pair<Int, Int> {
        val loc = IntArray(2)
        web.getLocationInWindow(loc)
        return (loc[0] + touchX) to (loc[1] + touchY)
    }

    /** The last touch began inside a part of the page that's scrolled down (so pulling down scrolls it, not refresh). */
    @Volatile var innerScrolled = false

    private fun cookieManager(): CookieManager =
        if (profilesSupported) ProfileStore.getInstance().getProfile(profileName(session))!!.cookieManager
        else CookieManager.getInstance()

    override fun load(url: String) {
        // firmament://… is one of Firmament's own tools: it opens as a tool tab.
        if (url.startsWith("firmament:", true)) { (host.activity as? MainActivity)?.openFirmament(url); return }
        web.loadUrl(Privacy.upgrade(activity, url) ?: url)
    }

    /** Fetch a local http:// address for a page that asked for it over https:// (pretend HTTPS). */
    private fun localFetch(u: String, r: WebResourceRequest): android.webkit.WebResourceResponse? = runCatching {
        val c = java.net.URL(u).openConnection() as java.net.HttpURLConnection
        c.instanceFollowRedirects = true; c.connectTimeout = 10_000; c.readTimeout = 60_000
        r.requestHeaders.forEach { (k, v) -> if (!k.equals("Host", true)) c.setRequestProperty(k, v) }
        android.webkit.CookieManager.getInstance().getCookie(u)?.let { c.setRequestProperty("Cookie", it) }
        val code = c.responseCode
        val type = (c.contentType ?: "application/octet-stream").split(';')
        val charset = type.drop(1).map { it.trim() }.firstOrNull { it.startsWith("charset=", true) }?.substringAfter('=')
        val headers = c.headerFields.filterKeys { it != null && !it.equals("Content-Type", true) && !it.equals("Content-Length", true) }
            .mapValues { it.value.joinToString(", ") }
        android.webkit.WebResourceResponse(type[0].trim(), charset, code, c.responseMessage?.ifBlank { null } ?: "OK", headers,
            if (code >= 400) c.errorStream ?: java.io.ByteArrayInputStream(ByteArray(0)) else c.inputStream)
    }.getOrNull()

    override fun stop() { web.stopLoading() }
    override fun reload(hard: Boolean) {
        if (!hard) { web.reload(); return }
        val c = cdp
        if (c?.connected == true) { c.hardReload(); return }
        // Bypass HTTP cache for this load only. Cookies/localStorage are separate, so login survives.
        web.settings.cacheMode = WebSettings.LOAD_NO_CACHE
        restoreCacheAfterLoad = true
        web.reload()
    }

    override fun goBack(): Boolean = if (web.canGoBack()) { web.goBack(); true } else false
    override fun goForward() { if (web.canGoForward()) web.goForward() }
    override fun canGoBack() = web.canGoBack()
    override fun canGoForward() = web.canGoForward()
    override fun cookieHeader(url: String): String? = cookieManager().getCookie(url)
    override val userAgent: String? get() = web.settings.userAgentString
    override var textZoom: Int
        get() = web.settings.textZoom
        set(v) { web.settings.textZoom = v }
    private var dark = false
    override var forceDark: Boolean
        get() = dark
        set(v) {
            dark = v
            if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING))
                WebSettingsCompat.setAlgorithmicDarkeningAllowed(web.settings, v)
            else activity.notice("This WebView version can't darken pages")
        }

    override fun applySettings() {
        val chrome = chromeMajor(activity)
        // 1) User agent
        web.settings.userAgentString = personality.userAgent(activity, chrome, 0)
        // 2) Client hints (Sec-CH-UA, navigator.userAgentData)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
            val (plat, platVer, mobile) = personality.platform
            val meta = UserAgentMetadata.Builder()
                .setBrandVersionList(personality.brands(chrome).map { (b, v) ->
                    UserAgentMetadata.BrandVersion.Builder().setBrand(b).setMajorVersion("$v")
                        .setFullVersion("$v.0.0.0").build() })
                .setFullVersion("$chrome.0.0.0")
                .setPlatform(plat).setPlatformVersion(platVer)
                .setArchitecture(if (mobile) "arm" else "x86").setBitness(64)
                .setModel(if (personality == Personality.PHONE) android.os.Build.MODEL else "").setMobile(mobile)
                .build()
            WebSettingsCompat.setUserAgentMetadata(web.settings, meta)
        }
        // 3) Scaled vs scrolled
        web.settings.loadWithOverviewMode = !scrolled || screen == FakeScreen.OFF
        // 4) Fake screen, injected before any page script on every navigation
        startScript?.remove()
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
            startScript = WebViewCompat.addDocumentStartJavaScript(web,
                if (screen == FakeScreen.OFF && personality.isDesktop) FakeScreen.DesktopSite.desktopScript(id) else screen.pageScript(id, scrolled), setOf("*"))
        // 5) Precise mode
        if (precise) cdp?.applyScreen(screen, fitScale()) else if (!com.firmament.browser.net.NetLog.observing) { cdp?.close(); cdp = null }

        if (url.isNotEmpty()) web.reload()
    }

    private fun fitScale() = if (screen == FakeScreen.OFF || scrolled) 1.0 else frameCssWidth.toDouble() / screen.cssW

    private fun startCdp(quiet: Boolean = false) {
        WebView.setWebContentsDebuggingEnabled(true)
        val c = CdpBridge(id); cdp = c
        c.connect { ok ->
            activity.runOnUiThread {
                if (quiet) { if (!ok && cdp === c) cdp = null; return@runOnUiThread }
                if (ok) { c.applyScreen(screen, fitScale()); activity.notice("Precise mode on") }
                else activity.notice("Precise mode unavailable; using standard mode", true)
            }
        }
    }

    /** Network panel opened: watch this tab through DevTools (or the request hook if that fails). */
    fun observeNetwork() { if (cdp?.connected != true) startCdp(quiet = !precise) }

    override fun print() {
        val pm = activity.getSystemService(Context.PRINT_SERVICE) as PrintManager
        pm.print(title, web.createPrintDocumentAdapter(title), PrintAttributes.Builder().build())
    }

    override fun save() {
        val dir = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)!!
        val f = File(dir, safeName(title) + ".mhtml")
        web.saveWebArchive(f.absolutePath, false) { path ->
            activity.notice(if (path != null) "Saved: $path" else "Save failed", true)
        }
    }

    private var erudaLoaded = false
    override fun toggleInspector(phoneCssWidth: Int) {
        // Under a fake 2560px screen Eruda would be microscopic, so we zoom its container back up.
        val zoom = if (screen == FakeScreen.OFF || scrolled) 1.0 else screen.cssW.toDouble() / phoneCssWidth
        val init = """
          (function(){
            if (window.__fmEruda) { eruda.destroy(); window.__fmEruda=false; var c=document.getElementById('__fmEruda'); if(c) c.remove(); return; }
            var c=document.createElement('div'); c.id='__fmEruda'; c.style.zoom='$zoom';
            document.documentElement.appendChild(c);
            eruda.init({container:c, tool:['elements','console','network','resources','sources','info','snippets']});
            eruda.show(); window.__fmEruda=true;
          })();
        """.trimIndent()
        if (!erudaLoaded) {
            web.evaluateJavascript(asset(activity, "shared/eruda.js") + "\n" + init, null); erudaLoaded = true
        } else web.evaluateJavascript("if(window.eruda){$init}else{null}") { r ->
            if (r == "null") { erudaLoaded = false; toggleInspector(phoneCssWidth) } // page navigated; reload lib
        }
    }

    override fun getSources(cb: (List<SourceEntry>) -> Unit) {
        val raw = cdp?.takeIf { it.connected }?.captured?.toList().orEmpty()
        web.evaluateJavascript("document.documentElement.outerHTML") { json ->
            val dom = (JSONTokener(json).nextValue() as? String).orEmpty()
            val live = SourceEntry(url, "text/html (live DOM, after scripts — not raw)", 0, dom, raw = false)
            cb(raw.reversed() + live)
        }
    }

    override fun preview(html: String, baseUrl: String) =
        web.loadDataWithBaseURL(baseUrl.ifBlank { "about:blank" }, html, "text/html", "utf-8", baseUrl.ifBlank { null })

    override fun applyLive(entry: SourceEntry, text: String, cb: (String) -> Unit) {
        val mime = entry.mime.lowercase()
        val c = cdp?.takeIf { it.connected }
        when {
            "css" in mime || entry.url.substringBefore('?').endsWith(".css") -> {
                if (c != null && c.setStylesheetText(entry.url, text)) cb("Stylesheet replaced live")
                else {
                    // Without precise mode: add the edited CSS on top of the page's own.
                    web.evaluateJavascript("""(function(){var s=document.getElementById('__fmLiveCss')||document.createElement('style');
                        s.id='__fmLiveCss';s.textContent=${JSONObject.quote(text)};document.head.appendChild(s);})()""", null)
                    cb("Edited CSS layered on top (turn on Precise mode to replace the file itself)")
                }
            }
            "javascript" in mime || entry.url.substringBefore('?').endsWith(".js") -> {
                web.evaluateJavascript(text, null); cb("Script run in the page")
            }
            else -> {
                // Re-write the document in place: same URL, same cookies & login, scripts re-run.
                web.evaluateJavascript("document.open();document.write(${JSONObject.quote(text)});document.close();", null)
                cb("Page rewritten in place (same URL and login)")
            }
        }
    }

    /** Serve edited text for this URL on every load (Precise mode only). Pass null to remove. */
    fun setOverride(url: String, mime: String, body: String?): Boolean {
        val c = cdp?.takeIf { it.connected } ?: return false
        c.setOverride(url, mime, body); return true
    }

    override fun find(query: String) = web.findAllAsync(query)
    override fun findNext(forward: Boolean) = web.findNext(forward)
    override fun clearFind() = web.clearMatches()

    override fun startPicker() {
        pickerActive = true
        web.evaluateJavascript(asset(activity, "shared/picker.js"), null)
    }

    private inner class PickerBridge {
        @JavascriptInterface fun picked(json: String) {
            if (!pickerActive) return  // ignore pages calling this on their own
            pickerActive = false
            val j = JSONObject(json)
            activity.runOnUiThread { host.onElementPicked(j.optString("html"), j.optString("css"), j.optString("url")) }
        }
    }

    override fun evaluate(js: String, cb: (String?) -> Unit) = web.evaluateJavascript(js) { cb(it) }

    override fun screenshot(cb: (Bitmap?) -> Unit) {
        if (web.width == 0 || web.height == 0) return cb(null)
        val b = Bitmap.createBitmap(web.width, web.height, Bitmap.Config.ARGB_8888)
        // WebView draws in page coordinates; the parent normally shifts by the scroll position.
        Canvas(b).apply { translate(-web.scrollX.toFloat(), -web.scrollY.toFloat()) }.let { web.draw(it) }; cb(b)
    }

    /** Notifications for this tab's page (main frame's site; private tabs never notify). */
    inner class NotifyBridge {
        private fun host() = runCatching { android.net.Uri.parse(url).host }.getOrNull()
        @android.webkit.JavascriptInterface fun permission(): String {
            val h = host() ?: return "denied"
            if (isPrivate) return "denied"
            return when (SitePerms.get(activity, h, SitePerms.NOTIFY)) { "allow" -> "granted"; "block" -> "denied"; else -> "default" }
        }
        @android.webkit.JavascriptInterface fun request(id: String) {
            val h = host()
            if (h == null || isPrivate) return answer(id, "denied")
            SitePerms.decide(activity, h, listOf(SitePerms.NOTIFY)) { ok ->
                if (!ok && SitePerms.get(activity, h, SitePerms.NOTIFY) == "ask") answer(id, "default") else answer(id, if (ok) "granted" else "denied")
            }
        }
        private fun answer(id: String, p: String) = activity.runOnUiThread { web.evaluateJavascript("window.__fmNotifyPerm&&__fmNotifyPerm(${org.json.JSONObject.quote(id)},'$p')", null) }
        @android.webkit.JavascriptInterface fun show(pageId: String, title: String, body: String, tag: String): Int {
            val h = host() ?: return 0
            if (permission() != "granted") return 0
            return Notifier.show(activity, id, pageId, h, title, body, tag)
        }
        @android.webkit.JavascriptInterface fun close(nid: Int) = Notifier.close(activity, nid)
    }

    override fun applyVolume() {
        web.evaluateJavascript("(function(){[].slice.call(document.querySelectorAll('video,audio')).forEach(function(x){x.volume=$volume;x.muted=$muted;});})()", null)
    }

    /** Delete this site's cookies and storage (in this tab's login session). */
    fun clearSiteData(host: String, done: () -> Unit) {
        val cm = cookieManager()
        val bare = host.removePrefix("www.")
        val urls = listOf("https://$host", "http://$host", "https://$bare", "https://www.$bare")
        urls.forEach { u ->
            cm.getCookie(u)?.split(';')?.map { it.substringBefore('=').trim() }?.filter { it.isNotEmpty() }?.forEach { name ->
                listOf(null, bare, ".$bare", host).forEach { d ->
                    cm.setCookie(u, "$name=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/" + (d?.let { "; Domain=$it" } ?: ""))
                }
            }
        }
        cm.flush()
        val storage = if (profilesSupported) runCatching { ProfileStore.getInstance().getProfile(profileName(session))!!.webStorage }.getOrNull() else null
        (storage ?: android.webkit.WebStorage.getInstance()).let { ws -> urls.forEach { runCatching { ws.deleteOrigin(it) } } }
        // Cache too, so nothing of the site is left behind.
        web.clearCache(true)
        done()
    }

    /**
     * The whole page as one picture: scroll through it a screen at a time and stitch. Fixed and
     * sticky bars are hidden after the first screen so they don't repeat. Width is scaled to at
     * most 1080 px and height capped so it fits in memory.
     */
    fun captureWhole(cb: (Bitmap?) -> Unit) {
        val w = web.width; val h = web.height
        if (w == 0 || h == 0) return cb(null)
        web.evaluateJavascript("[scrollY, Math.max(document.documentElement.scrollHeight, document.body ? document.body.scrollHeight : 0), innerHeight]") { r ->
            val a = runCatching { org.json.JSONArray(r) }.getOrNull() ?: return@evaluateJavascript cb(null)
            val startY = a.getDouble(0); val totalCss = a.getDouble(1); val vh = a.getDouble(2).coerceAtLeast(1.0)
            val pxPerCss = h / vh
            val out = (1080.0 / w).coerceAtMost(1.0)
            val maxH = 16000
            val outH = (totalCss * pxPerCss * out).toInt().coerceIn(1, maxH)
            val bmp = runCatching { Bitmap.createBitmap((w * out).toInt(), outH, Bitmap.Config.ARGB_8888) }.getOrNull() ?: return@evaluateJavascript cb(null)
            val canvas = Canvas(bmp)
            val hide = "(function(){var n=0;document.querySelectorAll('body *').forEach(function(e){var p=getComputedStyle(e).position;if(p=='fixed'||p=='sticky'){e.dataset.fmCapHide=e.style.visibility||'-';e.style.visibility='hidden';n++}});return n})()"
            val unhide = "document.querySelectorAll('[data-fm-cap-hide]').forEach(function(e){e.style.visibility=e.dataset.fmCapHide=='-'?'':e.dataset.fmCapHide;delete e.dataset.fmCapHide})"
            fun finish() {
                web.evaluateJavascript("$unhide;window.scrollTo({top:$startY,behavior:'instant'})", null)
                cb(bmp)
            }
            fun step(k: Int) {
                val y = k * vh
                if (y >= totalCss || y * pxPerCss * out >= maxH) return finish()
                web.evaluateJavascript("${if (k == 1) "$hide;" else ""}window.scrollTo({top:$y,behavior:'instant'});scrollY") { sy ->
                    val actual = sy?.toDoubleOrNull() ?: y
                    web.postDelayed({
                        runCatching {
                            canvas.save(); canvas.translate(0f, (actual * pxPerCss * out).toFloat()); canvas.scale(out.toFloat(), out.toFloat())
                            canvas.translate(-web.scrollX.toFloat(), -web.scrollY.toFloat())
                            web.draw(canvas); canvas.restore()
                        }
                        step(k + 1)
                    }, 350)
                }
            }
            step(0)
        }
    }

    // ---------------- Passwords ----------------
    private var pwReply: androidx.webkit.JavaScriptReplyProxy? = null
    private var pwReplyOrigin = ""

    /** Login detection/fill via WebMessageListener: Android tells us the real origin and frame. */
    private fun setupPasswords() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        runCatching {
            WebViewCompat.addWebMessageListener(web, "FirmamentPw", setOf("*")) { _, message, sourceOrigin, isMainFrame, reply ->
                if (!isMainFrame) return@addWebMessageListener
                val origin = sourceOrigin.toString().trimEnd('/').lowercase()
                if (!origin.startsWith("http")) return@addWebMessageListener
                val j = runCatching { org.json.JSONObject(message.data ?: "") }.getOrNull() ?: return@addWebMessageListener
                when (j.optString("t")) {
                    "form" -> { pwReply = reply; pwReplyOrigin = origin; loginOrigin = origin; host.onLoginForm(this, origin) }
                    "submit" -> { pwReply = reply; pwReplyOrigin = origin
                        host.onLoginSubmitted(this, origin, j.optString("u"), j.optString("p")) }
                }
            }
            if (BenchFlags.on(activity, "pw")) WebViewCompat.addDocumentStartJavaScript(web, activity.assets.open("shared/pw-capture.js").bufferedReader().readText(), setOf("*"))
        }
    }

    override fun fillLogin(origin: String, user: String, pass: String): Boolean {
        val r = pwReply ?: return false
        if (origin != pwReplyOrigin || Passwords.originOf(url) != origin) return false
        r.postMessage(org.json.JSONObject().put("t", "fill").put("u", user).put("p", pass).toString())
        return true
    }

    /** Read the page's theme-color (respecting light/dark media queries). */
    private fun readThemeColor(v: WebView) {
        v.evaluateJavascript("(function(){var ms=document.querySelectorAll('meta[name=\"theme-color\" i]');for(var i=0;i<ms.length;i++){var m=ms[i].getAttribute('media');if(!m||matchMedia(m).matches){var d=document.createElement('div');d.style.color=ms[i].content;document.documentElement.appendChild(d);var c=getComputedStyle(d).color;d.remove();return c;}}return '';})()") { r ->
            val m = Regex("rgba?\\((\\d+),\\s*(\\d+),\\s*(\\d+)").find(r ?: "")
            val c = m?.let { android.graphics.Color.rgb(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3].toInt()) }
            if (c != themeColor) { themeColor = c; changed() }
        }
    }

    override fun destroy() {
        mediaPolling = false
        Playback.forget(activity, id)
        Extensions.detach(this); cdp?.close(); web.stopLoading(); web.destroy()
        // Private tab: wipe its cookie jar and storage once no other tab uses that session.
        if (isPrivate && profilesSupported && (host as? MainActivity)?.sessionInUse(session) != true)
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ runCatching { ProfileStore.getInstance().deleteProfile(profileName(session)) } }, 600)
    }

    companion object {
        val profilesSupported get() = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        fun profileName(session: String) = "s-$session"
        fun chromeMajor(ctx: Context): Int =
            WebViewCompat.getCurrentWebViewPackage(ctx)?.versionName?.substringBefore('.')?.toIntOrNull() ?: 131
    }
}

fun safeName(s: String) = s.replace(Regex("[^A-Za-z0-9._ -]"), "_").take(60).ifBlank { "page" }

private val assetCache = HashMap<String, String>()
fun asset(ctx: Context, path: String): String =
    assetCache.getOrPut(path) { ctx.assets.open(path).bufferedReader().readText() }

/** An action mode that shows nothing: it keeps a text selection alive while Firmament's menu is up. */
private class QuietActionMode(private val ctx: Context) : android.view.ActionMode() {
    private val menu = MenuBuilder(ctx)
    override fun setTitle(title: CharSequence?) {}
    override fun setTitle(resId: Int) {}
    override fun setSubtitle(subtitle: CharSequence?) {}
    override fun setSubtitle(resId: Int) {}
    override fun getTitle(): CharSequence? = null
    override fun getSubtitle(): CharSequence? = null
    override fun setCustomView(view: View?) {}
    override fun getCustomView(): View? = null
    override fun invalidate() {}
    override fun finish() {}
    override fun getMenu(): android.view.Menu = menu
    override fun getMenuInflater(): android.view.MenuInflater = android.view.MenuInflater(ctx)
}

/** Remembers the video (if any) under the finger on every touch. */
private const val VIDEO_TRACK = "(function(){if(window.__fmTrack)return;window.__fmTrack=1;document.addEventListener('touchstart',function(e){var t=e.touches[0];var el=t?document.elementFromPoint(t.clientX,t.clientY):null;window.__fmV=el&&el.closest?el.closest('video'):null;},{capture:true,passive:true});})()"
/** The video remembered for the long press: its state, or null. */
private const val VIDEO_PROBE = "(function(){var v=window.__fmV;if(!v||!v.isConnected)return null;return {src:v.currentSrc||v.src||'',paused:v.paused,muted:v.muted,loop:v.loop};})()"

