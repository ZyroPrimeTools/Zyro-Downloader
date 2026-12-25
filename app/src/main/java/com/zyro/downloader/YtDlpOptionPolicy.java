package com.zyro.downloader;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Guards the CLI-like flags sent to the pinned v2.0.2 runner, which silently ignores unknown flags. */
public final class YtDlpOptionPolicy {
    private static final Set<String> VALUE_FLAGS = new HashSet<>(Arrays.asList(
        "-f", "--format", "-o", "--output", "--cookies", "--proxy", "--add-header",
        "--user-agent", "--audio-format", "--audio-quality", "--sub-lang", "--merge-output-format",
        "--extractor-args"));
    private static final Set<String> BOOLEAN_FLAGS = new HashSet<>(Arrays.asList(
        "--restrict-filenames", "--newline", "--no-playlist", "-F", "-x", "--extract-audio", "--write-sub"));

    private YtDlpOptionPolicy() { }

    /** Throws before a request reaches the runner if a flag is not in its v2.0.2 map. */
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
                throw new IllegalArgumentException("Unsupported yt-dlp-android 2.0.2 option: " + flag);
            }
        }
    }
}
