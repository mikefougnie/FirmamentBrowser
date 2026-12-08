package com.firmament.browser

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import org.json.JSONTokener

/** Page features the benchmark can switch off. The switches are kept in prefs only while a run is going. */
object BenchFlags {
    val FEATURES: LinkedHashMap<String, String> = linkedMapOf(
        "pw" to "Password capture",
        "press" to "Press and selection script",
        "spell" to "Spell check",
        "bgplay" to "Background play script",
        "inner" to "Inner scroll script",
        "notify" to "Notifications script",
        "media" to "Media check",
    )
    private const val PREF = "benchOff"
    private fun prefs(c: Context) = c.getSharedPreferences("prefs", Context.MODE_PRIVATE)
    fun off(c: Context): Set<String> = prefs(c).getString(PREF, "")!!.split(',').filter { it.isNotBlank() }.toSet()
    fun on(c: Context, key: String): Boolean = key !in off(c)
    fun setOff(c: Context, keys: Set<String>) { prefs(c).edit().putString(PREF, keys.joinToString(",")).apply() }
    fun clear(c: Context) { prefs(c).edit().remove(PREF).apply() }
}

/** One configuration: which features are off while the suite runs. */
data class BenchConfig(val name: String, val off: Set<String>)

/** The benchmark's arithmetic, kept free of Android types so it can be unit tested. */
object BenchMath {
    const val ALL_ON = "All on"
    const val ALL_OFF = "All off"

    /** All on, then each feature off by itself, then all off. */
    fun configs(features: Collection<String>, label: (String) -> String): List<BenchConfig> =
        listOf(BenchConfig(ALL_ON, emptySet())) +
            features.map { BenchConfig("Without ${label(it)}", setOf(it)) } +
            listOf(BenchConfig(ALL_OFF, features.toSet()))

    fun median(xs: List<Double>): Double {
        if (xs.isEmpty()) return 0.0
        val s = xs.sorted()
        return s[s.size / 2]
    }

    /** Plain-text report. A feature's cost is how much faster the suite runs with it off (positive = it costs time). */
    fun report(results: Map<String, List<Double>>, labels: Map<String, String>, failed: List<String>): String {
        val sb = StringBuilder("Suite time in ms, lower is faster (median of each configuration)\n\n")
        results.forEach { (name, xs) ->
            sb.append("$name: ${"%.0f".format(median(xs))} ms (runs: ${xs.joinToString { "%.0f".format(it) }})\n")
        }
        val allOn = results[ALL_ON]?.let { median(it) }
        if (allOn == null || allOn <= 0.0) return sb.append("\nNo complete runs.").toString()
        sb.append("\nWhat each feature costs:\n")
        labels.values
            .mapNotNull { label -> results["Without $label"]?.let { label to (allOn - median(it)) } }
            .sortedByDescending { it.second }
            .forEach { (label, ms) -> sb.append("%-32s %+6.0f ms  %+5.1f%%\n".format(label, ms, ms / allOn * 100)) }
        if (failed.isNotEmpty()) sb.append("\nDid not finish: ${failed.distinct().joinToString()}\n")
        return sb.toString()
    }
}

/** Runs the suite once per configuration and repeat, in fresh tabs, then shows what each feature costs. */
object BenchRunner {
    const val URL = "https://appassets.androidplatform.net/assets/bench/index.html"
    const val REPEATS = 5
    private const val TIMEOUT_MS = 240_000L
    private val handler = Handler(Looper.getMainLooper())
    @Volatile var running = false; private set

    fun confirm(host: MainActivity) {
        if (running) return
        AlertDialog.Builder(host)
            .setTitle("Run the benchmark?")
            .setMessage("It opens test tabs and takes several minutes. While it runs, each feature is switched off in turn " +
                "(password capture, press script, spell check, background play, inner scroll, notifications, media check). " +
                "Normal settings return when it finishes.")
            .setPositiveButton("Run") { _, _ -> start(host) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun start(host: MainActivity) {
        if (running) return
        running = true
        val configs = BenchMath.configs(BenchFlags.FEATURES.keys) { BenchFlags.FEATURES[it] ?: it }
        // Odd repeats run the configurations backwards, so slow drift over time doesn't favour one configuration.
        val jobs = (0 until REPEATS).flatMap { r -> if (r % 2 == 0) configs else configs.reversed() }
        val results = LinkedHashMap<String, MutableList<Double>>()
        val failed = ArrayList<String>()
        val before = host.tab()
        var next = 0
        lateinit var step: () -> Unit
        step = {
            if (next >= jobs.size) finish(host, results, failed, before)
            else {
                val cfg = jobs[next++]
                BenchFlags.setOff(host, cfg.off)
                runOne(host) { ms ->
                    if (ms != null) results.getOrPut(cfg.name) { mutableListOf() }.add(ms) else failed += cfg.name
                    handler.post { step() }
                }
            }
        }
        step()
    }

    /** Opens the suite in a new tab, starts it once the page has loaded, and reports the total (or null if it failed). */
    private fun runOne(host: MainActivity, done: (Double?) -> Unit) {
        val tab = host.newTab(URL, newSession = true, engine = Engine.BLINK)
        val web = (tab as? BlinkTab)?.web
        val began = System.currentTimeMillis()
        var started = false
        fun finishWith(ms: Double?) { host.closeTab(tab); done(ms) }
        fun check() {
            if (web == null || System.currentTimeMillis() - began > TIMEOUT_MS) { finishWith(null); return }
            if (!started) {
                if (tab.progress < 100) { handler.postDelayed({ check() }, 300); return }
                started = true
                handler.postDelayed({ web.evaluateJavascript("window.runFirmamentBench && window.runFirmamentBench(); 'ok'") {}; check() }, 1000)
                return
            }
            web.evaluateJavascript("window.__benchResult ? JSON.stringify(window.__benchResult) : ''") { raw ->
                val json = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull()
                if (!json.isNullOrEmpty()) finishWith(runCatching { JSONObject(json).getDouble("total") }.getOrNull())
                else handler.postDelayed({ check() }, 500)
            }
        }
        check()
    }

    /** Which engine and device the numbers came from, so results from different phones or WebViews aren't mixed up. */
    private fun header(c: Context): String {
        val webView = runCatching {
            if (Build.VERSION.SDK_INT < 26) "unknown"
            else android.webkit.WebView.getCurrentWebViewPackage()?.let { "${it.packageName} ${it.versionName}" } ?: "unknown"
        }.getOrDefault("unknown")
        return "Device: ${Build.MODEL}, Android ${Build.VERSION.RELEASE}\n" +
            "WebView: $webView\n" +
            "Runs per configuration: $REPEATS\n\n"
    }

    private fun finish(host: MainActivity, results: Map<String, List<Double>>, failed: List<String>, before: BrowserTab?) {
        BenchFlags.clear(host)
        running = false
        before?.let { b -> host.tabs.indexOf(b).takeIf { it >= 0 }?.let { host.switchTo(it) } }
        val text = header(host) + BenchMath.report(results, BenchFlags.FEATURES, failed)
        AlertDialog.Builder(host)
            .setTitle("Benchmark results")
            .setMessage(text)
            .setPositiveButton("Copy") { _, _ ->
                (host.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Benchmark", text))
            }
            .setNegativeButton("Close", null)
            .show()
    }
}
