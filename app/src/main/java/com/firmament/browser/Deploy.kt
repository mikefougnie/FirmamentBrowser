package com.firmament.browser

import android.content.Context
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.SftpException
import com.jcraft.jsch.UserInfo
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPReply
import org.apache.commons.net.ftp.FTPSClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream

/**
 * Upload a site (or picked files) to a server over FTP, FTPS (explicit TLS) or SFTP.
 *
 * Profiles are saved per project in app-private storage — never inside the project folder,
 * so passwords don't end up in an exported .zip. "Only changed files" remembers the size
 * and modified time of everything uploaded per profile.
 */
object Deploy {
    // ---------------- profiles ----------------
    private fun prefs(c: Context) = c.getSharedPreferences("deploy", Context.MODE_PRIVATE)
    private fun all(c: Context, project: String) = try { JSONArray(prefs(c).getString(project, "[]")) } catch (e: Exception) { JSONArray() }

    fun profiles(c: Context, project: String): String {
        val a = all(c, project); val out = JSONArray()
        for (i in 0 until a.length()) {
            val o = JSONObject(a.getJSONObject(i).toString())
            o.put("hasPassword", o.optString("password").isNotEmpty()); o.remove("password"); out.put(o)
        }
        return out.toString()
    }

    fun profile(c: Context, project: String, id: String): JSONObject {
        val a = all(c, project)
        for (i in 0 until a.length()) if (a.getJSONObject(i).getString("id") == id) return a.getJSONObject(i)
        throw IllegalArgumentException("Unknown server profile")
    }

    fun save(c: Context, project: String, json: String): String {
        val o = JSONObject(json); val a = all(c, project); val out = JSONArray()
        val id = o.optString("id").ifBlank { "d" + System.currentTimeMillis() }; o.put("id", id)
        for (i in 0 until a.length()) {
            val e = a.getJSONObject(i)
            if (e.getString("id") == id) { if (o.optString("password").isEmpty()) o.put("password", e.optString("password")) } else out.put(e)
        }
        out.put(o); prefs(c).edit().putString(project, out.toString()).apply()
        return id
    }

    /** Keep a site's server profiles when its folder is renamed. */
    fun renameProject(c: Context, old: String, new: String) {
        val p = prefs(c); val v = p.getString(old, null) ?: return
        p.edit().putString(new, v).remove(old).apply()
        File(c.filesDir, "deploy").listFiles { f -> f.name.startsWith(safeName(old) + "-") }?.forEach {
            it.renameTo(File(it.parentFile, safeName(new) + it.name.removePrefix(safeName(old))))
        }
    }

    fun delete(c: Context, project: String, id: String) {
        val a = all(c, project); val out = JSONArray()
        for (i in 0 until a.length()) if (a.getJSONObject(i).getString("id") != id) out.put(a.getJSONObject(i))
        prefs(c).edit().putString(project, out.toString()).apply()
        manifestFile(c, project, id).delete()
    }

    // ---------------- transport ----------------
    interface Remote : AutoCloseable {
        fun list(path: String): List<String>
        fun mkdirs(path: String)
        fun put(input: InputStream, path: String)
    }

    @Volatile var cancelled = false

    fun open(c: Context, p: JSONObject): Remote = when (p.optString("protocol", "sftp")) {
        "sftp" -> Sftp(c, p)
        else -> Ftp(p, tls = p.optString("protocol") == "ftps")
    }

    private class Ftp(p: JSONObject, tls: Boolean) : Remote {
        val f: FTPClient = if (tls) FTPSClient("TLS", false) else FTPClient()
        private val made = HashSet<String>()
        init {
            f.connectTimeout = 15000; f.defaultTimeout = 30000; f.controlEncoding = "UTF-8"
            f.connect(p.getString("host"), p.optInt("port", 21))
            if (!FTPReply.isPositiveCompletion(f.replyCode)) { f.disconnect(); error("Server refused: ${f.replyString}") }
            if (f is FTPSClient) { f.execPBSZ(0); f.execPROT("P") }
            if (!f.login(p.optString("user"), p.optString("password"))) error("Login failed: ${f.replyString.trim()}")
            if (p.optBoolean("active", false)) f.enterLocalActiveMode() else f.enterLocalPassiveMode()
            f.setFileType(FTP.BINARY_FILE_TYPE)
        }
        override fun list(path: String) = f.listFiles(path).map { (if (it.isDirectory) "${it.name}/" else it.name) + if (it.isFile) "  ${it.size} bytes" else "" }
        override fun mkdirs(path: String) {
            var cur = if (path.startsWith("/")) "" else "."
            for (part in path.split('/').filter { it.isNotEmpty() }) {
                cur = "$cur/$part"
                if (cur in made) continue
                if (!f.changeWorkingDirectory(cur)) f.makeDirectory(cur)
                made += cur
            }
        }
        override fun put(input: InputStream, path: String) { if (!f.storeFile(path, input)) error("Upload failed for $path: ${f.replyString.trim()}") }
        override fun close() { runCatching { f.logout() }; runCatching { f.disconnect() } }
    }

