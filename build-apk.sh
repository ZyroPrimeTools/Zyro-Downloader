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
[ -f "signing/zyro-debug.keystore" ] || fail "Signing keystore is missing: signing/zyro-debug.keystore."

"${GRADLE[@]}" --version | grep -qE 'Gradle 8\.(9|[1-9][0-9])|Gradle 9\.' || fail "Gradle 8.9 or newer is required."
"${GRADLE[@]}" --no-daemon --stacktrace clean :app:assembleRelease

ARM64_APK="$(find app/build/outputs/apk/release -maxdepth 1 -type f -name "*arm64-v8a*.apk" -print -quit)"
X86_APK="$(find app/build/outputs/apk/release -maxdepth 1 -type f -name "*x86_64*.apk" -print -quit)"
[ -n "$ARM64_APK" ] && [ -s "$ARM64_APK" ] || fail "arm64-v8a release APK was not created."
[ -n "$X86_APK" ] && [ -s "$X86_APK" ] || fail "x86_64 release APK was not created."
VERSION_NAME="$(grep -E '^[[:space:]]*versionName[[:space:]]' app/build.gradle | head -1 | sed -E 's/.*versionName[[:space:]]+"([^"]+)".*/\1/')"
[ -n "$VERSION_NAME" ] || fail "Could not read versionName from app/build.gradle."
mkdir -p dist
rm -f dist/*.apk
ARM64_OUT="dist/Zyro-Downloader-v${VERSION_NAME}-arm64-v8a.apk"
X86_OUT="dist/Zyro-Downloader-v${VERSION_NAME}-x86_64.apk"
cp "$ARM64_APK" "$ARM64_OUT"
cp "$X86_APK" "$X86_OUT"
for APK in "$ARM64_OUT" "$X86_OUT"; do
  "$BT/zipalign" -c 4 "$APK"
  "$BT/apksigner" verify --verbose "$APK"
  "$BT/aapt" dump badging "$APK" | sed -n '1,5p'
  sha256sum "$APK"
  ls -lh "$APK"
done

# Publish one deterministic manifest with a separate SHA-256 entry per ABI APK.
(cd dist && sha256sum *.apk > checksums.txt)
[ -s dist/checksums.txt ] || fail "SHA-256 checksum manifest was not generated."
