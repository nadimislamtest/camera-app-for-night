# AstroCam Premium 3.0

Native Android night-sky camera for HONOR 400 and compatible Android devices. Processing runs on-device; the app does not require an account or cloud service.

## Build
GitHub Actions builds a debug APK on pushes to `main`, `master`, and the v3 development branch. Open **Actions → AstroCam Android APK → Artifacts**.

## Capture
- Milky Way, Star Field, Star Trails, Nightscape, Moon & Planet presets.
- Configurable JPEG bursts and self-timer.
- When CameraX reports RAW+JPEG support, captures 3–4 full-resolution DNG/JPEG pairs per session. DNGs are preserved in Pictures/AstroCam.
- Manual ISO, shutter, focus and white balance only when advertised by the active Camera2 camera.
- Zoom, exposure compensation, torch, tap-to-focus, grid and camera capability report.

## RAW sensor pipeline
- Reads uncompressed, single-plane CFA DNG/TIFF data with 8- or 16-bit samples and strip storage.
- Applies black-level subtraction and matched dark-DNG subtraction in the Bayer sensor plane.
- Registers Bayer frames using even-pixel translation and coarse full-field rotation while preserving CFA parity.
- Robustly rejects extreme temporal outliers and averages sensor samples before demosaicing.
- Unsupported DNG compression/layouts fail explicitly; the app does not silently pretend a JPEG preview is RAW data. RAW capture may be unavailable on some camera modules.
- RAW dark calibration is only applied when the saved dark frame matches the current ISO and exposure settings.

## Image processing studio
- RGB and luminance histogram for the latest processed image.
- Linked RGB tone curve with adjustable shadow, dark and highlight points.
- Generic radial lens-distortion correction control.
- Conservative automatic sky-likelihood mask used to increase noise reduction in likely sky regions.
- Edge-aware denoise, hot-pixel heuristic, sharpening, contrast, saturation and black/white point.
- Settings are persisted and included in ZIP backup/restore.

## Star alignment and optics
- JPEG stack registration searches field rotation up to ±15°.
- RAW CFA registration uses a coarser ±10° search in 2° increments with even-pixel sampling to preserve Bayer colour planes.
- Radial correction is generic and user-adjustable; it is not a calibrated HONOR lens profile.

## Important limitations
- DNG support currently targets uncompressed single-plane CFA DNGs. Compressed/linear DNG variants, unusual CFA layouts, per-channel black-level maps and some manufacturer-specific tags may be rejected or need further support.
- The sky/foreground mask is a conservative colour-and-position heuristic, not semantic segmentation. It can misclassify blue foreground objects or unusual skies; manual horizon refinement is not yet available.
- Tone curves are linked across RGB channels; independent per-channel curves, draggable curve points and a full parametric editor are not yet implemented.
- Optical correction is generic radial correction, not lens-profile calibration or tangential distortion correction.
- Full-field rotation registration is a coarse search and can crop/soften edges; it is not equivalent to advanced astrometric registration.
- CameraX/Camera2 capabilities vary by phone firmware and active camera. A successful build does not confirm physical HONOR 400 behavior; real-device testing is still required.

## Gallery and backup
Gallery, capture history, ZIP backup/restore of preferences, sessions, processed photos, original frames and calibration files.
