package com.firmament.browser

import android.app.Activity
import android.content.Context
import org.json.JSONObject

/**
 * Per-site settings: location / camera / microphone permissions (Ask, Allow, Block) and text size.
 * Sites ask through the engines; the answer can be remembered per site.
 */
object SitePerms {
    const val LOCATION = "location"; const val CAMERA = "camera"; const val MIC = "microphone"; const val NOTIFY = "notifications"
    val KINDS = listOf(NOTIFY, LOCATION, CAMERA, MIC)
    val LABELS = mapOf(NOTIFY to "Notifications", LOCATION to "Location", CAMERA to "Camera", MIC to "Microphone")
    val ICONS = mapOf(NOTIFY to "\uf0f3", LOCATION to "", CAMERA to "", MIC to "")
    val ANDROID = mapOf(LOCATION to arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION),
        CAMERA to arrayOf(android.Manifest.permission.CAMERA), MIC to arrayOf(android.Manifest.permission.RECORD_AUDIO),
        NOTIFY to if (android.os.Build.VERSION.SDK_INT >= 33) arrayOf(android.Manifest.permission.POST_NOTIFICATIONS) else emptyArray())

    private fun prefs(c: Context) = c.getSharedPreferences("siteperms", Context.MODE_PRIVATE)
    private fun bare(h: String) = h.lowercase().removePrefix("www.")
    private fun site(c: Context, host: String): JSONObject = runCatching { JSONObject(prefs(c).getString(bare(host), "{}")) }.getOrDefault(JSONObject())
    private fun putSite(c: Context, host: String, o: JSONObject) {
        if (o.length() == 0) prefs(c).edit().remove(bare(host)).apply() else prefs(c).edit().putString(bare(host), o.toString()).apply()
    }

    /** "ask", "allow" or "block". */
    fun get(c: Context, host: String, kind: String): String = site(c, host).optString(kind, "ask")
    fun set(c: Context, host: String, kind: String, v: String) {
        val o = site(c, host); if (v == "ask") o.remove(kind) else o.put(kind, v); putSite(c, host, o)
    }

    /** Text size for a site (null = default). */
    fun zoom(c: Context, host: String): Int? = site(c, host).optInt("zoom", 0).takeIf { it > 0 }
    fun setZoom(c: Context, host: String, z: Int) { val o = site(c, host); if (z == 100) o.remove("zoom") else o.put("zoom", z); putSite(c, host, o) }

    fun hasAny(c: Context, host: String) = site(c, host).length() > 0
    fun reset(c: Context, host: String) = prefs(c).edit().remove(bare(host)).apply()

    /**
     * A site wants [kinds]. Uses the remembered answer, or asks; then makes sure Android has given
     * Firmament the matching permission. [done] gets true when everything is allowed.
     */
    fun decide(a: Activity, host: String, kinds: List<String>, done: (Boolean) -> Unit) {
        a.runOnUiThread {
            if (kinds.isEmpty()) return@runOnUiThread done(false)
            val states = kinds.map { get(a, host, it) }
            fun android(ok: Boolean) {
                if (!ok) return done(false)
                val need = kinds.flatMap { ANDROID[it]?.toList() ?: emptyList() }.toTypedArray()
                val m = MainActivity.instance
                if (m == null || need.isEmpty()) done(true) else m.askAndroid(need) { granted -> done(granted) }
            }
            when {
                states.any { it == "block" } -> done(false)
                states.all { it == "allow" } -> android(true)
                else -> {
                    val what = kinds.joinToString(" and ") { LABELS[it]!!.lowercase() }
                    val msg = if (kinds == listOf(NOTIFY)) "This site wants to send you notifications." else "This site wants to use your $what."
                    val remember = android.widget.CheckBox(a).apply { text = "Remember for this site"; isChecked = true }
                    val box = android.widget.FrameLayout(a).apply { setPadding((20 * a.resources.displayMetrics.density).toInt(), 0, 0, 0); addView(remember) }
                    var answered = false
                    android.app.AlertDialog.Builder(a).setTitle(bare(host)).setMessage(msg).setView(box)
                        .setPositiveButton("Allow") { _, _ -> answered = true; if (remember.isChecked) kinds.forEach { set(a, host, it, "allow") }; android(true) }
                        .setNegativeButton("Block") { _, _ -> answered = true; if (remember.isChecked) kinds.forEach { set(a, host, it, "block") }; done(false) }
                        .setOnDismissListener { if (!answered) done(false) }
                        .show()
                }
            }
        }
    }
}
