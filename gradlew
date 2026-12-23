#!/usr/bin/env sh
# Zyro pinned Gradle bootstrapper. Downloads the official Gradle 8.9 binary
# distribution on first use; no wrapper JAR is required.
set -eu
APP_HOME=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
VERSION=8.9
GRADLE_USER_HOME=${GRADLE_USER_HOME:-"$HOME/.gradle"}
DIST="$GRADLE_USER_HOME/wrapper/dists/gradle-$VERSION-bin/zyro-bootstrap"
GRADLE="$DIST/gradle-$VERSION/bin/gradle"
if [ ! -x "$GRADLE" ]; then
  mkdir -p "$DIST"
  TMP="$DIST/gradle-$VERSION-bin.zip.part"
  ZIP="$DIST/gradle-$VERSION-bin.zip"
  URL="https://services.gradle.org/distributions/gradle-$VERSION-bin.zip"
  echo "Downloading official Gradle $VERSION distribution..."
  if command -v curl >/dev/null 2>&1; then curl -fL --retry 3 "$URL" -o "$TMP"
  elif command -v wget >/dev/null 2>&1; then wget -O "$TMP" "$URL"
  else echo "ERROR: install curl or wget to download Gradle $VERSION." >&2; exit 2; fi
  mv "$TMP" "$ZIP"
  command -v unzip >/dev/null 2>&1 || { echo "ERROR: unzip is required." >&2; exit 2; }
  unzip -q -o "$ZIP" -d "$DIST"
  rm -f "$ZIP"
fi
exec "$GRADLE" -p "$APP_HOME" "$@"
