# AstroCam Premium

Native Android astrophotography camera for HONOR 400.

## Build
GitHub Actions builds a debug APK on every push to main. Download it from the workflow run's Artifacts section.

## Current implementation
- Kotlin + Jetpack Compose + CameraX
- Automatic capture workflow with progress and ETA
- Milky Way, Star Field, Star Trails, Nightscape and Moon modes
- Local gallery and session metadata
- On-device automatic image enhancement and multi-frame blend
- No AI/API dependency; works offline
- Camera capability-aware controls and graceful fallbacks

Astrophotography quality depends on the camera capabilities exposed by the device, sky conditions, tripod stability and light pollution. This app does not promise telescope-grade galaxy detail.
