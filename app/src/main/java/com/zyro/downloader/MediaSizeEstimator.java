package com.zyro.downloader;

/** Deterministic media size estimation shared by extractor format parsing. */
public final class MediaSizeEstimator {
    private MediaSizeEstimator() { }

    /**
     * Returns bytes using exact size, approximate size, then duration × bitrate.
     * Bitrate is in kilobits per second. Returns -1 when no defensible estimate exists.
     */
    public static long estimateBytes(long exactBytes, long approximateBytes,
                                     long durationSeconds, double bitrateKbps) {
        if (exactBytes > 0) return exactBytes;
        if (approximateBytes > 0) return approximateBytes;
        if (durationSeconds <= 0 || bitrateKbps <= 0
                || Double.isNaN(bitrateKbps) || Double.isInfinite(bitrateKbps)) return -1;
        double bytes = durationSeconds * bitrateKbps * 1000.0 / 8.0;
        if (bytes <= 0 || Double.isNaN(bytes) || Double.isInfinite(bytes)
                || bytes >= Long.MAX_VALUE) return -1;
        return Math.round(bytes);
    }

    /**
     * Display-only estimate when a provider omits filesize and bitrate.
     * The UI always prefixes this value with "~" to distinguish it from an exact size.
     */
    public static long estimateDisplayBytes(long exactBytes, long approximateBytes,
                                            long durationSeconds, double bitrateKbps,
                                            int width, int height, String mediaType) {
        long measured = estimateBytes(exactBytes, approximateBytes, durationSeconds, bitrateKbps);
        if (measured > 0) return measured;
        String type = mediaType == null ? "" : mediaType.toLowerCase(java.util.Locale.US);
        if (durationSeconds > 0) {
            double fallbackKbps;
            if (type.contains("audio")) fallbackKbps = 128.0;
            else if (height >= 2160) fallbackKbps = 12000.0;
            else if (height >= 1440) fallbackKbps = 6500.0;
            else if (height >= 1080) fallbackKbps = 3500.0;
            else if (height >= 720) fallbackKbps = 1600.0;
            else fallbackKbps = 700.0;
            return Math.max(1, Math.round(durationSeconds * fallbackKbps * 1000.0 / 8.0));
        }
        if (type.contains("image") && width > 0 && height > 0) {
            return Math.max(200_000L, Math.round((double) width * height * 0.25));
        }
        if (type.contains("audio")) return 5L * 1024L * 1024L;
        if (type.contains("image")) return 1L * 1024L * 1024L;
        return 10L * 1024L * 1024L;
    }

}
