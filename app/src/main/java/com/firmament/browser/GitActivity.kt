package com.firmament.browser

import android.webkit.JavascriptInterface
import org.json.JSONArray
import org.json.JSONObject

/** Git: clone, commit, push and pull the sites in /www. */
class GitActivity : WebToolActivity() {
    override val page = "git/index.html"
    override fun bridge(): Any = GitBridge()

    override fun onCreate(savedInstanceState: android.os.Bundle?) { Git.setup(this); super.onCreate(savedInstanceState) }

    private fun progress(task: String, pct: Int) = runOnUiThread {
        runCatching { web.evaluateJavascript("window.gitProgress&&gitProgress(${JSONObject.quote(task)},$pct)", null) }
    }

    inner class GitBridge : BaseBridge() {
        @JavascriptInterface fun startWith(): String = intent.getStringExtra("topic") ?: ""
        @JavascriptInterface fun identity(): String = Git.identity(this@GitActivity).toString()
        /** token: null/"" keeps the saved one. */
        @JavascriptInterface fun setIdentity(name: String, email: String, user: String, token: String) =
            Git.setIdentity(this@GitActivity, name, email, user, token.ifEmpty { null })
        @JavascriptInterface fun forgetToken() = Passwords.putBlob(this@GitActivity, "git-token", "")

        @JavascriptInterface fun repos(cb: String) = async(cb) { Git.repos() }
        @JavascriptInterface fun status(site: String, cb: String) = async(cb) { Git.status(this@GitActivity, site) }
        @JavascriptInterface fun init(site: String, remote: String, cb: String) = async(cb) { Git.init(site, remote); "Started a Git repository in /www/$site" }
        @JavascriptInterface fun setRemote(site: String, url: String, cb: String) = async(cb) { Git.setRemote(site, url); "Remote set" }
        @JavascriptInterface fun clone(url: String, name: String, branch: String, cb: String) = async(cb) { Git.clone(this@GitActivity, url, name, branch, ::progress) }
        @JavascriptInterface fun commit(site: String, message: String, paths: String, cb: String) = async(cb) {
            val list = JSONArray(paths).let { a -> (0 until a.length()).map { a.getString(it) } }
            "Committed " + Git.commit(this@GitActivity, site, message, list)
        }
        @JavascriptInterface fun push(site: String, cb: String) = async(cb) { Git.push(this@GitActivity, site, ::progress) }
        @JavascriptInterface fun pull(site: String, cb: String) = async(cb) { Git.pull(this@GitActivity, site, ::progress) }
        @JavascriptInterface fun log(site: String, cb: String) = async(cb) { Git.log(site, 60) }
        @JavascriptInterface fun diff(site: String, path: String, cb: String) = async(cb) { Git.diff(site, path) }
        @JavascriptInterface fun discard(site: String, path: String, cb: String) = async(cb) { Git.discard(site, path); "Changes to $path thrown away" }
        @JavascriptInterface fun branches(site: String, cb: String) = async(cb) { Git.branches(site) }
        @JavascriptInterface fun checkout(site: String, branch: String, create: Boolean, fromRemote: Boolean, cb: String) = async(cb) {
            Git.checkout(site, branch, create, fromRemote); "On branch $branch"
        }
        @JavascriptInterface fun undoLastCommit(site: String, cb: String) = async(cb) { Git.undoLastCommit(site); "Last commit undone; its changes are kept" }
        /** Show the site's files in the file browser. */
        @JavascriptInterface fun showFiles(site: String) = runOnUiThread {
            startActivity(android.content.Intent(this@GitActivity, ProjectsActivity::class.java).putExtra("topic", "path=" + android.net.Uri.encode("/www/$site", "/")))
        }
        @JavascriptInterface fun openUrl(url: String) = runOnUiThread {
            MainActivity.instance?.let { m -> m.runOnUiThread { m.newTab(url, false) } }; finish()
        }
    }
}
