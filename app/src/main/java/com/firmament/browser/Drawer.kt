package com.firmament.browser

import android.app.Activity
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.min
import kotlin.math.roundToInt

/** One option inside a ▸ sub-list. */
class MenuChoice(val label: String, val selected: Boolean = false, val action: () -> Unit)

/**
 * A drawer row. Exactly one kind: [action] (tap), [toggle] (● on / ○ off, tap flips via action),
 * or [choices] (▸ opens a list). [value] shows the current setting on the right.
 */
class MenuEntry(
    val label: String,
    val value: (() -> String?)? = null,
    val toggle: (() -> Boolean)? = null,
    val choices: (() -> List<MenuChoice>)? = null,
    val hint: String? = null,
    val action: (() -> Unit)? = null,
)

class MenuCategory(val num: String, val title: String, val entries: List<MenuEntry>)

/**
 * Kali-style tools drawer: numbered categories that expand in place, a search box over
 * every tool, and sub-lists for settings with several options. Styled with KDE Breeze.
 */
class Drawer(private val a: Activity, private val version: String, private val build: () -> List<MenuCategory>) {
    val view = FrameLayout(a).apply { visibility = View.GONE; isClickable = true }
    private val d = a.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).roundToInt()
    private val prefs = a.getSharedPreferences("drawer", Activity.MODE_PRIVATE)
    private val expanded = (prefs.getStringSet("expanded", setOf("02")) ?: setOf("02")).toMutableSet()
    private val scrim = View(a)
    private val panel = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; isClickable = true }
    private val list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ScrollView(a).apply { addView(list); isVerticalScrollBarEnabled = false }
    private val search = EditText(a)
    private var subPage: Pair<MenuCategory, MenuEntry>? = null
    private val mono = Typeface.MONOSPACE
    val isOpen get() = view.visibility == View.VISIBLE

    init {
        scrim.setOnClickListener { close() }
        view.addView(scrim, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val w = min((a.resources.displayMetrics.widthPixels * 0.88).toInt(), dp(400))
        view.addView(panel, FrameLayout.LayoutParams(w, MATCH_PARENT, Gravity.END))
        search.apply {
            hint = "🔍  Search tools…"; setSingleLine(); textSize = 14f
            setPadding(dp(12), dp(8), dp(12), dp(8))
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) { subPage = null; render() }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
    }

    fun open() {
        subPage = null; search.setText(""); style(); render()
        view.visibility = View.VISIBLE
        panel.translationX = panel.layoutParams.width.toFloat()
        panel.animate().translationX(0f).setDuration(160).start()
        scrim.alpha = 0f; scrim.animate().alpha(1f).setDuration(160).start()
    }

    fun close() {
        if (!isOpen) return
        panel.animate().translationX(panel.width.toFloat()).setDuration(140).withEndAction { view.visibility = View.GONE }.start()
        scrim.animate().alpha(0f).setDuration(140).start()
    }

    /** Back button: leave a sub-list first, then close. */
    fun back(): Boolean {
        if (!isOpen) return false
        if (subPage != null) { subPage = null; render() } else close()
        return true
    }

    // ---------------- drawing ----------------

    private val p get() = Breeze.pal(a)

    private fun style() {
        scrim.setBackgroundColor(0x99000000.toInt())
        panel.setBackgroundColor(p.window)
        panel.removeAllViews()
        // header: icon, name, version, close
        val head = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(6), dp(10)); setBackgroundColor(p.alt)
        }
        head.addView(ImageView(a).apply {
            runCatching { setImageBitmap(android.graphics.BitmapFactory.decodeStream(a.assets.open("shared/icon.png"))) }
        }, LinearLayout.LayoutParams(dp(30), dp(30)))
        head.addView(TextView(a).apply {
            text = "  FIRMAMENT"; typeface = Typeface.create(mono, Typeface.BOLD); textSize = 16f; setTextColor(p.text)
            letterSpacing = 0.12f
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        head.addView(TextView(a).apply { text = "v$version"; typeface = mono; textSize = 11f; setTextColor(p.muted) })
        head.addView(TextView(a).apply {
            text = "✕"; textSize = 18f; setTextColor(p.muted); gravity = Gravity.CENTER
            setPadding(dp(14), dp(4), dp(10), dp(4)); setOnClickListener { close() }
        })
        panel.addView(head)
        panel.addView(View(a).apply { setBackgroundColor(p.accent) }, LinearLayout.LayoutParams(MATCH_PARENT, dp(2)))
        search.setTextColor(p.text); search.setHintTextColor(p.muted)
        search.background = GradientDrawable().apply { setColor(p.view); setStroke(dp(1), p.border); cornerRadius = dp(3).toFloat() }
        panel.addView(search, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(dp(10), dp(10), dp(10), dp(6)) })
        panel.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    }

    fun render() {
        list.removeAllViews()
        val cats = build()
        val sp = subPage
        if (sp != null) { renderChoices(sp.first, cats.firstOrNull { it.num == sp.first.num }?.entries?.firstOrNull { it.label == sp.second.label } ?: sp.second); return }
        val q = search.text.toString().trim().lowercase()
        if (q.isNotEmpty()) {
            var hits = 0
            cats.forEach { c -> c.entries.filter { e -> (e.label + " " + (e.hint ?: "") + " " + c.title).lowercase().contains(q) }.forEach { e ->
                list.addView(entryRow(c, e, prefix = "${c.num} › ")); hits++ } }
            if (hits == 0) list.addView(note("No tools match “$q”."))
            return
        }
        cats.forEach { c ->
            val open = c.num in expanded
            list.addView(categoryRow(c, open))
            if (open) c.entries.forEachIndexed { i, e -> list.addView(entryRow(c, e, tree = if (i == c.entries.lastIndex) "└ " else "├ ")) }
        }
        list.addView(note("Tip: long lists scroll · search finds any tool"))
    }

    private fun categoryRow(c: MenuCategory, open: Boolean) = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(11), dp(14), dp(11))
        setBackgroundColor(if (open) p.alt else p.window)
        addView(TextView(a).apply { text = c.num; typeface = Typeface.create(mono, Typeface.BOLD); textSize = 14f; setTextColor(p.accent) },
            LinearLayout.LayoutParams(dp(34), WRAP_CONTENT))
        addView(TextView(a).apply { text = c.title; textSize = 15f; setTextColor(p.text); typeface = Typeface.DEFAULT_BOLD },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(TextView(a).apply { text = if (open) "▾" else "▸"; textSize = 14f; setTextColor(p.muted) })
        setOnClickListener {
            if (!expanded.add(c.num)) expanded.remove(c.num)
            prefs.edit().putStringSet("expanded", expanded).apply(); render()
        }
    }

    private fun entryRow(c: MenuCategory, e: MenuEntry, tree: String = "", prefix: String = "") = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(if (prefix.isEmpty()) 20 else 14), dp(10), dp(14), dp(10))
        setBackgroundColor(p.window)
        if (tree.isNotEmpty()) addView(TextView(a).apply { text = tree; typeface = mono; textSize = 13f; setTextColor(p.border) })
        if (prefix.isNotEmpty()) addView(TextView(a).apply { text = prefix; typeface = mono; textSize = 12f; setTextColor(p.accent) })
        addView(TextView(a).apply { text = e.label; textSize = 14.5f; setTextColor(p.text) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val value = e.value?.invoke()
        if (!value.isNullOrEmpty()) addView(TextView(a).apply {
            text = value; typeface = mono; textSize = 11.5f; setTextColor(p.muted); maxWidth = dp(150)
            setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(dp(8), 0, dp(4), 0)
        })
        when {
            e.toggle != null -> addView(TextView(a).apply {
                val on = e.toggle.invoke(); text = if (on) "●" else "○"; textSize = 16f; setTextColor(if (on) p.accent else p.muted)
                setPadding(dp(6), 0, 0, 0)
            })
            e.choices != null -> addView(TextView(a).apply { text = "▸"; textSize = 14f; setTextColor(p.muted); setPadding(dp(4), 0, 0, 0) })
            e.hint != null -> addView(TextView(a).apply { text = e.hint; typeface = mono; textSize = 11f; setTextColor(p.border); setPadding(dp(6), 0, 0, 0) })
        }
        setOnClickListener {
            when {
                e.choices != null -> { subPage = c to e; render(); scroll.scrollTo(0, 0) }
                e.toggle != null -> { e.action?.invoke(); render() }
                else -> { close(); e.action?.invoke() }
            }
        }
    }

    private fun renderChoices(c: MenuCategory, e: MenuEntry) {
        list.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(11), dp(14), dp(11)); setBackgroundColor(p.alt)
            addView(TextView(a).apply { text = "‹  "; textSize = 18f; setTextColor(p.accent) })
            addView(TextView(a).apply { text = "${c.num} ${c.title} › "; typeface = mono; textSize = 12.5f; setTextColor(p.muted) })
            addView(TextView(a).apply { text = e.label; textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setTextColor(p.text) })
            setOnClickListener { subPage = null; render() }
        })
        val choices = e.choices?.invoke().orEmpty()
        if (choices.isEmpty()) list.addView(note("Nothing to choose here right now."))
        choices.forEach { ch ->
            list.addView(LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(18), dp(12), dp(14), dp(12))
                setBackgroundColor(if (ch.selected) p.selected else p.window)
                addView(TextView(a).apply { text = if (ch.selected) "◉  " else "○  "; textSize = 15f; setTextColor(if (ch.selected) p.accent else p.muted) })
                addView(TextView(a).apply { text = ch.label; textSize = 14.5f; setTextColor(p.text) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                setOnClickListener { close(); ch.action() }
            })
        }
    }

    private fun note(s: String) = TextView(a).apply {
        text = s; textSize = 12f; setTextColor(p.muted); typeface = mono; setPadding(dp(16), dp(14), dp(16), dp(20))
    }
}
