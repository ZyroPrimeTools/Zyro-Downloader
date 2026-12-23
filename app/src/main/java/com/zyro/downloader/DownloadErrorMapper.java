package com.zyro.downloader;

/**
 * Single place that turns raw extractor / network / storage failures into
 * short, honest English messages for the user (PRIORITY 1 §4).
 *
 * Rules:
 *  - LOGIN_REQUIRED is shown ONLY when the raw error actually indicates
 *    sign-in / private / age-gate content — never as a catch-all.
 *  - Raw yt-dlp text (including "please report this issue on
 *    github.com/yt-dlp/yt-dlp/issues") never reaches the primary message;
 *    it is kept in {@link #technicalDetails(String)} behind a collapsed toggle.
 *  - HTTP 403/410 expired stream URLs are flagged retryable so the caller
 *    re-resolves a fresh URL once before failing.
 */
public final class DownloadErrorMapper {

    public enum Kind {
        STORAGE_READ_ONLY, PERMISSION_DENIED, NO_SPACE,
        EXTRACTOR_OUTDATED, NETWORK, RATE_LIMITED,
        EXPIRED_URL, LOGIN_REQUIRED, DRM_PROTECTED,
        REMOVED_OR_404, GEO_BLOCKED, UNKNOWN
    }

    /** Stable kind names for the Debug details box / stored debug text. */
    public static final String KIND_READ_ONLY_STORAGE = "READ_ONLY_STORAGE";
    public static final String KIND_NO_SPACE = "NO_SPACE";
    public static final String KIND_EXTRACTOR_OUTDATED = "EXTRACTOR_OUTDATED";
    public static final String KIND_NETWORK_TIMEOUT = "NETWORK_TIMEOUT";
    public static final String KIND_HTTP_403_EXPIRED = "HTTP_403_EXPIRED";
    public static final String KIND_LOGIN_REQUIRED = "LOGIN_REQUIRED";
    public static final String KIND_DRM_PROTECTED = "DRM_PROTECTED";
    public static final String KIND_REMOVED_OR_404 = "REMOVED_OR_404";

    public static final class Mapped {
        public final Kind kind;
        /** Short primary message shown to the user. */
        public final String userMessage;
        /** Raw detail kept for the collapsed "Technical details" toggle. */
        public final String technicalDetails;
        /** True when an automatic re-resolve / retry can plausibly succeed. */
        public final boolean retryable;

        Mapped(Kind kind, String userMessage, String technicalDetails, boolean retryable) {
            this.kind = kind;
            this.userMessage = userMessage;
            this.technicalDetails = technicalDetails == null ? "" : technicalDetails.trim();
            this.retryable = retryable;
        }

        /** Spec kind name, e.g. READ_ONLY_STORAGE / NO_SPACE / HTTP_403_EXPIRED. */
        public String kindName() {
            switch (kind) {
                case STORAGE_READ_ONLY: return KIND_READ_ONLY_STORAGE;
                case PERMISSION_DENIED: return KIND_READ_ONLY_STORAGE;
                case NO_SPACE: return KIND_NO_SPACE;
                case EXTRACTOR_OUTDATED: return KIND_EXTRACTOR_OUTDATED;
                case NETWORK: return KIND_NETWORK_TIMEOUT;
                case EXPIRED_URL: return KIND_HTTP_403_EXPIRED;
                case LOGIN_REQUIRED: return KIND_LOGIN_REQUIRED;
                case DRM_PROTECTED: return KIND_DRM_PROTECTED;
                case REMOVED_OR_404: return KIND_REMOVED_OR_404;
                default: return kind.name();
            }
        }
    }

    private DownloadErrorMapper() { }

