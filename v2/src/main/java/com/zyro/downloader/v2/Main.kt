package com.zyro.downloader.v2

import com.zyro.downloader.v2.parser.UrlParser
import com.zyro.downloader.v2.playlist.PlaylistEngine

/** Smoke demo for the pure-JVM v2 core: parse messy input, classify, select ranges. */
fun main() {
    val sharedText = "Watch this https://vm.tiktok.com/ZM8abc/ and " +
        "https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=PL123&index=4&utm_source=share"
    val urls = UrlParser.extractUrls(sharedText)
    println("Extracted ${urls.size} URL(s):")
    urls.forEach { raw ->
        val p = UrlParser.parse(raw)
        println("  raw        : ${p.raw}")
        println("  normalized : ${p.normalized}")
        println("  platform=${p.platform} kind=${p.kind} mediaId=${p.mediaId} playlist=${p.playlistId} index=${p.playlistIndex}")
    }
    val sel = PlaylistEngine.parseSelection("1-20, 35, 50-60", total = 60)
    println("Range '1-20, 35, 50-60' over 60 items -> ${sel.size} selected: $sel")
    val name = PlaylistEngine.renderFileName(
        "{playlist_index:03d} - {title} [{id}].{ext}", 7, "My Video: Part 1?", "vid1", "mp4"
    )
    println("Rendered file name: $name")
}
