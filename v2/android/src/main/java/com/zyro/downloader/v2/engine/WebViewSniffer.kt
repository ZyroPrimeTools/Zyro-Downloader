package com.zyro.downloader.v2.engine

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.zyro.downloader.v2.model.HeaderBundle
import com.zyro.downloader.v2.model.MediaFormat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/**
 * Layer 4 — Hidden WebView JS Sniffer + Header Capture (docs/V2-SPEC.md §3.4).
 *
 * Loads the page in a sandboxed, lifecycle-aware hidden WebView and intercepts
 * media requests via [WebViewClient.shouldInterceptRequest]. Every discovered
 * stream is bound to a full [HeaderBundle] (Referer / Origin / User-Agent /
 * CookieManager cookies) — without headers, CDNs return 403.
 *
 * Android-only: this file is excluded from the pure-JVM core tests.
 */
object WebViewSniffer {

    private val MEDIA_EXT = listOf(".m3u8", ".mpd", ".mp4", ".webm", ".mkv", ".mp3", ".m4a", ".aac", ".ogg")
    private val MEDIA_MIME = listOf("video/", "audio/", "application/vnd.apple.mpegurl", "application/dash+xml", "application/x-mpegurl")

    /**
     * Sniff [url] for [timeoutMs]. Returns formats with captured headers,
     * or an empty list on timeout / failure (caller falls through to L5).
     */
    suspend fun sniff(
        context: Context,
        url: String,
        timeoutMs: Long = 25_000,
        maxResults: Int = 12,
    ): List<MediaFormat> = withTimeoutOrNull(timeoutMs) {
        sniffInternal(context.applicationContext, url, maxResults)
    } ?: emptyList()

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun sniffInternal(context: Context, url: String, maxResults: Int): List<MediaFormat> =
        suspendCancellableCoroutine { cont ->
            val found = ConcurrentHashMap<String, MediaFormat>()
            val ua = runCatching {
                @Suppress("DEPRECATION")
                WebView(context).settings.userAgentString
            }.getOrDefault(ExtractorEngine.DESKTOP_UA)
            val origin = runCatching { URL(url).let { "${it.protocol}://${it.host}" } }.getOrDefault("")

            val webView = WebView(context)
            webView.settings.javaScriptEnabled = true
            webView.settings.domStorageEnabled = true
            webView.settings.userAgentString = ua

            fun finish() {
                val list = found.values.take(maxResults).toList()
                runCatching { webView.stopLoading(); webView.destroy() }
                if (cont.isActive) cont.resume(list)
            }

            webView.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val reqUrl = request.url?.toString().orEmpty()
                    if (reqUrl.isEmpty()) return null
                    val path = reqUrl.substringBefore('?').lowercase()
                    val accept = request.requestHeaders?.get("Accept")?.lowercase().orEmpty()
                    val isMedia = MEDIA_EXT.any { path.endsWith(it) } ||
                        MEDIA_MIME.any { accept.contains(it) } ||
                        reqUrl.contains("videoplayback", true) ||
                        reqUrl.contains("/hls/", true)
                    if (isMedia && !found.containsKey(reqUrl)) {
                        val cookies = runCatching {
                            CookieManager.getInstance().getCookie(reqUrl)
                        }.getOrNull()
                        val headers = HeaderBundle(
                            userAgent = request.requestHeaders?.get("User-Agent") ?: ua,
                            referer = request.requestHeaders?.get("Referer") ?: url,
                            origin = request.requestHeaders?.get("Origin") ?: origin,
                            cookies = cookies,
                            customHeaders = request.requestHeaders
                                ?.filterKeys { it.equals("Authorization", true) || it.startsWith("X-", true) }
                                .orEmpty(),
                        )
                        val container = MEDIA_EXT.firstOrNull { path.endsWith(it) }
                            ?.trimStart('.') ?: "mp4"
                        found[reqUrl] = MediaFormat(
                            formatId = "webview-${found.size}",
                            url = reqUrl,
                            container = container,
                            isAudioOnly = container in listOf("mp3", "m4a", "aac", "ogg"),
                            headers = headers,
                        )
                        if (found.size >= maxResults) finish()
                    }
                    return null // never block the page; observation only
                }

                override fun onPageFinished(view: WebView, finishedUrl: String) {
                    // Give late XHR/fetch media a short grace period, then finish.
                    view.postDelayed({ finish() }, 3_000)
                }
            }

            cont.invokeOnCancellation {
                runCatching { webView.stopLoading(); webView.destroy() }
            }

            webView.loadUrl(url)
        }
}
