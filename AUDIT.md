# Audit of the stripped-down code

What every remaining file does, what it touches, and what is still wrong with it.

- **Audited state:** branch `hardening`, commit `10ed483` (upstream `v1.3.0` minus speed, Fit, previews,
  runtime GIF playback, the OpenGL renderer, and AndroidX and Material).
- **Date:** 2026-12-11.
- **Method:** every line of every file below was read. Claims about the built app were checked on the debug
  APK with `aapt2` and by listing its contents. Android lint was run.
- **Not covered by the audit itself:** behaviour on a phone. The build was first run on a Pixel 9a afterwards,
  on 2026-12-11: it plays, pauses while hidden and crops correctly, and finding A3 shows in the log at every
  engine start (player error -38, then a retry).
- **Verified afterwards:** on 2026-12-11 the release build was run through the project's test list on the
  same phone (screens, restart, Battery Saver, heat, Doze, sixteen test videos and GIFs) and measured against
  a still picture and against upstream; the numbers are in `README.md`, "What it costs". A day-long watch of
  normal use has not been done yet.
- **Since the audit:** the build was hardened (section "Build hardening after the audit"), the fork was
  renamed to Idleframe (package `io.github.hervad.idleframe`), the GIF decoder got two limits (finding A11),
  `PlaybackRule.kt` was added, the wallpaper's start, pause and error handling were rewritten, an engine set
  for one screen only was limited to that screen, and import was
  added (`ClipImporter.kt`, `ClipRules.kt`, a rewritten `MainActivity.kt`). These later changes were written
  and tested step by step, each tried on a Pixel 9a; the line counts and the file-by-file notes below still
  describe the audited commit. On 2026-12-13 the settings screen got the clip playing in it (a `TextureView`
  and a second `MediaPlayer`, alive only while the screen is in front), a line saying whether Idleframe is the
  wallpaper (`WallpaperManager.getWallpaperInfo`, which answers for the app's own package without a `queries`
  entry), and the phone's own theme and colours in place of fixed dark ones. The resources are still texts,
  colours, shapes and a theme: nothing executable. On the same day import began to convert a video that is
  10-bit, has more pixels than the screen or has 45 frames per second or more (`ClipConverter.kt`, which was
  `ClipRotator.kt`, and the new `PlaneScale.kt`): still only the platform's own decoder and encoder and plain
  Kotlin over the decoded planes, on a background thread, with a time limit of three minutes.

## Result in short

- The app declares **no permissions**, has **one activity and one service**, and its APK contains only the
  app's own code and Kotlin's standard library.
- The sources use no network, process-spawning, class-loading, reflection, WebView or native-code API.
- **Thirteen defects remain** of the fourteen found (table below). All were inherited from upstream or follow
  from the strip-down, and each has a step in the rebuild that fixes it. None of them lets another app or a file do something the
  user did not ask for; the worst outcomes are a wallpaper that stops, a lost selection, or a frozen screen
  while a slow file provider answers.

## The files

| File | Lines | What it is |
| --- | --- | --- |
| `VideoWallpaperService.kt` | 247 | The wallpaper: one `MediaPlayer` per engine, looping, muted, writing to the wallpaper surface |
| `MainActivity.kt` | 168 | The settings screen: choose a file, open the system wallpaper picker |
| `GifFiles.kt` | 60 | Recognises a GIF by its first six bytes; reads a whole file into memory (the second is unused now) |
| `GifDecoder.kt` | 388 | A GIF decoder in plain Kotlin. Only its signature check is reachable now. |
| `GifDecoderTest.kt` | 360 | 17 unit tests for the decoder; builds its test GIFs in code |
| `AndroidManifest.xml` | 43 | One launcher activity, one wallpaper service, one `queries` entry |
| Resources (8 files) | 133 | Layout, strings, colours, theme, icon, wallpaper description |
| Build files (4 files) | 66 | Gradle configuration; one test-only dependency (JUnit) |

## File by file

### `VideoWallpaperService.kt`

