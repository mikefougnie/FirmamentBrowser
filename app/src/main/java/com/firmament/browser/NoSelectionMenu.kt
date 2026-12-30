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
 * On (the default): Android's toolbar is blocked, and wherever it would have shown, Firmament's own menu
 * shows instead: text boxes (including ones added later), the address bar, and text on web pages.
 * Off: Android's toolbar comes back. The setting is read each time, so switching it takes effect at once.
 */
object NoSelectionMenu {
    private const val KEY = "fmContextMenus"
    /** Window roots that already have a layout watcher (weak, so a closed window is let go). */
    private val watched: MutableSet<View> = java.util.Collections.newSetFromMap(java.util.WeakHashMap())

    /** Firmament's edit menu for one text box: Cut, Copy, Paste, Select all, Share. It stands in for the system toolbar. */
    private class FieldMenu(private val field: TextView) : ActionMode.Callback {
        private var sheet: android.widget.PopupWindow? = null

        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            val act = field.context.activity() ?: return false
            sheet?.dismiss()
            val bar = listOf(
                CtxMenu.Act("\uf0c4", "Cut") { field.onTextContextMenuItem(android.R.id.cut) },
                CtxMenu.Act("\uf0c5", "Copy") { field.onTextContextMenuItem(android.R.id.copy) },
                CtxMenu.Act("\uf0ea", "Paste") { field.onTextContextMenuItem(android.R.id.paste) },
                CtxMenu.Act("\uf065", "Select all") { field.onTextContextMenuItem(android.R.id.selectAll) },
                CtxMenu.Act("\uf1e0", "Share") {
                    val s0 = field.selectionStart.coerceAtLeast(0); val s1 = field.selectionEnd.coerceAtLeast(s0)
                    val text = field.text.substring(s0, s1).ifBlank { field.text.toString() }
                    act.startActivity(android.content.Intent.createChooser(
                        android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, text), null))
                },
            )
            // Dropped down just under the text box it belongs to.
            val loc = IntArray(2); field.getLocationInWindow(loc)
            sheet = CtxMenu.show(act, field.rootView, 0, 0, bar, emptyList(), focusable = false, below = loc[1] + field.height)
            return true
        }
        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean = false
        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean = false
        override fun onDestroyActionMode(mode: ActionMode) { sheet?.dismiss(); sheet = null }
    }

    private fun Context.activity(): Activity? {
        var c: Context? = this
        while (c != null) { if (c is Activity) return c; c = (c as? android.content.ContextWrapper)?.baseContext }
        return null
    }

    fun enabled(c: Context): Boolean = c.getSharedPreferences("prefs", Context.MODE_PRIVATE).getBoolean(KEY, true)

    fun setEnabled(c: Context, on: Boolean) {
        c.getSharedPreferences("prefs", Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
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
        val decor = a.window.decorView
        applyToText(decor, enabled(a))
        // Text boxes added after this (new screens, rows, dialogs inside the window) get the menu when the layout changes.
        if (watched.add(decor)) {
            val app = a.applicationContext
            decor.viewTreeObserver.addOnGlobalLayoutListener { applyToText(decor, enabled(app)) }
        }
    }

    /**
     * Text boxes in [root]: with the setting on, each gets Firmament's edit menu in place of the system toolbar
     * (the address bar keeps its own menu); off, the system's default comes back.
     */
    fun applyToText(root: View, on: Boolean) {
        if (root is TextView) {
            if (on) {
                val sel = root.customSelectionActionModeCallback
                if (sel == null || sel is FieldMenu) root.customSelectionActionModeCallback = sel ?: FieldMenu(root)
                val ins = root.customInsertionActionModeCallback
                if (ins == null || ins is FieldMenu) root.customInsertionActionModeCallback = ins ?: FieldMenu(root)
                // No smart-selection suggestions (the "Open" app shortcut) in the toolbar.
                root.setTextClassifier(TextClassifier.NO_OP)
            }
            else {
                if (root.customSelectionActionModeCallback is FieldMenu) root.customSelectionActionModeCallback = null
                if (root.customInsertionActionModeCallback is FieldMenu) root.customInsertionActionModeCallback = null
                if (root.textClassifier === TextClassifier.NO_OP) root.setTextClassifier(null)
            }
        }
        if (root is ViewGroup) for (i in 0 until root.childCount) applyToText(root.getChildAt(i), on)
    }
}
