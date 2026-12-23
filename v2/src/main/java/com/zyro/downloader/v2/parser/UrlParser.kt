package com.zyro.downloader.v2.parser

import com.zyro.downloader.v2.model.Platform
import com.zyro.downloader.v2.model.UrlKind
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * Phase 1 — Input Parsing & URL Classification (docs/V2-SPEC.md §1).
 * Pure JVM (no Android imports) so it is unit-testable as-is.
 */
object UrlParser {

    private val URL_REGEX = Regex("""https?://[^\s<>"'()\[\]{}|]+""", RegexOption.IGNORE_CASE)

    /** Tracking params stripped on normalize; media ids (v/list/index/t/id) are kept. */
    private val TRACKING_PARAMS = setOf(
        "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content",
        "si", "fbclid", "igsh", "igshid", "gclid", "dclid", "msclkid",
        "feature", "ref", "referrer", "share_id", "spm", "_t", "_r",
    )

    /** Extract every valid http/https URL from messy shared text. */
    fun extractUrls(raw: String): List<String> =
        URL_REGEX.findAll(raw)
            .map { trimUrlEnd(it.value) }
            .filter { it.length > "https://".length }
            .distinct()
            .toList()

    /** Trailing punctuation from sentences ("…see this https://x/y.") is not part of the URL. */
    private fun trimUrlEnd(url: String): String {
        var u = url
        while (u.isNotEmpty() && u.last() in ".,;:!?") u = u.dropLast(1)
        // Balanced-paren guard: drop a trailing ')' only if the URL has no '('.
        if (u.endsWith(")") && !u.contains("(")) u = u.dropLast(1)
        return u
    }

    data class ParsedUrl(
        val raw: String,
        val normalized: String,
        val platform: Platform,
        val kind: UrlKind,
        val mediaId: String?,
        val playlistId: String?,
        val playlistIndex: Int?,
    )

    fun parse(rawUrl: String): ParsedUrl {
        val normalized = normalize(rawUrl)
        val uri = runCatching { URI(normalized) }.getOrNull()
        val host = uri?.host?.lowercase().orEmpty()
        val path = uri?.path?.lowercase().orEmpty()
        val query = parseQuery(uri?.rawQuery)
        val platform = detectPlatform(host)

        val mediaId = query["v"] ?: query["id"] ?: shortCodeId(path)
        val playlistId = query["list"]
        val playlistIndex = query["index"]?.toIntOrNull()

        val kind = classify(platform, host, path, query, normalized)
        return ParsedUrl(rawUrl, normalized, platform, kind, mediaId, playlistId, playlistIndex)
    }

    /** Strip tracking params, drop fragment, lowercase scheme+host. Path/query case is preserved. */
    fun normalize(rawUrl: String): String {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrElse { return rawUrl.trim() }
        val scheme = (uri.scheme ?: "https").lowercase()
        val host = uri.host?.lowercase() ?: return rawUrl.trim()
        val portPart = if (uri.port > 0 && uri.port != 80 && uri.port != 443) ":${uri.port}" else ""
        val kept = parseQuery(uri.rawQuery)
            .filterKeys { it.lowercase() !in TRACKING_PARAMS }
            .entries.joinToString("&") { "${enc(it.key)}=${enc(it.value)}" }
        val path = uri.rawPath?.ifEmpty { "/" } ?: "/"
        return if (kept.isEmpty()) "$scheme://$host$portPart$path" else "$scheme://$host$portPart$path?$kept"
    }

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrEmpty()) return emptyMap()
        return rawQuery.split("&").mapNotNull { part ->
            val eq = part.indexOf('=')
            if (eq < 0) null else {
                val k = URLDecoder.decode(part.substring(0, eq), StandardCharsets.UTF_8.name())
                val v = URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8.name())
                k to v
            }
        }.toMap()
    }

    private fun enc(s: String): String =
        java.net.URLEncoder.encode(s, StandardCharsets.UTF_8.name()).replace("+", "%20")

    private fun detectPlatform(host: String): Platform = when {
        host.endsWith("youtube.com") || host == "youtu.be" || host.endsWith("music.youtube.com") -> Platform.YOUTUBE
        host.endsWith("tiktok.com") -> Platform.TIKTOK
        host.endsWith("instagram.com") -> Platform.INSTAGRAM
        host.endsWith("facebook.com") || host == "fb.watch" || host.endsWith("fb.com") -> Platform.FACEBOOK
        host == "x.com" || host.endsWith("twitter.com") -> Platform.X_TWITTER
        host.endsWith("vimeo.com") -> Platform.VIMEO
        host.endsWith("dailymotion.com") || host == "dai.ly" -> Platform.DAILYMOTION
        else -> Platform.UNKNOWN
    }

    /** Short-link codes: youtu.be/<id>, vm.tiktok.com/<code>, fb.watch/<code>. */
    private fun shortCodeId(path: String): String? {
        val seg = path.trim('/').substringBefore('/')
        return seg.takeIf { it.length in 4..64 && it.none { c -> c.isWhitespace() } }
    }

    private fun classify(
        platform: Platform, host: String, path: String,
        query: Map<String, String>, normalized: String,
    ): UrlKind {
        val lowerUrl = normalized.lowercase()
        val isDirectExt = listOf(".mp4", ".webm", ".mkv", ".mp3", ".m4a", ".ogg", ".wav", ".m3u8", ".mpd")
            .any { path.endsWith(it) }
        if (isDirectExt || lowerUrl.contains("mime=video") || lowerUrl.contains("/videoplayback")) {
            return UrlKind.DIRECT_MEDIA
        }
        // YouTube mixes/radios are effectively infinite — caller must cap-prompt (§1).
        if (platform == Platform.YOUTUBE && (query["list"]?.startsWith("RD") == true || path.contains("/watch") && query["list"]?.startsWith("RD") == true)) {
            return UrlKind.MIX_RADIO
        }
        if (query.containsKey("list") || path.contains("/playlist") || path.contains("/album")) {
            return UrlKind.PLAYLIST_OR_COLLECTION
        }
        if (path.contains("/channel/") || path.contains("/c/") || path.contains("/@") ||
            Regex("""/(user|profile|people)/""").containsMatchIn(path)
        ) {
            return UrlKind.CHANNEL_OR_PROFILE
        }
        return UrlKind.SINGLE_PAGE
    }
}