    public static Mapped map(String rawError) {
        String raw = rawError == null ? "" : rawError.trim();
        String tech = technicalDetails(raw);
        String lower = raw.toLowerCase(java.util.Locale.US);

        // Storage first: [Errno 30] Read-only file system must never be
        // mislabelled as "Platform link unavailable" / HTTP 400.
        if (lower.contains("errno 30") || lower.contains("read-only file system")
                || lower.contains("read only file system")) {
            return new Mapped(Kind.STORAGE_READ_ONLY,
                "Storage error: the download could not write its temporary file. Delete this failed item and download it again — the updated app saves to a writable folder.",
                tech, false);
        }
        if (lower.contains("permission denied") || lower.contains("eacces")
                || lower.contains("not allowed to write")) {
            return new Mapped(Kind.PERMISSION_DENIED,
                "Storage permission denied. Please check storage permissions or free space, then download again.",
                tech, false);
        }
        if (lower.contains("no space left") || lower.contains("enospc")
                || lower.contains("not enough space") || lower.contains("disk full")) {
            return new Mapped(Kind.NO_SPACE,
                "Not enough free space on this device. Please free up space and try again.",
                tech, false);
        }

        // DRM before generic 403 handling: never retry a DRM stream.
        if (lower.contains("drm") || lower.contains("widevine") || lower.contains("fairplay")
                || lower.contains("contentprotection") || lower.contains("paywall")
                || lower.contains("paid content") || lower.contains("license")) {
            return new Mapped(Kind.DRM_PROTECTED,
                "This content is DRM-protected or paywalled and cannot be downloaded.",
                tech, false);
        }

        // Facebook login/checkpoint redirects are sign-in walls, not HTTP 400
        // and not generic unsupported URLs.
        if (lower.contains("facebook.com/login") || lower.contains("m.facebook.com/login")
                || lower.contains("/checkpoint/") || lower.contains("login.php")
                || lower.contains("fb://profile/")) {
            return new Mapped(Kind.LOGIN_REQUIRED,
                "This platform requires sign-in to open this link.",
                tech, false);
        }

        // Expired CDN links: caller re-resolves once, then retries.
        if (lower.contains("403") || lower.contains("410") || lower.contains("expired")
                || lower.contains("forbidden")) {
            return new Mapped(Kind.EXPIRED_URL,
                "This download link has expired. Getting a fresh link and retrying…",
                tech, true);
        }

        if (lower.contains("429") || lower.contains("rate limit") || lower.contains("too many requests")) {
            return new Mapped(Kind.RATE_LIMITED,
                "The platform is busy right now. Please wait a moment and try again.",
                tech, true);
        }

        if (lower.contains("404") || lower.contains("not found") || lower.contains("video unavailable")
                || lower.contains("has been removed") || lower.contains("deleted")) {
            return new Mapped(Kind.REMOVED_OR_404,
                "This link is deleted or no longer available.",
                tech, false);
        }

        if (lower.contains("geo") || lower.contains("region") || lower.contains("not available in your country")) {
            return new Mapped(Kind.GEO_BLOCKED,
                "This content is not available in your region.",
                tech, false);
        }

        // Sign-in/private ONLY on real auth signals — never a catch-all.
        if (lower.contains("sign in") || lower.contains("log in") || lower.contains("login required")
                || lower.contains("private video") || lower.contains("this video is private")
                || lower.contains("age-restricted") || lower.contains("age restricted")
                || lower.contains("members-only") || lower.contains("join this channel")) {
            return new Mapped(Kind.LOGIN_REQUIRED,
                "This post is private or requires sign-in.",
                tech, false);
        }

        if (lower.contains("cannot parse data") || lower.contains("unexpected response")
                || lower.contains("unable to extract") || lower.contains("failed to parse")
                || lower.contains("unsupported url")) {
            return new Mapped(Kind.EXTRACTOR_OUTDATED,
                "Could not read this link with the current extractor. Try updating the extractor or retry with Browser Fallback.",
                tech, true);
        }

        if (lower.contains("timed out") || lower.contains("timeout") || lower.contains("dns")
                || lower.contains("connection") || lower.contains("network")
                || lower.contains("socket") || lower.contains("unreachable")) {
            return new Mapped(Kind.NETWORK,
                "Connection failed. Check your internet connection and retry.",
                tech, true);
        }

        if (raw.isEmpty()) {
            return new Mapped(Kind.UNKNOWN,
                "This media could not be downloaded. Please try again.",
                tech, true);
        }
        return new Mapped(Kind.UNKNOWN,
            "This media could not be downloaded. Please try another link or try again later.",
            tech, true);
    }

    /** Raw detail with yt-dlp issue-report clutter stripped; for the collapsed toggle only. */
    public static String technicalDetails(String rawError) {
        if (rawError == null) return "";
        String s = rawError.trim()
            .replaceAll("(?i)please report this issue on https?://\\S+", "")
            .replaceAll("(?i)report this issue on https?://\\S+", "")
            .replaceAll("\\s+", " ")
            .trim();
        return s.length() > 900 ? s.substring(0, 900) : s;
    }
}
