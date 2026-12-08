package app.steppop

import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView

/** All settings in one scrollable dialog. Nothing is saved until "Save". */
class SettingsDialog(private val act: MainActivity) {
    private val prefs = Prefs(act)
    private val handler = Handler(Looper.getMainLooper())
    private var ready = false

    private class TierUi(val index: Int, val sw: Switch, val every: EditText, val sound: Spinner)

    private lateinit var body: LinearLayout
    private lateinit var goalEdit: EditText
    private lateinit var soundSwitch: Switch
    private lateinit var volume: SeekBar
    private val tiers = ArrayList<TierUi>()
    private val pitchButtons = ArrayList<RadioButton>()
    private lateinit var gpsSwitch: Switch
    private lateinit var routeSwitch: Switch
    private lateinit var milestoneSwitch: Switch
    private lateinit var fanfareSwitch: Switch
    private lateinit var trackingSwitch: Switch
    private lateinit var instantSwitch: Switch
    private lateinit var antiCheatSwitch: Switch
    private val sourceButtons = ArrayList<RadioButton>()
    private lateinit var strideEdit: EditText

    private fun lp(top: Int = 8): LinearLayout.LayoutParams {
        val l = LinearLayout.LayoutParams(match(), wrap())
        l.topMargin = act.dp(top)
        return l
    }

    private fun section(title: String) {
        val t = act.label(title, 13f, C.GREEN, true)
        t.isAllCaps = true
        body.addView(t, lp(22))
    }

    private fun hint(text: String) {
        body.addView(act.label(text, 12f, C.SUB), lp(4))
    }

    private fun switch(text: String, checked: Boolean): Switch {
        val s = Switch(act)
        s.text = text
        s.textSize = 15f
        s.setTextColor(C.TEXT)
        s.isChecked = checked
        s.setPadding(0, act.dp(6), 0, act.dp(6))
        body.addView(s, lp(4))
        return s
    }

    private fun numberEdit(value: Int, widthDp: Int = 0): EditText {
        val e = EditText(act)
        e.inputType = InputType.TYPE_CLASS_NUMBER
        e.setText(value.toString())
        e.setTextColor(C.TEXT)
        e.textSize = 16f
        e.setSelectAllOnFocus(true)
        if (widthDp > 0) e.minWidth = act.dp(widthDp)
        return e
    }

    private fun radios(options: List<String>, selected: Int, out: ArrayList<RadioButton>) {
        val g = RadioGroup(act)
        g.orientation = LinearLayout.VERTICAL
        options.forEachIndexed { i, text ->
            val rb = RadioButton(act)
            rb.id = View.generateViewId()
            rb.text = text
            rb.textSize = 14f
            rb.setTextColor(C.TEXT)
            g.addView(rb)
            out.add(rb)
            if (i == selected) rb.isChecked = true
        }
        body.addView(g, lp(4))
    }

    private fun chipRow(vararg chips: TextView) {
        val hs = HorizontalScrollView(act)
        hs.isHorizontalScrollBarEnabled = false
        val row = LinearLayout(act)
        row.orientation = LinearLayout.HORIZONTAL
        chips.forEachIndexed { i, c ->
            val l = LinearLayout.LayoutParams(wrap(), wrap())
            if (i > 0) l.leftMargin = act.dp(6)
            row.addView(c, l)
        }
        hs.addView(row)
        body.addView(hs, lp(6))
    }

    private fun currentGain(): Float = Prefs.gain(volume.progress)

    private fun currentConfig(): SoundBrain.Config = SoundBrain.Config(
        soundOn = true,
        tiers = tiers.map { t ->
            SoundBrain.Tier(t.sw.isChecked, parse(t.every, Prefs.TIERS[t.index].every), Sounds.CHOICES[t.sound.selectedItemPosition].first)
        },
        pitchMode = pitchButtons.indexOfFirst { it.isChecked }.coerceAtLeast(0),
        comboLevelsOn = false,
        comboCashOn = false,
        milestoneOn = milestoneSwitch.isChecked,
        fanfareOn = fanfareSwitch.isChecked,
    )

    private fun parse(e: EditText, def: Int): Int =
        e.text.toString().filter { it.isDigit() }.take(7).toIntOrNull()?.coerceAtLeast(1) ?: def

    private fun tierRow(i: Int) {
        val sw = switch("${Prefs.TIER_NAMES[i]} sound", prefs.tierOn(i))
        val row = LinearLayout(act)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.addView(act.label("every", 14f, C.SUB))
        val every = numberEdit(prefs.tierEvery(i), 56)
        every.gravity = Gravity.CENTER
        row.addView(every, LinearLayout.LayoutParams(wrap(), wrap()))
        row.addView(act.label("steps", 14f, C.SUB))
        val sp = Spinner(act)
        val adapter = ArrayAdapter(act, android.R.layout.simple_spinner_item, Sounds.CHOICES.map { it.second })
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        sp.adapter = adapter
        sp.setSelection(Sounds.CHOICES.indexOfFirst { it.first == prefs.tierSound(i) }.coerceAtLeast(0))
        sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (ready) Sounds.play(Sounds.CHOICES[position].first, currentGain())
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        val spLp = LinearLayout.LayoutParams(0, wrap(), 1f)
        spLp.leftMargin = act.dp(6)
        row.addView(sp, spLp)
        val play = act.label("▶", 20f, C.GREEN, true)
        play.setPadding(act.dp(10), act.dp(4), act.dp(4), act.dp(4))
        play.setOnClickListener { Sounds.play(Sounds.CHOICES[sp.selectedItemPosition].first, currentGain()) }
        row.addView(play)
        body.addView(row, lp(0))
        tiers.add(TierUi(i, sw, every, sp))
    }

