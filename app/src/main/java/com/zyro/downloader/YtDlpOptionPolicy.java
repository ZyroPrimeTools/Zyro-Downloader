package com.zyro.downloader;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Guards the CLI-like flags sent to the bundled Zyro runner; unsupported flags are rejected. */
public final class YtDlpOptionPolicy {
    private static final Set<String> VALUE_FLAGS = new HashSet<>(Arrays.asList(
        "-f", "--format", "-o", "--output", "--cookies", "--proxy", "--add-header",
        "--user-agent", "--referer", "--audio-format", "--audio-quality", "--sub-lang", "--merge-output-format",
        "--extractor-args", "--retries", "--fragment-retries", "--extractor-retries",
        "--js-runtimes", "--impersonate", "--ffmpeg-location"));
    private static final Set<String> BOOLEAN_FLAGS = new HashSet<>(Arrays.asList(
        "--restrict-filenames", "--newline", "--no-playlist", "--no-warnings", "-F", "-x", "--extract-audio", "--write-sub"));

    private YtDlpOptionPolicy() { }

    /** Throws before a request reaches the bundled Python runner if a flag is not supported. */
    public static void validate(List<String> flags) {
        if (flags == null) return;
        for (int i = 0; i < flags.size();) {
            String flag = flags.get(i);
            if (VALUE_FLAGS.contains(flag)) {
                if (i + 1 >= flags.size() || flags.get(i + 1) == null || flags.get(i + 1).isEmpty()) {
                    throw new IllegalArgumentException("Missing value for supported yt-dlp option: " + flag);
                }
                i += 2;
            } else if (BOOLEAN_FLAGS.contains(flag)) {
                i++;
            } else {
                throw new IllegalArgumentException("Unsupported bundled yt-dlp option: " + flag);
            }
        }
    }
}