    private class Sftp(c: Context, p: JSONObject) : Remote {
        val session: Session
        val ch: ChannelSftp
        private val made = HashSet<String>()
        init {
            val jsch = JSch()
            val known = File(c.filesDir, "known_hosts").apply { if (!exists()) createNewFile() }
            jsch.setKnownHosts(known.absolutePath)
            session = jsch.getSession(p.optString("user"), p.getString("host"), p.optInt("port", 22))
            session.setPassword(p.optString("password"))
            // Trust on first use: remember a new server's key; refuse if a known server's key changes.
            session.setConfig("StrictHostKeyChecking", "ask")
            session.userInfo = object : UserInfo {
                override fun promptYesNo(msg: String) = !msg.contains("CHANGED", ignoreCase = true) && !msg.contains("DIFFERENT", ignoreCase = true)
                override fun getPassphrase(): String? = null
                override fun getPassword(): String = p.optString("password")
                override fun promptPassword(m: String) = true
                override fun promptPassphrase(m: String) = false
                override fun showMessage(m: String) {}
            }
            session.connect(15000)
            ch = session.openChannel("sftp") as ChannelSftp
            ch.connect(15000)
        }
        override fun list(path: String): List<String> = ch.ls(path.ifBlank { "." }).map { e ->
            val a = e.attrs; (if (a.isDir) "${e.filename}/" else e.filename) + if (!a.isDir) "  ${a.size} bytes" else ""
        }.filter { it != "./" && it != "../" }
        override fun mkdirs(path: String) {
            var cur = if (path.startsWith("/")) "" else "."
            for (part in path.split('/').filter { it.isNotEmpty() }) {
                cur = "$cur/$part"
                if (cur in made) continue
                try { ch.stat(cur) } catch (e: SftpException) { ch.mkdir(cur) }
                made += cur
            }
        }
        override fun put(input: InputStream, path: String) = ch.put(input, path)
        override fun close() { runCatching { ch.disconnect() }; runCatching { session.disconnect() } }
    }

    // ---------------- sync ----------------
    private fun manifestFile(c: Context, project: String, id: String) = File(c.filesDir, "deploy/${safeName(project)}-$id.json")

    private fun excluded(rel: String, patterns: List<String>): Boolean {
        val parts = rel.split('/')
        return patterns.any { pat ->
            val rx = Regex("^" + Regex.escape(pat).replace("*", "\\E.*\\Q") + "$")
            parts.any { rx.matches(it) } || rx.matches(rel)
        }
    }

    /**
     * Upload [localRoot] to the profile's remote path. [all]=false skips files unchanged since
     * the last deploy. [progress] gets (done, total, currentFile). Returns a summary.
     */
    fun sync(c: Context, project: String, id: String, all: Boolean, progress: (Int, Int, String) -> Unit): String {
        if (!Premium.requirePro("Uploading to a site")) return "Uploading to a site is part of Firmament Premium."
        cancelled = false
        val p = profile(c, project, id)
        val projectRoot = DevServer.projectDir(project)
        val localRoot = File(projectRoot, p.optString("localPath").trim('/')).canonicalFile
        require(localRoot.path.startsWith(projectRoot.canonicalPath)) { "Local folder is outside the project" }
        val remoteRoot = p.optString("remotePath", "").trimEnd('/').ifBlank { "." }
        val patterns = p.optString("exclude", ".git, .firmament.json, node_modules, .DS_Store")
            .split(',').map { it.trim() }.filter { it.isNotEmpty() }

        val mf = manifestFile(c, project, id); mf.parentFile?.mkdirs()
        val manifest = if (mf.exists() && !all) JSONObject(mf.readText()) else JSONObject()
        val files = localRoot.walkTopDown().filter { it.isFile }
            .map { it to it.relativeTo(localRoot).invariantSeparatorsPath }
            .filter { (_, rel) -> !excluded(rel, patterns) }.toList()
        val todo = files.filter { (f, rel) -> manifest.optString(rel) != "${f.length()}:${f.lastModified()}" }
        if (todo.isEmpty()) return "Everything is up to date (${files.size} files checked)."

        var done = 0
        open(c, p).use { r ->
            for ((f, rel) in todo) {
                if (cancelled) { mf.writeText(manifest.toString()); return "Stopped after $done of ${todo.size} files." }
                progress(done, todo.size, rel)
                val remote = "$remoteRoot/$rel"
                r.mkdirs(remote.substringBeforeLast('/', remoteRoot))
                f.inputStream().use { r.put(it, remote) }
                manifest.put(rel, "${f.length()}:${f.lastModified()}")
                done++
                if (done % 20 == 0) mf.writeText(manifest.toString())
            }
        }
        mf.writeText(manifest.toString())
        progress(done, todo.size, "")
        return "Uploaded $done file(s) to ${p.optString("host")}:$remoteRoot" + if (files.size > todo.size) " (${files.size - todo.size} unchanged skipped)" else ""
    }

    fun test(c: Context, project: String, id: String): String {
        val p = profile(c, project, id)
        open(c, p).use { r ->
            val path = p.optString("remotePath").ifBlank { "." }
            val items = runCatching { r.list(path) }.getOrElse { return "Connected, but couldn't list $path: ${it.message}" }
            return "Connected to ${p.optString("host")}. $path contains ${items.size} item(s):\n" + items.take(40).joinToString("\n")
        }
    }
}
