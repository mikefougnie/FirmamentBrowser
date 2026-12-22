package com.firmament.browser

import android.app.Activity
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The long-press menu, after Windows 11 Notepad's right-click menu: a bar of icons for the edit
 * actions that apply (cut, copy, paste, delete, select all, share), then rows that fit what was
 * pressed (a link, an image, the page, a frame…), in sections with a heading and a line.
 */
/** Page menus open at the touch point (floating), or dock to the bottom edge. On by default. */
object FloatingMenus {
    private const val KEY = "fmFloatingMenus"
    fun enabled(c: android.content.Context): Boolean = c.getSharedPreferences("prefs", android.content.Context.MODE_PRIVATE).getBoolean(KEY, true)
    fun setEnabled(c: android.content.Context, on: Boolean) {
        c.getSharedPreferences("prefs", android.content.Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
    }
}

object CtxMenu {
    /** The sheet drawable, for other popups that match the menus. */
    fun sheet(fill: Int, line: Int, sw: Float, r: Float, openTop: Boolean): android.graphics.drawable.Drawable = SheetBg(fill, line, sw, r, openTop)

    /** An icon in the top bar. */
    class Act(val glyph: String, val label: String, val run: () -> Unit) {
        /** A second glyph drawn beside the first (a small copy mark beside a link, say). */
        var extra: String? = null
    }
    /** A row; [header] makes it a section heading. */
    class Row(val label: String, val glyph: String? = null, val sub: String? = null, val danger: Boolean = false,
              val header: Boolean = false, val run: () -> Unit = {})
    fun header(t: String) = Row(t, header = true)

    /**
     * Show at screen point ([x], [y]). [focusable] false keeps a text selection alive under it
     * (taps outside go through to the page, which ends the selection and closes the menu).
     */
    fun show(a: Activity, parent: View, x: Int, y: Int, bar: List<Act>, rows: List<Row>, focusable: Boolean = true,
             below: Int? = null, keepH: Int? = null, floating: Boolean = false, onDismiss: () -> Unit = {}): PopupWindow {
        val d = a.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).roundToInt()
        val pal = Breeze.pal(a)
        val fa = Fa.font(a)
        val dm = a.resources.displayMetrics
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        lateinit var popup: PopupWindow
        lateinit var scroll: ScrollView
        // Where the menu sits for a height: a page menu at the bottom edge (above the navigation bar), a menu
        // dropped from a bar at that bar's bottom edge.
        lateinit var placeAt: (Int) -> Int
        lateinit var minBtn: TextView
        lateinit var maxBtn: TextView
        lateinit var gripView: TextView
        lateinit var wrapped: View
        var minimized = false
        // Size: a height the grip or maximize chose (null = the menu's own height), and whether it is maximized.
        var userH: Int? = null
        var restoreH: Int? = null
        var maximized = false
        var fixedH = false
        var xLeft = 0
        val navInset = ViewCompat.getRootWindowInsets(parent)?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
        // The tallest the menu can go: to near the top of the page, or to the menu's own top edge when dropped.
        fun maxAvail(): Int {
            val rootH = parent.rootView.height
            return if (below != null) rootH - navInset - below - dp(8) else rootH - navInset - dp(40)
        }
        // Sets the menu's height. Fixed heights let the list scroll inside the menu; otherwise it fits its content.
        fun resizeTo(h: Int, fixed: Boolean) {
            fixedH = fixed
            wrapped.layoutParams = LinearLayout.LayoutParams(-1, if (fixed) 0 else WRAP_CONTENT, if (fixed) 1f else 0f)
            maxBtn.text = if (maximized) "\uf066" else "\uf065"
            maxBtn.contentDescription = if (maximized) "Restore menu size" else "Maximize menu"
            popup.update(xLeft, placeAt(h), popup.width, h)
        }
        val cells = mutableListOf<View>()
        var barStrip: LinearLayout? = null
        var fullHeight = 0

