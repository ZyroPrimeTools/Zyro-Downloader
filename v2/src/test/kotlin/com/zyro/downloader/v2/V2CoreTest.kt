package com.zyro.downloader.v2

import com.zyro.downloader.v2.model.*
import com.zyro.downloader.v2.download.QueueEngine
import com.zyro.downloader.v2.parser.UrlParser
import com.zyro.downloader.v2.playlist.FormatPreset
import com.zyro.downloader.v2.playlist.PlaylistEngine
import com.zyro.downloader.v2.playlist.PlaylistFilter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class V2CoreTest {

    // ---- Phase 1: parsing & classification ----

    @Test
    fun `extracts urls from messy shared text`() {
        val urls = UrlParser.extractUrls(
            "Watch this https://vm.tiktok.com/ZM8abc/ and https://youtu.be/dQw4w9WgXcQ?si=xyz lol"
        )
        assertEquals(2, urls.size)
        assertTrue(urls[0].startsWith("https://vm.tiktok.com/"))
        assertTrue(urls[1].startsWith("https://youtu.be/"))
    }

    @Test
    fun `multi-url batch paste`() {
        val urls = UrlParser.extractUrls("https://a.com/1.mp4\nhttps://b.com/2.mp4 https://c.com/3.mp4")
        assertEquals(3, urls.size)
    }

    @Test
    fun `strips tracking params but keeps media params`() {
        val n = UrlParser.normalize("https://www.youtube.com/watch?v=abc123&list=PL9&index=3&utm_source=share&si=zzz&fbclid=q")
        assertTrue(n.contains("v=abc123"), n)
        assertTrue(n.contains("list=PL9"), n)
        assertTrue(n.contains("index=3"), n)
        assertFalse(n.contains("utm_source"), n)
        assertFalse(n.contains("si="), n)
        assertFalse(n.contains("fbclid"), n)
    }

    @Test
    fun `classifies youtube playlist and mix`() {
        assertEquals(UrlKind.PLAYLIST_OR_COLLECTION,
            UrlParser.parse("https://youtube.com/playlist?list=PL123").kind)
        assertEquals(UrlKind.MIX_RADIO,
            UrlParser.parse("https://youtube.com/watch?v=x&list=RD123").kind)
        assertEquals(UrlKind.SINGLE_PAGE,
            UrlParser.parse("https://youtu.be/dQw4w9WgXcQ").kind)
        assertEquals(UrlKind.DIRECT_MEDIA,
            UrlParser.parse("https://cdn.example.com/movie.mp4").kind)
        assertEquals(UrlKind.CHANNEL_OR_PROFILE,
            UrlParser.parse("https://youtube.com/@somechannel").kind)
    }

    @Test
    fun `detects platform and ids`() {
        val p = UrlParser.parse("https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=PL9&index=7")
        assertEquals(Platform.YOUTUBE, p.platform)
        assertEquals("dQw4w9WgXcQ", p.mediaId)
        assertEquals("PL9", p.playlistId)
        assertEquals(7, p.playlistIndex)
    }

    @Test
    fun `queue exposes manual pause resume cancel retry remove controls`() {
        val engine = QueueEngine(
            maxRetries = 0,
            resolver = { MediaFormat("f", "https://cdn.example/f.mp4", "mp4") },
            downloader = { _, _, _ -> },
        )
        val task = DownloadTask(
            taskId = "manual-1", sourceUrl = "https://example.com/post",
            platform = Platform.TIKTOK, mediaId = "m1", targetFormatSpec = "f", outputPath = "/tmp/f.mp4"
        )
        engine.enqueue(task)
        assertTrue(engine.pause("manual-1"))
        assertEquals(TaskStatus.PAUSED, task.status)
        assertTrue(engine.resume("manual-1"))
        assertEquals(TaskStatus.QUEUED, task.status)
        assertTrue(engine.cancel("manual-1"))
        assertEquals(TaskStatus.CANCELLED, task.status)
        assertTrue(engine.retry("manual-1"))
        assertEquals(TaskStatus.QUEUED, task.status)
        assertTrue(engine.remove("manual-1"))
        assertFalse(engine.remove("manual-1"))
    }

    // ---- Phase 4: playlist selection, filtering, naming ----

    @Test
    fun `range selection syntax`() {
        val sel = PlaylistEngine.parseSelection("1-3, 5, 8-9", total = 10)
        assertEquals(setOf(1, 2, 3, 5, 8, 9), sel)
        assertEquals(10, PlaylistEngine.parseSelection("", 10).size)
        assertEquals(setOf(2, 3), PlaylistEngine.parseSelection("99, 2-3, -5", 10))
    }

    @Test
    fun `invert selection`() {
        assertEquals(setOf(2, 4), PlaylistEngine.invertSelection(setOf(1, 3), 4))
    }

    @Test
    fun `filters skip live unavailable downloaded and short items`() {
        val entries = listOf(
            PlaylistEntry(1, "a", "https://x/a", "A", durationSec = 600),
            PlaylistEntry(2, "b", "https://x/b", "B live", durationSec = 600, isLive = true),
            PlaylistEntry(3, "c", "https://x/c", "C gone", durationSec = 600, isUnavailable = true),
            PlaylistEntry(4, "d", "https://x/d", "D short", durationSec = 12),
            PlaylistEntry(5, "e", "https://x/e", "E done", durationSec = 600),
        )
        val archive = setOf(PlaylistEngine.archiveKey(Platform.UNKNOWN, "e", ""))
        val kept = PlaylistEngine.applyFilter(
            entries, (1..5).toSet(),
            PlaylistFilter(skipLive = true, minDurationSec = 60, skipDownloaded = true, skipUnavailable = true),
            archive,
        )
        assertEquals(listOf(1), kept.map { it.index })
    }

    @Test
    fun `preset falls back below target instead of failing`() {
        val item = MediaItem(Platform.YOUTUBE, "m1", "https://youtu.be/m1", "T", formats = listOf(
            MediaFormat("720", "https://x/720.mp4", "mp4", resolution = "1280x720"),
            MediaFormat("360", "https://x/360.mp4", "mp4", resolution = "640x360"),
        ))
        assertEquals("720", PlaylistEngine.pickFormat(item, FormatPreset.BEST_1080_MP4)?.formatId)
        val audioItem = MediaItem(Platform.YOUTUBE, "m2", "https://youtu.be/m2", "T", formats = listOf(
            MediaFormat("a128", "https://x/a.m4a", "m4a", isAudioOnly = true, bitrateBps = 128_000),
            MediaFormat("a256", "https://x/b.m4a", "m4a", isAudioOnly = true, bitrateBps = 256_000),
        ))
        assertEquals("a256", PlaylistEngine.pickFormat(audioItem, FormatPreset.AUDIO_M4A_192)?.formatId)
    }

    @Test
    fun `filename template and sanitizer block traversal`() {
        val name = PlaylistEngine.renderFileName(
            "{playlist_index:03d} - {title} [{id}].{ext}",
            index = 7, title = "../../evil:bad*name?", mediaId = "vid1", ext = "mp4",
        )
        assertFalse(name.contains("/"), name)
        assertFalse(name.contains(".."), name)
        assertTrue(name.startsWith("007 - "), name)
        assertTrue(name.endsWith(".mp4"), name)
        // Emoji / RTL titles survive sanitizing.
        val emoji = PlaylistEngine.sanitizeFileName("my 🎬 video عنوان.mp4")
        assertTrue(emoji.contains("🎬"), emoji)
        assertTrue(emoji.contains("عنوان"), emoji)
    }

    @Test
    fun `m3u export is index ordered`() {
        val m3u = PlaylistEngine.buildM3u(listOf(3 to "/z/3.mp4", 1 to "/z/1.mp4", 2 to "/z/2.mp4"))
        val lines = m3u.lines().filter { it.startsWith("/z/") }
        assertEquals(listOf("/z/1.mp4", "/z/2.mp4", "/z/3.mp4"), lines)
    }
}
