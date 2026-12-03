package com.firmament.browser

import android.content.Context
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream

/**
 * Ad & tracker blocker.
 * Blink tabs: requests to ~80,000 known ad, tracking and malware hosts (StevenBlack/hosts) are
 * answered with nothing. Gecko tabs: Firefox's own Enhanced Tracking Protection, set to Strict.
 * Sites can be allowed one by one; each tab counts what it blocked on the current page.
 */
object Blocker {
    @Volatile private var hosts: Set<String>? = null
    @Volatile private var loading = false
    private var appCtx: Context? = null
    private val counts = ConcurrentHashMap<String, Int>()
    @Volatile private var allowCache: Set<String>? = null

    private fun prefs(c: Context) = c.getSharedPreferences("blocker", Context.MODE_PRIVATE)

    fun enabled(c: Context) = prefs(c).getBoolean("on", true)
    fun setEnabled(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean("on", on).apply()
        if (on) init(c)
        GeckoTab.applyBlocking(c)
    }

    /** Sites (host names) where nothing is blocked. */
    fun allowedSites(c: Context): Set<String> = allowCache ?: (prefs(c).getStringSet("allow", emptySet())!!.toSet()).also { allowCache = it }
    fun isAllowed(c: Context, pageHost: String?) = pageHost != null && bare(pageHost) in allowedSites(c)
    fun setAllowed(c: Context, pageHost: String, allow: Boolean) {
        val s = allowedSites(c).toMutableSet(); if (allow) s += bare(pageHost) else s -= bare(pageHost)
        prefs(c).edit().putStringSet("allow", s).apply(); allowCache = s
    }

    private fun bare(h: String) = h.lowercase().removePrefix("www.")

    /** Load the host list in the background (once). */
    fun init(c: Context) {
        appCtx = c.applicationContext
        if (hosts != null || loading || !enabled(c)) return
        loading = true
        kotlin.concurrent.thread(name = "blocker-load") {
            runCatching {
                val set = HashSet<String>(100_000)
                GZIPInputStream(c.applicationContext.assets.open("blocker/hosts.txt.gz")).bufferedReader().useLines { lines ->
                    lines.forEach { l -> val t = l.trim(); if (t.isNotEmpty() && t[0] != '#') set += t }
                }
                hosts = set
            }
            loading = false
        }
    }

    fun listSize() = hosts?.size ?: 0

    /** Should a request to [host], made by a page on [pageHost], be blocked? */
    fun shouldBlock(c: Context, host: String?, pageHost: String?): Boolean {
        if (host == null || !enabled(c) || isAllowed(c, pageHost)) return false
        val set = hosts ?: return false
        var h = host.lowercase()
        if (pageHost != null && bare(h) == bare(pageHost)) return false   // the site itself
        while (true) {
            if (h in set) return true
            val dot = h.indexOf('.')
            if (dot < 0 || h.indexOf('.', dot + 1) < 0) return false       // stop at "example.com"
            h = h.substring(dot + 1)
        }
    }

    fun count(tabId: String) = counts[tabId] ?: 0
    fun bump(tabId: String) { counts.merge(tabId, 1, Int::plus) }
    fun reset(tabId: String) { counts.remove(tabId) }
}
