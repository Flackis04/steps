package app.steppop

import kotlin.math.max
import kotlin.math.sqrt

/**
 * Software step detector working on raw accelerometer data. Pure Kotlin so it can be unit tested.
 *
 * Used for instant step sounds when the user picks "Motion sensor", and as a fallback on phones
 * without a hardware step counter. Pipeline:
 *  1. Acceleration magnitude, so phone orientation doesn't matter (pocket, hand, bag).
 *  2. Gravity removed with a slow ~1 s average, then smoothed with a ~3 Hz low-pass.
 *  3. Peak detection with an adaptive threshold (a share of recent step strength), plus a
 *     minimum rise from the last valley, so small wiggles and phone handling don't count.
 *  4. Rhythm check: steps must fall 0.25-2.0 s apart (with a cadence-adaptive refractory period), and walking only "starts" after
 *     [CONFIRM] regular steps in a row. Those first steps are then back-filled, so nothing is lost,
 *     while random bumps (putting the phone down, a single shake) are rejected.
 */
class AccelStepDetector(
    private val onStep: (timestampNs: Long, live: Boolean) -> Unit,
    /** Fires instantly on every footfall (also the first ones), for the step sound. */
    private val onFootfall: (timestampNs: Long) -> Unit = {},
) {

    private var lastTs = 0L
    private var gravity = Float.NaN
    private var smooth = 0f
    private var prevSmooth = 0f
    private var prevTs = 0L
    private var rising = false
    private var minSinceStep = 0f
    private var avgAmp = 3f

    private var lastStepTs = 0L
    private var avgIntervalNs = 0L
    private var walking = false
    private val pending = ArrayList<Long>()

    fun reset() {
        lastTs = 0L; gravity = Float.NaN; smooth = 0f; prevSmooth = 0f; rising = false
        minSinceStep = 0f; avgAmp = 3f; lastStepTs = 0L; avgIntervalNs = 0L; walking = false; pending.clear(); pendingAmp.clear(); shakeUntil = 0L; fastPeaks.clear()
    }

    fun feed(ts: Long, x: Float, y: Float, z: Float) {
        val m = sqrt(x * x + y * y + z * z)
        if (gravity.isNaN()) {
            gravity = m; lastTs = ts; prevTs = ts
            return
        }
        val dt = ((ts - lastTs) / 1e9f).coerceIn(0.001f, 0.2f)
        lastTs = ts
        gravity += dt / (GRAVITY_TAU + dt) * (m - gravity)
        val lin = m - gravity
        smooth += dt / (SMOOTH_TAU + dt) * (lin - smooth)

        if (smooth < minSinceStep) minSinceStep = smooth
        val d = smooth - prevSmooth
        if (rising && d < 0f) onPeak(prevSmooth, prevTs)
        if (d > 0f) rising = true else if (d < 0f) rising = false
        prevSmooth = smooth
        prevTs = ts
    }

    private fun onPeak(peak: Float, ts: Long) {
        val amp = peak - minSinceStep
        // Anti-cheat: violent shaking produces spikes far beyond any real step (even sprinting).
        if (peak > MAX_PEAK) {
            minSinceStep = peak
            shake(ts)
            return
        }
        val threshold = max(MIN_AMP, avgAmp * 0.45f)
        if (amp < threshold || peak < threshold * 0.25f) return
        // Refractory period adapts to your cadence, so the softer "toe-off" bump that follows each
        // heel strike is never counted as a second step, even when walking slowly.
        val refractory = if (walking && avgIntervalNs > 0L) {
            (avgIntervalNs * 0.6).toLong().coerceIn(MIN_INTERVAL_NS, MAX_REFRACTORY_NS)
        } else MIN_INTERVAL_NS
        if (lastStepTs != 0L && ts - lastStepTs < refractory) {
            // Anti-cheat: a full-strength peak this soon after a step is not a toe-off bump,
            // it's the phone being shaken faster than anyone walks. Reset and ignore for a moment.
            val dt = ts - lastStepTs
            if (!walking && pending.isNotEmpty() && amp > lastCandAmp * 1.4f) {
                // The previous candidate was a weak bump (toe-off/noise); this is the real footfall.
                pending[pending.size - 1] = ts
                pendingAmp[pendingAmp.size - 1] = amp
                lastStepTs = ts
                lastCandAmp = amp
                minSinceStep = peak
                return
            }
            if (dt in SAME_STEP_NS until MIN_INTERVAL_NS && amp >= avgAmp * 0.7f) {
                // An odd one can be a strong toe-off; three within 2 s means shaking.
                fastPeaks.add(ts)
                while (fastPeaks.isNotEmpty() && ts - fastPeaks[0] > 2_000_000_000L) fastPeaks.removeAt(0)
                if (fastPeaks.size >= 3) shake(ts)
            }
            return
        }
        if (ts < shakeUntil) return
        avgAmp = avgAmp * 0.85f + amp * 0.15f
        lastCandAmp = amp
        minSinceStep = peak
        candidate(ts, amp)
    }

    private var shakeUntil = 0L
    private var lastCandAmp = 0f
    private val fastPeaks = ArrayList<Long>()

    private fun shake(ts: Long) {
        walking = false
        pending.clear()
        pendingAmp.clear()
        avgIntervalNs = 0L
        shakeUntil = ts + SHAKE_PAUSE_NS
    }

    private val pendingAmp = ArrayList<Float>()

    private fun candidate(ts: Long, amp: Float) {
        val interval = if (lastStepTs == 0L) Long.MAX_VALUE else ts - lastStepTs
        if (interval > MAX_INTERVAL_NS) {
            walking = false
            avgIntervalNs = 0L
            pending.clear()
            pendingAmp.clear()
        } else if (walking) {
            // Real walking keeps a steady rhythm. A sudden jump in timing means it stopped being walking.
            if (avgIntervalNs > 0L && (interval < avgIntervalNs * 0.55 || interval > avgIntervalNs * 1.9)) {
                walking = false
                avgIntervalNs = 0L
                pending.clear()
                pendingAmp.clear()
            } else {
                avgIntervalNs = if (avgIntervalNs == 0L) interval else (avgIntervalNs * 0.75 + interval * 0.25).toLong()
            }
        }
        lastStepTs = ts
        // Instant sound on a real footfall. A lone soft movement (typing, shifting in bed) is
        // too weak to be a step from standstill, so it stays silent until a walking rhythm exists.
        val rhythmic = pending.isNotEmpty() && interval in 300_000_000L..1_300_000_000L && amp >= SOUND_MIN_AMP * 0.6f
        if (walking || rhythmic || amp >= SOUND_MIN_AMP) onFootfall(ts)
        if (walking) {
            onStep(ts, true)
            return
        }
        pending.add(ts)
        pendingAmp.add(amp)
        // Walking starts only after CONFIRM footfalls with an even rhythm and similar strength.
        while (pending.size >= CONFIRM && !steady()) {
            pending.removeAt(0)
            pendingAmp.removeAt(0)
        }
        if (pending.size >= CONFIRM) {
            walking = true
            avgIntervalNs = (pending[pending.size - 1] - pending[0]) / (pending.size - 1)
            for (p in pending) onStep(p, p == ts)
            pending.clear()
            pendingAmp.clear()
        }
    }

    private fun steady(): Boolean {
        var minI = Long.MAX_VALUE
        var maxI = 0L
        for (i in 1 until pending.size) {
            val d = pending[i] - pending[i - 1]
            if (d < minI) minI = d
            if (d > maxI) maxI = d
        }
        val minA = pendingAmp.minOrNull() ?: 0f
        val maxA = pendingAmp.maxOrNull() ?: 0f
        // Walking footfalls are also firm: typing or fidgeting in bed is much weaker on average.
        return maxI <= minI * 1.45 && maxA <= minA * 2.6f && pendingAmp.average() >= WALK_MIN_AMP
    }

    companion object {
        const val GRAVITY_TAU = 1.0f
        const val SMOOTH_TAU = 0.05f
        const val MIN_AMP = 1.1f // m/s², peak-to-valley after smoothing
        const val MIN_INTERVAL_NS = 270_000_000L // max ~3.7 steps/s; faster = shaking
        const val MAX_INTERVAL_NS = 2_000_000_000L
        const val MAX_REFRACTORY_NS = 420_000_000L
        const val CONFIRM = 4
        const val SOUND_MIN_AMP = 2.0f
        const val WALK_MIN_AMP = 1.5f
        const val MAX_PEAK = 20f // m/s² after smoothing; real steps (even running) stay well below
        const val SHAKE_PAUSE_NS = 3_000_000_000L
        const val SAME_STEP_NS = 120_000_000L // wiggles within one footfall
    }
}
