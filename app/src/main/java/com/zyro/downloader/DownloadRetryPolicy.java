package com.zyro.downloader;

import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

/** Bounded retry timing for transient server failures. Never retries a permanent platform refusal. */
public final class DownloadRetryPolicy {
    private static final long BASE_BACKOFF_MS = 2_000L;
    private static final long MAX_BACKOFF_MS = 15_000L;
    private static final long MAX_RETRY_AFTER_MS = 60_000L;

    private DownloadRetryPolicy() { }

    /** Parse Retry-After as delta-seconds or an RFC 1123 HTTP date; -1 means absent/invalid. */
    public static long parseRetryAfterMillis(String value, long nowMillis) {
        if (value == null || value.trim().isEmpty()) return -1L;
        String input = value.trim();
        try {
            long seconds = Long.parseLong(input);
            if (seconds < 0) return -1L;
            if (seconds >= MAX_RETRY_AFTER_MS / 1_000L) return MAX_RETRY_AFTER_MS;
            return seconds * 1_000L;
        } catch (NumberFormatException ignored) { }
        try {
            long target = ZonedDateTime.parse(input, DateTimeFormatter.RFC_1123_DATE_TIME)
                .toInstant().toEpochMilli();
            return Math.max(0L, Math.min(MAX_RETRY_AFTER_MS, target - nowMillis));
        } catch (Exception ignored) {
            return -1L;
        }
    }

    /** Exponential backoff: 2, 4, 8, then cap at 15 seconds. */
    public static long backoffMillis(int completedRetries) {
        int shift = Math.max(0, Math.min(20, completedRetries));
        return Math.min(MAX_BACKOFF_MS, BASE_BACKOFF_MS << shift);
    }

    /** Server Retry-After can extend (but never shorten) our local backoff. */
    public static long backoffMillis(int completedRetries, long retryAfterMs) {
        long local = backoffMillis(completedRetries);
        long server = Math.max(0L, Math.min(MAX_RETRY_AFTER_MS, retryAfterMs));
        return Math.max(local, server);
    }
}
