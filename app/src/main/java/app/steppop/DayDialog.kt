package app.steppop

import android.app.Dialog
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.ScrollView
import kotlin.math.max

/** Details for one day: steps, hourly chart, best combo and that day's food photos. */
class DayDialog(private val act: MainActivity, private val day: Long) {
    private val dialog = Dialog(act)
    private val body = LinearLayout(act)

    init {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        body.orientation = LinearLayout.VERTICAL
        body.setPadding(act.dp(20), act.dp(20), act.dp(20), act.dp(16))
        val scroll = ScrollView(act)
        scroll.addView(body)
        dialog.setContentView(scroll)
        dialog.window?.setBackgroundDrawable(rounded(C.CARD, act.dpf(24)))
        dialog.setOnDismissListener { act.onDayDialogClosed(this) }
        build()
    }

    fun show() {
        dialog.show()
        dialog.window?.setLayout(
            (act.resources.displayMetrics.widthPixels * 0.94f).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    fun dismiss() {
        dialog.dismiss()
    }

    fun refresh() {
        body.removeAllViews()
        build()
    }

    private fun spaced(top: Int): LinearLayout.LayoutParams {
        val lp = LinearLayout.LayoutParams(match(), wrap())
        lp.topMargin = act.dp(top)
        return lp
    }

    private fun build() {
        val prefs = Prefs(act)
        val db = Db.get(act)
        val today = Days.today()
        val isLiveToday = day == today && Live.running && Live.day == today
        val row = db.day(day)
        val goal = if (row != null && row.goal > 0) row.goal else prefs.goal
        val steps = if (isLiveToday) Live.total else row?.steps ?: 0
        val bestCombo = max(row?.bestCombo ?: 0, if (isLiveToday) Live.bestComboToday else 0)
        val hit = steps > 0 && steps >= goal

        body.addView(act.label(Days.long(day), 18f, C.TEXT, true))
        val pct = steps * 100L / max(goal, 1)
        body.addView(
            act.label("${Days.num(steps)} steps · $pct% of ${Days.num(goal)}", 16f, if (hit) C.GREEN else C.TEXT, true),
            spaced(10)
        )
        val bar = HBarView(act)
        bar.fraction = steps / max(goal, 1).toFloat()
        body.addView(bar, spaced(8))
        val extra = StringBuilder(Days.km(steps, prefs.strideCm))
        if (bestCombo > 0) extra.append(" · best combo x").append(bestCombo)
        if (hit) extra.append(if (steps >= goal * 1.5) " · 150%+ 🏆" else " · goal reached ✓")
        body.addView(act.label(extra.toString(), 13f, C.SUB), spaced(6))

        val h = db.hours(day)
        if (isLiveToday) {
            for (i in 0 until 24) h[i] += Live.pendingHours[i]
            h[Days.hourNow()] += Live.liveExtra
        }
        if (h.sum() > 0) {
            body.addView(act.label("By hour", 14f, C.TEXT, true), spaced(16))
            val chart = BarChartView(act)
            chart.heightDp = 100
            chart.baseColor = C.TEAL.alpha(0.5f)
            chart.bars = (0 until 24).map { BarChartView.Bar(h[it], if (it % 6 == 0) it.toString() else "", 0, it.toLong()) }
            body.addView(chart, spaced(6))
        }

        val route = act.routeSummary(day)
        if (route != null) {
            body.addView(act.label("Route", 14f, C.TEXT, true), spaced(16))
            body.addView(act.label(route, 13f, C.SUB), spaced(4))
            body.addView(act.pill("🗺️  Show on map", C.TEAL, C.BG) { act.openMap(day) }, spaced(8))
        }

        body.addView(act.label("Food", 14f, C.TEXT, true), spaced(16))
        val photos = db.photos(day)
        if (photos.isEmpty()) {
            body.addView(act.label("No food photos for this day.", 13f, C.SUB), spaced(4))
        } else {
            val grid = LinearLayout(act)
            grid.orientation = LinearLayout.VERTICAL
            act.grid(grid, photos.map { p -> act.photoTile(p, Days.time(p.ts)) { act.openViewer(p) } })
            body.addView(grid, spaced(8))
        }

        body.addView(
            act.hrow(
                act.pill("📷  Camera", C.GREEN, C.BG) { act.addPhoto(day, true) },
                act.pill("🖼️  Gallery") { act.addPhoto(day, false) },
            ),
            spaced(14)
        )
        body.addView(act.pill("Close") { dismiss() }, spaced(10))
    }
}
