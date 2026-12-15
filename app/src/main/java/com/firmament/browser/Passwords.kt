package com.firmament.browser

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Saved logins, encrypted on disk with an AES-256-GCM key that lives in the Android
 * Keystore (it never leaves the phone's secure hardware). The whole list is one encrypted
 * file; it's small, so it's decrypted into memory on first use.
 */
object Passwords {
    class Login(val id: Long, var origin: String, var username: String, var password: String,
                var note: String = "", val created: Long = System.currentTimeMillis(),
                var updated: Long = created, var used: Long = 0,
                /** The persona this login belongs to: "" is Default, otherwise a Personas id. */
                var persona: String = "")

    private const val ALIAS = "firmament_passwords_v1"
    private var file: File? = null
    private var never: File? = null
    private var list: MutableList<Login>? = null
    private var neverSites = mutableSetOf<String>()
    private var nextId = 1L

    @Synchronized fun init(c: Context) {
        if (list != null) return
        file = File(c.filesDir, "passwords.enc"); never = File(c.filesDir, "passwords-never.txt")
        neverSites = never!!.takeIf { it.exists() }?.readLines()?.filter { it.isNotBlank() }?.toMutableSet() ?: mutableSetOf()
        list = runCatching { file!!.takeIf { it.exists() }?.readBytes()?.let { decode(String(decrypt(it), Charsets.UTF_8)) } }.getOrNull() ?: mutableListOf()
        nextId = (list!!.maxOfOrNull { it.id } ?: 0) + 1
    }

    /** "https://example.com:8443" from any URL. */
    fun originOf(url: String): String = runCatching {
        val u = android.net.Uri.parse(url.trim())
        val scheme = u.scheme?.lowercase() ?: return ""
        if (scheme != "http" && scheme != "https") return ""
        "$scheme://${u.host?.lowercase()}" + (if (u.port > 0) ":${u.port}" else "")
    }.getOrDefault("")

    fun hostOf(origin: String) = origin.substringAfter("://").substringBefore(':').removePrefix("www.")

    @Synchronized fun all(): List<Login> = list!!.sortedWith(compareBy({ hostOf(it.origin) }, { it.username.lowercase() }))
    /** Logins for a site that belong to one persona ("" is Default), most recently used first. */
    @Synchronized fun forOrigin(origin: String, persona: String = ""): List<Login> =
        list!!.filter { it.origin == origin && it.persona == persona }.sortedByDescending { it.used }
    @Synchronized fun get(id: Long) = list!!.firstOrNull { it.id == id }

    /** Returns "saved", "updated" or "same". */
    @Synchronized fun save(origin: String, username: String, password: String, note: String? = null, persona: String = ""): String {
        val ex = list!!.firstOrNull { it.origin == origin && it.username == username && it.persona == persona }
        if (ex != null) {
            if (ex.password == password && (note == null || note == ex.note)) return "same"
            ex.password = password; note?.let { ex.note = it }; ex.updated = System.currentTimeMillis(); persist(); return "updated"
        }
        list!!.add(Login(nextId++, origin, username, password, note ?: "", persona = persona)); persist(); return "saved"
    }

    @Synchronized fun update(id: Long, origin: String, username: String, password: String, note: String, persona: String? = null) {
        val l = get(id) ?: return
        l.origin = origin; l.username = username; if (password.isNotEmpty()) l.password = password; l.note = note
        persona?.let { l.persona = it }
        l.updated = System.currentTimeMillis(); persist()
    }
    @Synchronized fun delete(id: Long) { list!!.removeAll { it.id == id }; persist() }
    @Synchronized fun setPersona(id: Long, persona: String) { get(id)?.let { it.persona = persona; persist() } }
    @Synchronized fun markUsed(id: Long) { get(id)?.let { it.used = System.currentTimeMillis(); persist() } }

    @Synchronized fun isNever(origin: String) = origin in neverSites
    @Synchronized fun setNever(origin: String, on: Boolean) {
        if (on) neverSites += origin else neverSites -= origin
        never?.writeText(neverSites.joinToString("\n"))
    }
    @Synchronized fun neverList(): List<String> = neverSites.sorted()

    var offerToSave = true

    // ------------------------------------------------------------ CSV (Chrome, Firefox, Bitwarden, 1Password…)

    @Synchronized fun exportCsv(): String {
        fun q(s: String) = "\"" + s.replace("\"", "\"\"") + "\""
        return "name,url,username,password,note\n" + all().joinToString("\n") { l ->
            listOf(hostOf(l.origin), l.origin, l.username, l.password, l.note).joinToString(",") { q(it) }
        } + "\n"
    }

    /** Import a CSV with a header row; columns are found by name. Returns how many were added or updated. */
    @Synchronized fun importCsv(text: String): Int {
        val rows = parseCsv(text); if (rows.size < 2) return 0
        val h = rows[0].map { it.trim().lowercase() }
        fun col(vararg names: String) = names.firstNotNullOfOrNull { n -> h.indexOf(n).takeIf { it >= 0 } } ?: -1
        val cu = col("url", "login_uri", "origin", "website", "web site", "login url")
        val cn = col("username", "login_username", "user", "login", "email")
        val cp = col("password", "login_password")
        val cnote = col("note", "notes", "extra")
        if (cp < 0 || cu < 0) return 0
        var n = 0
        for (r in rows.drop(1)) {
            val url = r.getOrNull(cu)?.trim().orEmpty(); val pass = r.getOrNull(cp).orEmpty()
            val origin = originOf(if ("://" in url) url else "https://$url")
            if (origin.isEmpty() || pass.isEmpty()) continue
            val res = saveNoPersist(origin, r.getOrNull(cn).orEmpty(), pass, r.getOrNull(cnote).orEmpty())
            if (res != "same") n++
        }
        persist(); return n
    }

    private fun saveNoPersist(origin: String, user: String, pass: String, note: String): String {
        val ex = list!!.firstOrNull { it.origin == origin && it.username == user }
        if (ex != null) { if (ex.password == pass) return "same"; ex.password = pass; ex.updated = System.currentTimeMillis(); return "updated" }
        list!!.add(Login(nextId++, origin, user, pass, note)); return "saved"
    }

    private fun parseCsv(s: String): List<List<String>> {
        val rows = mutableListOf<List<String>>(); var row = mutableListOf<String>(); val f = StringBuilder()
        var q = false; var i = 0
        while (i < s.length) {
            val c = s[i]
            if (q) { if (c == '"') { if (i + 1 < s.length && s[i + 1] == '"') { f.append('"'); i++ } else q = false } else f.append(c) }
            else when (c) {
                '"' -> q = true
                ',' -> { row.add(f.toString()); f.clear() }
                '\n', '\r' -> { if (c == '\r' && i + 1 < s.length && s[i + 1] == '\n') i++; row.add(f.toString()); f.clear(); if (row.any { it.isNotEmpty() }) rows.add(row); row = mutableListOf() }
                else -> f.append(c)
            }
            i++
        }
        if (f.isNotEmpty() || row.isNotEmpty()) { row.add(f.toString()); if (row.any { it.isNotEmpty() }) rows.add(row) }
        return rows
    }

    // ------------------------------------------------------------ storage

    private fun persist() {
        val j = JSONArray(list!!.map { l ->
            JSONObject().put("id", l.id).put("o", l.origin).put("u", l.username).put("p", l.password).put("n", l.note)
                .put("c", l.created).put("m", l.updated).put("x", l.used).put("pe", l.persona)
        })
        val f = file ?: return
        val tmp = File(f.path + ".tmp"); tmp.writeBytes(encrypt(j.toString().toByteArray(Charsets.UTF_8))); tmp.renameTo(f)
    }

    private fun decode(s: String): MutableList<Login> {
        val a = JSONArray(s)
        return (0 until a.length()).map { i -> a.getJSONObject(i).let { o ->
            Login(o.getLong("id"), o.getString("o"), o.optString("u"), o.optString("p"), o.optString("n"), o.optLong("c"), o.optLong("m"), o.optLong("x"), o.optString("pe"))
        } }.toMutableList()
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        // Never make a new key over an existing one: every secret saved with the old key would be lost.
        if (ks.containsAlias(ALIAS)) throw IllegalStateException("The saved-password key is not available right now. Close Firmament and open it again.")
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        return g.generateKey()
    }

    private fun encrypt(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, key())
        return byteArrayOf(1) + c.iv + c.doFinal(plain)        // version, 12-byte IV, ciphertext+tag
    }

    private fun decrypt(data: ByteArray): ByteArray {
        require(data.isNotEmpty() && data[0].toInt() == 1) { "Unknown password file format" }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 1, 12))
        return c.doFinal(data, 13, data.size - 13)
    }

    // ------------------------------------------------------------ small encrypted blobs (e.g. password maker presets)

    private val BLOB_NAMES = setOf("adder-presets", "git-token", "anthropic-key", "openai-key", "gemini-key", "xai-key", "mail-accounts", "db-root", "qeholia-session")
    @Synchronized fun getBlob(c: Context, name: String): String {
        require(name in BLOB_NAMES)
        val f = File(c.filesDir, "secure-$name.enc")
        // A saved file that cannot be opened is an error, not "nothing saved": callers would then save over it.
        return if (f.exists()) String(decrypt(f.readBytes()), Charsets.UTF_8) else ""
    }
    @Synchronized fun putBlob(c: Context, name: String, text: String) {
        require(name in BLOB_NAMES)
        val f = File(c.filesDir, "secure-$name.enc"); val tmp = File(f.path + ".tmp")
        tmp.writeBytes(encrypt(text.toByteArray(Charsets.UTF_8))); tmp.renameTo(f)
    }

    /** Random strong password: letters, digits and symbols, avoiding look-alikes. */
    fun generate(length: Int = 18): String {
        val sets = listOf("ABCDEFGHJKLMNPQRSTUVWXYZ", "abcdefghijkmnopqrstuvwxyz", "23456789", "!@#$%^&*-_=+?")
        val r = java.security.SecureRandom(); val all = sets.joinToString("")
        val out = sets.map { it[r.nextInt(it.length)] }.toMutableList()
        while (out.size < length) out += all[r.nextInt(all.length)]
        out.shuffle(r); return out.joinToString("")
    }
}
