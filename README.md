# AstroCam Premium 2.0

Native Android night-sky camera for HONOR 400 and compatible Android devices. The app works on-device and does not require an account, cloud service or network permission.

## Build
GitHub Actions builds a debug APK on pushes to the default branch. Open **Actions → AstroCam Android APK → Artifacts**.

## Capture
- Five presets: Milky Way, Star Field, Star Trails, Nightscape, Moon & Planet.
- Configurable 3–30 frame JPEG stacks, interval and self-timer.
- RAW-capable devices can capture a burst of up to 10 full-resolution DNG + JPEG pairs per session. DNG originals are preserved in Pictures/AstroCam; the paired JPEG frames are aligned and stacked to produce the preview/result.
- Manual ISO, sensor exposure time, focus and white balance when the active camera advertises the relevant Camera2 capability.
- Zoom, exposure compensation, torch, tap-to-focus and composition grid.
- Camera2 capability report for rear cameras, including manual sensor and RAW capability, ISO/exposure ranges, focal length, JPEG size, focus distance and stabilization metadata.

## On-device processing
- Translation plus limited rotation registration (search range ±3°) for star-field stacks.
- Robust temporal averaging to reduce transient noise and outliers.
- Brightest-pixel RGB composite for Star Trails.
- Adaptive aggregate-memory budget based on frame count and sensor resolution.
- Finishing pass with edge-aware noise reduction, isolated hot-pixel suppression, sharpening, contrast, saturation and black/white-point controls.
- Image Processing Studio sliders are saved in preferences and included in ZIP backup/restore.
- JPEG output saved to Pictures/AstroCam.

## Calibration and storage
- Lens-covered dark-frame capture with ISO/exposure matching and basic JPEG-domain subtraction.
- Optional preservation of original JPEG frames.
- Gallery, capture history and ZIP backup/restore of settings, sessions, processed photos, original frames and saved dark-frame calibration.
- DNG files are stored as originals and included when the platform exposes them through the AstroCam media collection.

## Important limitations
- RAW burst capture preserves multiple DNG files, but **does not yet perform native DNG/RAW sensor-domain stacking**. The processed stack uses the paired JPEG outputs. A proper RAW stack requires a DNG/RAW decoder and sensor-level calibration pipeline.
- Dark-frame subtraction is JPEG-domain subtraction, not calibrated RAW dark-current correction.
- Registration is limited to translation and small rotation; there is no full field-rotation, lens-distortion or perspective correction.
- No automatic sky/foreground segmentation or horizon mask, calibrated sensor hot-pixel map, full RAW-domain calibration, or professional parametric curves editor yet. The finishing controls are a practical JPEG-domain toolset, not a replacement for a desktop RAW editor.
- CameraX/Camera2 features depend on what the phone firmware exposes to third-party apps. A successful build does not confirm real-device camera behavior; physical HONOR 400 testing is still required.
- Image quality depends on the selected camera, tripod stability, exposure limits, sky darkness, weather and light pollution. This app cannot create telescope-grade detail.

## Backup
ZIP export includes app preferences, capture history, processed AstroCam photos, saved original frames and dark-frame calibration. Restore imports supported photos into Pictures/AstroCam.