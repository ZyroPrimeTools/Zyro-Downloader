#!/usr/bin/env bash
# Runs the pure-JVM unit tests. Uses the portable JDK when present.
set -e
cd "$(dirname "$0")"
if [ -x "$HOME/workspace/tools/jdk/bin/javac" ]; then
  JAVAC="$HOME/workspace/tools/jdk/bin/javac"
  JAVA="$HOME/workspace/tools/jdk/bin/java"
else
  JAVAC=javac; JAVA=java
fi
rm -rf build/test-classes && mkdir -p build/test-classes
"$JAVAC" -d build/test-classes \
  app/src/main/java/com/zyro/downloader/LinkLogic.java \
  app/src/main/java/com/zyro/downloader/Hls.java \
  app/src/main/java/com/zyro/downloader/Dash.java \
  app/src/main/java/com/zyro/downloader/Analyzer.java \
  app/src/main/java/com/zyro/downloader/ProviderResolver.java \
  app/src/main/java/com/zyro/downloader/UrlNormalizer.java \
  app/src/main/java/com/zyro/downloader/DownloadErrorMapper.java \
  app/src/main/java/com/zyro/downloader/YtDlpOptionPolicy.java \
  app/src/main/java/com/zyro/downloader/PlayableMediaPolicy.java \
  app/src/main/java/com/zyro/downloader/MediaSizeEstimator.java \
  app/src/main/java/com/zyro/downloader/DownloadRetryPolicy.java \
  app/src/main/java/com/zyro/downloader/DownloadLimitPolicy.java \
  app/src/main/java/com/zyro/downloader/UpdateChecksum.java \
  app/src/main/java/com/zyro/downloader/DiagnosticSanitizer.java \
  tests/LinkLogicTest.java \
  tests/DownloadRetryPolicyTest.java \
  tests/PlayableMediaPolicyTest.java \
  tests/MediaSizeEstimatorTest.java \
  tests/UpdateChecksumTest.java \
  tests/DiagnosticSanitizerTest.java
"$JAVA" -cp build/test-classes LinkLogicTest
"$JAVA" -cp build/test-classes DownloadRetryPolicyTest
"$JAVA" -cp build/test-classes PlayableMediaPolicyTest
"$JAVA" -cp build/test-classes MediaSizeEstimatorTest
"$JAVA" -cp build/test-classes UpdateChecksumTest
"$JAVA" -cp build/test-classes DiagnosticSanitizerTest
