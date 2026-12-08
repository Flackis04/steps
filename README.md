# StepPop 👣

A step counter for Android that plays a satisfying sound as you walk, including when the phone is locked in your pocket. It shows months of progress at a glance and keeps a daily food photo log.

- **Three sound tiers.** For example: *pop* every step, *coin* every 10 steps, *chime* every 100. You choose the interval and the sound for each tier. When tiers land on the same step, only the biggest one plays.
- **Combos.** Steps without a pause (over 2.6 s) build a live combo. The step sound climbs in pitch as the combo grows, combo levels (x25, x50, x100, x250, x500…) play a power-up, and a 100+ combo ends with a *ka-ching*. Your best combo today and all-time are saved.
- **Celebrations.** A level-up sound every 1,000 steps and a fanfare plus a notification when you hit your goal.
- **Overview.** Progress ring, streak, best streak, 30-day goal-hit rate and average, a 6-month calendar heatmap, the last 14 days, an hourly chart, monthly averages and a 30-day food photo wall with each day's steps.
- **Food log.** Add photos from the camera or gallery at any time, also to past days. Each photo's own capture time is kept.
- Requires Android 8 or newer. No account, no internet, no ads. Everything stays on your phone.

---

## Install it (pick one)

### A. With Android Studio on your PC (most direct)
1. Install **Android Studio** (free): https://developer.android.com/studio
2. Unzip `StepPop.zip`, then in Android Studio choose **File → Open** and pick the `StepPop` folder. Wait for "Gradle sync" to finish. The first time, it downloads the Android SDK, which takes a few minutes.
3. On your phone, turn on USB debugging: **Settings → About phone → tap "Build number" 7 times**, then **Settings → System → Developer options → USB debugging = on**.
4. Plug the phone into the PC, accept the "Allow USB debugging?" prompt, and press the green **▶ Run** button in Android Studio. The app installs and opens.

If Android Studio offers to upgrade the "Android Gradle Plugin", you can say no. The project builds as-is.

### B. Let GitHub build the APK (no Android Studio)
1. Create a **private** repository on github.com and push this folder to it. Make sure the hidden `.github` folder is included:
   ```
   git init && git add . && git commit -m "StepPop" && git branch -M main
   git remote add origin https://github.com/<you>/steppop.git && git push -u origin main
   ```
2. Open the repo's **Actions** tab. The **Build APK** run starts by itself and takes about 5 minutes.
3. Open the finished run and download **StepPop-apk**. Unzip it to get `app-release.apk`.
4. Copy the APK to your phone and open it. Android will ask you to allow installing from that app (Files / Chrome).

Updates install over the old version and keep all your data, because every build is signed with the same key (`app/steppop.keystore`). Keep the repo private.

---

## First launch checklist (important for screen-off sounds)
1. Allow **Physical activity** (required for step counting) and **Notifications**.
2. Tap **Allow** on the "run in the background" card, which turns off battery optimisation for StepPop.
3. Some brands kill background apps aggressively. Also do this:
   - **Samsung:** Settings → Apps → StepPop → Battery → **Unrestricted**. Also remove StepPop from "Sleeping apps".
   - **Xiaomi / Redmi / POCO:** App info → **Autostart = on**, Battery saver = **No restrictions**.
   - **OnePlus / Oppo / Realme:** App info → Battery → **Allow background activity**.
4. Turn up **media volume**. The step sounds play on the media channel.

"Phone off" here means locked, with the screen off. That works. A fully powered-off phone can't count anything, but the hardware step counter keeps counting while the app is closed, and those steps are added the moment StepPop runs again.

---

## How the counting stays accurate
- **Daily totals come from the phone's hardware step counter.** This is a dedicated low-power motion chip running the manufacturer's tuned algorithm, the same source Google Fit and Samsung Health use. It counts continuously from boot, so no steps are lost even if Android stops the app. StepPop stores the counter position in the same database transaction as your steps, so a crash can never double-count or drop steps. Reboots are detected.
- **Instant sounds come from the hardware step detector** (one event per footfall), shown live on screen and reconciled with the counter by timestamp, so the total stays exact.
- **"Motion sensor" option / fallback:** StepPop's own accelerometer algorithm. It works regardless of phone orientation, uses an adaptive threshold, and has a cadence-aware refractory period so a single step's toe-off bump isn't counted twice. It needs 4 rhythmic steps before it starts counting (then back-fills them), which rejects bumps and shakes. Tested on simulated data: 98–100% for normal walking, running and walks with stops, zero false steps from 2 minutes of idle noise and 30 random bumps. Very soft, slow shuffling drops to about 95%.
- Instant sounds with the screen off keep the CPU awake while tracking. If your phone has a "wake-up" step detector, StepPop uses it instead and only wakes the CPU on steps. You can turn this off in Settings to save battery.

## Settings (⚙️ top right)
Daily goal · sound on/off · volume · the three sound tiers (on/off, every N steps, which sound, ▶ preview) · pitch mode (same / natural variation / melody / combo climb) · combo level-up sound · combo ka-ching · 1,000-step level-up · goal fanfare · "▶ Try it: 30 quick steps" demo · tracking on/off · instant sounds with screen off · sound trigger (hardware step detector vs motion sensor) · stride length (for km) · background-running shortcut.

## Project layout
```
app/src/main/java/app/steppop/
  StepService.kt        foreground service: sensors, counting, sounds, notification
  SoundBrain.kt         sound tiers, combos, pitch, milestones (pure Kotlin)
  AccelStepDetector.kt  accelerometer step algorithm (pure Kotlin)
  Sounds.kt             low-latency playback (SoundPool)
  Db.kt                 SQLite: days, hours, photos, counter position
  MainActivity.kt       dashboard
  DayDialog.kt          one day's details + photos
  SettingsDialog.kt     settings
  Views.kt              progress ring, bar charts, heatmap
  Photos.kt             photo import/rotation/thumbnails + camera file provider
app/src/main/res/raw/   the 14 sound effects (synthesised from scratch for this app)
```
Build setup: Gradle 8.11.1 · Android Gradle Plugin 8.7.3 · Kotlin 2.0.21 · compileSdk/targetSdk 35 · minSdk 26 · no third-party libraries.

Step history is included in Android's cloud backup. Food photos are excluded because they would exceed the 25 MB backup limit. Phone-to-phone transfer copies everything.
