package com.firmament.browser

import android.webkit.JavascriptInterface
import org.json.JSONObject

/** App installer: WordPress, Drupal, Joomla, Textpattern… into /www with one tap. */
class AppsTool(act: androidx.appcompat.app.AppCompatActivity) : WebTool(act) {
    override val page = "apps/index.html"
    override fun bridge(): Any = AppsBridge()

    inner class AppsBridge : BaseBridge() {
        @JavascriptInterface fun catalog(): String = if (BuildConfig.FULL) AppInstaller.catalog().toString() else "[]"
        @JavascriptInterface fun installed(): String = org.json.JSONArray(DevServer.projects().mapNotNull { s ->
            runCatching { DevServer.settings(s).optString("app") }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { JSONObject().put("site", s).put("app", it) }
        }).toString()
        @JavascriptInterface fun install(id: String, site: String, cb: String) = async(cb) {
            check(BuildConfig.FULL) { "Not available in this edition." }
            AppInstaller.install(this@AppsTool, id, site) { stage, pct ->
                runOnUiThread { runCatching { web.evaluateJavascript("window.appProgress&&appProgress(${JSONObject.quote(stage)},$pct)", null) } }
            }.also { runOnUiThread { DevServerService.ensure(this@AppsTool) } }
        }
        /** Open a URL of the running local site in a browser tab. */
        @JavascriptInterface fun openSite(site: String, url: String) = runOnUiThread {
            kotlin.concurrent.thread {
                runCatching { DevServer.start(site) }
                runOnUiThread {
                    DevServerService.ensure(this@AppsTool)
                    MainActivity.instance?.let { m -> m.runOnUiThread { m.newTab(url, false) } }; finish()
                }
            }
        }
        @JavascriptInterface fun showFiles(site: String) = runOnUiThread {
            startActivity(android.content.Intent(this@AppsTool, ProjectsActivity::class.java).putExtra("topic", "path=" + android.net.Uri.encode("/www/$site", "/")))
        }
    }
}

/** The old way in: opens the tab. */
class AppsActivity : ToolActivity("apps")
