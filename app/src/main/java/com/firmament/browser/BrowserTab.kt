package com.firmament.browser

import android.app.Activity
import android.graphics.Bitmap
import android.net.Uri
import android.view.View

/** One captured resource. raw=true means the exact bytes the server sent. */
data class SourceEntry(
    val url: String,
    val mime: String,
    val status: Int,
    val body: String,
    val raw: Boolean,
    val time: Long = System.currentTimeMillis(),
    /** If set, the body is downloaded when opened (page as served, with the tab's cookies). */
    val fetchUrl: String? = null,
)

/** What a tab needs from the activity that hosts it. */
interface TabHost {
    val activity: Activity
    /** A tab's state (title/url/progress) changed. */
    fun onTabChanged(tab: BrowserTab)
    /** window.open / target=_blank: create a new Blink tab in the same login session and show it. */
    fun openPopup(from: BrowserTab): BlinkTab
    fun closeTab(tab: BrowserTab)
    /** <input type=file>. Call cb with the chosen files, or null if cancelled. */
    fun pickFiles(accept: Array<String>, multiple: Boolean, cb: (Array<Uri>?) -> Unit)
    fun download(url: String, userAgent: String, contentDisposition: String?, mime: String?, cookies: String?, referer: String)
    /** Long-press on a link or image. */
    fun showLinkMenu(tab: BrowserTab, linkUrl: String?, imageUrl: String?)
    /** Long-press on an empty text box: paste from the clipboard, select all, and the page's rows. */
    fun showFieldMenu(tab: BrowserTab) {}
    /** A long press on a video: [json] is the video's state (src, paused, muted, loop). */
    fun showVideoMenu(tab: BrowserTab, json: String) {}
    /** Element picker result: send to the playground. */
    fun onElementPicked(html: String, css: String, pageUrl: String)
    fun onFindResult(active: Int, total: Int)
    /** A view-source: link or address. */
    fun viewSource(tab: BrowserTab, url: String)
    /** The page (main frame, [origin]) has a login form. */
    fun onLoginForm(tab: BrowserTab, origin: String) {}
    /** A login was submitted on [origin]. */
    fun onLoginSubmitted(tab: BrowserTab, origin: String, user: String, pass: String) {}
}

/**
 * Common face of a tab, whatever engine draws it.
 * [session] names the login jar: tabs with the same session share cookies/storage,
 * tabs with different sessions are fully separate (different logins side by side).
 */
abstract class BrowserTab(val host: TabHost, val id: String, val session: String) {
    val activity: Activity get() = host.activity
    abstract val engine: Engine
    /** Tab group (stack) this tab belongs to, or null. */
    var group: String? = null
    /** The tab a page opened this one from (a pop-up or target=_blank): Back on its first page returns there. */
    var openerId: String? = null
    /** Private tabs use sessions named p1, p2…: their own cookie jar, no history, wiped on close. */
    val isPrivate: Boolean get() = session.startsWith("p")
    /** The tab's speaker button: volume 0–1 and mute for the page's media. */
    var volume = 1f
    var muted = false
    open fun applyVolume() {}
    abstract val view: View

    var title: String = "New tab"; protected set
    var url: String = ""; protected set
    var progress: Int = 100; protected set
    /** A tool reported a problem: the address bar's load bar shows it in the problem colour until its next work starts. */
    var loadProblem = false
    /** The page has a header (a .bar). Tools without one keep the nav bar's underline. */
    var pageHasHeader = false
    /** A tool reports its own busy work here: the address bar's load bar shows it, like a page load. */
    fun setLoadProgress(p: Int) { progress = p; changed() }
    /** Origin of the login form on the current page, if one was found. */
    var loginOrigin: String? = null
    /** Fill a login into the current page's form. Only fills if the page is still [origin]. */
    open fun fillLogin(origin: String, user: String, pass: String): Boolean = false
    /** The page's icon (favicon), null until known. */
    var icon: android.graphics.Bitmap? = null; protected set
    /** The site's own colour (<meta name="theme-color">), for the "match the page" tab bar. */
    var themeColor: Int? = null; protected set

    var personality: Personality = Personality.PHONE
    var screen: FakeScreen = FakeScreen.OFF
    /** false = scaled to fit the phone; true = 100% zoom, pan around the big screen. */
    var scrolled: Boolean = false

    protected fun changed() = activity.runOnUiThread { host.onTabChanged(this) }

    abstract fun load(url: String)
    /** hard=true bypasses the HTTP cache. Cookies & storage are untouched, so you stay logged in. */
    abstract fun reload(hard: Boolean)
    /** Stop the page loading. */
    open fun stop() {}
    abstract fun goBack(): Boolean
    abstract fun goForward()
    abstract fun canGoBack(): Boolean
    abstract fun canGoForward(): Boolean
    /** Cookies this tab would send to [url] (null if the engine doesn't expose them). */
    open fun cookieHeader(url: String): String? = null
    open val userAgent: String? get() = null
    /** Text size in percent (Blink only). */
    open var textZoom: Int
        get() = 100
        set(_) { activity.notice("Text size is only available on Blink tabs") }
    /** Darken pages that have no dark theme (Blink only, needs the app's dark theme). */
    open var forceDark: Boolean
        get() = false
        set(_) { activity.notice("Force dark is only available on Blink tabs") }
    /** Push personality + fake screen into the engine, then reload. */
    abstract fun applySettings()
    abstract fun print()
    abstract fun save()
    abstract fun toggleInspector(phoneCssWidth: Int)
    abstract fun getSources(cb: (List<SourceEntry>) -> Unit)
    /** Replace the page with edited HTML, keeping the tab's URL, cookies and login. */
    abstract fun preview(html: String, baseUrl: String)
    /** Apply an edit to the running page without reloading. Returns a short description of what happened. */
    abstract fun applyLive(entry: SourceEntry, text: String, cb: (String) -> Unit)
    abstract fun find(query: String)
    abstract fun findNext(forward: Boolean)
    abstract fun clearFind()
    /** Tap-to-pick an element and send its HTML + matching CSS to the playground. */
    abstract fun startPicker()
    /** Run JavaScript in the page; cb gets the JSON-encoded result. */
    abstract fun evaluate(js: String, cb: (String?) -> Unit)
    abstract fun screenshot(cb: (Bitmap?) -> Unit)
    abstract fun destroy()
}
