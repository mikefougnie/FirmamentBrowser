package com.firmament.browser

import android.content.Context
import android.graphics.Bitmap
import android.os.Environment
import android.view.View
import android.widget.Toast
import org.json.JSONObject
import org.mozilla.geckoview.BuildConfig as GeckoBuild
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import java.io.File

/**
 * Firefox/Gecko engine via GeckoView.
 * Separate logins per tab use Gecko "contexts" (same mechanism as Firefox containers).
 * NOTE: GeckoView's API shifts between releases; if this file fails to compile after
 * a version bump, it's almost always a renamed delegate method.
 */
class GeckoTab(host: TabHost, id: String, session: String, deferOpen: Boolean = false) : BrowserTab(host, id, session) {
    override val engine = Engine.GECKO
    private val gv = GeckoView(host.activity)
    override val view: View get() = gv
    private val gs: GeckoSession
    /** The GeckoSession (for add-ons that open tabs: GeckoView opens it itself). */
    val geckoSession: GeckoSession get() = gs
    private var port: WebExtension.Port? = null
    private var pendingSources: ((List<SourceEntry>) -> Unit)? = null

    init {
        val settings = GeckoSessionSettings.Builder()
            .contextId("s-$session")                                   // separate cookie jar per session
            .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_MOBILE)   // honour meta viewport (we rewrite it)
            .usePrivateMode(session.startsWith("p"))                 // private tab: nothing kept after it closes
            .build()
        gs = GeckoSession(settings)
        gs.permissionDelegate = object : GeckoSession.PermissionDelegate {
            override fun onAndroidPermissionsRequest(session: GeckoSession, permissions: Array<out String>?, callback: GeckoSession.PermissionDelegate.Callback) {
                val p = permissions ?: return callback.reject()
                val m = MainActivity.instance ?: return callback.reject()
                m.askAndroid(arrayOf(*p)) { ok -> if (ok) callback.grant() else callback.reject() }
            }
            override fun onContentPermissionRequest(session: GeckoSession, perm: GeckoSession.PermissionDelegate.ContentPermission): GeckoResult<Int>? {
                val kind = when (perm.permission) {
                    GeckoSession.PermissionDelegate.PERMISSION_GEOLOCATION -> SitePerms.LOCATION
                    GeckoSession.PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION -> if (isPrivate) return GeckoResult.fromValue(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY) else SitePerms.NOTIFY
                    else -> return GeckoResult.fromValue(GeckoSession.PermissionDelegate.ContentPermission.VALUE_PROMPT)
                }
                val host = android.net.Uri.parse(perm.uri).host ?: return GeckoResult.fromValue(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
                val r = GeckoResult<Int>()
                SitePerms.decide(activity, host, listOf(kind)) { ok ->
                    r.complete(if (ok) GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW else GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
                }
                return r
            }
            override fun onMediaPermissionRequest(session: GeckoSession, uri: String, video: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
                                                  audio: Array<out GeckoSession.PermissionDelegate.MediaSource>?, callback: GeckoSession.PermissionDelegate.MediaCallback) {
                val host = android.net.Uri.parse(uri).host ?: return callback.reject()
                val kinds = listOfNotNull(if (!video.isNullOrEmpty()) SitePerms.CAMERA else null, if (!audio.isNullOrEmpty()) SitePerms.MIC else null)
                SitePerms.decide(activity, host, kinds) { ok ->
                    if (ok) callback.grant(video?.firstOrNull(), audio?.firstOrNull()) else callback.reject()
                }
            }
        }
        gs.mediaSessionDelegate = object : org.mozilla.geckoview.MediaSession.Delegate {
            private var title = ""
            private fun site() = runCatching { android.net.Uri.parse(url).host }.getOrNull() ?: ""
            override fun onActivated(session: GeckoSession, ms: org.mozilla.geckoview.MediaSession) { Playback.gecko[id] = ms }
            override fun onDeactivated(session: GeckoSession, ms: org.mozilla.geckoview.MediaSession) { Playback.update(activity, id, false, title, site()) }
            override fun onMetadata(session: GeckoSession, ms: org.mozilla.geckoview.MediaSession, meta: org.mozilla.geckoview.MediaSession.Metadata) {
                title = meta.title ?: ""; Playback.gecko[id] = ms }
            override fun onPlay(session: GeckoSession, ms: org.mozilla.geckoview.MediaSession) { Playback.gecko[id] = ms; Playback.update(activity, id, true, title.ifBlank { this@GeckoTab.title }, site()) }
            override fun onPause(session: GeckoSession, ms: org.mozilla.geckoview.MediaSession) { Playback.update(activity, id, false, title, site()) }
            override fun onStop(session: GeckoSession, ms: org.mozilla.geckoview.MediaSession) { Playback.update(activity, id, false, title, site()) }
        }
        gs.contentBlockingDelegate = object : org.mozilla.geckoview.ContentBlocking.Delegate {
            override fun onContentBlocked(session: GeckoSession, event: org.mozilla.geckoview.ContentBlocking.BlockEvent) { Blocker.bump(id) }
        }
        gs.contentDelegate = object : GeckoSession.ContentDelegate {
            // Android may stop the page's process while Firmament is in the background (memory);
            // the page would stay black. Start it again and reload where it was.
            // A video's (or page's) own full-screen button.
            override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) { (host as? MainActivity)?.let { m -> m.runOnUiThread { m.setFullscreen(fullScreen, quiet = true) } } }
            override fun onKill(session: GeckoSession) { revive("Android closed this page to save memory; reloaded it.") }
            override fun onCrash(session: GeckoSession) { revive("The page crashed; reloaded it.") }
            override fun onTitleChange(session: GeckoSession, t: String?) { title = t ?: title; changed() }
            // A long press on the page (a link, an image, or any other spot): Firmament's long-press menu.
            override fun onContextMenu(session: GeckoSession, screenX: Int, screenY: Int, element: GeckoSession.ContentDelegate.ContextElement) {
                val m = host as? MainActivity ?: return
                val loc = IntArray(2); gv.getLocationInWindow(loc)
                val link = element.linkUri?.takeIf { it.isNotBlank() }
                val img = if (element.type == GeckoSession.ContentDelegate.ContextElement.TYPE_IMAGE) element.srcUri?.takeIf { it.isNotBlank() } else null
                m.runOnUiThread { m.pageMenu(this@GeckoTab, MainActivity.PressInfo(link = link, image = img), loc[0] + screenX, loc[1] + screenY) }
            }
            // A Firefox add-on link (addons.mozilla.org "Add to Firefox"): install it.
            override fun onExternalResponse(session: GeckoSession, response: org.mozilla.geckoview.WebResponse) {
                val ct = response.headers.entries.firstOrNull { it.key.equals("content-type", true) }?.value ?: ""
                if (response.uri.substringBefore('?').endsWith(".xpi", true) || ct.contains("x-xpinstall")) {
                    runCatching { response.body?.close() }
                    Extensions.geckoInstall(activity, response.uri, org.mozilla.geckoview.WebExtensionController.INSTALLATION_METHOD_MANAGER) { m ->
                        activity.runOnUiThread { activity.notice(m, true) } }
                } else runCatching { response.body?.close() }
            }
        }
        gs.navigationDelegate = object : GeckoSession.NavigationDelegate {
            // YouTube and other SPAs can change the top-level URL without a new page load.
            // GeckoView reports committed URL changes here, including history.pushState navigation.
            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: List<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean
            ) {
                if (!url.isNullOrBlank() && this@GeckoTab.url != url) {
                    this@GeckoTab.url = url
                    changed()
                }
            }
            override fun onCanGoBack(session: GeckoSession, can: Boolean) { canBack = can; changed() }
            override fun onCanGoForward(session: GeckoSession, can: Boolean) { canFwd = can; changed() }
            // Pretend HTTPS on this phone's own server: https:// local pages load over http.
            override fun onLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest): org.mozilla.geckoview.GeckoResult<org.mozilla.geckoview.AllowOrDeny>? {
                if (request.uri.startsWith("firmament:", true)) {
                    (host.activity as? MainActivity)?.let { m -> m.runOnUiThread { m.openFirmament(request.uri) } }
                    return org.mozilla.geckoview.GeckoResult.fromValue(org.mozilla.geckoview.AllowOrDeny.DENY)
                }
                val http = DevServer.localHttp(request.uri) ?: return null
                session.loadUri(http)
                return org.mozilla.geckoview.GeckoResult.fromValue(org.mozilla.geckoview.AllowOrDeny.DENY)
            }
        }
        gs.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onProgressChange(session: GeckoSession, p: Int) { progress = p; changed() }
            override fun onPageStart(session: GeckoSession, u: String) { Blocker.reset(id); loadProblem = false
                if (Favicons.origin(u) != Favicons.origin(url)) {
                    icon = Favicons.cached(u)
                    if (icon == null) Favicons.load(u, userAgent) { b -> activity.runOnUiThread { if (Favicons.origin(url) == Favicons.origin(u)) { icon = b; changed() } } }
                }
                url = u; changed()
            }
            override fun onPageStop(session: GeckoSession, success: Boolean) {
                if (!success && !userStopped) loadProblem = true
                userStopped = false; progress = 100; changed()
            }
        }
        if (!deferOpen) { gs.open(runtime(host.activity)); gv.setSession(gs) }
        else {
            // An add-on's tabs.create: GeckoView opens this session itself; show it once it's open.
            val h = android.os.Handler(android.os.Looper.getMainLooper())
            h.post(object : Runnable { var n = 0; override fun run() { if (gs.isOpen) runCatching { gv.setSession(gs) } else if (n++ < 100) h.postDelayed(this, 50) } })
        }
        Extensions.setupGecko(host.activity)
        whenExtensionReady { ext ->
            gs.webExtensionController.setMessageDelegate(ext, object : WebExtension.MessageDelegate {
                override fun onConnect(p: WebExtension.Port) {
                    port = p
                    p.setDelegate(object : WebExtension.PortDelegate {
                        override fun onPortMessage(message: Any, p2: WebExtension.Port) {
                            val m = message as? JSONObject ?: return
                            if (m.optString("type") == "url") {
                                val changedUrl = m.optString("url")
                                if (changedUrl.isNotBlank() && changedUrl != this@GeckoTab.url) {
                                    activity.runOnUiThread {
                                        if (changedUrl != this@GeckoTab.url) {
                                            this@GeckoTab.url = changedUrl
                                            changed()
                                        }
                                    }
                                }
                            } else if (m.optString("type") == "dom") {
                                val e = SourceEntry(url, "text/html (live DOM, after scripts — not raw)", 0, m.optString("html"), raw = false)
                                activity.runOnUiThread { pendingSources?.invoke(listOf(e)); pendingSources = null }
                            }
                        }
                        override fun onDisconnect(p2: WebExtension.Port) { if (port === p2) port = null }
                    })
                    pushConfig()
                }
            }, "firmament")
        }
    }

    /** Send the fake-screen config to the content script on the current page. */
    private fun pushConfig() {
        val s = screen
        port?.postMessage(JSONObject().put("type", "config")
            .put("on", s != FakeScreen.OFF).put("w", s.cssW).put("h", s.cssH)
            .put("dpr", s.osScale).put("ah", s.cssH - s.taskbarCss).put("scrolled", scrolled))
    }

    override fun load(url: String) {
        if (url.startsWith("firmament:", true)) { (host.activity as? MainActivity)?.openFirmament(url); return }
        gs.loadUri(Privacy.upgrade(activity, url) ?: url)
    }
    /** Set when the user stops a load, so that stopping is not shown as a failed load. */
    private var userStopped = false
    override fun stop() { userStopped = true; gs.stop() }
    override fun reload(hard: Boolean) =
        gs.reload(if (hard) GeckoSession.LOAD_FLAGS_BYPASS_CACHE else GeckoSession.LOAD_FLAGS_NONE)
    private var canBack = false
    private var canFwd = false
    override fun canGoBack() = canBack
    override fun canGoForward() = canFwd
    override val userAgent: String? get() = gs.settings.userAgentOverride
    override fun goBack(): Boolean { if (!canBack) return false; gs.goBack(); return true }
    override fun goForward() = gs.goForward()

    override fun applySettings() {
        val ff = GeckoBuild.MOZILLA_VERSION.substringBefore('.').toIntOrNull() ?: 140
        gs.settings.userAgentOverride = personality.userAgent(activity, 0, ff)
        gs.settings.userAgentMode = if (personality.isDesktop) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
                                    else GeckoSessionSettings.USER_AGENT_MODE_MOBILE
        // Desktop site lays pages out at desktop width (ignoring the phone viewport), as in Firefox.
        gs.settings.viewportMode = if (personality.isDesktop && screen == FakeScreen.OFF) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
                                   else GeckoSessionSettings.VIEWPORT_MODE_MOBILE
        pushConfig()
        if (url.isNotEmpty()) reload(false)
    }

    /** GeckoView has no print dialog hook here, so print = save as PDF. */
    override fun print() = save()

    override fun save() {
        gs.saveAsPdf().accept({ stream ->
            val f = File(activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), safeName(title) + ".pdf")
            stream?.use { s -> f.outputStream().use { s.copyTo(it) } }
            activity.runOnUiThread { activity.notice("Saved: ${f.absolutePath}", true) }
        }, { e -> activity.runOnUiThread { activity.notice("Save failed: $e", true) } })
    }

    override fun toggleInspector(phoneCssWidth: Int) {
        val zoom = if (screen == FakeScreen.OFF) 1.0 else screen.cssW.toDouble() / phoneCssWidth
        port?.postMessage(JSONObject().put("type", "inspect").put("zoom", zoom))
            ?: activity.notice("Page not ready yet")
    }

    override fun getSources(cb: (List<SourceEntry>) -> Unit) {
        val p = port ?: return cb(emptyList())
        pendingSources = cb
        p.postMessage(JSONObject().put("type", "dom"))
    }

    override fun preview(html: String, baseUrl: String) {
        // Gecko can't set a base URL for data: loads, so inject a <base> tag.
        val tag = "<base href=\"$baseUrl\">"
        val head = Regex("(?i)<head[^>]*>").find(html)
        val withBase = if (head != null) html.substring(0, head.range.last + 1) + tag + html.substring(head.range.last + 1) else tag + html
        gs.loadUri("data:text/html;charset=utf-8," + android.net.Uri.encode(withBase))
    }

    override fun applyLive(entry: SourceEntry, text: String, cb: (String) -> Unit) {
        val p = port ?: return cb("Page not ready")
        p.postMessage(JSONObject().put("type", "live").put("mime", entry.mime).put("url", entry.url).put("text", text))
        cb("Applied in place")
    }

    override fun find(query: String) {
        gs.finder.find(query, 0).accept { r -> if (r != null) activity.runOnUiThread { host.onFindResult(r.current, r.total) } }
    }
    override fun findNext(forward: Boolean) {
        gs.finder.find(null, if (forward) 0 else GeckoSession.FINDER_FIND_BACKWARDS)
            .accept { r -> if (r != null) activity.runOnUiThread { host.onFindResult(r.current, r.total) } }
    }
    override fun clearFind() = gs.finder.clear()

    override fun startPicker() {
        activity.notice("Element picker is Blink-only for now")
    }

    override fun evaluate(js: String, cb: (String?) -> Unit) = cb(null) // not available in GeckoView without the extension

    override fun screenshot(cb: (Bitmap?) -> Unit) {
        gv.capturePixels().accept({ b -> activity.runOnUiThread { cb(b) } }, { _ -> activity.runOnUiThread { cb(null) } })
    }

    /** Tell add-ons which tab is in front (tabs.query({active: true}) and toolbar actions use it). */
    fun setActive(on: Boolean) { runCatching { runtime(activity).webExtensionController.setTabActive(gs, on) } }

    fun pip(on: Boolean) { runCatching { port?.postMessage(JSONObject().put("type", "pip").put("on", on)) } }

    override fun applyVolume() { runCatching { port?.postMessage(JSONObject().put("type", "volume").put("v", volume.toDouble()).put("muted", muted)) } }

    override fun destroy() { Playback.forget(activity, id); gs.close() }

    private var revived = 0L
    private fun revive(why: String) = activity.runOnUiThread {
        val now = System.currentTimeMillis(); if (now - revived < 3000) return@runOnUiThread; revived = now
        runCatching { gv.releaseSession() }
        runCatching { if (gs.isOpen) gs.close() }
        runCatching { gs.open(runtime(activity)); gv.setSession(gs); if (url.isNotEmpty()) gs.loadUri(url) }
        activity.notice(why)
    }
    /** Called when Firmament comes back to the front: make sure the page draws again. */
    fun resumed() { runCatching { if (!gs.isOpen) revive("Reloaded the page") else { gs.setActive(true); gs.setFocused(true) } } }

    companion object {
        private var rt: GeckoRuntime? = null
        private var extension: WebExtension? = null
        private val waiting = mutableListOf<(WebExtension) -> Unit>()

        /** Delete a site's cookies and storage in Gecko (all sessions). */
        fun clearSiteData(ctx: Context, host: String, done: () -> Unit) {
            val base = host.removePrefix("www.")
            runCatching {
                runtime(ctx).storageController.clearDataFromBaseDomain(base, org.mozilla.geckoview.StorageController.ClearFlags.ALL)
                    .accept({ _ -> done() }, { _ -> done() })
            }.onFailure { done() }
        }

        /** Ad & tracker blocker on: Firefox's Enhanced Tracking Protection, Strict. Off: Standard. */
        fun applyBlocking(ctx: Context) {
            val r = rt ?: return
            runCatching<Unit> {
                val cb = r.settings.contentBlocking
                if (Blocker.enabled(ctx)) {
                    cb.setEnhancedTrackingProtectionLevel(org.mozilla.geckoview.ContentBlocking.EtpLevel.STRICT)
                    cb.setAntiTracking(org.mozilla.geckoview.ContentBlocking.AntiTracking.STRICT)
                } else {
                    cb.setEnhancedTrackingProtectionLevel(org.mozilla.geckoview.ContentBlocking.EtpLevel.DEFAULT)
                    cb.setAntiTracking(org.mozilla.geckoview.ContentBlocking.AntiTracking.DEFAULT)
                }
            }
        }

        /** The built-in extension installs asynchronously; tabs made before then wait for it. */
        fun whenExtensionReady(cb: (WebExtension) -> Unit) { extension?.let(cb) ?: waiting.add(cb) }

        fun runtime(ctx: Context): GeckoRuntime = rt ?: GeckoRuntime.create(ctx.applicationContext).also { r ->
            rt = r
            applyBlocking(ctx)
            r.webNotificationDelegate = Notifier.geckoDelegate(ctx.applicationContext)
            r.webExtensionController.ensureBuiltIn("resource://android/assets/gecko-ext/", "gecko-ext@firmament")
                .accept { ext -> if (ext != null) { extension = ext; waiting.forEach { it(ext) }; waiting.clear() } }
        }
    }
}
