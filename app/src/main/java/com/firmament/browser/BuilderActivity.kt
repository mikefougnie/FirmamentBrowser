package com.firmament.browser

import android.content.Intent
import android.os.Bundle
import android.webkit.JavascriptInterface
import org.json.JSONObject
import java.io.File

/**
 * Site Builder: build a page from blocks, then send its code to the Full Stack Sandbox
 * (as a pen, or as a real site folder in /www with its database set up).
 */
class BuilderActivity : WebToolActivity() {
    override val page = "builder/index.html"
    override fun bridge(): Any = BuilderBridge()

    override fun onCreate(savedInstanceState: Bundle?) {
        DevServer.init(this)
        super.onCreate(savedInstanceState)
    }

    inner class BuilderBridge : BaseBridge() {
        @JavascriptInterface fun phpAvailable(): Boolean = DevServer.available
        @JavascriptInterface fun openColors() = runOnUiThread { startActivity(Intent(this@BuilderActivity, ColorStudioActivity::class.java)) }

        /** The page wrote the sandbox state to localStorage; just open the sandbox. */
        @JavascriptInterface fun openSandbox() = runOnUiThread {
            startActivity(Intent(this@BuilderActivity, PlaygroundActivity::class.java))
        }

        /**
         * Create /www/<name>/ from {"files": {path: text}, "sql": "..."}. {{DB_NAME}} in files is
         * replaced with the site's own database, created from the SQL. Value: the folder name.
         */
        @JavascriptInterface fun makeSite(name: String, json: String, cb: String) = async(cb) {
            val j = JSONObject(json)
            val site = DevServer.freeName(name.ifBlank { "my-site.test" })
            val dir = DevServer.projectDir(site); dir.mkdirs()
            val db = safeName(site).lowercase().replace(Regex("[^a-z0-9_]"), "_").take(60)
            val files = j.getJSONObject("files")
            files.keys().forEach { path ->
                val f = File(dir, path); require(f.canonicalPath.startsWith(dir.canonicalPath)) { "Bad path" }
                f.parentFile?.mkdirs(); f.writeText(files.getString(path).replace("{{DB_NAME}}", db))
            }
            val sql = j.optString("sql")
            if (sql.isNotBlank()) {
                File(dir, "setup.sql").writeText(sql)
                DevServer.start(null)
                val msg = sql.byteInputStream().use { DevServer.importSql(db, it, gz = false) }
                if (!msg.startsWith("Imported")) throw IllegalStateException(msg)
                DevServer.saveSettings(site, DevServer.settings(site).put("database", db))
            }
            site
        }
    }
}
