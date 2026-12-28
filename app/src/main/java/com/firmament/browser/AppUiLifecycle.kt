package com.firmament.browser

import android.app.Activity
import android.app.Application
import android.os.Bundle

/** App-wide UI compatibility hooks that are installed when the browser starts. */
object AppUiLifecycle {
    fun init(application: Application) {
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                NoSelectionMenu.install(activity)
                Fa.fixIcons(activity, activity.window.decorView)
            }
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityCreated(activity: Activity, state: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }
}
