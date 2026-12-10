# Changes from upstream

This repository is a fork of [codeg0blin/video-live-wallpaper](https://github.com/codeg0blin/video-live-wallpaper),
licensed under Apache-2.0. It starts from upstream's tag `v1.3.0` (commit `c0a77b9`).

This file states which files were changed and why, as the licence asks. `LICENSE`, `NOTICE` and upstream's
copyright and attribution notices are kept.

## Why this fork exists

A personal build with three aims: declare no permissions, ship no code beyond the app's own and Kotlin's
standard library, and play one muted, looping clip at the lowest battery cost that can be measured.

## What was removed, and why

| Removed | Why |
| --- | --- |
| `READ_EXTERNAL_STORAGE` and `READ_MEDIA_VIDEO` permissions | Never used. Files come from the system picker, which needs no permission. |
| Playback speed slider | The clip always plays at normal speed. This also removes a start, set-speed, pause sequence that ran while the wallpaper was hidden. |
| Fit mode | The clip always fills the screen. |
| In-app preview (`VideoView`, `GifPreview.kt`) | The system wallpaper picker already shows a live preview before anything is applied. |
| Runtime GIF playback (`GifPlayer.kt`, the renderer's bitmap path) | GIFs were decoded frame by frame inside the long-running wallpaper service. They will return as a one-time conversion to video when the file is chosen. **Until then this fork does not play GIFs.** |
| OpenGL renderer (`VideoFrameRenderer.kt`, 798 lines) and its render thread | The decoder now writes straight to the wallpaper surface, and Android's crop scaling mode fills the screen. Measured on a Pixel 9a: the same centre crop for clips stored upright, about 130 MB less memory, a third of the CPU time. |
| AndroidX and Material (7 libraries), view binding | The settings screen is built from Android's own widgets. The libraries also added a permission to the merged manifest; without them the app declares none. |

## Known limits of the current state

- **GIFs are refused** at the picker until the converter exists.
- **A clip stored sideways with a rotation flag is shown distorted.** Phone cameras store portrait recordings
  this way. Upstream's renderer corrected it; here the import step will handle it. Until then, re-encode such
  a clip upright, for example with `ffmpeg -i in.mp4 -c:v libx264 -an out.mp4`.
- The defects listed in [AUDIT.md](AUDIT.md) are still present. They are fixed in a later step.

## Files changed from upstream

| File | Change |
| --- | --- |
| `app/src/main/AndroidManifest.xml` | Storage permissions removed |
| `app/src/main/java/.../VideoWallpaperService.kt` | Speed, Fit, GIF playback and the renderer removed; direct output added; settings file opened without AndroidX |
| `app/src/main/java/.../MainActivity.kt` | Rewritten on `android.app.Activity`; speed, Fit and both previews removed; GIFs refused |
| `app/src/main/res/layout/activity_main.xml` | Rewritten with platform widgets |
| `app/src/main/res/values/themes.xml`, `colors.xml`, `strings.xml` | Platform theme; unused entries removed; texts no longer mention GIFs |
| `app/build.gradle.kts`, `gradle.properties` | All runtime dependencies and view binding removed |
| `ATTRIBUTION.md` | Brought in line with the code that is left |
| `.gitattributes`, `CHANGES.md`, `AUDIT.md` | Added |

Deleted: `VideoFrameRenderer.kt`, `GifPlayer.kt`, `GifPreview.kt`, `res/color/toggle_bg.xml`,
`res/color/toggle_text.xml`.

Unchanged: `GifDecoder.kt`, `GifFiles.kt`, `GifDecoderTest.kt`, the icons, the Gradle wrapper, `LICENSE`, `NOTICE`.

`README.md` still describes upstream's app. It is rewritten when the fork gets its own name and application ID.
