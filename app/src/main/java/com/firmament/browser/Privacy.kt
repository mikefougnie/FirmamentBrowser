package com.firmament.browser

import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebStorage
import androidx.webkit.ProfileStore

/** Privacy settings: HTTPS-only, third-party cookies, clear on exit, and clearing everything. */
object Privacy {
    private fun prefs(c: Context) = c.getSharedPreferences("privacy", Context.MODE_PRIVATE)
    /** Off by default (plain http pages load as before). Turn it on in settings to upgrade http pages to https. */
    fun httpsOnly(c: Context) = prefs(c).getBoolean("https", false)
    fun setHttpsOnly(c: Context, on: Boolean) = prefs(c).edit().putBoolean("https", on).apply()
    fun blockThirdParty(c: Context) = prefs(c).getBoolean("third", false)
    fun setBlockThirdParty(c: Context, on: Boolean) = prefs(c).edit().putBoolean("third", on).apply()
    fun clearOnExit(c: Context) = prefs(c).getBoolean("exit", false)
    fun setClearOnExit(c: Context, on: Boolean) = prefs(c).edit().putBoolean("exit", on).apply()

    /** With HTTPS-only on, an http address as its https address; null when it should load as typed. */
    fun upgrade(c: Context, url: String): String? {
        if (!httpsOnly(c) || !url.startsWith("http://", ignoreCase = true)) return null
        val host = Uri.parse(url).host?.lowercase() ?: return null
        // Local and private addresses (dev servers, the LAN) stay on http.
        if (host == "localhost" || host.startsWith("127.") || host.startsWith("10.") || host.startsWith("192.168.") || host.endsWith(".local")) return null
        return "https://" + url.substring(7)
    }

    /** Delete cookies and site storage in every engine and every persona. */
    fun clearEverything(c: Context, done: () -> Unit) {
        runCatching { CookieManager.getInstance().removeAllCookies(null); WebStorage.getInstance().deleteAllData() }
        if (BlinkTab.profilesSupported) runCatching {
            val store = ProfileStore.getInstance()
            store.allProfileNames.forEach { n ->
                store.getProfile(n)?.let { p -> p.cookieManager.removeAllCookies(null); p.webStorage.deleteAllData() }
            }
        }
        runCatching { GeckoTab.runtime(c).storageController.clearData(org.mozilla.geckoview.StorageController.ClearFlags.ALL) }
        done()
    }
}
