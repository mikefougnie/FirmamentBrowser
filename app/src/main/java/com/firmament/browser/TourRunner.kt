package com.firmament.browser

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream

/**
 * Tour build only (branch screenshot-tour). Opens each tool in turn, saves a screenshot of what is on
 * screen, and closes it. Screenshots go to Android/data/com.firmament.browser.tour/files/Pictures/tour/.
 */
object TourRunner {
    private val handler = Handler(Looper.getMainLooper())
    private var resumed: Activity? = null
    private var started = false
    private lateinit var dir: File
    private val steps: List<String> by lazy { listOf("home") + Tools.all.map { it.id } }
    private const val OPEN_WAIT = 3500L
    private const val BETWEEN = 800L

    fun start(main: MainActivity) {
        if (started) return
        started = true
        dir = File(main.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "tour").apply { mkdirs() }
        main.application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) { resumed = a }
            override fun onActivityPaused(a: Activity) { if (resumed === a) resumed = null }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        // Give the app a few seconds to settle before the first step.
        handler.postDelayed({ step(0, main) }, 5000L)
    }

    private fun step(i: Int, main: MainActivity) {
        if (i >= steps.size) {
            File(dir, "index.txt").writeText(steps.mapIndexed { n, id -> "%02d %s".format(n + 1, id) }.joinToString("\n"))
            Toast.makeText(main, "Tour done: ${dir.path}", Toast.LENGTH_LONG).show()
            return
        }
        val id = steps[i]
        if (id != "home") main.openFirmament("firmament://$id")
        handler.postDelayed({
            val shown = resumed ?: main
            capture(shown, "%02d-%s".format(i + 1, id)) {
                if (shown !is MainActivity) shown.finish()
                else if (id != "home") main.tab()?.let { main.closeTab(it) }
                handler.postDelayed({ step(i + 1, main) }, BETWEEN)
            }
        }, if (id == "home") 1500L else OPEN_WAIT)
    }

    /** Copy what is on screen to a PNG. Uses PixelCopy so GeckoView's surface is included. */
    private fun capture(a: Activity, name: String, then: () -> Unit) {
        val w = a.window
        val v = w.decorView
        if (v.width <= 0 || v.height <= 0) { then(); return }
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        PixelCopy.request(w, bmp, PixelCopy.OnPixelCopyFinishedListener { r ->
            if (r == PixelCopy.SUCCESS) {
                runCatching { FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } }
            }
            then()
        }, handler)
    }
}
