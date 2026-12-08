package app.steppop

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import kotlin.math.max
import kotlin.math.min

/**
 * Foreground service that counts steps and plays the sounds, also with the screen off.
 *
 * Accuracy strategy:
 *  - Counting uses the phone's HARDWARE STEP COUNTER (a low-power motion chip with the maker's tuned
 *    algorithm, the same source Google Fit / Samsung Health use). It counts even when this app isn't
 *    running, so no steps are lost if Android kills the app: the gap is added on restart.
 *  - Instant feedback uses the hardware STEP DETECTOR (one event per step) or, if chosen, our own
 *    accelerometer algorithm. Those live steps are shown immediately and reconciled against the
 *    counter by timestamp, so the total stays exact.
 *  - Phones without step hardware fall back to the accelerometer algorithm for counting too.
 */
class StepService : Service(), SensorEventListener {

    enum class Src { COUNTER, DETECTOR, MOTION, NONE }

    companion object {
        private const val NOTIF_ID = 1
        private const val GOAL_NOTIF_ID = 2
        private const val CH_TRACK = "tracking"
        private const val CH_GOAL = "goal"
        private const val FLUSH_MS = 15_000L
        private const val NOTIF_MIN_MS = 2_000L

        var instance: StepService? = null
            private set

        fun hasPermission(ctx: Context): Boolean =
            Build.VERSION.SDK_INT < 29 ||
                ctx.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) ==
                PackageManager.PERMISSION_GRANTED

        fun start(ctx: Context): Boolean {
            if (!hasPermission(ctx)) return false
            return try {
                ctx.startForegroundService(Intent(ctx, StepService::class.java))
                true
            } catch (e: Exception) {
                false
            }
        }

        fun hasLocation(ctx: Context): Boolean =
            ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

