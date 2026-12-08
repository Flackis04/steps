package app.steppop

import kotlin.math.min
import kotlin.math.pow
import kotlin.random.Random

/**
 * Decides which sound to play for each step. Pure Kotlin (no Android) so it is unit-testable.
 *
 * - Three tiers ("every X / Y / Z steps"), each with its own sound. When several tiers land on the
 *   same step, only the biggest interval plays, so the big moments stand out.
 * - Combo: steps with no pause longer than [COMBO_GAP_MS] build a combo. Combo levels get a power-up
 *   sound, pitch can climb with the combo, and a long combo that ends pays out a "ka-ching".
 * - Milestones every 1,000 steps and a fanfare when the daily goal is reached.
 */
class SoundBrain(var cfg: Config) {

    data class Tier(val on: Boolean, val every: Int, val sound: String)

    data class Config(
        val soundOn: Boolean,
        val tiers: List<Tier>,
        val pitchMode: Int,
        val comboLevelsOn: Boolean,
        val comboCashOn: Boolean,
        val milestoneOn: Boolean,
        val fanfareOn: Boolean,
    )

    data class Cue(val sound: String, val rate: Float = 1f, val priority: Int = 1)

    var combo = 0
        private set
    var bestComboToday = 0
        private set
    var goalCelebrated = false
        private set

    private var lastStepMs = Long.MIN_VALUE / 4
    private var stepIndex = 0L
    private var melodyPos = 0
    private var lastMilestone = 0
    private val rnd = Random(System.nanoTime())

    /** Reset per-day state (call at start and at midnight). */
    fun startDay(total: Int, celebrated: Boolean, bestCombo: Int) {
        lastMilestone = total / MILESTONE
        goalCelebrated = celebrated
        bestComboToday = bestCombo
        combo = 0
    }

    /** The goal changed: allow a new celebration if we're now below it. */
    fun goalChanged(total: Int, goal: Int) {
        goalCelebrated = total >= goal && goalCelebrated
    }

    /** A live step happened. Returns the cue to play, or null for silence. */
    fun onStep(nowMs: Long): Cue? {
        if (nowMs - lastStepMs > COMBO_GAP_MS) combo = 0
        combo++
        lastStepMs = nowMs
        stepIndex++
        if (combo > bestComboToday) bestComboToday = combo
        if (!cfg.soundOn) return null

        if (cfg.comboLevelsOn && combo in COMBO_LEVELS) return Cue("combo", 1f, 3)

        var chosen = -1
        var smallest = -1
        for ((i, t) in cfg.tiers.withIndex()) {
            if (!t.on || t.every <= 0) continue
            if (smallest < 0 || t.every < cfg.tiers[smallest].every) smallest = i
            if (stepIndex % t.every == 0L && (chosen < 0 || t.every >= cfg.tiers[chosen].every)) chosen = i
        }
        if (chosen < 0) return null
        // Pitch effects only apply to the most frequent tier, so the bigger tiers stay recognisable.
        val rate = if (chosen == smallest) pitch() else 1f
        return Cue(cfg.tiers[chosen].sound, rate, 1 + chosen)
    }

    /** Several steps arrived at once with no per-step timing (counter-only phones). */
    fun onSteps(nowMs: Long, n: Int): Cue? {
        var best: Cue? = null
        for (k in 0 until min(n, 50)) {
            val c = onStep(nowMs) ?: continue
            if (best == null || c.priority >= best.priority) best = c
        }
        return best
    }

    /** Call whenever the shown total changes. Returns a milestone or goal cue when one is crossed. */
    fun onTotal(total: Int, goal: Int): Cue? {
        var cue: Cue? = null
        val m = total / MILESTONE
        if (m > lastMilestone) {
            lastMilestone = m
            if (cfg.soundOn && cfg.milestoneOn) cue = Cue("levelup", 1f, 4)
        }
        if (!goalCelebrated && goal > 0 && total >= goal) {
            goalCelebrated = true
            if (cfg.soundOn && cfg.fanfareOn) cue = Cue("fanfare", 1f, 5)
        }
        return cue
    }

    /** Call a moment after the last step. Ends the combo once you've paused; big combos pay out. */
    fun checkBreak(nowMs: Long): Cue? {
        if (combo > 0 && nowMs - lastStepMs > COMBO_GAP_MS) {
            val ended = combo
            combo = 0
            if (cfg.soundOn && cfg.comboCashOn && ended >= CASH_MIN) return Cue("cash", 1f, 2)
        }
        return null
    }

    private fun pitch(): Float = when (cfg.pitchMode) {
        Prefs.PITCH_NATURAL -> 1f + (rnd.nextFloat() - 0.5f) * 0.09f
        Prefs.PITCH_MELODY -> {
            val s = MELODY[melodyPos % MELODY.size]
            melodyPos++
            semis(s)
        }
        Prefs.PITCH_COMBO -> {
            val level = min((combo - 1).coerceAtLeast(0) / COMBO_STEPS_PER_NOTE, PENTA.size - 1)
            semis(PENTA[level]) * (1f + (rnd.nextFloat() - 0.5f) * 0.02f)
        }
        else -> 1f
    }

    companion object {
        const val COMBO_GAP_MS = 2600L
        const val CASH_MIN = 100
        const val MILESTONE = 1000
        const val COMBO_STEPS_PER_NOTE = 15
        val COMBO_LEVELS = intArrayOf(
            25, 50, 100, 250, 500, 750, 1000, 1500, 2000, 3000, 4000, 5000, 7500, 10000, 15000, 20000,
        )
        private val PENTA = intArrayOf(0, 2, 4, 7, 9, 12, 14, 16)
        private val MELODY = intArrayOf(0, 2, 4, 7, 9, 12, 9, 7, 4, 2)

        fun semis(s: Int): Float = (0.78 * 2.0.pow(s / 12.0)).toFloat()

        /** Next combo level above [combo], for the "next: x250" hint. */
        fun nextLevel(combo: Int): Int = COMBO_LEVELS.firstOrNull { it > combo } ?: (combo + 5000)
    }
}
