# Destroyed Rooms Camera — native Android

Native Kotlin port of the web app (`../index.html`, `../live.html`). No WebView, no p5.js.

## Build

Open this `android/` folder in Android Studio, or:

```sh
./gradlew installDebug        # debug build on a connected device
./gradlew assembleRelease     # R8-minified APK, signed with the debug key (replace before publishing)
./gradlew testDebugUnitTest   # pixel-exact parity test against the web algorithm
```

Requires Android 10 (API 29) or newer.

## How it works

| Web version | Native version |
|---|---|
| p5.js / canvas `drawImage` for every tile, on the main thread | One OpenGL ES fragment shader pass per frame (`gl/SliceRenderer.kt`) |
| `getUserMedia` video → canvas | CameraX → `SurfaceTexture` (external OES texture, zero-copy) |
| `MediaRecorder` on `canvas.captureStream()` (WebM) | Hardware H.264 encoder fed straight from GL + AAC audio → MP4 (`media/VideoRecorder.kt`) |
| Photos capped at 900 px wide | Stills up to 2560 px; export uses a separable lookup-table remap across all cores (`effect/SliceBitmapEffect.kt`) |
| Redraws every animation frame | Redraws only when a camera frame arrives or a setting changes |

Effect settings are in *reference pixels* (the image treated as 900 px wide, like the web preview), so the
live preview, the recorded video and the exported photo look the same at any resolution. Column and row
offsets are a percentage of the image size.

Photos are saved to `Pictures/DestroyedRooms`, videos to `Movies/DestroyedRooms`. Neither needs a storage
permission.
