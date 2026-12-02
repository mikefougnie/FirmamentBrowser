package com.firmament.browser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Database connections for the SQL Editor — the "engine" picker.
 *  - local:  MariaDB running on the phone (MySQL-compatible; what local PHP sites use)
 *  - sqlite: SQLite database files on the phone (no server)
 *  - mysql:  any remote MySQL or MariaDB server (e.g. your hosting's database)
 * Saved remote connections live in app-private storage.
 */
object Connections {
    private fun prefs(c: Context) = c.getSharedPreferences("db", Context.MODE_PRIVATE)

    private val builtIn = listOf(
        JSONObject().put("id", "local").put("name", "Local MariaDB (MySQL-compatible)").put("driver", "local"),
        JSONObject().put("id", "sqlite").put("name", "Local SQLite files").put("driver", "sqlite"),
    )

    private fun saved(c: Context) = try { JSONArray(prefs(c).getString("connections", "[]")) } catch (e: Exception) { JSONArray() }

    fun get(c: Context, id: String): JSONObject =
        builtIn.firstOrNull { it.getString("id") == id }
            ?: (0 until saved(c).length()).map { saved(c).getJSONObject(it) }.firstOrNull { it.getString("id") == id }
            ?: throw IllegalArgumentException("Unknown connection")

    /** For the page: passwords left out. */
    fun list(c: Context): String {
        val a = JSONArray(); builtIn.forEach { a.put(it) }
        val s = saved(c)
        for (i in 0 until s.length()) {
            val o = JSONObject(s.getJSONObject(i).toString())
            o.put("hasPassword", o.optString("password").isNotEmpty()); o.remove("password"); a.put(o)
        }
        return a.toString()
    }

    fun save(c: Context, json: String): String {
        val o = JSONObject(json).put("driver", "mysql")
        val s = saved(c); val out = JSONArray()
        val id = o.optString("id").ifBlank { "c" + System.currentTimeMillis() }; o.put("id", id)
        for (i in 0 until s.length()) {
            val e = s.getJSONObject(i)
            if (e.getString("id") == id) { if (o.optString("password").isEmpty()) o.put("password", e.optString("password")) }
            else out.put(e)
        }
        out.put(o); prefs(c).edit().putString("connections", out.toString()).apply()
        return id
    }

    fun delete(c: Context, id: String) {
        val s = saved(c); val out = JSONArray()
        for (i in 0 until s.length()) if (s.getJSONObject(i).getString("id") != id) out.put(s.getJSONObject(i))
        prefs(c).edit().putString("connections", out.toString()).apply()
    }
}
