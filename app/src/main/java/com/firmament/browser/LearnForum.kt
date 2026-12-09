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
            JSONObject().put("ok", true).toString()
        }.getOrElse { JSONObject().put("ok", false).put("error", it.message ?: "Could not start the server").toString() }

        /** Write a file into the tutorial project. Returns "ok" or the error. */
        @JavascriptInterface fun save(rel: String, text: String): String = runCatching {
            DevServer.projectFile(PROJECT, rel).apply { parentFile?.mkdirs() }.writeText(text)
            "ok"
        }.getOrElse { it.message ?: "Could not save the file" }

        /** Ask the local server for a page of the tutorial project. */
        @JavascriptInterface fun get(path: String): String = runCatching {
            DevServer.start(PROJECT)
            val c = URL("http://127.0.0.1:${DevServer.WEB_PORT}" + path).openConnection() as HttpURLConnection
            c.connectTimeout = 5000; c.readTimeout = 5000
            val code = c.responseCode
            val body = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText().take(20000) } ?: ""
            JSONObject().put("status", code).put("body", body).toString()
        }.getOrElse { JSONObject().put("status", 0).put("body", it.message ?: "").toString() }

        /** Run a SQL file from the tutorial project. Returns the server's answer. */
        @JavascriptInterface fun runSql(rel: String): String = runCatching {
            DevServer.query(DevServer.projectFile(PROJECT, rel).readText()).take(4000)
        }.getOrElse { it.message ?: "Could not run the file" }

        /** Run one SQL statement. Returns the server's answer. */
        @JavascriptInterface fun sql(text: String): String = runCatching { DevServer.query(text).take(4000) }
            .getOrElse { it.message ?: "Could not run the SQL" }
    }

    companion object { const val PROJECT = "learning-tutorial" }
}
