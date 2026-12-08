package app.steppop

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.FileInputStream
import java.io.InputStream
import kotlin.math.max
import kotlin.math.min

class MainActivity : Activity() {
    companion object {
        private const val REQ_PERMS = 1
        private const val REQ_CAMERA = 2
        private const val REQ_GALLERY = 3
    }

    private lateinit var prefs: Prefs
    private lateinit var db: Db
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var content: LinearLayout
    private lateinit var dateLabel: TextView
    private lateinit var alerts: LinearLayout
    private lateinit var ring: ProgressRingView
    private lateinit var todayLine: TextView
    private lateinit var comboLine: TextView
    private lateinit var infoLine: TextView
    private lateinit var tStreak: StatTile
    private lateinit var tBest: StatTile
    private lateinit var tRate: StatTile
    private lateinit var tAvg: StatTile
    private lateinit var foodToday: LinearLayout
    private lateinit var foodEmpty: TextView
    private lateinit var heatmap: HeatmapView
    private lateinit var heatCaption: TextView
    private lateinit var weekChart: BarChartView
    private lateinit var hourChart: BarChartView
    private lateinit var monthChart: BarChartView
    private lateinit var foodWall: LinearLayout
    private lateinit var routeLine: TextView

    private var dayDialog: DayDialog? = null
    private var pendingPhotoDay = -1L
    private var lastLiveTotal = -1
    private var lastChartRefresh = 0L