| Question | Answer |
| --- | --- |
| Reads | The settings file `settings` (key `selected_video_uri`); the list of file grants the app holds; the first six bytes of the chosen file; the chosen file itself, through `MediaPlayer` |
| Writes | Removes `selected_video_uri` in three cases: the grant is gone, a playback error other than two specific codes, an exception while preparing. Writes nothing else. |
| System APIs | `WallpaperService.Engine`, `MediaPlayer`, `SharedPreferences`, `ContentResolver`, `Log` |
| Thread | Main thread only. The render thread is gone, and with it all cross-thread access to the player. |
| Bad input | A missing or unreadable file ends in a log line and no playback. A file the decoder rejects triggers the error listener: up to three immediate retries, or the selection is deleted. |
| Logs | Tag `VideoWallpaperService`. Messages hold no file names, but a logged exception can (finding A7). |

### `MainActivity.kt`

| Question | Answer |
| --- | --- |
| Reads | The settings file; the list of file grants; the first six bytes of a chosen file; the app's own version name |
| Writes | `selected_video_uri` in the settings file; takes a lasting read grant for the chosen file; gives a grant back only for a refused GIF |
| System APIs | `Activity`, the system file picker (`ACTION_OPEN_DOCUMENT`), the system wallpaper picker (`ACTION_CHANGE_LIVE_WALLPAPER`), `Toast` |
| Thread | Main thread only |
| Bad input | The activity is exported because it is the launcher entry. It reads nothing from the intent that started it. A result is accepted only for its own picker request. A file that cannot be read is treated as "not a GIF" and stored; the wallpaper then fails to play it. |

### `GifFiles.kt`

| Question | Answer |
| --- | --- |
| Reads | `looksLikeGif`: the first six bytes of a content link. `readBytes`: the whole file, up to 50 MB (not called anywhere now). |
| Writes | Nothing |
| Thread | The caller's, which today is the main thread (finding A6) |
| Bad input | Any failure while sniffing counts as "not a GIF". `readBytes` stops at 50 MB. Its error text contains the file link (finding A7). |

### `GifDecoder.kt`

Only `hasGifSignature` is reachable in this state. The rest waits for the converter.

| Question | Answer |
| --- | --- |
| Reads | A byte array handed to it. No file, no Android API. |
| Writes | Its own pixel buffer |
| Thread | Not thread-safe; one instance on one thread |
| Bad input | Checked while reading: see below |

What was checked in the decoder:

- **Structure parsing** reads through a bounds-checked reader; running off the end raises `GifFormatException`.
  A file cut off after at least one complete frame is accepted with the frames that survived.
- **Sizes** are multiplied as 64-bit values before anything is allocated, so a huge width and height cannot
  overflow into a small allocation.
- **LZW decoding:** a table entry always points to an entry with a lower number, so a chain cannot loop; the
  longest chain fits the 4,097-byte stack; codes above the next free entry stop decoding; output stops at the
  frame's pixel count. A corrupt stream yields a partial frame, never an exception (covered by a unit test).
- **Drawing** checks every destination pixel against the canvas, so a frame placed outside it is clipped.
- **Not limited** (finding A11): the number of frames, and total memory.

### `AndroidManifest.xml`

- No `uses-permission`. `allowBackup` is off.
- The service is exported, as Android requires, and protected by `BIND_WALLPAPER`, so only the system can bind it.
- The `queries` entry lets the app check that a live-wallpaper picker exists.

### Resources and build files

- Resources hold texts, three colours, a theme based on Android's own dark Material theme, a vector icon and
  the wallpaper description. Nothing executable.
- `app/build.gradle.kts` has no runtime dependency. `junit:junit:4.13.2` is used for tests only and is not in the APK.
- At the audited commit the build still used upstream's toolchain (Gradle 8.7, Android Gradle Plugin 8.5.2,
  Kotlin 1.9.24, SDK 34), with an unpinned Gradle download and no dependency verification. Both are fixed
  since; see the next section.

## Build hardening after the audit

Done on 2026-12-11, in the commits after `10ed483`.

