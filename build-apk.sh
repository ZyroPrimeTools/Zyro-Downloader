#!/usr/bin/env bash
# Build Zyro Downloader v1.6.2. Requires JDK 17+, Gradle 8.9,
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
mkdir -p dist
cp "$APK" dist/Zyro-Downloader-v1.6.2.apk
"$BT/zipalign" -c 4 dist/Zyro-Downloader-v1.6.2.apk
"$BT/apksigner" verify --verbose dist/Zyro-Downloader-v1.6.2.apk
"$BT/aapt" dump badging dist/Zyro-Downloader-v1.6.2.apk | head -5
sha256sum dist/Zyro-Downloader-v1.6.2.apk
ls -lh dist/Zyro-Downloader-v1.6.2.apk
