# Idleframe

A live wallpaper for Android that loops one muted video or GIF and does nothing when it is not on screen.

Idleframe is a personal fork of [Video Live Wallpaper](https://github.com/codeg0blin/video-live-wallpaper)
by codeg0blin, starting from version 1.3.0. It has three aims:

- **No permissions.** The app declares none, and the build fails if one appears.
- **No outside code.** The APK contains the app's own code and Kotlin's standard library, nothing else.
- **Low battery cost.** One hardware-decoded video, written straight to the wallpaper surface, paused
  whenever the wallpaper is hidden.

**Status: version 0.1.0, the first release** (tag `v0.1.0`, 2026-12-13). Built for and tested on one phone, a
Pixel 9a with Android 17. Read "What does not work yet" before relying on it.

## What it does

- You choose a video or a GIF with Android's file picker and set it through Android's own wallpaper picker.
- The app's one screen shows the chosen clip playing, says what was stored, and says whether Idleframe is
  your wallpaper on the home screen, the lock screen or both. It follows the phone's light or dark theme
  and its colours.
- A GIF is converted to video once, when you choose it, and then plays like any video: with the phone's
  hardware decoder, and with no GIF data read while the wallpaper runs. A small GIF is stored at twice its
  size, so that fine lines keep their colours.
- The app keeps its own copy of the video, without the sound track. The original file can be moved or
  deleted afterwards, and the app holds no permission to read it.
- A video that is heavier than a wallpaper needs is converted on the phone when you choose it: one with 45
  frames per second or more keeps every second frame (or every third, and so on, down to at most 30 a
  second), one with more pixels than the screen is made smaller, and 10-bit video becomes 8-bit. The app
  shows how far the conversion is, and afterwards what the file itself was like. Nothing has to be prepared
  on a computer.
- A very short video is stored as repeats so that it restarts less often.
- A video or GIF that ends on a black frame would blink every time it starts again. If the black ending is
  short (at most three frames and 0.2 seconds) and follows a normal picture, it is left out when you choose
  the file, and the app says how many frames it left out. A video is copied without being encoded again, so
  frames that the file stores after the black one go as well: at most a second and a quarter of the video.
- A video stored sideways with a rotation flag, as phone cameras store portrait recordings, is stored upright
  when you choose it, in the same conversion. Converting is the one case in which a video is encoded again.
  On a Pixel 9a it takes about as long as the video plays, up to two and a half times as long for 4K at
  60 frames per second, and it costs a little quality (about 50 dB against the original on a test pattern).
- The video loops, muted, at normal speed, cropped to fill the screen.
- Set separately for the home screen and the lock screen, only the one that is showing plays. The other
  keeps an idle decoder, so setting it for "Home screen and lock screen" together is the lighter choice.
- While the wallpaper is hidden (an app is open, the screen is off, the always-on display is showing), the
  player is paused. It is also paused under Battery Saver and when the phone is hot, and then shows a still
  frame. Stopped for heat, it starts again only when the phone has cooled well below that point, so it does
  not start and stop at the threshold.
- If the player fails or stalls, it is replaced after a short wait, a few times at most. The chosen video is
  never forgotten because of a playback error.
- Android is told the video's main colours, so the system's colour theme can follow the wallpaper.
- No ads, no analytics, no network access.

## What it costs

Measured on a Pixel 9a (Android 17) with the release build and one test video (1080 × 1920, HEVC, 30 frames
per second, 9.7 seconds), home screen in front, low brightness, from the phone's own power meters. Medians of
three 90-second runs each, radios not counted:

| | Same picture, not moving | Idleframe | Upstream 1.3.0, same file with sound | Upstream, file without sound |
| --- | --- | --- | --- | --- |
| Power of the whole phone | 448 mW | 609 mW | 726 mW | 654 mW |
| CPU of the app and the media services, percent of one core | 1.5 | 48 | 72 | 55 |
| Memory of the app | | 23 to 26 MB | about 160 MB | about 160 MB |

- Playing costs about 160 mW more than the same picture standing still. This phone's battery holds roughly
  19,000 mWh, so that is a little under one percent of the battery per hour of looking at the home screen.
- While the wallpaper is hidden, or the screen is off, the app uses no processor time.
- The memory figure is for a process that has only run the wallpaper. Once the app's screen has been
  opened it holds about 37 MB, and after a file was chosen 46 to 50 MB, until Android starts the process
  anew ([AUDIT.md](AUDIT.md), A18).
- These are numbers for one phone and one video. A larger, faster or 10-bit video would cost more; the app
  converts those when you choose them.

## What does not work yet

| Limit | Planned |
| --- | --- |
| A video that needs more than three minutes of work to convert (on a Pixel 9a about a minute of 4K at 60 frames per second, or some minutes of 1080 × 1920) is stored as it is, with a line that says so. If it is stored sideways it is refused, because it cannot be shown as it is. | Not planned |
| High-dynamic-range video is converted only if the phone's decoder gives it in the ordinary range. On a Pixel 9a it does for HLG, the kind phone cameras record, and it did not for a PQ (HDR10) test file, which is then stored as it is, 10-bit, with a note. | Not planned |
| A video with between 30 and 45 frames per second keeps all its frames, and the app says that this costs battery. A GIF is not thinned out or made smaller either. | Not planned: half of 40 frames a second would be too few |
| A stall is noticed by the frame count only for videos of 20 frames per second or more. Slower ones, most GIFs among them, are watched by their playback position alone. | Not planned: the phone's count is of decoded frames, and on a slow video it stands still for seconds while all is well. |
| A black frame at the start of a file stays. So does a black ending that is longer than three frames or 0.2 seconds, one that the video fades into, one in a file that also starts black, and one in a video with more than 600 frames after its last sync frame. | Not planned: these are taken for part of the picture, and the first frame is the one every later frame builds on. Cut the file on a computer. |

[AUDIT.md](AUDIT.md) lists every known defect.

## What changed from upstream

Removed: the storage permissions, the speed slider, Fit mode, upstream's in-app previews, runtime GIF playback, the
OpenGL renderer, and AndroidX and Material. Added: a current toolchain, checked downloads, a reproducible
release build and a check script. [CHANGES.md](CHANGES.md) gives the reason for each.

| | Upstream 1.3.0 | Idleframe |
| --- | --- | --- |
| Kotlin source | 2,408 lines | 3,095 lines (865 after the removals; import, the conversion of GIFs and of heavy or sideways videos, and the checks on playback were written since) |
| Permissions | 3 | 0 |
| Libraries besides Kotlin's standard library | 7 | 0 |
| Minimum Android version | 8.0 | 14 |

## Requirements

Android 14 (API 34) or newer. Developed on and for a Pixel 9a; other phones are untested.

Any video the phone can decode will do. One that is 8-bit, no larger than the screen, at most 30 frames per
second and stored upright is taken as it is, without any loss; others are converted when you choose them.

## Build

Needs JDK 17 and the Android SDK, with `JAVA_HOME` and `ANDROID_HOME` set.

```bash
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
```

Before every commit:

```bash
scripts/check.sh                  # build, unit tests, lint and the APK checks
scripts/check.sh --reproducible   # also builds the release twice and compares the two APKs
```

The script fails if the release APK has a permission, any component besides one activity and one service,
code from outside the app and Kotlin's standard library, or a native library, or if the sources use a
network, process-spawning, class-loading or WebView API.

The release build leaves an unsigned APK, and Android installs only signed ones. To sign a copy with your
own key:

```bash
scripts/sign.sh /path/outside/this/folder/idleframe-release.jks
# writes app/build/outputs/apk/release/idleframe-release.apk
```

The script asks for the key's password and stores it nowhere, refuses a key file kept inside this folder,
and prints the certificate's SHA-256 and the signed APK's SHA-256. Its first lines say how to make a key.
Keep a copy of the key file somewhere else: Android accepts an update only if it is signed with the same key.

Every file the build downloads is checked against `gradle/verification-metadata.xml`. After adding or
updating a dependency, regenerate the list and read the difference:

```bash
./gradlew --write-verification-metadata sha256 clean assembleDebug assembleRelease testDebugUnitTest lintDebug
```

Gradle records only the files it downloads during that run, so a list written with a filled cache can miss
some. Before trusting a new list, build once with an empty cache: set `GRADLE_USER_HOME` to a new, empty
folder and run `scripts/check.sh` in a fresh clone. A file the build names as failing verification is added
to the list by hand, after comparing its SHA-256 with a second source.

## Privacy

The app has no permissions and no network code. It stores two things in its own storage on the phone: a copy
of the video you chose, without sound, and a few numbers about it (size, frame rate, length). Both are
excluded from cloud backup and device-to-device transfer.

## Licence

Apache License 2.0, the same as upstream. See [LICENSE](LICENSE) and [NOTICE](NOTICE).
[ATTRIBUTION.md](ATTRIBUTION.md) is upstream's account of how its code was written, kept as attribution.
