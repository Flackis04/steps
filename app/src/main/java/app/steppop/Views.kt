package app.steppop

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.max
import kotlin.math.min

/** Big animated progress ring with the step count, percentage and live combo. */
class ProgressRingView(context: Context) : View(context) {
    private var goal = 1
    private var shown = 0f
    private var target = 0
    private var pulse = 0f
    var combo = 0
        set(v) { field = v; invalidate() }

    private var anim: ValueAnimator? = null
    private var pulseAnim: ValueAnimator? = null
    private val rect = RectF()
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = C.TRACK }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val lap = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = C.GOLD }
    private val big = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.TEXT; textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.SUB; textAlign = Paint.Align.CENTER }
    private val accent = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }

    fun setSteps(steps: Int, goal: Int, animate: Boolean) {
        this.goal = goal.coerceAtLeast(1)
        if (steps == target && anim?.isRunning != true && shown.toInt() == steps) { invalidate(); return }
        target = steps
        anim?.cancel()
        if (!animate) {
            shown = steps.toFloat(); invalidate(); return
        }
        val from = shown
        val a = ValueAnimator.ofFloat(from, steps.toFloat())
        a.duration = if (kotlin.math.abs(steps - from) > 200) 900L else 300L
        a.interpolator = DecelerateInterpolator()
        a.addUpdateListener { shown = it.animatedValue as Float; invalidate() }
        a.start()
        anim = a
    }

    /** A small "thump" of the ring on every step. */
    fun pulse() {
        pulseAnim?.cancel()
        val a = ValueAnimator.ofFloat(1f, 0f)
        a.duration = 260L
        a.addUpdateListener { pulse = it.animatedValue as Float; invalidate() }
        a.start()
        pulseAnim = a
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val s = min(w, context.dp(270))
        setMeasuredDimension(w, s)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val g = SweepGradient(w / 2f, h / 2f, intArrayOf(C.TEAL, C.GREEN, C.TEAL), null)
        val m = Matrix()
        m.setRotate(-90f, w / 2f, h / 2f)
        g.setLocalMatrix(m)
        arc.shader = g
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val baseStroke = context.dpf(18)
        val stroke = baseStroke * (1f + 0.18f * pulse)
        val r = min(width, height) / 2f - baseStroke
        rect.set(cx - r, cy - r, cx + r, cy + r)
        track.strokeWidth = baseStroke
        arc.strokeWidth = stroke
        lap.strokeWidth = stroke
        canvas.drawArc(rect, 0f, 360f, false, track)

        val frac = shown / goal
        if (frac > 0.002f) canvas.drawArc(rect, -90f, 360f * min(frac, 1f), false, arc)
        if (frac > 1f) canvas.drawArc(rect, -90f, 360f * min(frac - 1f, 1f), false, lap)

        big.textSize = context.dpf(46)
        canvas.drawText(Days.num(shown.toInt()), cx, cy + context.dpf(6), big)
        small.textSize = context.dpf(14)
        canvas.drawText("of ${Days.num(goal)} steps", cx, cy + context.dpf(30), small)
        val pct = (shown * 100 / goal).toInt()
        accent.textSize = context.dpf(15)
        accent.color = if (pct >= 100) C.GOLD else C.GREEN
        canvas.drawText(if (pct >= 100) "$pct% 🎉" else "$pct%", cx, cy - context.dpf(44), accent)
        if (combo >= 5) {
            accent.color = C.PINK
            accent.textSize = context.dpf(15 + min(combo, 500) / 100f * 2f)
            canvas.drawText("COMBO x$combo", cx, cy + context.dpf(58), accent)
        }
    }
}

/** Simple bar chart with optional goal line. Tap a bar to open that day. */
class BarChartView(context: Context) : View(context) {
    class Bar(val value: Int, val label: String, val target: Int, val key: Long, val highlight: Boolean = false)