| Change | How it was checked |
| --- | --- |
| Gradle 9.6.1, Android Gradle Plugin 9.5.3, built-in Kotlin | Clean build, 17 unit tests and lint pass |
| The Gradle download is pinned by SHA-256 | The value equals the one on gradle.org; so does the checksum of `gradle-wrapper.jar` |
| Target and compile API 37, minimum API 34 | Read back from the APK |
| All app data excluded from cloud backup and device transfer | The lint warning about backup is gone |
| Reproducible release build | Two clean builds gave the same unsigned APK, SHA-256 `98d26197…c3d9ba`, 2.1 MB |
| Dependency verification by SHA-256 | A clean build passes; with one checksum altered on purpose, the build stopped with "Dependency verification failed" |
| The list of checksums is complete | A fresh clone with an empty Gradle cache first failed: six build files were not listed, because Gradle neither asks for nor records them when other files are already cached. They were added, each compared with a second mirror. The fresh clone then built, passed `scripts/check.sh --reproducible` and gave the same release APK as the working folder. |
| The checks can fail | With a permission planted in the manifest, and with a network call planted in a source file, `scripts/check.sh` stopped with the matching message |
| `scripts/check.sh` | Passes, including the two-build comparison |
| GitHub Actions workflow | Ran on 2026-12-12 on commit `e66d5ee`. All checks passed on Linux with the checksum list unchanged. Its two clean release builds were identical, SHA-256 `6b235842…39dba2`, the same as the build on a Windows PC. The first attempt stopped before building: Maven Central answered the runner "429 Too Many Requests"; the second attempt passed. |

Limits of these checks:

- The checksums in `gradle/verification-metadata.xml` are those of the files as first downloaded on one
  Windows PC. They prove that later downloads are the same files, not that the first ones were genuine.
- The list was generated on Windows, and the Linux build of `aapt2` was added by hand. The GitHub run, on a
  fresh Linux machine with an empty Gradle cache, asked for no file that is not listed.
- The reproducibility check compared three builds on one Windows PC (two in one folder, one in a fresh clone
  with its own Gradle cache) and two on one GitHub Linux machine. All five gave the same APK. Other
  operating systems and other JDK builds have not been tried.

## What the built app contains

Checked on the debug APK of the audited commit:

| Check | Result |
| --- | --- |
| `aapt2 dump permissions` | No permission, declared or requested |
| Components in the merged manifest | One activity, one service. No provider, no receiver. |
| Code packages in the dex files | The app's package, `kotlin.*`, and the annotation classes that come with Kotlin's standard library |
| Native libraries | None |
| Size | 0.8 MB (debug); upstream's release APK is 4.9 MB |
| Lint | No errors; five cosmetic warnings (three after the build hardening: a newer Gradle exists, no monochrome icon, one small text size) |

## Findings

"Plan" refers to the project plan's numbering where the finding was already known.

