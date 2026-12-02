package com.firmament.browser

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.util.concurrent.TimeUnit

/**
 * Page icons for tabs. Blink tabs get the page's own icon from WebView; when there's none
 * (and for Gecko tabs) this fetches /favicon.ico from the site, once per site.
 */
object Favicons {
    private val cache = LruCache<String, Bitmap>(80)
    private val missing = HashSet<String>()
    private val http by lazy {
        okhttp3.OkHttpClient.Builder().connectTimeout(6, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()
    }

    fun origin(url: String): String? = runCatching {
        val u = android.net.Uri.parse(url)
        if (u.scheme != "http" && u.scheme != "https" || u.host.isNullOrEmpty()) null
        else "${u.scheme}://${u.host}" + (if (u.port > 0) ":${u.port}" else "")
    }.getOrNull()

    fun cached(url: String): Bitmap? = origin(url)?.let { cache.get(it) }
    fun remember(url: String, icon: Bitmap) { origin(url)?.let { cache.put(it, icon) } }

    /** Calls [done] on a background thread with the site's icon, if it has one. */
    fun load(url: String, userAgent: String?, done: (Bitmap) -> Unit) {
        val o = origin(url) ?: return
        cache.get(o)?.let { return done(it) }
        synchronized(missing) { if (o in missing) return }
        kotlin.concurrent.thread {
            val bmp = runCatching {
                val req = okhttp3.Request.Builder().url("$o/favicon.ico").apply { userAgent?.let { header("User-Agent", it) } }.build()
                http.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) null else r.body?.bytes()?.takeIf { it.size in 1..500_000 }?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                }
            }.getOrNull()
            if (bmp == null) synchronized(missing) { missing.add(o) } else { cache.put(o, bmp); done(bmp) }
        }
    }
}
