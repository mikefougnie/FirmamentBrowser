package com.firmament.browser

import android.content.Context
import org.eclipse.jgit.api.Git as JGit
import org.eclipse.jgit.api.ListBranchCommand
import org.eclipse.jgit.api.ResetCommand
import org.eclipse.jgit.diff.DiffFormatter
import org.eclipse.jgit.diff.RawTextComparator
import org.eclipse.jgit.dircache.DirCacheIterator
import org.eclipse.jgit.lib.BranchTrackingStatus
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.lib.ProgressMonitor
import org.eclipse.jgit.transport.URIish
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider
import org.eclipse.jgit.treewalk.CanonicalTreeParser
import org.eclipse.jgit.treewalk.FileTreeIterator
import org.eclipse.jgit.util.FS
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Git for the sites in /www, with JGit (no git program needed). HTTPS remotes; GitHub and
 * friends take a personal access token as the password.
 */
object Git {
    private var ready = false
    fun setup(c: Context) {
        if (ready) return; ready = true
        // JGit looks for ~/.gitconfig; give it the app's own folder.
        System.setProperty("user.home", c.filesDir.path)
        runCatching { FS.DETECTED.setUserHome(c.filesDir) }
    }

    private fun prefs(c: Context) = c.getSharedPreferences("git", Context.MODE_PRIVATE)
    fun identity(c: Context) = JSONObject().put("name", prefs(c).getString("name", "")).put("email", prefs(c).getString("email", ""))
        .put("user", prefs(c).getString("user", "")).put("hasToken", Passwords.getBlob(c, "git-token").isNotEmpty())
    fun setIdentity(c: Context, name: String, email: String, user: String, token: String?) {
        prefs(c).edit().putString("name", name.trim()).putString("email", email.trim()).putString("user", user.trim()).apply()
        if (token != null) Passwords.putBlob(c, "git-token", token.trim())
    }
    private fun creds(c: Context): UsernamePasswordCredentialsProvider? {
        val t = Passwords.getBlob(c, "git-token"); if (t.isEmpty()) return null
        return UsernamePasswordCredentialsProvider(prefs(c).getString("user", "")!!.ifBlank { "git" }, t)
    }
    private fun author(c: Context): PersonIdent {
        val n = prefs(c).getString("name", "")!!.ifBlank { "Firmament user" }
        val e = prefs(c).getString("email", "")!!.ifBlank { "firmament@localhost" }
        return PersonIdent(n, e)
    }

    private fun dir(site: String) = DevServer.projectDir(site)
    private fun open(site: String): JGit = JGit.open(dir(site))
    fun isRepo(site: String) = File(dir(site), ".git").exists()

    /** Progress to the page: [report](task, percent). */
    class Progress(private val report: (String, Int) -> Unit) : ProgressMonitor {
        private var task = ""; private var total = 0; private var done = 0
        override fun start(totalTasks: Int) {}
        override fun beginTask(title: String, totalWork: Int) { task = title; total = totalWork; done = 0; report(task, if (total > 0) 0 else -1) }
        override fun update(completed: Int) { done += completed; if (total > 0) report(task, done * 100 / total) }
        override fun endTask() { report(task, 100) }
        override fun isCancelled() = false
    }

    fun repos(): JSONArray = JSONArray(DevServer.projects().filter { !it.startsWith(".") }.map { s ->
        val o = JSONObject().put("name", s).put("repo", isRepo(s))
        if (isRepo(s)) runCatching { open(s).use { g ->
            o.put("branch", g.repository.branch)
            o.put("remote", g.repository.config.getString("remote", "origin", "url") ?: "")
        } }
        o
    })

