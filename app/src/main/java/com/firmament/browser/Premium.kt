package com.firmament.browser

import android.app.Activity
import android.app.Application
import android.os.Bundle

/**
 * Compatibility shim while old UI and JavaScript bridges are migrated away from Premium.
 * Firmament is fully featured for everyone: no paid feature gates, subscriptions, purchases,
 * or licence-key entitlements.
 */
object Premium {
    val isPremium: Boolean get() = true

    fun init(a: Application) {
        a.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(x: Activity) {
                NoSelectionMenu.install(x)
                Fa.fixIcons(x, x.window.decorView)
            }
            override fun onActivityPaused(x: Activity) {}
            override fun onActivityCreated(x: Activity, b: Bundle?) {}
            override fun onActivityStarted(x: Activity) {}
            override fun onActivityStopped(x: Activity) {}
            override fun onActivitySaveInstanceState(x: Activity, b: Bundle) {}
            override fun onActivityDestroyed(x: Activity) {}
        })
    }

    fun requirePro(what: String): Boolean = true
    fun allowAi(): Boolean = true
    fun checkNewSite() {}

    fun offer(reason: String? = null) {
        val a = MainActivity.instance ?: return
        a.runOnUiThread {
            if (!a.isFinishing) android.app.AlertDialog.Builder(a)
                .setTitle("All features included")
                .setMessage("Every Firmament feature is available to everyone. There are no subscriptions or licence keys.")
                .setPositiveButton("OK", null)
                .show()
        }
    }

    fun changed() {
        MainActivity.instance?.runOnUiThread { MainActivity.instance?.refreshDials() }
    }
}
