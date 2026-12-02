package com.firmament.browser

import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.text.InputType
import android.util.Base64
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import android.widget.*
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.browser.customtabs.CustomTabsIntent
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity(), TabHost {
    override val activity get() = this

    val tabs = mutableListOf<BrowserTab>()
    var current = -1; private set
    private var nextTabId = 1
    private var nextSession = 1
    private val home = "https://duckduckgo.com"

    private lateinit var tabRow: LinearLayout
    private lateinit var tabScroll: HorizontalScrollView
    private lateinit var urlBar: EditText
    private lateinit var backBtn: TextView
    private lateinit var fwdBtn: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var frame: MonitorFrame
    private lateinit var findBar: LinearLayout
    private lateinit var findField: EditText
    private lateinit var findCount: TextView
    private val density get() = resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).roundToInt()

    // ---------------- lifecycle ----------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        instance = this
        TextStore.init(this)
        setContentView(buildUi())
        onBackPressedDispatcher.addCallback(this) {
            when {
                findBar.visibility == View.VISIBLE -> hideFind()
                tab()?.goBack() == true -> {}
                else -> finish()
            }
        }
        EditorBus.handler = ::onEditorAction
        val restored = restoreTabs()
        val incoming = intent?.dataString
        when {
            incoming != null -> newTab(incoming, newSession = !restored)
            !restored -> newTab(home, newSession = true)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.dataString?.let { newTab(it, newSession = false) }
    }

    override fun onPause() { super.onPause(); saveTabs() }

    override fun onDestroy() {
        if (instance === this) instance = null
        if (EditorBus.handler == ::onEditorAction) EditorBus.handler = null
        tabs.forEach { it.destroy() }
        super.onDestroy()
    }

    // ---------------- UI ----------------

    private fun buildUi(): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.rgb(32, 33, 36)) }

        // Tab strip: real, always-visible tabs
        val strip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tabScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        tabRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tabScroll.addView(tabRow)
        strip.addView(tabScroll, LinearLayout.LayoutParams(0, dp(38), 1f))
        strip.addView(smallButton("+") { newTab(home, newSession = false) })
        strip.addView(smallButton("+🔒") { newTab(home, newSession = true) }) // new login session
        root.addView(strip, LinearLayout.LayoutParams(MATCH_PARENT, dp(38)))

        // Address bar
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        urlBar = EditText(this).apply {
            setSingleLine(); inputType = InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO; setTextColor(Color.WHITE); textSize = 14f
            setSelectAllOnFocus(true)
            setOnEditorActionListener { _, a, e ->
                if (a == EditorInfo.IME_ACTION_GO || e?.keyCode == KeyEvent.KEYCODE_ENTER) { go(text.toString()); true } else false
            }
        }
        backBtn = smallButton("‹") { if (tab()?.goBack() != true) notice("No earlier page in this tab") }
        fwdBtn = smallButton("›") { val t = tab(); if (t?.canGoForward() == true) t.goForward() else notice("Nothing to go forward to") }
        bar.addView(backBtn); bar.addView(fwdBtn)
        bar.addView(urlBar, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        bar.addView(smallButton("</>") { tab()?.let { showSources(it) } }.apply { textSize = 13f })
        bar.addView(smallButton("⟳") { tab()?.reload(hard = false) })
        val menuBtn = smallButton("⋮") {}
        menuBtn.setOnClickListener { showMenu(it) }
        bar.addView(menuBtn)
        root.addView(bar)

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; visibility = View.INVISIBLE }
        root.addView(progressBar, LinearLayout.LayoutParams(MATCH_PARENT, dp(3)))

        // Find bar
        findBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE }
        findField = EditText(this).apply {
            setSingleLine(); hint = "Find in page"; setTextColor(Color.WHITE); setHintTextColor(Color.GRAY); textSize = 14f
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(s: android.text.Editable?) { tab()?.find(s.toString()) }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
            setOnEditorActionListener { _, _, _ -> tab()?.findNext(true); true }
        }
        findCount = TextView(this).apply { setTextColor(Color.LTGRAY); textSize = 12f; setPadding(dp(6), 0, dp(6), 0) }
        findBar.addView(findField, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        findBar.addView(findCount)
        findBar.addView(smallButton("▲") { tab()?.findNext(false) })
        findBar.addView(smallButton("▼") { tab()?.findNext(true) })
        findBar.addView(smallButton("✕") { hideFind() })
        root.addView(findBar, LinearLayout.LayoutParams(MATCH_PARENT, dp(44)))

        frame = MonitorFrame(this)
        root.addView(frame, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        applySystemInsets(root)
        return root
    }

    private fun smallButton(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label; setTextColor(Color.WHITE); textSize = 16f; gravity = Gravity.CENTER
        setPadding(dp(10), 0, dp(10), 0); minWidth = dp(38)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT)
    }

    private fun renderTabs() {
        tabRow.removeAllViews()
        tabs.forEachIndexed { i, t ->
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), 0, dp(4), 0)
                setBackgroundColor(if (i == current) Color.rgb(60, 64, 67) else Color.rgb(41, 42, 45))
                setOnClickListener { switchTo(i) }
            }
            val badge = (if (t.engine == Engine.GECKO) "🦊 " else "") +
                (if (t.screen != FakeScreen.OFF) "🖥 " else "") +
                (if (McpServer.controlledTabId == t.id) "🤖 " else "") + "[${t.session}] "
            chip.addView(TextView(this).apply {
                text = badge + t.title; setTextColor(Color.WHITE); textSize = 12f
                maxWidth = dp(150); setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END
            })
            chip.addView(TextView(this).apply {
                text = " ✕ "; setTextColor(Color.LTGRAY); textSize = 13f
                setOnClickListener { closeTab(t) }
            })
            tabRow.addView(chip, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT).apply { marginEnd = dp(2) })
        }
        tabRow.post { tabRow.getChildAt(current)?.let { tabScroll.requestChildFocus(tabRow, it) } }
    }

    // ---------------- Tabs ----------------

    fun tab() = tabs.getOrNull(current)

    private fun makeTab(engine: Engine, session: String): BrowserTab {
        val id = "t${nextTabId++}"
        return when (engine) {
            Engine.BLINK -> BlinkTab(this, id, session)
            Engine.GECKO -> GeckoTab(this, id, session)
        }
    }

    override fun onTabChanged(tab: BrowserTab) {
        if (tab === tab()) {
            if (!urlBar.hasFocus()) urlBar.setText(tab.url)
            progressBar.progress = tab.progress
            progressBar.visibility = if (tab.progress in 1..99) View.VISIBLE else View.INVISIBLE
            backBtn.alpha = if (tab.canGoBack()) 1f else 0.35f
            fwdBtn.alpha = if (tab.canGoForward()) 1f else 0.35f
        }
        renderTabs()
    }

    /** Open a tab. [session] null = same login as the current tab (or new if none). */
    fun newTab(url: String?, newSession: Boolean, engine: Engine? = null, session: String? = null): BrowserTab {
        val s = session ?: if (newSession || tabs.isEmpty()) "${nextSession++}" else tab()!!.session
        val prev = tab()
        val t = makeTab(engine ?: prev?.engine ?: Engine.BLINK, s)
        if (prev != null) { t.personality = prev.personality; t.screen = prev.screen; t.scrolled = prev.scrolled }
        tabs.add(t); switchTo(tabs.lastIndex)
        t.applySettings()
        if (url != null) t.load(url)
        return t
    }

    override fun openPopup(from: BrowserTab): BlinkTab {
        val t = BlinkTab(this, "t${nextTabId++}", from.session)
        t.personality = from.personality; t.screen = from.screen; t.scrolled = from.scrolled
        t.applySettings()
        tabs.add(current + 1, t); switchTo(current + 1)
        return t
    }

    fun switchTo(i: Int) {
        if (i !in tabs.indices) return
        current = i
        frame.removeAllViews()
        val t = tabs[i]
        frame.screen = t.screen; frame.fill = t.scrolled
        (t.view.parent as? android.view.ViewGroup)?.removeView(t.view)
        frame.addView(t.view)
        urlBar.setText(t.url)
        onTabChanged(t)
        updateFrameWidth()
    }

    override fun closeTab(tab: BrowserTab) {
        val i = tabs.indexOf(tab); if (i < 0) return
        tabs.removeAt(i)
        frame.removeView(tab.view); tab.destroy()
        if (tabs.isEmpty()) { newTab(home, newSession = true); return }
        current = -1
        switchTo(minOf(i, tabs.lastIndex))
    }

    /** Swap the engine under the current tab, keeping its login session, URL and settings. */
    private fun switchEngine(p: Personality) {
        val old = tab() ?: return
        old.personality = p
        if (old.engine == p.engine) { old.applySettings(); renderTabs(); return }
        val t = makeTab(p.engine, old.session)
        t.personality = p; t.screen = old.screen; t.scrolled = old.scrolled
        tabs[current] = t
        frame.removeView(old.view); old.destroy()
        switchTo(current)
        t.applySettings(); t.load(old.url.ifEmpty { home })
        toast("Engine: ${p.engine}. Logins don't carry across engines.")
    }

    private fun setScreen(s: FakeScreen) {
        val t = tab() ?: return
        // A desktop screen with a phone user agent gets you mobile pages, so pick the matching desktop personality.
        if (s != FakeScreen.OFF && !t.personality.isDesktop) {
            t.personality = if (t.engine == Engine.GECKO) Personality.FIREFOX else Personality.CHROME
        }
        t.screen = s
        frame.screen = s
        updateFrameWidth()
        t.applySettings()
        renderTabs()
    }

    private fun setScrolled(on: Boolean) {
        val t = tab() ?: return
        t.scrolled = on; frame.fill = on
        updateFrameWidth(); t.applySettings()
    }

    private fun updateFrameWidth() = frame.post {
        val child = frame.getChildAt(0) ?: return@post
        (tab() as? BlinkTab)?.frameCssWidth = (child.width / density).roundToInt().coerceAtLeast(1)
    }

    private fun go(input: String) {
        val s = input.trim()
        if (s.startsWith("view-source:", ignoreCase = true)) {
            urlBar.clearFocus(); hideKeyboard(urlBar)
            tab()?.let { viewSource(it, s.substring("view-source:".length).trim()) }; return
        }
        val url = when {
            s.matches(Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:.*")) && !s.contains(' ') -> s
            s.contains('.') && !s.contains(' ') -> "https://$s"
            s.startsWith("localhost") -> "http://$s"
            else -> "https://duckduckgo.com/?q=" + Uri.encode(s)
        }
        tab()?.load(url)
        urlBar.clearFocus()
        hideKeyboard(urlBar)
    }

    private fun hideKeyboard(v: View) =
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)

    private fun toast(s: String) = this.notice(s)

    // ---------------- Find ----------------

    private fun showFind() {
        findBar.visibility = View.VISIBLE; findField.requestFocus(); findField.selectAll()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(findField, 0)
    }
    private fun hideFind() { findBar.visibility = View.GONE; tab()?.clearFind(); hideKeyboard(findField) }
    override fun onFindResult(active: Int, total: Int) { findCount.text = if (total == 0) "0/0" else "$active/$total" }

    // ---------------- Menu ----------------

    private fun showMenu(anchor: View) {
        val t = tab() ?: return
        val pm = PopupMenu(this, anchor)
        val m = pm.menu
        m.add("New tab (same login)").setOnMenuItemClickListener { newTab(home, false); true }
        m.add("New tab (separate login)").setOnMenuItemClickListener { newTab(home, true); true }
        m.add("New blank page (paste code)").setOnMenuItemClickListener { openBlankEditor(); true }
        m.add("Hard reload (skip cache, stay logged in)").setOnMenuItemClickListener { t.reload(hard = true); true }
        m.add("Find in page").setOnMenuItemClickListener { showFind(); true }

        val eng = m.addSubMenu("Engine / browser: ${t.personality.label}")
        Personality.entries.forEach { p ->
            eng.add(p.label + if (p.engine == Engine.GECKO) "  (Gecko)" else "  (Blink)")
                .setCheckable(true).setChecked(p == t.personality)
                .setOnMenuItemClickListener { switchEngine(p); true }
        }

        val scr = m.addSubMenu("Fake screen: ${if (t.screen == FakeScreen.OFF) "off" else t.screen.name}")
        FakeScreen.PRESETS.forEach { s ->
            scr.add(s.toString()).setCheckable(true).setChecked(s == t.screen)
                .setOnMenuItemClickListener { setScreen(s); true }
        }
        scr.add("Custom…").setOnMenuItemClickListener { customScreenDialog(); true }
        scr.add("Scaled (fit whole screen)").setCheckable(true).setChecked(!t.scrolled)
            .setOnMenuItemClickListener { setScrolled(false); true }
        scr.add("Scrolled (100%, pan around)").setCheckable(true).setChecked(t.scrolled)
            .setOnMenuItemClickListener { setScrolled(true); true }

        if (t is BlinkTab) m.add("Precise mode (experimental)").setCheckable(true).setChecked(t.precise)
            .setOnMenuItemClickListener { t.precise = !t.precise; t.applySettings(); true }

        val dev = m.addSubMenu("Developer")
        dev.add("View / edit source").setOnMenuItemClickListener { showSources(t); true }
        dev.add("Inspect element (Eruda)").setOnMenuItemClickListener { t.toggleInspector((frame.width / density).roundToInt()); true }
        dev.add("Pick element → playground").setOnMenuItemClickListener { t.startPicker(); true }
        dev.add("Playground").setOnMenuItemClickListener { openPlayground(null); true }
        dev.add("Toolbox (JSON, Base64, JWT, regex, HTTP…)").setOnMenuItemClickListener { startActivity(Intent(this, ToolboxActivity::class.java)); true }
        dev.add("SQL Editor").setOnMenuItemClickListener { startActivity(Intent(this, SqlEditorActivity::class.java)); true }
        dev.add("Projects (local PHP + MySQL)").setOnMenuItemClickListener { startActivity(Intent(this, ProjectsActivity::class.java)); true }
        dev.add("Scratchpad").setOnMenuItemClickListener { openScratchpad(); true }

        m.add("Print").setOnMenuItemClickListener { t.print(); true }
        m.add("Save page").setOnMenuItemClickListener { t.save(); true }

        val open = m.addSubMenu("Open in installed browser")
        installedBrowsers().forEach { (label, pkg) ->
            open.add(label).setOnMenuItemClickListener { openIn(pkg, t.url); true }
        }
        m.add("Claude connector…").setOnMenuItemClickListener { McpSettings.show(this); true }
        m.add("Help & guide").setOnMenuItemClickListener { startActivity(Intent(this, HelpActivity::class.java)); true }
        pm.show()
    }

    private fun customScreenDialog() {
        val w = EditText(this).apply { hint = "Panel width px (2560)"; inputType = InputType.TYPE_CLASS_NUMBER }
        val h = EditText(this).apply { hint = "Panel height px (1440)"; inputType = InputType.TYPE_CLASS_NUMBER }
        val sc = EditText(this).apply { hint = "OS scaling (1.0, 1.25, 1.5, 2)"; inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0); addView(w); addView(h); addView(sc) }
        AlertDialog.Builder(this).setTitle("Custom screen").setView(box)
            .setPositiveButton("Apply") { _, _ ->
                val pw = w.text.toString().toIntOrNull() ?: 2560
                val ph = h.text.toString().toIntOrNull() ?: 1440
                val s = sc.text.toString().toDoubleOrNull() ?: 1.0
                setScreen(FakeScreen("Custom ${pw}×$ph", pw, ph, s))
            }.setNegativeButton("Cancel", null).show()
    }

    // ---------------- Keyboard (Bluetooth/USB keyboards) ----------------

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.action == KeyEvent.ACTION_DOWN) {
            val t = tab()
            if (e.isCtrlPressed) when (e.keyCode) {
                KeyEvent.KEYCODE_T -> { newTab(home, e.isShiftPressed); return true }
                KeyEvent.KEYCODE_W -> { t?.let { closeTab(it) }; return true }
                KeyEvent.KEYCODE_L -> { urlBar.requestFocus(); urlBar.selectAll(); return true }
                KeyEvent.KEYCODE_R -> { t?.reload(e.isShiftPressed); return true }
                KeyEvent.KEYCODE_F -> { showFind(); return true }
                KeyEvent.KEYCODE_U -> { t?.let { showSources(it) }; return true }
                KeyEvent.KEYCODE_P -> { t?.print(); return true }
                KeyEvent.KEYCODE_S -> { t?.save(); return true }
                KeyEvent.KEYCODE_TAB -> { if (tabs.isNotEmpty()) switchTo((current + if (e.isShiftPressed) tabs.size - 1 else 1) % tabs.size); return true }
                in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9 -> { switchTo(if (e.keyCode == KeyEvent.KEYCODE_9) tabs.lastIndex else e.keyCode - KeyEvent.KEYCODE_1); return true }
            }
            if (e.isAltPressed && e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) { t?.goBack(); return true }
            if (e.isAltPressed && e.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) { t?.goForward(); return true }
            if (e.keyCode == KeyEvent.KEYCODE_F5) { t?.reload(e.isCtrlPressed); return true }
            if (e.keyCode == KeyEvent.KEYCODE_F12) { t?.toggleInspector((frame.width / density).roundToInt()); return true }
        }
        return super.dispatchKeyEvent(e)
    }

    // ---------------- Uploads & downloads ----------------

    private var pendingFiles: ((Array<Uri>?) -> Unit)? = null
    private val pickOne = registerForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        pendingFiles?.invoke(u?.let { arrayOf(it) }); pendingFiles = null
    }
    private val pickMany = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { list ->
        pendingFiles?.invoke(list.takeIf { it.isNotEmpty() }?.toTypedArray()); pendingFiles = null
    }

    override fun pickFiles(accept: Array<String>, multiple: Boolean, cb: (Array<Uri>?) -> Unit) {
        pendingFiles?.invoke(null)
        pendingFiles = cb
        val mimes = accept.flatMap { it.split(',') }.map { it.trim() }.filter { it.isNotEmpty() }.map { a ->
            if (a.startsWith(".")) MimeTypeMap.getSingleton().getMimeTypeFromExtension(a.drop(1)) ?: "*/*" else a
        }.ifEmpty { listOf("*/*") }.distinct().toTypedArray()
        try { if (multiple) pickMany.launch(mimes) else pickOne.launch(mimes) }
        catch (e: Exception) { pendingFiles = null; cb(null) }
    }

    override fun download(url: String, userAgent: String, contentDisposition: String?, mime: String?, cookies: String?, referer: String) {
        val name = URLUtil.guessFileName(url, contentDisposition, mime)
        when {
            url.startsWith("data:") -> {
                val data = url.substringAfter(',')
                val bytes = if (url.substringBefore(',').endsWith(";base64")) Base64.decode(data, Base64.DEFAULT) else Uri.decode(data).toByteArray()
                val f = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), name); f.writeBytes(bytes)
                toast("Saved ${f.name} to app downloads")
            }
            url.startsWith("blob:") -> toast("This site builds its file in the page (blob:). Not supported yet.")
            else -> {
                val req = DownloadManager.Request(Uri.parse(url)).apply {
                    if (mime != null) setMimeType(mime)
                    addRequestHeader("User-Agent", userAgent)
                    if (!cookies.isNullOrEmpty()) addRequestHeader("Cookie", cookies)
                    if (referer.isNotEmpty()) addRequestHeader("Referer", referer)
                    setTitle(name)
                    setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
                }
                (getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
                toast("Downloading $name")
            }
        }
    }

    // ---------------- Long-press menu ----------------

    override fun showLinkMenu(tab: BrowserTab, linkUrl: String?, imageUrl: String?) {
        val items = mutableListOf<Pair<String, () -> Unit>>()
        if (linkUrl != null) {
            items += "Open in new tab" to { newTab(linkUrl, false); Unit }
            items += "Open in new tab (separate login)" to { newTab(linkUrl, true); Unit }
            items += "Open in background tab" to { val cur = current; newTab(linkUrl, false); switchTo(cur) }
            items += "Copy link" to { copySmall(linkUrl) }
            items += "Share link" to { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, linkUrl), null)) }
        }
        if (imageUrl != null) {
            items += "Open image in new tab" to { newTab(imageUrl, false); Unit }
            items += "Download image" to { download(imageUrl, (tab as? BlinkTab)?.web?.settings?.userAgentString ?: "", null, null, null, tab.url) }
            items += "Copy image address" to { copySmall(imageUrl) }
        }
        items += "Pick element → playground" to { tab.startPicker() }
        AlertDialog.Builder(this).setTitle((linkUrl ?: imageUrl ?: "").take(100))
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }.show()
    }

    private fun copySmall(s: String) {
        (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("link", s))
        toast("Copied")
    }

    // ---------------- Source viewer / editor ----------------

    private fun showSources(t: BrowserTab) {
        if (t.url.isBlank() || t.url == "about:blank") { notice("Open a page first, or use ⋮ → New blank page"); return }
        var answered = false
        val fallback = Runnable { if (!answered) { answered = true; sourcesDialog(t, emptyList()) } }
        frame.postDelayed(fallback, 4000) // engines that never answer still get the list
        try {
            t.getSources { list -> if (!answered) { answered = true; frame.removeCallbacks(fallback); sourcesDialog(t, list) } }
        } catch (e: Exception) { answered = true; sourcesDialog(t, emptyList()) }
    }

    private fun sourcesDialog(t: BrowserTab, captured: List<SourceEntry>) {
        val served = SourceEntry(t.url, "text/html (page as served: downloaded again with this tab's cookies)", 0, "", raw = false, fetchUrl = t.url)
        val list = listOf(served) + captured
        run {
            val labels = list.map { e ->
                when {
                    e.fetchUrl != null -> "📄 Page as served (HTML from the server, with your login)\n${e.url.take(120)}"
                    e.raw -> "[RAW ${e.status}] ${e.mime}\n${e.url.take(120)}  (${e.body.length / 1024} KB)"
                    else -> "🌳 Live page now (after scripts ran)\n${e.url.take(120)}  (${e.body.length / 1024} KB)"
                }
            }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle(if (list.any { it.raw }) "Page source · everything loaded this session" else "Page source")
                .setItems(labels) { _, i -> openEditor(list[i], t) }
                .setNegativeButton("Close", null).show()
        }
    }

    private val http by lazy { okhttp3.OkHttpClient.Builder().followRedirects(true).build() }

    /** Download [url] the way the tab would (its user agent and cookies) and open the response in the editor. */
    private fun fetchSource(url: String, t: BrowserTab, then: (SourceEntry) -> Unit) {
        notice("Downloading source…")
        kotlin.concurrent.thread {
            val entry = try {
                val req = okhttp3.Request.Builder().url(url)
                t.userAgent?.let { req.header("User-Agent", it) }
                t.cookieHeader(url)?.takeIf { it.isNotBlank() }?.let { req.header("Cookie", it) }
                http.newCall(req.build()).execute().use { r ->
                    SourceEntry(r.request.url.toString(), r.header("Content-Type") ?: "text/html", r.code,
                        r.body?.string() ?: "", raw = true)
                }
            } catch (e: Exception) { runOnUiThread { notice("Couldn't download the source: ${e.message}", true) }; return@thread }
            runOnUiThread { then(entry) }
        }
    }

    override fun viewSource(tab: BrowserTab, url: String) {
        if (url.isBlank()) return
        val target = if (Regex("^[a-z]+://", RegexOption.IGNORE_CASE).containsMatchIn(url)) url else "https://$url"
        fetchSource(target, tab) { openEditor(it, tab) }
    }

    private fun openEditor(e: SourceEntry, t: BrowserTab) {
        if (e.fetchUrl != null) { fetchSource(e.fetchUrl, t) { openEditor(it, t) }; return }
        val id = TextStore.put(TextStore.Doc(e.url.substringAfterLast('/').ifBlank { e.url }, e.body, e.url, e.mime, t.id, e.raw))
        startActivity(Intent(this, EditorActivity::class.java).putExtra(EditorActivity.EXTRA_DOC, id))
    }

    private fun openBlankEditor() {
        val id = TextStore.put(TextStore.Doc("Blank page", "", mode = TextStore.Mode.BLANK))
        startActivity(Intent(this, EditorActivity::class.java).putExtra(EditorActivity.EXTRA_DOC, id))
    }

    private fun openScratchpad() {
        val id = TextStore.put(TextStore.Doc("Scratchpad", TextStore.scratchpad, mode = TextStore.Mode.FILE))
        startActivity(Intent(this, EditorActivity::class.java).putExtra(EditorActivity.EXTRA_DOC, id))
    }

    private fun openPlayground(pickedDocId: String?) {
        val i = Intent(this, PlaygroundActivity::class.java)
        if (pickedDocId != null) i.putExtra(EditorActivity.EXTRA_DOC, pickedDocId)
        startActivity(i)
    }

    override fun onElementPicked(html: String, css: String, pageUrl: String) {
        val id = TextStore.put(TextStore.Doc("Picked element", html, pageUrl, mode = TextStore.Mode.PICKED, css = css))
        openPlayground(id)
    }

    /** Requests from the editor / playground. */
    private fun onEditorAction(docId: String, action: String, text: String, cb: (String) -> Unit) {
        val doc = TextStore.get(docId)
        val t = tabs.firstOrNull { it.id == doc?.tabId } ?: tab()
        // Blank pages may carry a pretend base URL: <!--fm-base:https://…-->
        val base = Regex("^<!--fm-base:(.*?)-->\\n").find(text)
        val body = if (base != null) text.substring(base.range.last + 1) else text
        val baseUrl = base?.groupValues?.get(1) ?: doc?.url.orEmpty()
        when (action) {
            "live" -> t?.applyLive(SourceEntry(doc?.url.orEmpty(), doc?.mime.orEmpty(), 0, "", doc?.raw == true), body, cb)
            "override", "unoverride" -> {
                val bt = t as? BlinkTab
                val ok = bt?.setOverride(doc?.url.orEmpty(), doc?.mime.orEmpty(), if (action == "override") body else null) == true
                cb(if (!ok) "Pinning needs Precise mode on that tab" else if (action == "override") "Pinned: reloads now get your version" else "Unpinned")
            }
            "preview" -> { t?.preview(body, baseUrl); t?.let { switchTo(tabs.indexOf(it)) } }
            "newtab" -> { val nt = newTab(null, newSession = false, engine = Engine.BLINK); nt.preview(body, baseUrl) }
            "reloadsite" -> {
                val site = tabs.firstOrNull { it.url.startsWith("http://127.0.0.1:${DevServer.WEB_PORT}") }
                if (site != null) { site.reload(hard = true); cb("Reloaded") } else cb("Saved (no site tab open)")
            }
            "playground" -> openPlayground(TextStore.put(TextStore.Doc("From editor", body, baseUrl, mode = TextStore.Mode.PICKED)))
        }
    }

    // ---------------- Hand off to a real installed browser ----------------

    private fun installedBrowsers(): List<Pair<String, String>> {
        val probe = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE)
        return packageManager.queryIntentActivities(probe, PackageManager.MATCH_ALL)
            .map { it.loadLabel(packageManager).toString() to it.activityInfo.packageName }
            .filter { it.second != packageName }.distinctBy { it.second }.sortedBy { it.first }
    }

    private fun openIn(pkg: String, url: String) {
        val uri = Uri.parse(url.ifEmpty { home })
        try {
            CustomTabsIntent.Builder().build().apply { intent.setPackage(pkg) }.launchUrl(this, uri)
        } catch (e: Exception) {
            startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage(pkg))
        }
    }

    // ---------------- Tab restore ----------------

    private fun saveTabs() {
        val arr = JSONArray()
        tabs.filter { it.url.startsWith("http") }.forEach { t ->
            arr.put(JSONObject().put("url", t.url).put("title", t.title).put("session", t.session)
                .put("engine", t.engine.name).put("personality", t.personality.name)
                .put("screen", JSONObject().put("name", t.screen.name).put("w", t.screen.physicalW)
                    .put("h", t.screen.physicalH).put("scale", t.screen.osScale).put("taskbar", t.screen.taskbarCss))
                .put("scrolled", t.scrolled).put("precise", (t as? BlinkTab)?.precise == true)
                .put("current", t === tab()))
        }
        getSharedPreferences("tabs", MODE_PRIVATE).edit()
            .putString("tabs", arr.toString()).putInt("nextSession", nextSession).apply()
    }

    private fun restoreTabs(): Boolean {
        val prefs = getSharedPreferences("tabs", MODE_PRIVATE)
        val arr = try { JSONArray(prefs.getString("tabs", "[]")) } catch (e: Exception) { JSONArray() }
        if (arr.length() == 0) return false
        nextSession = prefs.getInt("nextSession", 1)
        var cur = 0
        for (i in 0 until arr.length()) {
            val j = arr.getJSONObject(i)
            val engine = runCatching { Engine.valueOf(j.getString("engine")) }.getOrDefault(Engine.BLINK)
            val t = makeTab(engine, j.getString("session"))
            t.personality = runCatching { Personality.valueOf(j.getString("personality")) }.getOrDefault(Personality.PHONE)
            j.optJSONObject("screen")?.let { s ->
                val w = s.optInt("w")
                t.screen = if (w == 0) FakeScreen.OFF else
                    FakeScreen(s.optString("name"), w, s.optInt("h"), s.optDouble("scale", 1.0), s.optInt("taskbar", 48))
            }
            t.scrolled = j.optBoolean("scrolled")
            (t as? BlinkTab)?.precise = j.optBoolean("precise")
            tabs.add(t)
            t.applySettings(); t.load(j.getString("url"))
            if (j.optBoolean("current")) cur = i
            j.getString("session").toIntOrNull()?.let { if (it >= nextSession) nextSession = it + 1 }
        }
        switchTo(cur)
        return true
    }

    companion object {
        /** The running browser, for the Claude connector service. */
        @Volatile var instance: MainActivity? = null
    }
}
