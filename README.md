# Lapse

Film a timelapse of yourself working, studying or practising, track the time, and watch your streaks grow. Android, Kotlin + Jetpack Compose. Everything stays on the phone.

## Features

**Recording**
- Press record and Lapse films a timelapse with the front or back camera.
- Recording only runs while the app is open. Leaving the app pauses the session.
- Every session is condensed to a clip of about 10 seconds.
- Storage stays small however long you record: frames are thinned automatically and the capture interval grows.
- Tags for every session (Study, Work, Practice, Reading, Coding, or your own).

**Timers**
- Stopwatch, goal timer (with overtime), and full Pomodoro (focus, short and long breaks, rounds, skip phase).
- Camera-off mode turns Lapse into a plain focus timer.
- Chime and vibration at goal and Pomodoro phase changes.

**Focus mode**
- Keeps the screen awake, dims it after 8 seconds (tap to wake), optional Do Not Disturb during sessions.

**Progress**
- Current and longest streak, today vs. daily goal, last 7 days bar chart.
- Heatmap of when you focus (weekday by hour).
- Profile: total focus, sessions, longest and average session, change vs. last month.
- Month calendar, cumulative focus over 30 days, time by tag.
- Optional daily nudge notification if you haven't logged a session.

**Sessions, editing and sharing**
- Gallery grid with durations, filter by tag.
- Editor: trim, speed (0.5x to 4x), timer overlay (3 styles, 4 corners, tag on or off), text and emoji stickers you can drag and resize.
- Export as MP4, share it, or save it to Movies/Lapse. Share a session as a PNG sticker card.
- Sessions stay private until you share them.

**Not included yet:** friends, feed, kudos, comments, study groups and cloud backup. These need a server (for example Firebase) and are planned as a second phase.

## Build

Push this folder to a GitHub repository. The workflow in `.github/workflows/build.yml` builds a debug APK on every push. Download it from the run's **Artifacts** section (Lapse-debug-apk).

To build locally, open the folder in Android Studio (it sets up the Gradle wrapper), or run `gradle :app:assembleDebug` with Gradle 8.9 and JDK 17.

Requires Android 10 (API 29) or newer.
