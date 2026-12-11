#!/usr/bin/env bash
# Signs the release APK with the owner's key and checks the result.
#
#   scripts/sign.sh <key file> [signed APK to write]
#
# The release build leaves an unsigned APK: the file scripts/check.sh checks and CI compares.
# Android installs only signed APKs, so this signs a copy of it. The build itself knows nothing
# about the key: the key file stays outside this folder, and the password is asked for here and
# written nowhere.
#
# Make the key once (keytool asks for a new password; keep a copy of the file somewhere else,
# because an app can only be updated by an APK signed with the same key):
#
#   keytool -genkeypair -keystore <key file> -alias idleframe -keyalg RSA -keysize 4096 \
#       -validity 10950 -dname "CN=Idleframe"
#
# Needs ANDROID_HOME, and JAVA_HOME or java on the PATH. Build first: scripts/check.sh
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK folder}"

KEY="${1:?Usage: scripts/sign.sh <key file> [signed APK to write]}"
IN="app/build/outputs/apk/release/app-release-unsigned.apk"
OUT="${2:-app/build/outputs/apk/release/idleframe-release.apk}"
ALIAS="${KEY_ALIAS:-idleframe}"
APKSIGNER="$(ls "$ANDROID_HOME"/build-tools/*/apksigner* | sort | tail -n 1)"

fail() { echo "SIGNING FAILED: $*" >&2; exit 1; }

[ -f "$IN" ] || fail "no release APK at $IN; run scripts/check.sh first"
[ -f "$KEY" ] || fail "no key file at $KEY"
# A key inside the repository is one 'git add' away from being published.
case "$(cd "$(dirname "$KEY")" && pwd -P)/" in
    "$(pwd -P)"/*) fail "the key file is inside the repository folder; keep it somewhere else" ;;
esac

echo "Unsigned APK: $(sha256sum < "$IN" | cut -d" " -f1)"
read -r -s -p "Password of the key file: " PASS; echo
# apksigner's own prompt and Java stack lines are dropped; its error message is kept.
if ! printf '%s\n' "$PASS" | "$APKSIGNER" sign --ks "$KEY" --ks-key-alias "$ALIAS" --ks-pass stdin \
    --out "$OUT" "$IN" 2>&1 | { grep -v -E '^Keystore password|^[[:space:]]+at |^[[:space:]]*\.\.\. [0-9]+ more|^$' || true; }
then
    fail "apksigner did not sign (wrong password, or no key named '$ALIAS')"
fi
unset PASS
rm -f "$OUT.idsig"

"$APKSIGNER" verify --print-certs "$OUT" | grep -E "certificate (DN|SHA-256)" \
    || fail "the signed APK does not verify"
echo "Signed APK:   $(sha256sum < "$OUT" | cut -d" " -f1)  $OUT"
