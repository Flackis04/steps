package app.steppop

import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.max

/** Date and number helpers. Days are epoch days. */
object Days {
    private val SHORT = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
    private val LONG = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH)
    private val MONTH = DateTimeFormatter.ofPattern("MMM", Locale.ENGLISH)
    private val DOW = DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH)
    private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

    fun today(): Long = LocalDate.now().toEpochDay()
    fun date(day: Long): LocalDate = LocalDate.ofEpochDay(day)
    fun hourNow(): Int = LocalTime.now().hour

    /** Monday of the week containing [day]. */
    fun monday(day: Long): Long = day - (date(day).dayOfWeek.value - 1)

    fun short(day: Long): String = date(day).format(SHORT)
    fun long(day: Long): String = when (day) {
        today() -> "Today · " + date(day).format(LONG)
        today() - 1 -> "Yesterday · " + date(day).format(LONG)
        else -> date(day).format(LONG)
    }
    fun month(day: Long): String = date(day).format(MONTH)
    fun dow(day: Long): String = date(day).format(DOW)
    fun time(epochMs: Long): String =
        java.time.Instant.ofEpochMilli(epochMs).atZone(java.time.ZoneId.systemDefault()).format(TIME)

    fun num(n: Int): String = String.format(Locale.getDefault(), "%,d", n)
    fun num(n: Long): String = String.format(Locale.getDefault(), "%,d", n)
    fun k(n: Int): String = when {
        n >= 100_000 -> "${n / 1000}k"
        n >= 1000 -> String.format(Locale.ENGLISH, "%.1fk", n / 1000.0)
        else -> n.toString()
    }
    fun km(steps: Int, strideCm: Int): String =
        String.format(Locale.getDefault(), "%.1f km", steps * strideCm / 100_000.0)
}

/** Live numbers published by [StepService] (same process) for the UI. Main thread only. */
object Live {
    var running = false
    var day = -1L
    var total = 0
    var combo = 0
    var bestComboToday = 0
    var pendingHours = IntArray(24)
    var liveExtra = 0
    var sensorLabel = ""
    var gpsStatus = ""

    private val listeners = CopyOnWriteArraySet<Runnable>()
    fun addListener(r: Runnable) { listeners.add(r) }
    fun removeListener(r: Runnable) { listeners.remove(r) }
    fun changed() { for (l in listeners) l.run() }
}

/** Streaks and averages. Pure Kotlin. */
object Stats {
    fun goalOf(r: DayRow, fallback: Int): Int = if (r.goal > 0) r.goal else fallback

    fun hit(r: DayRow?, fallback: Int): Boolean = r != null && r.steps > 0 && r.steps >= goalOf(r, fallback)

    /** Days in a row reaching the goal. Today only breaks it once today is over. */
    fun currentStreak(rows: Map<Long, DayRow>, today: Long, goal: Int): Int {
        var d = if (hit(rows[today], goal)) today else today - 1
        var s = 0
        while (hit(rows[d], goal)) { s++; d-- }
        return s
    }

    fun bestStreak(rows: Map<Long, DayRow>, goal: Int): Int {
        var best = 0
        var run = 0
        var prev = Long.MIN_VALUE
        for (d in rows.keys.sorted()) {
            if (hit(rows[d], goal)) {
                run = if (d == prev + 1) run + 1 else 1
                best = max(best, run)
                prev = d
            } else {
                run = 0
                prev = Long.MIN_VALUE
            }
        }
        return best
    }

    class Window(val days: Int, val hits: Int, val avg: Int)

    /**
     * Hit rate and daily average over the last [n] days (only since you started using the app).
     * Today counts only if the goal is already reached, so a morning doesn't drag the average down.
     */
    fun window(rows: Map<Long, DayRow>, today: Long, goal: Int, n: Int): Window {
        val first = rows.keys.minOrNull() ?: return Window(0, 0, 0)
        val start = max(first, today - n + 1)
        var days = 0
        var hits = 0
        var sum = 0L
        var d = start
        while (d <= today) {
            val r = rows[d]
            if (d < today || hit(r, goal)) {
                days++
                if (hit(r, goal)) hits++
                sum += r?.steps ?: 0
            }
            d++
        }
        return Window(days, hits, if (days > 0) (sum / days).toInt() else 0)
    }
}
