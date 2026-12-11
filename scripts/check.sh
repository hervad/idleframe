#!/usr/bin/env bash
# Builds the app and checks what the project promises about it. Run before every commit:
#
#   scripts/check.sh                  build, unit tests, lint, and the checks below
#   scripts/check.sh --reproducible   the same, then a second clean release build that must
#                                     give an identical APK
#
# Checked on the release APK and the sources:
#   1. the APK declares and requests no permission
#   2. the manifest has exactly one activity and one service, and nothing else
#   3. the APK contains no code besides the app's own and Kotlin's standard library
#   4. the APK contains no native library
#   5. the sources use no network, process-spawning, class-loading or WebView API
#   6. no log call is given an exception object, and no message contains a file link
#
# Needs JAVA_HOME (JDK 17) and ANDROID_HOME (the Android SDK folder).
set -euo pipefail
cd "$(dirname "$0")/.."

: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK folder}"

# The app's own package as a path. Change it together with the application ID.
APP_PACKAGE="io/github/hervad/idleframe"

APK="app/build/outputs/apk/release/app-release-unsigned.apk"
AAPT2="$(ls "$ANDROID_HOME"/build-tools/*/aapt2* | sort | tail -n 1)"

fail() { echo "CHECK FAILED: $*" >&2; exit 1; }
ok()   { echo "ok: $*"; }

./gradlew --console=plain -q clean assembleDebug assembleRelease testDebugUnitTest lintDebug
[ -f "$APK" ] || fail "no release APK at $APK"
ok "build, unit tests and lint"

# 1. Permissions.
permissions="$("$AAPT2" dump permissions "$APK" | grep -v '^package:' || true)"
[ -z "$permissions" ] || fail "the APK has permissions: $permissions"
ok "no permissions"

# 2. Components.
manifest="$("$AAPT2" dump xmltree "$APK" --file AndroidManifest.xml)"
count() { grep -c -E "E: $1 \(" <<<"$manifest" || true; }
[ "$(count activity)" = 1 ] || fail "expected 1 activity, found $(count activity)"
[ "$(count service)" = 1 ]  || fail "expected 1 service, found $(count service)"
for element in provider receiver activity-alias uses-permission permission uses-library; do
    [ "$(count "$element")" = 0 ] || fail "unexpected <$element> in the manifest"
done
ok "one activity, one service, nothing else"

# 3. Code. Every class name the dex files define or refer to must be the platform's, the app's
#    own, Kotlin's standard library, or the annotations that the standard library depends on.
classes="$(
    for dex in $(unzip -Z1 "$APK" | grep -E '^classes[0-9]*\.dex$'); do
        unzip -p "$APK" "$dex" | grep -a -o -E 'L[a-z][A-Za-z0-9_]*(/[A-Za-z0-9_$]+)+;' || true
    done | sort -u
)"
foreign="$(grep -v -E "^L(java|javax|android|dalvik|kotlin|org/intellij/lang/annotations|org/jetbrains/annotations|$APP_PACKAGE)/" <<<"$classes" || true)"
[ -z "$foreign" ] || fail "code from outside the app and Kotlin's standard library: $(head -n 5 <<<"$foreign" | tr '\n' ' ')"
grep -q "^L$APP_PACKAGE/" <<<"$classes" || fail "the app's own classes were not found; is APP_PACKAGE right?"
ok "only the app's code and Kotlin's standard library"

# 4. Native libraries.
if unzip -Z1 "$APK" | grep -q '\.so$'; then fail "the APK contains a native library"; fi
ok "no native libraries"

# 5. Forbidden APIs in the sources.
forbidden='java\.net\.|javax\.net\.|HttpURLConnection|URLConnection|\bSocket\b|Runtime\.getRuntime|ProcessBuilder|DexClassLoader|PathClassLoader|Class\.forName|System\.load|WebView'
if grep -rnE "$forbidden" app/src/main; then fail "a forbidden API is used in the sources (lines above)"; fi
ok "no network, process, class-loading or WebView API in the sources"

# 6. Logs. An exception's message can contain the link of the user's file, so a log call gets
#    the kind of exception, never the exception itself, and no text is built from a link.
leaky='Log\.[a-z]+\([^()]*,[[:space:]]*(e|t|ex|error|throwable)\)|\$\{?uri'
if grep -rnE "$leaky" app/src/main/java; then fail "a log call or message may contain a file link (lines above)"; fi
ok "no exception objects or file links in logs"

# Optional: the release build must be reproducible.
if [ "${1:-}" = "--reproducible" ]; then
    first="$(sha256sum "$APK" | cut -d' ' -f1)"
    ./gradlew --console=plain -q clean assembleRelease
    second="$(sha256sum "$APK" | cut -d' ' -f1)"
    [ "$first" = "$second" ] || fail "two clean release builds differ: $first and $second"
    ok "two clean release builds are identical ($first)"
fi

echo "All checks passed."