        val divider = View(a).apply { setBackgroundColor(pal.border) }
        // Every menu: minimize (down to just its icon bar, or back up), and close.
        fun setMinimized(m: Boolean) {
            minimized = m
            scroll.visibility = if (m) View.GONE else View.VISIBLE
            // Minimized, the icon bar is shorter: smaller cells and less padding.
            cells.forEach { c -> (c.layoutParams as? LinearLayout.LayoutParams)?.let { it.height = dp(if (m) 40 else 54); c.layoutParams = it } }
            barStrip?.setPadding(dp(6), dp(if (m) 2 else 6), dp(6), dp(if (m) 2 else 6))
            divider.visibility = if (m || rows.isEmpty()) View.GONE else View.VISIBLE
            minBtn.text = if (m) "\uf2d2" else "\uf2d1"
            minBtn.contentDescription = if (m) "Show the whole menu" else "Minimize to the icon bar"
            if (m) {
                box.measure(View.MeasureSpec.makeMeasureSpec(popup.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
                resizeTo(box.measuredHeight, false)
            } else resizeTo(userH ?: fullHeight, userH != null)
        }
        minBtn = TextView(a).apply {
            text = "\uf2d1"; typeface = fa; textSize = 12f; setTextColor(pal.muted); gravity = Gravity.CENTER
            setPadding(dp(9), dp(6), dp(9), dp(6)); contentDescription = "Minimize to the icon bar"
            setOnClickListener { setMinimized(!minimized) }
        }
        val topBar = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        topBar.addView(minBtn)
        // The grip: drag up (or down, for a menu dropped from a bar) to make the menu taller or shorter.
        gripView = TextView(a).apply {
            text = "\uf7a4"; typeface = fa; textSize = 12f; setTextColor(pal.muted); gravity = Gravity.CENTER
            contentDescription = "Drag to resize menu"
            var startY = 0f
            var startH = 0
            setOnTouchListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        if (minimized) setMinimized(false)
                        startY = e.rawY; startH = popup.height
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dy = (e.rawY - startY).roundToInt()
                        val h = (if (below != null) startH + dy else startH - dy).coerceIn(dp(120), maxOf(dp(120), maxAvail()))
                        userH = h; maximized = false
                        resizeTo(h, true)
                    }
                }
                true
            }
        }
        topBar.addView(gripView, LinearLayout.LayoutParams(0, dp(24), 1f))
        // Maximize fills the page; pressed again, it goes back to the size the menu had.
        maxBtn = TextView(a).apply {
            text = "\uf065"; typeface = fa; textSize = 12f; setTextColor(pal.muted); gravity = Gravity.CENTER
            setPadding(dp(9), dp(6), dp(9), dp(6)); contentDescription = "Maximize menu"
            setOnClickListener {
                if (maximized) {
                    maximized = false; userH = restoreH
                    resizeTo(userH ?: fullHeight, userH != null)
                } else {
                    restoreH = userH
                    if (minimized) setMinimized(false)
                    maximized = true
                    val mh = maxAvail(); userH = mh
                    resizeTo(mh, true)
                }
            }
        }
        topBar.addView(maxBtn)
        topBar.addView(TextView(a).apply {
            text = "\uf00d"; typeface = fa; textSize = 12f; setTextColor(pal.muted); gravity = Gravity.CENTER
            setPadding(dp(9), dp(6), dp(9), dp(6)); contentDescription = "Close menu"
            setOnClickListener { popup.dismiss() }
        })
        // The control bar goes on top; for a menu dropped from something above it goes at the bottom (the icons stay on top).
        val accentLine = View(a).apply { setBackgroundColor(pal.border) }
        val addBar = {
            if (below == null) { box.addView(topBar, LinearLayout.LayoutParams(-1, dp(24))); box.addView(accentLine, LinearLayout.LayoutParams(-1, dp(1))) }
            else { box.addView(accentLine, LinearLayout.LayoutParams(-1, dp(1))); box.addView(topBar, LinearLayout.LayoutParams(-1, dp(24))) }
        }
        if (below == null) addBar()

