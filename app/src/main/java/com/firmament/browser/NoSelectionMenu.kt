package com.firmament.browser

import android.app.Activity
import android.content.Context
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.textclassifier.TextClassifier
import android.widget.TextView
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/**
 * Android's own selection toolbar (Cut / Copy / Paste / Select all / Share) and Firmament's menus.
 * On (the default): Android's toolbar is blocked in every window of the app: text boxes, the address bar,
 * and text on web pages. Firmament's own long-press menus are unaffected. Off: Android's toolbar comes back.
 * The setting is read each time, so switching it takes effect at once.
 */
object NoSelectionMenu {
    private const val KEY = "fmContextMenus"

    fun enabled(c: Context): Boolean = c.getSharedPreferences("prefs", Context.MODE_PRIVATE).getBoolean(KEY, true)

    fun setEnabled(c: Context, on: Boolean) {
        c.getSharedPreferences("prefs", Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
    }

    /** Starts no selection action mode; the empty callback below also ends one that a text box tries to start. */
    private val nothing = object : ActionMode.Callback {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean = false
        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean = false
        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean = false
        override fun onDestroyActionMode(mode: ActionMode) {}
    }

    private class Block(private val orig: Window.Callback, private val app: Context) : InvocationHandler {
        override fun invoke(proxy: Any, m: Method, args: Array<Any?>?): Any? {
            if (m.name == "onWindowStartingActionMode" && enabled(app)) return null
            try {
                return m.invoke(orig, *(args ?: arrayOf()))
            } catch (e: InvocationTargetException) {
                throw e.targetException
            }
        }
    }

    /** Wraps the activity's window callback once; the wrapper checks the setting on each call. */
    fun install(a: Activity) {
        val w = a.window ?: return
        val cb = w.callback ?: return
        if (!(Proxy.isProxyClass(cb.javaClass) && Proxy.getInvocationHandler(cb) is Block))
            w.callback = Proxy.newProxyInstance(Window.Callback::class.java.classLoader, arrayOf(Window.Callback::class.java), Block(cb, a.applicationContext)) as Window.Callback
        applyToText(a.window.decorView, enabled(a))
    }

    /** Text boxes in [root]: with the setting on they get an empty selection callback; off, the default one. */
    fun applyToText(root: View, on: Boolean) {
        if (root is TextView) {
            // A text box with its own callback (the address bar's menu) keeps it; only plain ones get the empty callback.
            if (on) {
                if (root.customSelectionActionModeCallback == null) root.customSelectionActionModeCallback = nothing
                if (root.customInsertionActionModeCallback == null) root.customInsertionActionModeCallback = nothing
                // No smart-selection suggestions (the "Open" app shortcut) in the toolbar.
                root.setTextClassifier(TextClassifier.NO_OP)
            }
            else {
                if (root.customSelectionActionModeCallback === nothing) root.customSelectionActionModeCallback = null
                if (root.customInsertionActionModeCallback === nothing) root.customInsertionActionModeCallback = null
                if (root.textClassifier === TextClassifier.NO_OP) root.setTextClassifier(null)
            }
        }
        if (root is ViewGroup) for (i in 0 until root.childCount) applyToText(root.getChildAt(i), on)
    }
}
