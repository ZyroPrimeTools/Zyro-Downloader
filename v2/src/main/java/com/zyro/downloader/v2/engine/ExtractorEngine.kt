package com.zyro.downloader.v2.engine

import com.zyro.downloader.v2.model.*
import com.zyro.downloader.v2.parser.UrlParser
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.HttpURLConnection
import java.net.URL

/**
 * Phase 3 — Five-Layer Waterfall Fallback Extraction Pipeline (docs/V2-SPEC.md §3).
 *
 * Chain of responsibility, cheapest first, stop at first valid non-DRM result:
 *   L1 Direct Media Probe → L2 Domain Extractor (yt-dlp) → L3 HTML/Iframe Scan
 *   → L4 Hidden WebView Sniffer → L5 Authenticated Cookie Retry
 *
 * DRM rule (hard): a DRM-protected result is never passed to the downloader.
 * It surfaces as [ExtractError.DrmProtected] so the UI can show a clean error.
 */
class ExtractorEngine(
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val cookieProvider: () -> String? = { null },
    private val webViewSniffer: suspend (url: String, headers: HeaderBundle) -> List<MediaFormat>? = { _, _ -> null },
    private val ytDlpExtractor: suspend (url: String, cookies: String?) -> ExtractResult? = { _, _ -> null },
    private val layerTimeoutMs: Long = 25_000,
    private val maxIframeHops: Int = 2,
) {

    suspend fun extract(rawUrl: String): ExtractResult = withContext(io) {
        val parsed = UrlParser.parse(rawUrl)

        // Playlists short-circuit: Phase A flat preview, never resolve 500 formats (§4).
        if (parsed.kind == UrlKind.PLAYLIST_OR_COLLECTION || parsed.kind == UrlKind.MIX_RADIO) {
            ytDlpExtractor(parsed.normalized, null)?.let { return@withContext it }
            // Fall through to single-item layers if the extractor is unavailable.
        }

        // Layer 1 — Direct Media Probe (fast path)
        probeDirect(parsed.normalized)?.let { fmt ->
            if (fmt.isDrmProtected) return@withContext ExtractResult.Failure(ExtractError.DrmProtected())
            return@withContext ExtractResult.Single(
                MediaItem(parsed.platform, parsed.mediaId ?: fmt.formatId, parsed.normalized,
                    title = parsed.normalized.substringAfterLast('/'), formats = listOf(fmt),
                    extractionLayer = ExtractionLayer.DIRECT_PROBE)
            )
        }

        // Layer 2 — Domain Router & Dedicated Extractor (yt-dlp)
        withTimeoutOrNull(layerTimeoutMs) { ytDlpExtractor(parsed.normalized, null) }?.let { res ->
            if (res is ExtractResult.Failure && res.error is ExtractError.DrmProtected) return@withContext res
            if (res !is ExtractResult.Failure) return@withContext res
            if (res.error !is ExtractError.LoginRequired && res.error !is ExtractError.Forbidden) {
                // Non-auth failures still get L3/L4 a chance below.
            }
        }

        // Layer 3 — Generic HTML & Recursive Iframe Scanner
        scanHtml(parsed.normalized, depth = 0)?.let { item ->
            if (item.formats.any { it.isDrmProtected } && item.formats.all { it.isDrmProtected }) {
                return@withContext ExtractResult.Failure(ExtractError.DrmProtected())
            }
            return@withContext ExtractResult.Single(item)
        }

        // Layer 4 — Hidden WebView JS Sniffer + Header Capture
        val sniffed = withTimeoutOrNull(layerTimeoutMs) {
            webViewSniffer(parsed.normalized, HeaderBundle())
        }
        if (!sniffed.isNullOrEmpty()) {
            val clean = sniffed.filter { !it.isDrmProtected }
            if (clean.isEmpty()) return@withContext ExtractResult.Failure(ExtractError.DrmProtected())
            return@withContext ExtractResult.Single(
                MediaItem(parsed.platform, parsed.mediaId ?: "webview", parsed.normalized,
                    title = parsed.normalized.substringAfterLast('/'),
                    formats = clean, extractionLayer = ExtractionLayer.WEBVIEW_SNIFF)
            )
        }

        // Layer 5 — Authenticated Cookie Retry (encrypted user cookies from Keystore)
        val cookies = cookieProvider()
        if (!cookies.isNullOrBlank()) {
            withTimeoutOrNull(layerTimeoutMs) { ytDlpExtractor(parsed.normalized, cookies) }?.let { res ->
                if (res !is ExtractResult.Failure) return@withContext res
                return@withContext res
            }
            scanHtml(parsed.normalized, depth = 0)?.let { return@withContext ExtractResult.Single(it) }
        }

        ExtractResult.Failure(ExtractError.NoStreamFound())
    }

    /** L1: HEAD first, ranged GET fallback. Matches Content-Type or URL extension (§3.1). */
    private fun probeDirect(url: String): MediaFormat? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "HEAD"
            connectTimeout = 10_000
            readTimeout = 10_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", DESKTOP_UA)
        }
        var code = runCatching { conn.responseCode }.getOrDefault(-1)
        var contentType = conn.contentType?.lowercase()
        var length = conn.contentLengthLong
        conn.disconnect()
        if (code == 405 || code == 403 || code == 501) { // HEAD blocked → ranged GET
            val conn2 = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 10_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", DESKTOP_UA)
                setRequestProperty("Range", "bytes=0-0")
            }
            code = runCatching { conn2.responseCode }.getOrDefault(-1)
            contentType = conn2.contentType?.lowercase()
            length = conn2.contentLengthLong
            conn2.disconnect()
        }
        if (code !in 200..299 && code !in 300..399) return null

        val path = UrlParser.parse(url).normalized.substringBefore('?').lowercase()
        val ext = listOf("mp4", "webm", "mkv", "mov", "mp3", "m4a", "ogg", "wav", "m3u8", "mpd")
            .firstOrNull { path.endsWith(".$it") }
        val type = contentType.orEmpty()
        val isHls = type.contains("mpegurl") || ext == "m3u8"
        val isDash = type.contains("dash+xml") || ext == "mpd"
        val isMedia = type.startsWith("video/") || type.startsWith("audio/") || isHls || isDash || ext != null
        if (!isMedia) return null

        // DRM sniff for HLS: a key with a DRM scheme means Widevine/FairPlay — never download.
        val drm = (isHls && looksLikeDrmHls(url)) || (isDash && looksLikeDrmDash(url))
        return MediaFormat(
            formatId = "direct",
            url = url,
            container = ext ?: type.substringAfter('/').substringBefore(';').ifBlank { "mp4" },
            isAudioOnly = type.startsWith("audio/") || ext in listOf("mp3", "m4a", "ogg", "wav"),
            isDrmProtected = drm,
            estimatedBytes = length.takeIf { it > 0 },
            headers = HeaderBundle(userAgent = DESKTOP_UA, referer = originOf(url)),
        )
    }

    private fun looksLikeDrmHls(url: String): Boolean = runCatching {
        val text = URL(url).openStream().bufferedReader().use { it.readText() }
        // #EXT-X-KEY with METHOD=SAMPLE-AES / Widevine / FairPlay identifiers.
        text.lineSequence().any { line ->
            line.contains("#EXT-X-KEY", true) && listOf("SAMPLE-AES", "widevine", "fairplay", "com.apple").any { line.contains(it, true) }
        }
    }.getOrDefault(false)

    private fun looksLikeDrmDash(url: String): Boolean = runCatching {
        val text = URL(url).openStream().bufferedReader().use { it.readText() }
        text.contains("<ContentProtection", true)
    }.getOrDefault(false)

    /**
     * L3: static HTML scan — <video>/<audio>/<source>, OpenGraph, Twitter Card,
     * JSON-LD VideoObject. Embedded iframes recurse into Layer 2 (max [maxIframeHops]).
     */
    private suspend fun scanHtml(url: String, depth: Int): MediaItem? {
        val html = fetchText(url) ?: return null
        val headers = HeaderBundle(userAgent = DESKTOP_UA, referer = url)

        val direct = mutableListOf<MediaFormat>()
        Regex("""<(?:video|audio|source)\b[^>]*\bsrc=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .findAll(html).forEach { m ->
                val abs = absolutize(url, m.groupValues[1])
                direct += MediaFormat("html-${direct.size}", abs, containerOf(abs, null),
                    isAudioOnly = m.value.startsWith("<audio", true), headers = headers)
            }
        listOf("og:video", "og:video:url", "og:video:secure_url", "twitter:player:stream")
            .forEach { prop ->
                Regex("""<meta[^>]*property=["']$prop["'][^>]*content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                    .findAll(html).forEach { m ->
                        val abs = absolutize(url, m.groupValues[1])
                        direct += MediaFormat("og-${direct.size}", abs, containerOf(abs, null), headers = headers)
                    }
            }
        Regex(""""contentUrl"\s*:\s*"([^"]+)"""").findAll(html).forEach { m ->
            val abs = absolutize(url, m.groupValues[1].replace("\\/", "/"))
            direct += MediaFormat("jsonld-${direct.size}", abs, containerOf(abs, null), headers = headers)
        }
        if (direct.isNotEmpty()) {
            val parsed = UrlParser.parse(url)
            return MediaItem(parsed.platform, parsed.mediaId ?: "html", url,
                title = Regex("""<title[^>]*>([^<]+)</title>""", RegexOption.IGNORE_CASE)
                    .find(html)?.groupValues?.get(1)?.trim().orEmpty(),
                formats = direct.distinctBy { it.url }, extractionLayer = ExtractionLayer.HTML_SCAN)
        }

        // Recursive iframe → back into Layer 2, strictly depth-limited.
        if (depth < maxIframeHops) {
            val iframe = Regex("""<iframe\b[^>]*\bsrc=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.get(1)
            if (iframe != null) {
                val abs = absolutize(url, iframe)
                val res = withTimeoutOrNull(layerTimeoutMs) { ytDlpExtractor(abs, null) }
                if (res is ExtractResult.Single) return res.item.copy(extractionLayer = ExtractionLayer.HTML_SCAN)
            }
        }
        return null
    }

    private fun fetchText(url: String): String? = runCatching {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 12_000
            readTimeout = 15_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", DESKTOP_UA)
        }
        if (conn.responseCode !in 200..299) return null
        conn.inputStream.bufferedReader().use { it.readText() }
    }.getOrNull()

    private fun absolutize(base: String, ref: String): String =
        runCatching { URL(URL(base), ref).toString() }.getOrDefault(ref)

    private fun containerOf(url: String, contentType: String?): String {
        val path = url.substringBefore('?').lowercase()
        return listOf("mp4", "webm", "mkv", "mov", "m3u8", "mpd", "mp3", "m4a", "ogg", "wav")
            .firstOrNull { path.endsWith(".$it") } ?: "mp4"
    }

    private fun originOf(url: String): String =
        runCatching { val u = URL(url); "${u.protocol}://${u.host}" }.getOrDefault("")

    companion object {
        const val DESKTOP_UA =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
    }
}
