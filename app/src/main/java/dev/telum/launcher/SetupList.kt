package dev.telum.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs

/** Calls [step] once a frame until it says that everything rests. */
class Ticker(private val view: View, private val step: (Float) -> Boolean) : Runnable {
    private var running = false
    private var last = 0L

    fun kick() {
        if (running || !view.isAttachedToWindow) return
        running = true
        view.postOnAnimation(this)
    }

    fun stop() {
        view.removeCallbacks(this)
        running = false
        last = 0L
    }

    override fun run() {
        val now = SystemClock.uptimeMillis()
        val dt = if (last == 0L) 0.016f else ((now - last) / 1000f).coerceIn(0f, 0.064f)
        running = step(dt)
        last = if (running) now else 0L
        if (running) view.postOnAnimation(this)
    }
}

/** One row of a setup page. [spoken] is for screen readers: the row, its value and what OK does. */
class SetupRow(
    val key: String,
    val label: String,
    val spoken: String,
    val value: String = "",
    val glyph: String? = null,
    /** A tick or an empty ring before the label. */
    val ticked: Boolean? = null,
    /** Two colours of a style, shown before the label. */
    val swatch: IntArray? = null,
    /** Puts a tick on the swatch. */
    val chosen: Boolean = false,
    /** A switch in place of a value. */
    val on: Boolean? = null,
    /** For a value that is something to do: it stands out, then turns mint once done. */
    val done: Boolean? = null,
    val child: Boolean = false,
    val large: Boolean = false,
    /** Left and Right change the value too. */
    val steps: Boolean = false,
    val hold: (() -> Unit)? = null,
    /** 0 for OK, 1 for Right, -1 for Left. */
    val press: (Int) -> Unit,
)

/**
 * The list on every setup page. Rows are native views, so focus, touch and screen readers work.
 * One white pill glides to the highlighted row, as in Control centre, and rows slide to new places.
 */
