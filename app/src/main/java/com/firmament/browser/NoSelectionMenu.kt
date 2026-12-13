package com.firmament.browser

import android.app.Activity
import android.view.Window
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/**
 * Keeps Android's own selection toolbar (Cut / Copy / Paste / Select all / Share) from opening in any window of
 * the app: the address bar, text boxes, and text on web pages. The app's own long-press menus are not affected.
 * Works by wrapping the window's callback, so the window never starts a selection action mode.
 */
object NoSelectionMenu {
    private class Block(private val orig: Window.Callback) : InvocationHandler {
        override fun invoke(proxy: Any, m: Method, args: Array<Any?>?): Any? {
            if (m.name == "onWindowStartingActionMode") return null
            try {
                return m.invoke(orig, *(args ?: arrayOf()))
            } catch (e: InvocationTargetException) {
                throw e.targetException
            }
        }
    }

    /** Idempotent: wraps the activity's window callback once. */
    fun install(a: Activity) {
        val w = a.window ?: return
        val cb = w.callback ?: return
        if (Proxy.isProxyClass(cb.javaClass) && Proxy.getInvocationHandler(cb) is Block) return
        w.callback = Proxy.newProxyInstance(Window.Callback::class.java.classLoader, arrayOf(Window.Callback::class.java), Block(cb)) as Window.Callback
    }
}
