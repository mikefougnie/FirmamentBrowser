package com.firmament.browser

import android.webkit.JavascriptInterface
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Build a forum step by step: the guided tutorial (see assets/learn/forum). */
class LearnForumActivity : ToolActivity("learn-forum")

class LearnForumTool(act: androidx.appcompat.app.AppCompatActivity) : WebTool(act) {
    override val page = "learn/forum/index.html"
    override fun bridge(): Any = LearnBridge()
    override fun onAttached() { DevServer.init(this) }

    /** What the tutorial page can do: its own project only, and the local server and database for checks. */
    inner class LearnBridge : BaseBridge() {
        /** Create the tutorial project (once) and serve it on the local server. */
        @JavascriptInterface fun project(): String = runCatching {
            if (!DevServer.projectDir(PROJECT).exists()) DevServer.createProject(PROJECT)
            DevServer.use(PROJECT)
            DevServer.start(PROJECT)
            // The tutorial's own database user, with rights on its database only (as the published sites have).
            DevServer.dbUser(LEARNER, DevServer.siteDbPassword(LEARNER_BLOB), DB)
            JSONObject().put("ok", true).toString()
        }.getOrElse { JSONObject().put("ok", false).put("error", it.message ?: "Could not start the server").toString() }

        /** The tutorial database user's password, for config.php. Only the tutorial page can ask for it. */
        @JavascriptInterface fun dbPassword(): String = DevServer.siteDbPassword(LEARNER_BLOB)

        /** Write a file into the tutorial project. Returns "ok" or the error. */
        @JavascriptInterface fun save(rel: String, text: String): String = runCatching {
            DevServer.projectFile(PROJECT, rel).apply { parentFile?.mkdirs() }.writeText(text)
            "ok"
        }.getOrElse { it.message ?: "Could not save the file" }

        /** Read a file from the tutorial project ("" when it does not exist). */
        @JavascriptInterface fun read(rel: String): String = runCatching {
            DevServer.projectFile(PROJECT, rel).takeIf { it.exists() }?.readText() ?: ""
        }.getOrElse { "" }

        /** Ask the local server for a page of the tutorial project, as the signed-in test visitor. */
        @JavascriptInterface fun get(path: String): String = request(path, "GET", null)

        /** Send a form (url-encoded) to a page of the tutorial project. Redirects are not followed. */
        @JavascriptInterface fun post(path: String, form: String): String = request(path, "POST", form)

        /** Forget the test visitor's session, as if signed out. */
        @JavascriptInterface fun forget() { cookie = "" }

        private fun request(path: String, method: String, form: String?): String = runCatching {
            DevServer.start(PROJECT)
            val c = URL("http://127.0.0.1:${DevServer.WEB_PORT}" + path).openConnection() as HttpURLConnection
            c.connectTimeout = 5000; c.readTimeout = 5000
            c.instanceFollowRedirects = false
            c.requestMethod = method
            if (cookie.isNotEmpty()) c.setRequestProperty("Cookie", cookie)
            if (form != null) {
                val bytes = form.toByteArray(Charsets.UTF_8)
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                c.setFixedLengthStreamingMode(bytes.size)
                c.outputStream.use { it.write(bytes) }
            }
            val code = c.responseCode
            c.getHeaderField("Set-Cookie")?.let { cookie = it.substringBefore(';') }
            val body = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText().take(20000) } ?: ""
            JSONObject().put("status", code).put("body", body).put("location", c.getHeaderField("Location") ?: "").toString()
        }.getOrElse { JSONObject().put("status", 0).put("body", it.message ?: "").put("location", "").toString() }

        /** Run a SQL file from the tutorial project. Returns the server's answer. */
        @JavascriptInterface fun runSql(rel: String): String = runCatching {
            DevServer.query(DevServer.projectFile(PROJECT, rel).readText()).take(4000)
        }.getOrElse { it.message ?: "Could not run the file" }

        /** Add the finished forum (the forum template, with its database) as a site of its own, to change and build on. */
        @JavascriptInterface fun deliverSample(): String = runCatching {
            val name = DevServer.freeName(DevServer.defaultSiteName("forum"))
            DevServer.createFromTemplate(name, "forum")
            JSONObject().put("ok", true).put("name", name).toString()
        }.getOrElse { JSONObject().put("ok", false).put("error", it.message ?: "Could not add the sample").toString() }

        /** Run one SQL statement. Returns the server's answer. */
        @JavascriptInterface fun sql(text: String): String = runCatching { DevServer.query(text).take(4000) }
            .getOrElse { it.message ?: "Could not run the SQL" }
    }

    companion object {
        const val PROJECT = "learning-tutorial"
        const val DB = "learning_forum"
        const val LEARNER = "learner"
        const val LEARNER_BLOB = "learn-db"
        /** The test visitor's session cookie, kept between checks so logins carry over. */
        @Volatile private var cookie = ""
    }
}
