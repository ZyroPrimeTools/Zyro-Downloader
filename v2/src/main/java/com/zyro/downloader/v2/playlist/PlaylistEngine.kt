package com.zyro.downloader.v2.playlist

import com.zyro.downloader.v2.model.*

/**
 * Phase 4 — Playlist Controller + Just-In-Time Queue Engine (docs/V2-SPEC.md §4).
 * Pure logic, no Android imports: selection, filtering, archive checks,
 * filename templating/sanitizing and format fallback are all JVM-testable.
 */

/** Preset chosen once for a whole playlist; per-item fallback steps down automatically. */
data class FormatPreset(
    val label: String,
    val maxHeight: Int? = null,          // null = best available
    val container: String = "mp4",
    val audioOnly: Boolean = false,
    val audioBitrateKbps: Int? = null,
) {
    companion object {
        val BEST_1080_MP4 = FormatPreset("Best Video <= 1080p MP4", maxHeight = 1080)
        val BEST_VIDEO = FormatPreset("Best Video", maxHeight = null)
        val AUDIO_M4A_192 = FormatPreset("Audio Only M4A 192kbps", audioOnly = true, container = "m4a", audioBitrateKbps = 192)
        val AUDIO_MP3 = FormatPreset("Audio Only MP3", audioOnly = true, container = "mp3")
    }
}

data class PlaylistFilter(
    val skipLive: Boolean = true,
    val minDurationSec: Long? = null,    // skips Shorts / very short items when set
    val skipDownloaded: Boolean = true,
    val skipUnavailable: Boolean = true,
)

object PlaylistEngine {

    /**
     * Parse a range selection: "1-20, 35, 50-60" → set of 1-based indexes.
     * Blank input means "select all". Invalid tokens are ignored, never crash.
     */
    fun parseSelection(spec: String?, total: Int): Set<Int> {
        if (spec.isNullOrBlank()) return (1..total).toSet()
        val out = mutableSetOf<Int>()
        spec.split(",").forEach { token ->
            val t = token.trim()
            val range = t.split("-").map { it.trim().toIntOrNull() }
            if (range.size == 2 && range[0] != null && range[1] != null) {
                val a = minOf(range[0]!!, range[1]!!)
                val b = maxOf(range[0]!!, range[1]!!)
                for (i in a..b) if (i in 1..total) out += i
            } else {
                t.toIntOrNull()?.let { if (it in 1..total) out += it }
            }
        }
        return out
    }

    fun invertSelection(selected: Set<Int>, total: Int): Set<Int> =
        (1..total).filter { it !in selected }.toSet()

    /** Apply filters + user selection. Returns entries in playlist order (or reversed). */
    fun applyFilter(
        entries: List<PlaylistEntry>,
        selectedIndexes: Set<Int>,
        filter: PlaylistFilter,
        archiveKeys: Set<String>,
        reverse: Boolean = false,
    ): List<PlaylistEntry> {
        val kept = entries.filter { e ->
            if (e.index !in selectedIndexes) return@filter false
            if (filter.skipLive && e.isLive) return@filter false
            if (filter.skipUnavailable && e.isUnavailable) return@filter false
            if (filter.minDurationSec != null && (e.durationSec ?: Long.MAX_VALUE) < filter.minDurationSec) return@filter false
            if (filter.skipDownloaded && archiveKeys.contains(archiveKey(e))) return@filter false
            true
        }
        return if (reverse) kept.reversed() else kept
    }

    fun archiveKey(platform: Platform, mediaId: String, presetLabel: String): String =
        "${platform.name}|$mediaId|$presetLabel"

    fun archiveKey(entry: PlaylistEntry): String = archiveKey(Platform.UNKNOWN, entry.mediaId, "")

    /**
     * Global preset with smart fallback: prefer the preset, otherwise the best
     * format at-or-below the target height (never fail just because 1080p is absent).
     */
    fun pickFormat(item: MediaItem, preset: FormatPreset): MediaFormat? {
        val usable = item.formats.filter { !it.isDrmProtected }
        if (usable.isEmpty()) return null
        if (preset.audioOnly) {
            val audios = usable.filter { it.isAudioOnly }
            val target = preset.audioBitrateKbps ?: 0
            // Closest bitrate to target; on a tie prefer the higher one (better quality).
            return audios.minWithOrNull(
                compareBy<MediaFormat> { kotlin.math.abs((it.bitrateBps ?: 0) / 1000 - target) }
                    .thenByDescending { it.bitrateBps ?: 0 }
            )
                ?: usable.firstOrNull { it.isAudioOnly }
                ?: usable.minByOrNull { it.bitrateBps ?: Long.MAX_VALUE }
        }
        val muxReady = usable.filter { !it.requiresMux && !it.isAudioOnly }
        val candidates = muxReady.ifEmpty { usable.filter { !it.isAudioOnly } }.ifEmpty { usable }
        fun heightOf(f: MediaFormat): Int =
            f.resolution?.substringAfter('x')?.toIntOrNull() ?: Int.MAX_VALUE
        val within = preset.maxHeight?.let { max ->
            candidates.filter { heightOf(it) <= max }.maxByOrNull { heightOf(it) }
        }
        return within ?: candidates.maxByOrNull { heightOf(it) } ?: candidates.first()
    }

    /** "{playlist_index:03d} - {title} [{id}].{ext}" with strict sanitizing (§4). */
    fun renderFileName(
        template: String,
        index: Int,
        title: String,
        mediaId: String,
        ext: String,
    ): String {
        val rendered = template
            .replace(Regex("""\{playlist_index:(\d+)d\}""")) { m ->
                index.toString().padStart(m.groupValues[1].toInt(), '0')
            }
            .replace("{playlist_index}", index.toString())
            .replace("{title}", title)
            .replace("{id}", mediaId)
            .replace("{ext}", ext.trimStart('.'))
        return sanitizeFileName(rendered)
    }

    /**
     * Strip path traversal, illegal FS chars and null bytes; cap length.
     * Emoji/RTL text is preserved — only truly illegal characters are removed.
     */
    fun sanitizeFileName(name: String): String {
        var s = name.replace("..", ".")
            .replace(Regex("[/\\\\:*?\"<>|\\u0000-\\u001F]"), "_")
            .trim()
            .trimEnd('.')
        if (s.isBlank()) s = "media"
        if (s.length > 180) {
            val extIdx = s.lastIndexOf('.')
            s = if (extIdx > 0 && s.length - extIdx <= 6) {
                s.substring(0, 180 - (s.length - extIdx)) + s.substring(extIdx)
            } else s.substring(0, 180)
        }
        return s
    }

    /** Local .m3u export in correct index order, pointing at downloaded files (§4). */
    fun buildM3u(items: List<Pair<Int, String>>): String = buildString {
        append("#EXTM3U\n")
        items.sortedBy { it.first }.forEach { (index, path) ->
            append("#EXTINF:-1,").append(index).append('\n').append(path).append('\n')
        }
    }
}
