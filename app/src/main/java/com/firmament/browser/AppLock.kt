package com.firmament.browser

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * A PIN that locks Firmament on this phone. The PIN is kept only as a salted PBKDF2 hash,
 * never as the digits. The lock shows on a cold start, and again after the app has been away
 * for the chosen time (immediately, 1 minute or 5 minutes).
 */
object AppLock {
    private fun prefs(c: Context) = c.getSharedPreferences("applock", Context.MODE_PRIVATE)
    private var checkedThisStart = false
    private var backgroundedAt = 0L

    fun hasPin(c: Context) = prefs(c).contains("hash")
    fun timeoutSec(c: Context) = prefs(c).getInt("timeout", 60)
    fun setTimeoutSec(c: Context, s: Int) { prefs(c).edit().putInt("timeout", s).apply() }

    private fun hash(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, 120_000, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    fun setPin(c: Context, pin: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        prefs(c).edit().putString("salt", enc(salt)).putString("hash", enc(hash(pin, salt))).apply()
    }

    fun verify(c: Context, pin: String): Boolean {
        val p = prefs(c)
        val salt = dec(p.getString("salt", null)) ?: return false
        val want = dec(p.getString("hash", null)) ?: return false
        return MessageDigest.isEqual(hash(pin, salt), want)
    }

    fun clear(c: Context) { prefs(c).edit().remove("salt").remove("hash").apply() }

    private fun enc(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun dec(s: String?): ByteArray? = s?.let { runCatching { Base64.decode(it, Base64.NO_WRAP) }.getOrNull() }

    /** A lock asked for from the account: the app locks now or the next time it is shown. */
    fun requestLock(c: Context) { prefs(c).edit().putBoolean("pending_lock", true).apply() }
    fun pendingLock(c: Context) = prefs(c).getBoolean("pending_lock", false)
    fun clearPendingLock(c: Context) { prefs(c).edit().remove("pending_lock").apply() }

    /** A PIN reset from the account: the user is asked for a new PIN when Firmament next checks in. */
    fun requestPinSetup(c: Context) { prefs(c).edit().putBoolean("pending_pin", true).apply() }
    fun takePendingPinSetup(c: Context): Boolean {
        val v = prefs(c).getBoolean("pending_pin", false)
        if (v) prefs(c).edit().remove("pending_pin").apply()
        return v
    }

    /** Called when the app goes to the background. */
    fun markBackground() { backgroundedAt = System.currentTimeMillis() }

    /** True on a cold start with a PIN set, or when the app has been away for the chosen time. */
    fun shouldLock(c: Context): Boolean {
        if (!hasPin(c)) return false
        if (pendingLock(c)) return true
        if (!checkedThisStart) { checkedThisStart = true; return true }
        return backgroundedAt > 0 && System.currentTimeMillis() - backgroundedAt >= timeoutSec(c) * 1000L
    }

    /** The lock itself: a PIN pad over the whole window. It takes every touch until the PIN is right. */
    fun lockView(a: Activity, onUnlock: () -> Unit): View {
        val d = a.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val entry = StringBuilder()
        val dots = TextView(a).apply { textSize = 24f; gravity = Gravity.CENTER; setTextColor(0xFFFFFFFF.toInt()) }
        val msg = TextView(a).apply { textSize = 14f; gravity = Gravity.CENTER; setTextColor(0xFFB0B0B0.toInt()) }
        fun redraw() { dots.text = if (entry.isEmpty()) " " else "•".repeat(entry.length) }
        var wrong = 0
        var lockedUntil = 0L
        fun check() {
            if (System.currentTimeMillis() < lockedUntil) { msg.text = "Too many tries. Wait a moment."; return }
            if (verify(a, entry.toString())) { onUnlock(); return }
            wrong++
            entry.setLength(0); redraw()
            msg.text = "Wrong PIN"
            if (wrong >= 5) {
                wrong = 0
                lockedUntil = System.currentTimeMillis() + 30_000
                msg.text = "Too many tries. Wait 30 seconds."
            }
        }
        val pad = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        val rows = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("\u232B", "0", "OK"))
        rows.forEach { r ->
            pad.addView(LinearLayout(a).apply {
                gravity = Gravity.CENTER
                r.forEach { k ->
                    val b = Button(a).apply {
                        text = k; textSize = 22f
                        setOnClickListener {
                            when (k) {
                                "\u232B" -> {
                                    if (entry.isNotEmpty()) entry.setLength(entry.length - 1)
                                    redraw()
                                }
                                "OK" -> {
                                    if (entry.length >= 4) check() else msg.setText("Enter at least 4 digits")
                                }
                                else -> {
                                    if (entry.length < 8) { entry.append(k); redraw() }
                                }
                            }
                        }
                    }
                    addView(b, LinearLayout.LayoutParams(dp(78), dp(64)).apply { setMargins(dp(6), dp(6), dp(6), dp(6)) })
                }
            })
        }
        val col = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xF2141618.toInt())
            setPadding(dp(24), dp(24), dp(24), dp(24))
            addView(TextView(a).apply { text = "Firmament is locked"; textSize = 20f; gravity = Gravity.CENTER; setTextColor(0xFFFFFFFF.toInt()) })
            addView(dots, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(16) })
            addView(msg, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8); bottomMargin = dp(12) })
            addView(pad)
        }
        redraw()
        return FrameLayout(a).apply {
            isClickable = true
            addView(col, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
    }

    private fun pinField(a: Activity, hint: String) = EditText(a).apply {
        this.hint = hint
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
    }

    private fun padded(a: Activity, v: View): View {
        val d = a.resources.displayMetrics.density
        return LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * d).toInt(), (8 * d).toInt(), (20 * d).toInt(), 0)
            addView(v)
        }
    }

    /** Set a new PIN (typed twice). */
    fun setPinDialog(a: Activity, done: () -> Unit) {
        val one = pinField(a, "New PIN (4 to 8 digits)")
        val two = pinField(a, "Type it again")
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        box.addView(one); box.addView(two)
        AlertDialog.Builder(a).setTitle("Set a PIN").setView(padded(a, box))
            .setPositiveButton("Save") { _, _ ->
                val p = one.text.toString()
                when {
                    p.length !in 4..8 || !p.all { it.isDigit() } -> Toast.makeText(a, "Use 4 to 8 digits", Toast.LENGTH_SHORT).show()
                    p != two.text.toString() -> Toast.makeText(a, "The two PINs do not match", Toast.LENGTH_SHORT).show()
                    else -> { setPin(a, p); Toast.makeText(a, "PIN set", Toast.LENGTH_SHORT).show(); done() }
                }
            }
            .setNegativeButton("Cancel", null).show()
    }

    /** Ask for the current PIN, then run [then]. */
    fun askPin(a: Activity, title: String, then: () -> Unit) {
        val f = pinField(a, "Current PIN")
        AlertDialog.Builder(a).setTitle(title).setView(padded(a, f))
            .setPositiveButton("OK") { _, _ ->
                if (verify(a, f.text.toString())) then()
                else Toast.makeText(a, "Wrong PIN", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null).show()
    }

    fun timeoutDialog(a: Activity, done: () -> Unit) {
        val labels = arrayOf("Immediately", "After 1 minute", "After 5 minutes")
        val secs = intArrayOf(0, 60, 300)
        AlertDialog.Builder(a).setTitle("Lock after")
            .setItems(labels) { _, i -> setTimeoutSec(a, secs[i]); done() }.show()
    }
}