    private val liveListener = Runnable { onLive() }

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        db = Db.get(this)
        Sounds.init(this)
        pendingPhotoDay = savedInstanceState?.getLong("photo_day", -1L) ?: -1L
        setupWindow()
        buildUi()
        requestNeededPermissions()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong("photo_day", pendingPhotoDay)
    }

    override fun onResume() {
        super.onResume()
        Live.addListener(liveListener)
        if (prefs.trackingOn && StepService.hasPermission(this) && StepService.instance == null) {
            StepService.start(this)
        }
        refreshAll()
    }

    override fun onPause() {
        super.onPause()
        Live.removeListener(liveListener)
    }

    private fun setupWindow() {
        val w = window
        w.statusBarColor = Color.TRANSPARENT
        w.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false)
        } else {
            w.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
    }

    // ---------------------------------------------------------------- layout

    private fun topMargin(v: Int): LinearLayout.LayoutParams {
        val lp = LinearLayout.LayoutParams(match(), wrap())
        lp.topMargin = v
        return lp
    }

    private fun buildUi() {
        val root = FrameLayout(this)
        root.setBackgroundColor(C.BG)
        val scroll = ScrollView(this)
        content = LinearLayout(this)
        content.orientation = LinearLayout.VERTICAL
        val pad = dp(16)
        content.setPadding(pad, pad, pad, pad)
        scroll.addView(content, FrameLayout.LayoutParams(match(), wrap()))
        root.addView(scroll, FrameLayout.LayoutParams(match(), match()))
        root.setOnApplyWindowInsetsListener { _, insets ->
            val top: Int
            val bottom: Int
            if (Build.VERSION.SDK_INT >= 30) {
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                top = i.top
                bottom = i.bottom
            } else {
                top = insets.systemWindowInsetTop
                bottom = insets.systemWindowInsetBottom
            }
            content.setPadding(pad, top + dp(8), pad, bottom + dp(24))
            insets
        }
        setContentView(root)

        // Header
        val titleCol = LinearLayout(this)
        titleCol.orientation = LinearLayout.VERTICAL
        titleCol.addView(label("StepPop", 26f, C.TEXT, true))
        dateLabel = label("", 13f, C.SUB)
        titleCol.addView(dateLabel)
        val gear = label("⚙️", 24f)
        gear.setPadding(dp(14), dp(8), dp(4), dp(8))
        gear.setOnClickListener { SettingsDialog(this).show() }
        val header = LinearLayout(this)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        header.addView(titleCol, LinearLayout.LayoutParams(0, wrap(), 1f))
        header.addView(gear)
        content.addView(header)

        alerts = LinearLayout(this)
        alerts.orientation = LinearLayout.VERTICAL
        content.addView(alerts)

        // Today ring
        val ringCard = card()
        ring = ProgressRingView(this)
        ring.setOnClickListener { openDay(Days.today()) }
        ringCard.addView(ring, LinearLayout.LayoutParams(match(), wrap()))
        todayLine = label("", 17f, C.TEXT, true)
        todayLine.gravity = Gravity.CENTER
        ringCard.addView(todayLine, topMargin(dp(10)))
        comboLine = label("", 13f, C.PINK)
        comboLine.gravity = Gravity.CENTER
        ringCard.addView(comboLine, topMargin(dp(4)))
        infoLine = label("", 12f, C.SUB)
        infoLine.gravity = Gravity.CENTER
        ringCard.addView(infoLine, topMargin(dp(4)))
        content.addView(ringCard)

        // Stat tiles
        tStreak = StatTile(this, "day streak 🔥", C.GOLD)
        tBest = StatTile(this, "best streak", C.TEXT)
        tRate = StatTile(this, "goal hit 30d", C.GREEN)
        tAvg = StatTile(this, "avg/day 30d", C.TEAL)
        content.addView(hrow(tStreak, tBest, tRate, tAvg, spacing = dp(8)), topMargin(dp(12)))

        // Food today
        val food = card()
        food.addView(cardTitle("🍽️  Food today", "tap to view"))
        foodEmpty = label("Nothing logged yet. Snap your next meal!", 13f, C.SUB)
        food.addView(foodEmpty)
        val hs = HorizontalScrollView(this)
        hs.isHorizontalScrollBarEnabled = false
        foodToday = LinearLayout(this)
        foodToday.orientation = LinearLayout.HORIZONTAL
        hs.addView(foodToday)
        food.addView(hs)
        food.addView(
            hrow(
                pill("📷  Camera", C.GREEN, C.BG) { addPhoto(Days.today(), true) },
                pill("🖼️  Gallery") { addPhoto(Days.today(), false) },
            ),
            topMargin(dp(12))
        )
        content.addView(food)

        // Today's route
        val routeCard = card()
        routeCard.addView(cardTitle("🗺️  Where you walked today"))
        routeLine = label("", 13f, C.SUB)
        routeCard.addView(routeLine)
        routeCard.addView(pill("Show today on the map", C.TEAL, C.BG) { openMap(Days.today()) }, topMargin(dp(10)))
        content.addView(routeCard)

        // 6-month heatmap
        val heatCard = card()
        heatCard.addView(cardTitle("Last 6 months", "tap a day"))
        heatmap = HeatmapView(this)
        heatmap.onDayTap = { openDay(it) }
        heatCard.addView(heatmap)
        heatCaption = label("", 12f, C.SUB)
        heatCard.addView(heatCaption, topMargin(dp(6)))
        content.addView(heatCard)

        // Last 14 days
        val weekCard = card()
        weekCard.addView(cardTitle("Last 14 days", "dashed line = goal"))
        weekChart = BarChartView(this)
        weekChart.onBarTap = { openDay(it) }
        weekCard.addView(weekChart)
        content.addView(weekCard)

        // Today by hour
        val hourCard = card()
        hourCard.addView(cardTitle("Today by hour"))
        hourChart = BarChartView(this)
        hourChart.heightDp = 110
        hourChart.baseColor = C.TEAL.alpha(0.45f)
        hourCard.addView(hourChart)
        content.addView(hourCard)

        // Monthly averages
        val monthCard = card()
        monthCard.addView(cardTitle("Daily average per month"))
        monthChart = BarChartView(this)
        monthChart.showValues = true
        monthChart.heightDp = 120
        monthCard.addView(monthChart)
        content.addView(monthCard)

        // Food log wall
        val wallCard = card()
        wallCard.addView(cardTitle("Food log · last 30 days", "steps that day"))
        foodWall = LinearLayout(this)
        foodWall.orientation = LinearLayout.VERTICAL
        wallCard.addView(foodWall)
        content.addView(wallCard)
    }

    // ---------------------------------------------------------------- data

    private fun todaySteps(today: Long): Int =
        if (Live.running && Live.day == today) Live.total else db.daySteps(today)

    private fun loadRows(today: Long): HashMap<Long, DayRow> {
        val all = HashMap<Long, DayRow>()
        for (r in db.allDays()) all[r.day] = r
        val old = all[today]
        val liveBest = if (Live.day == today) Live.bestComboToday else 0
        all[today] = DayRow(today, todaySteps(today), prefs.goal, max(old?.bestCombo ?: 0, liveBest))
        return all
    }

    fun refreshAll() {
        val today = Days.today()
        val rows = loadRows(today)
        refreshCharts(today, rows)
        refreshFood(today, rows)
        updateAlerts()
    }

    private fun refreshCharts(today: Long, rows: HashMap<Long, DayRow>) {
        val goal = prefs.goal
        dateLabel.text = Days.long(today)
        val steps = rows[today]?.steps ?: 0
        lastLiveTotal = steps
        ring.setSteps(steps, goal, true)
        updateTodayText(steps, goal)

        tStreak.value.text = Stats.currentStreak(rows, today, goal).toString()
        tBest.value.text = Stats.bestStreak(rows, goal).toString()
        val w = Stats.window(rows, today, goal, 30)
        tRate.value.text = if (w.days > 0) "${w.hits * 100 / w.days}%" else "–"
        tAvg.value.text = Days.k(if (w.days > 0) w.avg else steps)

        // Heatmap
        val heatStart = Days.monday(today) - 7L * (heatmap.weeks - 1)
        val photoDays = db.photosBetween(heatStart, today).map { it.day }.toHashSet()
        heatmap.setData(rows, photoDays, goal, today)
        var sum = 0L
        var best: DayRow? = null
        var hits = 0
        for (r in rows.values) {
            if (r.day < heatStart) continue
            sum += r.steps
            if (best == null || r.steps > best.steps) best = r
            if (Stats.hit(r, goal)) hits++
        }
        val sb = StringBuilder()
        sb.append(Days.num(sum)).append(" steps · ").append(Days.km(sum.toInt(), prefs.strideCm))
            .append(" · goal hit ").append(hits).append(" days")
        if (best != null && best.steps > 0) {
            sb.append("\nBest day: ").append(Days.num(best.steps)).append(" on ").append(Days.short(best.day))
        }
        sb.append("\nGreen = goal reached · gold = 150%+ · white dot = food photo")
        heatCaption.text = sb.toString()

        // Last 14 days
        weekChart.goalLine = goal
        weekChart.bars = (13 downTo 0).map { i ->
            val d = today - i
            val r = rows[d]
            BarChartView.Bar(
                r?.steps ?: 0,
                Days.date(d).dayOfMonth.toString(),
                if (r != null) Stats.goalOf(r, goal) else goal,
                d,
                d == today,
            )
        }

        refreshHours(today)
        routeLine.text = routeSummary(today) ?: "No route yet today. Your walks are drawn here with times once GPS has a fix outdoors."

        // Monthly averages (finished days only, plus today once the goal is hit)
        monthChart.goalLine = goal
        val firstRec = rows.keys.minOrNull() ?: today
        val lastCounted = if (Stats.hit(rows[today], goal)) today else today - 1
        monthChart.bars = (5 downTo 0).map { i ->
            val first = Days.date(today).withDayOfMonth(1).minusMonths(i.toLong())
            val s = first.toEpochDay()
            val e = min(first.plusMonths(1).toEpochDay() - 1, lastCounted)
            var n = 0
            var total = 0L
            var d = max(s, firstRec)
            while (d <= e) {
                n++
                total += rows[d]?.steps ?: 0
                d++
            }
            val avg = if (n > 0) (total / n).toInt() else if (i == 0) steps else 0
            BarChartView.Bar(avg, Days.month(s), goal, s, i == 0)
        }
        lastChartRefresh = SystemClock.elapsedRealtime()
    }

    private fun refreshHours(today: Long) {
        val h = db.hours(today)
        if (Live.running && Live.day == today) {
            for (i in 0 until 24) h[i] += Live.pendingHours[i]
            h[Days.hourNow()] += Live.liveExtra
        }
        val now = Days.hourNow()
        hourChart.bars = (0 until 24).map {
            BarChartView.Bar(h[it], if (it % 6 == 0) it.toString() else "", 0, it.toLong(), it == now)
        }
    }

    private fun updateTodayText(total: Int, goal: Int) {
        todayLine.text = if (total >= goal) "Goal crushed! +${Days.num(total - goal)} extra 💪"
        else "${Days.num(goal - total)} steps to go"
        val combo = if (Live.running) Live.combo else 0
        ring.combo = combo
        val bestToday = Live.bestComboToday
        val bestEver = max(prefs.bestComboEver, bestToday)
        comboLine.text = when {
            combo >= 5 -> "Next combo level: x${SoundBrain.nextLevel(combo)} · best today x$bestToday"
            bestToday > 0 -> "Best combo today x$bestToday · all-time x$bestEver"
            else -> "Walk without stopping to build a combo"
        }
        infoLine.text = Days.km(total, prefs.strideCm) + " today · " +
            (if (Live.running) "● Live · ${Live.sensorLabel}" else "Tracking paused") +
            (if (Live.running && Live.gpsStatus.isNotEmpty()) "\n" + Live.gpsStatus else "")
    }

    private fun onLive() {
        val today = Days.today()
        if (Live.day != today) return
        val total = Live.total
        val goal = prefs.goal
        if (total != lastLiveTotal) {
            if (lastLiveTotal in 0 until total) ring.pulse()
            lastLiveTotal = total
            ring.setSteps(total, goal, true)
        }
        updateTodayText(total, goal)
        if (SystemClock.elapsedRealtime() - lastChartRefresh > 5000L) refreshCharts(today, loadRows(today))
    }

    // ---------------------------------------------------------------- food

    fun photoTile(p: Photo, caption: String?, badge: String? = null, onClick: () -> Unit): View {
        val f = SquareFrame(this)
        f.background = rounded(C.CARD2, dpf(14))
        f.clipToOutline = true
        val iv = ImageView(this)
        iv.scaleType = ImageView.ScaleType.CENTER_CROP
        f.addView(iv, FrameLayout.LayoutParams(match(), match()))
        Thumbs.load(this, p.file, dp(140), iv)
        if (caption != null) {
            val t = label(caption, 11f, C.TEXT, true)
            t.setBackgroundColor(0x99000000.toInt())
            t.setPadding(dp(6), dp(3), dp(6), dp(3))
            f.addView(t, FrameLayout.LayoutParams(match(), wrap(), Gravity.BOTTOM))
        }
        if (badge != null) {
            val b = label(badge, 11f, C.BG, true)
            b.background = rounded(C.GREEN, dpf(10))
            b.setPadding(dp(6), dp(1), dp(6), dp(1))
            val lp = FrameLayout.LayoutParams(wrap(), wrap(), Gravity.TOP or Gravity.END)
            lp.setMargins(dp(5), dp(5), dp(5), dp(5))
            f.addView(b, lp)
        }
        f.setOnClickListener { onClick() }
        return f
    }

    /** Lays out tiles in a 3-column grid. */
    fun grid(container: LinearLayout, tiles: List<View>, cols: Int = 3) {
        var row: LinearLayout? = null
        for ((i, tile) in tiles.withIndex()) {
            if (i % cols == 0) {
                val r = LinearLayout(this)
                r.orientation = LinearLayout.HORIZONTAL
                container.addView(r, topMargin(if (i == 0) 0 else dp(8)))
                row = r
            }
            val lp = LinearLayout.LayoutParams(0, wrap(), 1f)
            if (i % cols > 0) lp.leftMargin = dp(8)
            row?.addView(tile, lp)
        }
        var n = tiles.size
        while (n % cols != 0) {
            val lp = LinearLayout.LayoutParams(0, 1, 1f)
            lp.leftMargin = dp(8)
            row?.addView(View(this), lp)
            n++
        }
    }

    private fun refreshFood(today: Long, rows: HashMap<Long, DayRow>) {
        val goal = prefs.goal
        foodToday.removeAllViews()
        val todays = db.photos(today)
        foodEmpty.visibility = if (todays.isEmpty()) View.VISIBLE else View.GONE
        for (p in todays) {
            val lp = LinearLayout.LayoutParams(dp(104), dp(104))
            lp.rightMargin = dp(8)
            foodToday.addView(photoTile(p, Days.time(p.ts)) { openViewer(p) }, lp)
        }

        foodWall.removeAllViews()
        val byDay = LinkedHashMap<Long, MutableList<Photo>>()
        for (p in db.photosBetween(today - 29, today)) byDay.getOrPut(p.day) { ArrayList() }.add(p)
        if (byDay.isEmpty()) {
            foodWall.addView(
                label("Your food photos from the last 30 days show up here, next to how much you walked that day.", 13f, C.SUB)
            )
            return
        }
        val tiles = byDay.map { (day, list) ->
            val r = rows[day]
            val steps = if (day == today) todaySteps(today) else r?.steps ?: 0
            val hit = steps > 0 && steps >= (if (r != null) Stats.goalOf(r, goal) else goal)
            val caption = "${Days.dow(day)} ${Days.date(day).dayOfMonth} · ${Days.k(steps)}" + if (hit) " ✓" else ""
            photoTile(list[0], caption, if (list.size > 1) "+${list.size - 1}" else null) { openDay(day) }
        }
        grid(foodWall, tiles)
    }

    fun addPhoto(day: Long, camera: Boolean) {
        pendingPhotoDay = day
        if (camera) {
            val f = PhotoStore.cameraFile(this)
            f.delete()
            val uri = PhotoProvider.uriFor(this, f)
            val i = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            i.putExtra(MediaStore.EXTRA_OUTPUT, uri)
            i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            i.clipData = ClipData.newRawUri("photo", uri)
            try {
                startActivityForResult(i, REQ_CAMERA)
            } catch (e: ActivityNotFoundException) {
                toast("No camera app found")
            }
        } else {
            val picker = if (Build.VERSION.SDK_INT >= 33) {
                Intent(MediaStore.ACTION_PICK_IMAGES).putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, 10)
            } else {
                Intent(Intent.ACTION_GET_CONTENT).setType("image/*")
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
            try {
                startActivityForResult(picker, REQ_GALLERY)
            } catch (e: ActivityNotFoundException) {
                try {
                    startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*"), REQ_GALLERY)
                } catch (e2: ActivityNotFoundException) {
                    toast("No gallery app found")
                }
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val day = if (pendingPhotoDay >= 0L) pendingPhotoDay else Days.today()
        when (requestCode) {
            REQ_CAMERA -> {
                val f = PhotoStore.cameraFile(this)
                val src: () -> InputStream? = { if (f.exists() && f.length() > 0L) FileInputStream(f) else null }
                importPhotos(day, listOf(src)) { f.delete() }
            }
            REQ_GALLERY -> {
                val uris = ArrayList<Uri>()
                val clip = data?.clipData
                if (clip != null) {
                    for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { uris.add(it) }
                } else {
                    data?.data?.let { uris.add(it) }
                }
                val resolver = contentResolver
                importPhotos(day, uris.map { u -> { resolver.openInputStream(u) } })
            }
        }
    }

    private fun importPhotos(day: Long, sources: List<() -> InputStream?>, after: (() -> Unit)? = null) {
        if (sources.isEmpty()) return
        val app = applicationContext
        Thumbs.exec.execute {
            var ok = 0
            for (s in sources) if (PhotoStore.import(app, s, day) != null) ok++
            after?.invoke()
            runOnUiThread {
                if (!isDestroyed) {
                    if (ok > 0) {
                        Sounds.play("sparkle", prefs.volumeGain())
                        toast(if (ok == 1) "Food logged 🍽️" else "$ok photos logged 🍽️")
                    } else {
                        toast("Couldn't read that photo")
                    }
                    refreshAll()
                    dayDialog?.refresh()
                }
            }
        }
    }

    fun openViewer(p: Photo) {
        val d = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val frame = FrameLayout(this)
        frame.setBackgroundColor(Color.BLACK)
        val iv = ImageView(this)
        iv.scaleType = ImageView.ScaleType.FIT_CENTER
        frame.addView(iv, FrameLayout.LayoutParams(match(), match()))
        Thumbs.load(this, p.file, resources.displayMetrics.widthPixels, iv)
        val steps = if (p.day == Days.today()) todaySteps(p.day) else db.daySteps(p.day)
        val cap = label("${Days.short(p.day)} · ${Days.time(p.ts)}\n${Days.num(steps)} steps that day", 15f, C.TEXT, true)
        cap.setPadding(dp(20), dp(16), dp(20), dp(48))
        cap.setBackgroundColor(0x88000000.toInt())
        frame.addView(cap, FrameLayout.LayoutParams(match(), wrap(), Gravity.BOTTOM))
        val del = pill("🗑  Delete", 0xCC222222.toInt()) {
            AlertDialog.Builder(this)
                .setTitle("Delete this photo?")
                .setPositiveButton("Delete") { _, _ ->
                    PhotoStore.delete(this, p)
                    d.dismiss()
                    refreshAll()
                    dayDialog?.refresh()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        val lp = FrameLayout.LayoutParams(wrap(), wrap(), Gravity.TOP or Gravity.END)
        lp.setMargins(dp(16), dp(48), dp(16), dp(16))
        frame.addView(del, lp)
        iv.setOnClickListener { d.dismiss() }
        d.setContentView(frame)
        d.show()
    }

    /** "4.2 km · 08:12–17:40", or null when nothing was recorded. */
    fun routeSummary(day: Long): String? {
        val walks = Geo.walks(db.track(day))
        if (walks.isEmpty()) return null
        var m = 0.0
        for (w in walks) for (i in 1 until w.size) m += Geo.meters(w[i - 1], w[i])
        val n = if (walks.size == 1) "1 walk" else "${walks.size} walks"
        return String.format(java.util.Locale.getDefault(), "%.1f km walked · %s · %s–%s", m / 1000, n,
            Days.time(walks.first().first().ts), Days.time(walks.last().last().ts))
    }

    /** Full-screen map of one day's walks, with times along the route. */
    fun openMap(day: Long) {
        val walks = Geo.walks(db.track(day))
        if (walks.isEmpty()) {
            toast("No walking recorded for ${Days.short(day)}")
            return
        }
        val d = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val frame = FrameLayout(this)
        val wv = WebView(this)
        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = true
        wv.webViewClient = WebViewClient()
        frame.addView(wv, FrameLayout.LayoutParams(match(), match()))
        val close = pill("✕  Close", 0xDD161920.toInt()) { d.dismiss() }
        val lp = FrameLayout.LayoutParams(wrap(), wrap(), Gravity.BOTTOM or Gravity.END)
        lp.setMargins(dp(16), dp(16), dp(16), dp(40))
        frame.addView(close, lp)
        val html = Geo.mapHtml(walks, Days.long(day), routeSummary(day) ?: "")
        wv.loadDataWithBaseURL("https://steppop.local/", html, "text/html", "utf-8", null)
        d.setOnDismissListener { wv.destroy() }
        d.setContentView(frame)
        d.show()
    }

    fun openDay(day: Long) {
        dayDialog?.dismiss()
        val dd = DayDialog(this, day)
        dayDialog = dd
        dd.show()
    }

    fun onDayDialogClosed(d: DayDialog) {
        if (dayDialog === d) dayDialog = null
    }

    // ---------------------------------------------------------------- permissions & settings

    private fun requestNeededPermissions() {
        val need = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 29 &&
            checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED
        ) need.add(Manifest.permission.ACTIVITY_RECOGNITION)
        if (Build.VERSION.SDK_INT >= 33 && !prefs.askedNotifications &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) need.add(Manifest.permission.POST_NOTIFICATIONS)
        if (prefs.wantsGps() && !StepService.hasLocation(this)) {
            need.add(Manifest.permission.ACCESS_FINE_LOCATION)
            need.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), REQ_PERMS) else startTracking()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMS) {
            prefs.askedNotifications = true
            startTracking()
            StepService.instance?.reloadSettings()
            handler.postDelayed({ refreshAll() }, 300L)
        }
    }

    private fun startTracking() {
        if (prefs.trackingOn && StepService.hasPermission(this)) StepService.start(this)
    }

    fun onSettingsSaved(wasTracking: Boolean) {
        db.setGoal(Days.today(), prefs.goal)
        if (prefs.trackingOn) {
            val s = StepService.instance
            if (s == null) startTracking() else s.reloadSettings()
        } else if (wasTracking) {
            StepService.stop(this)
        }
        handler.postDelayed({ refreshAll() }, 300L)
    }

    fun requestBatteryExemption() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            toast("Already allowed ✓")
            return
        }
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (e2: Exception) {
                toast("Settings → Apps → StepPop → Battery → Unrestricted")
            }
        }
    }

    private fun openAppSettings() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        } catch (e: Exception) {
        }
    }

    private fun alertCard(
        msg: String, primary: String?, onPrimary: (() -> Unit)?,
        secondary: String? = null, onSecondary: (() -> Unit)? = null,
    ): View {
        val c = card()
        c.background = rounded(0xFF2A2412.toInt(), dpf(18))
        c.addView(label(msg, 14f, C.TEXT))
        val btns = ArrayList<View>()
        if (primary != null && onPrimary != null) btns.add(pill(primary, C.GOLD, C.BG) { onPrimary() })
        if (secondary != null && onSecondary != null) btns.add(pill(secondary) { onSecondary() })
        if (btns.isNotEmpty()) c.addView(hrow(*btns.toTypedArray(), weights = false), topMargin(dp(10)))
        return c
    }

    private fun updateAlerts() {
        alerts.removeAllViews()
        if (!StepService.hasPermission(this)) {
            alerts.addView(
                alertCard(
                    "Step counting needs the \"Physical activity\" permission.",
                    "Allow", {
                        if (Build.VERSION.SDK_INT >= 29) {
                            requestPermissions(arrayOf(Manifest.permission.ACTIVITY_RECOGNITION), REQ_PERMS)
                        }
                    },
                    "Open settings", { openAppSettings() },
                )
            )
        } else if (!prefs.trackingOn) {
            alerts.addView(
                alertCard("Step tracking is paused.", "Resume", {
                    prefs.trackingOn = true
                    startTracking()
                    handler.postDelayed({ refreshAll() }, 300L)
                })
            )
        }
        if (prefs.wantsGps() && !StepService.hasLocation(this)) {
            alerts.addView(
                alertCard(
                    "Location access is needed to check that you're really moving and to draw where you walked on a map.",
                    "Allow", {
                        requestPermissions(
                            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                            REQ_PERMS
                        )
                    },
                    "Open settings", { openAppSettings() },
                )
            )
        }
        val pm = getSystemService(PowerManager::class.java)
        if (StepService.hasPermission(this) && prefs.trackingOn && !prefs.hideBatteryTip &&
            !pm.isIgnoringBatteryOptimizations(packageName)
        ) {
            alerts.addView(
                alertCard(
                    "Let StepPop run in the background so counting and sounds keep going with the screen off.",
                    "Allow", { requestBatteryExemption() },
                    "Hide", {
                        prefs.hideBatteryTip = true
                        updateAlerts()
                    },
                )
            )
        }
        if (prefs.soundOn) {
            val am = getSystemService(AudioManager::class.java)
            if (am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) {
                alerts.addView(alertCard("Your media volume is at zero, so you won't hear your steps. Turn it up!", null, null))
            }
        }
    }

    fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
