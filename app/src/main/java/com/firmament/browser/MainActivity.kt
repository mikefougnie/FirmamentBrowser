package com.firmament.browser

import android.graphics.drawable.GradientDrawable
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

/** The first-run welcome tour (assets/welcome/index.html). */
private const val WELCOME_URL = "https://appassets.androidplatform.net/assets/welcome/index.html"

class MainActivity : AppCompatActivity(), TabHost {
    override val activity get() = this

    val tabs = mutableListOf<BrowserTab>()
    var current = -1; private set
    private var nextTabId = 1
    private var nextSession = 1
    private val home get() = Settings.home(this)
    private lateinit var menuBtn: View
    private val stripFill = android.graphics.drawable.ColorDrawable(0)
    private val statusFill = android.graphics.drawable.ColorDrawable(0)
    private val newTabBtns = mutableListOf<LinearLayout>()
    private var shownStripColor = 0
    private val pal get() = Breeze.pal(this)

    private lateinit var tabRow: LinearLayout
    private lateinit var tabScroll: HorizontalScrollView
    /** The open tab the strip last brought into view. */
    private var revealedTab: Any? = null
    private lateinit var urlBar: EditText
    private var backBtn: TextView? = null
    private var fwdBtn: TextView? = null
    private lateinit var lockIcon: TextView
    private lateinit var starIcon: TextView
    private lateinit var keyIcon: TextView
    private var loadFill: android.graphics.drawable.ClipDrawable? = null
    private var loadTint: android.graphics.drawable.GradientDrawable? = null
    private val uiHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val busyTimers = HashMap<String, Runnable>()
    private var loadAnim: android.animation.ValueAnimator? = null
    private var shownProgress = 100
    /** The pane showing the current tab (with split screen, one of [paneA] / [paneB]). */
    private lateinit var frame: MonitorFrame
    private lateinit var paneA: MonitorFrame
    private lateinit var paneB: MonitorFrame
    private lateinit var splitBox: LinearLayout
    private lateinit var splitDivider: FrameLayout
    private lateinit var splitTabs: SplitTabsView
    private lateinit var splitGroupA: LinearLayout
    private lateinit var splitGroupB: LinearLayout
    private lateinit var splitGrip: TextView
    private lateinit var splitMinA: TextView
    private lateinit var splitMaxA: TextView
    private lateinit var splitMinB: TextView
    private lateinit var splitMaxB: TextView
    /** Where the divider sits: the first pane's share of the room, 0.12–0.88. */
    private var splitRatio = 0.5f
    /** 0: both panes; 1: the first (top/left) pane is minimized; 2: the second. */
    private var splitMin = 0
    /** With split screen on: the tab in the other pane. */
    private var splitOther: BrowserTab? = null
    private val otherPane get() = if (frame === paneA) paneB else paneA
    /** Small pictures of tabs for the tab overview, taken when you leave a tab. */
    private val thumbs = HashMap<String, android.graphics.Bitmap>()
    private lateinit var findBar: LinearLayout
    private lateinit var findField: EditText
    private lateinit var findCount: TextView
    private val density get() = resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).roundToInt()

    // ---------------- lifecycle ----------------

    override fun onCreate(savedInstanceState: Bundle?) {
        CrashLog.install(this); Blocker.init(this)
        BenchFlags.clear(this) // a benchmark run that was cut short must not leave features off
        Breeze.applyNightMode(this)
        super.onCreate(savedInstanceState)
        Premium.init(application)
        // Someone who picked an icon earlier keeps it: make sure only that launcher entry is on.
        getSharedPreferences("prefs", MODE_PRIVATE).getString("appIcon", null)?.let { saved ->
            val want = appIconColor()
            if (saved == "orbit") getSharedPreferences("prefs", MODE_PRIVATE).edit().putString("appIcon", want).apply()
            // Each launcher alias check is a system call, so this runs off the main thread.
            Thread {
                ICON_KEYS.forEach { key ->
                    val cn = android.content.ComponentName(this, aliasOf(key))
                    val st = if (key == want) android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED else android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                    runCatching { if (packageManager.getComponentEnabledSetting(cn) != st) packageManager.setComponentEnabledSetting(cn, st, android.content.pm.PackageManager.DONT_KILL_APP) }
                }
            }.start()
        }
        instance = this
        TextStore.init(this)
        DevServer.init(this)
        Mail.init(this)
        runCatching { MailWatch.schedule(this) }
        runCatching { QeholiaWatch.schedule(this) }
        Bookmarks.init(this)
        History.init(this)
        runCatching { Passwords.init(this) }
        Passwords.offerToSave = getSharedPreferences("prefs", MODE_PRIVATE).getBoolean("offerPasswords", true)
        setupAero()
        setContentView(buildUi())
        window.decorView.post { if (urlBar.hasFocus()) urlBar.clearFocus() }
        window.decorView.post { CrashLog.offer(this) }
        if (savedInstanceState == null) window.decorView.postDelayed({ Support.maybeAsk(this) }, 3500)
        Breeze.systemBars(this); shownStripColor = 0; applyStripColor()
        onBackPressedDispatcher.addCallback(this) {
            when {
                lockView != null -> {}
                ctxPopup != null -> { val b = ctxOnBack; ctxPopup?.dismiss(); ctxPopup = null; ctxOnBack = null; b?.invoke() }
                customView != null -> hideCustomView()
                fullscreen -> setFullscreen(false)
                findBar.visibility == View.VISIBLE -> hideFind()
                tab()?.let { tools[it.id] } != null -> { val t = tab()!!; tools[t.id]!!.back { handled -> if (!handled) closeTool(t) } }
                tab()?.goBack() == true -> {}
                // Like Vivaldi and Chrome: a tab a page opened goes back to the page that opened it;
                // otherwise the app steps aside (its tabs stay as they are) instead of quitting.
                tab()?.openerId?.let { o -> tabs.indexOfFirst { it.id == o } }?.takeIf { it >= 0 } != null -> {
                    val t = tab()!!; val o = tabs.first { it.id == t.openerId }; closeTab(t); switchTo(tabs.indexOf(o))
                }
                else -> tab()?.let { closeTab(it) } ?: moveTaskToBack(true)
            }
        }
        EditorBus.handler = ::onEditorAction
        val restored = restoreTabs()
        val fileIn = intent?.data?.takeIf { it.scheme == "content" || it.scheme == "file" }
        val incoming = if (fileIn != null) null else intent?.dataString?.let(::safeIncoming)
        // First run: a fresh install (no saved tabs, nothing opened from outside) gets the welcome tour once.
        val prefs = getSharedPreferences("prefs", MODE_PRIVATE)
        val firstRun = !prefs.getBoolean("welcomed", false) && !restored && incoming == null
        prefs.edit().putBoolean("welcomed", true).apply()
        when {
            fileIn != null -> openIncomingFile(fileIn)
            incoming != null -> newTab(incoming, newSession = false)
            firstRun -> newTab(WELCOME_URL, false, Engine.BLINK)
            !restored -> newTab(home, newSession = false)
        }
        intent?.getStringExtra("openTool")?.let { openTool(it, intent.getStringExtra("topic"), intent.getBundleExtra("toolExtras")) }
        // Tool tabs restored from last time can come up blank (their page starts before the app is ready), so
        // they load once more after startup has settled. The Email client in particular.
        window.decorView.postDelayed({ tabs.filter { tools[it.id] != null }.forEach { it.reload(false) } }, 700)
    }

    /** A .sql file or a web page opened from another app (Files, Downloads, a mail attachment). */
    private fun openIncomingFile(uri: android.net.Uri) {
        val name = runCatching {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        val ext = name.substringAfterLast('.', "").lowercase()
        val text = runCatching { contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull()
        if (text == null) { notice("Couldn't open $name", true); return }
        when (ext) {
            "sql" -> { PendingFile.text = text; openTool("sql") }
            "html", "htm", "xhtml", "svg" -> {
                newTab("about:blank", false, Engine.BLINK)
                (tab() as? BlinkTab)?.web?.loadDataWithBaseURL("https://local.firmament.invalid/", text,
                    if (ext == "svg") "image/svg+xml" else "text/html", "utf-8", null)
            }
            else -> notice("Firmament opens .sql files and web pages", true)
        }
    }

    /** Links other apps hand us: web pages only (no javascript:, file:, content: or app pages). */
    private fun safeIncoming(u: String): String? {
        val scheme = u.substringBefore(':', "").lowercase()
        return if (scheme == "http" || scheme == "https") u else null
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.data?.takeIf { it.scheme == "content" || it.scheme == "file" }?.let { openIncomingFile(it); return }
        // A website notification was tapped: go to its tab and tell the page.
        if (intent.action == Notifier.ACTION_CLICK) {
            val nid = intent.getIntExtra("nid", 0)
            Notifier.gecko.remove(nid)?.let { runCatching { it.click() } }
            Notifier.sent.remove(nid)?.let { (tabId, pageId) ->
                val i = tabs.indexOfFirst { it.id == tabId }
                if (i >= 0) { switchTo(i); if (pageId.isNotEmpty()) tabs[i].evaluate("window.__fmNotifyClick&&__fmNotifyClick(${JSONObject.quote(pageId)})") {} }
            }
            return
        }
        intent.getStringExtra("openTool")?.let { openTool(it, intent.getStringExtra("topic"), intent.getBundleExtra("toolExtras")); return }
        intent.dataString?.let(::safeIncoming)?.let { newTab(it, newSession = false) }
    }

    override fun onPause() { isResumedNow = false; flushCookies(); frameHandler.removeCallbacks(mailTick); tab()?.let { tools[it.id] }?.onHidden(); super.onPause(); saveTabs(); History.save() }
    override fun onResume() { super.onResume(); isResumedNow = true; tab()?.let { tools[it.id] }?.onShown(); frameHandler.removeCallbacks(mailTick); frameHandler.post(mailTick); tab()?.let { if (Notifier.unseen.remove(it.id) != null) renderTabs() }; Extensions.top = this; (tab() as? GeckoTab)?.resumed(); (splitOther as? GeckoTab)?.resumed(); Playback.stop(this); fillOtp(); tabs.forEach { (it as? BlinkTab)?.pollNow() } }
    override fun onStart() {
        super.onStart()
        // A PIN lock shows on a cold start, and again after the app has been away for the chosen time.
        if (AppLock.shouldLock(this)) window.decorView.post { showLock() }
        // Check in with the account: a remote lock or PIN reset takes effect here.
        kotlin.concurrent.thread {
            runCatching { FirmSync.remote(this) }
            runOnUiThread {
                if (lockView == null && AppLock.hasPin(this) && AppLock.pendingLock(this)) showLock()
                if (AppLock.takePendingPinSetup(this)) AppLock.setPinDialog(this) {}
            }
        }
    }
    override fun onStop() { super.onStop(); AppLock.markBackground() }

    /** The PIN lock on top of everything. Removed when the PIN is right. */
    private var lockView: View? = null
    private fun showLock() {
        if (lockView != null) return
        val root = findViewById<android.widget.FrameLayout>(android.R.id.content)
        val v = AppLock.lockView(this) { lockView?.let { root.removeView(it) }; lockView = null; AppLock.clearPendingLock(this) }
        lockView = v
        root.addView(v, android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.MATCH_PARENT))
    }

    /** Settings › Security › PIN lock: set, change, remove, or how long the app can be away before it locks. */
    private fun pinMenu() {
        if (!AppLock.hasPin(this)) { AppLock.setPinDialog(this) {}; return }
        val items = arrayOf("Change PIN", "Remove PIN", "Lock after…")
        android.app.AlertDialog.Builder(this).setTitle("PIN lock").setItems(items) { _, i ->
            when (i) {
                0 -> AppLock.askPin(this, "Change PIN") { AppLock.setPinDialog(this) {} }
                1 -> AppLock.askPin(this, "Remove PIN") { AppLock.clear(this); notice("PIN lock off") }
                else -> AppLock.timeoutDialog(this) {}
            }
        }.show()
    }

    /** System light/dark changed (or the Theme setting): redraw in the right Breeze palette, keeping tabs. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (inPip || isInPictureInPictureMode || customView != null) return   // the small window / a video full screen: don't rebuild
        applyTheme()
    }

    fun applyTheme() {
        val cur = current; val findOpen = ::findBar.isInitialized && findBar.visibility == View.VISIBLE
        val keepSplit = splitOther; splitOther = null
        if (::paneA.isInitialized) { parkPlaying(null, paneA); parkPlaying(null, paneB); paneA.removeAllViews(); paneB.removeAllViews() }
        setContentView(buildUi())
        NoSelectionMenu.applyToText(window.decorView, NoSelectionMenu.enabled(this))
        Fa.fixIcons(this, window.decorView)   // a rebuilt screen can lose the icon face: give every icon label it again
        // Some views are added a moment after the rebuild: give them the icon face again shortly after.
        window.decorView.postDelayed({ Fa.fixIcons(this, window.decorView) }, 300)
        window.decorView.postDelayed({ Fa.fixIcons(this, window.decorView) }, 1200)
        Breeze.systemBars(this); shownStripColor = 0; applyStripColor()
        current = -1
        if (tabs.isNotEmpty()) switchTo(cur.coerceIn(0, tabs.lastIndex))
        keepSplit?.takeIf { it in tabs }?.let { startSplit(it) }
        if (fullscreen) setFullscreen(true)
        if (findOpen) showFind()
    }

    override fun onDestroy() {
        if (android.os.Build.VERSION.SDK_INT >= 31) blurListener?.let { runCatching { windowManager.removeCrossWindowBlurEnabledListener(it) } }
        if (instance === this) instance = null
        if (EditorBus.handler == ::onEditorAction) EditorBus.handler = null
        if (isFinishing && Privacy.clearOnExit(this)) Privacy.clearEverything(this) {}
        tabs.forEach { it.destroy() }
        super.onDestroy()
    }

    /** Set the local database's root password, like a real server. */
    private fun changeDbPassword() {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val field = android.widget.EditText(this).apply {
            hint = "New password (at least 12 characters)"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        android.app.AlertDialog.Builder(this).setTitle("Database root password")
            .setMessage("Sites and Firmament's tools use this password to sign in as root. Saving restarts the local server.")
            .setView(field)
            .setPositiveButton("Save") { _, _ ->
                val pw = field.text.toString()
                if (pw.length < 12) { notice("Use at least 12 characters"); return@setPositiveButton }
                Thread {
                    val ok = DevServer.changeRootPassword(pw)
                    runOnUiThread { notice(if (ok) "Database password changed" else "Couldn't change the password") }
                }.start()
            }
            .setNegativeButton("Cancel", null).show()
    }

    // ---------------- UI ----------------

    private fun buildUi(): View {
        val p = pal
        newTabBtns.clear(); shownStripColor = 0
        val outer = FrameLayout(this)
        outerView = outer
        // The root is see-through: the outer background paints everything opaque except the glass
        // (the open tab and the navigation bar), which paint themselves translucent.
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // Hold focus here so the address bar isn't focused on its own at start-up: while it has
            // focus it isn't updated, so a tool or page opened from the menu showed no address.
            isFocusableInTouchMode = true; descendantFocusability = android.view.ViewGroup.FOCUS_BEFORE_DESCENDANTS
        }
        outer.addView(root, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        // Tab strip: real, always-visible tabs
        // Folder-tab look: a line runs along the bottom of the strip; the open tab covers it.
        val strip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = HoleBg { c, w, h ->
                c.drawColor(p.border); stripFill.apply { color = stripColor() }.setBounds(0, 0, w, h - dp(1)); stripFill.draw(c)
            }.also { stripBg = it }
            setPadding(0, dp(4), dp(2), 0)
            // Above the nav bar in z-order, with no shadow of its own: the bar's shadow falls under the strip (and the
            // open tab), so the open tab reads as part of the bar instead of sitting on a seam.
            elevation = dp(4).toFloat(); outlineProvider = object : android.view.ViewOutlineProvider() { override fun getOutline(v: android.view.View, o: android.graphics.Outline) { o.setEmpty() } }
            tag = "strip"
        }
        glassKey = ""
        tabScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        // Double-tap on the empty part of the tab bar opens a new standard tab (tab chips handle their own taps).
        val tabBarTaps = android.view.GestureDetector(this, object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: android.view.MotionEvent): Boolean { newTab(home, newSession = false); return true }
        })
        tabScroll.setOnTouchListener { _, e -> tabBarTaps.onTouchEvent(e); false }   // false: scrolling still works
        tabRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; clipToPadding = false; setPadding(dp(8), 0, dp(4), 0) }
        tabScroll.addView(tabRow)
        // The new-tab buttons sit over the end of the tab row, so tabs slide behind them.
        val tabArea = FrameLayout(this).also { glassArea = it }
        tabArea.addView(tabScroll, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        tabArea.addView(newTabGroup(), FrameLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT, Gravity.END))
        strip.addView(tabArea, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        root.addView(strip, LinearLayout.LayoutParams(MATCH_PARENT, dp(40)))
        chromeViews.clear(); chromeViews += strip

        // Address bar
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(if (aeroOn) androidx.core.graphics.ColorUtils.setAlphaComponent(pal.navBar, 0xA6) else pal.navBar); setPadding(0, dp(2), 0, dp(2)); elevation = dp(3).toFloat() }
        glassBar = bar
        urlBar = EditText(this).apply {
            setSingleLine(); inputType = InputType.TYPE_TEXT_VARIATION_URI
            // Firmament's address menu, or (with Firmament's menus off) Android's own toolbar.
            customSelectionActionModeCallback = if (NoSelectionMenu.enabled(this@MainActivity)) urlSelectionCallback() else null
            imeOptions = EditorInfo.IME_ACTION_GO; setTextColor(p.text); setHintTextColor(p.muted); textSize = 14f
            // Narrow and light, so a long address fits the phone's width. Built into Android, nothing bundled.
            typeface = android.graphics.Typeface.create("sans-serif-condensed-light", android.graphics.Typeface.NORMAL)
            hint = "Search with ${Settings.searchName(this@MainActivity)} or type an address"
            // Loading bar: a soft accent fill that sweeps across behind the address.
            val r = dp(3).toFloat()
            val base = android.graphics.drawable.GradientDrawable().apply { setColor(p.view); setStroke(dp(1), p.border); cornerRadius = r }
            val tint = android.graphics.drawable.GradientDrawable().apply {
                setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(p.accent, 0x48)); cornerRadius = r }
            val fill = android.graphics.drawable.ClipDrawable(tint, Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL).apply { level = 0 }
            loadFill = fill
            loadTint = tint
            background = android.graphics.drawable.LayerDrawable(arrayOf(base, fill))
            setPadding(dp(30), dp(6), dp(62), dp(6))
            setSelectAllOnFocus(true)
            setOnEditorActionListener { _, a, e ->
                if (a == EditorInfo.IME_ACTION_GO || e?.keyCode == KeyEvent.KEYCODE_ENTER) { hideSuggest(); go(text.toString()); true } else false
            }
        }
        // Lock over the start of the address: closed = HTTPS, open = plain HTTP.
        lockIcon = TextView(this).apply {
            typeface = Fa.font(this@MainActivity); textSize = 13f; gravity = Gravity.CENTER
            setPadding(dp(9), 0, dp(4), 0); visibility = View.GONE
            setOnClickListener { securityInfo() }
        }
        // Star at the end of the address: filled when this page is bookmarked.
        starIcon = TextView(this).apply {
            text = "\uf005"; typeface = Fa.font(this@MainActivity); textSize = 14f; gravity = Gravity.CENTER
            setPadding(dp(8), 0, dp(10), 0); setTextColor(p.muted); alpha = 0.55f; contentDescription = "Bookmark this page"
            setOnClickListener { toggleBookmark() }
            setOnLongClickListener { start(BookmarksActivity::class.java); true }
        }
        // Key: shown when this page has a login form and a saved login for its site. Tap to fill.
        keyIcon = TextView(this).apply {
            text = "\uf007"; typeface = Fa.font(this@MainActivity); textSize = 14f; gravity = Gravity.CENTER
            setPadding(dp(8), 0, dp(4), 0); setTextColor(p.accent); visibility = View.GONE; contentDescription = "Fill saved login"
            setOnClickListener { fillLoginMenu() }
            setOnLongClickListener { start(PasswordsActivity::class.java); true }
        }
        // Reload, inside the address bar at the end (long-press: hard reload, keeping logins).
        val reloadIcon = TextView(this).apply {
            text = "\uf2f9"; typeface = Fa.font(this@MainActivity); textSize = 15f; gravity = Gravity.CENTER
            setPadding(dp(6), 0, dp(10), 0); setTextColor(p.text); contentDescription = "Reload"
            setOnClickListener { tab()?.let { t -> if (isPageLoading(t)) t.stop() else t.reload(hard = false) } }
            setOnLongClickListener { tab()?.reload(hard = true); notice("Hard reload (logins kept)"); true }
        }
        reloadBtn = reloadIcon
        val urlBox = FrameLayout(this).apply {
            addView(urlBar, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER_VERTICAL))
            addView(lockIcon, FrameLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT, Gravity.START or Gravity.CENTER_VERTICAL))
            addView(reloadIcon, FrameLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT, Gravity.END or Gravity.CENTER_VERTICAL))
            addView(starIcon, FrameLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT, Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = dp(31) })
            addView(keyIcon, FrameLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT, Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = dp(61) })
        }
        // Your toolbar shortcuts (F › Settings & Help › Toolbar buttons, or long-press one):
        // the ones placed before the address bar go on its left, the rest on its right.
        backBtn = null; fwdBtn = null; mailBadge = null
        val layout = toolbarLayout()
        val split = layout.indexOf(ADDR)
        fun addTool(id: String) {
            val it = TOOLBAR[id] ?: return
            if (narrowScreen() && id in narrowHidden()) return
            val b = iconButton(it.glyph, it.label) { it.action() }
            if (id == "sandbox") b.setTextColor(pal.accent)
            if (id == "back") backBtn = b
            if (id == "forward") fwdBtn = b
            b.setOnLongClickListener { customizeToolbar(); true }
            if (id == "email") {
                // The Email button carries a badge with the unread count.
                val holder = FrameLayout(this).apply { layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT) }
                holder.addView(b, FrameLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
                mailBadge = badge(0).also { holder.addView(it, FrameLayout.LayoutParams(WRAP_CONTENT, dp(17), Gravity.TOP or Gravity.END).apply { topMargin = dp(5) }) }
                bar.addView(holder); mailCountChanged(); return
            }
            bar.addView(b)
        }
        layout.take(split).forEach(::addTool)
        bar.addView(urlBox, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = if (split > 0) dp(2) else dp(10); marginEnd = dp(2) })
        layout.drop(split + 1).forEach(::addTool)
        // Menu button: the Firmament "F" (simple drawing, or the full logo; see Settings).
        menuBtn = android.widget.ImageView(this).apply {
            if (getSharedPreferences("prefs", MODE_PRIVATE).getString("menuIcon", "rich") == "rich") { setImageResource(R.drawable.menu_logo); setColorFilter(pal.accent, android.graphics.PorterDuff.Mode.SRC_IN); setPadding(dp(6), dp(7), dp(8), dp(7)) }
            else { setImageDrawable(FLogoDrawable(p.text, p.accent)); setPadding(dp(6), dp(8), dp(8), dp(8)) }
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            contentDescription = "Menu"; setOnClickListener { if (tabs.isNotEmpty()) DropdownMenu.show(this@MainActivity, menuBtn, menu(), quickActions()) }
            setOnLongClickListener { customizeToolbar(); true }
            layoutParams = LinearLayout.LayoutParams(dp(46), MATCH_PARENT)
        }
        // Done with the address over a tool: its own toolbar comes back.
        urlBar.setOnFocusChangeListener { _, has ->
            if (!has) hideSuggest()
            else showSuggest(urlBar.text.toString())
            if (!has && addressOverTool) { addressOverTool = false; applyToolStrip() }
        }
        urlBar.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { showSuggest(s?.toString().orEmpty()) }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        toolStrip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE }
        bar.addView(toolStrip, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        bar.addView(menuBtn)
        navBar = bar
        root.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, dp(50)))
        // The extra tool bar: a second row of smaller buttons under the nav bar. Off by default (Nav bar settings turn it on).
        val extraIds = extraBarIds()
        if (extraBarOn()) {
            val extra = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(glassColor()); setPadding(dp(4), 0, dp(4), 0) }
            extraIds.forEach { id ->
                val it = TOOLBAR[id] ?: return@forEach
                val b = iconButton(it.glyph, it.label) { it.action() }
                (b as? TextView)?.textSize = 14f
                b.setOnLongClickListener { customizeToolbar(); true }
                extra.addView(b, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            }
            if (extraIds.isEmpty()) extra.addView(TextView(this).apply { text = "Empty: in Nav bar & extra tool bar, tap a button's label to move it here"; textSize = 11f; setTextColor(pal.muted); gravity = Gravity.CENTER }, LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            root.addView(extra, LinearLayout.LayoutParams(MATCH_PARENT, dp(36)))
            chromeViews += extra
        }
        // A 1 dp line under the navigation bar, the same colour as the tabs' outline.
        val barLine = View(this).apply { setBackgroundColor(p.border) }
        barLineView = barLine
        root.addView(barLine, LinearLayout.LayoutParams(MATCH_PARENT, dp(1)))
        chromeViews += bar; chromeViews += barLine


        // Find bar
        findBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE; setBackgroundColor(p.alt) }
        findField = EditText(this).apply {
            setSingleLine(); hint = "Find in page"; setTextColor(p.text); setHintTextColor(p.muted); textSize = 14f
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(s: android.text.Editable?) { tab()?.find(s.toString()) }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
            setOnEditorActionListener { _, _, _ -> tab()?.findNext(true); true }
        }
        findCount = TextView(this).apply { setTextColor(p.muted); textSize = 12f; typeface = android.graphics.Typeface.MONOSPACE; setPadding(dp(6), 0, dp(6), 0) }
        findBar.addView(findField, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        findBar.addView(findCount)
        findBar.addView(smallButton("▲") { tab()?.findNext(false) })
        findBar.addView(smallButton("▼") { tab()?.findNext(true) })
        findBar.addView(smallButton("✕") { hideFind() })
        root.addView(findBar, LinearLayout.LayoutParams(MATCH_PARENT, dp(44)))
        // "Install in Firmament" bar for extension store pages.
        storeBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE
            setBackgroundColor(p.alt); setPadding(dp(12), dp(6), dp(6), dp(6))
        }
        root.addView(storeBar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        attachTabSwipe(urlBar)
        paneA = MonitorFrame(this).apply { setBackgroundColor(p.view) }
        paneB = MonitorFrame(this).apply { setBackgroundColor(p.view); visibility = View.GONE }
        frame = paneA
        splitDivider = buildSplitHandle()
        splitBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(paneA, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(splitDivider, LinearLayout.LayoutParams(MATCH_PARENT, dp(34)))
            addView(paneB, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob -> if (splitOther != null && (r - l != or - ol || b - t != ob - ot)) post { layoutSplit() } }
        }
        // Pull-to-refresh is off: a downward drag (even while signing a document) reloaded pages by accident.
        // Reload is still on the menu and the reload button. The layout stays so the code that uses it still works.
        refresher = androidx.swiperefreshlayout.widget.SwipeRefreshLayout(this).apply {
            isEnabled = false
            setColorSchemeColors(p.accent); setProgressBackgroundColorSchemeColor(p.view)
            // Webpages only: Firmament's own pages (mail, tutorials, settings) scroll on their own and never refresh.
            setOnChildScrollUpCallback { _, _ -> val t = tab(); t !is BlinkTab || isInternalPage(t) || t.view.canScrollVertically(-1) || t.innerScrolled || t.screen != FakeScreen.OFF }
            setOnRefreshListener { tab()?.reload(false) ?: run { isRefreshing = false } }
            addView(splitBox)
        }
        root.addView(refresher, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        // Built-in Claude panel (AI Assistant › Claude panel), docked under the page.
        claudeBox = FrameLayout(this).apply { visibility = if (claudeOpen) View.VISIBLE else View.GONE }
        root.addView(claudeBox, LinearLayout.LayoutParams(MATCH_PARENT, claudeHeight()))
        claudeWeb?.let { w -> (w.parent as? android.view.ViewGroup)?.removeView(w); claudeBox.addView(w) }
        // Developer keyboard (Toolbox › Developer keyboard): keys phones don't have.
        devKeys = DevKeys(this) { currentFocus ?: tab()?.view }
        devKeys.view.visibility = if (DevKeys.enabled(this)) View.VISIBLE else View.GONE
        root.addView(devKeys.view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // Gaming keyboard (Toolbox › Gaming keyboard): WASD and friends, held like real keys.
        gameKeys = GameKeys(this) { tab()?.view }
        gameKeys.view.visibility = if (GameKeys.enabled(this)) View.VISIBLE else View.GONE
        root.addView(gameKeys.view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // Status-bar strip in the tab bar's colour (tabs + status bar read as one band; the open
        // tab and the address bar as another). The rest stays the page/toolbar colour.
        var statusTop = 0
        val bg = HoleBg { c, w, h ->
            statusFill.apply { color = stripColor() }.setBounds(0, 0, w, statusTop); statusFill.draw(c)
            c.save(); c.clipRect(0, statusTop, w, h); c.drawColor(p.window); c.restore()
        }
        outer.background = bg; chromeBg = bg
        outer.viewTreeObserver.addOnGlobalLayoutListener { updateGlass() }
        tabScroll.setOnScrollChangeListener { _, _, _, _, _ -> updateGlass() }
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(outer) { v, insets ->
            val b = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.ime() or androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            if (fullscreen && insets.isVisible(androidx.core.view.WindowInsetsCompat.Type.statusBars())) flashExit()
            statusTop = b.top; bg.invalidateSelf()
            androidx.core.view.WindowInsetsCompat.CONSUMED
        }
        androidx.core.view.ViewCompat.requestApplyInsets(outer)
        // Full screen: a small button to leave it, shown for a moment when the system bars appear.
        exitFull = TextView(this).apply {
            text = "\uf066"; typeface = Fa.font(this@MainActivity); textSize = 16f; gravity = Gravity.CENTER; setTextColor(0xFFFFFFFF.toInt())
            background = GradientDrawable().apply { setColor(0xB0202326.toInt()); cornerRadius = dp(12).toFloat() }
            contentDescription = "Leave full screen (F11)"; visibility = View.GONE
            setOnClickListener { setFullscreen(false) }
        }
        outer.addView(exitFull, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END).apply { setMargins(0, dp(28), dp(12), 0) })
        // Tapping the page always gives it the keyboard focus (fixes typing into page fields
        // going nowhere after the address bar or find bar had focus).
        val focusPage = {
            // Only step in when the address or find bar is holding the keyboard; otherwise the
            // page handles focus itself (taking it here would make the keyboard reconnect).
            val holder = currentFocus
            if (holder != null && holder !== tab()?.view && holder !is android.webkit.WebView && holder.javaClass.name.indexOf("Gecko") < 0) {
                holder.clearFocus()
                tab()?.view?.let { v -> v.isFocusableInTouchMode = true; v.requestFocus() }
            }
        }
        // With split screen, touching a pane makes its tab the current one.
        paneA.onTouchDown = { activatePane(paneA); focusPage() }
        paneB.onTouchDown = { activatePane(paneB); focusPage() }
        return outer
    }

    // ---------------- App icon background colour ----------------
    /** App icon = an F symbol (light: the glassy orbit F; dark: the original blue F) on a background colour. */
    private val ICON_BGS = listOf(
        Triple("midnight", "Midnight", "#101418"), Triple("black", "Black", "#000000"), Triple("white", "White", "#FFFFFF"), Triple("gold", "Gold", "#F6C945"),
        Triple("crimson", "Dark red", "#7F1D1D"), Triple("rose", "Light red", "#F28B82"), Triple("rust", "Dark orange", "#8A3B0C"), Triple("peach", "Light orange", "#FFC48A"),
        Triple("mustard", "Dark yellow", "#8A6D00"), Triple("lemon", "Light yellow", "#FFF3A3"), Triple("forest", "Dark green", "#14532D"), Triple("mint", "Light green", "#B7F0C8"),
        Triple("navy", "Dark blue", "#041239"), Triple("sky", "Light blue", "#DCEEFF"), Triple("purple", "Dark purple", "#2B1055"), Triple("lavender", "Light purple", "#D9C8FF"))
    /** Launcher keys: dark F = the colour name (as before), light F = "light_<colour>", plus the full space logo. */
    private val ICON_KEYS: List<String> get() = ICON_BGS.map { "light_${it.first}" } + ICON_BGS.map { it.first } + "rich"
    private fun aliasOf(key: String) = "$packageName.Icon" + key.split('_').joinToString("") { it.replaceFirstChar { c -> c.uppercase() } }
    private fun iconSymbol(k: String = appIconColor()) = when { k == "rich" -> "rich"; k.startsWith("light_") -> "light"; else -> "dark" }
    private fun iconBg(k: String = appIconColor()) = k.removePrefix("light_").takeIf { b -> ICON_BGS.any { it.first == b } } ?: "midnight"
    private fun appIconColor() = getSharedPreferences("prefs", MODE_PRIVATE).getString("appIcon", null)?.let { if (it == "orbit") "light_midnight" else it } ?: "light_midnight"
    /** Switch the launcher icon by enabling one colour's launcher entry and disabling the rest. */
    /**
     * The app icon picker: the logo on top (Light F, Blue F, full space logo), then, under a dotted
     * rule, the background colours as a grid of real icon previews. Picking a logo updates the
     * previews and waits; picking a background (or Use this icon) applies it.
     */
    private fun appIconPicker() {
        fun img(k: String) = runCatching { androidx.core.content.ContextCompat.getDrawable(this, resources.getIdentifier("ic_launcher_$k", "mipmap", packageName)) }.getOrNull()
        var sym = iconSymbol(); var bg = iconBg()
        fun key() = when (sym) { "rich" -> "rich"; "light" -> "light_$bg"; else -> bg }
        var dlg: android.app.AlertDialog? = null
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(6), dp(16), dp(4)) }
        fun heading(t: String) = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(10), 0, dp(6))
            addView(TextView(this@MainActivity).apply { text = t; textSize = 13f; setTextColor(pal.muted); typeface = android.graphics.Typeface.DEFAULT_BOLD })
            addView(View(this@MainActivity).apply { background = DashLine(pal.border, dp(1).toFloat()) }, LinearLayout.LayoutParams(0, dp(2), 1f).apply { marginStart = dp(8) })
        }
        fun tile(label: String, d: android.graphics.drawable.Drawable?, selected: Boolean, onTap: () -> Unit) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(4), dp(6), dp(4), dp(6))
            background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); if (selected) { setColor(pal.selected); setStroke(dp(2), pal.accent) } }
            addView(android.widget.ImageView(this@MainActivity).apply { setImageDrawable(d) }, LinearLayout.LayoutParams(dp(58), dp(58)))
            addView(TextView(this@MainActivity).apply { text = label; textSize = 12f; gravity = Gravity.CENTER; setTextColor(pal.text); maxLines = 2 }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(4) })
            setOnClickListener { onTap() }
        }
        lateinit var draw: () -> Unit
        draw = {
            box.removeAllViews()
            box.addView(heading("Logo"))
            val logos = android.widget.GridLayout(this).apply { columnCount = 3 }
            listOf(Triple("light", "Light F", "light_$bg"), Triple("dark", "Blue F", bg), Triple("rich", "Space logo", "rich")).forEach { (k, label, res) ->
                logos.addView(tile(label, img(res), sym == k) { sym = k; if (k == "rich") { setAppIconColor("rich"); dlg?.dismiss() } else draw() },
                    android.widget.GridLayout.LayoutParams(android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f), android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f)).apply { width = 0; setMargins(dp(3), dp(3), dp(3), dp(3)) })
            }
            box.addView(logos)
            box.addView(heading("Background"))
            val grid = android.widget.GridLayout(this).apply { columnCount = 4 }
            val s2 = if (sym == "rich") "light" else sym
            ICON_BGS.forEach { (b, label, _) ->
                grid.addView(tile(label, img(if (s2 == "light") "light_$b" else b), sym != "rich" && bg == b) { bg = b; if (sym == "rich") sym = "light"; setAppIconColor(key()); dlg?.dismiss() },
                    android.widget.GridLayout.LayoutParams(android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f), android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f)).apply { width = 0; setMargins(dp(3), dp(3), dp(3), dp(3)) })
            }
            grid.addView(tile("Custom…", GradientDrawable().apply { shape = GradientDrawable.OVAL
                colors = intArrayOf(0xFFE5534B.toInt(), 0xFFF1C40F.toInt(), 0xFF27AE60.toInt(), 0xFF3DAEE9.toInt(), 0xFF8E44AD.toInt(), 0xFFE5534B.toInt())
                gradientType = GradientDrawable.SWEEP_GRADIENT }, false) { dlg?.dismiss(); customIconColor(s2) },
                android.widget.GridLayout.LayoutParams(android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f), android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f)).apply { width = 0; setMargins(dp(3), dp(3), dp(3), dp(3)) })
            box.addView(grid)
        }
        draw()
        dlg = android.app.AlertDialog.Builder(this).setTitle("App icon")
            .setView(android.widget.ScrollView(this).apply { addView(box) })
            .setPositiveButton("Use this icon") { _, _ -> setAppIconColor(key()) }
            .setNegativeButton("Cancel", null).show()
    }

    /**
     * Any colour: Android only lets an app's own launcher icon be one of the icons built into it,
     * so a custom colour becomes a home-screen shortcut with that exact icon.
     */
    private fun customIconColor(sym: String) {
        val fgRes = if (sym == "light") "ic_launcher_light_fg" else "ic_launcher_foreground"
        val fg = android.graphics.BitmapFactory.decodeResource(resources, resources.getIdentifier(fgRes, "mipmap", packageName))
        var hue = 210f; var sat = 0.7f; var light = 0.25f
        fun color() = androidx.core.graphics.ColorUtils.HSLToColor(floatArrayOf(hue, sat, light))
        fun iconBitmap(): android.graphics.Bitmap {
            val n = fg.width; val b = android.graphics.Bitmap.createBitmap(n, n, android.graphics.Bitmap.Config.ARGB_8888)
            val c = android.graphics.Canvas(b); c.drawColor(color()); c.drawBitmap(fg, null, android.graphics.Rect(0, 0, n, n), null); return b
        }
        val preview = android.widget.ImageView(this)
        val hex = android.widget.EditText(this).apply { setSingleLine(); textSize = 15f; hint = "#RRGGBB" }
        var fromHex = false
        fun refresh() {
            val bmp = iconBitmap()
            preview.setImageDrawable(android.graphics.drawable.AdaptiveIconDrawable(android.graphics.drawable.ColorDrawable(color()), android.graphics.drawable.BitmapDrawable(resources, fg)))
            if (!fromHex) hex.setText(String.format("#%06X", 0xFFFFFF and color()))
            bmp.recycle()
        }
        fun slider(label: String, max: Int, start: Int, on: (Int) -> Unit) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@MainActivity).apply { text = label; textSize = 13f; setTextColor(pal.muted) })
            addView(android.widget.SeekBar(this@MainActivity).apply { this.max = max; progress = start
                setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: android.widget.SeekBar, v: Int, user: Boolean) { if (user) { on(v); fromHex = false; refresh() } }
                    override fun onStartTrackingTouch(s: android.widget.SeekBar) {}
                    override fun onStopTrackingTouch(s: android.widget.SeekBar) {}
                }) })
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0)
            addView(preview, LinearLayout.LayoutParams(dp(96), dp(96)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(10) })
            addView(slider("Colour", 360, hue.toInt()) { hue = it.toFloat() })
            addView(slider("Richness", 100, (sat * 100).toInt()) { sat = it / 100f })
            addView(slider("Light or dark", 100, (light * 100).toInt()) { light = it / 100f })
            addView(hex)
        }
        hex.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: android.text.Editable?) {
                val v = e?.toString()?.trim() ?: return
                if (!Regex("#?[0-9a-fA-F]{6}").matches(v)) return
                val col = android.graphics.Color.parseColor(if (v.startsWith("#")) v else "#$v")
                val hsl = FloatArray(3); androidx.core.graphics.ColorUtils.colorToHSL(col, hsl)
                if (color() == col) return
                hue = hsl[0]; sat = hsl[1]; light = hsl[2]; fromHex = true; refresh(); fromHex = false
            }
        })
        refresh()
        android.app.AlertDialog.Builder(this).setTitle("Custom icon colour").setView(android.widget.ScrollView(this).apply { addView(box) })
            .setMessage("Android only lets an app's icon in the app drawer be one of the colours built into it, so a custom colour is added to your home screen as a Firmament shortcut with exactly this icon.")
            .setPositiveButton("Add to home screen") { _, _ ->
                val bmp = iconBitmap()
                val sc = androidx.core.content.pm.ShortcutInfoCompat.Builder(this, "icon-" + System.currentTimeMillis())
                    .setShortLabel("Firmament").setIcon(androidx.core.graphics.drawable.IconCompat.createWithAdaptiveBitmap(bmp))
                    .setIntent(Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN)).build()
                val ok = androidx.core.content.pm.ShortcutManagerCompat.isRequestPinShortcutSupported(this) &&
                    androidx.core.content.pm.ShortcutManagerCompat.requestPinShortcut(this, sc, null)
                notice(if (ok) "Your home screen will ask to add it" else "Your home screen app doesn't accept shortcuts", true)
            }
            .setNegativeButton("Cancel", null).show()
    }

    /** A thin dotted rule, like the menu's section lines. */
    private class DashLine(private val color: Int, private val w: Float) : android.graphics.drawable.Drawable() {
        private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            this.color = this@DashLine.color; strokeWidth = w; style = android.graphics.Paint.Style.STROKE
            pathEffect = android.graphics.DashPathEffect(floatArrayOf(w * 3, w * 3), 0f)
        }
        override fun draw(c: android.graphics.Canvas) { val y = bounds.exactCenterY(); c.drawLine(bounds.left.toFloat(), y, bounds.right.toFloat(), y, p) }
        override fun setAlpha(a: Int) { p.alpha = a }
        override fun setColorFilter(f: android.graphics.ColorFilter?) { p.colorFilter = f }
        @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    private fun setAppIconColor(k: String) {
        if (k == appIconColor()) return
        val pm = packageManager
        ICON_KEYS.forEach { key ->
            pm.setComponentEnabledSetting(android.content.ComponentName(this, aliasOf(key)),
                if (key == k) android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED else android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                android.content.pm.PackageManager.DONT_KILL_APP)
        }
        getSharedPreferences("prefs", MODE_PRIVATE).edit().putString("appIcon", k).apply()
        notice("App icon updated. It can take a few seconds to change; if it disappears from your home screen, add it again from the app drawer.", true)
    }

    // ---------------- Customisable toolbar ----------------
    private class ToolItem(val glyph: String, val label: String, val action: () -> Unit)
    private val TOOLBAR: LinkedHashMap<String, ToolItem> by lazy { linkedMapOf(
        "back" to ToolItem("\uf053", "Back") {
            // A tool page does its own Back first (Email goes from a message to the inbox), then the tab's history.
            val t = tab()
            val tool = t?.let { tools[it.id] }
            if (tool != null) tool.back { handled -> if (!handled && t?.goBack() != true) notice("No earlier page in this tab") }
            else if (t?.goBack() != true) notice("No earlier page in this tab")
        },
        "forward" to ToolItem("\uf054", "Forward") { val t = tab(); if (t?.canGoForward() == true) t.goForward() else notice("Nothing to go forward to") },
        "home" to ToolItem("\uf015", "Home") { go(home) },
        "newtab" to ToolItem("\uf067", "New tab") { newTab(home, newSession = false) },
        "tabs" to ToolItem("\uf009", "Tab overview") { showOverview() },
        "keys" to ToolItem("\uf11c", "Developer keyboard") { toggleDevKeys() },
        "gamekeys" to ToolItem("\uf11b", "Gaming keyboard") { toggleGameKeys() },
        "fullscreen" to ToolItem("\uf065", "Full screen (F11)") { setFullscreen(true) },
        "pip" to ToolItem("\uf2d2", "Pop out video") { floatVideo() },
        "claude" to ToolItem("\uf544", "AI panel") { toggleClaude() },
        "desktop" to ToolItem("\uf108", "Desktop site") { toggleDesktop() },
        "split" to ToolItem("\uf0db", "Split screen") { if (splitOther != null) exitSplit() else tabs.lastOrNull { it !== tab() }?.let { startSplit(it) } ?: notice("Open another tab first") },
        "loggedout" to ToolItem("\uf21b", "New logged-out tab") { newTab(home, newSession = true) },
        "sandbox" to ToolItem("\uf0e8", "Dev Studio") { openPlayground(null) },
        "source" to ToolItem("\uf121", "View source") { tab()?.let { showSources(it) } },
        "inspector" to ToolItem("\uf188", "Inspector (Eruda)") { tab()?.toggleInspector((frame.width / density).roundToInt()) },
        "bookmarks" to ToolItem("\uf02e", "Bookmarks") { start(BookmarksActivity::class.java) },
        "history" to ToolItem("\uf1da", "History") { start(HistoryActivity::class.java) },
        "passwords" to ToolItem("\uf084", "Passwords") { start(PasswordsActivity::class.java) },
        "find" to ToolItem("\uf002", "Find in page") { showFind() },
        "builder" to ToolItem("\uf5fd", "Site Builder") { start(BuilderActivity::class.java) },
        "sites" to ToolItem("\uf07c", "Sites (/www)") { start(ProjectsActivity::class.java) },
        "sql" to ToolItem("\uf1c0", "SQL Editor") { start(SqlEditorActivity::class.java) },
        "colors" to ToolItem("\uf53f", "Color Studio") { start(ColorStudioActivity::class.java) },
        "scanner" to ToolItem("\uf02a", "Scanner") { start(ScannerActivity::class.java) },
        "network" to ToolItem("\uf6ff", "Network Tools") { netTool("info") },
        "toolbox" to ToolItem("\uf7d9", "Toolbox") { start(ToolboxActivity::class.java) },
        "screen" to ToolItem("\uf390", "Fake screen") { if (tab()?.screen == FakeScreen.OFF) setScreen(FakeScreen.PRESETS.first { it != FakeScreen.OFF }) else setScreen(FakeScreen.OFF) },
        "print" to ToolItem("\uf02f", "Print") { tab()?.print() },
        "email" to ToolItem("\uf0e0", "Email") { start(MailActivity::class.java) },
    ) }
    private val ADDR = "@"
    private val DEFAULT_TOOLBAR = "back,forward,@,sandbox"
    /** Shown buttons and where the address bar sits among them ("@"); older saves had none, so all go right. */
    private fun toolbarLayout(): List<String> =
        ToolbarPrefs.navLayout(getSharedPreferences("prefs", MODE_PRIVATE).getString("toolbar", null), DEFAULT_TOOLBAR, ADDR, TOOLBAR.keys, extraBarIds().toSet())
    private fun toolbarIds(): List<String> = toolbarLayout().filter { it != ADDR }
    /** The extra tool bar: on or off, and which buttons it holds (each button is on one row or the other). */
    private fun extraBarOn(): Boolean = getSharedPreferences("prefs", MODE_PRIVATE).getBoolean("extraBar", false) // hidden by default
    /** Buttons that live on the extra bar (kept there even while the bar is hidden). Developer tools by default. */
    private val DEFAULT_EXTRA = "keys,screen,inspector,source,network,toolbox"
    private val EXTRA_PRESETS = listOf(
        "Developer set" to DEFAULT_EXTRA.split(','),
        "Browsing set" to listOf("bookmarks", "history", "find", "print", "tabs", "desktop"),
    )
    private fun extraBarIds(): List<String> {
        val prefs = getSharedPreferences("prefs", MODE_PRIVATE)
        val raw = if (prefs.contains("extraBarIds")) prefs.getString("extraBarIds", "") else null
        return ToolbarPrefs.extraLayout(raw, DEFAULT_EXTRA, TOOLBAR.keys)
    }
    /** Buttons hidden on narrow screens (a phone held upright), to give the address more room. Forward by default. */
    private fun narrowHidden(): Set<String> = getSharedPreferences("prefs", MODE_PRIVATE).getString("toolbarNarrow", "forward")!!.split(',').filter { it.isNotBlank() }.toSet()
    private fun narrowScreen() = resources.configuration.screenWidthDp < 600

    /** Choose and order the toolbar shortcuts. */
    private fun customizeToolbar() {
        val p = pal
        val order = (toolbarLayout() + TOOLBAR.keys.filter { it !in toolbarIds() }).toMutableList()
        val on = toolbarIds().toMutableSet()
        val narrow = narrowHidden().toMutableSet()
        var extraOn = extraBarOn()
        val extraRow = extraBarIds().toMutableSet()
        on += extraRow
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(6), dp(8), dp(6)) }
        lateinit var draw: () -> Unit
        draw = {
            list.removeAllViews()
            list.addView(android.widget.CheckBox(this).apply { text = "Show an extra tool bar under the nav bar"; isChecked = extraOn; setOnCheckedChangeListener { _, c -> extraOn = c } })
            // Presets: put a ready-made set of buttons on the extra bar. Buttons that were there move back to the nav bar.
            list.addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                EXTRA_PRESETS.forEach { (name, ids) ->
                    addView(TextView(this@MainActivity).apply {
                        text = name; textSize = 12f; gravity = Gravity.CENTER; setTextColor(p.accent)
                        setPadding(dp(10), dp(6), dp(10), dp(6))
                        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(6).toFloat(); setStroke(dp(1), p.accent) }
                        setOnClickListener { extraRow.clear(); extraRow += ids; on += ids; extraOn = true; draw() }
                    }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6); bottomMargin = dp(6) })
            list.addView(TextView(this).apply { text = "Tick the buttons to show and use the arrows to reorder. Buttons above the Address bar row go on its left; buttons below it go on its right. The F menu always stays at the far right.\n\nTap the phone on a button to hide it on narrow screens (a phone held upright) so the address gets more room; it comes back in landscape and on tablets."; setTextColor(p.muted); textSize = 12f; setPadding(dp(8), 0, dp(8), dp(8)) })
            order.forEachIndexed { i, id ->
                fun arrow(g: String, d: Int) = TextView(this@MainActivity).apply {
                    text = g; typeface = Fa.font(this@MainActivity); textSize = 14f; setTextColor(p.muted); gravity = Gravity.CENTER; setPadding(dp(10), dp(8), dp(10), dp(8))
                    val j = i + d; if (j < 0 || j >= order.size) alpha = 0.2f else setOnClickListener { order.add(j, order.removeAt(i)); draw() }
                }
                if (id == ADDR) {
                    list.addView(LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(44)
                        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(p.alt); setStroke(dp(1), p.accent) }
                        setPadding(dp(12), 0, 0, 0)
                        addView(TextView(this@MainActivity).apply { text = "\uf0ac"; typeface = Fa.font(this@MainActivity); textSize = 16f; setTextColor(p.accent); gravity = Gravity.CENTER }, LinearLayout.LayoutParams(dp(30), WRAP_CONTENT))
                        addView(TextView(this@MainActivity).apply { text = "Address bar"; textSize = 15f; setTextColor(p.text); setTypeface(typeface, android.graphics.Typeface.BOLD); setPadding(dp(8), 0, 0, 0) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                        addView(arrow("\uf062", -1)); addView(arrow("\uf063", 1))
                    }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4); bottomMargin = dp(4) })
                    return@forEachIndexed
                }
                val it = TOOLBAR[id]!!
                list.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(44)
                    addView(android.widget.CheckBox(this@MainActivity).apply { isChecked = id in on; setOnCheckedChangeListener { _, c -> if (c) on += id else on -= id } })
                    addView(TextView(this@MainActivity).apply { text = it.glyph; typeface = Fa.font(this@MainActivity); textSize = 16f; setTextColor(p.accent); gravity = Gravity.CENTER }, LinearLayout.LayoutParams(dp(30), WRAP_CONTENT))
                    addView(TextView(this@MainActivity).apply { text = it.label + if (id in narrow) "\nhidden when narrow" else ""; textSize = 15f; setTextColor(p.text); setPadding(dp(8), 0, 0, 0) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    addView(TextView(this@MainActivity).apply {
                        text = "\uf3cd"; typeface = Fa.font(this@MainActivity); textSize = 15f; gravity = Gravity.CENTER; setPadding(dp(10), dp(8), dp(10), dp(8))
                        setTextColor(if (id in narrow) p.muted else p.accent); alpha = if (id in narrow) 0.45f else 1f
                        foreground = if (id in narrow) SlashDrawable(p.muted, p.window, dp(2).toFloat()) else null
                        contentDescription = if (id in narrow) "Hidden on narrow screens" else "Shown on narrow screens"
                        setOnClickListener { if (id in narrow) narrow -= id else narrow += id; draw() }
                    })
                    // Two-way toggle: Main (the nav bar) or Extra (the second row). The chosen side is filled.
                    val inExtra = id in extraRow
                    addView(LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(6).toFloat(); setStroke(dp(1), p.border) }
                        listOf("Main" to false, "Extra" to true).forEach { (name, isExtra) ->
                            val chosen = inExtra == isExtra
                            addView(TextView(this@MainActivity).apply {
                                text = name; textSize = 11f; gravity = Gravity.CENTER; minWidth = dp(54)
                                setPadding(dp(8), dp(4), dp(8), dp(4))
                                setTextColor(if (chosen) p.accentText else p.muted)
                                background = if (chosen) android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(5).toFloat(); setColor(p.accent) } else null
                                contentDescription = "$name bar" + if (chosen) ", selected" else ""
                                setOnClickListener {
                                    if (!chosen) {
                                        if (isExtra) { extraRow += id; on += id; extraOn = true } else extraRow -= id
                                        draw()
                                    }
                                }
                            })
                        }
                    })
                    addView(arrow("\uf062", -1)); addView(arrow("\uf063", 1))
                })
            }
        }
        draw()
        android.app.AlertDialog.Builder(this).setTitle("Toolbar buttons")
            .setView(android.widget.ScrollView(this).apply { addView(list) })
            .setPositiveButton("Save") { _, _ ->
                val main = order.filter { it == ADDR || (it in on && it !in extraRow) }
                val extraSaved = order.filter { it in on && it in extraRow && it in TOOLBAR }
                getSharedPreferences("prefs", MODE_PRIVATE).edit().putString("toolbar", main.joinToString(","))
                    .putString("toolbarNarrow", narrow.joinToString(",")).putBoolean("extraBar", extraOn).putString("extraBarIds", extraSaved.joinToString(",")).apply()
                applyTheme()
            }
            .setNeutralButton("Reset") { _, _ -> getSharedPreferences("prefs", MODE_PRIVATE).edit().remove("toolbar").remove("toolbarNarrow").remove("extraBar").remove("extraBarIds").apply(); applyTheme() }
            .setNegativeButton("Cancel", null).show()
    }

    /** Round buttons at the top of the menu: back, home, forward, bookmark, reload. */
    private fun quickActions(): List<DropdownMenu.Quick> {
        val t = tab()
        val marked = t?.url?.let { Bookmarks.isBookmarked(it) } == true
        return listOf(
            DropdownMenu.Quick("\uf053", "Back", t?.canGoBack() == true) { t?.goBack() },
            DropdownMenu.Quick("\uf015", "Home", true) { go(home) },
            DropdownMenu.Quick("\uf054", "Forward", t?.canGoForward() == true) { t?.goForward() },
            DropdownMenu.Quick("\uf005", if (marked) "Edit bookmark" else "Bookmark", t?.url?.startsWith("http") == true, highlight = marked) { toggleBookmark() },
            DropdownMenu.Quick("\uf2f9", "Reload", t != null) { t?.reload(hard = false) },
        )
    }

    /** Toolbar icon: a Font Awesome glyph sized to sit with the F logo. */
    private fun iconButton(glyph: String, desc: String, onClick: () -> Unit) = TextView(this).apply {
        text = glyph; typeface = Fa.font(this@MainActivity); textSize = 19f; setTextColor(pal.text); gravity = Gravity.CENTER
        contentDescription = desc; minWidth = dp(40); setPadding(dp(6), 0, dp(6), 0)
        setOnClickListener { onClick() }
        foreground = android.util.TypedValue().let { tv -> theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true); getDrawable(tv.resourceId) }
        layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT)
    }

    private fun smallButton(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label; setTextColor(pal.text); textSize = 16f; gravity = Gravity.CENTER
        setPadding(dp(10), 0, dp(10), 0); minWidth = dp(38)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT)
    }

    /** Tab background: border on top and sides with rounded top corners. The open tab is the
     *  address bar's colour and covers the strip's bottom line; the others stop above it. */
    /** Firmament's own pages (the app's files, not the web). */
    private fun isInternalPage(t: BrowserTab): Boolean = "${t.url}".let { it.startsWith("https://appassets.androidplatform.net") || it.startsWith("firmament:") }

    /** Tab accents are on unless turned off in Settings › Look & Feel › Tab accents. */
    private fun tabAccentsOn(): Boolean = getSharedPreferences("prefs", MODE_PRIVATE).getBoolean("tabAccents", true)

    /** The colour for a tab's top glow: the standard accent for Firmament's own pages, the site's own colour otherwise. */
    private fun tabGlow(t: BrowserTab): Int? = when {
        !tabAccentsOn() -> null
        isInternalPage(t) -> pal.accent
        else -> SiteAccent.of(t.themeColor, t.icon)
    }

    /** The top quarter of a tab, softly tinted with the page's color: strongest at the top, gone by the quarter-line. */
    private class TopGlow(private val color: Int, private val radius: Float) : android.graphics.drawable.Drawable() {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        override fun draw(c: android.graphics.Canvas) {
            // Inside the tab's own outline (rounded top corners, 1px in from the border), so nothing spills past it.
            val rect = android.graphics.RectF(bounds.left + 1f, bounds.top + 1f, bounds.right - 1f, bounds.bottom.toFloat())
            val h = rect.height() / 7f   // a seventh of the tab
            if (h <= 0f || rect.width() <= 0f) return
            val path = android.graphics.Path().apply {
                addRoundRect(rect, floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f), android.graphics.Path.Direction.CW)
            }
            val rgb = color and 0x00FFFFFF
            paint.shader = android.graphics.LinearGradient(0f, rect.top, 0f, rect.top + h, rgb or 0x59000000, rgb, android.graphics.Shader.TileMode.CLAMP)
            c.save(); c.clipPath(path)
            c.drawRect(rect.left, rect.top, rect.right, rect.top + h, paint)
            c.restore()
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(filter: android.graphics.ColorFilter?) {}
        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
    }

    private fun tabBackground(open: Boolean, playing: Boolean = false, lineUnderActive: Boolean = false, glow: Int? = null): android.graphics.drawable.Drawable {
        val base = tabBase(open, playing, lineUnderActive)
        return if (glow == null) base else android.graphics.drawable.LayerDrawable(arrayOf(base, TopGlow(glow, dp(6).toFloat())))
    }

    private fun tabBase(open: Boolean, playing: Boolean = false, lineUnderActive: Boolean = false): android.graphics.drawable.Drawable {
        if (open) {
            val shape = TabShape(glassColor(), pal.border, dp(1).toFloat(), dp(6).toFloat(), dp(4).toFloat())
            if (!lineUnderActive) return shape
            // A media bar is open on another tab: the strip line runs under the active tab too.
            return android.graphics.drawable.LayerDrawable(arrayOf(shape, android.graphics.drawable.ColorDrawable(pal.border))).apply { setLayerGravity(1, Gravity.BOTTOM); setLayerHeight(1, dp(1)) }
        }
        val p = pal; val r = dp(6).toFloat()
        val top = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        val edge = android.graphics.drawable.GradientDrawable().apply { setColor(p.border); cornerRadii = top }
        val fill = android.graphics.drawable.GradientDrawable().apply { setColor(stripColor()); cornerRadii = top }
        if (playing) {
            // A playing tab that is not open: its fill runs down over the strip's line, so its media bar hangs
            // from it, like the open tab. The line stays under the other tabs.
            return android.graphics.drawable.LayerDrawable(arrayOf(edge, fill)).apply { setLayerInset(0, 0, 0, 0, 0); setLayerInset(1, dp(1), dp(1), dp(1), 0) }
        }
        return android.graphics.drawable.LayerDrawable(arrayOf(edge, fill)).apply { setLayerInset(0, 0, 0, 0, dp(1)); setLayerInset(1, dp(1), dp(1), dp(1), dp(1)) }
    }

    /**
     * A tab: rounded top corners, and at the bottom a small fillet that flares out into the tab
     * bar's line, like desktop browsers. The open tab has no bottom edge, so it flows into the page.
     */
    private class TabShape(private val fill: Int, private val stroke: Int, private val sw: Float, private val r: Float, private val f: Float) : android.graphics.drawable.Drawable() {
        private val pFill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = fill; style = android.graphics.Paint.Style.FILL }
        private val pLine = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = stroke; style = android.graphics.Paint.Style.STROKE; strokeWidth = sw }
        override fun draw(c: android.graphics.Canvas) {
            val b = bounds; val w = b.width().toFloat(); val h = b.height().toFloat(); val h2 = sw / 2
            val bottom = h
            // The tab keeps its full width; the fillets flare out past its sides, over the neighbours.
            fun outline(close: Boolean) = tabOutline(w, bottom, sw, r, f, close)
            c.save(); c.translate(b.left.toFloat(), b.top.toFloat())
            c.drawPath(outline(true), pFill)
            c.drawPath(outline(false), pLine)
            c.restore()
        }
        override fun setAlpha(a: Int) { pFill.alpha = a; pLine.alpha = a }
        override fun setColorFilter(cf: android.graphics.ColorFilter?) { pFill.colorFilter = cf; pLine.colorFilter = cf }
        @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    // ---- Aero glass: the open tab and the navigation bar, see-through onto the blurred wallpaper ----
    private var aeroOn = false
    private var stripBg: HoleBg? = null
    private var chromeBg: HoleBg? = null
    private var glassBar: View? = null
    private var glassArea: View? = null
    private var glassKey = ""
    private var openChip: View? = null
    private var blurListener: java.util.function.Consumer<Boolean>? = null

    /** The open tab / bar colour: 65% opaque over the blur when the system can blur, else solid. */
    /** The fill a tab shows: the open tab's glass, or the strip colour for a tab that is not open. */
    fun tabFill(t: BrowserTab): Int = if (t === tab())
        androidx.core.graphics.ColorUtils.compositeColors(glassColor(), stripColor())   // the open tab is see-through over the strip
    else stripColor()

    fun glassColor(): Int = if (aeroOn) androidx.core.graphics.ColorUtils.setAlphaComponent(pal.window, 0xA6) else pal.window

    /** Turn the window blur on when the device allows it (Android 12+, not in battery saver). */
    private fun setupAero() {
        if (android.os.Build.VERSION.SDK_INT < 31) return
        val on = windowManager.isCrossWindowBlurEnabled
        aeroOn = on
        if (on) {
            window.setFormat(android.graphics.PixelFormat.TRANSLUCENT)
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
            window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
            window.setBackgroundBlurRadius(dp(9))
        } else {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
            window.setBackgroundBlurRadius(0)
        }
        if (blurListener == null) {
            val l = java.util.function.Consumer<Boolean> { en -> if (en != aeroOn) { setupAero(); applyTheme() } }
            blurListener = l
            windowManager.addCrossWindowBlurEnabledListener(mainExecutor, l)
        }
    }

    /** Cut the glass out of the opaque backgrounds: the bar everywhere, the open tab in the strip too. */
    private fun updateGlass() {
        if (!::outerView.isInitialized) return
        val outer = outerView; val sb = stripBg ?: return; val cb = chromeBg ?: return
        val bar = glassBar; val area = glassArea; val chip = openChip
        fun win(v: View) = IntArray(2).also { v.getLocationInWindow(it) }
        val o = win(outer)
        val barOn = bar != null && bar.isShown && bar.width > 0
        val b = if (barOn) win(bar!!) else intArrayOf(0, 0)
        val chipOn = chip != null && chip.isShown && chip.width > 0 && area != null && area.isShown
        val c = if (chipOn) win(chip!!) else intArrayOf(0, 0)
        val a = if (chipOn) win(area!!) else intArrayOf(0, 0)
        val key = listOf(o[0], o[1], barOn, b[0], b[1], bar?.width, bar?.height, chipOn, c[0], c[1], chip?.width, chip?.height, a[0], a[1], area?.width).joinToString()
        if (key == glassKey) return
        glassKey = key
        // the open tab, in window coordinates, kept to the visible part of the tab row
        val tabPath = android.graphics.Path()
        if (chipOn) {
            tabPath.addPath(tabOutline(chip!!.width.toFloat(), chip.height.toFloat(), dp(1).toFloat(), dp(6).toFloat(), dp(4).toFloat(), true), c[0].toFloat(), c[1].toFloat())
            val clip = android.graphics.Path().apply { addRect(a[0].toFloat(), a[1].toFloat(), (a[0] + area!!.width).toFloat(), (a[1] + area.height).toFloat(), android.graphics.Path.Direction.CW) }
            tabPath.op(clip, android.graphics.Path.Op.INTERSECT)
        }
        val s = win(outer.findViewWithTag<View>("strip") ?: outer)
        sb.hole.reset(); sb.hole.addPath(tabPath, -s[0].toFloat(), -s[1].toFloat()); sb.invalidateSelf()
        cb.hole.reset()
        cb.hole.addPath(tabPath, -o[0].toFloat(), -o[1].toFloat())
        if (barOn) cb.hole.addRect((b[0] - o[0]).toFloat(), (b[1] - o[1]).toFloat(), (b[0] - o[0] + bar!!.width).toFloat(), (b[1] - o[1] + bar.height).toFloat(), android.graphics.Path.Direction.CW)
        cb.invalidateSelf()
    }

    /** A background drawn by [paint], except inside [hole], which stays clear. */
    class HoleBg(private val paint: (android.graphics.Canvas, Int, Int) -> Unit) : android.graphics.drawable.Drawable() {
        val hole = android.graphics.Path()
        override fun draw(c: android.graphics.Canvas) {
            val b = bounds; c.save(); c.translate(b.left.toFloat(), b.top.toFloat())
            if (!hole.isEmpty) c.clipOutPath(hole)
            paint(c, b.width(), b.height()); c.restore()
        }
        override fun setAlpha(a: Int) {}
        override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    /**
     * The two new-tab buttons as one tab, split by a thin line: "+ person" (same logins) and
     * "+ crossed-out person" (a fresh, logged-out session). Tabs slide behind it.
     */
    private fun newTabGroup(): LinearLayout = LinearLayout(this).apply {
        newTabBtns += this
        orientation = LinearLayout.HORIZONTAL
        // Solid backing with the bar's own bottom line, so a tab sliding underneath (even the open
        // tab, with its fillets) is fully hidden and the line under the buttons stays unbroken.
        // Only the bar's bottom line sits behind it, so the tab meets the tabs directly (no gap) and
        // the line under the buttons stays unbroken when the open tab slides underneath.
        background = android.graphics.drawable.LayerDrawable(arrayOf(android.graphics.drawable.ColorDrawable(pal.border))).apply {
            setLayerGravity(0, Gravity.BOTTOM or Gravity.FILL_HORIZONTAL); setLayerHeight(0, dp(1)) }
        val tab = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; background = tabBackground(false)
            addView(newTabPart(false, "New tab, same logins") { newTab(home, newSession = false) })
            // The logged-out half is optional (Look & Feel): off by default, so the new-tab button is just "+".
            if (loggedOutTabOn()) {
                addView(View(this@MainActivity).apply { setBackgroundColor(androidx.core.graphics.ColorUtils.setAlphaComponent(onStrip(false), 0x55)) },
                    LinearLayout.LayoutParams(dp(1), dp(18)))
                addView(newTabPart(true, "New tab, logged out (separate session)") { newTab(home, newSession = true) })
            }
        }
        addView(tab, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
        // Keep the last tab reachable: the row scrolls far enough to clear this group.
        addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val pad = v.width + dp(2)
            if (::tabRow.isInitialized && tabRow.paddingRight != pad) tabRow.post { tabRow.setPadding(tabRow.paddingLeft, 0, pad, 0) }
        }
    }

    /** One half of the new-tab tab: "+" and a person; [crossed] draws a slash over the person (logged out). */
    private fun newTabPart(crossed: Boolean, label: String, onClick: () -> Unit): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
        setPadding(dp(9), 0, dp(9), 0); contentDescription = label
        background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(androidx.core.graphics.ColorUtils.setAlphaComponent(onStrip(false), 0x33)), null, null)
        val fa = Fa.font(this@MainActivity)
        addView(TextView(this@MainActivity).apply { text = "\uf067"; typeface = fa; textSize = 10f; setTextColor(onStrip(false)) })
        addView(TextView(this@MainActivity).apply {
            text = "\uf502"; typeface = fa; textSize = 14f; setTextColor(onStrip(false)); setPadding(dp(4), 0, dp(2), 0)
            if (crossed) foreground = SlashDrawable(onStrip(false), stripColor(), dp(2).toFloat())
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        setOnClickListener { onClick() }
        setOnLongClickListener { v -> if (crossed) toast(label) else personaPopup(v) { s -> newTab(home, false, session = s) }; true }
        layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT)
    }

    /** A Font Awesome-style "slash": a diagonal line with a gap around it in the background colour. */
    private class SlashDrawable(val color: Int, val gap: Int, val width: Float) : android.graphics.drawable.Drawable() {
        private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { strokeCap = android.graphics.Paint.Cap.ROUND }
        override fun draw(c: android.graphics.Canvas) {
            val b = bounds; val inset = b.height() * 0.12f
            val x0 = b.left + inset; val y0 = b.top + inset; val x1 = b.right - inset; val y1 = b.bottom - inset
            p.color = gap; p.strokeWidth = width * 3f; c.drawLine(x0, y0, x1, y1, p)
            p.color = color; p.strokeWidth = width; c.drawLine(x0, y0, x1, y1, p)
        }
        override fun setAlpha(a: Int) { p.alpha = a }
        override fun setColorFilter(f: android.graphics.ColorFilter?) { p.colorFilter = f }
        @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    // ---------------- Tab groups (stacks), like Vivaldi; a group's tab opens a drop-down of its tabs ----------------
    private class TabGroup(var name: String, var color: Int)
    private val groups = LinkedHashMap<String, TabGroup>()
    private var nextGroup = 1
    private var nextPrivate = 1
    private val GROUP_COLORS = listOf(0xFF3DAEE9.toInt(), 0xFF8E44AD.toInt(), 0xFF27AE60.toInt(), 0xFFE67E22.toInt(), 0xFFE5534B.toInt(), 0xFF16A085.toInt(), 0xFFF1C40F.toInt(), 0xFF7F8C8D.toInt())
    private val GROUP_COLOR_NAMES = listOf("Blue", "Purple", "Green", "Orange", "Red", "Teal", "Yellow", "Grey")

    fun sessionInUse(session: String) = tabs.any { it.session == session }
    /** A tab started or stopped playing: show or hide its speaker. */
    fun onPlaybackChanged() {
        unparkSilent()
        if (::tabRow.isInitialized) renderTabs()
    }

    /**
     * A tab that is playing media is not removed from the window when another tab is shown: its page stays
     * attached in a hidden holder, so the browser doesn't freeze it and the sound carries on. The holder is the
     * size of the screen, behind the app and untouchable: a 1-pixel holder laid its page out as a 1-pixel screen,
     * which stalled the video (buffering) every time the tab was switched away from.
     */
    private val parkHolder: android.widget.FrameLayout by lazy {
        android.widget.FrameLayout(this).apply { alpha = 0.01f; isClickable = false; isFocusable = false }.also {
            (window.decorView.findViewById<android.view.ViewGroup>(android.R.id.content)).addView(it, 0,
                android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.MATCH_PARENT))
        }
    }

    /** Move the views of playing tabs out of the frame (into the holder) before the frame is cleared. */
    /** A tab whose page has media, playing or paused: it must stay attached, or its play button can't resume it. */
    private fun keepsMedia(id: String) = Playback.isPlaying(id) || Playback.playedRecently(id) || Playback.hasMedia(id) || Playback.gecko.containsKey(id)

    private fun parkPlaying(except: BrowserTab?, from: android.view.ViewGroup = frame) {
        for (idx in (from.childCount - 1) downTo 0) {
            val c = from.getChildAt(idx)
            val owner = tabs.firstOrNull { it.view === c } ?: continue
            if (owner === except || !keepsMedia(owner.id)) continue
            from.removeViewAt(idx)
            parkHolder.addView(c, android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.MATCH_PARENT))
        }
    }

    /** Parked tabs whose media has stopped go back to being ordinary (detached) tabs. */
    private fun unparkSilent() {
        if (!parkHolder.isAttachedToWindow && parkHolder.childCount == 0) return
        for (idx in (parkHolder.childCount - 1) downTo 0) {
            val c = parkHolder.getChildAt(idx)
            val owner = tabs.firstOrNull { it.view === c } ?: continue
            if (owner === tabs.getOrNull(current) || keepsMedia(owner.id)) continue
            parkHolder.removeViewAt(idx)
        }
    }

    // Speed Dial wallpaper: pick a picture from the phone.
    // ---------------- Firmament User Settings file ----------------
    private var exportWithContent = true
    private val settingsExport = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri == null) return@registerForActivityResult
        kotlin.concurrent.thread {
            val r = runCatching { UserSettings.export(this, uri, exportWithContent) }
            runOnUiThread { notice(r.getOrElse { "Couldn't save: ${it.message}" }, true) }
        }
    }
    private val settingsImport = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        val m = runCatching { UserSettings.peek(this, uri) }.getOrElse { notice(it.message ?: "Couldn't read that file", true); return@registerForActivityResult }
        val parts = m.optJSONArray("parts")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
        val made = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(m.optLong("created")))
        android.app.AlertDialog.Builder(this).setTitle("Load these settings?")
            .setMessage("Made $made" + (m.optString("app").takeIf { it.isNotBlank() }?.let { " with Firmament $it" } ?: "") + ".\n\n" +
                "Your Speed Dial, look, toolbar, app icon and settings will be replaced" +
                (if (parts.isNotEmpty()) ", along with your " + parts.joinToString(", ") else "") +
                ". Passwords, keys, accounts, history, tabs and logins stay as they are.\n\nFirmament restarts to finish.")
            .setPositiveButton("Load and restart") { _, _ ->
                kotlin.concurrent.thread {
                    val r = runCatching { UserSettings.import(this, uri) }
                    runOnUiThread {
                        r.onFailure { notice("Couldn't load: ${it.message}", true) }.onSuccess { restartAfterImport() }
                    }
                }
            }.setNegativeButton("Cancel", null).show()
    }
    private fun restartAfterImport() {
        // The app icon is a launcher setting, so apply the imported choice now.
        val k = appIconColor()
        ICON_KEYS.forEach { key ->
            runCatching { packageManager.setComponentEnabledSetting(android.content.ComponentName(this, aliasOf(key)),
                if (key == k) android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED else android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                android.content.pm.PackageManager.DONT_KILL_APP) }
        }
        saveTabs()
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val pi = android.app.PendingIntent.getActivity(this, 7, i, android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_CANCEL_CURRENT)
        runCatching { (getSystemService(ALARM_SERVICE) as android.app.AlarmManager).set(android.app.AlarmManager.RTC, System.currentTimeMillis() + 400, pi) }
        finishAffinity(); Runtime.getRuntime().exit(0)
    }
    private fun exportSettings() {
        android.app.AlertDialog.Builder(this).setTitle("Export Firmament settings")
            .setMessage("Saves a Firmament User Settings file with your Speed Dial, wallpaper, theme and colours, app icon, toolbar buttons, personas and settings. Load it on another phone (or this one later) to feel at home.\n\nPasswords, keys and accounts are never included.")
            .setPositiveButton("Include bookmarks, notes & feeds") { _, _ -> exportWithContent = true; settingsExport.launch("Firmament Settings ${java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())}.firmament") }
            .setNeutralButton("Settings only") { _, _ -> exportWithContent = false; settingsExport.launch("Firmament Settings ${java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())}.firmament") }
            .setNegativeButton("Cancel", null).show()
    }

    private val dialWallpaper = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@registerForActivityResult
        kotlin.concurrent.thread {
            val ok = Dial.setWallpaper(this, uri)
            runOnUiThread { if (ok) refreshDials() else notice("Couldn't use that picture") }
        }
    }
    fun pickDialWallpaper() = runCatching { dialWallpaper.launch("image/*") }.onFailure { notice("No picture picker on this phone") }
    /** Redraw every open Speed Dial (after the wallpaper changes). */
    fun refreshDials() = tabs.filter { Dial.isDial(it.url) }.forEach { it.evaluate("window.fmRefresh&&fmRefresh()") {} }

    // Android permissions a site needs (camera, microphone, location), asked when it first uses them.
    private var androidPermsDone: ((Boolean) -> Unit)? = null
    private val androidPerms = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()) { r ->
        val cb = androidPermsDone; androidPermsDone = null
        // Everything granted, except that either kind of location (precise or approximate) will do.
        val loc = r.filterKeys { it.endsWith("_LOCATION") }
        cb?.invoke(r.filterKeys { !it.endsWith("_LOCATION") }.values.all { it } && (loc.isEmpty() || loc.values.any { it }))
    }
    fun askAndroid(perms: Array<String>, cb: (Boolean) -> Unit) {
        val missing = perms.filter { androidx.core.content.ContextCompat.checkSelfPermission(this, it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) return cb(true)
        androidPermsDone?.invoke(false)
        androidPermsDone = cb
        androidPerms.launch(missing.toTypedArray())
    }

    /** Swipe the address bar sideways to go to the next or previous tab (while it isn't being typed in). */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun attachTabSwipe(v: View) {
        val gd = android.view.GestureDetector(this, object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: android.view.MotionEvent?, e2: android.view.MotionEvent, vx: Float, vy: Float): Boolean {
                if (e1 == null || v.hasFocus()) return false
                val dx = e2.x - e1.x; val dy = e2.y - e1.y
                if (kotlin.math.abs(dx) < dp(60) || kotlin.math.abs(dx) < kotlin.math.abs(dy) * 2) return false
                val n = current + if (dx < 0) 1 else -1
                if (n in tabs.indices) { switchTo(n); v.cancelLongPress() } else notice(if (dx < 0) "Last tab" else "First tab")
                return true
            }
        })
        v.setOnTouchListener { _, e -> gd.onTouchEvent(e) && !v.hasFocus() }
    }

    private fun chipText(t: BrowserTab) = (if (t === splitOther) "◫ " else "") + (if (t.isPrivate) "🕶 " else "") + (if (t.engine == Engine.GECKO) "🦊 " else "") +
        (if (t.screen != FakeScreen.OFF) "🖥 " else "") + (if (McpServer.controlledTabId == t.id) "🤖 " else "") + t.title

    fun refreshTabStrip() = renderTabs()

    /** A tool's busy work, shown in the address bar's load bar for its tab. Still busy after 20 s: too busy, so red. */
    fun toolBusy(t: WebTool, on: Boolean) {
        val id = tools.entries.firstOrNull { it.value === t }?.key ?: return
        val tab = tabs.firstOrNull { it.id == id } ?: return
        busyTimers.remove(id)?.let { uiHandler.removeCallbacks(it) }
        if (on) {
            tab.loadProblem = false
            val timer = Runnable { busyTimers.remove(id); toolProblem(t) }
            busyTimers[id] = timer
            uiHandler.postDelayed(timer, 20_000)
        }
        tab.setLoadProgress(if (on) 70 else 100)
    }

    /** A tool hit a problem: its load bar turns the problem colour (the complement of the accent blue). */
    fun toolProblem(t: WebTool) {
        val id = tools.entries.firstOrNull { it.value === t }?.key ?: return
        val tab = tabs.firstOrNull { it.id == id } ?: return
        tab.loadProblem = true
        tab.setLoadProgress(tab.progress)
    }
    @Volatile var isResumedNow = false; private set

    // A security code that arrived by mail, waiting for a code field to type it into (for three minutes).
    private var pendingOtp: Triple<String, Long, String?>? = null
    /** A code arrived by mail, for [site] when the mail names one. */
    fun codeArrived(code: String, site: String? = null) = runOnUiThread { pendingOtp = Triple(code, System.currentTimeMillis(), site); if (isResumedNow) fillOtp() }
    /** Types the pending code into the page in front, if that page is asking for one and is the site the code is for. */
    fun fillOtp() {
        val (code, t, site) = pendingOtp ?: return
        if (System.currentTimeMillis() - t > 180_000L) { pendingOtp = null; return }
        if (site != null && !SecurityCodes.siteMatches(android.net.Uri.parse(tab()?.url ?: return).host ?: return, site)) return
        val web = (tab() as? BlinkTab)?.web ?: return
        web.evaluateJavascript(SecurityCodes.typeScript(code)) { r -> if (r == "true") pendingOtp = null }
    }

    /**
     * New-item count for a tab: website notifications it sent while you were away, or the number
     * sites put in their title, like "(3) Facebook" or "Inbox (12) - Gmail".
     */
    private fun unread(t: BrowserTab): Int {
        val fromTitle = Regex("""\((\d{1,3})\+?\)""").find(t.title)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        return maxOf(fromTitle, Notifier.unseen[t.id] ?: 0)
    }
    private var mailBadge: TextView? = null
    private var mailChecked = 0L
    private val mailTick = object : Runnable { override fun run() { checkMail(); frameHandler.postDelayed(this, 3 * 60_000L) } }
    private val frameHandler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
    /** Look for new mail now and then while the browser is in use (and on opening it). */
    private fun checkMail() {
        if (System.currentTimeMillis() - mailChecked < 60_000L) return
        mailChecked = System.currentTimeMillis(); MailWatch.checkSoon(this)
    }
    /** Unread email changed: the toolbar badge and Speed Dial's Email tile. */
    fun mailCountChanged() {
        val n = MailWatch.total(this)
        mailBadge?.let { b -> b.text = if (n > 99) "99+" else "$n"; b.visibility = if (n > 0) View.VISIBLE else View.GONE }
        refreshDials()
    }
    /** A small round badge with a count; [fill] null = the theme's accent. */
    private fun badge(n: Int, fill: Int? = null) = TextView(this).apply {
        text = if (n > 99) "99+" else "$n"; textSize = 9.5f; gravity = Gravity.CENTER; typeface = android.graphics.Typeface.DEFAULT_BOLD
        setTextColor(if (fill == null) pal.accentText else 0xFFFFFFFF.toInt())
        background = GradientDrawable().apply { setColor(fill ?: pal.accent); cornerRadius = dp(9).toFloat(); setStroke(dp(1), pal.window) }
        setPadding(dp(4), 0, dp(4), 0); minWidth = dp(17); includeFontPadding = false
    }
    /** The edge of a tab peeking out from behind a group's tab, in the group's colour. */
    private fun stackEdge(color: Int): android.graphics.drawable.Drawable {
        val r = dp(6).toFloat(); val top = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        val edge = GradientDrawable().apply { setColor((color and 0x00FFFFFF) or 0xC0000000.toInt()); cornerRadii = top }
        val fill = GradientDrawable().apply { setColor(stripColor()); cornerRadii = top }
        return android.graphics.drawable.LayerDrawable(arrayOf(edge, fill)).apply { setLayerInset(0, 0, 0, 0, dp(1)); setLayerInset(1, dp(1), dp(1), dp(1), dp(1)) }
    }

    // ---------------- Personas ----------------
    /** Choices for "open as": Default, each persona (with its colour), and New persona. [go] gets the session. */
    private fun personaChoices(go: (String) -> Unit): List<MenuChoice> {
        val cur = tab()?.session
        val def = mainSession()
        return listOf(MenuChoice("Default (your usual logins)", cur != null && !cur.startsWith("u") && !cur.startsWith("p"), icon = "\uf2bd") { go(def) }) +
            Personas.all(this).map { p -> MenuChoice(p.name, p.session == cur, icon = "\uf111", iconColor = p.color) { go(p.session) } } +
            MenuChoice("New persona\u2026", icon = "\uf234") { newPersonaDialog { p -> go(p.session) } }
    }
    private fun personaPopup(anchor: View, go: (String) -> Unit) {
        val cur = tab()?.session
        val def = mainSession()
        ListPopup.show(this, anchor, listOf(ListPopup.header("New tab as")) +
            ListPopup.Item("Default", "\uf2bd", sub = "your usual logins", selected = cur == def) { go(def) } +
            Personas.all(this).map { p -> ListPopup.Item(p.name, "\uf111", glyphColor = p.color, selected = p.session == cur) { go(p.session) } } +
            ListPopup.Item("New persona\u2026", "\uf234") { newPersonaDialog { p -> go(p.session) } })
    }
    /** Name + colour, then [done] with the new persona. [edit] changes an existing one instead. */
    private fun newPersonaDialog(edit: Personas.Persona? = null, done: (Personas.Persona) -> Unit = {}) {
        val pad = dp(20)
        var color = edit?.color ?: Personas.nextColor(this)
        val name = android.widget.EditText(this).apply { hint = "Work, Personal, Church…"; setSingleLine(); setText(edit?.name ?: ""); setSelection(text.length) }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(14), 0, 0) }
        val swatches = Personas.COLORS.map { c ->
            View(this).apply {
                contentDescription = Personas.COLOR_NAMES[Personas.COLORS.indexOf(c)]
                setOnClickListener { color = c; row.children().forEach { (it.background as GradientDrawable).setStroke(dp(3), if (it.tag == color) pal.text else 0) } }
                tag = c
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c); setStroke(dp(3), if (c == color) pal.text else 0) }
            }
        }
        swatches.forEach { row.addView(it, LinearLayout.LayoutParams(0, dp(30), 1f).apply { marginEnd = dp(5) }) }
        val keep = android.widget.CheckBox(this).apply { text = "Keep history in this persona"; isChecked = edit?.history ?: true; setPadding(0, dp(14), 0, 0) }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, dp(8), pad, 0); addView(name); addView(row); addView(keep) }
        android.app.AlertDialog.Builder(this).setTitle(if (edit == null) "New persona" else "Edit persona")
            .setMessage(if (edit == null) "A separate identity with its own logins and cookies. Its tabs show a dot in this colour." +
                (if (!BlinkTab.profilesSupported) "\n\nYour Android System WebView is too old to keep logins apart in Chrome-engine tabs: update it in the Play Store, or use Firefox-engine tabs." else "") else null)
            .setView(box)
            .setPositiveButton(if (edit == null) "Create" else "Save") { _, _ ->
                if (edit == null) done(Personas.create(this, name.text.toString(), color).also { it.history = keep.isChecked; Personas.update(this, it) })
                else { edit.name = name.text.toString().trim().ifBlank { edit.name }; edit.color = color; edit.history = keep.isChecked; Personas.update(this, edit); renderTabs(); done(edit) }
            }
            .setNegativeButton("Cancel", null).show()
    }
    private fun android.view.ViewGroup.children() = (0 until childCount).map { getChildAt(it) }
    /** Sign a persona out everywhere: close its tabs and delete its cookies and site data. */
    private fun forgetPersona(p: Personas.Persona, delete: Boolean) {
        tabs.filter { it.session == p.session }.toList().forEach { closeTab(it) }
        val prof = BlinkTab.profileName(p.session)
        window.decorView.postDelayed({
            runCatching { if (BlinkTab.profilesSupported) androidx.webkit.ProfileStore.getInstance().deleteProfile(prof) }
            runCatching { GeckoTab.runtime(this).storageController.clearDataForSessionContext(prof) }
        }, 600)
        if (delete) { Personas.remove(this, p.id); History.forgetOwner(p.id) }
        renderTabs()
        notice(if (delete) "Deleted ${p.name}" else "${p.name} is signed out everywhere")
    }

    private var stripShown = ""
    /** Everything the tab strip draws. Progress ticks don't change it, so the strip is only rebuilt when this changes. */
    private fun stripKey(): String = buildString {
        append(tab()?.id).append('|').append(VolumePopup.openTabId).append('|').append(splitOther?.id)
        append('|').append(System.identityHashCode(pal))
        groups.forEach { (k, g) -> append('|').append(k).append(g.name).append(g.color) }
        tabs.forEach { t ->
            append('\n').append(t.id).append('|').append(t.group).append('|').append(t.session).append('|').append(chipText(t))
            append('|').append(System.identityHashCode(t.icon)).append('|').append(t.muted).append('|').append(t.volume)
            append('|').append(Playback.isPlaying(t.id)).append(Playback.hasMedia(t.id)).append('|').append(unread(t))
            append('|').append(Personas.of(this@MainActivity, t.session)?.let { "${it.name}${it.color}" })
        }
    }

    private fun renderTabs() {
        val key = stripKey()
        if (key == stripShown && tabRow.childCount > 0) return
        stripShown = key
        tabRow.removeAllViews()
        val shown = HashSet<String>(); var curChip: View? = null
        val curId = tab()?.id
        // The strip line: a playing tab whose media box is open takes the fill over the line; the active tab yields to it.
        val boxTab = VolumePopup.openTabId
        val mediaElsewhere = boxTab != null && boxTab != curId
        tabs.forEachIndexed { i, t ->
            // With split screen, the two tabs are one chip: the current tab's chip reads "Split Screen", and the other has none.
            if (t === splitOther) return@forEachIndexed
            val g = t.group?.takeIf { groups.containsKey(it) }
            if (g != null && !shown.add(g)) return@forEachIndexed
            val members = if (g == null) listOf(t) else tabs.filter { it.group == g }
            val active = members.any { it === tab() }
            val face = if (g != null) (members.firstOrNull { it === tab() } ?: members.last()) else t
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), 0, 0, 0)
                background = tabBackground(active, g == null && !active && boxTab == t.id, lineUnderActive = active && mediaElsewhere, glow = tabGlow(t))
                // Inactive tabs get a soft shadow; the open tab stays flat so it joins the bar without a seam.
                elevation = if (active) 0f else dp(2).toFloat()
                if (g != null) {
                    // A group: tap for its tabs, in a drop-down.
                    setOnClickListener { v -> showGroup(g, v) }
                    setOnLongClickListener { v -> showGroup(g, v); true }
                } else {
                    setOnClickListener { switchTo(i) }
                    setOnLongClickListener { v -> tabMenu(t, v); true }
                }
            }
            if (g != null) chip.addView(View(this).apply {
                background = GradientDrawable().apply { setColor(groups[g]!!.color); cornerRadius = dp(2).toFloat() }
            }, LinearLayout.LayoutParams(dp(4), dp(18)).apply { marginEnd = dp(7) })
            // A persona's colour dot: which identity this tab is signed in as.
            Personas.of(this, face.session)?.let { pr ->
                chip.addView(View(this).apply {
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(pr.color); setStroke(dp(1), pal.window) }
                    contentDescription = pr.name
                }, LinearLayout.LayoutParams(dp(9), dp(9)).apply { marginEnd = dp(6) })
            }
            val splitChip = g == null && splitOther != null && t === tab()
            val ic = if (splitChip) null else face.icon
            if (ic != null) chip.addView(android.widget.ImageView(this).apply {
                setImageBitmap(ic); scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            }, LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(6) })
            else chip.addView(TextView(this).apply {
                text = if (splitChip) "\uf0db" else "\uf0ac"; typeface = Fa.font(this@MainActivity); textSize = 12f; setTextColor(pal.muted)
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(6) })
            if (g == null) {
                // Sound: a speaker that drops down a volume slider with mute.
                if (Playback.isPlaying(t.id) || Playback.hasMedia(t.id) || t.muted || t.volume < 1f) chip.addView(TextView(this).apply {
                    text = if (t.muted || t.volume == 0f) "\uf6a9" else if (t.volume < 0.5f) "\uf027" else "\uf028"
                    typeface = Fa.font(this@MainActivity); textSize = 12f; gravity = Gravity.CENTER
                    setTextColor(if (t.muted) pal.muted else pal.accent); setPadding(0, 0, 0, 0)
                    contentDescription = "Volume"
                    setOnClickListener { v -> VolumePopup.show(this@MainActivity, v, t) { renderTabs() } }
                    // An invisible tap area as tall as the tab, centred on the icon. The icon itself is unchanged.
                    addOnLayoutChangeListener { v, l, _, r, _, _, _, _, _ ->
                        val half = chip.height / 2; val cx = (l + r) / 2
                        chip.touchDelegate = android.view.TouchDelegate(android.graphics.Rect(cx - half, 0, cx + half, chip.height), v)
                    }
                }, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT).apply { marginEnd = dp(6) })
            }
            chip.addView(TextView(this).apply {
                text = if (g != null) groups[g]!!.name + (if (active) " · " + face.title else "") else if (splitChip) "Split Screen" else chipText(t)
                setTextColor(if (active) pal.text else onStrip(true)); textSize = 12f
                maxWidth = dp(if (g != null) 170 else 150); setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END
            })
            if (g != null) {
                // New items across the group's tabs (emails, messages…), then a caret: this tab opens a list.
                members.sumOf { unread(it) }.takeIf { it > 0 }?.let { n ->
                    chip.addView(badge(n), LinearLayout.LayoutParams(WRAP_CONTENT, dp(17)).apply { marginStart = dp(6) })
                }
                chip.addView(TextView(this).apply {
                    text = "\uf078"; typeface = Fa.font(this@MainActivity); textSize = 9f; gravity = Gravity.CENTER
                    setTextColor(if (active) pal.muted else onStrip(true)); setPadding(dp(8), 0, dp(10), 0)
                }, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
            } else {
                unread(t).takeIf { it > 0 }?.let { n -> chip.addView(badge(n), LinearLayout.LayoutParams(WRAP_CONTENT, dp(17)).apply { marginStart = dp(6) }) }
            }
            if (g == null)
                // Close: a big touch area (full tab height, wide to the left) but only a small gap on the right.
                chip.addView(TextView(this).apply {
                    // No ripple square: the ✕ simply turns red while it is pressed.
                    val normal = if (active) pal.muted else onStrip(true)
                    text = "✕"; textSize = 13f
                    setTextColor(android.content.res.ColorStateList(
                        arrayOf(intArrayOf(android.R.attr.state_pressed), intArrayOf()),
                        intArrayOf(0xFFDA4453.toInt(), normal)))
                    gravity = Gravity.CENTER; setPadding(dp(12), 0, dp(7), 0); minWidth = dp(40)
                    contentDescription = "Close tab"
                    // On the split chip, ✕ ends the split screen and keeps both tabs.
                    setOnClickListener { if (splitChip) exitSplit() else closeTab(t) }
                }, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
            var item: View = chip
            if (g != null && members.size > 1) {
                // A stack: one edge peeks out behind for 2 tabs, two for 3 or more, and past 3 a
                // circle in the group's colour sits on the edges with how many tabs it holds.
                val color = groups[g]!!.color
                val layers = minOf(members.size - 1, 2)
                val counted = members.size > 3
                val base = dp(4) * layers + (if (counted) dp(4) else 0)
                item = android.widget.FrameLayout(this).apply {
                    clipChildren = false; clipToPadding = false
                    for (k in layers downTo 1) addView(View(this@MainActivity).apply { background = stackEdge(color) },
                        android.widget.FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { leftMargin = base - dp(4) * k; topMargin = dp(2) * k })
                    addView(chip, android.widget.FrameLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT).apply { leftMargin = base })
                    if (counted) addView(TextView(this@MainActivity).apply {
                        text = if (members.size > 99) "99+" else "${members.size}"; textSize = 9f; gravity = Gravity.CENTER
                        typeface = android.graphics.Typeface.DEFAULT_BOLD; setTextColor(0xFFFFFFFF.toInt()); includeFontPadding = false
                        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color); setStroke(dp(1), pal.window) }
                        contentDescription = "${members.size} tabs"
                        setOnClickListener { v -> showGroup(g, v) }
                    }, android.widget.FrameLayout.LayoutParams(dp(17), dp(17), Gravity.START or Gravity.CENTER_VERTICAL).apply { topMargin = dp(2) })
                }
            }
            tabRow.addView(item, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT).apply { marginEnd = dp(2) })
            if (active) { curChip = item; openChip = item; item.translationZ = 1f; glassKey = ""; item.post { updateGlass() } }   // its fillets lie over the neighbours
        }
        // Bring the open tab into view, if it's still there when this runs (the strip may have been
        // redrawn in the meantime, which crashed with "must be a descendant of this view").
        val chipNow = curChip
        // Only when the open tab itself changes: a redraw while the person slides the strip must not move it back.
        val openNow = tabs.getOrNull(current)
        val openChanged = openNow !== revealedTab
        revealedTab = openNow
        tabRow.post {
            val c = chipNow ?: return@post
            if (!openChanged) return@post
            if (c.parent !== tabRow || tabRow.parent !== tabScroll) return@post
            val l = c.left; val r = c.right; val sx = tabScroll.scrollX
            val w = tabScroll.width - (tabRow.paddingRight - dp(4)).coerceAtLeast(0)   // the new-tab buttons cover the end
            if (l < sx) tabScroll.smoothScrollTo(l, 0) else if (r > sx + w) tabScroll.smoothScrollTo(r - w, 0)
        }
    }

    /** A group's drop-down: its tabs (tap to open, ✕ to close), then what you can do with the group. */
    private fun showGroup(g: String, anchor: View) {
        val grp = groups[g] ?: return
        val members = tabs.filter { it.group == g }
        val items = mutableListOf(ListPopup.header(grp.name + "  ·  " + members.size + " tab" + (if (members.size == 1) "" else "s")))
        members.forEach { m ->
            items += ListPopup.Item(m.title.ifBlank { m.url }, glyph = "\uf0ac", icon = m.icon, sub = m.url.removePrefix("https://").removePrefix("http://").take(60),
                selected = m === tab(), onClose = { closeTab(m) }) { switchTo(tabs.indexOf(m)) }
        }
        items += ListPopup.header("Group")
        items += ListPopup.Item("New tab in this group", "\uf067") { newTab(home, false, session = members.lastOrNull()?.session)?.let { it.group = g; renderTabs(); saveTabs() } }
        items += ListPopup.Item("Rename group…", "\uf304") { textDialog("Group name", grp.name, "Name") { n -> if (n.isNotBlank()) { grp.name = n.trim(); renderTabs(); saveTabs() } } }
        items += ListPopup.Item("Colour", "\uf53f", glyphColor = grp.color, sub = GROUP_COLOR_NAMES.getOrNull(GROUP_COLORS.indexOf(grp.color)) ?: "") {
            val k = (GROUP_COLORS.indexOf(grp.color) + 1) % GROUP_COLORS.size; grp.color = GROUP_COLORS[k]; renderTabs(); saveTabs(); showGroup(g, anchor)
        }
        items += ListPopup.Item("Ungroup", "\uf248") { members.forEach { it.group = null }; groups.remove(g); renderTabs(); saveTabs() }
        items += ListPopup.Item("Close all ${members.size} tabs", "\uf00d", danger = true) { members.forEach { closeTab(it) }; groups.remove(g); renderTabs(); saveTabs() }
        ListPopup.show(this, anchor, items)
    }

    /** Long-press a tab: group it, duplicate, close others… */
    private fun tabMenu(t: BrowserTab, anchor: View) {
        val items = mutableListOf(ListPopup.header(t.title.ifBlank { "Tab" }))
        items += ListPopup.Item("New group with this tab…", "\uf247") {
            textDialog("Group name", "Group ${nextGroup}", "Name") { n ->
                val id = "g${nextGroup++}"; groups[id] = TabGroup(n.ifBlank { "Group" }.trim(), GROUP_COLORS[(groups.size) % GROUP_COLORS.size])
                t.group = id; renderTabs(); saveTabs()
            }
        }
        groups.forEach { (id, grp) -> if (t.group != id) items += ListPopup.Item("Add to “${grp.name}”", "\uf0fe", glyphColor = grp.color) { t.group = id; renderTabs(); saveTabs() } }
        if (t.group != null) items += ListPopup.Item("Remove from group", "\uf248") { val g = t.group; t.group = null; if (tabs.none { it.group == g }) groups.remove(g); renderTabs(); saveTabs() }
        // Split screen: this tab beside another tab, or beside a group's tab.
        items += ListPopup.Item("Split screen…", "\uf0db") { showSplitPicker(t, anchor) }
        items += ListPopup.header("Tab")
        items += ListPopup.Item("Duplicate", "\uf24d") { val n = newTab(t.url, false, t.engine, t.session); n.group = t.group; renderTabs() }
        items += ListPopup.Item("Close other tabs", "\uf00d") { tabs.filter { it !== t }.forEach { closeTab(it) } }
        items += ListPopup.Item("Close", "\uf00d", danger = true) { closeTab(t) }
        ListPopup.show(this, anchor, items)
    }

    private fun pageHost(): String? = tab()?.url?.takeIf { it.startsWith("http") }?.let { runCatching { Uri.parse(it).host }.getOrNull() }?.removePrefix("www.")

    // ---------------- Reader view ----------------
    private fun openReader() {
        val t = tab() ?: return
        val url = t.url
        if (!url.startsWith("http")) { notice("Open an article first"); return }
        fun go(html: String?) {
            if (html.isNullOrBlank()) { notice("Couldn't get this page's text"); return }
            ReaderTool.pendingUrl = url; ReaderTool.pendingHtml = html
            start(ReaderActivity::class.java)
        }
        if (t is BlinkTab) t.evaluate("document.documentElement.outerHTML") { r ->
            go(if (r == null || r == "null") null else runCatching { JSONArray("[$r]").getString(0) }.getOrNull())
        } else {
            // Gecko can't hand over its page, so fetch it (with this tab's cookies when known).
            val cookies = runCatching { t.cookieHeader(url) }.getOrNull()
            kotlin.concurrent.thread {
                val html = runCatching {
                    val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                    c.connectTimeout = 12000; c.readTimeout = 20000
                    c.setRequestProperty("User-Agent", "Mozilla/5.0 (Android 14; Mobile; rv:131.0) Gecko/131.0 Firefox/131.0")
                    if (!cookies.isNullOrBlank()) c.setRequestProperty("Cookie", cookies)
                    c.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8)
                }.getOrNull()
                runOnUiThread { go(html) }
            }
        }
    }

    // ---------------- Page audit & measure (Design Tools) ----------------
    /** Run axe-core accessibility checks and timing in the current (Blink) tab, then show the results. */
    fun auditPage() {
        val t = tab() as? BlinkTab ?: return notice("Page audits run in Blink tabs. Switch this tab to the Blink engine first.")
        if (!t.url.startsWith("http")) return notice("Open a web page first")
        notice("Auditing this page…")
        val script = "(function(){if(window.__fmAudit==='running')return;window.__fmAudit='running';\n" + asset(this, "design/lib/axe.min.js") + "\n" + asset(this, "design/audit-run.js") + "})();"
        t.evaluate(script) {}
        val started = System.currentTimeMillis()
        fun poll() {
            t.evaluate("(typeof window.__fmAudit==='string'&&window.__fmAudit!=='running')?window.__fmAudit:null") { r ->
                val json = if (r == null || r == "null") null else runCatching { JSONArray("[$r]").getString(0) }.getOrNull()
                when {
                    json != null -> { t.evaluate("delete window.__fmAudit") {}; DesignTool.pendingAudit = json; start(DesignActivity::class.java, "audit") }
                    System.currentTimeMillis() - started > 60000 -> notice("The audit took too long on this page")
                    else -> frame.postDelayed({ poll() }, 500)
                }
            }
        }
        frame.postDelayed({ poll() }, 800)
    }

    /** Screenshot the page and open Measure (ruler and colour picker) on it. */
    fun measurePage() {
        val t = tab() ?: return
        t.screenshot { b ->
            if (b == null) return@screenshot notice("Couldn't capture this page")
            DesignTool.pendingShot = b
            DesignTool.pendingShotScale = if (t is BlinkTab) (t.view as android.webkit.WebView).let { w -> runCatching { @Suppress("DEPRECATION") w.scale }.getOrDefault(density) } else density
            DesignTool.pendingShotUrl = t.url
            start(DesignActivity::class.java, "measure")
        }
    }

    // ---------------- Extension stores ----------------
    private val AMO = Regex("^https://addons\\.mozilla\\.org/(?:[^/]+/)?(?:firefox|android)/addon/([^/?#]+)")
    private val CWS = Regex("^https://(?:chromewebstore\\.google\\.com/detail/(?:[^/]+/)?|chrome\\.google\\.com/webstore/detail/(?:[^/]+/)?)([a-p]{32})")
    private fun isAmo(u: String) = u.startsWith("https://addons.mozilla.org/")
    private fun isCws(u: String) = u.startsWith("https://chromewebstore.google.com") || u.startsWith("https://chrome.google.com/webstore")

    /**
     * Store pages get the engine and desktop identity their store expects (Firefox add-ons → Gecko
     * as desktop Firefox; Chrome Web Store → Blink as desktop Chrome), and an install bar on an
     * extension's page.
     */
    private fun storeCheck(t: BrowserTab) {
        val u = t.url
        if (!::storeBar.isInitialized) return
        // Route to the right engine / identity once per page.
        if ((isAmo(u) || isCws(u)) && storeRouted[t.id] != u) {
            storeRouted[t.id] = u
            val want = if (isAmo(u)) Personality.FIREFOX else Personality.CHROME
            if (t.engine != want.engine) { switchEngine(want); notice(if (isAmo(u)) "Firefox add-ons open in the Gecko engine as desktop Firefox" else "The Chrome Web Store opens in the Blink engine as desktop Chrome"); return }
            if (!t.personality.isDesktop || (isAmo(u) && t.personality != Personality.FIREFOX)) { t.personality = want; t.applySettings(); t.reload(false); return }
        }
        val amo = AMO.find(u)?.groupValues?.get(1)
        val cws = CWS.find(u)?.groupValues?.get(1)
        if (amo == null && cws == null) { storeBar.visibility = View.GONE; storeBarUrl = ""; return }
        val key = amo ?: cws!!
        if (storeBarUrl == key) return
        storeBarUrl = key
        storeBar.removeAllViews()
        val label = TextView(this).apply { textSize = 13.5f; setTextColor(pal.text); text = if (amo != null) "Firefox add-on" else "Chrome extension" }
        storeBar.addView(TextView(this).apply { text = "\uf12e"; typeface = Fa.font(this@MainActivity); textSize = 18f; setTextColor(pal.accent); setPadding(0, 0, dp(10), 0) })
        storeBar.addView(label, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        storeBar.addView(TextView(this).apply {
            text = "Install in Firmament"; textSize = 13.5f; setTextColor(pal.accentText); typeface = android.graphics.Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply { setColor(pal.accent); cornerRadius = dp(6).toFloat() }; setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener { if (amo != null) installAmo(amo) else installCws(cws!!) }
        })
        storeBar.addView(smallButton("✕") { storeBar.visibility = View.GONE })
        storeBar.visibility = View.VISIBLE
        // The add-on's name, for the bar.
        if (amo != null) kotlin.concurrent.thread {
            runCatching { JSONObject(Extensions.fetchText("https://addons.mozilla.org/api/v5/addons/addon/$amo/")) }.getOrNull()?.let { j ->
                val n = j.optJSONObject("name")?.let { o -> o.optString("en-US").ifBlank { o.keys().asSequence().firstOrNull()?.let { k -> o.optString(k) } } } ?: amo
                runOnUiThread { if (storeBarUrl == amo) label.text = "Firefox add-on: $n" }
            }
        } else (tab()?.title?.substringBefore(" - Chrome Web Store")?.takeIf { it.isNotBlank() && !it.startsWith("http") })?.let { label.text = "Chrome extension: $it" }
    }

    private fun installAmo(slug: String) {
        notice("Getting the add-on…")
        kotlin.concurrent.thread {
            val file = runCatching { JSONObject(Extensions.fetchText("https://addons.mozilla.org/api/v5/addons/addon/$slug/")).getJSONObject("current_version").getJSONObject("file").getString("url") }.getOrNull()
            runOnUiThread {
                if (file == null) return@runOnUiThread notice("Couldn't find that add-on's file")
                Extensions.geckoInstall(this, file, org.mozilla.geckoview.WebExtensionController.INSTALLATION_METHOD_MANAGER) { m -> runOnUiThread { notice(m, true) } }
            }
        }
    }

    private fun installCws(id: String) {
        notice("Getting the extension…")
        kotlin.concurrent.thread {
            val r = runCatching {
                val bytes = Extensions.fetchBytes(Extensions.chromeStoreCrxUrl(id, BlinkTab.chromeMajor(this)))
                Extensions.installChrome(this, bytes, "https://chromewebstore.google.com/detail/$id")
            }
            runOnUiThread {
                r.onSuccess { j -> notice("Installed ${j.optString("name", "the extension")}. Open it from F › App › Extensions (it runs in Blink tabs).", true) }
                 .onFailure { e -> notice("Couldn't install it: " + (e.message ?: e.toString()), true) }
            }
        }
    }

    /** Open an extension store with the right engine and identity. */
    fun openStore(firefox: Boolean) {
        val t = newTab(if (firefox) "about:blank" else "about:blank", false, if (firefox) Engine.GECKO else Engine.BLINK)
        t.personality = if (firefox) Personality.FIREFOX else Personality.CHROME
        t.applySettings()
        t.load(if (firefox) "https://addons.mozilla.org/firefox/extensions/" else "https://chromewebstore.google.com/")
    }

    // ---------------- Split screen ----------------
    private fun layoutSplit() {
        if (!::splitBox.isInitialized) return
        val on = splitOther != null
        val land = if (splitBox.width > 0 && splitBox.height > 0) splitBox.width > splitBox.height
                   else resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        splitBox.orientation = if (land) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        // A minimized pane gets no room but stays attached, so its page (and any playing media) keeps running.
        val wA = when (splitMin) { 1 -> 0f; 2 -> 1f; else -> splitRatio }
        val wB = when (splitMin) { 1 -> 1f; 2 -> 0f; else -> 1f - splitRatio }
        fun lp(w: Float) = if (land) LinearLayout.LayoutParams(0, MATCH_PARENT, w) else LinearLayout.LayoutParams(MATCH_PARENT, 0, w)
        paneA.layoutParams = lp(wA); paneB.layoutParams = lp(wB)
        splitDivider.layoutParams = if (land) LinearLayout.LayoutParams(dp(34), MATCH_PARENT) else LinearLayout.LayoutParams(MATCH_PARENT, dp(34))
        paneB.visibility = if (on) View.VISIBLE else View.GONE
        splitDivider.visibility = paneB.visibility
        fun ring(p: MonitorFrame) = if (on && p === frame) GradientDrawable().apply { setStroke(dp(2), pal.accent); setColor(0) } else null
        paneA.foreground = ring(paneA); paneB.foreground = ring(paneB)
        updateSplitHandle(land)
        splitBox.requestLayout()
        updateFrameWidth()
    }

    /** The bar between the panes. The top pane's tab hangs down on the right and the bottom pane's tab rises on the left,
     *  so each pane's own controls sit in its tab. The grip in the middle drags. */
    private fun buildSplitHandle(): FrameLayout = FrameLayout(this).apply {
        visibility = View.GONE
        splitTabs = SplitTabsView()
        addView(splitTabs, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        splitGroupA = LinearLayout(this@MainActivity).apply {
            gravity = Gravity.CENTER
            splitMinA = splitCtl("Minimize top pane") { minimizePane(1) }; addView(splitMinA)
            splitMaxA = splitCtl("Maximize top pane") { maximizePane(1) }; addView(splitMaxA)
            addView(splitCtl("Close top pane") { closeSide(1) }.apply { text = "" })
        }
        splitGroupB = LinearLayout(this@MainActivity).apply {
            gravity = Gravity.CENTER
            splitMinB = splitCtl("Minimize bottom pane") { minimizePane(2) }; addView(splitMinB)
            splitMaxB = splitCtl("Maximize bottom pane") { maximizePane(2) }; addView(splitMaxB)
            addView(splitCtl("Close bottom pane") { closeSide(2) }.apply { text = "" })
        }
        addView(splitGroupA, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        addView(splitGroupB, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        splitGrip = TextView(this@MainActivity).apply {
            text = ""; typeface = Fa.font(this@MainActivity); textSize = 14f; gravity = Gravity.CENTER
            setTextColor(pal.muted); contentDescription = "Drag to resize, double-tap to reset"
            var lastDown = 0L
            setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                        refresher.isEnabled = false   // holding the grip must not pull the page to refresh
                        val now = System.currentTimeMillis()
                        if (now - lastDown < 300) { splitRatio = 0.5f; splitMin = 0; layoutSplit() }
                        lastDown = now
                    }
                    android.view.MotionEvent.ACTION_MOVE -> dragSplit(e)
                    else -> v.parent?.requestDisallowInterceptTouchEvent(false)
                }
                true
            }
        }
        addView(splitGrip, FrameLayout.LayoutParams(dp(100), MATCH_PARENT, Gravity.CENTER))
    }

    /** A pane's control in the handle: an icon button with a touch area that is easy to hit. */
    private fun splitCtl(desc: String, act: () -> Unit): TextView = TextView(this).apply {
        typeface = Fa.font(this@MainActivity); textSize = 14f; gravity = Gravity.CENTER
        setTextColor(pal.text); setPadding(dp(8), dp(4), dp(8), dp(4)); contentDescription = desc
        setOnClickListener { act() }
    }

    /** Draws the two interlocking tabs of the handle, in the pane colour, with the focused pane's tab outlined in the accent. */
    private inner class SplitTabsView : View(this@MainActivity) {
        var land = false
        var focusA = true
        private val fill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { style = android.graphics.Paint.Style.FILL }
        private val edge = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { style = android.graphics.Paint.Style.STROKE }

        override fun onDraw(c: android.graphics.Canvas) {
            val len = (if (land) height else width).toFloat()
            val thick = (if (land) width else height).toFloat()
            if (len <= 0f || thick <= 0f) return
            val mid = len / 2
            val half = dp(50).toFloat()   // the neutral 100dp band in the middle is not part of either tab: the grip drags there
            val rad = dp(16).toFloat()    // how far each tab curls down or up at its inner end
            val over = dp(10).toFloat()   // the parts of the tabs that run off the bar
            c.drawColor(pal.alt)
            // First pane: hangs from the top edge on the far side of the band, curling down at its inner end.
            val left = mid + half
            val a = android.graphics.Path()
            a.moveTo(left, -over); a.lineTo(left, thick - rad)
            a.arcTo(android.graphics.RectF(left, thick - 2 * rad, left + 2 * rad, thick), 180f, -90f, false)
            a.lineTo(len + over, thick); a.lineTo(len + over, -over); a.close()
            // Second pane: rises from the bottom edge on the near side of the band, curling up at its inner end.
            val right = mid - half
            val b = android.graphics.Path()
            b.moveTo(-over, 0f); b.lineTo(right - rad, 0f)
            b.arcTo(android.graphics.RectF(right - 2 * rad, 0f, right, 2 * rad), 270f, 90f, false)
            b.lineTo(right, thick + over); b.lineTo(-over, thick + over); b.close()
            if (land) {
                // Landscape: the same shapes turned on their side (first pane at the bottom, second at the top).
                val m = android.graphics.Matrix().apply { setValues(floatArrayOf(0f, 1f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)) }
                a.transform(m); b.transform(m)
            }
            val w = dp(1).toFloat() + dp(1).toFloat()   // half the 3dp bar, so it sits on the bar's outer edge
            val fa = android.graphics.Path().apply { moveTo(left + 2 * rad, thick - w / 2); lineTo(len + over, thick - w / 2) }
            val fb = android.graphics.Path().apply { moveTo(-over, w / 2); lineTo(right - 2 * rad, w / 2) }
            if (land) {
                val m = android.graphics.Matrix().apply { setValues(floatArrayOf(0f, 1f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)) }
                fa.transform(m); fb.transform(m)
            }
            drawTab(c, a, if (focusA) fa else null)
            drawTab(c, b, if (focusA) null else fb)
        }

        private fun drawTab(c: android.graphics.Canvas, path: android.graphics.Path, focus: android.graphics.Path?) {
            fill.color = pal.view
            c.drawPath(path, fill)
            // The focused pane: a bar along its outer edge, away from the band, so no line runs through the middle.
            focus?.let { edge.color = pal.accent; edge.strokeWidth = dp(3).toFloat(); c.drawPath(it, edge) }
        }
    }

    private fun updateSplitHandle(land: Boolean) {
        if (!::splitDivider.isInitialized) return
        splitTabs.land = land
        splitTabs.focusA = frame === paneA
        splitTabs.invalidate()
        val orientation = if (land) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        splitGroupA.orientation = orientation; splitGroupB.orientation = orientation
        // The first pane's controls sit on its tab (right, or bottom when landscape); the second's on the other tab.
        splitGroupA.layoutParams = FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT,
            if (land) Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL else Gravity.END or Gravity.CENTER_VERTICAL)
        splitGroupB.layoutParams = FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT,
            if (land) Gravity.TOP or Gravity.CENTER_HORIZONTAL else Gravity.START or Gravity.CENTER_VERTICAL)
        splitGrip.layoutParams = if (land) FrameLayout.LayoutParams(MATCH_PARENT, dp(100), Gravity.CENTER)
                                 else FrameLayout.LayoutParams(dp(100), MATCH_PARENT, Gravity.CENTER)
        // Window glyphs: minimize / maximize, and restore once that pane is the one minimized or maximized.
        splitMinA.text = if (splitMin == 1) "" else ""
        splitMaxA.text = if (splitMin == 2) "" else ""
        splitMinB.text = if (splitMin == 2) "" else ""
        splitMaxB.text = if (splitMin == 1) "" else ""
    }

    /** Minimize pane 1 (top/left) or 2 (bottom/right); pressing it again restores both. */
    private fun minimizePane(which: Int) = setSplitMin(if (splitMin == which) 0 else which)

    /** Maximize pane 1 or 2 (the other is minimized); pressing it again restores both. */
    private fun maximizePane(which: Int) { val other = 3 - which; setSplitMin(if (splitMin == other) 0 else other) }

    private fun setSplitMin(v: Int) {
        if (splitOther == null) return
        splitMin = v
        val minimized = when (splitMin) { 1 -> paneA; 2 -> paneB; else -> null }
        if (minimized != null && frame === minimized) activatePane(if (minimized === paneA) paneB else paneA)
        layoutSplit()
    }

    /** Close one side's tab. The split ends and the other tab stays. */
    private fun closeSide(which: Int) {
        val aTab = if (frame === paneA) tab() else splitOther
        val bTab = if (frame === paneB) tab() else splitOther
        val victim = (if (which == 1) aTab else bTab) ?: return
        exitSplit()
        closeTab(victim)
    }

    /** Drag the divider: the first pane takes the share of room up to the finger. */
    private fun dragSplit(e: android.view.MotionEvent) {
        if (splitOther == null || !::splitBox.isInitialized) return
        val land = splitBox.orientation == LinearLayout.HORIZONTAL
        val loc = IntArray(2); splitBox.getLocationOnScreen(loc)
        val room = (if (land) splitBox.width else splitBox.height) - dp(34)
        if (room <= 0) return
        val pos = (if (land) e.rawX - loc[0] else e.rawY - loc[1]) - dp(17)
        splitRatio = (pos / room).coerceIn(0.12f, 0.88f)
        splitMin = 0
        layoutSplit()
    }

    /** Show [other] beside the current tab. */
    private fun startSplit(other: BrowserTab) {
        val cur = tab() ?: return
        if (other === cur) return
        splitOther?.let { parkPlaying(null, otherPane); otherPane.removeAllViews() }
        splitOther = other
        splitRatio = 0.5f; splitMin = 0
        val p = otherPane
        parkPlaying(null, p)
        p.removeAllViews()
        (other.view.parent as? android.view.ViewGroup)?.removeView(other.view)
        p.screen = other.screen; p.fill = other.scrolled || Settings.fillPhone(this)
        p.addView(other.view)
        layoutSplit(); renderTabs()
    }

    private fun exitSplit() {
        val o = splitOther ?: return
        splitOther = null; splitMin = 0
        parkPlaying(null, otherPane)
        otherPane.removeView(o.view)
        if (frame === paneB) {
            val t = tab()
            parkPlaying(null, paneB); paneB.removeAllViews(); frame = paneA
            parkPlaying(null, paneA); paneA.removeAllViews()
            if (t != null) { paneA.screen = t.screen; paneA.fill = t.scrolled || Settings.fillPhone(this); (t.view.parent as? android.view.ViewGroup)?.removeView(t.view); paneA.addView(t.view) }
        }
        layoutSplit(); renderTabs()
    }

    /** Make the tab in pane [p] the current one (split screen). */
    private fun activatePane(p: MonitorFrame) {
        val o = splitOther ?: return
        if (p === frame) return
        val cur = tab()
        if (cur != null && !Playback.isPlaying(cur.id)) (cur as? GeckoTab)?.setActive(false)
        splitOther = cur
        frame = p
        current = tabs.indexOf(o)
        (o as? GeckoTab)?.setActive(true)
        if (!urlBar.hasFocus()) urlBar.setText(shownUrl(o.url))
        applyStripColor(); layoutSplit(); onTabChanged(o)
    }

    /** Pick what this tab splits with: a group (its first tab goes beside this one) or another ungrouped tab. */
    private fun showSplitPicker(t: BrowserTab, anchor: View) {
        val items = mutableListOf(ListPopup.header("Split screen with"))
        groups.forEach { (id, grp) ->
            if (t.group == id || tabs.none { it.group == id }) return@forEach
            val n = tabs.count { it.group == id }
            items += ListPopup.Item(grp.name + "  ·  " + n + " tab" + (if (n == 1) "" else "s"), "\uf247", glyphColor = grp.color) { splitWithGroup(t, id) }
        }
        tabs.filter { it !== t && it.group == null }.forEach { o ->
            items += ListPopup.Item(o.title.ifBlank { o.url }, "\uf0ac", icon = o.icon, sub = o.url.removePrefix("https://").removePrefix("http://").take(60)) { splitWithTab(t, o) }
        }
        if (items.size == 1) { notice("No other tabs to split with"); return }
        ListPopup.show(this, anchor, items)
    }

    /** Split screen between [t] and [o]. Any split already open ends first. */
    private fun splitWithTab(t: BrowserTab, o: BrowserTab) {
        if (splitOther != null) exitSplit()
        switchTo(tabs.indexOf(t))
        startSplit(o)
    }

    /** Split screen between [t] and a tab of group [g]: the group's first tab goes beside [t]. Any split already open ends first. */
    private fun splitWithGroup(t: BrowserTab, g: String) {
        val pick = tabs.firstOrNull { it.group == g && it !== t } ?: return
        if (splitOther != null) exitSplit()
        switchTo(tabs.indexOf(t))
        startSplit(pick)
    }

    private fun splitChoices(): List<MenuChoice> {
        val cur = tab()
        val others = tabs.filter { it !== cur && it !== splitOther }
        val out = mutableListOf<MenuChoice>()
        if (splitOther != null) out += MenuChoice("Close split screen", icon = "\uf2d0") { exitSplit() }
        out += MenuChoice(if (splitOther != null) "New tab beside" else "New tab beside this one", icon = "\uf067") {
            val keep = splitOther; if (keep != null) exitSplit()
            val prev = tab(); newTab(home, false); if (prev != null) startSplit(prev)
        }
        others.forEach { t -> out += MenuChoice(t.title.ifBlank { t.url }, icon = "\uf0db") { startSplit(t) } }
        return out
    }

    // ---------------- Tab overview ----------------
    private fun snapThumb(t: BrowserTab) {
        if (t.view.width == 0) return
        runCatching { t.screenshot { b -> if (b != null) thumbs[t.id] = android.graphics.Bitmap.createScaledBitmap(b, 360, (360f * b.height / b.width).toInt().coerceAtLeast(1), true) } }
    }

    private fun showOverview() {
        tab()?.let { snapThumb(it) }
        val d = android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(pal.window) }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), dp(10), dp(8), dp(10)) }
        head.addView(TextView(this).apply { text = "${tabs.size} tab" + (if (tabs.size == 1) "" else "s"); textSize = 18f; setTextColor(pal.text); typeface = android.graphics.Typeface.DEFAULT_BOLD },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        head.addView(smallButton("+  New tab") { d.dismiss(); newTab(home, false) })
        head.addView(smallButton("✕") { d.dismiss() })
        box.addView(head)
        val grid = android.widget.GridLayout(this).apply { columnCount = if (resources.configuration.screenWidthDp > 600) 3 else 2; setPadding(dp(8), 0, dp(8), dp(20)) }
        val cols = grid.columnCount
        val cardW = (resources.displayMetrics.widthPixels - dp(16)) / cols - dp(8)
        tabs.forEachIndexed { i, t ->
            val active = t === tab()
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply { setColor(pal.view); cornerRadius = dp(10).toFloat(); setStroke(dp(if (active) 2 else 1), if (active) pal.accent else pal.border) }
                clipToOutline = true; outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
                setOnClickListener { d.dismiss(); switchTo(tabs.indexOf(t)) }
            }
            val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), 0, 0, 0) }
            t.group?.let { g -> groups[g] }?.let { g -> top.addView(View(this).apply { background = GradientDrawable().apply { setColor(g.color); cornerRadius = dp(2).toFloat() } },
                LinearLayout.LayoutParams(dp(4), dp(14)).apply { marginEnd = dp(6) }) }
            t.icon?.let { ic -> top.addView(android.widget.ImageView(this).apply { setImageBitmap(ic) }, LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginEnd = dp(6) }) }
            top.addView(TextView(this).apply { text = chipText(t).ifBlank { "New tab" }; textSize = 12f; setTextColor(pal.text); setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            top.addView(TextView(this).apply {
                text = "✕"; textSize = 13f; setTextColor(pal.muted); gravity = Gravity.CENTER; setPadding(dp(10), dp(8), dp(10), dp(8))
                setOnClickListener { closeTab(t); d.dismiss(); if (tabs.size > 1) showOverview() }
            })
            card.addView(top)
            val img = android.widget.ImageView(this).apply {
                scaleType = android.widget.ImageView.ScaleType.MATRIX; setBackgroundColor(pal.window)
                thumbs[t.id]?.let { b -> setImageBitmap(b); imageMatrix = android.graphics.Matrix().apply { val sc = cardW.toFloat() / b.width; setScale(sc, sc) } }
                    ?: run { scaleType = android.widget.ImageView.ScaleType.CENTER; setImageBitmap(null) }
            }
            card.addView(img, LinearLayout.LayoutParams(MATCH_PARENT, (cardW * 1.25f).toInt()))
            if (thumbs[t.id] == null) card.addView(TextView(this).apply {
                text = Uri.parse(t.url).host ?: ""; textSize = 11f; setTextColor(pal.muted); setPadding(dp(8), dp(4), dp(8), dp(6)); setSingleLine()
            })
            grid.addView(card, android.widget.GridLayout.LayoutParams().apply {
                width = cardW; height = WRAP_CONTENT; setMargins(dp(4), dp(4), dp(4), dp(4))
                columnSpec = android.widget.GridLayout.spec(i % cols); rowSpec = android.widget.GridLayout.spec(i / cols)
            })
        }
        box.addView(ScrollView(this).apply { addView(grid) }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        d.setContentView(box)
        d.window?.let { w -> w.statusBarColor = pal.window; w.navigationBarColor = pal.window }
        d.show()
    }

    // ---------------- Site settings ----------------
    private fun siteChoices(): List<MenuChoice> {
        val t = tab(); val h = pageHost() ?: return listOf(MenuChoice("Open a web page first", icon = "\uf05a") {})
        val names = mapOf("ask" to "Ask", "allow" to "Allow", "block" to "Block")
        val out = mutableListOf<MenuChoice>()
        SitePerms.KINDS.forEach { k ->
            val v = SitePerms.get(this, h, k)
            out += MenuChoice("${SitePerms.LABELS[k]}: ${names[v]}", icon = SitePerms.ICONS[k], children = {
                names.map { (key, label) -> MenuChoice(label, key == v, icon = SitePerms.ICONS[k]) {
                    SitePerms.set(this, h, k, key); notice("${SitePerms.LABELS[k]} on $h: $label" + if (key == "allow" || v == "allow") ". Reload the page if it's already asked." else "")
                } }
            })
        }
        out += MenuChoice("Text size: ${SitePerms.zoom(this, h) ?: 100}%", icon = "\uf034", children = {
            ZOOMS.map { z -> MenuChoice("$z%", z == (SitePerms.zoom(this, h) ?: 100), icon = "\uf034") { SitePerms.setZoom(this, h, z); runCatching { t?.textZoom = z } } }
        })
        out += MenuChoice(if (Blocker.isAllowed(this, h)) "Ads: allowed" else "Ads: blocked", icon = "\uf3ed") {
            val allow = !Blocker.isAllowed(this, h); Blocker.setAllowed(this, h, allow); notice(if (allow) "Ads allowed on $h" else "Blocking on $h again"); t?.reload(false)
        }
        out += MenuChoice("Clear cookies and site data", icon = "\uf2ed") {
            android.app.AlertDialog.Builder(this).setTitle("Clear data for $h?")
                .setMessage("This signs you out of $h and deletes what it stored on this phone.")
                .setPositiveButton("Clear") { _, _ ->
                    val done = { runOnUiThread { notice("Cleared $h"); t?.reload(false) } }
                    if (t is BlinkTab) t.clearSiteData(Uri.parse(t.url).host ?: h) { done() } else GeckoTab.clearSiteData(this, h) { done() }
                }.setNegativeButton("Cancel", null).show()
        }
        if (SitePerms.hasAny(this, h)) out += MenuChoice("Reset permissions and text size", icon = "\uf2ea") { SitePerms.reset(this, h); runCatching { t?.textZoom = 100 }; notice("$h reset") }
        return out
    }

    // ---------------- Reading list ----------------
    private fun readingChoices(): List<MenuChoice> {
        val t = tab(); val out = mutableListOf<MenuChoice>()
        t?.url?.takeIf { it.startsWith("http") && !Library.inReading(this, it) }?.let { u ->
            out += MenuChoice("Add this page", icon = "\uf067") { Library.addReading(this, u, t.title); notice("Added to your reading list") }
        }
        Library.reading(this).forEach { r ->
            out += MenuChoice(r.title.ifBlank { r.url }, icon = if (r.read) "\uf00c" else "\uf02d", iconColor = if (r.read) pal.muted else null, children = { listOf(
                MenuChoice("Open", icon = "\uf0ac") { Library.markRead(this, r.url, true); newTab(r.url, false) },
                MenuChoice(if (r.read) "Mark as unread" else "Mark as read", icon = "\uf00c") { Library.markRead(this, r.url, !r.read) },
                MenuChoice("Remove", icon = "\uf2ed") { Library.removeReading(this, r.url); notice("Removed") }) })
        }
        if (out.isEmpty()) out += MenuChoice("Nothing saved yet. Open a page, then Add this page.", icon = "\uf05a") {}
        return out
    }

    // ---------------- Saved sessions ----------------
    private fun openTabsJson(): JSONArray = JSONArray(tabs.filter { !it.isPrivate && (it.url.startsWith("http") || Dial.isDial(it.url) || Tools.isTool(it.url)) }.map { t ->
        JSONObject().put("url", t.url).put("title", t.title).put("engine", t.engine.name)
            .put("group", t.group?.let { groups[it]?.name } ?: "").put("color", t.group?.let { groups[it]?.color } ?: 0)
    })
    private fun sessionChoices(): List<MenuChoice> {
        val out = mutableListOf(MenuChoice("Save open tabs as a session…", icon = "\uf0c7") {
            val n = openTabsJson().length()
            if (n == 0) { notice("No tabs to save"); return@MenuChoice }
            textDialog("Session name", java.text.SimpleDateFormat("EEE d MMM, HH:mm", java.util.Locale.getDefault()).format(java.util.Date()), "Name") { name ->
                Library.saveSession(this, name.trim().ifBlank { "Session" }, openTabsJson()); notice("Saved $n tab" + (if (n == 1) "" else "s"))
            }
        })
        Library.sessions(this).forEach { s ->
            val n = s.tabs.length()
            out += MenuChoice("${s.name} · $n tab" + (if (n == 1) "" else "s"), icon = "\uf2d2", children = { listOf(
                MenuChoice("Open these tabs", icon = "\uf067") { openSaved(s, replace = false) },
                MenuChoice("Replace open tabs with these", icon = "\uf362") { openSaved(s, replace = true) },
                MenuChoice("Update with the open tabs", icon = "\uf0c7") { Library.saveSession(this, s.name, openTabsJson()); notice("Updated ${s.name}") },
                MenuChoice("Delete", icon = "\uf2ed") { Library.deleteSession(this, s.name); notice("Deleted ${s.name}") }) })
        }
        return out
    }
    private fun openSaved(s: Library.Saved, replace: Boolean) {
        val old = if (replace) tabs.filter { !it.isPrivate } else emptyList()
        val groupIds = HashMap<String, String>()
        var first: BrowserTab? = null
        for (i in 0 until s.tabs.length()) {
            val j = s.tabs.getJSONObject(i)
            val engine = runCatching { Engine.valueOf(j.getString("engine")) }.getOrNull()
            val t = newTab(j.getString("url"), newSession = false, engine = engine)
            val gName = j.optString("group")
            if (gName.isNotBlank()) t.group = groupIds.getOrPut(gName) {
                val id = "g${nextGroup++}"; groups[id] = TabGroup(gName, j.optInt("color").takeIf { it != 0 } ?: GROUP_COLORS[groups.size % GROUP_COLORS.size]); id
            }
            if (first == null) first = t
        }
        old.forEach { closeTab(it) }
        first?.let { switchTo(tabs.indexOf(it)) }
        renderTabs(); saveTabs()
        notice("Opened ${s.name}")
    }

    // ---------------- Screenshot & share ----------------
    private fun capture(whole: Boolean) {
        val t = tab() ?: return
        val done: (android.graphics.Bitmap?) -> Unit = { b -> if (b == null) notice("Couldn't take a screenshot of this page") else saveShot(b, t.title) }
        if (whole && t is BlinkTab) { notice("Capturing the whole page…"); t.captureWhole(done) }
        else { if (whole) notice("Whole-page screenshots work in Blink tabs. Taking the visible part."); t.screenshot(done) }
    }
    private fun saveShot(b: android.graphics.Bitmap, title: String) {
        val name = "Firmament " + java.text.SimpleDateFormat("yyyy-MM-dd HH.mm.ss", java.util.Locale.US).format(java.util.Date()) + ".png"
        kotlin.concurrent.thread {
            val uri = runCatching {
                val v = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
                    if (android.os.Build.VERSION.SDK_INT >= 29) put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Firmament")
                }
                val u = contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)!!
                contentResolver.openOutputStream(u)!!.use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                u
            }.getOrNull()
            runOnUiThread {
                if (uri == null) { notice("Couldn't save the screenshot"); return@runOnUiThread }
                android.app.AlertDialog.Builder(this).setTitle("Screenshot saved")
                    .setMessage("Saved to Pictures › Firmament (${b.width} × ${b.height}).")
                    .setPositiveButton("Share") { _, _ ->
                        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
                            .putExtra(Intent.EXTRA_SUBJECT, title).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share screenshot"))
                    }
                    .setNeutralButton("Open") { _, _ -> runCatching { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "image/png").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) } }
                    .setNegativeButton("OK", null).show()
            }
        }
    }
    private fun sharePageChoices(): List<MenuChoice> {
        val t = tab(); val u = t?.url.orEmpty()
        if (!u.startsWith("http")) return listOf(MenuChoice("Open a web page first", icon = "\uf05a") {})
        return listOf(
            MenuChoice("Share link…", icon = "\uf1e0") { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, u).putExtra(Intent.EXTRA_SUBJECT, t?.title), null)) },
            MenuChoice("QR code", icon = "\uf029") { showQr(u, t?.title.orEmpty()) },
            MenuChoice("Copy link", icon = "\uf0c5") {
                (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("Link", u)); notice("Link copied")
            })
    }
    private fun showQr(text: String, title: String) {
        val bmp = runCatching {
            val m = com.google.zxing.qrcode.QRCodeWriter().encode(text, com.google.zxing.BarcodeFormat.QR_CODE, 720, 720,
                mapOf(com.google.zxing.EncodeHintType.MARGIN to 2))
            android.graphics.Bitmap.createBitmap(m.width, m.height, android.graphics.Bitmap.Config.ARGB_8888).also { b ->
                for (y in 0 until m.height) for (x in 0 until m.width) b.setPixel(x, y, if (m.get(x, y)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
            }
        }.getOrNull() ?: return notice("That link is too long for a QR code")
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(12), dp(20), 0); gravity = Gravity.CENTER_HORIZONTAL }
        box.addView(android.widget.ImageView(this).apply { setImageBitmap(bmp); adjustViewBounds = true }, LinearLayout.LayoutParams(dp(260), dp(260)))
        box.addView(TextView(this).apply { this.text = text; textSize = 12f; setTextColor(pal.muted); maxLines = 3; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, dp(10), 0, 0) })
        android.app.AlertDialog.Builder(this).setTitle(title.ifBlank { "QR code" }).setView(box)
            .setPositiveButton("Save image") { _, _ -> saveShot(bmp, title) }
            .setNegativeButton("Close", null).show()
    }

    // ---------------- Translate ----------------
    private val LANGS = linkedMapOf("en" to "English", "es" to "Spanish", "fr" to "French", "de" to "German", "pt" to "Portuguese",
        "it" to "Italian", "nl" to "Dutch", "ru" to "Russian", "uk" to "Ukrainian", "pl" to "Polish", "el" to "Greek", "he" to "Hebrew",
        "ar" to "Arabic", "hi" to "Hindi", "zh-CN" to "Chinese (Simplified)", "zh-TW" to "Chinese (Traditional)", "ja" to "Japanese",
        "ko" to "Korean", "vi" to "Vietnamese", "tl" to "Filipino", "sw" to "Swahili", "la" to "Latin")
    private fun langName(code: String) = LANGS[code] ?: java.util.Locale.forLanguageTag(code).displayName
    private fun translateLang(): String = getSharedPreferences("prefs", MODE_PRIVATE).getString("translateTo", null)
        ?: java.util.Locale.getDefault().language.let { l -> if (l == "zh") "zh-CN" else l.ifBlank { "en" } }
    private fun translateChoices(): List<MenuChoice> {
        val cur = translateLang()
        val first = listOf(cur) + LANGS.keys.filter { it != cur }
        return first.map { code -> MenuChoice(langName(code), code == cur, icon = "\uf1ab") { translatePage(code) } }
    }
    private fun translatePage(code: String) {
        getSharedPreferences("prefs", MODE_PRIVATE).edit().putString("translateTo", code).apply()
        val t = tab() ?: return
        val u = t.url
        when {
            !u.startsWith("http") -> notice("Open a web page first")
            isLocalHost(u) -> notice("Pages on this phone's own server can't be translated: the translator can't reach them")
            u.contains(".translate.goog") || u.startsWith("https://translate.google.") -> notice("This page is already translated")
            else -> t.load("https://translate.google.com/translate?sl=auto&tl=" + Uri.encode(code) + "&hl=" + Uri.encode(code) + "&u=" + Uri.encode(u))
        }
    }

    /** F menu › New tab in group: each group, or a new one. */
    private fun groupTabChoices(): List<MenuChoice> {
        val out = groups.map { (id, g) ->
            val n = tabs.count { it.group == id }
            MenuChoice("${g.name} · $n tab" + (if (n == 1) "" else "s"), icon = "\uf111", iconColor = g.color) {
                val same = tabs.lastOrNull { it.group == id }
                newTab(home, false, session = same?.session).group = id; renderTabs(); saveTabs()
            }
        }.toMutableList()
        out += MenuChoice("New group…", icon = "\uf067") {
            textDialog("Group name", "Group $nextGroup", "Name") { n ->
                val id = "g${nextGroup++}"; groups[id] = TabGroup(n.ifBlank { "Group" }.trim(), GROUP_COLORS[groups.size % GROUP_COLORS.size])
                newTab(home, false).group = id; renderTabs(); saveTabs()
            }
        }
        return out
    }

    /** A private tab: its own cookie jar, no history, wiped when closed. */
    fun newPrivateTab() { newTab(home, false, session = "p${nextPrivate++}"); notice("Private tab: nothing is kept after you close it") }

    // ---------------- Tabs ----------------

    fun tab() = tabs.getOrNull(current)

    private fun makeTab(engine: Engine, session: String): BrowserTab {
        val id = "t${nextTabId++}"
        return when (engine) {
            Engine.BLINK -> BlinkTab(this, id, session)
            Engine.GECKO -> GeckoTab(this, id, session)
        }
    }

    /** Sweep the address bar's fill to [p]%; at 100 it completes, then fades away. */
    private fun showProgress(p: Int) {
        val fill = loadFill ?: return
        if (p == shownProgress) return
        val from = if (p < shownProgress) 0 else fill.level   // new load: start from the left
        shownProgress = p
        loadAnim?.cancel()
        if (p in 0..99) fill.alpha = 255
        loadAnim = android.animation.ValueAnimator.ofInt(from, p * 100).apply {
            duration = if (p >= 100) 180 else 260
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { fill.level = it.animatedValue as Int }
            if (p >= 100) addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) {
                    if (shownProgress < 100) return
                    loadAnim = android.animation.ValueAnimator.ofInt(255, 0).apply {
                        duration = 350
                        addUpdateListener { fill.alpha = it.animatedValue as Int }
                        addListener(object : android.animation.AnimatorListenerAdapter() {
                            override fun onAnimationEnd(a: android.animation.Animator) { if (shownProgress >= 100) { fill.level = 0; fill.alpha = 255 } }
                        })
                        start()
                    }
                }
            })
            start()
        }
    }

    private fun isLocalHost(u: String) = Regex("^https?://(127\\.0\\.0\\.1|localhost|[^/:]+\\.localhost)([:/]|$)", RegexOption.IGNORE_CASE).containsMatchIn(u)

    /** Lock icon: closed for https, open for http (amber on this phone's own server, red elsewhere). */
    private fun showSecurity(u: String) {
        val p = pal
        when {
            u.startsWith("https://", true) -> { lockIcon.text = "\uf023"; lockIcon.setTextColor(p.positive); lockIcon.visibility = View.VISIBLE }
            u.startsWith("http://", true) -> {
                lockIcon.text = "\uf3c1"; lockIcon.setTextColor(if (isLocalHost(u)) p.neutral else p.negative); lockIcon.visibility = View.VISIBLE
            }
            else -> lockIcon.visibility = View.GONE
        }
        urlBar.setPadding(if (lockIcon.visibility == View.VISIBLE) dp(30) else dp(10), dp(6), if (keyIcon.visibility == View.VISIBLE) dp(88) else dp(62), dp(6))
    }

    private val ZOOMS = listOf(50, 67, 75, 80, 90, 100, 110, 125, 150, 175, 200, 250, 300)
    /** Next text size up or down from the tab's current one. */
    private fun stepTextZoom(dir: Int) {
        val t = tab() ?: return
        val z = t.textZoom
        t.textZoom = if (dir > 0) ZOOMS.firstOrNull { it > z } ?: ZOOMS.last() else ZOOMS.lastOrNull { it < z } ?: ZOOMS.first()
        pageHost()?.let { SitePerms.setZoom(this, it, t.textZoom) }   // remembered for this site
    }

    private fun showStar(u: String) {
        val on = u.startsWith("http") && Bookmarks.isBookmarked(u)
        starIcon.setTextColor(if (on) pal.accent else pal.muted); starIcon.alpha = if (on) 1f else 0.55f
        starIcon.visibility = if (u.startsWith("http") || u.startsWith("file:")) View.VISIBLE else View.GONE
    }

    /** Star tapped: bookmark the page (then offer to edit), or edit the existing bookmark. */
    private fun toggleBookmark() {
        val t = tab() ?: return
        if (t.url.isBlank()) return
        val existing = Bookmarks.findByUrl(t.url)
        if (existing != null) { editBookmark(existing); return }
        val n = Bookmarks.add(Bookmarks.lastFolder, t.title.ifBlank { t.url }, t.url, t.icon)
        showStar(t.url)
        editBookmark(n, justAdded = true)
    }

    /** Small Breeze-styled editor: name, folder, remove. */
    private fun editBookmark(n: Bookmarks.Node, justAdded: Boolean = false) {
        val p = pal
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(16), dp(20), dp(4)) }
        fun label(s: String) = TextView(this).apply { text = s; textSize = 12f; setTextColor(p.muted); setPadding(0, dp(10), 0, dp(4)) }
        fun field(v: String) = EditText(this).apply {
            setText(v); setSingleLine(); textSize = 15f; setTextColor(p.text)
            background = android.graphics.drawable.GradientDrawable().apply { setColor(p.view); setStroke(dp(1), p.border); cornerRadius = dp(6).toFloat() }
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        val name = field(n.title); val addr = field(n.url ?: "")
        val folders = Bookmarks.folders()
        val spinner = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                folders.map { (f, d) -> "\u2003".repeat(d) + f.title })
            setSelection(folders.indexOfFirst { it.first.id == (n.parent?.id ?: Bookmarks.ROOT) }.coerceAtLeast(0))
        }
        box.addView(label("Name")); box.addView(name)
        box.addView(label("Address")); box.addView(addr)
        box.addView(label("Folder")); box.addView(spinner)
        android.app.AlertDialog.Builder(this)
            .setTitle(if (justAdded) "Bookmark added" else "Edit bookmark")
            .setView(box)
            .setPositiveButton("Done") { _, _ ->
                Bookmarks.update(n.id, name.text.toString(), addr.text.toString())
                val target = folders.getOrNull(spinner.selectedItemPosition)?.first?.id ?: Bookmarks.ROOT
                if (target != n.parent?.id) Bookmarks.move(n.id, target, -1)
                Bookmarks.lastFolder = target
                tab()?.let { showStar(it.url) }
            }
            .setNegativeButton("Remove") { _, _ -> Bookmarks.remove(n.id); tab()?.let { showStar(it.url) }; notice("Bookmark removed") }
            .setNeutralButton("All bookmarks") { _, _ -> start(BookmarksActivity::class.java) }
            .show()
    }

    /** ⋮ › Browse › History: recently closed tabs, the latest pages, and the full history. */
    private fun historyChoices(): List<MenuChoice> {
        val out = mutableListOf<MenuChoice>()
        if (History.closed.isNotEmpty()) out += MenuChoice("Recently closed tabs", icon = "\uf2d3", children = {
            History.closed.toList().take(20).map { c -> MenuChoice(c.title, icon = "\uf2f9") { reopenClosed(c) } }
        })
        History.recent(15, History.activeOwner).forEach { v -> out += MenuChoice(v.title, icon = "\uf017") { go(v.url) } }
        out += MenuChoice("All history…", icon = "\uf1da") { start(HistoryActivity::class.java) }
        return out
    }

    private fun reopenClosed(c: History.Closed) {
        History.closed.remove(c); History.save()
        newTab(c.url, newSession = false, engine = c.engine, session = c.session.takeIf { s -> tabs.any { it.session == s } })
    }

    /** Bookmarks as menu levels: folders open as submenus, links open in this tab. */
    private fun bookmarkChoices(folder: Long): List<MenuChoice> = Bookmarks.children(folder).take(60).map { n ->
        if (n.isFolder) MenuChoice(n.title, icon = "\uf07b", children = { bookmarkChoices(n.id) })
        else MenuChoice(n.title, icon = "\uf0c1") { go(n.url!!) }
    }

    // ---------------- Passwords ----------------
    /** The persona a tab signs in as: "" for Default, otherwise the persona's id. */
    private fun personaOf(t: BrowserTab): String = Personas.of(this, t.session)?.id ?: ""

    /** Saved logins for this tab's site that belong to the tab's persona, the default one first. */
    private fun savedFor(t: BrowserTab?): List<Passwords.Login> {
        if (t == null) return emptyList()
        val o = t.loginOrigin ?: return emptyList()
        return if (Passwords.originOf(t.url) == o) runCatching { Passwords.forOrigin(o, personaOf(t)) }.getOrDefault(emptyList()) else emptyList()
    }

    private fun showKey(t: BrowserTab) {
        val has = savedFor(t).isNotEmpty()
        keyIcon.visibility = if (has) View.VISIBLE else View.GONE
        urlBar.setPadding(urlBar.paddingLeft, dp(6), if (has) dp(88) else dp(62), dp(6))
    }

    /** Fill a page's login by itself: the tab's persona's most recently used login for the site (the setting is on by default). */
    private val autoFilled = HashSet<String>()
    private fun autoFillOn() = getSharedPreferences("prefs", MODE_PRIVATE).getBoolean("autoFillLogin", true)

    override fun onLoginForm(tab: BrowserTab, origin: String) {
        if (tab !== tab()) return
        showKey(tab)
        val logins = savedFor(tab)
        if (logins.isEmpty()) return
        if (autoFillOn() && autoFilled.add("${tab.id}|$origin")) {
            val l = logins[0]
            if (tab.fillLogin(origin, l.username, l.password)) { Passwords.markUsed(l.id); notice("Filled ${l.username.ifEmpty { "password" }}"); return }
        }
        notice("Saved login for ${Passwords.hostOf(origin)}: tap the user icon to choose one")
    }

    private var lastOffer = ""
    override fun onLoginSubmitted(tab: BrowserTab, origin: String, user: String, pass: String) {
        if (pass.isEmpty() || !Passwords.offerToSave || Passwords.isNever(origin)) return
        val key = "$origin|$user|$pass"; if (key == lastOffer) return; lastOffer = key
        val persona = personaOf(tab)
        val personaName = persona.takeIf { it.isNotEmpty() }?.let { Personas.all(this).firstOrNull { p -> p.id == it }?.name } ?: "Default"
        val ex = runCatching { Passwords.forOrigin(origin, persona).firstOrNull { it.username == user } }.getOrNull()
        if (ex != null && ex.password == pass) return
        val host = Passwords.hostOf(origin)
        val update = ex != null
        val masked = "•".repeat(pass.length.coerceIn(6, 14))
        android.app.AlertDialog.Builder(this)
            .setTitle(if (update) "Update password for $host?" else "Save password for $host?")
            .setMessage((if (user.isNotEmpty()) "User: $user\n" else "") + "Persona: $personaName\n" + "Password: $masked\n\nStored encrypted on this phone only.")
            .setPositiveButton(if (update) "Update" else "Save") { _, _ ->
                runCatching { Passwords.save(origin, user, pass, persona = persona) }.onSuccess { notice(if (update) "Password updated" else "Password saved") }
                    .onFailure { notice("Couldn't save: ${it.message}", true) }
                tab()?.let { showKey(it) }
            }
            .setNeutralButton("Never for this site") { _, _ -> Passwords.setNever(origin, true); notice("Won't offer for $host") }
            .setNegativeButton("Not now", null)
            .show()
    }

    /** Key tapped: fill the only login, or choose one. */
    private fun fillLoginMenu() {
        val t = tab() ?: return
        val logins = savedFor(t)
        val origin = t.loginOrigin ?: return
        fun fill(l: Passwords.Login) {
            if (t.fillLogin(origin, l.username, l.password)) { Passwords.markUsed(l.id); notice("Filled ${l.username.ifEmpty { "password" }}") }
            else notice("The page changed; reload and try again")
        }
        when (logins.size) {
            0 -> start(PasswordsActivity::class.java)
            1 -> fill(logins[0])
            else -> android.app.AlertDialog.Builder(this).setTitle("Fill login for ${Passwords.hostOf(origin)} (${tab()?.let { t -> Personas.of(this, t.session)?.name } ?: "Default"})")
                .setItems(logins.map { it.username.ifEmpty { "(no user name)" } }.toTypedArray()) { _, i -> fill(logins[i]) }
                .setNeutralButton("Saved passwords") { _, _ -> start(PasswordsActivity::class.java) }.show()
        }
    }

    private fun securityInfo() {
        val u = tab()?.url ?: return
        val host = runCatching { android.net.Uri.parse(u).host }.getOrNull() ?: u
        val msg = when {
            u.startsWith("https://", true) -> "Secure connection to $host (HTTPS). What you send and receive is encrypted."
            isLocalHost(u) -> "Plain HTTP to $host, the local server on this phone. Nothing leaves the phone, so that's fine here."
            else -> "Not secure: plain HTTP to $host. Anything you send or see here can be read or changed on the way."
        }
        android.app.AlertDialog.Builder(this).setTitle(if (u.startsWith("https://", true)) "Secure" else "Not encrypted")
            .setMessage(msg).setPositiveButton("OK", null).show()
    }

    private val visitedKey = HashMap<String, String>()

    // ---------------- Built-in AI panel (Claude, ChatGPT, Gemini, Grok) ----------------
    private lateinit var claudeBox: FrameLayout
    private var claudeWeb: android.webkit.WebView? = null
    private var claudeOpen = false
    private var claudeBig = false
    private fun claudeHeight() = (resources.displayMetrics.heightPixels * if (claudeBig) 0.72 else 0.44).toInt()
    @android.annotation.SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    fun toggleClaude(open: Boolean = !claudeOpen) {
        if (open && !Premium.allowAi()) return
        claudeOpen = open
        if (open && claudeWeb == null) {
            val loader = androidx.webkit.WebViewAssetLoader.Builder().addPathHandler("/assets/", androidx.webkit.WebViewAssetLoader.AssetsPathHandler(this)).build()
            val w = android.webkit.WebView(this)
            w.settings.javaScriptEnabled = true; w.settings.domStorageEnabled = true
            w.setBackgroundColor(pal.window)
            w.webViewClient = object : android.webkit.WebViewClient() {
                override fun shouldInterceptRequest(v: android.webkit.WebView, r: android.webkit.WebResourceRequest) = loader.shouldInterceptRequest(r.url)
                override fun shouldOverrideUrlLoading(v: android.webkit.WebView, r: android.webkit.WebResourceRequest): Boolean {
                    if (r.url.host == "appassets.androidplatform.net") return false
                    newTab(r.url.toString(), false); return true            // links in Claude's answers open in tabs
                }
            }
            w.addJavascriptInterface(object {
                @android.webkit.JavascriptInterface fun theme() = if (Breeze.isDark(this@MainActivity)) "dark" else "light"
                @android.webkit.JavascriptInterface fun skin() = Settings.theme(this@MainActivity)
                @android.webkit.JavascriptInterface fun palette() = Settings.customJson(this@MainActivity)
                @android.webkit.JavascriptInterface fun toastMsg(m: String) = notice(m)
            }, "Fm")
            w.addJavascriptInterface(ClaudeBridge(w), "FmAi")
            w.loadUrl("https://appassets.androidplatform.net/assets/ai/index.html")
            claudeWeb = w; claudeBox.addView(w)
        }
        claudeBox.visibility = if (open) View.VISIBLE else View.GONE
        if (!open) hideKeyboard(claudeBox)
    }
    /** Opens the panel on [p] (claude, chatgpt, gemini, grok), or closes it if it's already showing that one. */
    fun openAi(p: String) {
        if (!Premium.allowAi()) return
        val same = getSharedPreferences("ai", MODE_PRIVATE).getString("current", "claude") == p
        if (claudeOpen && same) { toggleClaude(false); return }
        getSharedPreferences("ai", MODE_PRIVATE).edit().putString("current", p).apply()
        val w = claudeWeb
        toggleClaude(true)
        if (w != null && !same) w.evaluateJavascript("fmSetProvider('$p')", null)
    }
    fun aiCurrent() = getSharedPreferences("ai", MODE_PRIVATE).getString("current", "claude") ?: "claude"
    inner class ClaudeBridge(private val w: android.webkit.WebView) {
        private val a = this@MainActivity
        @android.webkit.JavascriptInterface fun providers(): String = JSONObject().apply {
            AiAgent.PROVIDERS.values.forEach { put(it.id, JSONObject().put("name", it.name).put("keyUrl", it.keyUrl).put("keyHelp", it.keyHelp)) }
        }.toString()
        @android.webkit.JavascriptInterface fun current() = aiCurrent()
        @android.webkit.JavascriptInterface fun setCurrent(p: String) = getSharedPreferences("ai", MODE_PRIVATE).edit().putString("current", p).apply()
        @android.webkit.JavascriptInterface fun hasKey(p: String) = AiAgent.key(a, p).isNotBlank()
        @android.webkit.JavascriptInterface fun setKey(p: String, k: String) = AiAgent.setKey(a, p, k)
        @android.webkit.JavascriptInterface fun model(p: String) = AiAgent.model(a, p)
        @android.webkit.JavascriptInterface fun setModel(p: String, m: String) = AiAgent.setModel(a, p, m)
        @android.webkit.JavascriptInterface fun models(p: String) {
            kotlin.concurrent.thread {
                val r = runCatching { AiAgent.models(a, p).toString() }
                val js = "fmModels(${r.isSuccess}, ${JSONObject.quote(r.getOrElse { it.message ?: it.toString() })})"
                runOnUiThread { runCatching { w.evaluateJavascript(js, null) } }
            }
        }
        @android.webkit.JavascriptInterface fun send(p: String, text: String) {
            if (AiAgent.running) return
            kotlin.concurrent.thread {
                AiAgent.send(a, p, text) { ev -> runOnUiThread { runCatching { w.evaluateJavascript("claudeEvent($ev)", null) } } }
            }
        }
        @android.webkit.JavascriptInterface fun stop() = AiAgent.stop()
        @android.webkit.JavascriptInterface fun reset() = AiAgent.reset()
        @android.webkit.JavascriptInterface fun close() = runOnUiThread { toggleClaude(false) }
        @android.webkit.JavascriptInterface fun toggleSize(): Boolean {
            claudeBig = !claudeBig
            runOnUiThread { claudeBox.layoutParams = (claudeBox.layoutParams as LinearLayout.LayoutParams).apply { height = claudeHeight() }; claudeBox.requestLayout() }
            return claudeBig
        }
        @android.webkit.JavascriptInterface fun openUrl(u: String) = runOnUiThread { newTab(u, false) }
    }

    // ---------------- Full screen (F11) ----------------
    /** The tab strip, navigation bar and its line: hidden in full screen. */
    private val chromeViews = mutableListOf<View>()
    /** The 1 dp line under the nav bar: drawn in the nav bar colour over tool pages, so their headers join it. */
    private var barLineView: View? = null
    private var fullscreen = false
    private lateinit var exitFull: TextView
    fun setFullscreen(on: Boolean, quiet: Boolean = false) {
        fullscreen = on
        chromeViews.forEach { it.visibility = if (on) View.GONE else View.VISIBLE }
        if (on) { storeBar.visibility = View.GONE; if (findBar.visibility == View.VISIBLE) hideFind() }
        val c = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
        if (on) {
            c.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            if (!quiet) { notice("Full screen. Press F11 or Back, or swipe down from the top, to leave."); flashExit() }
        } else {
            c.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            exitFull.visibility = View.GONE
        }
        updateFrameWidth()
    }
    // ---------------- Video full screen (a player's own ⛶ button) ----------------
    private lateinit var outerView: FrameLayout
    private var customView: View? = null
    private var customCb: android.webkit.WebChromeClient.CustomViewCallback? = null
    fun showCustomView(v: View, cb: android.webkit.WebChromeClient.CustomViewCallback) {
        hideCustomView()
        customView = v; customCb = cb
        v.setBackgroundColor(0xFF000000.toInt())
        outerView.addView(v, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setFullscreen(true, quiet = true)
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_USER
    }
    fun hideCustomView() {
        val v = customView ?: return
        customView = null
        outerView.removeView(v)
        customCb?.let { runCatching { it.onCustomViewHidden() } }; customCb = null
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        setFullscreen(false)
    }

    // ---------------- Pop-out video player (picture-in-picture) ----------------
    private var inPip = false
    private fun pipRatio(s: String): android.util.Rational {
        val (w, h) = s.split('x').map { it.toIntOrNull() ?: 0 }.let { (it.getOrNull(0) ?: 16) to (it.getOrNull(1) ?: 9) }
        val r = if (w > 0 && h > 0) w.toDouble() / h else 16.0 / 9
        val c = r.coerceIn(1 / 2.3, 2.3)
        return android.util.Rational((c * 1000).toInt(), 1000)
    }
    private fun pipParams(r: android.util.Rational): android.app.PictureInPictureParams {
        val pi = android.app.PendingIntent.getService(this, 77, Intent(this, PlaybackService::class.java).putExtra("cmd", "toggle"), android.app.PendingIntent.FLAG_IMMUTABLE)
        val act = android.app.RemoteAction(android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_media_pause), "Play / Pause", "Play or pause", pi)
        return android.app.PictureInPictureParams.Builder().setAspectRatio(r).setActions(listOf(act)).build()
    }
    /** Pop the playing video out into a small floating window (like Vivaldi's pop-out player). */
    fun popOutVideo(quietIfNone: Boolean = false) {
        if (!packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)) { if (!quietIfNone) notice("This phone doesn't support picture-in-picture"); return }
        val t = tab() ?: return
        fun go(r: android.util.Rational) { runCatching { enterPictureInPictureMode(pipParams(r)) }.onFailure { if (!quietIfNone) notice("Couldn't pop out the video: ${it.message}") } }
        if (t is BlinkTab) t.evaluate("window.__fmPip?__fmPip(true):''") { res ->
            val s = res?.trim('"') ?: ""
            if (s.isBlank()) { if (!quietIfNone) notice("There's no video on this page to pop out") } else go(pipRatio(s))
        } else if (t is GeckoTab) { t.pip(true); go(android.util.Rational(16, 9)) }
    }
    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        val hide = inPip || fullscreen
        chromeViews.forEach { it.visibility = if (hide) View.GONE else View.VISIBLE }
        if (::devKeys.isInitialized) devKeys.view.visibility = if (!inPip && DevKeys.enabled(this)) View.VISIBLE else View.GONE
        if (::gameKeys.isInitialized) gameKeys.view.visibility = if (!inPip && GameKeys.enabled(this)) View.VISIBLE else View.GONE
        if (inPip) { storeBar.visibility = View.GONE; if (findBar.visibility == View.VISIBLE) hideFind() }
        else tab()?.let { t -> if (t is BlinkTab) t.evaluate("window.__fmPip&&__fmPip(false)") {} else (t as? GeckoTab)?.pip(false) }
    }
    // ---------------- Floating video: a small window over every tab, tool and page ----------------

    private var miniTab: BrowserTab? = null
    private var miniPlaced = false
    private var dragDx = 0f
    private var dragDy = 0f
    private val miniScale = 0.4f
    private var miniW = 0
    private var miniH = 0
    private var resizeX = 0f
    private var resizeY = 0f
    private var resizeW = 0
    private var resizeH = 0
    private val miniBody: FrameLayout by lazy {
        FrameLayout(this).apply {
            // The video is clipped to the frame's inner rounded corners, so the frame's border always shows; the top is open under the title bar.
            clipChildren = true; clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, o: android.graphics.Outline) { o.setRoundRect(0, -dp(12), view.width, view.height, dp(5).toFloat()) }
            }
            setPadding(dp(1), 0, dp(1), dp(1))
        }
    }
    private val miniTitle: TextView by lazy {
        TextView(this).apply { setTextColor(pal.text); textSize = 12f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(dp(6), 0, dp(6), 0) }
    }
    private val miniIcon: android.widget.ImageView by lazy {
        android.widget.ImageView(this).apply { scaleType = android.widget.ImageView.ScaleType.FIT_CENTER; layoutParams = LinearLayout.LayoutParams(dp(14), dp(14)) }
    }
    /** The bottom-right corner: drag it to make the window bigger or smaller, the way a tab's shape follows its content. */
    private val miniGrip: TextView by lazy {
        TextView(this).apply {
            text = "\u25E2"; textSize = 13f; setTextColor(pal.muted); gravity = Gravity.CENTER
            contentDescription = "Resize video window"
            setOnTouchListener { _, e -> resizeMini(e); true }
        }
    }
    private val miniHost: LinearLayout by lazy {
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), 0, dp(2), 0)
            minimumHeight = dp(30)
            addView(miniIcon)
            addView(miniTitle, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(TextView(this@MainActivity).apply {
                text = "\u2197"; setTextColor(pal.muted); textSize = 13f; setPadding(dp(10), dp(4), dp(10), dp(4))
                contentDescription = "Back to the tab"; setOnClickListener { expandMini() }
            })
            addView(TextView(this@MainActivity).apply {
                // As the tab's ✕: no ripple, it turns red while pressed.
                text = "✕"; textSize = 13f; gravity = Gravity.CENTER; setPadding(dp(12), 0, dp(7), 0); minWidth = dp(40)
                setTextColor(android.content.res.ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_pressed), intArrayOf()),
                    intArrayOf(0xFFDA4453.toInt(), pal.muted)))
                contentDescription = "Stop floating the video"; setOnClickListener { stopMini() }
            })
            setOnTouchListener { _, e -> dragMini(e); true }
        }
        val dm = resources.displayMetrics
        miniW = (dm.widthPixels * miniScale).toInt(); miniH = (dm.heightPixels * miniScale).toInt()
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; elevation = dp(10).toFloat(); visibility = View.GONE
            // One frame for the whole window: the tab's fill and 1dp border, rounded like a tab, with no seam between title bar and video.
            val rr = dp(6).toFloat(); val half = dp(1) / 2
            background = android.graphics.drawable.LayerDrawable(arrayOf(
                GradientDrawable().apply { setColor(glassColor()); cornerRadius = rr },
                GradientDrawable().apply { setStroke(dp(1), pal.border); cornerRadius = rr })).apply { setLayerInset(1, half, half, half, half) }
            addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, WRAP_CONTENT))
            addView(miniBody, LinearLayout.LayoutParams(miniW, miniH))
        }
    }

    /** Resize from the corner: the page lays out at the new size, so its video fills the window again. */
    private fun resizeMini(e: android.view.MotionEvent) {
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> { resizeX = e.rawX; resizeY = e.rawY; resizeW = miniW; resizeH = miniH }
            android.view.MotionEvent.ACTION_MOVE -> sizeMini(resizeW + (e.rawX - resizeX).toInt(), resizeH + (e.rawY - resizeY).toInt())
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> miniTab?.view?.let { it.requestLayout(); it.invalidate() }
        }
    }

    private fun sizeMini(w: Int, h: Int) {
        val dm = resources.displayMetrics
        miniW = w.coerceIn(dp(180), dm.widthPixels); miniH = h.coerceIn(dp(140), dm.heightPixels)
        miniBody.layoutParams = LinearLayout.LayoutParams(miniW, miniH)
        miniBody.getChildAt(0)?.layoutParams = FrameLayout.LayoutParams(miniW - dp(2), miniH - dp(1))
        val host = miniHost
        host.layoutParams = FrameLayout.LayoutParams(miniW, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START)
        (host.parent as? View)?.let { p ->
            host.translationX = host.translationX.coerceIn(0f, (p.width - miniW).coerceAtLeast(0).toFloat())
            host.translationY = host.translationY.coerceIn(0f, (p.height - host.height).coerceAtLeast(0).toFloat())
        }
        host.requestLayout()
    }

    /** Float the playing video in a small window that stays over tabs, tools and pages. Other engines use the system window. */
    fun floatVideo() {
        val cur = tab()
        val t = (if (cur != null && Playback.isPlaying(cur.id)) cur else tabs.firstOrNull { Playback.isPlaying(it.id) }) ?: cur ?: return
        if (t !is BlinkTab) { popOutVideo(); return }
        // The page's own player fills the page; the window shows that page scaled down.
        t.evaluate("window.__fmPip?__fmPip(true):''") { res ->
            val s = res?.trim('"') ?: ""
            if (s.isBlank()) { notice("There's no video on this page to float"); return@evaluate }
            if (t === tab()) newTab(home, newSession = false)   // the window takes the front tab, so give the strip another page
            attachMini(t)
        }
    }

    /** The tab's own view moves into the window at full page size, scaled down, so the page keeps playing without reflowing. */
    private fun attachMini(t: BlinkTab) {
        stopMini()
        val dm = resources.displayMetrics
        val host = miniHost
        if (host.parent == null) window.decorView.findViewById<android.view.ViewGroup>(android.R.id.content)
            .addView(host, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START))
        val v = t.view
        (v.parent as? android.view.ViewGroup)?.removeView(v)
        // Laid out at the window's real size (no scaling): the page's video fills the window, and scaled video showed black.
        v.scaleX = 1f; v.scaleY = 1f; v.visibility = View.VISIBLE
        miniBody.removeAllViews()
        miniBody.addView(v, FrameLayout.LayoutParams(miniW - dp(2), miniH - dp(1)))
        miniBody.addView(miniGrip, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.BOTTOM or Gravity.END))
        miniIcon.setImageBitmap(t.icon)
        miniTitle.text = t.title.ifBlank { "Video" }
        miniTab = t
        if (!miniPlaced) {
            host.translationX = (dm.widthPixels - dm.widthPixels * miniScale - dp(12)).toFloat()
            host.translationY = dm.heightPixels * 0.45f
            miniPlaced = true
        }
        host.visibility = View.VISIBLE
        host.bringToFront()
    }

    /** Drag the window by its title bar, keeping it on screen. */
    private fun dragMini(e: android.view.MotionEvent) {
        val h = miniHost
        val p = h.parent as? View ?: return
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> { dragDx = e.rawX - h.translationX; dragDy = e.rawY - h.translationY }
            android.view.MotionEvent.ACTION_MOVE -> {
                h.translationX = (e.rawX - dragDx).coerceIn(0f, (p.width - h.width).coerceAtLeast(0).toFloat())
                h.translationY = (e.rawY - dragDy).coerceIn(0f, (p.height - h.height).coerceAtLeast(0).toFloat())
            }
        }
    }

    /** Stop floating: the video goes back to its tab, which keeps playing (in front if it is the current tab, else behind). */
    private fun stopMini() {
        val t = miniTab ?: return
        miniTab = null
        miniHost.visibility = View.GONE
        miniBody.removeAllViews()
        val v = t.view
        v.scaleX = 1f; v.scaleY = 1f; v.visibility = View.VISIBLE
        (v.parent as? android.view.ViewGroup)?.removeView(v)
        t.evaluate("window.__fmPip&&__fmPip(false)") {}
        if (tabs.getOrNull(current) === t) {
            frame.addView(v, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            v.bringToFront()
        } else {
            parkHolder.addView(v, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
    }

    /** Back to the video's tab, in front. */
    private fun expandMini() {
        val t = miniTab ?: return
        stopMini()
        val i = tabs.indexOf(t)
        if (i >= 0) switchTo(i)
    }

    /** Leaving the app with a video playing: pop it out, as Chrome and Vivaldi do. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (getSharedPreferences("prefs", MODE_PRIVATE).getBoolean("autoPip", true) && tab()?.let { Playback.isPlaying(it.id) } == true) popOutVideo(quietIfNone = true)
    }

    private val hideExit = Runnable { if (::exitFull.isInitialized) exitFull.animate().alpha(0f).withEndAction { exitFull.visibility = View.GONE }.duration = 250 }
    private fun flashExit() {
        if (!::exitFull.isInitialized) return
        exitFull.removeCallbacks(hideExit)
        exitFull.alpha = 1f; exitFull.visibility = View.VISIBLE
        exitFull.postDelayed(hideExit, 3500)
    }

    // ---------------- Desktop site ----------------
    private fun desktopDefault() = getSharedPreferences("prefs", MODE_PRIVATE).getBoolean("desktopDefault", false)
    private fun desktopFor(e: Engine) = if (e == Engine.GECKO) Personality.FIREFOX else Personality.CHROME
    private fun phoneFor(e: Engine) = if (e == Engine.GECKO) Personality.FIREFOX_PHONE else Personality.PHONE
    /** Ask sites for their desktop (or phone) version in this tab, and reload. */
    private fun toggleDesktop() {
        val t = tab() ?: return
        t.personality = if (t.personality.isDesktop) phoneFor(t.engine) else desktopFor(t.engine)
        t.applySettings(); t.reload(false); renderTabs()
        notice(if (t.personality.isDesktop) "Desktop site: this tab now asks for desktop pages" else "Phone site: this tab now asks for mobile pages")
    }
    private lateinit var devKeys: DevKeys
    private lateinit var gameKeys: GameKeys
    private fun toggleGameKeys() {
        val on = !GameKeys.enabled(this); GameKeys.setEnabled(this, on)
        gameKeys.view.visibility = if (on) View.VISIBLE else View.GONE
        if (on) { tab()?.view?.let { v -> v.isFocusableInTouchMode = true; v.requestFocus() }; hideKeyboard(urlBar) }
        notice(if (on) "Gaming keyboard on. Hold keys as on a PC keyboard; tap the game first if it doesn't respond." else "Gaming keyboard off")
    }
    private fun toggleDevKeys() {
        val on = !DevKeys.enabled(this); DevKeys.setEnabled(this, on)
        devKeys.view.visibility = if (on) View.VISIBLE else View.GONE
        notice(if (on) "Developer keyboard on. Ctrl, Alt, Shift and Win apply to the next key; long-press one to lock it." else "Developer keyboard off")
    }
    private lateinit var storeBar: LinearLayout
    private var storeBarUrl = ""
    private val storeRouted = HashMap<String, String>()
    private val zoomHost = HashMap<String, String>()
    private lateinit var refresher: androidx.swiperefreshlayout.widget.SwipeRefreshLayout

    // ---------------- Tab bar colour (like Vivaldi) ----------------
    private fun tabBarMode(): String = getSharedPreferences("prefs", MODE_PRIVATE).getString("tabBar", "theme") ?: "theme"
    private fun loggedOutTabOn() = getSharedPreferences("prefs", MODE_PRIVATE).getBoolean("loggedOutTab", false)
    private fun setTabBarMode(m: String) { getSharedPreferences("prefs", MODE_PRIVATE).edit().putString("tabBar", m).apply(); rebuildStrip() }
    private val TAB_COLORS = linkedMapOf("Blue" to "#1d6fa5", "Purple" to "#6c3483", "Green" to "#1e7a4a", "Red" to "#a93226",
        "Orange" to "#c0611a", "Teal" to "#117a7a", "Graphite" to "#3b4045", "Paper" to "#e8e6e1")

    /** The colour of the status bar strip, tab bar and the tabs that aren't open. */
    fun stripColor(): Int = when (val m = tabBarMode()) {
        "theme" -> pal.tabBar
        "accent" -> darken(pal.accent, 0.82f)
        "page" -> tab()?.themeColor ?: pal.alt
        else -> runCatching { android.graphics.Color.parseColor(m) }.getOrDefault(pal.alt)
    }
    private fun darken(c: Int, f: Float) = android.graphics.Color.rgb((android.graphics.Color.red(c) * f).toInt(), (android.graphics.Color.green(c) * f).toInt(), (android.graphics.Color.blue(c) * f).toInt())
    private fun isLight(c: Int) = androidx.core.graphics.ColorUtils.calculateLuminance(c) > 0.45
    /** Text/icon colour that reads on the strip; [muted] for tabs that aren't open. */
    private fun onStrip(muted: Boolean): Int {
        if (tabBarMode() == "theme") return if (muted) pal.muted else pal.text
        val base = if (isLight(stripColor())) 0xFF1B1E20.toInt() else 0xFFF5F7F8.toInt()
        return if (muted) androidx.core.graphics.ColorUtils.setAlphaComponent(base, 0xB8) else base
    }
    /** Repaint the strip when the colour changes (tab switch, page colour, setting). */
    private fun applyStripColor() {
        if (!::tabRow.isInitialized) return
        val c = stripColor()
        if (c == shownStripColor) return
        rebuildStrip()
    }
    private fun rebuildStrip() {
        if (!::tabRow.isInitialized) return
        val c = stripColor(); shownStripColor = c
        stripFill.color = c; statusFill.color = c; stripBg?.invalidateSelf(); chromeBg?.invalidateSelf()
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = isLight(c)
        // New-tab buttons: rebuild in place with the new colours.
        newTabBtns.toList().forEach { b ->
            val parent = b.parent as? FrameLayout ?: return@forEach
            val lp = b.layoutParams; val idx = parent.indexOfChild(b); parent.removeView(b); newTabBtns.remove(b)
            parent.addView(newTabGroup(), idx, lp)
        }
        renderTabs()
    }

    private var reloadBtn: TextView? = null
    /** A page is loading (tool busy states are not page loads, so they keep the refresh button). */
    private fun isPageLoading(t: BrowserTab): Boolean = tools[t.id] == null && t.progress < 100

    override fun onTabChanged(tab: BrowserTab) {
        if (tab.progress >= 100 && (tab.muted || tab.volume < 1f)) tab.applyVolume()
        if (tab === tab()) storeCheck(tab)
        // Per-site text size: applied when a tab arrives on a different site.
        val h = tab.url.takeIf { it.startsWith("http") }?.let { runCatching { Uri.parse(it).host }.getOrNull() }?.removePrefix("www.")
        if (h != null && zoomHost[tab.id] != h) {
            zoomHost[tab.id] = h
            val z = SitePerms.zoom(this, h) ?: 100
            if (tab.textZoom != z) runCatching { tab.textZoom = z }
        }
        if (tab === tab() && tabBarMode() == "page") applyStripColor()
        // History: one visit per finished page load; the title is filled in when it arrives.
        if (tab.progress >= 100 && tab.url.startsWith("http") && !tab.isPrivate) {
            if (visitedKey[tab.id] != tab.url) { visitedKey[tab.id] = tab.url; if (Personas.savesHistory(this, tab.session)) History.visit(tab.url, tab.title, Personas.ownerOf(this, tab.session)) }
            else History.title(tab.url, tab.title)
        }
        if (tab === tab()) {
            if (!urlBar.hasFocus()) urlBar.setText(shownUrl(tab.url))
            showProgress(tab.progress)
            // The refresh button stops a page that is still loading.
            reloadBtn?.apply {
                text = if (isPageLoading(tab)) "\uf04d" else "\uf2f9"
                contentDescription = if (isPageLoading(tab)) "Stop" else "Reload"
            }
            // Tool pages have no line under the nav bar: their header joins it.
            barLineView?.visibility = if (tools.containsKey(tab.id) && tab.pageHasHeader) View.GONE else View.VISIBLE
            loadTint?.setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(if (tab.loadProblem) pal.negative else pal.accent, 0x48))
            if (tab.progress >= 100 && ::refresher.isInitialized) refresher.isRefreshing = false
            showSecurity(tab.url)
            showStar(tab.url)
            showKey(tab)
            tab.icon?.let { ic -> if (Bookmarks.isBookmarked(tab.url)) Bookmarks.setIcon(tab.url, ic) }
            backBtn?.alpha = if (tab.canGoBack()) 1f else 0.35f
            fwdBtn?.alpha = if (tab.canGoForward()) 1f else 0.35f
        }
        renderTabs()
    }

    /** Open a tab. [session] null = same login as the current tab (or new if none). */
    fun newTab(url: String?, newSession: Boolean, engine: Engine? = null, session: String? = null): BrowserTab {
        val s = session ?: if (newSession) "${nextSession++}" else tab()?.session ?: mainSession()
        val prev = tab()
        // The Speed Dial is an app page, drawn by Blink.
        val toolDef = Tools.forUrl(url)
        val t = makeTab(if (Dial.isDial(url) || toolDef != null) Engine.BLINK else engine ?: prev?.engine ?: Engine.BLINK, s)
        if (prev != null) { t.personality = prev.personality; t.screen = prev.screen; t.scrolled = prev.scrolled }
        if (t.personality.engine != t.engine) t.personality = if (t.personality.isDesktop) desktopFor(t.engine) else phoneFor(t.engine)
        if (desktopDefault() && !t.personality.isDesktop) t.personality = desktopFor(t.engine)
        if (toolDef != null) { t.screen = FakeScreen.OFF; t.scrolled = false }   // a tool fills the phone, never a fake screen
        if (toolDef != null && t is BlinkTab) attachTool(t, toolDef, url!!)
        tabs.add(t); switchTo(tabs.lastIndex)
        t.applySettings()
        if (url != null) t.load(tools[t.id]?.startUrl() ?: url)
        return t
    }

    // ---------------- Tools as tabs (Server files, SQL Editor, …) ----------------
    /** The tool living in each tool tab, by tab id. */
    val tools = HashMap<String, WebTool>()
    private lateinit var toolStrip: LinearLayout
    private var navBar: LinearLayout? = null
    /** The address bar is showing over a tool's own toolbar (its title was tapped). */
    private var addressOverTool = false

    /**
     * Your usual logins: the one cookie jar normal tabs share, kept from launch to launch, so you
     * stay signed in to what you sign in to until you sign out. (Separate-login tabs and personas
     * have jars of their own.)
     */
    private fun flushCookies() = runCatching {
        tabs.filter { it is BlinkTab && !it.isPrivate }.map { it.session }.distinct().forEach { s ->
            if (BlinkTab.profilesSupported) androidx.webkit.ProfileStore.getInstance().getProfile(BlinkTab.profileName(s))?.cookieManager?.flush()
        }
        android.webkit.CookieManager.getInstance().flush()
    }
    fun mainSession(): String {
        val prefs = getSharedPreferences("prefs", MODE_PRIVATE)
        prefs.getString("mainSession", null)?.let { return it }
        // First run of this version: the jar your current tabs use is the one with your logins.
        val s = tabs.firstOrNull { !it.isPrivate && !it.session.startsWith("u") }?.session ?: "1"
        prefs.edit().putString("mainSession", s).apply()
        s.toIntOrNull()?.let { if (it >= nextSession) nextSession = it + 1 }
        return s
    }

    /** Open tool [id] (firmament://id) as a tab, or switch to the one already open. */
    fun openTool(id: String, topic0: String? = null, extras: android.os.Bundle? = null) {
        var d = Tools.byId(id) ?: return
        var topic = topic0
        // The Toolbox opened at one of its tools (an old link) is that tool, in a tab of its own.
        if (topic == null) topic = extras?.getString("tab")   // Network Tools' old "tab" extra
        Tools.part(d, topic?.substringBefore('&'))?.let { p -> d = p; if (topic == p.topic) topic = null }
        // A page made of parts, opened bare: All tools, at that group.
        d.partsGroup?.let { g -> d = Tools.byId("toolbox")!!; topic = g }
        val open = if (d.multi) -1 else tabs.indexOfFirst { tools[it.id]?.defId == d.id }
        if (open >= 0 && splitOther !== tabs[open]) {
            if (urlBar.hasFocus()) { urlBar.clearFocus(); hideKeyboard(urlBar) }
            switchTo(open)
            val tool = tools[tabs[open].id]
            if (extras != null || topic != null) tool?.onNewIntent(Intent().apply { extras?.let { putExtras(it) }; if (topic != null) putExtra("topic", topic) })
            if (topic != null) tabs[open].load(Tools.pageUrl("firmament://${d.id}#$topic")!!)
            return
        }
        pendingToolExtras = extras
        val addr = "firmament://${d.id}" + (topic?.let { "#$it" } ?: "")
        if (urlBar.hasFocus()) { urlBar.clearFocus(); hideKeyboard(urlBar) }
        newTab(addr, newSession = false, engine = Engine.BLINK)
        pendingToolExtras = null
        if (!urlBar.hasFocus()) urlBar.setText(Tools.display(addr))
    }
    private var pendingToolExtras: android.os.Bundle? = null

    /**
     * A firmament:// address, from anywhere (typed, a bookmark, a Speed Dial tile, a link):
     * firmament://pixel-editor, firmament://password-maker, firmament://speed-dial…
     */
    fun openFirmament(u: String) {
        val n = u.substringAfter(':').trimStart('/').substringBefore('#').substringBefore('?').lowercase()
        if (n == "welcome") { tab()?.takeIf { it.engine == Engine.BLINK }?.load(WELCOME_URL) ?: newTab(WELCOME_URL, false, Engine.BLINK); return }
        if (n in setOf("speed-dial", "speeddial", "home", "start", "newtab", "new-tab")) { tab()?.takeIf { it.engine == Engine.BLINK }?.load(Dial.URL) ?: newTab(Dial.URL, false, Engine.BLINK); return }
        val (d, topic) = Tools.resolve(u) ?: run { notice("No Firmament page called “$n”. Try firmament://help"); return }
        openTool(d.id, topic)
    }
    /** Open an address a tool's page asked for: Firmament's own pages as tools, the rest in a tab. */
    private fun openAddress(u: String) {
        if (u.startsWith("firmament:", true) || Tools.isTool(u)) Tools.resolve(u)?.let { (d, t) -> openTool(d.id, t) } ?: openFirmament(u)
        else newTab(u, newSession = false)
    }

    private fun attachTool(t: BlinkTab, d: Tools.Def, url: String) {
        val tool = d.make(this)
        tool.defId = d.id
        val topic = Tools.resolve(url)?.second ?: d.topic
        tool.intent = Intent().apply { pendingToolExtras?.let { putExtras(it) }; if (topic != null) putExtra("topic", topic) }
        tool.closer = { closeTool(t) }; tool.inTab = true
        // As the tools' own windows had: previews of the local server (http://127.0.0.1) inside the
        // tool's https page, and media without a tap. Safe here: a tool tab never leaves Firmament's pages.
        t.web.settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        t.web.settings.mediaPlaybackRequiresUserGesture = false
        tool.attach(t.web)
        tools[t.id] = tool
        // A tool tab stays on Firmament's own page: other addresses open in a tab of their own.
        t.navGuard = { u ->
            if (Tools.forUrl(u)?.page == tool.page) false
            else { runOnUiThread { openAddress(u) }; true }
        }
    }

    /** Close a tool's tab and go back to the tab before it. */
    private fun closeTool(t: BrowserTab) {
        val i = tabs.indexOf(t); if (i < 0) return
        closeTab(t)
    }

    /** The page set its toolbar (or the tab in front changed): show it in place of the navigation bar. */
    fun toolbarChanged(tool: WebTool) { if (tab()?.let { tools[it.id] } === tool) applyToolStrip() }

    private fun applyToolStrip() {
        val bar = navBar ?: return
        val tool = tab()?.let { tools[it.id] }
        val items = tool?.toolbar
        val on = items != null && !addressOverTool
        for (i in 0 until bar.childCount) {
            val c = bar.getChildAt(i)
            if (c === menuBtn) continue
            if (c === toolStrip) { c.visibility = if (on) View.VISIBLE else View.GONE; continue }
            if (on) { if (c.getTag(R.id.fm_nav_vis) == null) c.setTag(R.id.fm_nav_vis, c.visibility); c.visibility = View.GONE }
            else (c.getTag(R.id.fm_nav_vis) as? Int)?.let { v -> c.visibility = v; c.setTag(R.id.fm_nav_vis, null) }
        }
        if (!on) return
        toolStrip.removeAllViews()
        val fa = Fa.font(this)
        for (k in 0 until items!!.length()) {
            val item = items.optJSONObject(k) ?: continue
            val id = item.optString("id"); val enabled = !item.optBoolean("disabled")
            val v: View = if (item.has("text")) TextView(this).apply {
                // The title: what the tool is showing (tap for the address bar).
                text = item.optString("text"); setTextColor(pal.text); textSize = 15f; setTypeface(typeface, android.graphics.Typeface.BOLD)
                setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.MIDDLE; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), 0, dp(6), 0); contentDescription = item.optString("label", text.toString())
                setOnClickListener { showAddressOverTool() }
                layoutParams = LinearLayout.LayoutParams(0, MATCH_PARENT, 1f)
            } else iconButton(item.optString("glyph"), item.optString("label")) {
                tool!!.web.evaluateJavascript("window.fmToolbar && fmToolbar(${JSONObject.quote(id)})", null)
            }.apply {
                typeface = fa
                if (item.has("color")) setTextColor(android.graphics.Color.parseColor(item.optString("color")))
                if (item.optBoolean("on")) setTextColor(pal.accent)
                isEnabled = enabled; alpha = if (enabled) 1f else 0.35f
                setOnLongClickListener { notice(item.optString("label")); true }
            }
            toolStrip.addView(v)
        }
    }

    /** Tapping a tool's title brings the address bar back until it's done with. */
    private fun showAddressOverTool() {
        addressOverTool = true; applyToolStrip()
        urlBar.requestFocus(); urlBar.selectAll()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(urlBar, 0)
    }

    /** What the address bar shows for a page (firmament://files for a tool, blank for Speed Dial). */
    private fun shownUrl(u: String) = if (Dial.isDial(u)) "" else Tools.display(u)

    /** A Blink tab's page process died: put a fresh view in its place and reload. */
    fun replaceDeadTab(dead: BlinkTab) = runOnUiThread {
        val i = tabs.indexOf(dead); if (i < 0) return@runOnUiThread
        val t = BlinkTab(this, dead.id + "r", dead.session)
        t.personality = dead.personality; t.screen = dead.screen; t.scrolled = dead.scrolled; t.group = dead.group
        tabs[i] = t
        if (splitOther === dead) splitOther = t
        (dead.view.parent as? android.view.ViewGroup)?.let { p -> val at = p.indexOfChild(dead.view); p.removeView(dead.view); if (p === frame || p === otherPane) p.addView(t.view, at.coerceAtLeast(0)) }
        runCatching { dead.destroy() }
        t.applySettings(); if (dead.url.isNotEmpty()) t.load(dead.url)
        if (i == current) { current = -1; switchTo(i) } else renderTabs()
        notice("Android closed a page to save memory; reloaded it.")
    }

    /** A Gecko tab whose session GeckoView opens (an add-on's tabs.create). */
    fun newExtensionTab(): GeckoTab {
        val prev = tab()
        val t = GeckoTab(this, "t${nextTabId++}", prev?.session?.takeIf { !it.startsWith("p") } ?: mainSession(), deferOpen = true)
        t.personality = Personality.FIREFOX
        tabs.add(t); switchTo(tabs.lastIndex)
        runCatching { t.applySettings() }
        return t
    }

    override fun openPopup(from: BrowserTab): BlinkTab {
        val t = BlinkTab(this, "t${nextTabId++}", from.session)
        t.personality = from.personality; t.screen = from.screen; t.scrolled = from.scrolled
        t.openerId = from.id
        t.applySettings()
        tabs.add(current + 1, t); switchTo(current + 1)
        return t
    }

    fun switchTo(i: Int) {
        if (i !in tabs.indices) return
        hideSelectionMenu()
        if (miniTab != null && tabs[i] === miniTab) stopMini()   // switching to the floating video's tab brings it back
        Notifier.unseen.remove(tabs[i].id)
        if (splitOther != null && tabs[i] === splitOther) { activatePane(otherPane); return }
        // A picture of the tab we're leaving, for the tab overview.
        tabs.getOrNull(current)?.takeIf { it !== tabs[i] }?.let { snapThumb(it) }
        if (current != i) (tabs.getOrNull(current) as? GeckoTab)?.takeIf { !Playback.isPlaying(it.id) }?.setActive(false)
        if (current != i) tabs.getOrNull(current)?.let { tools[it.id] }?.onHidden()
        current = i
        History.activeOwner = Personas.ownerOf(this, tabs[i].session)
        (tabs[i] as? GeckoTab)?.setActive(true)
        applyStripColor()
        val t = tabs[i]
        // A tab that is playing media is never detached: detaching a WebView pauses its page, which is what stalled
        // video on every tab switch. Such tabs stay in the frame underneath the tab in front, which is raised.
        for (idx in frame.childCount - 1 downTo 0) {
            val c = frame.getChildAt(idx)
            val owner = tabs.firstOrNull { it.view === c }
            if (c === t.view || (owner != null && owner !== t && keepsMedia(owner.id))) continue
            frame.removeViewAt(idx)
        }
        frame.screen = t.screen; frame.fill = t.scrolled || Settings.fillPhone(this)
        val front = t.view
        if (front.parent === frame) front.bringToFront()
        else { (front.parent as? android.view.ViewGroup)?.removeView(front); frame.addView(front) }
        front.visibility = android.view.View.VISIBLE
        urlBar.setText(shownUrl(t.url))
        onTabChanged(t)
        updateFrameWidth()
        tools[t.id]?.onShown()
        applyToolStrip()
    }

    override fun closeTab(tab: BrowserTab) {
        val i = tabs.indexOf(tab); if (i < 0) return
        if (splitOther != null && (tab === splitOther || tab === tab())) exitSplit()
        if (miniTab === tab) stopMini()
        thumbs.remove(tab.id)
        tabs.removeAt(i)
        if (!tab.isPrivate) History.closedTab(tab.url, tab.title, tab.session, tab.engine)
        (tab.view.parent as? android.view.ViewGroup)?.removeView(tab.view); tab.destroy()
        tools.remove(tab.id)?.destroy()
        if (tabs.isEmpty()) { newTab(home, newSession = false); return }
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
        t.scrolled = on; frame.fill = on || Settings.fillPhone(this)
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
        val url0 = when {
            s.matches(Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:.*")) && !s.contains(' ') && !s.matches(Regex("(?i)^[^/:]+\\.localhost:\\d+.*")) -> s
            Regex("(?i)^([^/:]+\\.)?localhost([:/].*)?$").matches(s) || s.startsWith("127.0.0.1") -> "http://$s"
            s.contains('.') && !s.contains(' ') -> "https://$s"
            s.startsWith("localhost") -> "http://$s"
            else -> Settings.searchUrl(this, s)
        }
        val url = DevServer.localHttp(url0) ?: url0
        // firmament://files and friends: Firmament's own tools, as tabs.
        if (url.startsWith("firmament:", true)) { urlBar.clearFocus(); hideKeyboard(urlBar); openFirmament(url); return }
        // Gecko can't show app pages: the Speed Dial opens in a Blink tab with the same login.
        if (Dial.isDial(url) && tab()?.engine == Engine.GECKO) newTab(url, false, Engine.BLINK, tab()?.session)
        else tab()?.load(url)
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

    // ---------------- ⋮ menu (categories with Font Awesome icons, Kali-style grouping) ----------------

    private fun versionName(): String = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: ""

    private fun start(cls: Class<*>, topic: String? = null) {
        Tools.byActivity(cls)?.let { openTool(it.id, topic); return }
        startActivity(Intent(this, cls).apply { if (topic != null) putExtra("topic", topic) })
    }

    /** Make sure the local server is up (off the UI thread), then run [then] on the UI thread. */
    private fun withServer(then: () -> Unit) {
        if (!DevServer.available) { notice("This build doesn't include PHP/MariaDB. Install a release APK from GitHub.", true); return }
        notice("Starting local server…")
        kotlin.concurrent.thread {
            try { DevServer.ensureWeb(); runOnUiThread { DevServerService.ensure(this); then() } }
            catch (e: Exception) { runOnUiThread { notice("Server didn't start: ${e.message?.take(300)}", true) } }
        }
    }
    /** Create a project from a template, then serve and open it. */
    private fun newFromTemplate(template: String) {
        if (!DevServer.available) { notice("This build doesn't include PHP/MariaDB. Install a release APK from GitHub.", true); return }
        notice("Creating ${template}… (files, database, tables)")
        kotlin.concurrent.thread {
            try {
                val name = DevServer.freeName(DevServer.defaultSiteName(template))
                DevServer.createFromTemplate(name, template)
                DevServer.start(name)
                runOnUiThread {
                    DevServerService.ensure(this)
                    newTab("http://127.0.0.1:${DevServer.WEB_PORT}/", false, Engine.BLINK)
                    notice("Project “$name” is running. Edit it in Local Server › Projects.", true)
                }
            } catch (e: Exception) { runOnUiThread { notice("Couldn't create it: ${e.message?.take(300)}", true) } }
        }
    }

    private fun netTool(tab: String) = startActivity(Intent(this, NetToolsActivity::class.java).putExtra("tab", tab))

    private fun openLocal(path: String) = withServer { newTab("http://127.0.0.1:${DevServer.WEB_PORT}$path", false, Engine.BLINK) }

    /** The F menu, in the order it was settled: Browse, Identity & Passwords, Messaging, Developer, AI Assistant, Extensions, Settings & Help. */
    private fun menu(): List<MenuCategory> {
        val flat = menuFlat()
        val all = flat.flatMap { it.entries }
        val placed = HashSet<MenuEntry>()
        fun cat(title: String): MenuCategory? = flat.firstOrNull { it.title == title }
        // A label ending in * matches by its start, for labels that carry a host or a port.
        fun find(l: String): MenuEntry? =
            if (l.endsWith("*")) all.firstOrNull { it.label.startsWith(l.dropLast(1)) } else all.firstOrNull { it.label == l }
        fun pick(vararg labels: String): List<MenuEntry> = labels.mapNotNull { l -> find(l)?.also { placed += it } }
        fun heads(vararg parts: Pair<String, List<MenuEntry>>): List<MenuEntry> =
            parts.flatMap { (h, es) -> es.map { it.inGroup(h) } }
        fun sub(icon: String, title: String, entries: List<MenuEntry>) = MenuCategory(icon, title, entries)

        val identity = MenuCategory("\uf0c0", "Identity & Passwords", heads(
            "Personas" to pick("New tab as\u2026", "Open this page as\u2026", "Manage personas"),
            "Passwords" to pick("Fill login on this page", "Saved passwords", "Password maker", "Offer to save passwords")))

        val developer = MenuCategory("\uf552", "Developer", emptyList(), children = listOf(
            sub("\uf0ac", "Website", heads(
                "Build" to pick("Dev Studio", "Site Builder", "Blank page · code editor", "Scratchpad"),
                "Sites" to pick("Sites", "New site from template", "App installer"))),
            sub("\uf233", "Server", heads(
                "Local server" to pick("Open localhost*", "Server", "Server logs", "Pretend HTTPS", "Legacy PHP", "Show PHP warnings in pages"),
                "Database" to pick("SQL Editor", "Search & replace URLs", "Database password..."),
                "Mail" to pick("Mail server settings", "Local mail"))),
            sub("\uf0ee", "Deploy", heads("Deploy" to pick("Deploy a site or files\u2026", "Git", "Clone a Git repository\u2026"))),
            sub("\uf002", "Inspect", heads(
                "Page" to pick("View source", "Audit this page", "Measure & pick colours", "Inspector (Eruda)", "Pick element → Dev Studio", "Remote debugging (USB)"),
                "Network" to pick("Network panel", "Identify network", "Speed test", "Ping", "Traceroute", "DNS lookup", "HTTP timing", "HTTP client", "Port check", "Traffic capture"))),
            sub("\uf390", "Emulate", heads(
                "Engine" to pick("Rendering engine", "Browser identity"),
                "Screen" to pick("Fake screen", "View mode", "Frame", "Precise mode"),
                "Page" to pick("Force dark pages"))),
            sub("\uf7d9", "Toolbox", heads(
                "Media" to pick("Media Grabber"),
                "Keyboards" to pick("Gaming keyboard", "Developer keyboard"),
                "Scan" to pick("Barcode & QR scanner"),
                "Convert" to pick("Encode / Decode", "Crypto", "Data"),
                "Design" to pick("Color Studio", "CSS units", "Lorem ipsum", "Case converter", "Pixel editor")))))

        val messaging = MenuCategory("\uf0e0", "Messaging", emptyList(), children = listOfNotNull(cat("Email"), cat("Qeholia Chat"), cat("Send / Receive Files")),
            count = { MailWatch.total(this) + QeholiaWatch.unread(this) })
        val ai = cat("AI Assistant")?.let { c -> placed += c.entries; c.withEntries(groupEntries(c)) }
        val ext = cat("Extensions")?.let { c -> placed += c.entries; c.withEntries(groupEntries(c)) }
        val settings = MenuCategory("\uf013", "Settings & Help", heads(
            "About" to pick("About Firmament", "Firmament Premium", "Legal & licences", "Help & guide", "Buy me a coffee"),
            "Look & Feel" to pick("Theme", "Tab bar colour", "Tab accents", "App icon", "Menu button icon", "Nav bar & extra tool bar"),
            "Browsing" to pick("Home page", "Search engine", "Desktop sites by default", "Pop out videos when leaving", "Spell check in pages", "Android spell checker"),
            "Privacy" to pick("HTTPS-only mode", "Block third-party cookies", "Clear browsing data on exit", "Clear all cookies and site data"),
            "Security" to pick("PIN lock", "Lock now"),
            "Your settings" to pick("Export my settings\u2026", "Import settings\u2026"),
            "Diagnostics" to pick("Benchmark")))
        // Built last, so anything not placed above lands here under More rather than disappearing.
        // Bookmarks is taken whole: its entries include the saved bookmarks and folders, whose titles are not fixed.
        val bookmarks = cat("Bookmarks")?.let { c -> placed += c.entries; c.withEntries(groupEntries(c)) }
        // Library sits between Bookmarks and Identity & Passwords, with three headed groups like Bookmarks.
        val library = MenuCategory("\uf02d", "Library", heads(
            "Reading" to pick("Reading list", "Feeds"),
            "Saved" to pick("Notes", "Saved sessions"),
            "Recent" to pick("History", "Downloads")))
        val browse = MenuCategory("\uf0ac", "Browse", heads(
            "Tabs" to pick("New tab", "New tab in group", "New private tab", "New tab · separate login", "Tab overview", "Split screen"),
            "This page" to pick("Reader view", "Find in page", "Translate page", "Text size", "Full screen", "Pop out video", "Desktop site", "Share page", "Screenshot", "Print", "Save page", "Hard reload (keep login)", "Open in installed browser"),
            "Protection" to pick("Block ads & trackers", "Allow ads on*", "Site settings"),
            "More" to all.filter { it !in placed }))
        // Learn sits between Developer and AI Assistant. Its walkthroughs are not in the other categories.
        val learn = MenuCategory("", "Learn", listOf(
            MenuEntry("Build a forum", icon = "", hint = "PHP · SQL · CSS, step by step") { start(LearnForumActivity::class.java) }))
        // The account sits at the bottom: the signed-in username, or a way to sign in on the Account page.
        val account = MenuCategory("\uf007", AccountTool.signedInAs(this) ?: "Sign in to your account", emptyList(),
            action = { openFirmament("firmament://account") })
        return listOfNotNull(browse, bookmarks, library, identity, messaging, developer, learn, ai, ext, settings, account)
    }

    /** Headings inside each submenu. Items not listed keep their place under [fallback]. */
    private fun groupEntries(c: MenuCategory): List<MenuEntry> {
        val (groups, fallback) = when (c.title) {
            "Browse" -> linkedMapOf("Tabs" to listOf("New tab", "New tab in group", "New tab · separate login", "New private tab", "Tab overview", "Split screen", "History"),
                "This page" to listOf("Desktop site", "Text size", "Full screen", "Pop out video", "Reader view", "Translate page", "Find in page", "Screenshot", "Share page", "Hard reload (keep login)", "Print", "Save page"),
                "Library" to listOf("Reading list", "Notes", "Feeds", "Saved sessions"),
                "Protection" to listOf("Block ads & trackers") + listOfNotNull(pageHost()?.let { "Allow ads on $it" }) + "Site settings",
                "Elsewhere" to listOf("Downloads", "Open in installed browser")) to null
            "Bookmarks" -> linkedMapOf("Manage" to listOf("Edit this bookmark", "Bookmark this page", "Add to Speed Dial", "Manage bookmarks")) to "Your bookmarks"
            "Extensions" -> linkedMapOf("Manage" to listOf("Manage extensions", "Get Firefox add-ons", "Get Chrome extensions", "Get userscripts")) to "Add-on buttons"
            "Passwords" -> linkedMapOf("This page" to listOf("Fill login on this page"), "Manage" to listOf("Saved passwords", "Password maker"),
                "Options" to listOf("Offer to save passwords")) to null
            "Display" -> linkedMapOf("Engine" to listOf("Rendering engine", "Browser identity"),
                "Screen" to listOf("Fake screen", "View mode", "Frame", "Precise mode"), "Page" to listOf("Force dark pages")) to null
            "Build Website" -> linkedMapOf("Build" to listOf("Dev Studio", "Site Builder"), "Blank pages" to listOf("Blank page · code editor", "Scratchpad")) to null
            "Local Server" -> linkedMapOf("Sites" to listOf("Sites", "App installer", "New site from template", "Legacy PHP", "Pretend HTTPS", "Show PHP warnings in pages"), "Server" to listOf("Server", "Server logs")) to "Server"
            "Network Tools" -> linkedMapOf("This network" to listOf("Identify network", "Speed test"),
                "Reach a host" to listOf("Ping", "Traceroute", "DNS lookup", "Port check"),
                "HTTP" to listOf("HTTP timing", "HTTP client"), "Watch" to listOf("Traffic capture")) to null
            "Toolbox" -> linkedMapOf("Media" to listOf("Media Grabber"), "Keyboard" to listOf("Gaming keyboard", "Developer keyboard"), "Scan" to listOf("Barcode & QR scanner"), "Convert" to listOf("Encode / Decode", "Crypto", "Data"), "Design" to listOf("Color Studio", "CSS units", "Lorem ipsum", "Case converter", "Pixel editor")) to null
            "AI Assistant" -> linkedMapOf("Claude" to listOf("Claude panel", "Claude connector"), "ChatGPT" to listOf("ChatGPT panel", "ChatGPT connector"),
                "Gemini" to listOf("Gemini panel"), "Grok" to listOf("Grok panel", "Grok connector"),
                "Connector" to listOf("Connector", "Copy connector URL", "Stop connector now")) to null
            "Settings & Help" -> linkedMapOf("Look & Feel" to listOf("Theme", "Tab bar colour", "Tab accents", "App icon", "Menu button icon", "Nav bar & extra tool bar"),
                "Browsing" to listOf("Home page", "Search engine", "Desktop sites by default", "Pop out videos when leaving", "Spell check in pages", "Android spell checker"),
                "Your settings" to listOf("Export my settings…", "Import settings…"),
                "About" to listOf("About Firmament", "Firmament Premium", "Legal & licences", "Help & guide", "Buy me a coffee"),
                "Diagnostics" to listOf("Benchmark")) to null
            else -> return c.entries
        }
        val names = groups.keys.toList()
        fun groupOf(e: MenuEntry) = groups.entries.firstOrNull { (_, ls) -> e.label in ls }?.key ?: fallback
        // Keep each group together, in the order above; unlisted items stay in their original order
        return c.entries.withIndex().sortedWith(compareBy({ groupOf(it.value)?.let { g -> names.indexOf(g).takeIf { i -> i >= 0 } ?: names.size } ?: names.size }, { it.index }))
            .map { it.value.inGroup(groupOf(it.value)) }
    }

    private fun menuFlat(): List<MenuCategory> {
        val t = tab()
        fun blinkOnly(f: (BlinkTab) -> Unit) { val b = tab() as? BlinkTab; if (b == null) notice("Switch this tab to the Blink engine first") else f(b) }
        fun tool(id: String) = { start(ToolboxActivity::class.java, id) }
        return listOf(
            MenuCategory("\uf0ac", "Browse", listOfNotNull(
                MenuEntry("New tab", icon = "\uf067", hint = "Ctrl+T") { newTab(home, false) },
                MenuEntry("New tab · separate login", icon = "\uf21b", hint = "⇧Ctrl+T") { newTab(home, true) },
                MenuEntry("New tab in group", icon = "\uf247", choices = { groupTabChoices() }),
                MenuEntry("New private tab", icon = "\uf070", hint = "no history · wiped on close") { newPrivateTab() },
                MenuEntry("Tab overview", icon = "\uf009", hint = "all tabs as pictures") { showOverview() },
                MenuEntry("Split screen", icon = "\uf0db", value = { if (splitOther != null) "On" else null }, choices = { splitChoices() }),
                MenuEntry("History", icon = "\uf1da", hint = "Ctrl+H", choices = { historyChoices() }),
                MenuEntry("Reader view", icon = "\uf518", hint = "article only · read aloud") { openReader() },
                MenuEntry("Translate page", icon = "\uf1ab", value = { langName(translateLang()) }, choices = { translateChoices() }),
                MenuEntry("Desktop site", icon = "\uf108", toggle = { tab()?.personality?.isDesktop == true }) { toggleDesktop() },
                MenuEntry("Text size", icon = "\uf034", value = { "${tab()?.textZoom ?: 100}%" },
                    stepper = Pair({ stepTextZoom(-1) }, { stepTextZoom(1) })) { tab()?.textZoom = 100; pageHost()?.let { SitePerms.setZoom(this, it, 100) } },
                MenuEntry("Full screen", icon = "\uf065", hint = "F11") { setFullscreen(true) },
                MenuEntry("Pop out video", icon = "\uf2d2", hint = "floats over tabs, tools and pages") { floatVideo() },
                MenuEntry("Find in page", icon = "\uf002", hint = "Ctrl+F") { showFind() },
                MenuEntry("Screenshot", icon = "\uf030", choices = { listOf(
                    MenuChoice("Visible part", icon = "\uf3fa") { capture(false) },
                    MenuChoice("Whole page" + if (t !is BlinkTab) " (Blink tabs)" else "", icon = "\uf15b") { capture(true) }) }),
                MenuEntry("Share page", icon = "\uf1e0", choices = { sharePageChoices() }),
                MenuEntry("Hard reload (keep login)", icon = "\uf021", hint = "⇧Ctrl+R") { t?.reload(hard = true) },
                MenuEntry("Print", icon = "\uf02f", hint = "Ctrl+P") { t?.print() },
                MenuEntry("Save page", icon = "\uf0c7", hint = "Ctrl+S") { t?.save() },
                MenuEntry("Block ads & trackers", icon = "\uf3ed", hint = t?.let { "${Blocker.count(it.id)} blocked on this page" + if (it.engine == Engine.GECKO) " · Firefox Strict protection" else "" },
                    toggle = { Blocker.enabled(this) }) {
                    val on = !Blocker.enabled(this); Blocker.setEnabled(this, on)
                    notice(if (on) "Blocking ads and trackers. Reload pages to see the difference." else "Ads and trackers are no longer blocked")
                },
                pageHost()?.let { h ->
                    MenuEntry("Allow ads on $h", icon = "\uf058", toggle = { Blocker.isAllowed(this, h) }) {
                        val allow = !Blocker.isAllowed(this, h); Blocker.setAllowed(this, h, allow)
                        notice(if (allow) "Ads allowed on $h" else "Blocking on $h again"); t?.reload(false)
                    }
                },
                MenuEntry("Reading list", icon = "\uf02d", value = { Library.unreadCount(this).takeIf { it > 0 }?.let { "$it unread" } }, choices = { readingChoices() }),
                MenuEntry("Notes", icon = "\uf249") { startActivity(Intent(this, NotesActivity::class.java)) },
                MenuEntry("Feeds", icon = "\uf09e", choices = { listOfNotNull(
                    MenuChoice("Open Feeds", icon = "\uf09e") { start(FeedsActivity::class.java) },
                    pageHost()?.let { h -> MenuChoice("Subscribe to $h", icon = "\uf067") { start(FeedsActivity::class.java, "add=" + Uri.encode(tab()?.url.orEmpty())) } }) }),
                MenuEntry("Saved sessions", icon = "\uf2d2", choices = { sessionChoices() }),
                MenuEntry("Site settings", icon = "\uf1de", value = { pageHost() }, choices = { siteChoices() }),
                MenuEntry("Downloads", icon = "\uf019") { runCatching { startActivity(Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS)) }.onFailure { notice("No downloads app found") } },
                MenuEntry("Open in installed browser", icon = "\uf08e", choices = {
                    installedBrowsers().map { (label, pkg) -> MenuChoice(label) { openIn(pkg, t?.url.orEmpty()) } }
                }),
            )),
            MenuCategory("\uf02e", "Bookmarks", listOf(
                tab()?.url?.takeIf { it.startsWith("http") }?.let { u ->
                    if (Bookmarks.isBookmarked(u)) MenuEntry("Edit this bookmark", icon = "\uf005") { Bookmarks.findByUrl(u)?.let { editBookmark(it) } }
                    else MenuEntry("Bookmark this page", icon = "\uf005") { toggleBookmark() }
                } ?: MenuEntry("Bookmark this page", icon = "\uf005", hint = "open a page first") {},
                MenuEntry("Add to Speed Dial", icon = "\uf009", hint = if (tab()?.url?.startsWith("http") == true) null else "open a page first") {
                    val t = tab(); val u = t?.url?.takeIf { it.startsWith("http") } ?: return@MenuEntry
                    notice(if (Dial.addTile(this, t.title, u)) "Added to Speed Dial" else "Already on Speed Dial"); refreshDials()
                },
                MenuEntry("Manage bookmarks", icon = "\uf03a") { start(BookmarksActivity::class.java) },
            ) + Bookmarks.children(Bookmarks.ROOT).take(40).map { n ->
                if (n.isFolder) MenuEntry(n.title, icon = "\uf07b", choices = { bookmarkChoices(n.id) })
                else MenuEntry(n.title, icon = "\uf0c1") { go(n.url!!) }
            }),
            MenuCategory("\uf12e", "Extensions", listOf(
                MenuEntry("Manage extensions", icon = "\uf12e") { start(ExtensionsActivity::class.java) },
                MenuEntry("Get Firefox add-ons", icon = "\uf290", hint = "desktop add-ons · Gecko tabs") { openStore(true) },
                MenuEntry("Get Chrome extensions", icon = "\uf290", hint = "Chrome Web Store · Blink tabs") { openStore(false) },
                MenuEntry("Get userscripts", icon = "\uf121", hint = "Greasy Fork · Blink tabs") { newTab("https://greasyfork.org/", false, Engine.BLINK) },
            ) + Extensions.actions.values.filter { it.second.enabled != false }.map { (ext, act) ->
                // Each Firefox add-on's toolbar button: tap = its popup or action, as in Firefox's toolbar.
                MenuEntry(act.title?.takeIf { it.isNotBlank() } ?: ext.metaData.name ?: ext.id, icon = "\uf12e",
                    hint = act.badgeText?.takeIf { it.isNotBlank() } ?: ext.metaData.name?.takeIf { it != act.title }) {
                    if (tab()?.engine != Engine.GECKO) notice("Firefox add-ons act on Gecko tabs")
                    act.click()
                }
            } + Extensions.chromeWithPages(this).map { x ->
                // Each Chrome extension with its own pages: tap = its popup, its action, or its page.
                MenuEntry(x.optString("name"), icon = "\uf12e", hint = "Chrome extension") { ChromeExt.action(this, x.getString("id")) }
            }),
            MenuCategory("\uf0c0", "Personas", listOf(
                MenuEntry("New tab as\u2026", icon = "\uf234", hint = "a persona: its own logins", choices = { personaChoices { s -> newTab(home, false, session = s) } }),
                MenuEntry("Open this page as\u2026", icon = "\uf2f5", hint = "same page, another identity", choices = { personaChoices { s -> newTab(t?.url ?: home, false, session = s) } }),
                MenuEntry("Manage personas", icon = "\uf0c0", value = { t?.let { Personas.of(this, it.session)?.name } }, choices = {
                    Personas.all(this).map { p ->
                        val n = tabs.count { it.session == p.session }
                        MenuChoice(p.name + if (n > 0) " \u00b7 $n tab" + (if (n == 1) "" else "s") else "", t?.session == p.session, icon = "\uf111", iconColor = p.color, children = {
                            listOf(
                                MenuChoice("New tab as ${p.name}", icon = "\uf067") { newTab(home, false, session = p.session) },
                                MenuChoice("Rename or recolour", icon = "\uf304") { newPersonaDialog(p) },
                                MenuChoice("Sign out everywhere", icon = "\uf2f5") { forgetPersona(p, delete = false) },
                                MenuChoice("Delete persona", icon = "\uf1f8") { forgetPersona(p, delete = true) },
                            )
                        })
                    } + MenuChoice("New persona\u2026", icon = "\uf234") { newPersonaDialog { p -> newTab(home, false, session = p.session) } }
                }),
                MenuEntry("Login session", icon = "\uf2bd", value = {
                    t?.let { cur -> (Personas.of(this, cur.session)?.name ?: "#${cur.session}") + " · ${tabs.count { it.session == cur.session }} tab" + (if (tabs.count { it.session == cur.session } == 1) "" else "s") }
                }, choices = {
                    // Every session with its tabs; pick a tab to switch to it.
                    tabs.map { it.session }.distinct().map { sess ->
                        val members = tabs.filter { it.session == sess }
                        val pr = Personas.of(this, sess)
                        MenuChoice((pr?.name ?: if (sess.startsWith("p")) "Private #${sess.drop(1)}" else "Session #$sess") + " · ${members.size} tab" + (if (members.size == 1) "" else "s"), sess == t?.session,
                            icon = if (pr != null) "\uf111" else "\uf2bd", iconColor = pr?.color,
                            children = { members.map { m -> MenuChoice(m.title.ifBlank { m.url }, m === tab(), icon = "\uf0ac") { switchTo(tabs.indexOf(m)) } } +
                                MenuChoice("New tab in this session", icon = "\uf067") { newTab(home, false, session = sess) } })
                    }
                }),
            )),
            MenuCategory("\uf084", "Passwords", listOf(
                MenuEntry("Fill logins automatically", icon = "\uf007", hint = "when a page has one saved login", toggle = { autoFillOn() }) {
                    getSharedPreferences("prefs", MODE_PRIVATE).edit().putBoolean("autoFillLogin", !autoFillOn()).apply()
                },
                MenuEntry("Fill login on this page", icon = "\uf084", hint = if (savedFor(t).isEmpty()) "none saved here" else null) {
                    if (savedFor(tab()).isEmpty()) notice(if (tab()?.engine == Engine.GECKO) "Passwords work in Blink tabs" else "No saved login for this page's form") else fillLoginMenu()
                },
                MenuEntry("Saved passwords", icon = "\uf023") { start(PasswordsActivity::class.java) },
                MenuEntry("Password maker", icon = "\uf0d0", hint = "Letter Adder") {
                    startActivity(Intent(this, ToolboxActivity::class.java).putExtra("topic", "adder"))
                },
                MenuEntry("Offer to save passwords", icon = "\uf0c7", toggle = { Passwords.offerToSave }) {
                    Passwords.offerToSave = !Passwords.offerToSave
                    getSharedPreferences("prefs", MODE_PRIVATE).edit().putBoolean("offerPasswords", Passwords.offerToSave).apply()
                },
            )),
            MenuCategory("\uf0e0", "Email", emptyList(), action = { start(MailActivity::class.java) }, count = { MailWatch.total(this) }),
            MenuCategory("\uf362", "Send / Receive Files", emptyList(), action = { start(ShareActivity::class.java) }),
            MenuCategory("\uf086", "Qeholia Chat", emptyList(), action = { start(QeholiaActivity::class.java) }, count = { QeholiaWatch.unread(this) }),
            MenuCategory("\uf390", "Display", listOf(
                MenuEntry("Firmament context menus", icon = "\uf0c5", hint = "off brings back Android's Cut / Copy menu", toggle = { NoSelectionMenu.enabled(this) }) {
                    val on = !NoSelectionMenu.enabled(this)
                    NoSelectionMenu.setEnabled(this, on)
                    NoSelectionMenu.applyToText(window.decorView, on)
                    urlBar.customSelectionActionModeCallback = if (on) urlSelectionCallback() else null
                },
                MenuEntry("Rendering engine", icon = "\uf085", value = { if (t?.engine == Engine.GECKO) "Gecko" else "Blink" }, choices = {
                    listOf(
                        MenuChoice("Blink (Chromium)", t?.engine == Engine.BLINK, "\uf1b2") {
                            if (t?.engine != Engine.BLINK) switchEngine(if (t?.personality?.isDesktop == true) Personality.CHROME else Personality.PHONE)
                        },
                        MenuChoice("Gecko (Firefox)", t?.engine == Engine.GECKO, "\uf06d") {
                            if (t?.engine != Engine.GECKO) switchEngine(if (t?.personality?.isDesktop == true) Personality.FIREFOX else Personality.FIREFOX_PHONE)
                        },
                    )
                }),
                MenuEntry("Browser identity", icon = "\uf2c2", value = { t?.personality?.label?.substringBefore(" (") }, choices = {
                    Personality.entries.filter { it.engine == (t?.engine ?: Engine.BLINK) }
                        .map { p -> MenuChoice(p.label, p == t?.personality) { switchEngine(p) } }
                }),
                MenuEntry("Fake screen", icon = "\uf390", value = { if (t == null || t.screen == FakeScreen.OFF) "off" else t.screen.name }, choices = {
                    FakeScreen.PRESETS.map { sc -> MenuChoice(sc.toString(), sc == t?.screen) { setScreen(sc) } } +
                        MenuChoice("Custom size & scaling…", icon = "\uf1de") { customScreenDialog() }
                }),
                MenuEntry("View mode", icon = "\uf0b2", value = { if (t?.scrolled == true) "Scrolled" else "Scaled" }, choices = {
                    listOf(
                        MenuChoice("Scaled · fit the whole screen", t?.scrolled != true, "\uf066") { setScrolled(false) },
                        MenuChoice("Scrolled · 100%, pan around", t?.scrolled == true, "\uf256") { setScrolled(true) },
                    )
                }),
                MenuEntry("Frame", icon = "\uf065", value = { if (Settings.fillPhone(this)) "Fill phone" else "Monitor" }, choices = {
                    listOf(
                        MenuChoice("Monitor shape (exact height)", !Settings.fillPhone(this)) { Settings.setFillPhone(this, false); tab()?.let { setScrolled(it.scrolled) } },
                        MenuChoice("Fill the phone", Settings.fillPhone(this)) { Settings.setFillPhone(this, true); tab()?.let { setScrolled(it.scrolled) } },
                    )
                }),
                MenuEntry("Precise mode", icon = "\uf05b", toggle = { (tab() as? BlinkTab)?.precise == true }) {
                    blinkOnly { b -> b.precise = !b.precise; b.applySettings() }
                },
                MenuEntry("Force dark pages", icon = "\uf186", toggle = { tab()?.forceDark == true }) {
                    tab()?.let { it.forceDark = !it.forceDark; if (it.forceDark && !Breeze.isDark(this)) notice("Pages darken only while the app theme is dark") }
                },
            )),
            MenuCategory("\uf002", "Inspect", listOf(
                MenuEntry("View source", icon = "\uf121", hint = "</>") { t?.let { showSources(it) } },
                MenuEntry("Audit this page", icon = "\uf46c", hint = "accessibility & speed") { auditPage() },
                MenuEntry("Measure & pick colours", icon = "\uf545", hint = "ruler · eyedropper") { measurePage() },
                MenuEntry("Inspector (Eruda)", icon = "\uf188", hint = "F12") { t?.toggleInspector((frame.width / density).roundToInt()) },
                MenuEntry("Pick element → Dev Studio", icon = "\uf25a") { t?.startPicker() },
                MenuEntry("Network panel", icon = "\uf0ec", hint = "requests · headers · bodies") { netTool("traffic-tabs") },
                MenuEntry("Remote debugging (USB)", icon = "\uf287", hint = "chrome://inspect on a computer", toggle = { getSharedPreferences("prefs", MODE_PRIVATE).getBoolean("remoteDebug", false) }) {
                    val on = !getSharedPreferences("prefs", MODE_PRIVATE).getBoolean("remoteDebug", false)
                    getSharedPreferences("prefs", MODE_PRIVATE).edit().putBoolean("remoteDebug", on).apply()
                    android.webkit.WebView.setWebContentsDebuggingEnabled(on)
                    notice(if (on) "Remote debugging on: connect by USB and open chrome://inspect on your computer" else "Remote debugging off")
                },
            )),
            MenuCategory("\uf121", "Build Website", listOf(
                MenuEntry("Dev Studio", icon = "\uf0e8", hint = "Full Stack Sandbox") { openPlayground(null) },
                MenuEntry("Site Builder", icon = "\uf5fd", hint = "blocks → sandbox") { start(BuilderActivity::class.java) },
                MenuEntry("Blank page · code editor", icon = "\uf044", hint = "paste & preview") { openBlankEditor() },
                MenuEntry("Scratchpad", icon = "\uf328") { openScratchpad() },
            )),
            MenuCategory("\uf233", "Local Server", listOf(
                MenuEntry("Sites", icon = "\uf07c", hint = "/www") { start(ProjectsActivity::class.java) },
                MenuEntry("Legacy PHP", icon = "\uf1da", hint = "run PHP 5 / 7 sites", choices = {
                    DevServer.projects().filter { !it.startsWith(".") }.map { site ->
                        val on = runCatching { DevServer.settings(site).optBoolean("legacyPhp") }.getOrDefault(false)
                        MenuChoice(site, on, icon = "\uf1da") {
                            runCatching { DevServer.saveSettings(site, DevServer.settings(site).put("legacyPhp", !on)) }
                            notice(if (!on) "Legacy PHP on for $site: removed functions (mysql_*, ereg, each…) and old syntax work again" else "Legacy PHP off for $site")
                        }
                    }.ifEmpty { listOf(MenuChoice("No sites yet", icon = "\uf05a") {}) }
                }),
                MenuEntry("Pretend HTTPS", icon = "\uf023", hint = "site sees HTTPS; served over http", choices = {
                    DevServer.projects().filter { !it.startsWith(".") }.map { site ->
                        val on = runCatching { DevServer.settings(site).optBoolean("https", true) }.getOrDefault(true)
                        MenuChoice(site, on, icon = "\uf023") {
                            runCatching { DevServer.saveSettings(site, DevServer.settings(site).put("https", !on)) }
                            notice(if (!on) "$site now sees every request as HTTPS, like at its host" else "$site now sees plain HTTP")
                        }
                    }.ifEmpty { listOf(MenuChoice("No sites yet", icon = "\uf05a") {}) }
                }),
                MenuEntry("Show PHP warnings in pages", icon = "\uf071", hint = "off: they go to Server logs, like a web host", choices = {
                    DevServer.projects().filter { !it.startsWith(".") }.map { site ->
                        val on = runCatching { DevServer.settings(site).optBoolean("showErrors") }.getOrDefault(false)
                        MenuChoice(site, on, icon = "\uf071") {
                            runCatching { DevServer.saveSettings(site, DevServer.settings(site).put("showErrors", !on)) }
                            notice(if (!on) "PHP warnings now show in $site's pages" else "PHP warnings for $site go to Server logs")
                        }
                    }.ifEmpty { listOf(MenuChoice("No sites yet", icon = "\uf05a") {}) }
                }),
                MenuEntry("App installer", icon = "\uf1b3", hint = "WordPress · Drupal · Joomla · Textpattern…") { start(AppsActivity::class.java) },
                MenuEntry("New site from template", icon = "\uf5fd", choices = {
                    DevServer.TEMPLATES.map { (id, label) -> MenuChoice(label, icon = if (id == "forum") "\uf086" else "\uf044") { newFromTemplate(id) } }
                }),
                MenuEntry("Server", icon = "\uf011", value = {
                    if (DevServer.webRunning || DevServer.dbRunning) "● running" + (DevServer.activeProject?.let { " · $it" } ?: "") else "○ stopped"
                }, toggle = { DevServer.webRunning || DevServer.dbRunning }) {
                    if (DevServer.webRunning || DevServer.dbRunning) { DevServerService.stop(this); notice("Stopping server") } else withServer { notice("Server running") }
                },
                MenuEntry("Open localhost:${DevServer.WEB_PORT}", icon = "\uf015") { openLocal("/") },
                MenuEntry("Database password...", icon = "\uf084", hint = "root password for the local database") { changeDbPassword() },
                MenuEntry("Server logs", icon = "\uf15c") { start(ProjectsActivity::class.java, "logs") },
            )),
            MenuCategory("\uf1c0", "Database", listOf(
                MenuEntry("SQL Editor", icon = "\uf0ce", hint = "MariaDB·SQLite·remote") { start(SqlEditorActivity::class.java) },
                MenuEntry("Search & replace URLs", icon = "\uf0ec") { withServer { newTab(DevServer.toolUrl("replace"), false, Engine.BLINK) } },
            )),
            MenuCategory("\uf674", "Mail Server", listOf(
                MenuEntry("Mail server settings", icon = "\uf013", hint = "SMTP on port 2525 · delivery", value = { if (MailServer.running) "\u25cf on" else null }) { start(MailActivity::class.java, "server") },
                MenuEntry("Local mail", icon = "\uf01c", hint = "what your sites sent") { start(MailActivity::class.java, "local") },
            )),
            MenuCategory("\uf0ee", "Deploy", listOf(
                MenuEntry("Deploy a site or files…", icon = "\uf135", hint = "SFTP·FTPS·FTP") { start(ProjectsActivity::class.java, "deploy") },
                MenuEntry("Git", icon = "\uf126", hint = "commit · push · pull") { start(GitActivity::class.java) },
                MenuEntry("Clone a Git repository…", icon = "\uf0ed") { start(GitActivity::class.java, "clone") },
            )),
            MenuCategory("\uf552", "Toolbox", listOf(
                MenuEntry("Media Grabber", icon = "\uf019", hint = "Extract video from this page or paste a URL") { startActivity(Intent(this, MediaGrabberActivity::class.java).putExtra("url", tab()?.url.orEmpty())) },
                MenuEntry("Pixel editor", icon = "\uf1fc", hint = "pixel art · layers · transparent PNGs") { start(PixelActivity::class.java) },
                MenuEntry("Gaming keyboard", icon = "\uf11b", hint = "WASD · Space · Shift · arrows", toggle = { GameKeys.enabled(this) }) { toggleGameKeys() },
                MenuEntry("Developer keyboard", icon = "\uf11c", hint = "Ctrl · Alt · Esc · F1–F12 · arrows", toggle = { DevKeys.enabled(this) }) { toggleDevKeys() },
                MenuEntry("Barcode & QR scanner", icon = "\uf02a") { start(ScannerActivity::class.java) },
                MenuEntry("Encode / Decode", icon = "\uf362", choices = { listOf(MenuChoice("Base64", icon = "\uf362", action = tool("b64")), MenuChoice("URL", icon = "\uf0c1", action = tool("url")),
                    MenuChoice("HTML entities", icon = "\uf1c9", action = tool("entities")), MenuChoice("JWT decoder", icon = "\uf084", action = tool("jwt"))) }),
                MenuEntry("Crypto", icon = "\uf084", choices = { listOf(MenuChoice("Hashes (MD5 · SHA)", icon = "\uf023", action = tool("hash")), MenuChoice("UUIDs", icon = "\uf2f6", action = tool("uuid"))) }),
                MenuEntry("Data", icon = "\uf1c0", choices = { listOf(MenuChoice("JSON", icon = "\uf1c9", action = tool("json")), MenuChoice("Regex tester", icon = "\uf002", action = tool("regex")),
                    MenuChoice("Text diff", icon = "\uf0ec", action = tool("diff")), MenuChoice("Timestamps", icon = "\uf017", action = tool("time"))) }),
                MenuEntry("Color Studio", icon = "\uf53f") { start(ColorStudioActivity::class.java) },
                MenuEntry("CSS units", icon = "\uf545", action = tool("units")),
                MenuEntry("Lorem ipsum", icon = "\uf1ea", action = tool("lorem")),
                MenuEntry("Case converter", icon = "\uf031", action = tool("cases")),
            )),
            MenuCategory("\uf6ff", "Network Tools", listOf(
                MenuEntry("Identify network", icon = "\uf1eb") { netTool("info") },
                MenuEntry("Speed test", icon = "\uf3fd") { netTool("speed") },
                MenuEntry("Ping", icon = "\uf7c0") { netTool("ping") },
                MenuEntry("Traceroute", icon = "\uf4d7") { netTool("trace") },
                MenuEntry("DNS lookup", icon = "\uf0ac") { netTool("dns") },
                MenuEntry("HTTP timing", icon = "\uf017") { netTool("http") },
                MenuEntry("HTTP client", icon = "\uf1d8", hint = "REST · API tester") { start(ToolboxActivity::class.java, "http") },
                MenuEntry("Port check", icon = "\uf6ff") { netTool("ports") },
                MenuEntry("Traffic capture", icon = "\uf0ec") { netTool("traffic") },
            )),
            MenuCategory("\uf544", "AI Assistant", listOf(
                MenuEntry("Claude panel", icon = "\uf544", hint = "Claude sees and uses your tabs", toggle = { claudeOpen && aiCurrent() == "claude" }) { openAi("claude") },
                MenuEntry("Claude connector", icon = "\uf1e6", hint = "Use your Claude plan on claude.ai") { McpSettings.show(this, "claude") },
                MenuEntry("ChatGPT panel", icon = "\uf544", hint = "OpenAI API key", toggle = { claudeOpen && aiCurrent() == "chatgpt" }) { openAi("chatgpt") },
                MenuEntry("ChatGPT connector", icon = "\uf1e6", hint = "Use your ChatGPT plan on chatgpt.com") { McpSettings.show(this, "chatgpt") },
                MenuEntry("Gemini panel", icon = "\uf544", hint = "Free key from Google AI Studio", toggle = { claudeOpen && aiCurrent() == "gemini" }) { openAi("gemini") },
                MenuEntry("Grok panel", icon = "\uf544", hint = "xAI API key", toggle = { claudeOpen && aiCurrent() == "grok" }) { openAi("grok") },
                MenuEntry("Grok connector", icon = "\uf1e6", hint = "Use your Grok plan on grok.com") { McpSettings.show(this, "grok") },
                MenuEntry("Connector", icon = "\uf0c1", value = { if (McpService.active) "\u25cf on" else "\u25cb off" }) { McpSettings.show(this, "claude") },
                MenuEntry("Copy connector URL", icon = "\uf0c5") {
                    val r = McpSettings.relayUrl(this).trimEnd('/')
                    if (r.isBlank()) notice("Set up the connector first (AI Assistant › Claude, ChatGPT or Grok connector)")
                    else { (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("connector", "$r/mcp/${McpSettings.token(this)}")); notice("Connector URL copied") }
                },
                MenuEntry("Stop connector now", icon = "\uf28d") { startService(Intent(this, McpService::class.java).setAction(McpService.ACTION_STOP)); McpServer.stop(); notice("Connector stopped") },
            )),
            MenuCategory("\uf013", "Settings & Help", listOf(
                MenuEntry("Help & guide", icon = "\uf059") { start(HelpActivity::class.java) },
                MenuEntry("Firmament Premium", icon = "\uf521", value = { if (Premium.isPremium) "\u2713 unlocked" else "Get it" }) { Premium.offer() },
            ) + (if (Support.links().isNotEmpty()) listOf(MenuEntry("Buy me a coffee", icon = "\uf7b6") { Support.show(this, fromMenu = true) }) else emptyList()) + listOf(
                MenuEntry("Export my settings…", icon = "\uf56e", hint = "a Firmament User Settings file") { exportSettings() },
                MenuEntry("Import settings…", icon = "\uf56f", hint = "load a .firmament file") { settingsImport.launch(arrayOf("*/*")) },
                MenuEntry("Menu button icon", icon = "\uf111", value = { if (getSharedPreferences("prefs", MODE_PRIVATE).getString("menuIcon", "rich") == "rich") "Full logo" else "Simple" }, choices = {
                    val cur = getSharedPreferences("prefs", MODE_PRIVATE).getString("menuIcon", "rich")
                    listOf("rich" to "Full logo (default)", "simple" to "Simple F").map { (k, l) -> MenuChoice(l, cur == k) { getSharedPreferences("prefs", MODE_PRIVATE).edit().putString("menuIcon", k).apply(); applyTheme() } }
                }),
                MenuEntry("App icon", icon = "\uf5fd", value = {
                    if (iconSymbol() == "rich") "Full space logo" else (if (iconSymbol() == "light") "Light F" else "Blue F") + " · " + (ICON_BGS.firstOrNull { it.first == iconBg() }?.second ?: "")
                }) { appIconPicker() },
                MenuEntry("Tab accents", icon = "", hint = "a soft colour at the top of each tab", toggle = { tabAccentsOn() }) {
                    val p = getSharedPreferences("prefs", MODE_PRIVATE); val on = !p.getBoolean("tabAccents", true)
                    p.edit().putBoolean("tabAccents", on).apply(); renderTabs()
                },
                MenuEntry("Logged-out new tab button", icon = "\uf502", hint = "a + beside it opens a tab with no logins", toggle = { loggedOutTabOn() }) {
                    getSharedPreferences("prefs", MODE_PRIVATE).edit().putBoolean("loggedOutTab", !loggedOutTabOn()).apply()
                    stripShown = ""; renderTabs()
                },
                MenuEntry("Tab bar colour", icon = "\uf1fc", value = {
                    when (val m = tabBarMode()) { "theme" -> "Theme"; "accent" -> "Accent"; "page" -> "Page"; else -> TAB_COLORS.entries.firstOrNull { it.value == m }?.key ?: "Custom" }
                }, choices = {
                    listOf(MenuChoice("Theme (default)", tabBarMode() == "theme", "\uf042") { setTabBarMode("theme") },
                        MenuChoice("Accent colour", tabBarMode() == "accent", "\uf111", iconColor = darken(pal.accent, 0.82f)) { setTabBarMode("accent") },
                        MenuChoice("Match the page (site colour)", tabBarMode() == "page", "\uf0ac") { setTabBarMode("page") }) +
                    TAB_COLORS.map { (n, hex) -> MenuChoice(n, tabBarMode() == hex, "\uf111", iconColor = android.graphics.Color.parseColor(hex)) { setTabBarMode(hex) } } +
                    MenuChoice("Custom colour…", icon = "\uf53f", iconColor = tabBarMode().takeIf { it.startsWith("#") && it !in TAB_COLORS.values }?.let { runCatching { android.graphics.Color.parseColor(it) }.getOrNull() }) {
                        textDialog("Tab bar colour (#rrggbb)", tabBarMode().takeIf { it.startsWith("#") } ?: "#2c5f8a", "#2c5f8a") { v ->
                            val h = v.trim().let { if (it.startsWith("#")) it else "#$it" }
                            if (runCatching { android.graphics.Color.parseColor(h) }.isSuccess) setTabBarMode(h) else notice("Use a colour like #2c5f8a", true)
                        }
                    }
                }),
                MenuEntry("Pop out videos when leaving", icon = "\uf2d2", hint = "a playing video keeps going in a small window", toggle = { getSharedPreferences("prefs", MODE_PRIVATE).getBoolean("autoPip", true) }) {
                    val p = getSharedPreferences("prefs", MODE_PRIVATE); p.edit().putBoolean("autoPip", !p.getBoolean("autoPip", true)).apply()
                },
                MenuEntry("Desktop sites by default", icon = "\uf108", hint = "new tabs ask for desktop pages", toggle = { desktopDefault() }) {
                    val on = !desktopDefault(); getSharedPreferences("prefs", MODE_PRIVATE).edit().putBoolean("desktopDefault", on).apply()
                    notice(if (on) "New tabs will ask for desktop sites. Use This page › Desktop site to switch one tab." else "New tabs will ask for phone sites")
                },
                MenuEntry("HTTPS-only mode", icon = "", hint = "http pages open as https", toggle = { Privacy.httpsOnly(this) }) {
                    val on = !Privacy.httpsOnly(this); Privacy.setHttpsOnly(this, on)
                    notice(if (on) "HTTPS-only: http pages open as https" else "HTTPS-only is off")
                },
                MenuEntry("Block third-party cookies", icon = "", hint = "new pages · may break some logins", toggle = { Privacy.blockThirdParty(this) }) {
                    val on = !Privacy.blockThirdParty(this); Privacy.setBlockThirdParty(this, on)
                    notice(if (on) "Third-party cookies blocked in new pages" else "Third-party cookies allowed")
                },
                MenuEntry("Make Firmament the default browser", icon = "", hint = "Links from other apps open here") { requestDefaultBrowser() },
                MenuEntry("Clear browsing data on exit", icon = "", hint = "cookies and site data · you sign in again", toggle = { Privacy.clearOnExit(this) }) {
                    val on = !Privacy.clearOnExit(this); Privacy.setClearOnExit(this, on)
                    notice(if (on) "Cookies and site data clear when Firmament closes" else "Clear on exit is off")
                },
                MenuEntry("Clear all cookies and site data", icon = "", hint = "signs you out everywhere") {
                    android.app.AlertDialog.Builder(this).setTitle("Clear all cookies and site data?")
                        .setMessage("You will be signed out of every site and persona. Bookmarks, history and passwords are kept.")
                        .setPositiveButton("Clear") { _, _ -> Privacy.clearEverything(this) { runOnUiThread { notice("Cookies and site data cleared") } } }
                        .setNegativeButton("Cancel", null).show()
                },
                MenuEntry("PIN lock", icon = "\uf023", hint = "lock Firmament with a PIN", value = { if (AppLock.hasPin(this)) "on" else "off" }) { pinMenu() },
                MenuEntry("Lock now", icon = "\uf023", hint = "needs a PIN set") { if (AppLock.hasPin(this)) showLock() else notice("Set a PIN first (Security › PIN lock)") },
                MenuEntry("Spell check in pages", icon = "", toggle = { getSharedPreferences("prefs", MODE_PRIVATE).getBoolean("spellcheck", true) }) {
                    val p = getSharedPreferences("prefs", MODE_PRIVATE); val on = !p.getBoolean("spellcheck", true)
                    p.edit().putBoolean("spellcheck", on).apply(); notice(if (on) "Spell check on for new and reloaded tabs" else "Spell check off for new tabs (reload open ones)")
                },
                MenuEntry("Android spell checker", icon = "\uf7d9", hint = "underlines come from Android's spell checker",
                    value = { if (android.os.Build.VERSION.SDK_INT >= 31 && (getSystemService(TEXT_SERVICES_MANAGER_SERVICE) as? android.view.textservice.TextServicesManager)?.isSpellCheckerEnabled == false) "off in Android" else null }) {
                    // Pages get red underlines from Android's own spell checker (Settings › System › Languages › Spell checker).
                    runCatching { startActivity(Intent().setClassName("com.android.settings", "com.android.settings.Settings\$SpellCheckersSettingsActivity")) }
                        .recoverCatching { startActivity(Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS)) }
                        .onFailure { startActivity(Intent(android.provider.Settings.ACTION_SETTINGS)) }
                    notice("Turn on Spell checker and pick Google (or your keyboard) as the default", true)
                },
                MenuEntry("Theme", icon = "\uf042", value = { mapOf("system" to "System", "dark" to "Breeze Dark", "light" to "Breeze Light", "qeholia-dark" to "Qeholia Dark", "qeholia-light" to "Qeholia Light", "custom" to "Custom", "crt" to "Cyberpunk Terminal")[Settings.theme(this)] }, choices = {
                    listOf("system" to "System default", "dark" to "Breeze Dark", "light" to "Breeze Light", "qeholia-dark" to "Qeholia Dark", "qeholia-light" to "Qeholia Light", "crt" to "Cyberpunk Terminal", "custom" to "Custom").map { (k, l) ->
                        MenuChoice(l, Settings.theme(this) == k) { if (k == "custom") customThemeDialog() else { Settings.setTheme(this, k); applyTheme() } }
                    }
                }),
                MenuEntry("Custom colors", icon = "\uf1fc", action = { customThemeDialog() }),
                MenuEntry("Home page", icon = "\uf015", value = { Settings.homeName(this) }, choices = {
                    Settings.HOMES.map { (n, u) -> MenuChoice(n, Settings.home(this) == u) { Settings.setHome(this, u) } } +
                        MenuChoice("Custom address…") { textDialog("Home page", Settings.home(this), "https://…") { Settings.setHome(this, if (it.contains("://") || it.startsWith("about:")) it else "https://$it") } } +
                        MenuChoice("Use this tab's page") { tab()?.url?.takeIf { it.startsWith("http") }?.let { Settings.setHome(this, it); notice("Home page set") } }
                }),
                MenuEntry("Search engine", icon = "\uf002", value = { Settings.searchName(this) }, choices = {
                    Settings.ENGINES.map { (n, tpl) -> MenuChoice(n, Settings.searchName(this) == n) { Settings.setSearch(this, n, tpl); applyTheme() } } +
                        MenuChoice("Custom…", Settings.searchName(this) == "Custom") {
                            textDialog("Search address (%s = your search)", Settings.searchTemplate(this), "https://example.com/search?q=%s") {
                                if (!it.contains("%s")) notice("Include %s where the search words go", true) else { Settings.setSearch(this, "Custom", it); applyTheme() }
                            }
                        }
                }),
                MenuEntry("Nav bar & extra tool bar", icon = "\uf0c9", hint = "Choose buttons and show a second row") { customizeToolbar() },
                MenuEntry("Benchmark", icon = "\uf3fd", hint = "Times the page features and shows what each costs") { BenchRunner.confirm(this@MainActivity) },
                MenuEntry("Legal & licences", icon = "\uf24e") { start(LegalActivity::class.java) },
                MenuEntry("About Firmament", icon = "\uf05a") { start(AboutActivity::class.java) },
            )),
        )
    }

    /** A colour picker for one colour: the saturation and brightness square, the hue bar, and the hex. Save returns it. */
    private fun pickColorDialog(title: String, current: Int, onPick: (Int) -> Unit) {
        val previewBg = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(6).toFloat(); setStroke(dp(1), pal.border); setColor(current)
        }
        val preview = android.view.View(this).apply { background = previewBg }
        val hex = EditText(this).apply {
            setSingleLine(); textSize = 16f
            typeface = android.graphics.Typeface.MONOSPACE; filters = arrayOf(android.text.InputFilter.LengthFilter(7))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val bars = List(3) { android.widget.SeekBar(this).apply { max = 255 } }
        lateinit var picker: ColorPicker
        var syncing = false
        // Show one colour in every control. [movePicker] is false when the square itself moved.
        fun showColor(c: Int, movePicker: Boolean) {
            syncing = true
            if (movePicker) picker.setPicked(c)
            previewBg.setColor(c)
            if (hex.text.toString() != Breeze.hex(c)) hex.setText(Breeze.hex(c))
            bars[0].progress = android.graphics.Color.red(c)
            bars[1].progress = android.graphics.Color.green(c)
            bars[2].progress = android.graphics.Color.blue(c)
            syncing = false
        }
        picker = ColorPicker(this, current) { c -> if (!syncing) showColor(c, false) }
        showColor(current, false)
        // Typing a hex value moves the square, the sliders and the hue bar to match.
        hex.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                val h = s.toString().trim().removePrefix("#")
                if (!syncing && Regex("[0-9a-fA-F]{6}").matches(h)) {
                    val c = android.graphics.Color.parseColor("#$h")
                    if (c != picker.color()) showColor(c, true)
                }
            }
        })
        bars.forEach { bar ->
            bar.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser && !syncing) showColor(android.graphics.Color.rgb(bars[0].progress, bars[1].progress, bars[2].progress), true)
                }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar?) {}
                override fun onStopTrackingTouch(sb: android.widget.SeekBar?) {}
            })
        }
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0)
            addView(picker, android.widget.LinearLayout.LayoutParams(-1, -2))
            listOf("Red", "Green", "Blue").forEachIndexed { i, name ->
                addView(android.widget.LinearLayout(this@MainActivity).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(0, dp(6), 0, 0)
                    addView(android.widget.TextView(this@MainActivity).apply { text = name; textSize = 14f },
                        android.widget.LinearLayout.LayoutParams(dp(60), -2))
                    addView(bars[i], android.widget.LinearLayout.LayoutParams(0, -2, 1f))
                })
            }
            // Preset colours: one tap picks one.
            listOf("#000000", "#1a1411", "#2e231b", "#5a4632", "#efe3c9", "#ffffff", "#00ff00", "#006600",
                "#ffb000", "#c47536", "#a86126", "#3daee9", "#27ae60", "#f67400", "#da4453", "#8e44ad").chunked(8).forEach { chunk ->
                addView(android.widget.LinearLayout(this@MainActivity).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0)
                    chunk.forEach { hx ->
                        val pc = android.graphics.Color.parseColor(hx)
                        addView(android.view.View(this@MainActivity).apply {
                            background = android.graphics.drawable.GradientDrawable().apply {
                                cornerRadius = dp(4).toFloat(); setColor(pc); setStroke(dp(1), pal.border)
                            }
                            setOnClickListener { showColor(pc, true) }
                        }, android.widget.LinearLayout.LayoutParams(0, dp(28), 1f).apply { setMargins(dp(2), 0, dp(2), 0) })
                    }
                })
            }
            addView(android.widget.LinearLayout(this@MainActivity).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(0, dp(12), 0, 0)
                addView(preview, android.widget.LinearLayout.LayoutParams(dp(40), dp(40)).apply { rightMargin = dp(12) })
                addView(hex, android.widget.LinearLayout.LayoutParams(0, -2, 1f))
            })
        }
        AlertDialog.Builder(this).setTitle(title)
            .setView(android.widget.ScrollView(this).apply { addView(box) })
            .setPositiveButton("Use this colour") { _, _ -> onPick(picker.color()) }
            .setNegativeButton("Cancel", null).show()
    }

    /** The Custom theme's editor: each colour role with a live swatch and its hex, and a Save box. Nothing changes until Save. */
    private fun customThemeDialog() {
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        val fields = LinkedHashMap<String, EditText>()
        fun parse(s: String): Int? = s.trim().removePrefix("#").takeIf { Regex("[0-9a-fA-F]{6}").matches(it) }
            ?.let { android.graphics.Color.parseColor("#$it") }
        Settings.CUSTOM_ROLES.forEach { (role, label) ->
            val row = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, dp(4))
            }
            val swatch = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(4).toFloat(); setStroke(dp(1), pal.border); setColor(Settings.customColor(this@MainActivity, role))
            }
            val swView = android.view.View(this).apply {
                background = swatch
                setOnClickListener {
                    pickColorDialog(label, parse(fields[role]?.text?.toString() ?: "") ?: Settings.customColor(this@MainActivity, role)) { c ->
                        fields.getValue(role).setText(Breeze.hex(c))
                    }
                }
            }
            row.addView(swView,
                android.widget.LinearLayout.LayoutParams(dp(28), dp(28)).apply { rightMargin = dp(12) })
            row.addView(android.widget.TextView(this).apply { text = label; textSize = 15f; setOnClickListener { swView.performClick() } },
                android.widget.LinearLayout.LayoutParams(0, -2, 1f))
            val e = EditText(this).apply {
                setText(Breeze.hex(Settings.customColor(this@MainActivity, role))); setSingleLine(); textSize = 14f
                typeface = android.graphics.Typeface.MONOSPACE; filters = arrayOf(android.text.InputFilter.LengthFilter(7))
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            }
            e.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) { parse(s.toString())?.let { swatch.setColor(it) } }
            })
            fields[role] = e
            row.addView(e, android.widget.LinearLayout.LayoutParams(dp(110), -2))
            // Dropper: opens the colour picker for this colour, the same as tapping its swatch.
            row.addView(android.widget.TextView(this).apply {
                text = "\uf1fb"; typeface = Fa.font(this@MainActivity); textSize = 18f
                gravity = android.view.Gravity.CENTER; setTextColor(pal.accent)
                setPadding(dp(10), dp(6), dp(2), dp(6))
                contentDescription = "Pick $label with the colour picker"
                setOnClickListener { swView.performClick() }
            }, android.widget.LinearLayout.LayoutParams(-2, -2))
            box.addView(row)
        }
        val dlg = AlertDialog.Builder(this).setTitle("Custom colours")
            .setView(android.widget.ScrollView(this).apply { addView(box) })
            .setPositiveButton("Save", null).setNegativeButton("Cancel", null)
            .setNeutralButton("Breeze Dark", null).create()
        dlg.setOnShowListener {
            // Fill every field with Breeze Dark's colours; nothing is saved until Save.
            dlg.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).setOnClickListener {
                Settings.CUSTOM_ROLES.keys.forEach { r -> fields.getValue(r).setText(Breeze.hex(Breeze.roleColor(Breeze.DARK, r))) }
            }
            dlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val bad = fields.filter { parse(it.value.text.toString()) == null }.map { Settings.CUSTOM_ROLES.getValue(it.key) }
                if (bad.isNotEmpty()) { notice("Use six-digit colours like #3a2a1a: ${bad.joinToString()}", true); return@setOnClickListener }
                fields.forEach { (r, e) -> Settings.setCustomColor(this, r, "#" + e.text.toString().trim().removePrefix("#").lowercase()) }
                Settings.setTheme(this, "custom")
                dlg.dismiss(); applyTheme()
            }
        }
        dlg.show()
    }

    private fun textDialog(title: String, value: String, hintText: String, ok: (String) -> Unit) {
        val e = EditText(this).apply { setText(value); hint = hintText; setSingleLine(); inputType = InputType.TYPE_TEXT_VARIATION_URI }
        val box = FrameLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(e) }
        AlertDialog.Builder(this).setTitle(title).setView(box)
            .setPositiveButton("Save") { _, _ -> e.text.toString().trim().takeIf { it.isNotEmpty() }?.let(ok) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun about() = start(AboutActivity::class.java)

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
                KeyEvent.KEYCODE_H -> { start(HistoryActivity::class.java); return true }
                KeyEvent.KEYCODE_D -> { if (e.isShiftPressed) start(BookmarksActivity::class.java) else toggleBookmark(); return true }
                KeyEvent.KEYCODE_U -> { t?.let { showSources(it) }; return true }
                KeyEvent.KEYCODE_P -> { t?.print(); return true }
                KeyEvent.KEYCODE_S -> { t?.save(); return true }
                KeyEvent.KEYCODE_TAB -> { if (tabs.isNotEmpty()) switchTo((current + if (e.isShiftPressed) tabs.size - 1 else 1) % tabs.size); return true }
                in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9 -> { switchTo(if (e.keyCode == KeyEvent.KEYCODE_9) tabs.lastIndex else e.keyCode - KeyEvent.KEYCODE_1); return true }
            }
            if (e.isAltPressed && e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) { t?.goBack(); return true }
            if (e.isAltPressed && e.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) { t?.goForward(); return true }
            if (e.keyCode == KeyEvent.KEYCODE_F5) { t?.reload(e.isCtrlPressed); return true }
            if (e.keyCode == KeyEvent.KEYCODE_F11) { setFullscreen(!fullscreen); return true }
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

    /** Writes [bytes] into the public Downloads folder (Android 10 and later), reporting percent done. Null if it fails. */
    private fun writePublic(bytes: ByteArray, name: String, mime: String?, progress: (Int) -> Unit): android.net.Uri? {
        if (android.os.Build.VERSION.SDK_INT < 29) return null
        val resolver = contentResolver
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name)
            // Keep the real type: a zip saved as octet-stream shows up as a .bin file.
            val fromName = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            put(android.provider.MediaStore.Downloads.MIME_TYPE,
                mime?.takeIf { it.isNotBlank() && it != "application/octet-stream" } ?: fromName ?: "application/octet-stream")
            put(android.provider.MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { s ->
                var done = 0; var last = -5
                while (done < bytes.size) {
                    val n = minOf(65536, bytes.size - done)
                    s.write(bytes, done, n); done += n
                    val pct = done * 100 / bytes.size
                    if (pct - last >= 5 || done == bytes.size) { last = pct; progress(pct) }
                }
            } ?: throw java.io.IOException("no output stream")
            resolver.update(uri, android.content.ContentValues().apply { put(android.provider.MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            null
        }
    }

    /**
     * Saves a page-made download with the notice DownloadManager gives: progress while it writes,
     * then Open and Open folder. If the public folder can't be used, it goes to the app's own downloads folder.
     */
    private fun saveDownload(bytes: ByteArray, rawName: String, mime: String?) {
        val name = rawName.ifBlank { "download" }.let { n ->
            if (n.contains('.')) n
            else android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime ?: "")?.let { "$n.$it" } ?: n
        }
        val nm = getSystemService(android.app.NotificationManager::class.java)
        val canNotify = android.os.Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val chan = "downloads"
        if (android.os.Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(chan) == null)
            nm.createNotificationChannel(android.app.NotificationChannel(chan, "Downloads", android.app.NotificationManager.IMPORTANCE_LOW))
        val id = 40000 + (System.currentTimeMillis() % 1000).toInt()
        fun note(text: String, pct: Int, total: Int) = androidx.core.app.NotificationCompat.Builder(this, chan)
            .setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle(name).setContentText(text)
            .setProgress(total, pct, false).setOnlyAlertOnce(true)
        if (canNotify) nm.notify(id, note("Downloading", 0, 100).setOngoing(true).build())
        Thread {
            val uri = try {
                writePublic(bytes, name, mime) { pct -> if (canNotify) nm.notify(id, note("$pct%", pct, 100).setOngoing(true).build()) }
            } catch (e: Exception) { null }
            if (uri == null) {
                val f = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), name)
                runCatching { f.writeBytes(bytes) }
                runOnUiThread { nm.cancel(id); toast("Saved ${f.name} to app downloads") }
                return@Thread
            }
            runOnUiThread {
                if (!canNotify) { toast("Saved $name to Downloads"); return@runOnUiThread }
                val type = mime?.takeIf { it.isNotBlank() } ?: "*/*"
                val open = android.app.PendingIntent.getActivity(this, id,
                    android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri, type)
                        .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                    android.app.PendingIntent.FLAG_IMMUTABLE)
                val folder = android.app.PendingIntent.getActivity(this, id + 1,
                    android.content.Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                    android.app.PendingIntent.FLAG_IMMUTABLE)
                nm.notify(id, note("Download complete", 0, 0).setContentIntent(open).setAutoCancel(true)
                    .addAction(0, "Open", open).addAction(0, "Open folder", folder).build())
            }
        }.start()
    }

    override fun download(url: String, userAgent: String, contentDisposition: String?, mime: String?, cookies: String?, referer: String) {
        val name = URLUtil.guessFileName(url, contentDisposition, mime)
        when {
            url.startsWith("data:") -> {
                val data = url.substringAfter(',')
                val bytes = if (url.substringBefore(',').endsWith(";base64")) Base64.decode(data, Base64.DEFAULT) else Uri.decode(data).toByteArray()
                saveDownload(bytes, name, mime)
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
                DownloadBar.track(this, (getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(req), name)
            }
        }
    }

    // ---------------- Long-press menu ----------------

    override fun showLinkMenu(tab: BrowserTab, linkUrl: String?, imageUrl: String?) {
        val (x, y) = (tab as? BlinkTab)?.lastTouch() ?: (frame.width / 2 to frame.height / 2)
        val linkText = if (linkUrl != null) (tab as? BlinkTab)?.pressedLinkText() else null
        pageMenu(tab, PressInfo(link = linkUrl, image = imageUrl, frame = (tab as? BlinkTab)?.pressedFrame(), linkText = linkText), x, y)
    }

    override fun showVideoMenu(tab: BrowserTab, json: String) {
        val o = org.json.JSONObject(json)
        val src = o.optString("src")
        val paused = o.optBoolean("paused"); val muted = o.optBoolean("muted"); val loop = o.optBoolean("loop")
        val (x, y) = (tab as? BlinkTab)?.lastTouch() ?: (frame.width / 2 to frame.height / 2)
        fun vid(js: String) = tab.evaluate("(function(){var v=window.__fmV;if(!v)return;$js})()") {}
        val bar = listOf(
            CtxMenu.Act(if (paused) "\uf04b" else "\uf04c", if (paused) "Play" else "Pause") { vid("v.paused?v.play():v.pause()") },
            CtxMenu.Act(if (muted) "\uf6a9" else "\uf028", if (muted) "Unmute" else "Mute") { vid("v.muted=!v.muted") },
            CtxMenu.Act("\uf021", if (loop) "Loop on" else "Loop off") { vid("v.loop=!v.loop") },
            CtxMenu.Act("\uf065", "Fullscreen") { vid("if(v.requestFullscreen)v.requestFullscreen()") },
            CtxMenu.Act("\uf019", "Download") { if (src.startsWith("http")) download(src, tab.userAgent ?: "", null, null, null, "") }
        )
        pageMenu(tab, PressInfo(link = src.takeIf { it.startsWith("http") }), x, y, bar = bar, lead = listOf(CtxMenu.header("Video")))
    }

    override fun showFieldMenu(tab: BrowserTab) {
        val (x, y) = (tab as? BlinkTab)?.lastTouch() ?: (frame.width / 2 to frame.height / 2)
        val clip = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        val hasClip = clip.hasPrimaryClip() && (clip.primaryClip?.itemCount ?: 0) > 0
        val bar = buildList<CtxMenu.Act> {
            if (hasClip) add(CtxMenu.Act("\uf0ea", "Paste") {
                val t = clip.primaryClip?.getItemAt(0)?.coerceToText(this@MainActivity)?.toString().orEmpty()
                tab.evaluate("document.execCommand('insertText',false,${org.json.JSONObject.quote(t)})") {}
            })
            add(CtxMenu.Act("\uf065", "Select all") {
                tab.evaluate("(function(){var a=document.activeElement;if(a&&a.select)a.select();else document.execCommand('selectAll');})()") {}
            })
        }
        pageMenu(tab, PressInfo(), x, y, bar = bar, lead = listOf(CtxMenu.header("Text box")))
    }

    /** What was long-pressed on a page. */
    class PressInfo(val link: String? = null, val image: String? = null, val frame: String? = null, val linkText: String? = null)
    /** The long-press menu showing now (Back closes it). */
    private var ctxPopup: android.widget.PopupWindow? = null
    private var ctxOnBack: (() -> Unit)? = null

    /**
     * The long-press menu for a page: an icon bar (given, for a text selection; otherwise copy and
     * share for what was pressed), then [lead] rows (the selection's), then rows for the link,
     * image, page, frame and developer tools. Shown at screen point ([x], [y]).
     */
    fun pageMenu(tab: BrowserTab, info: PressInfo, x: Int, y: Int, bar: List<CtxMenu.Act>? = null, lead: List<CtxMenu.Row> = emptyList(),
                 focusable: Boolean = true, onBack: (() -> Unit)? = null, keepH: Int? = null, onDismiss: () -> Unit = {}): android.widget.PopupWindow {
        ctxPopup?.dismiss()
        val isTool = tools.containsKey(tab.id)
        val pageAddr = Tools.display(tab.url)
        val web = tab.url.startsWith("http")
        fun share(text: String, subject: String? = null) = startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text).apply { subject?.let { putExtra(Intent.EXTRA_SUBJECT, it) } }, null))
        fun copy(text: String, what: String) { (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(what, text)); if (android.os.Build.VERSION.SDK_INT < 33) notice("$what copied") }
        val ua = (tab as? BlinkTab)?.web?.settings?.userAgentString ?: ""
        // The icon bar: for a link, copy its address or its text, and share it; for an image, copy it,
        // download it, or open it in the pixel editor; otherwise copy and share the page's address.
        val icons = bar ?: buildList<CtxMenu.Act> {
            info.link?.let { l ->
                add(CtxMenu.Act("\uf0c1", "Copy link") { copy(l, "Link address") }.apply { extra = "\uf0c5" })
                info.linkText?.takeIf { it.isNotBlank() }?.let { t -> add(CtxMenu.Act("\uf036", "Copy text") { copy(t, "Link text") }.apply { extra = "\uf0c5" }) }
                add(CtxMenu.Act("\uf1e0", "Share link") { share(l) })
            }
            info.image?.let { img ->
                add(CtxMenu.Act("\uf0c5", "Copy image") { copyImage(tab, img) })
                add(CtxMenu.Act("\uf019", "Download image") { download(img, ua, null, null, tab.cookieHeader(img), tab.url) })
                add(CtxMenu.Act("\uf1fc", "Open in pixel editor") { openImageInPixel(tab, img) })
            }
            if (isEmpty()) {
                add(CtxMenu.Act("\uf0c5", "Copy page address") { copy(pageAddr, "Address") })
                add(CtxMenu.Act("\uf1e0", "Share page") { share(pageAddr, tab.title) })
            }
        }

        val rows = mutableListOf<CtxMenu.Row>()
        rows += lead
        info.link?.let { l ->
            rows += CtxMenu.header("Link")
            rows += CtxMenu.Row("Open in new tab", "\uf35d", l.take(120), false, false) { newTab(l, false) }
            rows += CtxMenu.Row("Open in background tab", "\uf24d", null, false, false) { val cur = current; newTab(l, false); switchTo(cur) }
            rows += CtxMenu.Row("Open with a separate login", "\uf21b", null, false, false) { newTab(l, true) }
            rows += CtxMenu.Row("Open in split screen", "\uf0db", null, false, false) { val cur = current; newTab(l, false); val nt = current; switchTo(cur); runCatching { startSplit(tabs[nt]) } }
            if (!l.startsWith("firmament:")) rows += CtxMenu.Row("Download linked file", "\uf019", null, false, false) { download(l, ua, null, null, tab.cookieHeader(l), tab.url) }
        }
        info.image?.let { img ->
            rows += CtxMenu.header("Image")
            rows += CtxMenu.Row("Open image in new tab", "\uf03e", null, false, false) { newTab(img, false) }
            rows += CtxMenu.Row("Search for this image", "\uf002", null, false, false) { newTab("https://lens.google.com/uploadbyurl?url=" + Uri.encode(img), false) }
        }
        rows += CtxMenu.header(if (isTool) "This tool" else "Page")
        if (tab.canGoBack()) rows += CtxMenu.Row("Back", "\uf060", null, false, false) { tab.goBack() }
        if (tab.canGoForward()) rows += CtxMenu.Row("Forward", "\uf061", null, false, false) { tab.goForward() }
        rows += CtxMenu.Row("Reload", "\uf021", null, false, false) { tab.reload(false) }
        if (web || isTool) {
            val bm = Bookmarks.findByUrl(if (isTool) pageAddr else tab.url)
            rows += CtxMenu.Row(if (bm != null) "Edit bookmark" else "Add to bookmarks", "\uf005", null, false, false) {
                if (isTool) { if (bm != null) editBookmark(bm) else editBookmark(Bookmarks.add(Bookmarks.lastFolder, tab.title.ifBlank { pageAddr }, pageAddr, null), justAdded = true) }
                else toggleBookmark()
            }
            rows += CtxMenu.Row("Add to Speed Dial", "\uf009", null, false, false) { notice(if (Dial.addTile(this, tab.title.ifBlank { pageAddr }, pageAddr)) "Added to Speed Dial" else "Already on Speed Dial"); refreshDials() }
        }
        if (web) {
            rows += CtxMenu.Row("Find in page", "\uf002", null, false, false) { showFind() }
            rows += CtxMenu.Row("Reader view", "\uf518", null, false, false) { openReader() }
            rows += CtxMenu.Row("Translate to " + langName(translateLang()), "\uf1ab", null, false, false) { translatePage(translateLang()) }
            rows += CtxMenu.Row("Screenshot", "\uf030", null, false, false) { capture(false) }
            rows += CtxMenu.Row("Save page", "\uf0c7", null, false, false) { tab.save() }
            rows += CtxMenu.Row("Print", "\uf02f", null, false, false) { tab.print() }
        }
        info.frame?.takeIf { it.isNotBlank() && it != tab.url }?.let { f ->
            rows += CtxMenu.header("Frame")
            rows += CtxMenu.Row("Open frame in new tab", "\uf2d0", f.take(120), false, false) { newTab(f, false) }
            rows += CtxMenu.Row("View frame source", "\uf121", null, false, false) { viewSource(tab, f) }
            rows += CtxMenu.Row("Copy frame address", "\uf0c5", null, false, false) { copy(f, "Frame address") }
        }
        rows += CtxMenu.header("Developer")
        if (web) rows += CtxMenu.Row("View page source", "\uf121", null, false, false) { viewSource(tab, tab.url) }
        rows += CtxMenu.Row("Inspect", "\uf188", null, false, false) { tab.toggleInspector((frame.width / density).roundToInt()) }
        if (web) rows += CtxMenu.Row("Pick element → Dev Studio", "\uf245", null, false, false) { tab.startPicker() }
        val pop = CtxMenu.show(this, frame, x, y, icons, rows, focusable, keepH = keepH) { if (ctxPopup != null) { ctxPopup = null; ctxOnBack = null }; onDismiss() }
        ctxPopup = pop; ctxOnBack = onBack
        return pop
    }

    /** The menu for a text selection: the edit icons (only those that apply), then the page rows. */
    private var selPop: android.widget.PopupWindow? = null

    fun showSelectionMenu(tab: BlinkTab, text: String, editable: Boolean) {
        // The selection changes as the person adjusts it: rebuild the menu, but at the height they set.
        val keepH = selPop?.takeIf { it.isShowing }?.height
        selPop?.dismiss()
        val (x, y) = tab.lastTouch()
        val clip = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        fun toClip() = clip.setPrimaryClip(ClipData.newPlainText("text", text))
        val bar = mutableListOf<CtxMenu.Act>()
        if (editable) bar += CtxMenu.Act("", "Cut") { toClip(); tab.evaluate("document.execCommand('cut')") {} }
        bar += CtxMenu.Act("", "Copy") { toClip(); if (android.os.Build.VERSION.SDK_INT < 33) notice("Text copied") }
        if (editable) bar += CtxMenu.Act("", "Paste") {
            val t = clip.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
            tab.evaluate("document.execCommand('insertText',false,${org.json.JSONObject.quote(t)})") {}
        }
        if (editable) bar += CtxMenu.Act("", "Delete") { tab.evaluate("document.execCommand('delete')") {} }
        bar += CtxMenu.Act("", "Select all") { tab.evaluate("document.execCommand('selectAll')") {} }
        bar += CtxMenu.Act("", "Share") {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
        }
        val search = CtxMenu.Row("Search the web", "", text.take(80), false, false) {
            newTab("https://www.google.com/search?q=" + Uri.encode(text), false)
        }
        selPop = pageMenu(tab, PressInfo(), x, y, bar = bar, lead = listOf(CtxMenu.header("Selected text"), search),
            focusable = false, keepH = keepH, onDismiss = { tab.selectionMenuUp = false; selPop = null })
        tab.selectionMenuUp = true
    }

    fun hideSelectionMenu() {
        selPop?.dismiss(); selPop = null
    }

    /**
     * Selecting text in the address bar: Firmament's cut, copy, paste, select all and share menu comes up
     * at the bottom (where the navigation bar is), instead of the system's toolbar.
     */
    private fun urlSelectionCallback() = object : android.view.ActionMode.Callback {
        private var sheet: android.widget.PopupWindow? = null
        override fun onCreateActionMode(mode: android.view.ActionMode, menu: android.view.Menu): Boolean {
            // An empty floating bar: the system shows nothing, and this menu takes its place.
            sheet?.dismiss()
            val bar = listOf(
                CtxMenu.Act("\uf0c4", "Cut") { urlBar.onTextContextMenuItem(android.R.id.cut) },
                CtxMenu.Act("\uf0c5", "Copy") { urlBar.onTextContextMenuItem(android.R.id.copy) },
                CtxMenu.Act("\uf0ea", "Paste") { urlBar.onTextContextMenuItem(android.R.id.paste) },
                CtxMenu.Act("\uf065", "Select all") { urlBar.onTextContextMenuItem(android.R.id.selectAll) },
                CtxMenu.Act("\uf1e0", "Share") {
                    val a0 = urlBar.selectionStart.coerceAtLeast(0); val a1 = urlBar.selectionEnd.coerceAtLeast(a0)
                    val text = urlBar.text.substring(a0, a1).ifBlank { urlBar.text.toString() }
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
                },
            )
            // What the selection (or the whole address) is, taken now, as the menu opens.
            val a0 = urlBar.selectionStart.coerceAtLeast(0); val a1 = urlBar.selectionEnd.coerceAtLeast(a0)
            val picked = urlBar.text.substring(a0, a1).ifBlank { urlBar.text.toString() }
            fun copyText(what: String, text: String) { (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(what, text)); if (android.os.Build.VERSION.SDK_INT < 33) notice("$what copied") }
            fun shareText(text: String) = startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
            val rows = listOf(
                CtxMenu.Row("Go to it", "\uf061", picked.take(80), false, false) { go(picked) },
                CtxMenu.Row("Search the web for it", "\uf002", null, false, false) { newTab("https://www.google.com/search?q=" + Uri.encode(picked), false) },
                CtxMenu.Row("Paste and go", "\uf0ea", null, false, false) { urlBar.onTextContextMenuItem(android.R.id.paste); go(urlBar.text.toString()) },
                CtxMenu.Row("Copy page address", "\uf0c5", null, false, false) { tab()?.url?.let { copyText("Page address", it) } },
                CtxMenu.Row("Share page", "\uf1e0", null, false, false) { tab()?.url?.let { shareText(it) } },
                CtxMenu.Row("Clear the address", "\uf00d", null, true, false) { urlBar.setText("") },
            )
            // Dropped down from the address bar, across the page width, like the media bar from a tab.
            val nb = navBar ?: urlBar
            val loc = IntArray(2); nb.getLocationInWindow(loc)
            sheet = CtxMenu.show(this@MainActivity, frame, 0, 0, bar, rows, focusable = false, below = loc[1] + nb.height)
            return true
        }
        override fun onPrepareActionMode(mode: android.view.ActionMode, menu: android.view.Menu): Boolean = false
        override fun onActionItemClicked(mode: android.view.ActionMode, item: android.view.MenuItem): Boolean = false
        override fun onDestroyActionMode(mode: android.view.ActionMode) { sheet?.dismiss(); sheet = null }
    }

    /** An image the page showed, fetched with the page's cookies (on a background thread). */
    private class Fetched(val name: String, val mime: String, val bytes: ByteArray)

    private fun fetchImage(tab: BrowserTab, img: String, then: (Fetched) -> Unit) {
        // WebView calls must happen on the main thread, so the user agent and cookies are read here, not in the background.
        val ua = (tab as? BlinkTab)?.web?.settings?.userAgentString
        val cookie = tab.cookieHeader(img)
        val referer = tab.url
        kotlin.concurrent.thread {
            runCatching {
                val conn = java.net.URL(img).openConnection() as java.net.HttpURLConnection
                conn.instanceFollowRedirects = true; conn.connectTimeout = 15_000; conn.readTimeout = 30_000
                ua?.let { conn.setRequestProperty("User-Agent", it) }
                cookie?.let { conn.setRequestProperty("Cookie", it) }
                if (referer.isNotBlank()) conn.setRequestProperty("Referer", referer)
                val bytes = conn.inputStream.use { it.readBytes() }
                if (bytes.size > 25_000_000) error("that image is too big")
                val mime = (conn.contentType ?: "image/png").substringBefore(';').trim()
                val name = runCatching { java.net.URI(img).path.substringAfterLast('/') }.getOrDefault("").ifBlank { "image" }
                Fetched(name, mime, bytes)
            }.onSuccess { f -> runOnUiThread { then(f) } }
             .onFailure { e -> runOnUiThread { notice("Couldn't load that image: ${e.message}") } }
        }
    }

    /** Copy an image to the clipboard as an image (other apps can paste it). */
    private fun copyImage(tab: BrowserTab, img: String) = fetchImage(tab, img) { f ->
        val ext = when (f.mime) { "image/jpeg" -> "jpg"; "image/gif" -> "gif"; "image/webp" -> "webp"; else -> "png" }
        val file = java.io.File(java.io.File(cacheDir, "share").apply { mkdirs() }, "copied-image.$ext")
        file.writeBytes(f.bytes)
        val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", file)
        (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newUri(contentResolver, "image", uri))
        toast("Image copied")
    }

    /** Open an image the page showed in the pixel editor (as a new drawing). */
    private fun openImageInPixel(tab: BrowserTab, img: String) = fetchImage(tab, img) { f ->
        PixelTool.pending = PixelPending(f.name, f.mime, f.bytes)
        openTool("pixel")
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
        val p = pal
        val served = SourceEntry(t.url, "text/html", 0, "", raw = false, fetchUrl = t.url)
        val list = listOf(served) + captured
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(6), dp(14), dp(6)) }
        val dialog = AlertDialog.Builder(this).setTitle("View source")
            .setView(ScrollView(this).apply { addView(box) })
            .setNegativeButton("Close", null).create()
        list.forEach { e ->
            val (icon, title, sub) = when {
                e.fetchUrl != null -> Triple("\uf15c", "Page as served", "The HTML straight from the server, downloaded with this tab's login")
                e.raw -> Triple(if ("css" in e.mime) "\uf53f" else if ("javascript" in e.mime) "\uf121" else "\uf0ac",
                    e.url.substringAfterLast('/').substringBefore('?').ifBlank { e.url }, "${e.mime} · ${e.status} · ${e.body.length / 1024} KB · as received")
                else -> Triple("\uf1bb", "Live page now", "The page as it is now, after scripts changed it · ${e.body.length / 1024} KB")
            }
            box.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(12), dp(10), dp(12))
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(p.alt); setStroke(dp(1), p.border); cornerRadius = dp(6).toFloat()
                }
                foreground = android.util.TypedValue().let { tv -> theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true); getDrawable(tv.resourceId) }
                addView(TextView(this@MainActivity).apply { text = icon; typeface = Fa.font(this@MainActivity); textSize = 18f; setTextColor(p.accent); gravity = Gravity.CENTER },
                    LinearLayout.LayoutParams(dp(34), WRAP_CONTENT))
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, dp(6), 0)
                    addView(TextView(this@MainActivity).apply { text = title; textSize = 15.5f; setTextColor(p.text); typeface = android.graphics.Typeface.DEFAULT_BOLD; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE })
                    addView(TextView(this@MainActivity).apply { text = sub; textSize = 12.5f; setTextColor(p.muted); maxLines = 2 })
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(TextView(this@MainActivity).apply { text = Fa.MORE; typeface = Fa.font(this@MainActivity); textSize = 13f; setTextColor(p.muted) })
                setOnClickListener { dialog.dismiss(); openEditor(e, t) }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) })
        }
        if (captured.none { it.raw }) box.addView(TextView(this).apply {
            text = "Tip: turn on Display › Precise mode to also list every file the page loaded, exactly as received."
            textSize = 12.5f; setTextColor(p.muted); setPadding(dp(2), dp(4), dp(2), dp(4))
        })
        dialog.show()
    }

    private val http by lazy { okhttp3.OkHttpClient.Builder().followRedirects(true).build() }

    /** Download [url] the way the tab would (its user agent and cookies) and open the response in the editor. */
    private fun fetchSource(url: String, t: BrowserTab, then: (SourceEntry) -> Unit) {
        notice("Downloading source…")
        // WebView may only be touched on the UI thread, so read these first.
        val ua = try { t.userAgent } catch (e: Exception) { null }
        val cookies = try { t.cookieHeader(url) } catch (e: Exception) { null }
        kotlin.concurrent.thread {
            val entry = try {
                val req = okhttp3.Request.Builder().url(url)
                ua?.let { req.header("User-Agent", it) }
                cookies?.takeIf { it.isNotBlank() }?.let { req.header("Cookie", it) }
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

    // ---------------- Address bar: previous sites, like Vivaldi ----------------

    private var suggestPop: android.widget.PopupWindow? = null

    private fun hideSuggest() { suggestPop?.dismiss(); suggestPop = null }

    /** Rows of earlier sites under the address bar. Tap a row to open it; the arrow puts its address in the bar. */
    private fun showSuggest(typed: String) {
        if (!urlBar.hasFocus()) { hideSuggest(); return }
        val q = typed.trim().lowercase()
        val hits = if (q.isEmpty()) History.recent(6, History.activeOwner) else History.recent(400, History.activeOwner)
            .filter { it.url.lowercase().contains(q) || it.title.lowercase().contains(q) }
            .sortedBy { v -> if (v.url.lowercase().substringAfter("://").startsWith(q) || v.title.lowercase().startsWith(q)) 0 else 1 }
            .take(6)
        if (hits.isEmpty()) { hideSuggest(); return }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(pal.view); elevation = dp(6).toFloat() }
        hits.forEach { v ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(8), dp(4), dp(8)) }
            val lines = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            lines.addView(TextView(this).apply {
                text = v.title.ifBlank { v.url }; setTextColor(pal.text); textSize = 14f
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            })
            lines.addView(TextView(this).apply {
                text = v.url; setTextColor(pal.muted); textSize = 12f
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            })
            row.addView(lines, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            row.addView(TextView(this).apply {
                text = "↖"; setTextColor(pal.muted); textSize = 18f; gravity = Gravity.CENTER
                setPadding(dp(12), 0, dp(8), 0); contentDescription = "Put this address in the bar"
                setOnClickListener { urlBar.setText(v.url); urlBar.setSelection(v.url.length) }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            row.setOnClickListener { hideSuggest(); go(v.url) }
            col.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        val pop = suggestPop ?: android.widget.PopupWindow(col, urlBar.width, WRAP_CONTENT, false).also { suggestPop = it }
        pop.contentView = col
        pop.isOutsideTouchable = true; pop.isFocusable = false
        if (pop.isShowing) pop.update(urlBar, 0, dp(4), urlBar.width, WRAP_CONTENT)
        else pop.showAsDropDown(urlBar, 0, dp(4))
    }

    // ---------------- Default browser ----------------

    private val roleLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { }

    /** Asks Android to make Firmament the default browser (the system shows the choice). */
    private fun requestDefaultBrowser() {
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            val rm = getSystemService(android.app.role.RoleManager::class.java)
            if (rm.isRoleHeld(android.app.role.RoleManager.ROLE_BROWSER)) {
                Toast.makeText(this, "Firmament is already your default browser.", Toast.LENGTH_SHORT).show(); return
            }
            if (rm.isRoleAvailable(android.app.role.RoleManager.ROLE_BROWSER)) {
                roleLauncher.launch(rm.createRequestRoleIntent(android.app.role.RoleManager.ROLE_BROWSER)); return
            }
        }
        startActivity(Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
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
        tabs.filter { (it.url.startsWith("http") || it.url == Dial.URL) && !it.isPrivate }.forEach { t ->
            arr.put(JSONObject().put("url", t.url).put("title", t.title).put("session", t.session).put("group", t.group ?: "")
                .put("engine", t.engine.name).put("personality", t.personality.name)
                .put("screen", JSONObject().put("name", t.screen.name).put("w", t.screen.physicalW)
                    .put("h", t.screen.physicalH).put("scale", t.screen.osScale).put("taskbar", t.screen.taskbarCss))
                .put("scrolled", t.scrolled).put("precise", (t as? BlinkTab)?.precise == true)
                .put("current", t === tab()))
        }
        val gj = JSONObject(); groups.forEach { (id, g) -> if (tabs.any { it.group == id && !it.isPrivate }) gj.put(id, JSONObject().put("name", g.name).put("color", g.color)) }
        getSharedPreferences("tabs", MODE_PRIVATE).edit()
            .putString("tabs", arr.toString()).putString("groups", gj.toString()).putInt("nextSession", nextSession).putInt("nextGroup", nextGroup).apply()
    }

    private fun restoreTabs(): Boolean {
        val prefs = getSharedPreferences("tabs", MODE_PRIVATE)
        val arr = try { JSONArray(prefs.getString("tabs", "[]")) } catch (e: Exception) { JSONArray() }
        if (arr.length() == 0) return false
        nextSession = prefs.getInt("nextSession", 1); nextGroup = prefs.getInt("nextGroup", 1)
        runCatching { JSONObject(prefs.getString("groups", "{}")!!).let { gj -> gj.keys().forEach { k -> val o = gj.getJSONObject(k); groups[k] = TabGroup(o.optString("name", "Group"), o.optInt("color", GROUP_COLORS[0])) } } }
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
            t.group = j.optString("group").ifBlank { null }?.takeIf { groups.containsKey(it) }
            (t as? BlinkTab)?.precise = j.optBoolean("precise")
            tabs.add(t)
            // A tool tab (Email, Notes…) gets its tool back, with its bridge, as when it was opened;
            // loading it bare left the page without its bridge ("Fm is not defined").
            val url = j.getString("url")
            Tools.forUrl(url)?.let { d -> if (t is BlinkTab) attachTool(t, d, url) }
            t.applySettings(); t.load(tools[t.id]?.startUrl() ?: url)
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

    /** The open tab's outline: rounded top, fillets flaring out at the bottom by [f] on each side. */
private fun tabOutline(w: Float, bottom: Float, sw: Float, r: Float, f: Float, close: Boolean): android.graphics.Path {
        val h2 = sw / 2
        return android.graphics.Path().apply {
                moveTo(-f, bottom)
                arcTo(android.graphics.RectF(-2 * f + h2, bottom - 2 * f, h2, bottom), 90f, -90f)
                lineTo(h2, r + h2)
                arcTo(android.graphics.RectF(h2, h2, h2 + 2 * r, h2 + 2 * r), 180f, 90f)
                lineTo(w - h2 - r, h2)
                arcTo(android.graphics.RectF(w - h2 - 2 * r, h2, w - h2, h2 + 2 * r), 270f, 90f)
                lineTo(w - h2, bottom - f)
                arcTo(android.graphics.RectF(w - h2, bottom - 2 * f, w + 2 * f - h2, bottom), 180f, -90f)
                if (close) { lineTo(w + f, bottom); lineTo(-f, bottom); close() }
        }
    }
