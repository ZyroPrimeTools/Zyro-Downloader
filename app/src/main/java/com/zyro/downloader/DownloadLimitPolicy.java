package com.zyro.downloader;

/** Pure validation/migration policy for the finite background download concurrency limit. */
public final class DownloadLimitPolicy {
    public static final int DEFAULT_LIMIT = 2;
    public static final int MAX_LIMIT = 100;

    private DownloadLimitPolicy() { }

    public static int validate(int value) {
        if (value < 1 || value > MAX_LIMIT) {
            throw new IllegalArgumentException("Download limit must be between 1 and " + MAX_LIMIT);
        }
        return value;
    }

    /** Migrate old Unlimited/invalid persisted values into a safe finite limit. */
    public static int migrate(int storedValue, int legacyUnlimitedValue) {
        if (storedValue == legacyUnlimitedValue || storedValue == Integer.MAX_VALUE) {
            return MAX_LIMIT;
        }
        if (storedValue < 1) return DEFAULT_LIMIT;
        return Math.min(MAX_LIMIT, storedValue);
    }
}
