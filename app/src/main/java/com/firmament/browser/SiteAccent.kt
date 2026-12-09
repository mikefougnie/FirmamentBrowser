package com.firmament.browser

import android.graphics.Bitmap
import android.graphics.Color

/**
 * A site's own accent color, for its tab: its theme color when that is vivid (YouTube red, AccuWeather orange),
 * otherwise the strongest color in its icon. Null when the site has neither, so the caller can use a fallback.
 */
object SiteAccent {
    private val cache = java.util.WeakHashMap<Bitmap, Int?>()

    fun of(themeColor: Int?, icon: Bitmap?): Int? {
        themeColor?.let { if (vivid(it)) return it }
        icon ?: return null
        synchronized(cache) { if (cache.containsKey(icon)) return cache[icon] }
        val color = fromIcon(icon)
        synchronized(cache) { cache[icon] = color }
        return color
    }

    /** Clearly colored, and not so dark or pale that it reads as black, white or grey. */
    private fun vivid(c: Int): Boolean {
        val hsv = FloatArray(3)
        Color.colorToHSV(c, hsv)
        return hsv[1] >= 0.35f && hsv[2] >= 0.3f
    }

    /** The average of the most common hue among the icon's vivid pixels, if it covers a fair share of the icon. */
    private fun fromIcon(icon: Bitmap): Int? {
        val n = 24
        val small = Bitmap.createScaledBitmap(icon, n, n, true)
        val px = IntArray(n * n)
        small.getPixels(px, 0, n, 0, 0, n, n)
        val count = IntArray(12); val r = LongArray(12); val g = LongArray(12); val b = LongArray(12)
        val hsv = FloatArray(3)
        var vividCount = 0
        for (p in px) {
            if (Color.alpha(p) < 200) continue
            Color.colorToHSV(p, hsv)
            if (hsv[1] < 0.35f || hsv[2] < 0.3f) continue
            vividCount++
            val bucket = (hsv[0] / 30f).toInt().coerceIn(0, 11)
            count[bucket]++; r[bucket] += Color.red(p).toLong(); g[bucket] += Color.green(p).toLong(); b[bucket] += Color.blue(p).toLong()
        }
        val best = count.indices.maxByOrNull { count[it] } ?: return commonColor(px)
        if (count[best] < px.size / 10 || count[best] * 2 < vividCount) return commonColor(px)
        return Color.rgb((r[best] / count[best]).toInt(), (g[best] / count[best]).toInt(), (b[best] / count[best]).toInt())
    }

    /** No vivid color in the icon: its most common color, grouped coarsely. Null if no color covers a tenth of it. */
    private fun commonColor(px: IntArray): Int? {
        val counts = HashMap<Int, Int>()
        for (p in px) {
            if (Color.alpha(p) < 200) continue
            val key = ((Color.red(p) / 32) shl 6) or ((Color.green(p) / 32) shl 3) or (Color.blue(p) / 32)
            counts[key] = (counts[key] ?: 0) + 1
        }
        val top = counts.maxByOrNull { it.value } ?: return null
        if (top.value < px.size / 10) return null
        val key = top.key
        return Color.rgb(((key shr 6) and 7) * 32 + 16, ((key shr 3) and 7) * 32 + 16, (key and 7) * 32 + 16)
    }
}