    fun status(c: Context, site: String): JSONObject = open(site).use { g ->
        val r = g.repository
        val st = g.status().call()
        val files = JSONArray()
        fun add(paths: Set<String>, state: String, staged: Boolean) = paths.forEach { files.put(JSONObject().put("path", it).put("state", state).put("staged", staged)) }
        add(st.conflicting, "conflict", false)
        add(st.added, "added", true); add(st.changed, "modified", true); add(st.removed, "deleted", true)
        add(st.modified - st.changed, "modified", false); add(st.missing, "deleted", false); add(st.untracked, "new", false)
        val out = JSONObject().put("branch", r.branch ?: "").put("files", files)
            .put("remote", r.config.getString("remote", "origin", "url") ?: "").put("state", r.repositoryState.description)
        runCatching { BranchTrackingStatus.of(r, r.branch) }.getOrNull()?.let { out.put("ahead", it.aheadCount).put("behind", it.behindCount).put("tracking", it.remoteTrackingBranch) }
        r.resolve(Constants.HEAD)?.let { head -> g.log().add(head).setMaxCount(1).call().firstOrNull()?.let { cm -> out.put("last", JSONObject().put("msg", cm.shortMessage).put("when", cm.commitTime * 1000L)) } }
        out
    }

    fun init(site: String, remote: String) {
        JGit.init().setDirectory(dir(site)).setInitialBranch("main").call().use { g ->
            if (remote.isNotBlank()) setRemoteIn(g, remote)
            val gi = File(dir(site), ".gitignore")
            if (!gi.exists()) gi.writeText(".firmament.json\n.DS_Store\nThumbs.db\n")
        }
    }
    private fun setRemoteIn(g: JGit, url: String) {
        val has = g.remoteList().call().any { it.name == "origin" }
        if (has) g.remoteSetUrl().setRemoteName("origin").setRemoteUri(URIish(url.trim())).call()
        else g.remoteAdd().setName("origin").setUri(URIish(url.trim())).call()
    }
    fun setRemote(site: String, url: String) = open(site).use { setRemoteIn(it, url) }

    fun clone(c: Context, url: String, name: String, branch: String, progress: (String, Int) -> Unit): String {
        val d = dir(name)
        require(!d.exists() || d.list().isNullOrEmpty()) { "/www/$name already exists. Choose another name." }
        if (!d.exists()) Premium.checkNewSite()
        val cmd = JGit.cloneRepository().setURI(url.trim()).setDirectory(d).setProgressMonitor(Progress(progress))
        creds(c)?.let { cmd.setCredentialsProvider(it) }
        if (branch.isNotBlank()) cmd.setBranch(branch.trim())
        try { cmd.call().close() } catch (e: Exception) { d.deleteRecursively(); throw e }
        return name
    }

    /** Stage [paths] (all changes when empty, including deletions) and commit. */
    fun commit(c: Context, site: String, message: String, paths: List<String>): String = open(site).use { g ->
        if (paths.isEmpty()) {
            g.add().addFilepattern(".").call()
            g.add().addFilepattern(".").setUpdate(true).call()
        } else {
            val st = g.status().call(); val gone = st.missing
            paths.forEach { p -> if (p in gone) g.rm().addFilepattern(p).setCached(true).call() else g.add().addFilepattern(p).call() }
        }
        val who = author(c)
        val cm = g.commit().setMessage(message.ifBlank { "Update" }).setAuthor(who).setCommitter(who).call()
        cm.id.abbreviate(7).name()
    }

    fun push(c: Context, site: String, progress: (String, Int) -> Unit): String = open(site).use { g ->
        val cmd = g.push().setRemote("origin").setProgressMonitor(Progress(progress))
        creds(c)?.let { cmd.setCredentialsProvider(it) }
        val b = g.repository.branch
        cmd.add(b)
        val res = cmd.call()
        // Remember the upstream so ahead/behind works.
        val cfg = g.repository.config
        if (cfg.getString("branch", b, "remote") == null) { cfg.setString("branch", b, "remote", "origin"); cfg.setString("branch", b, "merge", "refs/heads/$b"); cfg.save() }
        res.flatMap { it.remoteUpdates }.joinToString("\n") { u ->
            when (u.status.name) { "OK" -> "Pushed ${u.remoteName.removePrefix("refs/heads/")}"; "UP_TO_DATE" -> "Already up to date"
                "REJECTED_NONFASTFORWARD" -> "Rejected: the remote has commits you don't have. Pull first."
                else -> u.status.name.lowercase().replace('_', ' ') + (u.message?.let { ": $it" } ?: "") }
        }.ifBlank { "Pushed" }
    }

