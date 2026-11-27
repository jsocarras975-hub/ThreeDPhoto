# 3D Photo

Turn any photo into a 3D-effect picture. Pick a photo, tilt your phone (or
drag) to look around inside it, then export a wiggle GIF, a red/cyan
anaglyph, or a still PNG. Everything runs on-device — no account, no ads,
no tracking, no network permission.

## How it works

- **Smart cutout path** — when a photo has a clear main subject, ML Kit
  Subject Segmentation (on-device, model delivered by Google Play services)
  cuts the subject out and it floats over a blurred copy of the photo.
- **Depth mode (any image)** — landscapes, buildings, screenshots and flat
  graphics get a depth map estimated from the image itself: a vertical
  gradient (lower = nearer) combined with local detail/contrast and a mild
  center bias, split into near / mid / far layers that shift at different
  rates for the parallax.

Exports land in **Pictures/3DPhoto** in the gallery.

## Build

Debug APK is built by GitHub Actions (`.github/workflows/android.yml`):

```
./gradlew assembleDebug
```

- Package: `com.threedphoto.app`
- minSdk 26, targetSdk 34, compileSdk 36
- Kotlin, single activity, no root required.
