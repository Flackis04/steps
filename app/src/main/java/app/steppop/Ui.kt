package app.steppop

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** Colours. */
object C {
    const val BG = 0xFF0D0F14.toInt()
    const val CARD = 0xFF161920.toInt()
    const val CARD2 = 0xFF1F232D.toInt()
    const val TEXT = 0xFFF4F6FA.toInt()
    const val SUB = 0xFF8C95A8.toInt()
    const val GREEN = 0xFF5CFF8F.toInt()
    const val TEAL = 0xFF22D3EE.toInt()
    const val GOLD = 0xFFFFC53D.toInt()
    const val PINK = 0xFFFF5C8A.toInt()
    const val TRACK = 0xFF262B36.toInt()
    const val BAR = 0xFF3A4356.toInt()
    const val EMPTY = 0xFF1D2129.toInt()

    /** Heatmap colour by share of the goal reached. */
    fun heat(steps: Int, goal: Int): Int {
        if (steps <= 0) return EMPTY
        val r = steps.toFloat() / goal.coerceAtLeast(1)
        return when {
            r >= 1.5f -> GOLD
            r >= 1f -> GREEN
            r >= 0.75f -> 0xFF2E9E5C.toInt()
            r >= 0.5f -> 0xFF22703F.toInt()
            r >= 0.25f -> 0xFF1D4A30.toInt()
            else -> 0xFF1B3326.toInt()
        }
    }
}

fun Context.dp(v: Number): Int = (v.toFloat() * resources.displayMetrics.density + 0.5f).toInt()
fun Context.dpf(v: Number): Float = v.toFloat() * resources.displayMetrics.density

fun rounded(color: Int, radius: Float): GradientDrawable {
    val g = GradientDrawable()
    g.setColor(color)
    g.cornerRadius = radius
    return g
}

fun Context.label(text: String, sp: Float, color: Int = C.TEXT, bold: Boolean = false): TextView {
    val t = TextView(this)
    t.text = text
    t.textSize = sp
    t.setTextColor(color)
    if (bold) t.typeface = Typeface.create("sans-serif", Typeface.BOLD)
    return t
}

fun Context.card(): LinearLayout {
    val l = LinearLayout(this)
    l.orientation = LinearLayout.VERTICAL
    l.background = rounded(C.CARD, dpf(22))
    l.setPadding(dp(16), dp(16), dp(16), dp(16))
    val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    lp.topMargin = dp(12)
    l.layoutParams = lp
    return l
}

fun Context.cardTitle(text: String, hint: String? = null): View {
    val row = LinearLayout(this)
    row.orientation = LinearLayout.HORIZONTAL
    row.gravity = Gravity.CENTER_VERTICAL
    val t = label(text, 16f, C.TEXT, true)
    row.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    if (hint != null) row.addView(label(hint, 12f, C.SUB))
    row.setPadding(0, 0, 0, dp(10))
    return row
}

/** Rounded pill button. */
fun Context.pill(text: String, bg: Int = C.CARD2, fg: Int = C.TEXT, onClick: (View) -> Unit): TextView {
    val t = label(text, 14f, fg, true)
    t.gravity = Gravity.CENTER
    t.background = rounded(bg, dpf(50))
    t.setPadding(dp(16), dp(10), dp(16), dp(10))
    t.isClickable = true
    t.setOnClickListener { onClick(it) }
    return t
}

fun wrap(): Int = ViewGroup.LayoutParams.WRAP_CONTENT
fun match(): Int = ViewGroup.LayoutParams.MATCH_PARENT

fun Context.hrow(vararg views: View, spacing: Int = dp(8), weights: Boolean = true): LinearLayout {
    val row = LinearLayout(this)
    row.orientation = LinearLayout.HORIZONTAL
    row.gravity = Gravity.CENTER_VERTICAL
    views.forEachIndexed { i, v ->
        val lp = if (weights) LinearLayout.LayoutParams(0, wrap(), 1f) else LinearLayout.LayoutParams(wrap(), wrap())
        if (i > 0) lp.leftMargin = spacing
        row.addView(v, lp)
    }
    return row
}

/** A FrameLayout that is always square (used for photo tiles). */
class SquareFrame(context: Context) : FrameLayout(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, widthMeasureSpec)
    }
}

/** Small stat tile: big value + caption. */
class StatTile(context: Context, caption: String, accent: Int) : LinearLayout(context) {
    val value: TextView = context.label("–", 20f, accent, true)

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        background = rounded(C.CARD2, context.dpf(16))
        setPadding(context.dp(6), context.dp(12), context.dp(6), context.dp(12))
        value.gravity = Gravity.CENTER
        addView(value)
        val c = context.label(caption, 11f, C.SUB)
        c.gravity = Gravity.CENTER
        addView(c)
    }
}

fun Int.alpha(a: Float): Int = Color.argb((a * 255).toInt(), Color.red(this), Color.green(this), Color.blue(this))
