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

APK="app/build/outputs/apk/release/app-release.apk"
[ -s "$APK" ] || fail "Gradle reported success but release APK was not created."
VERSION_NAME="$(grep -E '^[[:space:]]*versionName[[:space:]]' app/build.gradle | head -1 | sed -E 's/.*versionName[[:space:]]+"([^"]+)".*/\1/')"
[ -n "$VERSION_NAME" ] || fail "Could not read versionName from app/build.gradle."
OUT_NAME="Zyro-Downloader-v${VERSION_NAME}.apk"
mkdir -p dist
rm -f dist/*.apk
cp "$APK" "dist/$OUT_NAME"
"$BT/zipalign" -c 4 "dist/$OUT_NAME"
"$BT/apksigner" verify --verbose "dist/$OUT_NAME"
"$BT/aapt" dump badging "dist/$OUT_NAME" | sed -n '1,5p'
sha256sum "dist/$OUT_NAME"
ls -lh "dist/$OUT_NAME"
