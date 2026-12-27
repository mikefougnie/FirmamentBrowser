package com.firmament.browser

import android.app.Activity
import android.content.Intent

/** Media Grabber entry point (advanced edition). */
object Grabber {
    fun open(a: Activity, url: String) = a.startActivity(Intent(a, MediaGrabberActivity::class.java).putExtra("url", url))
}
