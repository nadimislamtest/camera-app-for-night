# AstroCam Premium

Native Android night-sky camera prototype for HONOR 400 and compatible Android devices.

## Build
GitHub Actions builds a debug APK on pushes to the default branch. Open **Actions → AstroCam Android APK → Artifacts** to download the generated APK.

## Current features
- Kotlin, Jetpack Compose and CameraX rear-camera preview/capture.
- Five automatic capture presets: Milky Way, Star Field, Star Trails, Nightscape, Moon & Planet.
- Timed multi-frame JPEG capture with progress, estimated remaining time, configurable 3–30 frame stacks and 0/3/5/10-second self-timer.
- Live camera zoom, exposure-compensation, torch, manual ISO and sensor shutter-time controls where advertised by the active camera.
- Optional full-resolution RAW_SENSOR DNG + JPEG capture through CameraX RAW_JPEG output when the selected camera advertises support; RAW mode captures one full-resolution still, while JPEG mode retains multi-frame stacking.
- Lens-covered dark-frame capture at the selected manual ISO/shutter and basic per-pixel dark-frame subtraction when calibration settings match.
- Rotation-aware star registration: coarse translation plus limited small-angle field-rotation correction before stacking.
- Tap-to-focus and metering on the live preview.
- On-device frame registration using small translational shifts, followed by a trimmed temporal mean to reduce isolated frame noise.
- Star Trails mode preserves unaligned frames and selects the brightest source pixel by luminance, preserving natural RGB color instead of independently maximizing each color channel.
- Adaptive processing resolution reduces memory pressure for large custom stacks.
- Basic color/brightness enhancement and JPEG export to Pictures/AstroCam.
- Adaptive image downsampling to limit memory use on high-resolution camera modes.
- Gallery thumbnails, tap-to-open image viewing and capture-session history.
- Optional preservation of original JPEG frames.
- Camera2 capability report (manual sensor / RAW support, reported exposure and ISO ranges).
- ZIP backup/restore containing app preferences, capture history, processed photos and saved original JPEG frames.
- Offline operation; no AI service, account or network permission is required.

## Important limitations
This is still a computational night-camera prototype, not a replacement for a dedicated astronomy camera or telescope. Frame registration currently estimates **translation only**; it does not correct rotation, lens distortion, field rotation or perspective. The stack is a trimmed mean, not a full calibrated sigma-clipping pipeline. Star Trails is a simple brightest-pixel composite and does not yet subtract dark frames or model the sky background.

The app uses CameraX 1.7.0. Manual ISO/shutter is applied through Camera2 interop only when MANUAL_SENSOR is advertised for the active lens. RAW+DNG is captured with CameraX RAW_JPEG only when that format is advertised by the active camera; RAW mode currently saves a single RAW+JPEG still rather than a multi-frame RAW stack. JPEG mode retains the multi-frame computational stack. Dark-frame subtraction is a basic JPEG-domain calibration and requires the lens to be fully covered and the exact ISO/shutter values to match; it is not equivalent to calibrated RAW dark-frame processing. Rotation correction currently searches a limited ±2° range and does not correct lens distortion, perspective, or large field rotation. CameraX and device firmware may clamp requested exposure values; only the captured result on a physical phone confirms what was actually applied. Output is downsampled for thermal and memory safety; standard-resolution JPEG input is processed at roughly one-quarter linear resolution, while very high-resolution input is downsampled more aggressively.

Only a physical HONOR 400 test can confirm which controls its firmware exposes to third-party apps. Image quality depends on the phone camera, tripod stability, sky darkness, weather and light pollution. The app cannot create telescope-grade detail of distant galaxies.

## Backup
ZIP export includes preferences, the app's capture history, processed AstroCam photos and saved original frames. Restore imports these into the device's Pictures/AstroCam folder. It does not back up unrelated device photos.