    fun pull(c: Context, site: String, progress: (String, Int) -> Unit): String = open(site).use { g ->
        val cmd = g.pull().setRemote("origin").setProgressMonitor(Progress(progress))
        creds(c)?.let { cmd.setCredentialsProvider(it) }
        if (g.repository.config.getString("branch", g.repository.branch, "merge") == null) cmd.setRemoteBranchName(g.repository.branch)
        val r = cmd.call()
        val m = r.mergeResult
        when {
            !r.isSuccessful && m != null && m.conflicts != null -> "Pulled with conflicts in: " + m.conflicts.keys.joinToString(", ") + ". Edit those files, then commit."
            !r.isSuccessful -> "Pull didn't finish: " + (m?.mergeStatus?.toString() ?: r.toString())
            m == null -> "Pulled"
            else -> when (m.mergeStatus.name) { "ALREADY_UP_TO_DATE" -> "Already up to date"; "FAST_FORWARD" -> "Updated"; "MERGED" -> "Merged the remote changes"; else -> m.mergeStatus.toString() }
        }
    }

    fun log(site: String, n: Int): JSONArray = open(site).use { g ->
        if (g.repository.resolve(Constants.HEAD) == null) return JSONArray()
        JSONArray(g.log().setMaxCount(n).call().map { cm ->
            JSONObject().put("id", cm.id.abbreviate(7).name()).put("msg", cm.shortMessage).put("author", cm.authorIdent.name).put("when", cm.commitTime * 1000L)
        })
    }

    /** Unified diff of one file: working copy against the last commit. */
    fun diff(site: String, path: String): String = open(site).use { g ->
        val r = g.repository
        val out = ByteArrayOutputStream()
        DiffFormatter(out).use { f ->
            f.setRepository(r); f.setDiffComparator(RawTextComparator.WS_IGNORE_TRAILING); f.setContext(3)
            f.pathFilter = org.eclipse.jgit.treewalk.filter.PathFilter.create(path)
            val head = r.resolve("HEAD^{tree}")
            val old = if (head != null) CanonicalTreeParser().apply { r.newObjectReader().use { reset(it, head) } } else org.eclipse.jgit.treewalk.EmptyTreeIterator()
            f.format(f.scan(old, FileTreeIterator(r)))
        }
        val s = out.toString("UTF-8")
        if (s.isBlank() && File(dir(site), path).isFile) File(dir(site), path).readText().lines().joinToString("\n") { "+$it" } else s
    }

    /** Throw away changes to one file (or delete it if it's new). */
    fun discard(site: String, path: String) = open(site).use { g ->
        val st = g.status().call()
        if (path in st.untracked) File(dir(site), path).delete()
        else {
            if (path in st.added || path in st.changed || path in st.removed) g.reset().addPath(path).call()
            if (g.repository.resolve(Constants.HEAD) != null) g.checkout().addPath(path).call()
        }
    }

    fun branches(site: String): JSONObject = open(site).use { g ->
        val cur = g.repository.branch
        val local = g.branchList().call().map { org.eclipse.jgit.lib.Repository.shortenRefName(it.name) }
        val remote = g.branchList().setListMode(ListBranchCommand.ListMode.REMOTE).call().map { org.eclipse.jgit.lib.Repository.shortenRefName(it.name).removePrefix("origin/") }
            .filter { it != "HEAD" && it !in local }
        JSONObject().put("current", cur).put("local", JSONArray(local)).put("remote", JSONArray(remote))
    }

    fun checkout(site: String, branch: String, create: Boolean, fromRemote: Boolean) = open(site).use { g ->
        val cmd = g.checkout().setName(branch)
        if (create || fromRemote) cmd.setCreateBranch(true)
        if (fromRemote) cmd.setStartPoint("origin/$branch").setUpstreamMode(org.eclipse.jgit.api.CreateBranchCommand.SetupUpstreamMode.TRACK)
        cmd.call()
    }

    /** Undo the last commit but keep its changes (for fixing a message or adding a file). */
    fun undoLastCommit(site: String) = open(site).use { g -> g.reset().setMode(ResetCommand.ResetType.SOFT).setRef("HEAD~1").call() }
}