    /** Plays 30 fast fake steps with the current (unsaved) settings, so you can hear tiers and combos. */
    private fun demo() {
        val brain = SoundBrain(currentConfig())
        val gain = currentGain()
        val t0 = SystemClock.elapsedRealtime()
        for (k in 0 until 30) {
            handler.postDelayed({
                brain.onStep(t0 + k * 280L)?.let { Sounds.play(it.sound, gain, it.rate, it.priority) }
            }, k * 280L)
        }
    }

    fun show() {
        body = LinearLayout(act)
        body.orientation = LinearLayout.VERTICAL
        body.setPadding(act.dp(22), act.dp(4), act.dp(22), act.dp(12))

        section("Daily goal")
        goalEdit = numberEdit(prefs.goal)
        body.addView(goalEdit, lp(2))
        chipRow(*listOf(8000, 10000, 15000, 20500, 25000, 30000).map { g ->
            act.pill(Days.k(g)) { goalEdit.setText(g.toString()) }
        }.toTypedArray())

        section("Step sounds")
        soundSwitch = switch("Sounds on", prefs.soundOn)
        body.addView(act.label("Volume", 14f, C.SUB), lp(6))
        volume = SeekBar(act)
        volume.max = 100
        volume.progress = prefs.volume
        volume.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {}
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                Sounds.play(Sounds.CHOICES[tiers[0].sound.selectedItemPosition].first, currentGain())
            }
        })
        body.addView(volume, lp(2))
        hint("Three sound tiers. Pick how often each plays and what it sounds like. When tiers land on the same step, only the biggest one plays.")
        for (i in Prefs.TIERS.indices) tierRow(i)

        body.addView(act.label("Pitch of the small sound", 14f, C.SUB), lp(12))
        radios(
            listOf("Same every step", "Natural variation", "Melody (plays a little tune)", "Climb (rises the longer you walk without stopping)"),
            prefs.pitchMode, pitchButtons
        )

        section("Celebrations")
        milestoneSwitch = switch("Level-up sound every 1,000 steps", prefs.milestoneOn)
        fanfareSwitch = switch("Fanfare when you hit your goal", prefs.fanfareOn)
        body.addView(act.pill("▶  Try it: 30 quick steps", C.CARD2, C.GREEN) { demo() }, lp(10))

        section("Tracking")
        trackingSwitch = switch("Step tracking on", prefs.trackingOn)
        instantSwitch = switch("Instant sounds with the screen off", prefs.instantScreenOff)
        hint("Keeps the processor awake while tracking so every step sounds right away. Costs a little battery.")
        body.addView(act.label("Step sounds are triggered by", 14f, C.SUB), lp(12))
        radios(
            listOf("Hardware step detector (can lag on some phones)", "Motion sensor (instant, recommended)"),
            prefs.liveSource, sourceButtons
        )
        hint("Your daily total always comes from the phone's hardware step counter when it has one.")
        antiCheatSwitch = switch("Anti-cheat: only count real walking", prefs.antiCheat)
        hint("Steps from shaking the phone, or faster than 3.7 per second, are rejected, and the counter's steps must be confirmed by the motion check.")
        gpsSwitch = switch("Strict GPS: only count steps while GPS confirms you're moving", prefs.strictGps)
        hint("Steps count only at 2–20 km/h, and never more than distance ÷ 30 cm. Indoors, at home or on a treadmill nothing counts. Uses more battery.")
        routeSwitch = switch("Record where I walk (map with times for every day)", prefs.recordRoute)
        hint("Saved only on this phone. The map itself loads from the internet when you open it.")
        body.addView(act.label("Stride length in cm (for distance)", 14f, C.SUB), lp(12))
        strideEdit = numberEdit(prefs.strideCm)
        body.addView(strideEdit, lp(0))
        body.addView(act.pill("🔋  Allow background running") { act.requestBatteryExemption() }, lp(12))
        hint(StepService.instance?.summary()?.let { "Sensors: $it" } ?: "Sensors are picked when tracking starts.")

        val scroll = ScrollView(act)
        scroll.addView(body)
        AlertDialog.Builder(act)
            .setTitle("Settings")
            .setView(scroll)
            .setPositiveButton("Save") { _, _ -> save() }
            .setNegativeButton("Cancel", null)
            .show()
        handler.postDelayed({ ready = true }, 700L)
    }

    private fun save() {
        val g = goalEdit.text.toString().filter { it.isDigit() }.take(7).toIntOrNull()
        if (g != null && g >= 100) prefs.goal = g
        prefs.soundOn = soundSwitch.isChecked
        prefs.volume = volume.progress
        for (t in tiers) {
            prefs.setTier(
                t.index, t.sw.isChecked, parse(t.every, Prefs.TIERS[t.index].every),
                Sounds.CHOICES[t.sound.selectedItemPosition].first
            )
        }
        prefs.pitchMode = pitchButtons.indexOfFirst { it.isChecked }.coerceAtLeast(0)
        prefs.strictGps = gpsSwitch.isChecked
        prefs.recordRoute = routeSwitch.isChecked
        prefs.milestoneOn = milestoneSwitch.isChecked
        prefs.fanfareOn = fanfareSwitch.isChecked
        prefs.instantScreenOff = instantSwitch.isChecked
        prefs.antiCheat = antiCheatSwitch.isChecked
        prefs.liveSource = sourceButtons.indexOfFirst { it.isChecked }.coerceAtLeast(0)
        prefs.strideCm = parse(strideEdit, prefs.strideCm)
        val wasTracking = prefs.trackingOn
        prefs.trackingOn = trackingSwitch.isChecked
        act.onSettingsSaved(wasTracking)
    }
}