        /** Slowest and fastest movement that counts (2–20 km/h), and the shortest believable stride. */
        private const val MIN_SPEED = 0.55f
        private const val MAX_SPEED = 5.6f
        private const val MIN_STRIDE = 0.3f
        private const val MAX_BUDGET = 60f
        private const val VEHICLE_SPEED = 7f // m/s ≈ 25 km/h

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, StepService::class.java))
        }
    }

    private lateinit var prefs: Prefs
    private lateinit var db: Db
    private lateinit var sm: SensorManager
    private lateinit var nm: NotificationManager
    private lateinit var brain: SoundBrain
    private val main = Handler(Looper.getMainLooper())
    private var started = false

    private var countSrc = Src.NONE
    private var liveSrc = Src.NONE
    private var detectorSensor: Sensor? = null
    private var accel: AccelStepDetector? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var blipLock: PowerManager.WakeLock? = null
    private var holdBlip = false

    private var goal = 10000
    private var volume = 0.8f
    private var day = 0L
    private var counted = 0
    private val pendingHours = IntArray(24)
    private var pendingTotal = 0
    private var savedBestCombo = 0
    private var lastCounter = -1L
    private var savedCounter = -1L
    private var lastBoot = -1
    private var savedBoot = -1
    private var lastCounterTs = 0L
    private var verifiedPool = 0
    private var firstCounterEvent = true
    private var antiCheat = true

    // Strict GPS
    private var gpsOn = false
    private var strict = false
    private var lastSaved: Location? = null
    private var lastSavedMs = 0L
    private var lastWalkStepMs = Long.MIN_VALUE / 2
    /** Set while GPS shows vehicle speed (and 45 s after, to cover stops at red lights / bus stops). */
    private var inVehicleUntilMs = 0L
    private var gpsBudget = 0f
    private var gpsSpeed = 0f
    private var lastFix: Location? = null
    private var lastFixMs = 0L
    private var lm: LocationManager? = null
    private val locListener = object : LocationListener {
        override fun onLocationChanged(location: Location) { onFix(location) }
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("old API")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }
    private val liveTs = java.util.ArrayDeque<Long>()
    private var lastNotifMs = 0L
    private var notifQueued = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        db = Db.get(this)
        sm = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        createChannels()
        goal = prefs.goal
        volume = prefs.volumeGain()
        brain = SoundBrain(prefs.soundConfig())
        day = Days.today()
        val row = db.day(day)
        counted = row?.steps ?: 0
        savedBestCombo = row?.bestCombo ?: 0
        brain.startDay(counted, prefs.celebratedDay == day, savedBestCombo)
        lastCounter = db.meta("last_counter", -1L)
        savedCounter = lastCounter
        lastBoot = db.meta("last_boot", -1L).toInt()
        savedBoot = lastBoot
        if (!goForeground()) {
            stopSelf()
            return
        }
        started = true
        instance = this
        Sounds.init(this)
        registerSensors()
        publish()
        main.postDelayed(flushTick, FLUSH_MS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!started) {
            stopSelf()
            return START_NOT_STICKY
        }
        goForeground()
        return START_STICKY
    }

    override fun onDestroy() {
        if (started) {
            main.removeCallbacksAndMessages(null)
            sm.unregisterListener(this)
            stopGps()
            flush()
            releaseLocks()
            Live.running = false
            Live.changed()
        }
        if (instance === this) instance = null
        super.onDestroy()
    }

    /** Called by the settings screen after saving. */
    fun reloadSettings() {
        if (!started) return
        rollIfNeeded()
        val oldGoal = goal
        goal = prefs.goal
        volume = prefs.volumeGain()
        brain.cfg = prefs.soundConfig()
        if (goal != oldGoal) {
            db.setGoal(day, goal)
            val total = displayTotal()
            if (total < goal) {
                brain.goalChanged(total, goal)
                if (prefs.celebratedDay == day) prefs.celebratedDay = -1L
            }
        }
        goForeground()
        registerSensors()
        afterChange()
    }

    fun summary(): String = sensorLabel()

    // ------------------------------------------------------------------ sensors

    private fun registerSensors() {
        sm.unregisterListener(this)
        accel = null
        val counter = sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
        val instant = prefs.soundOn && prefs.instantScreenOff
        detectorSensor = (if (instant) sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR, true) else null)
            ?: sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
        val accSensor = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        antiCheat = prefs.antiCheat

        countSrc = when {
            counter != null -> Src.COUNTER
            detectorSensor != null -> Src.DETECTOR
            accSensor != null -> Src.MOTION
            else -> Src.NONE
        }
        liveSrc = when {
            prefs.liveSource == Prefs.SOURCE_MOTION && accSensor != null -> Src.MOTION
            detectorSensor != null -> Src.DETECTOR
            accSensor != null -> Src.MOTION
            else -> Src.NONE
        }

        if (counter != null) {
            sm.registerListener(this, counter, SensorManager.SENSOR_DELAY_NORMAL, 0)
        }
        val det = detectorSensor
        if (det != null && (liveSrc == Src.DETECTOR || countSrc == Src.DETECTOR)) {
            sm.registerListener(this, det, SensorManager.SENSOR_DELAY_FASTEST, 0)
        }
        val verify = antiCheat && countSrc == Src.COUNTER
        if (accSensor != null && (liveSrc == Src.MOTION || countSrc == Src.MOTION || verify)) {
            accel = AccelStepDetector({ ts, _ -> onMotionStep(ts) }, { ts -> onFootfall(ts) })
            sm.registerListener(this, accSensor, 10_000, 0) // 100 Hz for minimal delay
        }
        updateLocks()
        startGps()
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_STEP_COUNTER -> onCounter(event.values[0].toLong(), event.timestamp)
            Sensor.TYPE_STEP_DETECTOR -> onDetector(event.timestamp)
            Sensor.TYPE_ACCELEROMETER ->
                accel?.feed(event.timestamp, event.values[0], event.values[1], event.values[2])
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun onDetector(ts: Long) {
        rollIfNeeded()
        if (accel == null) lastWalkStepMs = SystemClock.elapsedRealtime()
        if (countSrc == Src.DETECTOR) addCounted(gate(1))
        if (liveSrc == Src.DETECTOR) {
            liveStep(ts)
            soundStep()
        }
        afterChange()
    }

    /** A confirmed walking step from the motion check (counts). */
    private fun onMotionStep(ts: Long) {
        rollIfNeeded()
        lastWalkStepMs = SystemClock.elapsedRealtime()
        if (countSrc == Src.MOTION) addCounted(gate(1))
        if (countSrc == Src.COUNTER) verifiedPool = (verifiedPool + 1).coerceAtMost(400)
        if (liveSrc == Src.MOTION) liveStep(ts)
        afterChange()
    }

    /** Instant, on every footfall including the first ones: the step sound. */
    private fun onFootfall(ts: Long) {
        if (liveSrc == Src.MOTION) soundStep()
    }

    private fun onCounter(value: Long, ts: Long) {
        rollIfNeeded()
        val boot = bootCount()
        val delta: Long = when {
            lastCounter < 0L -> 0L // first run: start from here
            boot >= 0 && lastBoot >= 0 && boot != lastBoot -> value // phone rebooted
            value < lastCounter -> value // counter reset
            else -> value - lastCounter
        }
        lastCounter = value
        lastBoot = boot
        if (ts > lastCounterTs) lastCounterTs = ts
        // Live steps up to the counter's timestamp are now included in its value.
        while (liveTs.isNotEmpty() && liveTs.peekFirst()!! <= lastCounterTs) liveTs.pollFirst()
        var d = if (delta in 1L..100_000L) delta.toInt() else 0
        // Anti-cheat: accept counter steps only as far as the motion check confirmed real walking
        // (small slack for the few steps it can miss). Steps taken while the app wasn't running
        // (first event after a restart) can't be checked and are accepted.
        if (d > 0 && antiCheat && accel != null && !firstCounterEvent) {
            val allowed = verifiedPool + 3 + verifiedPool / 20
            if (d > allowed) d = allowed
            verifiedPool = (verifiedPool - d).coerceAtLeast(0)
        }
        firstCounterEvent = false
        d = gate(d)
        if (d > 0) {
            addCounted(d)
            if (liveSrc == Src.NONE) play(brain.onSteps(SystemClock.elapsedRealtime(), d))
        }
        afterChange()
    }

    /** Shows a step on screen right away, until the hardware counter confirms it. */
    private fun liveStep(ts: Long) {
        if (countSrc == Src.COUNTER && ts > lastCounterTs && (!strict || gpsMoving())) {
            liveTs.addLast(ts)
            while (liveTs.size > 2000) liveTs.pollFirst()
        }
    }

    private fun soundStep() {
        // Strict GPS indoors (no fix): nothing can count there, so stay silent too (bed, sofa, desk).
        if (strict && (lastFix == null || SystemClock.elapsedRealtime() - lastFixMs > 10_000L)) return
        // In a bus/car/train: bumps and vibrations are not steps, so no sounds.
        if (inVehicle()) return
        if (holdBlip) blipLock?.acquire(4_000L)
        play(brain.onStep(SystemClock.elapsedRealtime()))
        main.removeCallbacks(comboCheck)
        main.postDelayed(comboCheck, SoundBrain.COMBO_GAP_MS + 150L)
        publish()
    }

    // ------------------------------------------------------------------ strict GPS

    private fun startGps() {
        stopGps()
        gpsOn = prefs.wantsGps() && hasLocation(this)
        strict = gpsOn && prefs.strictGps
        if (!gpsOn) return
        val m = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        lm = m
        try {
            m.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, locListener, Looper.getMainLooper())
        } catch (e: Exception) {
            gpsOn = false
            strict = false
        }
    }

    private fun stopGps() {
        try {
            lm?.removeUpdates(locListener)
        } catch (e: Exception) {
        }
        lm = null
    }

    /**
     * Each GPS fix earns a step budget of distance ÷ 30 cm, but only at 2–20 km/h with a good fix.
     * Steps are only counted while budget is left, so shaking, standing still or riding in a car/bus
     * can't add steps.
     */
    private fun onFix(l: Location) {
        val prev = lastFix
        val dt = if (prev != null) (l.elapsedRealtimeNanos - prev.elapsedRealtimeNanos) / 1e9f else 0f
        val speed = if (l.hasSpeed()) l.speed else if (prev != null && dt > 0f) prev.distanceTo(l) / dt else 0f
        val good = l.hasAccuracy() && l.accuracy <= 30f
        if (good && speed > VEHICLE_SPEED) inVehicleUntilMs = SystemClock.elapsedRealtime() + 45_000L
        gpsSpeed = if (good) speed else 0f
        if (good && dt > 0f && dt <= 10f && speed in MIN_SPEED..MAX_SPEED) {
            gpsBudget = min(gpsBudget + speed * dt / MIN_STRIDE, MAX_BUDGET)
        } else if (speed > MAX_SPEED) {
            gpsBudget = 0f
        }
        lastFix = l
        lastFixMs = SystemClock.elapsedRealtime()
        // Route map = walking only: a confirmed walking step in the last 5 s AND walking/running speed.
        // Cars, buses, trains and bikes move without steps (or too fast), so they're never drawn.
        val walkingNow = SystemClock.elapsedRealtime() - lastWalkStepMs < 5_000L && !inVehicle()
        if (prefs.recordRoute && good && walkingNow && speed in 0.3f..MAX_SPEED) saveRoutePoint(l)
        publish()
    }

    /** Stores a map point every 15 m moved (or every 5 min), so standing still doesn't add jitter. */
    private fun saveRoutePoint(l: Location) {
        val prev = lastSaved
        val now = SystemClock.elapsedRealtime()
        if (prev != null && prev.distanceTo(l) < 15f && now - lastSavedMs < 300_000L) return
        if (prev != null && prev.distanceTo(l) < 15f) {
            lastSavedMs = now
            return
        }
        try {
            db.addTrackPoint(Days.today(), System.currentTimeMillis(), l.latitude, l.longitude)
            lastSaved = l
            lastSavedMs = now
        } catch (e: Exception) {
        }
    }

    private fun inVehicle(): Boolean = gpsOn && SystemClock.elapsedRealtime() < inVehicleUntilMs

    private fun gpsMoving(): Boolean =
        SystemClock.elapsedRealtime() - lastFixMs < 10_000L && gpsSpeed in MIN_SPEED..MAX_SPEED

    /** Strict GPS gate: how many of [n] steps may count. */
    private fun gate(n: Int): Int {
        if (gpsOn && inVehicle()) return 0
        if (!strict || n <= 0) return n
        val ok = min(n, gpsBudget.toInt())
        gpsBudget -= ok
        return ok
    }

    private fun gpsStatus(): String {
        if (!prefs.wantsGps()) return ""
        if (!gpsOn) return "GPS needs location permission"
        if (!strict) return if (lastFix != null) "GPS ✓ recording your route" else "Waiting for GPS to record your route"
        val age = SystemClock.elapsedRealtime() - lastFixMs
        return when {
            inVehicle() -> "GPS: in a vehicle · not counting, no sounds"
            lastFix == null || age > 10_000L -> "Waiting for GPS · steps count outdoors only"
            gpsSpeed > MAX_SPEED -> "GPS: too fast (vehicle?) · not counting"
            gpsSpeed < MIN_SPEED -> "GPS: standing still · not counting"
            else -> String.format(java.util.Locale.getDefault(), "GPS ✓ moving %.1f km/h", gpsSpeed * 3.6f)
        }
    }

    private fun addCounted(n: Int) {
        counted += n
        pendingTotal += n
        pendingHours[Days.hourNow()] += n
    }

    private fun displayTotal(): Int = counted + liveTs.size

    private fun afterChange() {
        val total = displayTotal()
        val wasCelebrated = brain.goalCelebrated
        play(brain.onTotal(total, goal))
        if (!wasCelebrated && brain.goalCelebrated) {
            prefs.celebratedDay = day
            postGoalNotification(total)
        }
        publish()
    }

    private val comboCheck = Runnable {
        play(brain.checkBreak(SystemClock.elapsedRealtime()))
        publish()
    }

    private fun play(cue: SoundBrain.Cue?) {
        if (cue == null) return
        if (holdBlip) blipLock?.acquire(4_000L)
        Sounds.play(cue.sound, volume, cue.rate, cue.priority)
    }

    private fun bootCount(): Int =
        try {
            Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1)
        } catch (e: Exception) {
            -1
        }

    // ------------------------------------------------------------- wake locks

    private fun updateLocks() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val instant = prefs.soundOn && prefs.instantScreenOff
        val wakeUpDetector = liveSrc == Src.DETECTOR && detectorSensor?.isWakeUpSensor == true
        // Software counting needs the CPU awake. Instant sounds do too, unless the step detector is
        // a "wake-up" sensor, which wakes the CPU by itself on each step.
        val needHold = accel != null || countSrc == Src.MOTION || (instant && !wakeUpDetector)
        holdBlip = instant && wakeUpDetector
        if (needHold) {
            if (wakeLock == null) {
                val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "StepPop:live")
                wl.setReferenceCounted(false)
                wl.acquire()
                wakeLock = wl
            }
        } else {
            wakeLock?.let { if (it.isHeld) it.release() }
            wakeLock = null
        }
        if (blipLock == null) {
            val bl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "StepPop:sound")
            bl.setReferenceCounted(false)
            blipLock = bl
        }
    }

    private fun releaseLocks() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        blipLock?.let { if (it.isHeld) it.release() }
    }

    // ------------------------------------------------------------ persistence

    private val flushTick = object : Runnable {
        override fun run() {
            rollIfNeeded()
            flush()
            publish()
            main.postDelayed(this, FLUSH_MS)
        }
    }

    private fun rollIfNeeded() {
        val today = Days.today()
        if (today == day) return
        flush()
        day = today
        val row = db.day(today)
        counted = row?.steps ?: 0
        savedBestCombo = row?.bestCombo ?: 0
        liveTs.clear()
        brain.startDay(counted, prefs.celebratedDay == today, savedBestCombo)
        db.setGoal(today, goal)
    }

    private fun flush() {
        val best = brain.bestComboToday
        if (pendingTotal == 0 && best <= savedBestCombo && lastCounter == savedCounter && lastBoot == savedBoot) return
        try {
            db.flushSteps(day, pendingHours, pendingTotal, goal, best, lastCounter, lastBoot)
            pendingHours.fill(0)
            pendingTotal = 0
            savedBestCombo = best
            savedCounter = lastCounter
            savedBoot = lastBoot
            if (best > prefs.bestComboEver) prefs.bestComboEver = best
        } catch (e: Exception) {
            // keep the pending values and try again on the next tick
        }
    }

    // ---------------------------------------------------------- notifications

    private fun publish() {
        Live.running = true
        Live.day = day
        Live.total = displayTotal()
        Live.combo = brain.combo
        Live.bestComboToday = brain.bestComboToday
        Live.pendingHours = pendingHours.copyOf()
        Live.liveExtra = liveTs.size
        Live.sensorLabel = sensorLabel()
        Live.gpsStatus = gpsStatus()
        Live.changed()
        queueNotification()
    }

    private val notifRunnable = Runnable {
        notifQueued = false
        lastNotifMs = SystemClock.elapsedRealtime()
        try {
            nm.notify(NOTIF_ID, buildNotification())
        } catch (e: Exception) {
        }
    }

    private fun queueNotification() {
        if (notifQueued) return
        notifQueued = true
        val wait = max(0L, NOTIF_MIN_MS - (SystemClock.elapsedRealtime() - lastNotifMs))
        main.postDelayed(notifRunnable, wait)
    }

    private fun goForeground(): Boolean =
        try {
            val n = buildNotification()
            val loc = prefs.wantsGps() && hasLocation(this)
            if (Build.VERSION.SDK_INT >= 29) {
                var type = if (loc) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
                if (Build.VERSION.SDK_INT >= 34) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH
                try {
                    if (type == 0) startForeground(NOTIF_ID, n) else startForeground(NOTIF_ID, n, type)
                } catch (e: Exception) {
                    // e.g. started at boot without location access: run without GPS for now
                    if (Build.VERSION.SDK_INT >= 34) {
                        startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH)
                    } else {
                        startForeground(NOTIF_ID, n)
                    }
                }
            } else {
                startForeground(NOTIF_ID, n)
            }
            true
        } catch (e: Exception) {
            false
        }

    private fun createChannels() {
        val track = NotificationChannel(CH_TRACK, "Step tracking", NotificationManager.IMPORTANCE_LOW)
        track.description = "Live step count while StepPop is tracking"
        track.setShowBadge(false)
        track.setSound(null, null)
        val goalCh = NotificationChannel(CH_GOAL, "Goal reached", NotificationManager.IMPORTANCE_DEFAULT)
        goalCh.description = "Celebrates when you hit your daily goal"
        goalCh.setSound(null, null)
        nm.createNotificationChannels(listOf(track, goalCh))
    }

    private fun openAppIntent(): PendingIntent =
        PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    private fun buildNotification(): Notification {
        val total = displayTotal()
        val pct = if (goal > 0) (total * 100L / goal).toInt() else 0
        val text = StringBuilder()
        if (total >= goal) text.append("Goal crushed! +").append(Days.num(total - goal))
        else text.append(Days.num(goal - total)).append(" to go · ").append(pct).append('%')
        if (brain.combo >= 10) text.append(" · Combo x").append(brain.combo)
        val b = Notification.Builder(this, CH_TRACK)
            .setSmallIcon(R.drawable.ic_stat_step)
            .setContentTitle("${Days.num(total)} / ${Days.num(goal)} steps")
            .setContentText(text.toString())
            .setProgress(goal, total.coerceAtMost(goal), false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setContentIntent(openAppIntent())
            .setCategory(Notification.CATEGORY_STATUS)
            .setColor(C.GREEN)
        if (Build.VERSION.SDK_INT >= 31) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return b.build()
    }

    private fun postGoalNotification(total: Int) {
        val n = Notification.Builder(this, CH_GOAL)
            .setSmallIcon(R.drawable.ic_stat_step)
            .setContentTitle("Goal crushed! 🎉")
            .setContentText("${Days.num(total)} steps today. Keep the streak alive!")
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .setColor(C.GOLD)
            .build()
        try {
            nm.notify(GOAL_NOTIF_ID, n)
        } catch (e: Exception) {
        }
    }

    private fun sensorLabel(): String {
        val count = when (countSrc) {
            Src.COUNTER -> "Hardware step counter"
            Src.DETECTOR -> "Hardware step detector"
            Src.MOTION -> "Motion sensor (software counting)"
            Src.NONE -> "No step sensor found"
        }
        val live = when (liveSrc) {
            Src.DETECTOR -> "step-detector chip"
            Src.MOTION -> "motion sensor"
            else -> "counter updates"
        }
        return if (countSrc == Src.MOTION || countSrc == Src.NONE) count else "$count · sounds from $live"
    }
}