        // ---- the icon bar ----
        // Dropped from the address bar, the icon row keeps more room around its icons.
        val iconPad = 6
        if (bar.isNotEmpty()) {
            val strip = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(iconPad), dp(iconPad), dp(iconPad), dp(iconPad)) }
            barStrip = strip
            bar.forEach { act ->
                // Each action: its icon (paired with a second icon if it has one) and its name underneath.
                val cell = LinearLayout(a).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                    background = android.util.TypedValue().let { tv -> a.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true); a.getDrawable(tv.resourceId) }
                    contentDescription = act.label
                    setOnClickListener { popup.dismiss(); act.run() }
                    setOnLongClickListener { a.notice(act.label); true }
                    addView(LinearLayout(a).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
                        addView(TextView(a).apply { text = act.glyph; typeface = fa; textSize = 16f; setTextColor(pal.text); gravity = Gravity.CENTER })
                        act.extra?.let { x -> addView(TextView(a).apply { text = x; typeface = fa; textSize = 11f; setTextColor(pal.text); gravity = Gravity.CENTER; setPadding(dp(2), dp(5), 0, 0) }) }
                    })
                    addView(TextView(a).apply { text = act.label; textSize = 10f; setTextColor(pal.muted); maxLines = 1; ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.CENTER })
                }
                cells += cell
                strip.addView(cell, LinearLayout.LayoutParams(0, dp(54), 1f))
            }
            box.addView(strip)
            if (rows.isNotEmpty()) box.addView(divider, LinearLayout.LayoutParams(-1, dp(1)))
        }

        // ---- the rows ----
        val list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(2), 0, dp(4)) }
        var first = true
        rows.forEach { r ->
            if (r.header) {
                list.addView(LinearLayout(a).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), if (first) dp(6) else dp(10), dp(16), dp(2))
                    addView(TextView(a).apply { text = r.label; textSize = 11.5f; setTextColor(pal.muted); typeface = Typeface.DEFAULT_BOLD; maxLines = 1; ellipsize = TextUtils.TruncateAt.END },
                        LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                    addView(View(a).apply {
                        setLayerType(View.LAYER_TYPE_SOFTWARE, null)
                        background = GradientDrawable().apply { shape = GradientDrawable.LINE; setStroke(dp(1), pal.border, dp(3).toFloat(), dp(3).toFloat()) }
                    }, LinearLayout.LayoutParams(0, dp(3), 1f).apply { marginStart = dp(10) })
                })
                first = false
                return@forEach
            }
            first = false
            list.addView(LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(42); setPadding(dp(12), 0, dp(12), 0)
                foreground = android.util.TypedValue().let { tv -> a.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true); a.getDrawable(tv.resourceId) }
                setOnClickListener { popup.dismiss(); r.run() }
                addView(TextView(a).apply {
                    text = r.glyph ?: ""; typeface = fa; textSize = 14f; gravity = Gravity.CENTER
                    setTextColor(if (r.danger) 0xFFE5534B.toInt() else pal.accent)
                }, LinearLayout.LayoutParams(dp(28), WRAP_CONTENT).apply { marginEnd = dp(6) })
                addView(LinearLayout(a).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(a).apply { text = r.label; textSize = 14.5f; setTextColor(if (r.danger) 0xFFE5534B.toInt() else pal.text); maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                    r.sub?.let { s -> addView(TextView(a).apply { text = s; textSize = 11.5f; setTextColor(pal.muted); maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE }) }
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            })
        }
        scroll = ScrollView(a).apply { addView(list); isVerticalScrollBarEnabled = false }
        wrapped = ScrollCue.wrap(a, scroll, pal.muted)
        box.addView(wrapped)
        if (below != null) addBar()

        // A sheet: the full width of the page, stuck to the bottom edge (above the navigation bar),
        // with rounded top corners, like the app's other menus.
        val r = dp(14).toFloat()
        val sheetW = if (parent.width > 0) parent.width else dm.widthPixels
        // Dropped down from something above (below = its bottom edge): a little space above the buttons, rounded at the bottom.
        // The sheet is already placed above the navigation bar, so it adds no bottom inset of its own (that was the dead space).
        box.setPadding(0, 0, 0, if (below != null) dp(4) else 0)
        // The same solid colour as the navigation bar, so every menu matches it.
        val popBg: Drawable = SheetBg(pal.window, pal.border, dp(1).toFloat(), r, below != null)   // dropped from a bar: flat top, rounded bottom
        popup = PopupWindow(box, sheetW, WRAP_CONTENT, focusable).apply {
            setBackgroundDrawable(popBg)
            animationStyle = R.style.FmMenuAnim
            elevation = dp(12).toFloat()
            // A focusable menu closes on an outside tap. A selection menu (not focusable) stays up while the
            // selection handles are dragged, and closes when the selection clears.
            isOutsideTouchable = focusable
            setOnDismissListener { onDismiss() }
        }
        // Measure, and cap the height so the sheet never covers the whole page.
        box.measure(View.MeasureSpec.makeMeasureSpec(sheetW, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.AT_MOST))
        val maxH = (dm.heightPixels * 0.6).toInt()
        popup.height = min(box.measuredHeight, maxH)
        fullHeight = popup.height
        placeAt = { h -> below ?: (parent.rootView.height - navInset - h) }
        // Floating: open at the touch point (above it when there is no room below), kept on screen.
        if (floating && below == null) {
            val margin = dp(8)
            xLeft = (x - sheetW / 2).coerceIn(margin, (parent.rootView.width - sheetW - margin).coerceAtLeast(margin))
            val bottomLimit = parent.rootView.height - navInset - margin
            placeAt = { h ->
                val under = y + dp(14)
                if (under + h <= bottomLimit) under else (y - dp(14) - h).coerceAtLeast(margin)
            }
        }
        // A height the person chose (grip) carries over: the menu keeps the size it was dragged to.
        if (keepH != null) { userH = keepH; fixedH = true; wrapped.layoutParams = LinearLayout.LayoutParams(-1, 0, 1f); popup.height = keepH }
        Fa.fixIcons(a, box)
        popup.showAtLocation(parent, Gravity.TOP or Gravity.START, xLeft, placeAt(popup.height))
        return popup
    }
}

