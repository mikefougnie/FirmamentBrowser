package com.firmament.browser

import android.graphics.Bitmap
import android.graphics.Color

/**
 * A site's own accent color, for its tab. In order:
 * 1. its theme color, if clearly colored (YouTube red, AccuWeather orange);
 * 2. the strongest vivid color in its icon (a purple icon);
 * 3. its theme color, even when muted (a brown theme);
 * 4. the most common color in its icon, black or white included.
 * Null only when the site has none of these, so the tab gets no glow.
 */
object SiteAccent {
    private class IconColors(val vivid: Int?, val common: Int?)

    private val cache = java.util.WeakHashMap<Bitmap, IconColors>()

    fun of(themeColor: Int?, icon: Bitmap?): Int? {
        themeColor?.let { if (chromatic(it, 0.35f, 0.3f)) return it }
        val colors = icon?.let { iconColors(it) }
        colors?.vivid?.let { return it }
        themeColor?.let { if (chromatic(it, 0.12f, 0.12f)) return it }
        return colors?.common
    }

    /** Has a hue, and is not too dark or too pale to read as a color. */
    private fun chromatic(c: Int, minSaturation: Float, minValue: Float): Boolean {
        val hsv = FloatArray(3)
        Color.colorToHSV(c, hsv)
        return hsv[1] >= minSaturation && hsv[2] >= minValue && hsv[2] <= 0.97f
    }

    private fun iconColors(icon: Bitmap): IconColors = synchronized(cache) {
        cache[icon] ?: computeIconColors(icon).also { cache[icon] = it }
    }

    private fun computeIconColors(icon: Bitmap): IconColors {
        val n = 24
        val small = Bitmap.createScaledBitmap(icon, n, n, true)
        val px = IntArray(n * n)
        small.getPixels(px, 0, n, 0, 0, n, n)
        val minCover = px.size / 20                  // a colour must cover about a twentieth of the icon
        val count = IntArray(12); val r = LongArray(12); val g = LongArray(12); val b = LongArray(12)
        val hsv = FloatArray(3)
        var vividCount = 0
        for (p in px) {
            if (Color.alpha(p) < 200) continue
            Color.colorToHSV(p, hsv)
            if (hsv[1] < 0.2f || hsv[2] < 0.2f) continue
            vividCount++
            val bucket = (hsv[0] / 30f).toInt().coerceIn(0, 11)
            count[bucket]++; r[bucket] += Color.red(p).toLong(); g[bucket] += Color.green(p).toLong(); b[bucket] += Color.blue(p).toLong()
        }
        val best = count.indices.maxByOrNull { count[it] }
        val vivid = if (best != null && count[best] >= minCover && count[best] * 2 >= vividCount) {
            Color.rgb((r[best] / count[best]).toInt(), (g[best] / count[best]).toInt(), (b[best] / count[best]).toInt())
        } else null
        return IconColors(vivid, commonColor(px, minCover))
    }

    /** The icon's most common colour, grouped coarsely. Black and white count. */
    private fun commonColor(px: IntArray, minCover: Int): Int? {
        val counts = HashMap<Int, Int>()
        for (p in px) {
            if (Color.alpha(p) < 200) continue
            val key = ((Color.red(p) / 32) shl 6) or ((Color.green(p) / 32) shl 3) or (Color.blue(p) / 32)
            counts[key] = (counts[key] ?: 0) + 1
        }
        val top = counts.maxByOrNull { it.value } ?: return null
        if (top.value < minCover) return null
        val key = top.key
        return Color.rgb(((key shr 6) and 7) * 32 + 16, ((key shr 3) and 7) * 32 + 16, (key and 7) * 32 + 16)
    }
}
