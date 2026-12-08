# AstroCam Premium

Native Android night-sky camera prototype for HONOR 400 and compatible Android devices.

## Build
GitHub Actions builds a debug APK on pushes to the default branch. Open **Actions → AstroCam Android APK → Artifacts** to download the generated APK.

## Current features
- Kotlin, Jetpack Compose and CameraX rear-camera preview/capture.
- Five automatic capture presets: Milky Way, Star Field, Star Trails, Nightscape, Moon & Planet.
- Timed multi-frame JPEG capture with progress and estimated remaining time.
- On-device frame registration using small translational shifts, followed by a trimmed temporal mean to reduce isolated frame noise.
- Star Trails mode preserves the unaligned frames and combines bright pixels to retain trails.
- Basic color/brightness enhancement and JPEG export to Pictures/AstroCam.
- Adaptive image downsampling to limit memory use on high-resolution camera modes.
- Gallery thumbnails, tap-to-open image viewing and capture-session history.
- Optional preservation of original JPEG frames.
- Camera2 capability report (manual sensor / RAW support, reported exposure and ISO ranges).
- ZIP backup/restore containing app preferences, capture history, processed photos and saved original JPEG frames.
- Offline operation; no AI service, account or network permission is required.

## Important limitations
This is still a computational night-camera prototype, not a replacement for a dedicated astronomy camera or telescope. Frame registration currently estimates **translation only**; it does not correct rotation, lens distortion, field rotation or perspective. The stack is a trimmed mean, not a full calibrated sigma-clipping pipeline. Star Trails is a simple brightest-pixel composite and does not yet subtract dark frames or model the sky background.

The app currently captures JPEG through CameraX. The camera capability screen reports whether Android advertises RAW and manual-sensor support, but RAW/DNG capture and full per-frame manual shutter/ISO control are not yet implemented. CameraX JPEG capture uses exposure behavior exposed by the device and does not guarantee long shutter times. Output is downsampled for thermal and memory safety; standard-resolution JPEG input is processed at roughly one-quarter linear resolution, while very high-resolution input is downsampled more aggressively.

Only a physical HONOR 400 test can confirm which controls its firmware exposes to third-party apps. Image quality depends on the phone camera, tripod stability, sky darkness, weather and light pollution. The app cannot create telescope-grade detail of distant galaxies.

## Backup
ZIP export includes preferences, the app's capture history, processed AstroCam photos and saved original frames. Restore imports these into the device's Pictures/AstroCam folder. It does not back up unrelated device photos.
