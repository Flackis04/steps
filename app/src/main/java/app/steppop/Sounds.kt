package app.steppop

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool

/** Low-latency sound playback (SoundPool keeps every sound decoded in memory). */
object Sounds {
    /** Sounds the user can pick for each tier: id to label. */
    val CHOICES: List<Pair<String, String>> = listOf(
        "pop" to "Pop",
        "bubble" to "Bubble",
        "drop" to "Water drop",
        "tick" to "Wood tick",
        "thock" to "Keyboard thock",
        "click" to "Click",
        "coin" to "Coin",
        "chime" to "Chime",
        "sparkle" to "Sparkle",
        "bell" to "Big bell",
        "cash" to "Ka-ching",
        "levelup" to "Level up",
        "combo" to "Power-up",
    )

    private val RES: Map<String, Int> = mapOf(
        "pop" to R.raw.snd_pop,
        "bubble" to R.raw.snd_bubble,
        "drop" to R.raw.snd_drop,
        "tick" to R.raw.snd_tick,
        "thock" to R.raw.snd_thock,
        "click" to R.raw.snd_click,
        "coin" to R.raw.snd_coin,
        "chime" to R.raw.snd_chime,
        "sparkle" to R.raw.snd_sparkle,
        "bell" to R.raw.snd_bell,
        "cash" to R.raw.snd_cash,
        "levelup" to R.raw.snd_levelup,
        "fanfare" to R.raw.snd_fanfare,
        "combo" to R.raw.snd_combo,
    )

    private var pool: SoundPool? = null
    private val ids = HashMap<String, Int>()
    private val loaded = HashSet<Int>()

    fun label(id: String): String = CHOICES.firstOrNull { it.first == id }?.second ?: id

    @Synchronized
    fun init(context: Context) {
        if (pool != null) return
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val p = SoundPool.Builder().setMaxStreams(10).setAudioAttributes(attrs).build()
        p.setOnLoadCompleteListener { _, sampleId, status ->
            if (status == 0) synchronized(loaded) { loaded.add(sampleId) }
        }
        val app = context.applicationContext
        for ((name, res) in RES) ids[name] = p.load(app, res, 1)
        pool = p
    }

    fun play(name: String, volume: Float, rate: Float = 1f, priority: Int = 1) {
        val p = pool ?: return
        val id = ids[name] ?: return
        if (!synchronized(loaded) { loaded.contains(id) }) return
        val v = volume.coerceIn(0f, 1f)
        if (v <= 0f) return
        p.play(id, v, v, priority, 0, rate.coerceIn(0.5f, 2.0f))
    }
}