| # | Finding | Where | Plan | Fixed by |
| --- | --- | --- | --- | --- |
| A1 | **Fixed.** The saved selection was deleted on some playback errors, on any exception while preparing, and when the grant was missing. | Service | N2 | The wallpaper never deletes the selection. Checked on the phone with the clip's file moved away: the selection stayed, and playback returned once the file was back. |
| A2 | **Fixed.** After an error the player was prepared again at once, inside the error callback, up to three times. | Service | N3 | Three retries after 1, 2 and 3 seconds, then none until the wallpaper is shown again. Checked on the phone. |
| A3 | **Fixed.** `start()` could be called before the player was prepared; on the phone this showed as player error -38 and a retry at every engine start. | Service | | The guarded start and pause waits for the player to be prepared. Checked on the phone: no error at start. |
| A4 | **Fixed.** The audio track was decoded although the volume was zero. | Service | N1 | Import copies the video track only. Checked: the stored copy of a clip with audio has one stream, the video. |
| A5 | **Fixed.** The wallpaper depended on the original file, and grants for earlier files were never given back. | Both | N6 | The wallpaper plays the app's own copy. Checked: the original moved away, the app restarted, playback went on. No lasting grant is taken any more, and old ones are released. |
| A6 | **Fixed.** Files were opened on the main thread, in the settings screen and in the wallpaper. | Both, `GifFiles` | | Import runs on a background thread; the wallpaper opens only the app's own file. |
| A7 | **Fixed.** A logged exception, or the error text in `GifFiles.readBytes`, could contain the file's link. | Service, `GifFiles` | S6 | Logs get the kind of exception only; `scripts/check.sh` fails if an exception object or a link is passed to a log. |
| A8 | **Fixed; one part could not be shown to matter.** Playback pauses under Battery Saver and at thermal status SEVERE or hotter, and after heat resumes only at LIGHT or cooler (checked on the phone, also across the screen going off and on). The picker's preview releases its decoder while hidden (checked: two players became one). Set separately for home and lock screen, an engine set for one screen plays only while that screen shows (checked: one decoder ran on the lock screen, one after unlocking). Before this rule, two decoders were once measured running at once on the home screen. That state could not be brought back: in every order of setting tried, Android itself hid the engine that was not on screen, so the rule was never seen to be what stopped a decoder. | Service | | The play rule, the preview rule and the one-screen rule |
| A9 | **Fixed.** A new surface stayed black until playback first started. | Service | | One seek to the first frame when the player is ready but not allowed to play. Checked on the phone with Battery Saver on. |
| A10 | **Fixed.** A clip with a rotation flag would be shown distorted. | Service | Open decision 6 | At first import refused such a clip. Since 2026-12-12 it stores the clip upright: decoded, turned in memory, encoded again. Checked on the phone with clips flagged for a quarter, a half and three quarters of a turn, in H.264 and HEVC: each stored file has no flag, the source's frame count, and matches ffmpeg's upright view of the source at 49 dB or better (about 6 dB if it were turned the wrong way). Since 2026-12-13 a 10-bit clip with a flag is converted as well (it was refused before). |
| A11 | **Fixed.** The GIF decoder had no limit on frame count or total memory, and running out of memory was not handled. | `GifDecoder` | N5 | The decoder limits frames (2,000) and the pixels of all frames together (2 billion); the converter limits the canvas to 4 million pixels (16 MB, twice that with one disposal mode), the file to 50 MB and the time to 2 minutes, and ends the import cleanly when memory runs out. A test decodes 60,000 randomly damaged files. |
| A12 | **Closed.** The decoder and `readBytes` shipped in the app although nothing called them. | `GifDecoder`, `GifFiles` | | Both are used again, by the GIF converter at import. |
| A13 | **Fixed, with one limit.** A player that silently stopped delivering frames was not noticed. Now the playback position is checked about a second after every start, and the player is replaced if it has not moved. Checked on the phone with a test build that pretended two stalls. Since 2026-12-12 the player's count of decoded frames is read as well, for clips of 20 frames per second or more: in the one stall seen, that count stood still. Checked on the phone: over 62 starts of healthy players of 30-frames-per-second clips the count had grown by 23 frames or more a second after the start; a test build that held the count still got one replacement and then played. For slower clips the count is not used, because a healthy player of a GIF with one frame per second kept its count for over two seconds, and the first version of this rule replaced that player three times. Not checked: a real stall, which has happened once and cannot be produced on demand; that the position stands still during one is inferred from how Android's player computes it. | Service | D13 | The progress check |
| A14 | **Fixed.** `app/build.gradle.kts` named a ProGuard rules file that does not exist. | Build | | Removed with the reproducible-release change |
| A15 | If the settings screen is rebuilt while an import runs (for example the phone is turned), the new screen shows the earlier clip until it is opened again. The import itself completes. | `MainActivity` | | Not planned; cosmetic |
| A16 | Import copies a video track of up to 250 MB into the app's storage without first checking the free space; a full disk ends the import with "could not be imported". | `ClipImporter` | | Not planned |
| A17 | **Fixed, with limits.** A file that ends on a black frame blinked every time the clip started again: the wallpaper shows the file as it is. Found in use on 2026-12-13 (the frame was in the user's file, not made by the app). | `ClipImporter`, `GifConverter`, `ClipRules` | | Import leaves out a short black ending that follows a normal picture. Checked on the phone: stored clips compared frame by frame with the originals, and screen recordings across a restart show no dark frame. Kept on purpose: longer black endings, fades, files that start black too, a black first frame (see CHANGES.md, known limits). |
| A18 | Once the app's screen has been opened, the app's process holds more memory than one that has only run the wallpaper (23 to 26 MB): 36.5 MB after the screen was only opened, 46 to 50 MB after a file was chosen, most after a conversion. It stays until Android starts the process anew. Measured on a Pixel 9a with the release build on 2026-12-13. | `MainActivity`, `ClipImporter`, `ClipConverter` | | Accepted for 0.1.0, not planned. The cure would be to run the screen and the import in a process of their own, which changes how the wallpaper learns of a new clip. |
