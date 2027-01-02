package com.firmament.browser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Personas: named, coloured login sessions that last (like Firefox containers). Each has its own
 * cookies, storage and logins, so two tabs can be signed in to the same site as different people,
 * e.g. Work and Personal Gmail side by side. A persona's tabs use the session "u<id>"; plain
 * numbered sessions are the unnamed ones (Default, logged-out tabs), "p…" are private tabs.
 */
object Personas {
    /** [history]: whether this persona's browsing is kept in History and its Speed Dial recent list. */
    class Persona(val id: String, var name: String, var color: Int, var history: Boolean = true) { val session get() = "u$id" }

    val COLORS = listOf(0xFF3DAEE9.toInt(), 0xFFE5534B.toInt(), 0xFF27AE60.toInt(), 0xFFE67E22.toInt(),
        0xFF8E44AD.toInt(), 0xFFF1C40F.toInt(), 0xFF16A085.toInt(), 0xFFE84393.toInt(), 0xFF7F8C8D.toInt())
    val COLOR_NAMES = listOf("Blue", "Red", "Green", "Orange", "Purple", "Yellow", "Teal", "Pink", "Grey")

    private fun prefs(c: Context) = c.getSharedPreferences("personas", Context.MODE_PRIVATE)

    fun all(c: Context): List<Persona> = runCatching {
        val a = JSONArray(prefs(c).getString("list", "[]"))
        (0 until a.length()).map { a.getJSONObject(it).let { j -> Persona(j.getString("id"), j.getString("name"), j.getInt("color"), j.optBoolean("h", true)) } }
    }.getOrDefault(emptyList())

    private fun save(c: Context, list: List<Persona>) = prefs(c).edit().putString("list",
        JSONArray(list.map { JSONObject().put("id", it.id).put("name", it.name).put("color", it.color).put("h", it.history) }).toString()).apply()

    fun create(c: Context, name: String, color: Int): Persona {
        val p = Persona(System.currentTimeMillis().toString(36), name.trim().ifBlank { "Persona" }, color)
        save(c, all(c) + p); return p
    }
    fun update(c: Context, p: Persona) = save(c, all(c).map { if (it.id == p.id) p else it })
    fun remove(c: Context, id: String) = save(c, all(c).filterNot { it.id == id })

    /** The persona a tab's session belongs to, if any. */
    fun of(c: Context, session: String): Persona? = if (!session.startsWith("u")) null else all(c).firstOrNull { it.session == session }

    /** The History owner of a tab's session: the persona's id, or "" for tabs outside any persona. */
    fun ownerOf(c: Context, session: String): String = of(c, session)?.id ?: ""

    /** Whether a tab's browsing is kept: a persona's own setting; tabs outside a persona follow the app's history setting. */
    fun savesHistory(c: Context, session: String): Boolean = of(c, session)?.history ?: true

    /** A colour not used yet, for a new persona. */
    fun nextColor(c: Context): Int { val used = all(c).map { it.color }.toSet(); return COLORS.firstOrNull { it !in used } ?: COLORS[all(c).size % COLORS.size] }
}
