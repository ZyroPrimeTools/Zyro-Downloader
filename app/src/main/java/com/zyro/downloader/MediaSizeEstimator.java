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
}
