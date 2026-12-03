package com.firmament.browser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Reading list and saved sessions (sets of tabs), kept in app preferences. */
object Library {
    private fun prefs(c: Context) = c.getSharedPreferences("library", Context.MODE_PRIVATE)

    // ---------------- Reading list ----------------
    class Reading(val url: String, val title: String, val added: Long, val read: Boolean)

    fun reading(c: Context): List<Reading> = runCatching {
        val a = JSONArray(prefs(c).getString("reading", "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }.map { Reading(it.getString("url"), it.optString("title"), it.optLong("added"), it.optBoolean("read")) }
    }.getOrDefault(emptyList())

    private fun saveReading(c: Context, list: List<Reading>) {
        prefs(c).edit().putString("reading", JSONArray(list.map {
            JSONObject().put("url", it.url).put("title", it.title).put("added", it.added).put("read", it.read)
        }).toString()).apply()
    }

    fun inReading(c: Context, url: String) = reading(c).any { it.url == url }
    fun addReading(c: Context, url: String, title: String) {
        saveReading(c, listOf(Reading(url, title, System.currentTimeMillis(), false)) + reading(c).filter { it.url != url })
    }
    fun markRead(c: Context, url: String, read: Boolean) =
        saveReading(c, reading(c).map { if (it.url == url) Reading(it.url, it.title, it.added, read) else it })
    fun removeReading(c: Context, url: String) = saveReading(c, reading(c).filter { it.url != url })
    fun unreadCount(c: Context) = reading(c).count { !it.read }

    // ---------------- Saved sessions ----------------
    class Saved(val name: String, val saved: Long, val tabs: JSONArray)

    fun sessions(c: Context): List<Saved> = runCatching {
        val o = JSONObject(prefs(c).getString("sessions", "{}"))
        o.keys().asSequence().map { k -> val s = o.getJSONObject(k); Saved(k, s.optLong("saved"), s.optJSONArray("tabs") ?: JSONArray()) }
            .sortedByDescending { it.saved }.toList()
    }.getOrDefault(emptyList())

    fun saveSession(c: Context, name: String, tabs: JSONArray) {
        val o = runCatching { JSONObject(prefs(c).getString("sessions", "{}")) }.getOrDefault(JSONObject())
        o.put(name, JSONObject().put("saved", System.currentTimeMillis()).put("tabs", tabs))
        prefs(c).edit().putString("sessions", o.toString()).apply()
    }
    fun deleteSession(c: Context, name: String) {
        val o = runCatching { JSONObject(prefs(c).getString("sessions", "{}")) }.getOrDefault(JSONObject())
        o.remove(name); prefs(c).edit().putString("sessions", o.toString()).apply()
    }
}