    var bars: List<Bar> = emptyList()
        set(v) { field = v; invalidate() }
    var goalLine = 0
    var showValues = false
    var baseColor = C.BAR
    var heightDp = 130
    var onBarTap: ((Long) -> Unit)? = null

    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val goalPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = C.GOLD.alpha(0.7f)
        pathEffect = DashPathEffect(floatArrayOf(context.dpf(5), context.dpf(4)), 0f)
        strokeWidth = context.dpf(1.5f)
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.SUB; textAlign = Paint.Align.CENTER }
    private val value = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.TEXT; textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }
    private val r = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), context.dp(heightDp))
    }

    override fun onDraw(canvas: Canvas) {
        if (bars.isEmpty()) return
        val top = context.dpf(18)
        val bottom = height - context.dpf(20)
        val maxV = max(1, max(bars.maxOf { it.value }, goalLine)) * 1.08f
        val slot = width.toFloat() / bars.size
        val bw = slot * 0.62f
        text.textSize = context.dpf(10)
        value.textSize = context.dpf(10)
        val maxIdx = bars.indices.maxByOrNull { bars[it].value } ?: -1
        bars.forEachIndexed { i, b ->
            val x0 = i * slot + (slot - bw) / 2f
            val h = (bottom - top) * b.value / maxV
            val hit = b.target > 0 && b.value >= b.target
            bar.color = when {
                hit && b.value >= b.target * 1.5f -> C.GOLD
                hit -> C.GREEN
                b.highlight -> C.TEAL
                else -> baseColor
            }
            if (b.value > 0) {
                r.set(x0, bottom - max(h, context.dpf(3)), x0 + bw, bottom)
                val rad = min(bw / 2f, context.dpf(5))
                canvas.drawRoundRect(r, rad, rad, bar)
            } else {
                bar.color = C.TRACK
                r.set(x0, bottom - context.dpf(2), x0 + bw, bottom)
                canvas.drawRect(r, bar)
            }
            if (b.label.isNotEmpty()) canvas.drawText(b.label, x0 + bw / 2f, height - context.dpf(5), text)
            if (b.value > 0 && (showValues || b.highlight || i == maxIdx)) {
                canvas.drawText(Days.k(b.value), x0 + bw / 2f, bottom - max(h, context.dpf(3)) - context.dpf(4), value)
            }
        }
        if (goalLine > 0) {
            val y = bottom - (bottom - top) * goalLine / maxV
            canvas.drawLine(0f, y, width.toFloat(), y, goalPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val cb = onBarTap ?: return false
        if (event.action == MotionEvent.ACTION_UP && bars.isNotEmpty()) {
            val i = (event.x / (width.toFloat() / bars.size)).toInt().coerceIn(0, bars.size - 1)
            performClick()
            cb(bars[i].key)
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()
}

/** GitHub-style calendar heatmap: one column per week, one row per weekday. */
class HeatmapView(context: Context) : View(context) {
    var weeks = 26
    private var steps: Map<Long, DayRow> = emptyMap()
    private var photoDays: Set<Long> = emptySet()
    private var goal = 10000
    private var today = 0L
    private var start = 0L
    var onDayTap: ((Long) -> Unit)? = null

    private val cell = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = C.TEXT }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.SUB }
    private val r = RectF()
    private val left get() = context.dpf(22)
    private val top get() = context.dpf(16)
    private val legendH get() = context.dpf(26)

    fun setData(rows: Map<Long, DayRow>, photoDays: Set<Long>, goal: Int, today: Long) {
        this.steps = rows
        this.photoDays = photoDays
        this.goal = goal
        this.today = today
        this.start = Days.monday(today) - 7L * (weeks - 1)
        requestLayout()
        invalidate()
    }

    private fun cellSize(w: Int): Float = (w - left) / weeks

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, (top + cellSize(w) * 7 + legendH).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val cs = cellSize(width)
        val gap = max(1.5f, cs * 0.14f)
        val rad = cs * 0.22f
        text.textSize = context.dpf(10)
        outline.strokeWidth = context.dpf(1.5f)

        var lastLabelX = -1000f
        var lastMonth = -1
        for (w in 0 until weeks) {
            val first = start + 7L * w
            val month = Days.date(first).monthValue
            val x = left + w * cs
            if (month != lastMonth && x - lastLabelX > context.dpf(26)) {
                canvas.drawText(Days.month(first), x, top - context.dpf(5), text)
                lastLabelX = x
            }
            lastMonth = month
        }
        val dayNames = arrayOf("M", "", "W", "", "F", "", "")
        for (d in 0 until 7) {
            if (dayNames[d].isEmpty()) continue
            canvas.drawText(dayNames[d], 0f, top + d * cs + cs * 0.72f, text)
        }
        for (w in 0 until weeks) for (d in 0 until 7) {
            val day = start + 7L * w + d
            if (day > today) continue
            val row = steps[day]
            val g = if (row != null && row.goal > 0) row.goal else goal
            cell.color = C.heat(row?.steps ?: 0, g)
            val x = left + w * cs
            val y = top + d * cs
            r.set(x, y, x + cs - gap, y + cs - gap)
            canvas.drawRoundRect(r, rad, rad, cell)
            if (day == today) canvas.drawRoundRect(r, rad, rad, outline)
            if (day in photoDays) canvas.drawCircle(r.right - cs * 0.22f, r.top + cs * 0.22f, cs * 0.11f, dot)
        }
        // Legend
        val ly = top + 7 * cs + context.dpf(8)
        val ls = context.dpf(10)
        var x = left
        canvas.drawText("Less", x, ly + ls * 0.9f, text)
        x += context.dpf(30)
        for (ratio in floatArrayOf(0f, 0.1f, 0.3f, 0.6f, 0.8f, 1f, 1.6f)) {
            cell.color = C.heat((ratio * 1000).toInt(), 1000)
            r.set(x, ly, x + ls, ly + ls)
            canvas.drawRoundRect(r, ls * 0.25f, ls * 0.25f, cell)
            x += ls + context.dpf(3)
        }
        canvas.drawText("More    • = food", x + context.dpf(4), ly + ls * 0.9f, text)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val cb = onDayTap ?: return false
        if (event.action == MotionEvent.ACTION_UP) {
            val cs = cellSize(width)
            val w = ((event.x - left) / cs).toInt()
            val d = ((event.y - top) / cs).toInt()
            if (w in 0 until weeks && d in 0..6) {
                val day = start + 7L * w + d
                if (day <= today) {
                    performClick()
                    cb(day)
                }
            }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()
}

/** Thin horizontal progress bar. */
class HBarView(context: Context) : View(context) {
    var fraction = 0f
        set(v) { field = v; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), context.dp(10))
    }

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        p.color = C.TRACK
        r.set(0f, 0f, width.toFloat(), h)
        canvas.drawRoundRect(r, h / 2, h / 2, p)
        val f = fraction.coerceIn(0f, 1f)
        if (f > 0f) {
            p.color = if (fraction >= 1f) C.GREEN else C.TEAL
            r.set(0f, 0f, max(h, width * f), h)
            canvas.drawRoundRect(r, h / 2, h / 2, p)
        }
    }
}
