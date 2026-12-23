package com.zyro.downloader.v2.model

/**
 * Unified v2 data schema (docs/V2-SPEC.md §2).
 * Every extraction layer normalizes into these types so the UI and the
 * Download Manager behave identically regardless of source platform.
 */

enum class Platform { YOUTUBE, TIKTOK, INSTAGRAM, FACEBOOK, X_TWITTER, VIMEO, DAILYMOTION, DIRECT, GENERIC, UNKNOWN }

enum class UrlKind { DIRECT_MEDIA, SINGLE_PAGE, PLAYLIST_OR_COLLECTION, CHANNEL_OR_PROFILE, MIX_RADIO }

enum class TaskStatus {
    QUEUED, RESOLVING, DOWNLOADING, MUXING, PAUSED,
    COMPLETED, FAILED, SKIPPED_DUPLICATE, SKIPPED_USER, CANCELLED
}

enum class ExtractionLayer { DIRECT_PROBE, DOMAIN_EXTRACTOR, HTML_SCAN, WEBVIEW_SNIFF, COOKIE_RETRY, NONE }

/** Headers that must travel with a media URL or CDNs answer 403. */
data class HeaderBundle(
    val userAgent: String? = null,
    val referer: String? = null,
    val origin: String? = null,
    val cookies: String? = null,
    val customHeaders: Map<String, String> = emptyMap(),
) {
    fun toMap(): Map<String, String> = buildMap {
        userAgent?.let { put("User-Agent", it) }
        referer?.let { put("Referer", it) }
        origin?.let { put("Origin", it) }
        cookies?.let { put("Cookie", it) }
        putAll(customHeaders)
    }
}

data class MediaFormat(
    val formatId: String,
    val url: String,
    val container: String,              // mp4, webm, m3u8, mpd, mp3, m4a, mkv...
    val vCodec: String? = null,
    val aCodec: String? = null,
    val resolution: String? = null,     // e.g. "1920x1080"
    val fps: Int? = null,
    val bitrateBps: Long? = null,
    val estimatedBytes: Long? = null,
    val isVideoOnly: Boolean = false,
    val isAudioOnly: Boolean = false,
    val requiresMux: Boolean = false,
    val isDrmProtected: Boolean = false,
    val headers: HeaderBundle = HeaderBundle(),
    val expiresAtEpochMs: Long? = null,
)

data class SubtitleTrack(val lang: String, val url: String, val ext: String = "vtt")

data class MediaItem(
    val platform: Platform,
    val mediaId: String,
    val originalUrl: String,
    val title: String,
    val uploader: String? = null,
    val durationSec: Long? = null,
    val thumbnailUrl: String? = null,
    val subtitles: List<SubtitleTrack> = emptyList(),
    val formats: List<MediaFormat> = emptyList(),
    val extractionLayer: ExtractionLayer = ExtractionLayer.NONE,
)

/** Lightweight playlist entry — Phase A (flat preview) only carries these. */
data class PlaylistEntry(
    val index: Int,                     // 1-based position in playlist
    val mediaId: String,
    val url: String,
    val title: String,
    val durationSec: Long? = null,
    val thumbnailUrl: String? = null,
    val isLive: Boolean = false,
    val isUnavailable: Boolean = false, // private / deleted / members-only stub
)

data class PlaylistContainer(
    val playlistId: String,
    val title: String,
    val uploader: String? = null,
    val totalCount: Int,
    val entries: List<PlaylistEntry>,
    val nextCursor: String? = null,
    val isLiveFeed: Boolean = false,
)

/**
 * Persistent download task — mirrors the Room entity in
 * `download/Entities.kt`. Kept as a plain model so the queue engine
 * (and its JVM tests) never depends on Android.
 */
data class DownloadTask(
    val taskId: String,
    val playlistId: String? = null,
    val playlistIndex: Int? = null,
    val sourceUrl: String,
    val platform: Platform,
    val mediaId: String,
    val targetFormatSpec: String,
    var outputPath: String,
    var status: TaskStatus = TaskStatus.QUEUED,
    var bytesDownloaded: Long = 0,
    var totalBytes: Long = -1,
    var speedBps: Long = 0,
    var retryCount: Int = 0,
    var errorCode: String? = null,
    var errorMessage: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    var updatedAt: Long = System.currentTimeMillis(),
) {
    /** Failure isolation: one bad item never blocks the queue (§5). */
    fun fail(code: String, message: String) {
        status = TaskStatus.FAILED
        errorCode = code
        errorMessage = message
        updatedAt = System.currentTimeMillis()
    }
    fun skipDuplicate() {
        status = TaskStatus.SKIPPED_DUPLICATE
        updatedAt = System.currentTimeMillis()
    }
}

/** Structured errors — mapped to user messages in docs/V2-SPEC.md §6.5. */
sealed class ExtractError(val code: String, val userMessage: String, val recoverable: Boolean = true) {
    class DrmProtected : ExtractError("DRM_PROTECTED", "This stream is DRM-protected and cannot be downloaded.", recoverable = false)
    class CaptchaBlocked : ExtractError("CAPTCHA", "The site is asking for a CAPTCHA. Open the page in your browser and try again.", recoverable = false)
    class LoginRequired : ExtractError("LOGIN_REQUIRED", "This content needs a logged-in session. Add cookies in Settings and retry.")
    class Forbidden(val httpCode: Int = 403) : ExtractError("HTTP_$httpCode", "The server refused access (403). The link may have expired — resolving a fresh URL.")
    class Gone : ExtractError("HTTP_410", "This link has expired or been removed.", recoverable = false)
    class RateLimited : ExtractError("HTTP_429", "Too many requests. Waiting before retrying…")
    class GeoBlocked : ExtractError("GEO_BLOCKED", "This content is not available in your region.", recoverable = false)
    class PrivateOrDeleted : ExtractError("UNAVAILABLE", "This item is private or was deleted.", recoverable = false)
    class Network(val detail: String) : ExtractError("NETWORK", "Network error: $detail")
    class NoStreamFound : ExtractError("NO_STREAM", "No downloadable media found at this link.", recoverable = false)
    class LowStorage(val neededBytes: Long, val freeBytes: Long) :
        ExtractError("LOW_STORAGE", "Not enough free space. Need ~${neededBytes / (1024 * 1024)} MB, free: ${freeBytes / (1024 * 1024)} MB.", recoverable = false)
}

sealed interface ExtractResult {
    data class Single(val item: MediaItem) : ExtractResult
    data class Playlist(val container: PlaylistContainer) : ExtractResult
    data class Failure(val error: ExtractError) : ExtractResult
}
