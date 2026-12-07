# Device Pulse

Native Android device dashboard with a neo-brutalist layout and liquid-glass inspired temperature card.

## What it shows

- Best-effort CPU, GPU, battery, and other thermal-zone temperatures.
- Android thermal throttling status and thermal headroom when the Android version provides them.
- Battery charge level and charging state.
- Approximate RAM availability and internal storage usage.
- Device model, Android release, and API level.
- Automatic local crash reports in `Download/Log Crash Dev` on Android 10 and later.

## Temperature limits

Android does not expose exact CPU/GPU sensor readings to ordinary apps on every phone. The app tries common readable thermal-zone files without root. If a vendor hides those files, the CPU/GPU values show as unavailable; the app still displays Android's thermal status, thermal headroom, and battery temperature when available. Thermal headroom is a system estimate, not a temperature in degrees.

## Crash log behavior

Uncaught Java/Kotlin exceptions are written locally and exported to `Download/Log Crash Dev`. On Android 11 and later, the app also checks Android's historical process exit records on startup and saves available crash, native-crash, or ANR traces. Android may not provide a trace for every event. On Android 9 and older, logs use the app-specific external Downloads directory because public Downloads access works differently on those versions.

The app asks for no broad storage permission and sends no telemetry. If a crash occurs before the system is ready to export a file, it keeps the report internally and retries on the next launch.

## Build

Open this folder in Android Studio, or use Gradle 8.13 with JDK 17:

```sh
gradle --no-daemon :app:assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. A GitHub Actions workflow builds and uploads it on pushes, pull requests, and manual runs.

If this project folder is the GitHub repository root, `.github/workflows/android-build.yml` runs the build. If you push the whole workspace repository, the root workflow at `.github/workflows/device-pulse-android.yml` builds this subfolder and uploads the same APK artifact.
