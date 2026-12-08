package app.steppop

import android.content.Context
import android.content.SharedPreferences

/** All user settings, stored in SharedPreferences. */
class Prefs(context: Context) {
    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("steppop", Context.MODE_PRIVATE)

    private fun putInt(key: String, v: Int) = sp.edit().putInt(key, v).apply()
    private fun putBool(key: String, v: Boolean) = sp.edit().putBoolean(key, v).apply()

    var goal: Int
        get() = sp.getInt("goal", 20500).coerceAtLeast(100)
        set(v) = putInt("goal", v.coerceAtLeast(100))

    var trackingOn: Boolean
        get() = sp.getBoolean("tracking", true)
        set(v) = putBool("tracking", v)

    var soundOn: Boolean
        get() = sp.getBoolean("sound_on", true)
        set(v) = putBool("sound_on", v)

    /** 0..100 */
    var volume: Int
        get() = sp.getInt("volume", 80)
        set(v) = putInt("volume", v.coerceIn(0, 100))

    var pitchMode: Int
        get() = sp.getInt("pitch_mode2", PITCH_NATURAL)
        set(v) = putInt("pitch_mode2", v)

    /** Strict GPS: steps only count while GPS confirms you're moving at walking/running speed. */
    /** Save where you walked so each day can be shown on a map. */
    var recordRoute: Boolean
        get() = sp.getBoolean("record_route", true)
        set(v) = putBool("record_route", v)

    fun wantsGps(): Boolean = strictGps || recordRoute

    var strictGps: Boolean
        get() = sp.getBoolean("strict_gps", true)
        set(v) = putBool("strict_gps", v)

    var milestoneOn: Boolean
        get() = sp.getBoolean("milestone_on", true)
        set(v) = putBool("milestone_on", v)

    var fanfareOn: Boolean
        get() = sp.getBoolean("fanfare_on", true)
        set(v) = putBool("fanfare_on", v)

    /** Keep the CPU awake so sounds play the instant you step, even with the screen off. */
    var instantScreenOff: Boolean
        get() = sp.getBoolean("instant", true)
        set(v) = putBool("instant", v)

    /** What triggers the live step sounds: the phone's step-detector chip or the raw motion sensor. */
    var liveSource: Int
        get() = sp.getInt("live_source2", SOURCE_MOTION)
        set(v) = putInt("live_source2", v)

    /** Only count hardware-counter steps that the motion check also saw as real walking. */
    var antiCheat: Boolean
        get() = sp.getBoolean("anti_cheat", true)
        set(v) = putBool("anti_cheat", v)

    var strideCm: Int
        get() = sp.getInt("stride_cm", 78).coerceIn(30, 150)
        set(v) = putInt("stride_cm", v.coerceIn(30, 150))

    var hideBatteryTip: Boolean
        get() = sp.getBoolean("hide_battery_tip", false)
        set(v) = putBool("hide_battery_tip", v)

    var askedNotifications: Boolean
        get() = sp.getBoolean("asked_notif", false)
        set(v) = putBool("asked_notif", v)

    var celebratedDay: Long
        get() = sp.getLong("celebrated_day", -1L)
        set(v) = sp.edit().putLong("celebrated_day", v).apply()

    var bestComboEver: Int
        get() = sp.getInt("best_combo_ever", 0)
        set(v) = putInt("best_combo_ever", v)

    fun tierOn(i: Int): Boolean = sp.getBoolean("tier${i}_on", TIERS[i].on)
    fun tierEvery(i: Int): Int = sp.getInt("tier${i}_every", TIERS[i].every).coerceAtLeast(1)
    fun tierSound(i: Int): String = sp.getString("tier${i}_sound", null) ?: TIERS[i].sound

    fun setTier(i: Int, on: Boolean, every: Int, sound: String) {
        sp.edit()
            .putBoolean("tier${i}_on", on)
            .putInt("tier${i}_every", every.coerceAtLeast(1))
            .putString("tier${i}_sound", sound)
            .apply()
    }

    fun soundConfig(): SoundBrain.Config = SoundBrain.Config(
        soundOn = soundOn,
        tiers = TIERS.indices.map { SoundBrain.Tier(tierOn(it), tierEvery(it), tierSound(it)) },
        pitchMode = pitchMode,
        comboLevelsOn = false,
        comboCashOn = false,
        milestoneOn = milestoneOn,
        fanfareOn = fanfareOn,
    )

    /** Perceptual volume curve for SoundPool (0..1). */
    fun volumeGain(): Float = gain(volume)

    companion object {
        fun gain(volume: Int): Float {
            val v = volume.coerceIn(0, 100) / 100f
            return v * v * 0.6f + v * 0.4f
        }

        const val PITCH_FIXED = 0
        const val PITCH_NATURAL = 1
        const val PITCH_MELODY = 2
        const val PITCH_COMBO = 3

        const val SOURCE_HARDWARE = 0
        const val SOURCE_MOTION = 1

        /** Defaults for the three sound tiers: small (every step), medium, big. */
        val TIERS = listOf(
            SoundBrain.Tier(true, 1, "pop"),
            SoundBrain.Tier(true, 10, "coin"),
            SoundBrain.Tier(true, 100, "chime"),
        )
        val TIER_NAMES = listOf("Small", "Medium", "Big")
    }
}
