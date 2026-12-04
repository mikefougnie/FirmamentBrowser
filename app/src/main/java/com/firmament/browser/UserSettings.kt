package com.firmament.browser

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * A "Firmament User Settings" file (.firmament, a zip): everything that makes the browser feel
 * like home — Speed Dial, wallpaper, theme and colours, app icon, toolbar buttons, menu button,
 * search engine, home page, site settings, blocker exceptions, AI model choices, personas
 * (names and colours) — and, if wanted, bookmarks, notes, feeds and the reading list.
 *
 * Never included: passwords, API keys, email accounts and tokens (they're encrypted with this
 * phone's hardware key and can't be opened elsewhere), history, open tabs, logins and cookies,
 * local sites and databases, and Premium.
 */
object UserSettings {
    /** Settings stores copied whole (minus [SECRET_KEYS]). */
    private val STORES = listOf("prefs", "settings", "dial", "personas", "siteperms", "blocker", "ai", "mail", "fileshare", "library")
    private val SECRET_KEYS = setOf("smtpPass", "toolKey", "key", "token", "secret")
    /** Content files, included when [withContent]. */
    private val CONTENT = listOf("bookmarks.json", "notes.json", "feeds.json")
    private const val WALLPAPER = "dial-wallpaper.jpg"

    fun export(c: Context, out: Uri, withContent: Boolean): String {
        var n = 0
        c.contentResolver.openOutputStream(out)!!.use { os ->
            ZipOutputStream(os).use { z ->
                fun put(name: String, bytes: ByteArray) { z.putNextEntry(ZipEntry(name)); z.write(bytes); z.closeEntry() }
                put("manifest.json", JSONObject().put("format", "firmament-settings").put("version", 1)
                    .put("app", runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull() ?: "")
                    .put("created", System.currentTimeMillis()).put("content", withContent).toString(2).toByteArray())
                for (s in STORES) {
                    val all = c.getSharedPreferences(s, Context.MODE_PRIVATE).all
                    if (all.isEmpty()) continue
                    val j = JSONObject()
                    for ((k, v) in all) {
                        if (k in SECRET_KEYS) continue
                        j.put(k, when (v) {
                            is Boolean -> JSONObject().put("t", "b").put("v", v)
                            is Int -> JSONObject().put("t", "i").put("v", v)
                            is Long -> JSONObject().put("t", "l").put("v", v)
                            is Float -> JSONObject().put("t", "f").put("v", v.toDouble())
                            is Set<*> -> JSONObject().put("t", "set").put("v", JSONArray(v.map { it.toString() }))
                            else -> JSONObject().put("t", "s").put("v", v.toString())
                        })
                    }
                    put("prefs/$s.json", j.toString().toByteArray()); n++
                }
                File(c.filesDir, WALLPAPER).takeIf { it.isFile }?.let { put("files/$WALLPAPER", it.readBytes()) }
                if (withContent) for (f in CONTENT) File(c.filesDir, f).takeIf { it.isFile }?.let { put("files/$f", it.readBytes()) }
            }
        }
        return "Saved your Firmament settings" + if (withContent) " with bookmarks, notes and feeds" else ""
    }

    /** What a settings file holds, for the confirmation before importing. */
    fun peek(c: Context, from: Uri): JSONObject {
        var manifest: JSONObject? = null; val parts = mutableListOf<String>()
        c.contentResolver.openInputStream(from)!!.use { ZipInputStream(it).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                when {
                    e.name == "manifest.json" -> manifest = JSONObject(z.readBytes().toString(Charsets.UTF_8))
                    e.name == "files/$WALLPAPER" -> parts += "wallpaper"
                    e.name == "files/bookmarks.json" -> parts += "bookmarks"
                    e.name == "files/notes.json" -> parts += "notes"
                    e.name == "files/feeds.json" -> parts += "feeds"
                }
            }
        } }
        val m = manifest ?: throw IllegalStateException("That isn't a Firmament settings file")
        if (m.optString("format") != "firmament-settings") throw IllegalStateException("That isn't a Firmament settings file")
        return m.put("parts", JSONArray(parts))
    }

    /** Replace this phone's settings with the file's. Content files are replaced too if the file has them. */
    fun import(c: Context, from: Uri) {
        peek(c, from)
        c.contentResolver.openInputStream(from)!!.use { ZipInputStream(it).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                val name = e.name
                if (name.contains("..")) continue
                when {
                    name.startsWith("prefs/") && name.endsWith(".json") -> {
                        val store = name.removePrefix("prefs/").removeSuffix(".json")
                        if (store !in STORES) continue
                        val j = JSONObject(z.readBytes().toString(Charsets.UTF_8))
                        val p = c.getSharedPreferences(store, Context.MODE_PRIVATE)
                        // Keep this phone's own secrets; replace everything else.
                        val keep = p.all.filterKeys { it in SECRET_KEYS }
                        val ed = p.edit().clear()
                        for (k in j.keys()) {
                            if (k in SECRET_KEYS) continue
                            val o = j.getJSONObject(k)
                            when (o.optString("t")) {
                                "b" -> ed.putBoolean(k, o.getBoolean("v"))
                                "i" -> ed.putInt(k, o.getInt("v"))
                                "l" -> ed.putLong(k, o.getLong("v"))
                                "f" -> ed.putFloat(k, o.getDouble("v").toFloat())
                                "set" -> ed.putStringSet(k, o.getJSONArray("v").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() })
                                else -> ed.putString(k, o.optString("v"))
                            }
                        }
                        keep.forEach { (k, v) -> if (v is String) ed.putString(k, v) }
                        ed.commit()
                    }
                    name.startsWith("files/") -> {
                        val f = name.removePrefix("files/")
                        if (f != WALLPAPER && f !in CONTENT) continue
                        File(c.filesDir, f).writeBytes(z.readBytes())
                    }
                }
            }
        } }
    }
}
