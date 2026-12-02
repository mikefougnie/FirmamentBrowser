package com.firmament.browser

import android.app.Activity
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.View
import androidx.appcompat.view.ContextThemeWrapper
import androidx.appcompat.widget.PopupMenu

/** One option inside an option list. */
class MenuChoice(val label: String, val selected: Boolean = false, val action: () -> Unit)

/**
 * A menu item. Exactly one kind: [action] (tap), [toggle] (ticked when on; tap runs action),
 * or [choices] (opens an option list). [value] shows the current setting after the label.
 */
class MenuEntry(
    val label: String,
    val value: (() -> String?)? = null,
    val toggle: (() -> Boolean)? = null,
    val choices: (() -> List<MenuChoice>)? = null,
    val hint: String? = null,
    val action: (() -> Unit)? = null,
)

/** [icon] is a Font Awesome (Free, Solid) character, e.g. "\uf0ac" = globe. */
class MenuCategory(val icon: String, val title: String, val entries: List<MenuEntry>)

/** Draws text in a given typeface (TypefaceSpan(Typeface) needs API 28). */
private class FontSpan(private val tf: android.graphics.Typeface) : android.text.style.MetricAffectingSpan() {
    override fun updateDrawState(tp: android.text.TextPaint) { tp.typeface = tf }
    override fun updateMeasureState(tp: android.text.TextPaint) { tp.typeface = tf }
}

/**
 * The ⋮ drop-down: categories with Font Awesome icons (Browse … Settings & Help) as sub-menus.
 * Items with options open a second drop-down from the same button, current choice ticked.
 */
object DropdownMenu {
    private fun ctx(a: Activity) = ContextThemeWrapper(a, R.style.Theme_Firmament)
    private var fa: Typeface? = null
    private fun fa(a: Activity) = fa ?: Typeface.createFromAsset(a.assets, "fonts/fa-solid-900.ttf").also { fa = it }

    /** "<icon>   Title" with the icon in Font Awesome and the accent colour. */
    private fun iconTitle(a: Activity, icon: String, title: String): CharSequence =
        SpannableString("$icon   $title").apply {
            setSpan(FontSpan(fa(a)), 0, icon.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(Breeze.pal(a).accent), 0, icon.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

    fun show(a: Activity, anchor: View, cats: List<MenuCategory>) {
        val pal = Breeze.pal(a)
        val pm = PopupMenu(ctx(a), anchor)
        cats.forEachIndexed { ci, c ->
            val title = iconTitle(a, c.icon, c.title)
            val sub = pm.menu.addSubMenu(0, ci, ci, title)
            sub.setHeaderTitle(title)
            c.entries.forEachIndexed { ei, e ->
                val item = sub.add(0, ei, ei, label(e, pal))
                e.toggle?.let { t -> item.isCheckable = true; item.isChecked = t() }
                item.setOnMenuItemClickListener {
                    when {
                        e.choices != null -> anchor.post { showChoices(a, anchor, c, e) }
                        else -> e.action?.invoke()
                    }
                    true
                }
            }
        }
        pm.show()
    }

    private fun label(e: MenuEntry, pal: Breeze.Pal): CharSequence {
        val v = e.value?.invoke()?.takeIf { it.isNotBlank() }
        val more = if (e.choices != null) "  ›" else ""
        val text = e.label + (if (v != null) "  ·  $v" else "") + more
        val s = SpannableString(text)
        if (v != null) {
            val start = e.label.length
            s.setSpan(ForegroundColorSpan(pal.muted), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            s.setSpan(RelativeSizeSpan(0.85f), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return s
    }

    private fun showChoices(a: Activity, anchor: View, c: MenuCategory, e: MenuEntry) {
        val choices = e.choices?.invoke().orEmpty()
        if (choices.isEmpty()) { a.notice("Nothing to choose here right now"); return }
        val pm = PopupMenu(ctx(a), anchor)
        pm.menu.add(0, -1, 0, iconTitle(a, c.icon, "${c.title} › ${e.label}")).isEnabled = false
        choices.forEachIndexed { i, ch ->
            pm.menu.add(1, i, i + 1, ch.label).apply { isCheckable = true; isChecked = ch.selected }
                .setOnMenuItemClickListener { ch.action(); true }
        }
        pm.menu.setGroupCheckable(1, true, true)
        pm.show()
    }
}