/**
 * A menu's sheet: a fill with rounded corners and a 1 dp line on its edges. Every edge has its line; the outline is drawn 2 dp higher when the top is open and clipped to the sheet.
 */
internal class SheetBg(private val fill: Int, private val line: Int, private val sw: Float, private val r: Float, private val openTop: Boolean) : Drawable() {
    private val pFill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = fill; style = android.graphics.Paint.Style.FILL }
    private val pLine = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = line; style = android.graphics.Paint.Style.STROKE; strokeWidth = sw }
    override fun draw(c: android.graphics.Canvas) {
        val b = bounds
        val radii = if (openTop) floatArrayOf(0f, 0f, 0f, 0f, r, r, r, r) else floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        c.drawPath(android.graphics.Path().apply { addRoundRect(android.graphics.RectF(b), radii, android.graphics.Path.Direction.CW) }, pFill)
        c.save()
        c.clipRect(b)
        val top = if (openTop) b.top - 2 * sw else b.top.toFloat()
        val rect = android.graphics.RectF(b.left + sw / 2, top + sw / 2, b.right - sw / 2, b.bottom - sw / 2)
        c.drawPath(android.graphics.Path().apply { addRoundRect(rect, radii, android.graphics.Path.Direction.CW) }, pLine)
        c.restore()
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
}

