#!/usr/bin/env bash
# Build Zyro Downloader (version read from app/build.gradle). Requires JDK 17+, Gradle 8.9,
# Android SDK platform 35, Build Tools 35.0.0, and network access for Maven artifacts.
set -Eeuo pipefail
cd "$(dirname "$0")"

fail() { echo "BUILD ERROR: $*" >&2; exit 2; }

command -v java >/dev/null 2>&1 || fail "Java is not installed. Install JDK 17 or newer."
JAVA_VER="$(java -version 2>&1 | sed -n '1s/.*version \"\([0-9]*\).*/\1/p')"
[ -n "$JAVA_VER" ] || fail "Could not detect Java version."
[ "$JAVA_VER" -ge 17 ] || fail "JDK 17+ required; detected Java $JAVA_VER."

if [ -x "./gradlew" ]; then
  GRADLE=(./gradlew)
elif command -v gradle >/dev/null 2>&1; then
  GRADLE=(gradle)
else
  fail "Gradle 8.9 is missing and this source archive has no wrapper. Open Source/ in Android Studio or install Gradle 8.9."
fi

SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
[ -n "$SDK" ] || fail "ANDROID_SDK_ROOT/ANDROID_HOME is not set. Install Android SDK platform 35 and Build Tools 35.0.0."
[ -d "$SDK/platforms/android-35" ] || fail "Android SDK platform 35 is missing at $SDK/platforms/android-35."
BT="$SDK/build-tools/35.0.0"
[ -x "$BT/zipalign" ] || fail "Android Build Tools 35.0.0 (zipalign) missing at $BT."
[ -x "$BT/apksigner" ] || fail "Android Build Tools 35.0.0 (apksigner) missing at $BT."
[ -f "signing/zyro-debug.keystore" ] || fail "Sideload signing keystore is missing: signing/zyro-debug.keystore."

"${GRADLE[@]}" --version | grep -qE 'Gradle 8\.(9|[1-9][0-9])|Gradle 9\.' || fail "Gradle 8.9 or newer is required."
if [ -n "${ZYRO_RELEASE_KEYSTORE_PATH:-}" ]; then
  # Keep the GitHub sideload APK on the v1.7.1 certificate for in-place updates.
  # Only the AAB uses the optional Play Store production signing key.
  env -u ZYRO_RELEASE_KEYSTORE_PATH -u ZYRO_RELEASE_STORE_PASSWORD \
      -u ZYRO_RELEASE_KEY_ALIAS -u ZYRO_RELEASE_KEY_PASSWORD \
      "${GRADLE[@]}" --no-daemon --stacktrace clean :app:assembleRelease
  "${GRADLE[@]}" --no-daemon --stacktrace :app:bundleRelease
else
  "${GRADLE[@]}" --no-daemon --stacktrace clean :app:assembleRelease :app:bundleRelease
fi

ARM64_APK="$(find app/build/outputs/apk/release -maxdepth 1 -type f -name "*arm64-v8a*.apk" -print -quit)"
[ -n "$ARM64_APK" ] && [ -s "$ARM64_APK" ] || fail "arm64-v8a release APK was not created."
VERSION_NAME="$(grep -E '^[[:space:]]*versionName[[:space:]]' app/build.gradle | head -1 | sed -E 's/.*versionName[[:space:]]+"([^"]+)".*/\1/')"
[ -n "$VERSION_NAME" ] || fail "Could not read versionName from app/build.gradle."
mkdir -p dist
rm -f dist/*.apk dist/*.aab
ARM64_OUT="dist/Zyro-Downloader-v${VERSION_NAME}-arm64-v8a.apk"
cp "$ARM64_APK" "$ARM64_OUT"
# Android 7+ requires APK Signature Scheme v2. v3 is optional and was not used by
# the shipped v1.7.1 artifact, so requiring it would reject a compatible update.
"$BT/zipalign" -c 4 "$ARM64_OUT"
"$BT/apksigner" verify --verbose --print-certs "$ARM64_OUT" | tee dist/apk-signature.txt
grep -q "Verified using v2 scheme (APK Signature Scheme v2): true" dist/apk-signature.txt || fail "APK v2 signature is missing."

# Independently compare the sideload certificate with the exact published v1.7.1
# APK. Never trust the keystore filename or its configured alias as proof of identity.
command -v curl >/dev/null 2>&1 || fail "curl is required to verify the v1.7.1 signing identity."
BASELINE_APK="${RUNNER_TEMP:-${TMPDIR:-/tmp}}/zyro-v1.7.1-arm64-v8a.apk"
mkdir -p "$(dirname "$BASELINE_APK")"
curl --fail --location --silent --show-error --retry 2 --connect-timeout 30 \\
  "https://github.com/ZyroPrimeTools/Zyro-Downloader/releases/download/v1.7.1/Zyro-Downloader-v1.7.1-arm64-v8a.apk" \\
  --output "$BASELINE_APK"
[ -s "$BASELINE_APK" ] || fail "Could not download the published v1.7.1 APK for certificate comparison."
"$BT/apksigner" verify --verbose --print-certs "$BASELINE_APK" > dist/v1.7.1-signature.txt || fail "Published v1.7.1 APK signature verification failed."
BASELINE_CERT="$(sed -n 's/.*certificate SHA-256 digest: //p' dist/v1.7.1-signature.txt | head -1 | tr '[:upper:]' '[:lower:]')"
CURRENT_CERT="$(sed -n 's/.*certificate SHA-256 digest: //p' dist/apk-signature.txt | head -1 | tr '[:upper:]' '[:lower:]')"
[ -n "$BASELINE_CERT" ] && [ -n "$CURRENT_CERT" ] || fail "Could not extract APK signer certificate fingerprints."
[ "$CURRENT_CERT" = "$BASELINE_CERT" ] || fail "Sideload certificate mismatch: v1.7.1=$BASELINE_CERT current=$CURRENT_CERT"
printf 'v1.7.1 certificate SHA-256 match: %s\\n' "$CURRENT_CERT" | tee dist/certificate-match.txt
BADGING="$("$BT/aapt" dump badging "$ARM64_OUT")"
printf '%s\n' "$BADGING" | sed -n '1,8p'
if printf '%s\n' "$BADGING" | grep -q "application-debuggable"; then
  fail "Release APK is debuggable."
fi

AAB_SOURCE="app/build/outputs/bundle/release/app-release.aab"
[ -s "$AAB_SOURCE" ] || fail "Release AAB was not created."
AAB_OUT="dist/Zyro-Downloader-v${VERSION_NAME}-arm64-v8a.aab"
cp "$AAB_SOURCE" "$AAB_OUT"
command -v jarsigner >/dev/null 2>&1 || fail "jarsigner is required to verify the AAB signature."
jarsigner -verify "$AAB_OUT" >/dev/null || fail "AAB signature verification failed."

if [ -z "${ZYRO_RELEASE_KEYSTORE_PATH:-}" ]; then
  echo "APK: SIDELOAD ONLY / NOT FOR PLAY STORE" > dist/SIGNING-NOTICE.txt
  echo "AAB: SIDELOAD ONLY / NOT FOR PLAY STORE" >> dist/SIGNING-NOTICE.txt
else
  echo "APK: v1.7.1-compatible sideload signing identity (not Play Store production)." > dist/SIGNING-NOTICE.txt
  echo "AAB: protected Play Store production signing identity." >> dist/SIGNING-NOTICE.txt
fi

(cd dist && sha256sum *.apk *.aab > checksums.txt)
[ -s dist/checksums.txt ] || fail "SHA-256 checksum manifest was not generated."
