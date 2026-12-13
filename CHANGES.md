# Changes from upstream

This repository holds **Idleframe**, a fork of
[codeg0blin/video-live-wallpaper](https://github.com/codeg0blin/video-live-wallpaper), licensed under Apache-2.0.
It starts from upstream's tag `v1.3.0` (commit `c0a77b9`).

The fork has its own name and its own application ID, `io.github.hervad.idleframe`, so that it cannot be
mistaken for upstream's app and installs next to it.
It also counts its own versions, starting at 0.1.0, so that a version number never suggests an upstream release.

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
| Upstream's in-app previews (`VideoView`, `GifPreview.kt`) | They came with the libraries and the GIF player. The system wallpaper picker also shows a live preview before anything is applied. The settings screen plays the stored clip again since 2026-12-13, written anew (see below). |
| Runtime GIF playback (`GifPlayer.kt`, the renderer's bitmap path) | GIFs were decoded frame by frame inside the long-running wallpaper service. They are now converted to video once, when the file is chosen (`GifConverter.kt`). |
| OpenGL renderer (`VideoFrameRenderer.kt`, 798 lines) and its render thread | The decoder now writes straight to the wallpaper surface, and Android's crop scaling mode fills the screen. Measured on a Pixel 9a: the same centre crop for clips stored upright, about 130 MB less memory, a third of the CPU time. |
| AndroidX and Material (7 libraries), view binding | The settings screen is built from Android's own widgets. The libraries also added a permission to the merged manifest; without them the app declares none. |

## What was added to the build, and why

| Added or changed | Why |
| --- | --- |
| Gradle 9.6.1 and Android Gradle Plugin 9.5.3, with the Kotlin compiler that the plugin brings (upstream: Gradle 8.7, plugin 8.5.2, Kotlin 1.9.24) | Upstream's toolchain cannot build for the current Android version |
| Target and compile for Android 17 (API 37); require Android 14 (API 34). Upstream: 34 and 24. | The app is built for one current phone. Requiring Android 14 removes every version check. |
| `distributionSha256Sum` in the wrapper properties | The Gradle download is checked against its published checksum before it is run |
| `gradle/verification-metadata.xml` | Every plugin, library and tool the build downloads is checked by SHA-256; the build stops on a mismatch |
| `res/xml/data_extraction_rules.xml` | The app's data is left out of cloud backup and device-to-device transfer |
| No version-control or dependency information inside the APK | Two builds of the same commit give the same file, byte for byte |
| `scripts/check.sh` | One command builds, tests, runs lint and fails if the APK gains a permission, a component, outside code or a native library, or if the sources use a network, process, class-loading or WebView API |
| `scripts/sign.sh` | Signs a copy of the release APK with a key kept outside the repository. The build itself never sees a key or a password, so the unsigned APK stays the same for everyone who builds it. |
| `.github/workflows/check.yml` | Runs the same script on GitHub and builds the release twice to compare. First run on 2026-12-12: all checks passed, and both Linux builds gave the same APK as the build on a Windows PC. |

## What was rewritten in the wallpaper, and why

| Change | Why |
| --- | --- |
| One rule (`PlaybackRule`) decides whether the video plays: visible, Battery Saver off, not too hot. One function starts and pauses. | Upstream played whenever visible, and could call `start()` before the player was ready |
| "Too hot" begins at thermal status SEVERE and ends only at LIGHT or cooler | A phone hovering at one threshold would start and stop the wallpaper again and again |
| Battery Saver and thermal changes are followed only while the wallpaper is visible | Nothing should wake the app while it is hidden |
| Set separately for home and lock screen, an engine plays only while its own screen shows (locked or unlocked, read when the wallpaper becomes visible and on the unlock broadcast) | Android runs two engines then, and two decoders were once measured running at once on the home screen |
| The first frame is shown when the player becomes ready while paused | A new wallpaper surface is otherwise black |
| The preview in the system's wallpaper picker releases its decoder while hidden | It held a second decoder next to the wallpaper's own |
| Errors: retries after 1, 2 and 3 seconds, then none until the wallpaper is shown again. The saved selection is never deleted. | Upstream retried at once inside the error callback and deleted the selection on some errors |
| About a second after every start, the playback position is checked, and for videos of 20 frames per second or more also the player's count of decoded frames (`StallRule`); a player that has not moved is replaced | A player once froze while reporting that it was playing; its frame count stood still |
| Logs carry the kind of an exception, never the exception or a file link | An exception's message can contain the link of the user's file |
| Import: the chosen file's video track is copied, without re-encoding, into the app's storage, on a background thread; the wallpaper plays only that copy | No audio is decoded; the original can be moved or deleted; no lasting permission is held; no file is opened on the main thread |
| Import stores a clip with a rotation flag upright first (`ClipConverter`, at first `ClipRotator`): each frame is decoded, turned in memory (`PlaneTurn`) and encoded again as H.264, with the platform's own decoder and encoder | Direct output shows rotated clips distorted, and phone cameras store portrait recordings this way. Upstream's renderer corrected it with OpenGL while playing; here it is done once, at import. |
| Import converts 10-bit, oversized and fast clips, in the same pass that turns a clip upright (`ClipConverter`, rule `ClipRules.conversion`): from 45 frames per second on, one frame in two or more is kept; a picture with more pixels than the screen is made smaller by averaging (`PlaneScale`); the decoder is asked for 8-bit pictures, and for the ordinary range if the clip is high dynamic range. A clip that cannot be converted is stored as it is, with a line that says so. At first import only warned and printed an ffmpeg command | They cost battery or risk a freeze, and nobody converts a file on a computer before choosing it on a phone |
| Import keeps one small frame of the clip; the wallpaper answers Android's question for its colours from it (`onComputeColors`) | The system's colour theme and the text over the wallpaper can follow the clip |
| Clips shorter than 5 seconds are stored as repeats of at least 10 seconds | Every restart of a loop holds the picture for a frame or two |
| Import leaves out a short black ending (at most three frames and 200 ms, straight after a picture as bright as half a second before; `ClipRules.trailingBlack`). For a video the copy stops at the first sample, in file order, shown at or after it (`ClipRules.samplesToKeep`); a GIF is converted without those frames. The settings screen says how many frames went. | Some files end on a black frame that is not part of the picture; it showed as a blink at every restart |
| A GIF is converted to H.264 video at import, each frame keeping its own delay; the phone's default encoder is tried first, then Android's software encoder | One playback path for videos and GIFs; no GIF parsing in the wallpaper service |
| A GIF of at most 512 × 512 pixels is stored at twice its size (or a larger even multiple); a larger one gets the average colour of each two-by-two block | Video stores colour at half the resolution of brightness. At its own size a line one pixel wide lost its colour: a test GIF of pixel art compared with its video at 11 dB before and 43 dB after. |
| The settings screen plays the stored clip, looping, in a rounded frame of the clip's shape (a `TextureView` and a `MediaPlayer` of Android's own). The player exists only while the screen is in front | Without it the screen did not show what had been chosen. The wallpaper itself is hidden behind the screen then and paused; Android's wallpaper picker, which opens over the screen, gets the decoder back |
| The settings screen says whether Idleframe is the wallpaper on the home screen, the lock screen or both (`WallpaperManager.getWallpaperInfo`), read every time the screen comes to the front | Android's wallpaper picker reports nothing back, so nothing confirmed that the wallpaper had been set |
| The settings screen uses the phone's own theme, light or dark, and its colour roles (`@android:color/system_*`, Android 14); round-ended buttons, of which the next step is the filled one; a long text scrolls in its place | It was dark only, in fixed colours, with the platform's default buttons |

## Known limits of the current state

- **A GIF with a single frame is refused**, as are GIFs over 50 MB, over 2,000 frames or with a canvas over
  4 million pixels. Transparent areas become black.
- **A clip that is stored sideways, is 10-bit, has more pixels than the screen or has 45 frames per second
  or more is encoded again when it is chosen.** On a Pixel 9a with the release build that takes about 8
  seconds for 20 seconds of sideways 1080 × 1920 video, 11 seconds for 10 seconds at 60 frames per second,
  7 seconds for 5 seconds of 4K, and 12 seconds for 5 seconds of sideways 10-bit 4K at 60 frames per second
  (several times as long with the debug build). It costs a little quality: 48 to 51 dB against the
  original on test patterns, at up to 16 Mbit/s.
- **A conversion that takes more than three minutes is given up.** The clip is then stored as it is, with a
  line that says so; a sideways one is refused. The same happens to high-dynamic-range video that the
  phone's decoder does not give in the ordinary range (on a Pixel 9a: HLG is given, a PQ test file was not).
- **Between 30 and 45 frames per second nothing is left out**, and a GIF is neither thinned out nor made
  smaller; the app says that such a clip costs battery.
- **The frame count is used to notice a stall only for clips of 20 frames per second or more.** The count
  Android gives is of decoded frames; on a GIF with one frame per second it stood still for more than two
  seconds on a healthy player. Slower clips are watched by their playback position alone.
- **A black ending is left out only when it is clearly a stray one.** Kept: an ending of more than three
  frames or 200 ms, one after a picture that fell below seven tenths of its brightness within the last half
  second (a fade), one in a file whose first frame is black too, and one in a video with more than 600
  frames after its last sync frame (import would have to decode them all to look). A black frame at the
  start of a file always stays. Leaving the ending out can cost up to a second and a quarter of a video,
  because frames stored after the black one are shown before it and may need it.
- **While the settings screen is in front, a second decoder plays the clip in it.** The wallpaper is behind
  the screen then and paused, and the screen's player is released as soon as the screen is left.
- The defects still open are listed in [AUDIT.md](AUDIT.md).

## Files changed from upstream

| File | Change |
| --- | --- |
| `app/src/main/AndroidManifest.xml` | Storage permissions removed |
| `app/src/main/java/.../VideoWallpaperService.kt` | Speed, Fit, GIF playback and the renderer removed; direct output added; settings file opened without AndroidX |
| `app/src/main/java/.../MainActivity.kt` | Rewritten on `android.app.Activity`; speed, Fit and upstream's previews removed; import, the clip playing in the screen and the wallpaper line added |
| `app/src/main/res/layout/activity_main.xml` | Rewritten with platform widgets |
| `app/src/main/res/values/themes.xml`, `colors.xml`, `strings.xml` | The phone's own theme (`Theme.DeviceDefault.DayNight`) and colour roles, with the dark ones in `values-night/`; unused entries removed |
| `app/build.gradle.kts`, `build.gradle.kts`, `gradle.properties` | All runtime dependencies and view binding removed; new plugin version; SDK levels; reproducible release |
| `gradle/wrapper/*`, `gradlew`, `gradlew.bat` | Regenerated by Gradle 9.6.1; download pinned by checksum |
| `app/src/main/res/mipmap-anydpi-v26/` | Renamed to `mipmap-anydpi/`: the version suffix means nothing when Android 14 is required |
| `ATTRIBUTION.md` | Brought in line with the code that is left |
| `strings.xml`, `themes.xml`, `settings.gradle.kts`, `AndroidManifest.xml`, `app/build.gradle.kts` | New app name, theme name, project name and application ID |
| `.gitattributes`, `CHANGES.md`, `AUDIT.md`, `scripts/check.sh`, `scripts/sign.sh`, `.github/workflows/check.yml`, `gradle/verification-metadata.xml`, `res/xml/data_extraction_rules.xml`, `res/values-night/`, `res/values/bools.xml`, `res/color/button_*.xml`, `res/drawable/button_*.xml`, `res/drawable/preview_card.xml`, `res/drawable/ic_is_wallpaper.xml` | Added |

Deleted: `VideoFrameRenderer.kt`, `GifPlayer.kt`, `GifPreview.kt`, `res/color/toggle_bg.xml`,
`res/color/toggle_text.xml`.
Also deleted: `fastlane/`, upstream's store listing (title, descriptions, release notes, icon and two
screenshots). It describes upstream's app and its features, and this fork is not published in a store.

`GifDecoder.kt` gained limits on the frame count and on the pixels of all frames together, and
`GifDecoderTest.kt` tests for them and for randomly damaged files. `GifFiles.kt` changed only in its package
line. New: `PlaybackRule.kt`, `StallRule.kt`, `ClipRules.kt`, `ClipImporter.kt`, `ClipConverter.kt`, `PlaneTurn.kt`, `PlaneScale.kt`,
`GifConverter.kt` and the tests `PlaybackRuleTest.kt`, `StallRuleTest.kt`, `PlaneTurnTest.kt`, `PlaneScaleTest.kt` and
`ClipRulesTest.kt`. All Kotlin files moved
from the package `io.github.codeg0blin.videowallpaper` to `io.github.hervad.idleframe`.

Unchanged: the icon drawings and `LICENSE`. `NOTICE` keeps upstream's text, with a paragraph about the fork
in front of it.

`README.md` was rewritten to describe the fork.