@SuppressLint("ViewConstructor") // Created by OnboardingView, never from XML.
class SetupList(
    context: Context,
    private val font: String,
    private val full: Boolean,
    /** Height to leave for what follows the list. */
    private val reserve: Int,
    private val onFocus: (String) -> Unit,
) : ScrollView(context) {
    private val density = resources.displayMetrics.density
    private fun dp(value: Int) = (value * density + .5f).toInt()

    private var rows = emptyList<SetupRow>()
    private val views = hashMapOf<String, RowView>()
    private val body = Body(context)
    private val pillY = Spring(0f, 600f, 0.88f)
    private val pillH = Spring(0f, 600f, 1f)
    private val pillShow = Spring(0f, 500f, 1f)
    private val lift = Spring(0f, 400f, 0.7f)
    private val scroll = Spring(0f, 260f, 1f)
    private val ticker = Ticker(this, ::step)

    /** The row picked up to be moved. */
    var lifted: String? = null
        set(value) { field = value; lift.target = if (value == null) 0f else 1f; ticker.kick() }

    /** The row that has the highlight, or had it last. */
    var current: String? = null
        private set

    init {
        isFocusable = false
        isVerticalScrollBarEnabled = false
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(dp(36))
        clipToPadding = false
        clipChildren = false
        overScrollMode = OVER_SCROLL_NEVER
        addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    /** As tall as its rows, up to the space above [reserve]. */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val room = (MeasureSpec.getSize(heightMeasureSpec) - reserve).coerceAtLeast(0)
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(room, MeasureSpec.AT_MOST))
    }

    // The list scrolls itself in step with the pill; the default jump would leave the pill behind.
    override fun computeScrollDeltaToGetChildRectOnScreen(rect: Rect): Int = 0

    fun show(next: List<SetupRow>) {
        val first = rows.isEmpty()
        rows = next
        val keys = next.mapTo(HashSet()) { it.key }
        views.keys.filter { it !in keys }.forEach { body.removeView(views.remove(it)) }
        for (row in next) {
            val view = views.getOrPut(row.key) {
                RowView(context).also { it.fresh = !first; body.addView(it) }
            }
            view.bind(row)
        }
        body.requestLayout()
        ticker.kick()
    }

    fun focusRow(key: String?): Boolean = views[key]?.requestFocus() == true

    fun focusEdge(last: Boolean) = focusRow((if (last) rows.lastOrNull() else rows.firstOrNull())?.key)

    /** Moves the highlight one row. False at either end. */
    fun advance(delta: Int): Boolean {
        val index = rows.indexOfFirst { it.key == current }
        return focusRow(rows.getOrNull(index + delta)?.key)
    }

    /** Left and Right on a row with a value. */
    fun change(delta: Int) { rows.firstOrNull { it.key == current && it.steps }?.press?.invoke(delta) }

    val hasRowFocus: Boolean get() = views[current]?.isFocused == true

    /** Puts a rebuilt list back where the old one was. */
    fun restore(from: SetupList) {
        val y = from.scrollY.toFloat()
        scroll.snap(y)
        pillY.snap(from.pillY.value)
        pillH.snap(from.pillH.value)
        pillShow.snap(1f)
        post { scrollTo(0, y.toInt()) }
    }

    override fun onDetachedFromWindow() {
        ticker.stop()
        super.onDetachedFromWindow()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ticker.kick()
    }

    private fun aim() {
        val row = views[current] ?: return
        pillY.target = row.top.toFloat()
        pillH.target = row.height.toFloat()
        // Without a pill on screen, it appears in place.
        if (pillShow.value < .05f || pillH.value == 0f) { pillY.snap(pillY.target); pillH.snap(pillH.target) }
        val max = (body.height - height).coerceAtLeast(0).toFloat()
        val margin = row.height * .95f
        val at = scroll.target
        val y = if (row.top - margin < at) row.top - margin else if (row.bottom + margin > at + height) row.bottom + margin - height else at
        scroll.target = y.coerceIn(0f, max)
        if (!isLaidOut) scroll.snap(scroll.target)
    }

    private fun step(dt: Float): Boolean {
        var moving = false
        for (s in arrayOf(pillY, pillH, pillShow, lift, scroll)) moving = s.step(dt) or moving
        for (view in views.values) moving = view.step(dt) or moving
        if (scrollY != scroll.value.toInt()) scrollTo(0, scroll.value.toInt())
        body.invalidate()
        return moving
    }

    /** The panel lets the pill's shadow and the buttons grow past their edges, so the list keeps its own rows in. */
    override fun draw(canvas: Canvas) {
        canvas.save()
        canvas.clipRect(-dp(8), scrollY, width + dp(8), scrollY + height)
        super.draw(canvas)
        canvas.restore()
    }

    override fun getTopFadingEdgeStrength(): Float = (scrollY / verticalFadingEdgeLength.toFloat()).coerceIn(0f, 1f)

    override fun getBottomFadingEdgeStrength(): Float =
        ((body.height - height - scrollY) / verticalFadingEdgeLength.toFloat()).coerceIn(0f, 1f)

    private inner class Body(context: Context) : ViewGroup(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val pill = RectF()

        init { clipChildren = false; setWillNotDraw(false) }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            var h = 0
            for (row in rows) {
                val rowH = dp(if (row.large) 60 else 46)
                views.getValue(row.key).measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(rowH, MeasureSpec.EXACTLY))
                h += rowH
            }
            setMeasuredDimension(w, h)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            var y = 0
            for (row in rows) {
                val view = views.getValue(row.key)
                if (view.placed && view.top != y) view.slide.value += view.top - y
                view.placed = true
                view.layout(0, y, r - l, y + view.measuredHeight)
                y += view.measuredHeight
            }
            aim()
            for (view in views.values) view.step(0f)
            ticker.kick()
        }

        override fun onDraw(canvas: Canvas) {
            val show = pillShow.value.coerceIn(0f, 1f)
            if (show < .01f) return
            val grow = dp(3) * lift.value
            pill.set(-grow, pillY.value - grow, width + grow, pillY.value + pillH.value + grow)
            paint.color = withAlpha(Color.BLACK, .22f * show * lift.value.coerceIn(0f, 1f))
            canvas.drawRoundRect(pill.left + grow, pill.top + 3 * grow, pill.right - grow, pill.bottom + 2 * grow, dp(14).toFloat(), dp(14).toFloat(), paint)
            // Mint while it holds an app.
            paint.color = withAlpha(lerpColor(Color.WHITE, MINT, lift.value.coerceIn(0f, 1f)), show)
            canvas.drawRoundRect(pill, dp(13).toFloat(), dp(13).toFloat(), paint)
        }
    }

    private inner class RowView(context: Context) : LinearLayout(context) {
        private lateinit var row: SetupRow
        val slide = Spring(0f, 600f, 0.88f)
        private val appear = Spring(1f, 300f, 1f)
        var placed = false
        /** Fades in: the row joined a list already on screen. */
        var fresh = false
            set(value) { field = value; if (value) { appear.snap(0f); appear.target = 1f } }
        private val icon = Icon(context)
        private val name = text(700)
        private val value = text(600).apply { gravity = Gravity.END; ellipsize = TextUtils.TruncateAt.END }
        private val switch = Switch(context)
        private var tinted = -1f

        private fun text(weight: Int) = TextView(context).apply {
            typeface = Fonts.face(context.assets, font, weight)
            includeFontPadding = false
            maxLines = 1
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        init {
            id = generateViewId()
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            isClickable = true
            defaultFocusHighlightEnabled = false
            addView(icon)
            name.ellipsize = TextUtils.TruncateAt.END
            addView(name, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(value, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = dp(10) })
            addView(switch, LayoutParams(dp(34), dp(20)))
            setOnClickListener { row.press(0) }
            setOnFocusChangeListener { _, focused ->
                if (focused) current = row.key
                pillShow.target = if (views.values.any { it.isFocused }) 1f else 0f
                bindValue()
                aim()
                ticker.kick()
                if (focused) onFocus(row.key)
            }
            accessibilityDelegate = object : AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    val state = row.ticked ?: row.on
                    info.className = if (row.on != null) "android.widget.Switch" else if (state != null) "android.widget.CheckBox" else "android.widget.Button"
                    info.isCheckable = state != null
                    info.isChecked = state == true
                }
            }
        }

        fun bind(next: SetupRow) {
            row = next
            contentDescription = next.spoken
            setPadding(dp(if (next.child) 50 else 14), 0, dp(14), 0)
            name.text = next.label
            name.textSize = if (next.large) 22f else if (next.ticked != null) 19f else if (next.child) 15f else 16f
            value.textSize = 14f
            value.maxWidth = dp(150)
            bindValue()
            switch.visibility = if (next.on == null) GONE else VISIBLE
            switch.set(next.on == true, placed)
            val shown = next.glyph != null || next.ticked != null || next.swatch != null
            icon.visibility = if (shown) VISIBLE else GONE
            icon.layoutParams = LayoutParams(dp(if (next.large) 30 else 24), dp(if (next.large) 30 else 24)).apply { marginEnd = dp(if (next.large) 16 else 12) }
            icon.bind(next)
            if (next.hold != null) setOnLongClickListener { row.hold?.invoke(); true } else { setOnLongClickListener(null); isLongClickable = false }
            tinted = -1f
            tint()
        }

        private fun bindValue() {
            value.text = if (row.steps && isFocused && row.value.isNotEmpty()) "‹ ${row.value} ›" else row.value
            value.visibility = if (row.value.isEmpty()) GONE else VISIBLE
        }

        /** Dark on the pill, light off it, and between while it glides past. */
        private fun tint() {
            val near = if (height == 0) 0f else (1f - abs(pillY.value - (top + slide.value)) / height).coerceIn(0f, 1f) * pillShow.value.coerceIn(0f, 1f)
            if (near == tinted) return
            tinted = near
            val dim = row.ticked == false
            name.setTextColor(lerpColor(withAlpha(Color.WHITE, if (dim) .5f else 1f), withAlpha(DARK, if (dim) .62f else 1f), near))
            value.setTextColor(when (row.done) {
                null -> lerpColor(withAlpha(Color.WHITE, .6f), withAlpha(DARK, .66f), near)
                false -> lerpColor(Color.WHITE, DARK, near)
                true -> lerpColor(MINT, MINT_DARK, near)
            })
            icon.tint(near)
            switch.tint(near)
        }

        fun step(dt: Float): Boolean {
            val moving = slide.step(dt) or appear.step(dt) or switch.step(dt)
            translationY = slide.value
            alpha = appear.value.coerceIn(0f, 1f)
            val s = if (row.key == lifted) 1f + .015f * lift.value else 1f
            scaleX = s
            scaleY = s
            translationZ = if (row.key == lifted) 1f else 0f
            tint()
            return moving
        }
    }

    private inner class Icon(context: Context) : View(context) {
        private var row: SetupRow? = null
        private var near = 0f
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val tick = context.getDrawable(R.drawable.symbol_check_circle)!!.mutate()
        private val ring = context.getDrawable(R.drawable.symbol_circle)!!.mutate()

        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

        fun bind(next: SetupRow) { row = next; invalidate() }
        fun tint(value: Float) { near = value; invalidate() }

        override fun onDraw(canvas: Canvas) {
            val r = row ?: return
            val w = width.toFloat()
            r.swatch?.let {
                paint.color = Color.WHITE
                paint.shader = LinearGradient(0f, 0f, w, w, it, null, Shader.TileMode.CLAMP)
                canvas.drawCircle(w / 2f, w / 2f, w / 2f - density, paint)
                paint.shader = null
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1.5f * density
                paint.color = lerpColor(0x59FFFFFF, 0x33000000, near)
                canvas.drawCircle(w / 2f, w / 2f, w / 2f - density, paint)
                paint.style = Paint.Style.FILL
                if (r.chosen) Glyphs.draw(canvas, "check", w / 2f, w / 2f, w * .62f, Color.WHITE)
            }
            r.ticked?.let { on ->
                val mark = if (on) tick else ring
                mark.setTint(if (on) lerpColor(MINT, MINT_DARK, near) else lerpColor(0x73FFFFFF, 0x73000000, near))
                mark.setBounds(0, 0, width, height)
                mark.draw(canvas)
            }
            r.glyph?.let { Glyphs.draw(canvas, it, w / 2f, w / 2f, w * .82f, lerpColor(withAlpha(Color.WHITE, .86f), DARK, near)) }
        }
    }

    private inner class Switch(context: Context) : View(context) {
        private val at = Spring(0f, 500f, 0.85f)
        private var near = 0f
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

        fun set(on: Boolean, animate: Boolean) {
            at.target = if (on) 1f else 0f
            if (!animate || !full) at.snap(at.target)
            invalidate()
        }
        fun tint(value: Float) { near = value; invalidate() }
        fun step(dt: Float): Boolean = at.step(dt).also { if (it) invalidate() }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val on = at.value.coerceIn(0f, 1f)
            paint.color = lerpColor(lerpColor(0x47FFFFFF, 0x66000000, near), lerpColor(MINT, MINT_DARK, near), on)
            canvas.drawRoundRect(0f, 0f, w, h, h / 2f, h / 2f, paint)
            paint.color = lerpColor(Color.WHITE, lerpColor(DARK, Color.WHITE, near), on)
            canvas.drawCircle(h / 2f + (w - h) * at.value, h / 2f, h / 2f - 2.5f * density, paint)
        }
    }

    companion object {
        val MINT = Color.rgb(164, 228, 211)
        /** The same mint, dark enough for the white pill. */
        val MINT_DARK = Color.rgb(16, 122, 98)
        val DARK = 0xFF14161B.toInt()
    }
}
