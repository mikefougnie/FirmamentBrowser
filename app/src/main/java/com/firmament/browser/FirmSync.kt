package com.firmament.browser

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject

/**
 * Sync with the signed-in Qeholia account.
 *  - Bookmarks: changed items go up, the server's items come down, merged one by one by id.
 *  - Browser settings: one document (theme, search engine, home page, tab accents). The latest push wins.
 * The server stamps every write with its own clock, so two phones with different clocks still agree.
 * Only the account session is used; no password is kept. Call from a background thread.
 */
object FirmSync {
    private const val PREFS = "fmsync"

    /** The settings that travel with the account, by preference store. Nothing secret is listed here. */
    private val KEYS: Map<String, Set<String>> = mapOf(
        "settings" to setOf("theme", "searchName", "searchTemplate", "home"),
        "prefs" to setOf("tabAccents"),
    )

    class Result(val ok: Boolean, val message: String, val at: Long = 0L)

    private fun sp(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** When this kind ("bookmarks", "settings", "notes") last synced successfully (ms), or 0 when never. */
    fun lastOf(c: Context, kind: String): Long = sp(c).getLong("last_$kind", 0L)

    /** Forget the sync position on this phone (on sign-out, or before another account signs in). Local data stays. */
    fun reset(c: Context) { sp(c).edit().clear().apply() }

    /** Sync everything. Blocking; run it off the main thread. */
    fun runAll(c: Context): Result = run(c, listOf("bookmarks", "settings", "notes"))

    /** Sync one kind: "bookmarks", "settings" or "notes". */
    fun runOne(c: Context, kind: String): Result = run(c, listOf(kind))

    private fun run(c: Context, kinds: List<String>): Result {
        if (AccountTool.signedInAs(c) == null) return Result(false, "Sign in first.")
        if (!Premium.isPremium) return Result(false, "Account sync is part of Firmament Premium.")
        Bookmarks.init(c)
        val errors = mutableListOf<String>()
        var at = 0L
        for (k in kinds) {
            try {
                when (k) {
                    "bookmarks" -> bookmarks(c)
                    "settings" -> settings(c)
                    "notes" -> notes(c)
                }
                at = System.currentTimeMillis()
                sp(c).edit().putLong("last_$k", at).apply()
            } catch (e: Exception) {
                errors += "$k: " + (e.message ?: "failed")
            }
        }
        return if (errors.isEmpty()) Result(true, "Synced", at) else Result(false, errors.joinToString("; "), at)
    }

    /* ---------- bookmarks ---------- */

    private fun bookmarks(c: Context) {
        val p = sp(c)
        val pushedAt = p.getLong("bm_pushed", -1L)   // local clock: changes after this are new
        val since = p.getLong("bm_since", 0L)        // server clock: pull items stamped after this
        val startedAt = System.currentTimeMillis()
        val j = post(c, mapOf(
            "a" to "bookmarks_sync",
            "since" to since.toString(),
            "items" to Bookmarks.outgoing(pushedAt).toString(),
        ))
        Bookmarks.applyRemote(j.getJSONArray("items"))
        p.edit().putLong("bm_pushed", startedAt).putLong("bm_since", j.optLong("since")).apply()
    }

    /* ---------- notes ---------- */

    private fun notes(c: Context) {
        val p = sp(c)
        val pushedAt = p.getLong("notes_pushed", -1L)
        val since = p.getLong("notes_since", 0L)
        val startedAt = System.currentTimeMillis()
        val j = post(c, mapOf(
            "a" to "notes_sync",
            "since" to since.toString(),
            "items" to NoteSync.outgoing(c, pushedAt).toString(),
        ))
        NoteSync.applyRemote(c, j.getJSONArray("items"))
        p.edit().putLong("notes_pushed", startedAt).putLong("notes_since", j.optLong("since")).apply()
    }

    /* ---------- browser settings ---------- */

    private fun settings(c: Context) {
        val p = sp(c)
        val lastSnap = p.getString("settings_snap", null)
        val before = snapshot(c).toString()
        if (lastSnap != null && before != lastSnap) {
            // This phone changed a setting since the last sync: push it. The server answers with what it now holds.
            val j = post(c, mapOf("a" to "settings_sync", "settings" to before))
            p.edit().putLong("settings_known", j.optLong("sync")).putString("settings_snap", before).apply()
            return
        }
        val j = post(c, mapOf("a" to "settings_sync"))
        val known = p.getLong("settings_known", 0L)
        val doc = j.optJSONObject("settings")
        if (doc != null && j.optLong("sync") > known) {
            apply(c, doc)
            p.edit().putLong("settings_known", j.optLong("sync")).putString("settings_snap", snapshot(c).toString()).apply()
        } else if (doc == null && lastSnap == null) {
            // Nothing on the account yet: this phone's settings become the account's.
            val k = post(c, mapOf("a" to "settings_sync", "settings" to before))
            p.edit().putLong("settings_known", k.optLong("sync")).putString("settings_snap", before).apply()
        }
    }

    /** The synced settings as one JSON object: {store: {key: value}}. */
    private fun snapshot(c: Context): JSONObject {
        val out = JSONObject()
        for ((store, keys) in KEYS) {
            val all = c.getSharedPreferences(store, Context.MODE_PRIVATE).all
            val o = JSONObject()
            for (k in keys.sorted()) {
                when (val v = all[k]) {
                    is Boolean -> o.put(k, v)
                    is String -> o.put(k, v)
                    else -> {}
                }
            }
            out.put(store, o)
        }
        return out
    }

    private fun apply(c: Context, doc: JSONObject) {
        for ((store, keys) in KEYS) {
            val o = doc.optJSONObject(store) ?: continue
            val ed = c.getSharedPreferences(store, Context.MODE_PRIVATE).edit()
            for (k in keys) {
                if (!o.has(k)) continue
                when (val v = o.get(k)) {
                    is Boolean -> ed.putBoolean(k, v)
                    is String -> ed.putString(k, v)
                    else -> {}
                }
            }
            ed.apply()
        }
        // The theme changes the window's night mode, which must happen on the main thread.
        val theme = doc.optJSONObject("settings")?.optString("theme")?.takeIf { it.isNotEmpty() }
        if (theme != null) Handler(Looper.getMainLooper()).post { Settings.setTheme(c, theme) }
    }

    /* ---------- remote lock and PIN reset ---------- */

    /** This phone's id on the account. Made once, then kept. */
    fun deviceId(c: Context): String {
        val p = sp(c)
        return p.getString("device_id", null) ?: java.util.UUID.randomUUID().toString().also { p.edit().putString("device_id", it).apply() }
    }

    /** Check in with the account and act on any lock or PIN reset asked for from another phone. */
    fun remote(c: Context) {
        if (AccountTool.signedInAs(c) == null) return
        if (!Premium.isPremium) return
        // Opening the app often; check in at most once a minute so each open doesn't cost three round trips.
        val prefs = c.getSharedPreferences("fmsync", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("last_remote", 0L) < 60_000L) return
        prefs.edit().putLong("last_remote", now).apply()
        val device = deviceId(c)
        val j = post(c, mapOf("a" to "device_sync", "device" to device, "name" to android.os.Build.MODEL))
        if (j.optLong("lock_requested") > j.optLong("lock_done")) {
            AppLock.requestLock(c)
            post(c, mapOf("a" to "device_ack", "device" to device, "kind" to "lock"))
        }
        if (j.optLong("pin_reset_requested") > j.optLong("pin_reset_done")) {
            AppLock.clear(c)
            AppLock.requestPinSetup(c)
            post(c, mapOf("a" to "device_ack", "device" to device, "kind" to "pin_reset"))
        }
    }

    /** The phones on this account: {ok, devices, error?}. */
    fun devices(c: Context): JSONObject = try {
        JSONObject().put("ok", true).put("devices", post(c, mapOf("a" to "devices")).getJSONArray("devices"))
    } catch (e: Exception) { JSONObject().put("ok", false).put("error", e.message ?: "Could not load your phones.") }

    /** Ask a phone to lock ("lock") or reset its PIN ("pin_reset"): {ok, error?}. */
    fun remoteRequest(c: Context, device: String, kind: String): JSONObject = try {
        post(c, mapOf("a" to "device_request", "device" to device, "kind" to kind))
        JSONObject().put("ok", true)
    } catch (e: Exception) { JSONObject().put("ok", false).put("error", e.message ?: "Could not send the request.") }

    /* ---------- HTTP ---------- */

    /** A write to the Qeholia API: fetches the session's write token first, then posts. Returns the reply. */
    private fun post(c: Context, params: Map<String, String>): JSONObject {
        var jar = Passwords.getBlob(c, QeholiaTool.SESSION_BLOB)
        if (jar.isEmpty()) throw Exception("Sign in on the Account page to sync.")
        val me = QeholiaTool.send("GET", "${QeholiaTool.BASE}/firmament/api.php?a=me", jar, null)
        jar = keep(c, jar, me)
        val token = parse(c, me).optString("csrf")
        val r = QeholiaTool.send("POST", "${QeholiaTool.BASE}/firmament/api.php", jar, QeholiaTool.form(params + ("csrf" to token)))
        keep(c, jar, r)
        return parse(c, r)
    }

    /** Store any cookies the site sent back, so the session stays alive. Returns the jar in use. */
    private fun keep(c: Context, jar: String, r: Resp): String {
        if (r.cookies.isEmpty()) return jar
        val fresh = QeholiaTool.merge(jar, r.cookies)
        if (fresh != jar) Passwords.putBlob(c, QeholiaTool.SESSION_BLOB, fresh)
        return fresh
    }

    private fun parse(c: Context, r: Resp): JSONObject {
        if (r.code == 401) {
            Passwords.putBlob(c, QeholiaTool.SESSION_BLOB, "")
            throw Exception("Your sign-in ended. Sign in again on the Account page.")
        }
        if (!r.body.trimStart().startsWith("{")) throw Exception("Qeholia returned a web page instead of data (HTTP ${r.code}).")
        val j = JSONObject(r.body)
        if (!j.optBoolean("ok")) throw Exception(j.optString("error", "Qeholia could not sync."))
        return j
    }
}
