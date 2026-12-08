package com.firmament.browser

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

/**
 * Media downloads are done by Firmament Helper, a separate open-source (GPL-3.0) app.
 * Firmament hands it a URL; if it is not installed, the user is offered its release page.
 */
object Helper {
    const val PKG = "com.firmament.helper"
    const val ACTION_GRAB = "com.firmament.helper.GRAB"
    // Release page of the helper. Update once its repository is published.
    const val RELEASES_URL = "https://github.com/mikefougnie/firmament-helper/releases"

    fun installed(c: Context): Boolean = try {
        c.packageManager.getPackageInfo(PKG, 0)
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    fun grab(c: Context, url: String) {
        if (installed(c)) {
            c.startActivity(Intent(ACTION_GRAB).setPackage(PKG).putExtra("url", url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        AlertDialog.Builder(c)
            .setTitle("Firmament Helper needed")
            .setMessage("Media downloads use Firmament Helper, a separate open-source app. Install it, then try again.")
            .setPositiveButton("Get it") { _, _ ->
                c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(RELEASES_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
