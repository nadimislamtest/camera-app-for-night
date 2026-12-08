# AstroCam Premium

Native Android night-sky camera prototype for HONOR 400 and compatible Android devices.

## Build
GitHub Actions builds a debug APK on pushes to the default branch. Open **Actions → AstroCam Android APK → Artifacts** to download the generated APK.

## Implemented
- Kotlin, Jetpack Compose and CameraX rear-camera preview/capture.
- Five automatic capture presets: Milky Way, Star Field, Star Trails, Nightscape, Moon & Planet.
- Timed multi-frame JPEG capture with progress and estimated remaining time.
- On-device multi-frame pixel blend, basic output enhancement and JPEG export to Pictures/AstroCam.
- Optional preservation of original captured JPEG frames.
- Gallery view for images saved by AstroCam.
- Camera2 capability report (manual sensor / RAW support, reported exposure and ISO ranges).
- Persistent preferences and JSON export/restore for app settings.
- Offline operation; no AI service, account or network permission is required.

## Important processing limitations
This version does **not** yet perform star detection and geometric frame registration, true long-exposure RAW/DNG acquisition, dark-frame calibration, sigma-clipping rejection, sky/foreground masking, or calibrated astronomical color/noise processing. The current Star Trails preset uses a simple brightest-pixel composite; it is not a precision star-trail renderer. CameraX JPEG capture uses the exposure behavior exposed by the device and does not guarantee long shutter times.

The camera capability screen reports what Android exposes for the selected rear camera, but only a physical HONOR 400 test can confirm which controls its firmware actually makes available to third-party apps. Image quality depends on the phone camera, tripod stability, sky darkness, weather and light pollution. This app cannot create telescope-grade detail of distant galaxies.

## Backup
Settings export/restore currently covers preferences only. Photos and original frames remain in the device's Pictures/AstroCam folder and are not included in the JSON settings backup.
