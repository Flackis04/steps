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
class AccelStepDetector(private val onStep: (timestampNs: Long, live: Boolean) -> Unit) {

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
        minSinceStep = 0f; avgAmp = 3f; lastStepTs = 0L; avgIntervalNs = 0L; walking = false; pending.clear()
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
        val threshold = max(MIN_AMP, avgAmp * 0.45f)
        if (amp < threshold || peak < threshold * 0.25f) return
        // Refractory period adapts to your cadence, so the softer "toe-off" bump that follows each
        // heel strike is never counted as a second step, even when walking slowly.
        val refractory = if (walking && avgIntervalNs > 0L) {
            (avgIntervalNs * 0.6).toLong().coerceIn(MIN_INTERVAL_NS, MAX_REFRACTORY_NS)
        } else MIN_INTERVAL_NS
        if (lastStepTs != 0L && ts - lastStepTs < refractory) return
        avgAmp = avgAmp * 0.85f + amp * 0.15f
        minSinceStep = peak
        candidate(ts)
    }

    private fun candidate(ts: Long) {
        val interval = if (lastStepTs == 0L) Long.MAX_VALUE else ts - lastStepTs
        if (interval > MAX_INTERVAL_NS) {
            walking = false
            avgIntervalNs = 0L
            pending.clear()
        } else if (walking) {
            avgIntervalNs = if (avgIntervalNs == 0L) interval else (avgIntervalNs * 0.75 + interval * 0.25).toLong()
        }
        lastStepTs = ts
        if (walking) {
            onStep(ts, true)
            return
        }
        if (pending.size >= 2) {
            val prev = pending[pending.size - 1] - pending[pending.size - 2]
            if (interval > prev * 1.7 || interval < prev * 0.6) {
                val keep = pending[pending.size - 1]
                pending.clear()
                pending.add(keep)
            }
        }
        pending.add(ts)
        if (pending.size >= CONFIRM) {
            walking = true
            for (p in pending) onStep(p, p == ts)
            pending.clear()
        }
    }

    companion object {
        const val GRAVITY_TAU = 1.0f
        const val SMOOTH_TAU = 0.05f
        const val MIN_AMP = 1.1f // m/s², peak-to-valley after smoothing
        const val MIN_INTERVAL_NS = 250_000_000L
        const val MAX_INTERVAL_NS = 2_000_000_000L
        const val MAX_REFRACTORY_NS = 420_000_000L
        const val CONFIRM = 4
    }
}
