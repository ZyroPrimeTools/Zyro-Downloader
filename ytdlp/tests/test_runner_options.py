import sys
import json
import types
import unittest
from pathlib import Path

# The runner module only needs yt_dlp when its public execute functions are called.
# Stub it so option parsing can be tested on the CI host without Android/Chaquopy.

yt_dlp_stub = types.ModuleType("yt_dlp")
yt_dlp_stub.__path__ = []
class FakeYoutubeDL:
    def __init__(self, options):
        self.options = options
yt_dlp_stub.YoutubeDL = FakeYoutubeDL
networking_stub = types.ModuleType("yt_dlp.networking")
networking_stub.__path__ = []
impersonate_stub = types.ModuleType("yt_dlp.networking.impersonate")
class FakeImpersonateTarget:
    def __init__(self, value):
        self.value = value
    @classmethod
    def from_str(cls, value):
        if value == "invalid":
            raise ValueError("invalid target")
        return cls(value)
impersonate_stub.ImpersonateTarget = FakeImpersonateTarget
sys.modules["yt_dlp"] = yt_dlp_stub
sys.modules["yt_dlp.networking"] = networking_stub
sys.modules["yt_dlp.networking.impersonate"] = impersonate_stub
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src" / "main" / "python"))
import ytdlp_runner


class RunnerOptionsTest(unittest.TestCase):

    def test_attempt_diagnostics_reset_clears_previous_provider_and_fallbacks(self):
        ytdlp_runner._LAST_ERROR_DIAGNOSTICS = {"provider_name": "Snapchat", "bytes_written": 2888013}
        ytdlp_runner._LAST_FALLBACK_ATTEMPTS = [{"provider": "microlink", "http_status": 429}]
        ytdlp_runner._reset_attempt_state()
        self.assertEqual(ytdlp_runner._LAST_ERROR_DIAGNOSTICS, {})
        self.assertEqual(ytdlp_runner._LAST_FALLBACK_ATTEMPTS, [])


    def test_bundled_qjs_path_is_explicitly_wired_to_yt_dlp_ejs(self):
        from unittest.mock import patch
        qjs = "/data/user/0/com.zyro.downloader/files/bin/qjs"
        with patch.dict(ytdlp_runner.os.environ, {"ZYRO_QJS_PATH": qjs}):
            with patch.object(ytdlp_runner.os.path, "isfile", return_value=True):
                with patch.object(ytdlp_runner.os, "access", return_value=True):
                    with patch.object(ytdlp_runner.shutil, "which", return_value=None):
                        options = ytdlp_runner.normalize_ytdlp_options({})
        self.assertEqual(options["js_runtimes"], {"quickjs": {"path": qjs}})

    def test_snapchat_resolver_runs_before_generic_ytdlp_extractor(self):
        from unittest.mock import patch
        fallback = {
            "id": "snap-123",
            "title": "Spotlight",
            "formats": [{
                "format_id": "snapchat-spotlight",
                "url": "https://cf-st.sc-cdn.net/video.mp4",
                "ext": "mp4",
                "vcodec": "h264",
                "acodec": "none",
            }],
            "_zyro_fallback": "snapchat_next_data",
        }
        with patch.object(ytdlp_runner, "_apply_provider_impersonation", lambda *_: None):
            with patch.object(ytdlp_runner, "_provider_fallback_info", return_value=fallback) as resolver:
                with patch.object(ytdlp_runner, "_youtube_dl") as generic:
                    result = json.loads(ytdlp_runner.extract_metadata_json(
                        "https://www.snapchat.com/spotlight/snap-123", {}
                    ))
                resolver.assert_called_once()
                generic.assert_not_called()
                self.assertEqual(result["id"], "snap-123")
                self.assertEqual(result["_zyro_fallback"], "snapchat_next_data")

    def test_impersonate_string_is_converted_to_object_before_youtubedl(self):
        options = ytdlp_runner.normalize_ytdlp_options({"impersonate": "CHROME-152"})
        self.assertIsInstance(options["impersonate"], FakeImpersonateTarget)
        self.assertEqual(options["impersonate"].value, "chrome-152")
        # Restore the explicit stub in case another fixture patched the shared module.
        ytdlp_runner.yt_dlp.YoutubeDL = FakeYoutubeDL
        ydl = ytdlp_runner._youtube_dl({"impersonate": "chrome-152"})
        self.assertIsInstance(ydl.options["impersonate"], FakeImpersonateTarget)

    def test_impersonate_invalid_value_falls_back_to_supported_default_object(self):
        target = ytdlp_runner.to_impersonate_target("invalid")
        self.assertIsInstance(target, FakeImpersonateTarget)
        self.assertEqual(target.value, "chrome-152")

    def test_bridge_option_types_are_validated_and_normalized(self):
        options = ytdlp_runner.normalize_ytdlp_options({
            "http_headers": {"User-Agent": 123},
            "extractor_args": {"youtube": {"player_client": "default"}},
            "js_runtimes": {"quickjs": "/data/local/tmp/qjs"},
        })
        self.assertEqual(options["http_headers"]["User-Agent"], "123")
        self.assertEqual(options["extractor_args"]["youtube"]["player_client"], ["default"])
        self.assertEqual(options["js_runtimes"]["quickjs"], {"path": "/data/local/tmp/qjs"})

    def test_invalid_bridge_container_type_is_rejected(self):
        with self.assertRaisesRegex(TypeError, "http_headers must be a dict"):
            ytdlp_runner.normalize_ytdlp_options({"http_headers": "User-Agent:bad"})


    def test_retry_options_are_integer_and_default_to_single_attempt(self):
        options = ytdlp_runner.normalize_ytdlp_options({})
        self.assertEqual(options["retries"], 0)
        self.assertEqual(options["fragment_retries"], 0)
        self.assertEqual(options["extractor_retries"], 0)
        parsed = ytdlp_runner._cli_to_opts([
            "--retries", "0", "--fragment-retries", "0", "--extractor-retries", "0"
        ])
        self.assertEqual(parsed["retries"], 0)
        self.assertIsInstance(parsed["retries"], int)

    def test_negative_retry_count_is_rejected(self):
        with self.assertRaisesRegex(ValueError, "non-negative integers"):
            ytdlp_runner._cli_to_opts(["--retries", "-1"])


    def test_dash_video_audio_ids_are_one_ytdlp_merge_job(self):
        from pathlib import Path
        root = Path(__file__).resolve().parents[2]
        source = (root / "app/src/main/java/com/zyro/downloader/YtDlpMediaEngine.java").read_text(encoding="utf-8")
        pair_start = source.index('String pairSelector = videoId + "+" + audioId')
        pair_end = source.index('File video = fetchFormat(context, url, videoId, videoProfile', pair_start)
        pair_branch = source[pair_start:pair_end]
        self.assertIn('fetchFormat(context, url, pairSelector, videoProfile', pair_branch)
        self.assertIn('best[protocol^=http][vcodec!=none][acodec!=none]', pair_branch)
        self.assertIn('video-progressive', pair_branch)
        self.assertNotIn('fetchFormat(context, url, videoId, videoProfile', pair_branch)
        self.assertNotIn('fetchFormat(context, url, audioId, audioProfile', pair_branch)
        self.assertIn('request.addOption("--merge-output-format", "mp4")', source)
        self.assertIn('request.addOption("--ffmpeg-location", ffmpegLocation)', source)
        self.assertIn("private static String ffmpegExecutablePath()", source)
        self.assertNotIn('fetchFormat(context, url, audioId, audioProfile', source)
        self.assertIn('-map 0:v:0? -map 0:a:0? -c copy', source)
        self.assertIn('-c:v libx264 -preset ultrafast -crf 23', source)
        self.assertIn('-c:a aac -b:a 192k', source)
        self.assertIn('FFmpegKit.execute(command)', source)


    def test_android_ffmpegkit_merger_uses_copy_then_h264_aac_fallback(self):
        import shlex
        import tempfile
        from pathlib import Path
        from unittest.mock import patch

        commands = []
        class Session:
            def __init__(self, code): self.code = code
            def getReturnCode(self): return self.code
            def getOutput(self): return "mock ffmpeg output"
        class FakeFFmpegKit:
            @staticmethod
            def execute(command):
                commands.append(command)
                output = shlex.split(command)[-1]
                Path(output).write_bytes(b"mock-mp4")
                return Session(1 if len(commands) == 1 else 0)
        class FakeReturnCode:
            @staticmethod
            def isSuccess(code): return code == 0

        with tempfile.TemporaryDirectory() as directory:
            video = Path(directory) / "video.webm"
            audio = Path(directory) / "audio.m4a"
            output = Path(directory) / "merged.mp4"
            video.write_bytes(b"video")
            audio.write_bytes(b"audio")
            info = {
                "filepath": str(output),
                "__files_to_merge": [str(video), str(audio)],
                "requested_formats": [
                    {"vcodec": "vp9", "acodec": "none"},
                    {"vcodec": "none", "acodec": "opus"},
                ],
            }
            with patch.object(ytdlp_runner, "_ANDROID_FFMPEGKIT", FakeFFmpegKit), \
                 patch.object(ytdlp_runner, "_ANDROID_FFMPEGKIT_RETURNCODE", FakeReturnCode):
                files, returned = ytdlp_runner._ffmpegkit_merge_run(None, info)
            self.assertEqual(files, [str(video), str(audio)])
            self.assertIs(returned, info)
            self.assertEqual(len(commands), 2)
            self.assertIn("-c copy", commands[0])
            self.assertIn("-c:v libx264", commands[1])
            self.assertIn("-c:a aac", commands[1])
            self.assertTrue(output.is_file())
            self.assertGreater(output.stat().st_size, 0)

    def test_youtube_clients_exclude_android_sdkless(self):
        options = {}
        ytdlp_runner._apply_youtube_client_fallbacks("https://youtu.be/example", options)
        clients = options["extractor_args"]["youtube"]["player_client"]
        self.assertIn("default", clients)
        self.assertIn("-android_sdkless", clients)
        self.assertIn("android_vr", clients)
        self.assertIn("web_safari", clients)
        self.assertIn("ios", clients)
        self.assertIn("android_vr", clients)
        self.assertIn("web_safari", clients)
        self.assertIn("ios", clients)

    def test_netscape_cookie_fallback_parser_reads_values_without_logging(self):
        import tempfile
        with tempfile.NamedTemporaryFile("w", encoding="utf-8", delete=False) as cookies:
            cookies.write("# Netscape HTTP Cookie File\n.example.com\tTRUE\t/\tTRUE\t0\tsessionid\tprivate-value\n")
            path = cookies.name
        try:
            parsed = ytdlp_runner._load_netscape_cookies(path)
            self.assertEqual(parsed, {"sessionid": "private-value"})
        finally:
            import os
            os.unlink(path)



    def test_curl_fallback_cookie_parser_scopes_cookies_to_request_domain(self):
        import tempfile
        import os
        with tempfile.NamedTemporaryFile("w", encoding="utf-8", delete=False) as cookies:
            cookies.write("# Netscape HTTP Cookie File\n.tiktok.com\tTRUE\t/\tTRUE\t0\ttt_session\tprivate-tt\n.tikwm.com\tTRUE\t/\tTRUE\t0\tthird_party\tpublic-value\n")
            path = cookies.name
        try:
            parsed = ytdlp_runner._load_netscape_cookies(path, "https://cdn.tikwm.com/video.mp4")
            self.assertEqual(parsed, {"third_party": "public-value"})
        finally:
            os.unlink(path)

    def test_tiktok_hydration_fallback_extracts_video_and_all_slides(self):
        page = (
            '<script id="__UNIVERSAL_DATA_FOR_REHYDRATION__" type="application/json">'
            '{"scope":{"video":{"download_no_watermark_addr":{"url_list":["https://v16.tiktokcdn.com/video.mp4"]}},'
            '"imagePost":{"images":[{"imageURL":{"urlList":["https://p16.tiktokcdn.com/slide1.jpeg"]}},'
            '{"imageURL":{"urlList":["https://p16.tiktokcdn.com/slide2.jpeg"]}}]}}}'
            '</script>'
        )
        formats = ytdlp_runner._extract_tiktok_embedded_media(
            page, "https://www.tiktok.com/@user/video/1", ("tiktokcdn.com",)
        )
        self.assertEqual(len(formats), 3)
        self.assertEqual(formats[0]["format_id"], "tiktok-embedded-video")
        self.assertEqual(formats[1]["format_id"], "tiktok-slide-1")
        self.assertEqual(formats[2]["format_id"], "tiktok-slide-2")

    def test_tiktok_hydration_fallback_rejects_untrusted_media_hosts(self):
        page = (
            '<script id="__UNIVERSAL_DATA_FOR_REHYDRATION__">'
            '{"imagePost":{"images":[{"imageURL":{"urlList":["https://evil.example/image.jpg"]}}]}}'
            '</script>'
        )
        formats = ytdlp_runner._extract_tiktok_embedded_media(
            page, "https://www.tiktok.com/@user/photo/1", ("tiktokcdn.com",)
        )
        self.assertEqual(formats, [])


    def test_tikwm_fallback_parses_hd_video_and_all_images(self):
        info = ytdlp_runner._tikwm_response_to_info({
            "code": 0,
            "data": {
                "id": "123",
                "title": "sample",
                "hdplay": "https://v16.tiktokcdn.com/video.mp4",
                "hd_size": 123456,
                "music": "https://p16.tiktokcdn.com/audio.mp3",
                "music_size": 23456,
                "images": [
                    "https://p16.tiktokcdn.com/slide1.jpeg",
                    "https://p16.tiktokcdn.com/slide2.jpeg",
                ],
            },
        }, "https://www.tiktok.com/@user/video/123")
        self.assertEqual(info["_zyro_fallback"], "tikwm_api")
        self.assertEqual(len(info["formats"]), 4)
        self.assertEqual(info["formats"][0]["filesize"], 123456)
        self.assertEqual(info["formats"][1]["format_id"], "tikwm-audio")
        self.assertEqual(info["formats"][3]["format_id"], "tikwm-slide-2")

    def test_microlink_response_extracts_video_and_image_metadata(self):
        info = ytdlp_runner._microlink_response_to_info({
            "status": "success",
            "data": {
                "title": "Example",
                "video": {"url": "https://cdn.example/video.mp4", "size": 12345,
                          "duration": 12, "width": 640, "height": 360},
                "image": {"url": "https://cdn.example/cover.jpg"},
            },
        }, "https://example.com/post")
        self.assertEqual(info["_zyro_fallback"], "microlink_api")
        self.assertEqual(len(info["formats"]), 2)
        self.assertEqual(info["formats"][0]["filesize"], 12345)
        self.assertEqual(info["formats"][0]["width"], 640)
        self.assertEqual(info["formats"][1]["vcodec"], "none")

    def test_diagnostics_redact_cookie_headers_bearer_tokens_and_signed_urls(self):
        message = (
            "Cookie: sessionid=private; csrftoken=secret\n"
            "Authorization: Bearer abc.def.ghi\n"
            "failed https://example.test/watch?id=123&token=secret#private"
        )
        cleaned = ytdlp_runner._sanitize_exception_message(message)
        self.assertNotIn("private", cleaned)
        self.assertNotIn("secret", cleaned)
        self.assertNotIn("abc.def.ghi", cleaned)
        self.assertIn("[REDACTED_HEADER]", cleaned)
        self.assertIn("[URL_REDACTED]", cleaned)

    def test_format_metadata_normalizes_container_and_preserves_real_format_id(self):
        info = {"formats": [{
            "format_id": "137+140", "ext": "irzxsoy",
            "container": "mp4", "url": "https://cdn.example/video.mp4",
            "width": "1920", "height": "1080", "vcodec": "avc1", "acodec": "none",
            "filesize_approx": "2048",
        }]}
        normalized = ytdlp_runner._normalize_format_metadata(info)["formats"][0]
        self.assertEqual(normalized["format_id"], "137+140")
        self.assertEqual(normalized["ext"], "mp4")
        self.assertEqual(normalized["container"], "mp4")
        self.assertEqual(normalized["width"], 1920)
        self.assertEqual(normalized["height"], 1080)
        self.assertEqual(normalized["filesize_approx"], 2048)

    def test_microlink_429_is_marked_skipped_and_does_not_block_fallback(self):
        fake_requests = types.SimpleNamespace(get=lambda *args, **kwargs:
            types.SimpleNamespace(status_code=429, json=lambda: {}))
        fake_curl = types.ModuleType("curl_cffi")
        fake_curl.requests = fake_requests
        previous = list(ytdlp_runner._LAST_FALLBACK_ATTEMPTS)
        try:
            ytdlp_runner._LAST_FALLBACK_ATTEMPTS = []
            with unittest.mock.patch.dict(sys.modules, {"curl_cffi": fake_curl}):
                self.assertIsNone(ytdlp_runner._microlink_fallback("https://example.test/post"))
            self.assertEqual(ytdlp_runner._LAST_FALLBACK_ATTEMPTS[-1]["outcome"], "rate_limited_skipped")
            self.assertEqual(ytdlp_runner._LAST_FALLBACK_ATTEMPTS[-1]["http_status"], 429)
        finally:
            ytdlp_runner._LAST_FALLBACK_ATTEMPTS = previous

    def test_instagram_estimate_uses_duration_and_resolution_when_bitrate_missing(self):
        estimated = ytdlp_runner._estimated_size_bytes({"height": 1080}, 60)
        self.assertEqual(estimated, 37500000)

    def test_version_field_is_protected_from_phone_redaction(self):
        from pathlib import Path
        root = Path(__file__).resolve().parents[2]
        sanitizer = (root / "app/src/main/java/com/zyro/downloader/DiagnosticSanitizer.java").read_text(encoding="utf-8")
        self.assertIn("VERSION_FIELD", sanitizer)
        self.assertIn("__ZYRO_VERSION_", sanitizer)
        self.assertIn('yt_dlp_version', sanitizer)
        self.assertIn('value = value.replace("__ZYRO_VERSION_"', sanitizer)

    def test_retry_options_are_forced_to_manual_retry_only(self):
        options = ytdlp_runner.normalize_ytdlp_options({
            "retries": 5, "fragment_retries": 9, "extractor_retries": 3
        })
        self.assertEqual(options["retries"], 0)
        self.assertEqual(options["fragment_retries"], 0)
        self.assertEqual(options["extractor_retries"], 0)

    def test_snapchat_next_flight_audio_and_raw_video_urls_are_extracted(self):
        from provider_adapters import parse_snapchat
        page = r'''<script>self.__next_f.push([1, "{\"videoUrl\":\"https://cf-st.sc-cdn.net/raw.mp4\",\"audioUrl\":\"https://cf-st.sc-cdn.net/audio.m4a\"}"]);</script>'''
        info = parse_snapchat(page, "https://www.snapchat.com/spotlight/example")
        self.assertTrue(info)
        self.assertTrue(any(f["no_watermark"] and f["vcodec"] != "none" for f in info["formats"]))
        audio = [f for f in info["formats"] if f["format_id"].startswith("snapchat-audio")]
        self.assertEqual(len(audio), 1)
        self.assertEqual(audio[0]["ext"], "m4a")
        self.assertEqual(audio[0]["vcodec"], "none")

    def test_x_public_syndication_fallback_is_reachable_without_cookies(self):
        from unittest.mock import patch
        import provider_adapters
        expected = {"formats": [{"format_id": "x-video-1", "url": "https://video.twimg.com/video.mp4"}]}
        with patch.object(provider_adapters, "_session", return_value=object()), \
             patch.object(provider_adapters, "_x_syndication", return_value=expected) as syndication:
            result = provider_adapters.extract_provider_media("https://x.com/user/status/123")
        self.assertEqual(result, expected)
        syndication.assert_called_once()

    def test_threads_image_and_carousel_candidates_are_extracted(self):
        from provider_adapters import parse_threads
        page = (
            '<script id="__NEXT_DATA__" type="application/json">'
            '{"props":{"post":{"carousel_media":['
            '{"image_versions2":{"candidates":[{"url":"https://cdn.threads.net/one.jpg"}]}},'
            '{"display_url":"https://cdn.threads.net/two.jpg"}'
            ']}}}</script>'
        )
        info = parse_threads(page, "https://www.threads.com/@user/post/1")
        images = [f for f in info["formats"] if f["vcodec"] == "none"]
        self.assertEqual(len(images), 2)

    def test_retry_loop_marker_is_absent_from_download_workers(self):
        from pathlib import Path
        root = Path(__file__).resolve().parents[2]
        python = (root / "ytdlp/src/main/python/ytdlp_runner.py").read_text(encoding="utf-8")
        service = (root / "app/src/main/java/com/zyro/downloader/DownloadService.java").read_text(encoding="utf-8")
        self.assertNotIn("f.f.f.f", python.lower())
        self.assertNotIn("f.f.f.f", service.lower())
        self.assertNotIn("runDownloadAttempt(id, control, attempt + 1", service)

    def test_qjs_runtime_path_configuration_uses_executable_private_binary(self):
        import os
        import tempfile
        previous = os.environ.get("ZYRO_QJS_PATH")
        with tempfile.NamedTemporaryFile("w", delete=False) as handle:
            handle.write("#!/bin/sh\nexit 0\n")
            qjs_path = handle.name
        try:
            os.chmod(qjs_path, 0o700)
            configured = ytdlp_runner.configure_runtime_paths(qjs_path)
            self.assertEqual(configured["status"], "PASS")
            report = ytdlp_runner.runtime_diagnostics()
            self.assertEqual(report["qjs_path"], qjs_path)
            self.assertEqual(report["runtime_components"]["qjs"]["status"], "PASS")
            self.assertTrue(report["qjs_smoke_test"])
        finally:
            if previous is None:
                os.environ.pop("ZYRO_QJS_PATH", None)
            else:
                os.environ["ZYRO_QJS_PATH"] = previous
            Path(qjs_path).unlink(missing_ok=True)

    def test_runtime_diagnostics_has_explicit_component_status_and_paths(self):
        report = ytdlp_runner.runtime_diagnostics()
        components = report["runtime_components"]
        for key in ("python", "yt_dlp", "curl_cffi", "qjs", "ffmpeg", "ffprobe", "aria2c"):
            self.assertIn(key, components)
            self.assertIn("status", components[key])
        self.assertEqual(components["python"]["status"], "PASS")
        self.assertIn("qjs_path", report)
        self.assertIn("ffmpeg_path", report)
        self.assertIn("ffprobe_path", report)
        self.assertIn("aria2c_path", report)

    def test_provider_adapter_applies_only_domain_scoped_cookiefile_entries(self):
        import tempfile
        import provider_adapters
        class Jar:
            def __init__(self):
                self.items = []
            def set(self, name, value, domain=None, path=None):
                self.items.append((name, value, domain, path))
        class Session:
            def __init__(self):
                self.cookies = Jar()
        with tempfile.NamedTemporaryFile("w", encoding="utf-8", delete=False) as handle:
            handle.write(
                "# Netscape HTTP Cookie File\n"
                ".instagram.com\tTRUE\t/\tTRUE\t0\tsessionid\tprivate-session\n"
                ".facebook.com\tTRUE\t/\tTRUE\t0\tc_user\twrong-domain\n"
            )
            cookie_path = handle.name
        try:
            session = Session()
            count = provider_adapters._load_cookiefile(
                session, cookie_path, "https://www.instagram.com/reel/example/"
            )
            self.assertEqual(count, 1)
            self.assertEqual(session.cookies.items, [
                ("sessionid", "private-session", "instagram.com", "/")
            ])
        finally:
            Path(cookie_path).unlink(missing_ok=True)

    def test_webview_session_manager_encrypts_and_feeds_private_cookie_jar(self):
        from pathlib import Path
        root = Path(__file__).resolve().parents[2]
        manager = (root / "app/src/main/java/com/zyro/downloader/PlatformSessionManager.java").read_text(encoding="utf-8")
        engine = (root / "app/src/main/java/com/zyro/downloader/YtDlpMediaEngine.java").read_text(encoding="utf-8")
        main = (root / "app/src/main/java/com/zyro/downloader/MainActivity.java").read_text(encoding="utf-8")
        adapters = (root / "ytdlp/src/main/python/provider_adapters.py").read_text(encoding="utf-8")
        self.assertIn("AndroidKeyStore", manager)
        self.assertIn("AES/GCM/NoPadding", manager)
        self.assertIn("STORE + \".tmp\"", manager)
        self.assertIn("manager.getCookie", manager)
        self.assertIn("materializeCookieFile", manager)
        self.assertIn("PlatformSessionManager.materializeCookieFile", engine)
        self.assertIn("PlatformSessionManager.clear(context)", engine)
        self.assertIn("_load_cookiefile(s, cookiefile, url)", adapters)
        runtime_assets = (root / "app/src/main/java/com/zyro/downloader/PlatformRuntimeAssets.java").read_text(encoding="utf-8")
        workflow = (root / ".github/workflows/build-apk.yml").read_text(encoding="utf-8")
        self.assertIn('new File(context.getApplicationInfo().nativeLibraryDir, "libqjs.so")', runtime_assets)
        self.assertNotIn("getFilesDir()", runtime_assets)
        self.assertIn('new ProcessBuilder(target.getAbsolutePath(), "--version")', runtime_assets)
        self.assertIn("lib/arm64-v8a/libqjs.so", workflow)
        self.assertIn("Build pinned Android ARM64 QuickJS qjs runtime", workflow)
        self.assertIn("b376e839b322978313d929fd20663b11ba58b75df5a46c126dd19ea2fa70ad2a", workflow)
        self.assertIn('setContentDescription("Platform login")', main)
        self.assertIn("Choose platform", main)
        self.assertNotIn("Sign in inside Zyro", main)
        self.assertIn("Import cookies.txt (optional)", main)

    def test_runtime_self_check_is_run_at_startup_and_included_in_debug_report(self):
        from pathlib import Path
        root = Path(__file__).resolve().parents[2]
        check = (root / "app/src/main/java/com/zyro/downloader/RuntimeSelfCheck.java").read_text(encoding="utf-8")
        main = (root / "app/src/main/java/com/zyro/downloader/MainActivity.java").read_text(encoding="utf-8")
        report = (root / "app/src/main/java/com/zyro/downloader/DebugReport.java").read_text(encoding="utf-8")
        for component in ('"python"', '"yt_dlp"', '"curl_cffi"', '"qjs"', '"ffmpeg"', '"ffprobe"', '"aria2c"', '"storage"', '"cookies_session"'):
            self.assertIn(component, check)
        self.assertIn("RuntimeSelfCheck.runAtStartup(getApplicationContext())", main)
        self.assertIn('report.put("runtime_self_check", RuntimeSelfCheck.collect(context))', report)

    def test_sqlite_queue_keeps_manual_controls_and_no_automatic_retry(self):
        from pathlib import Path
        root = Path(__file__).resolve().parents[2]
        db = (root / "app/src/main/java/com/zyro/downloader/Db.java").read_text(encoding="utf-8")
        main = (root / "app/src/main/java/com/zyro/downloader/MainActivity.java").read_text(encoding="utf-8")
        service = (root / "app/src/main/java/com/zyro/downloader/DownloadService.java").read_text(encoding="utf-8")
        self.assertIn("extends SQLiteOpenHelper", db)
        self.assertIn("CREATE TABLE downloads", db)
        self.assertIn("private void pauseItem", main)
        self.assertIn("private void resumeItem", main)
        self.assertIn("private void retryItem", main)
        self.assertIn('sheetRow(box, "Cancel download"', main)
        self.assertIn('sheetRow(box, "Delete"', main)
        self.assertIn("Failure is terminal here; the user explicitly starts any subsequent retry.", service)
        self.assertNotIn("runDownloadAttempt(id, control, attempt + 1", service)

    def test_microlink_response_rejects_non_https_and_missing_media(self):
        self.assertIsNone(ytdlp_runner._microlink_response_to_info({
            "status": "success", "data": {"video": {"url": "http://cdn.example/v.mp4"}}
        }, "https://example.com"))
        self.assertIsNone(ytdlp_runner._microlink_response_to_info({
            "status": "success", "data": {"title": "No media"}
        }, "https://example.com"))

    def test_tikwm_fallback_rejects_nonzero_code_and_untrusted_hosts(self):
        self.assertIsNone(ytdlp_runner._tikwm_response_to_info({"code": -1}, "https://www.tiktok.com/"))
        info = ytdlp_runner._tikwm_response_to_info({
            "code": 0, "data": {"play": "https://evil.example/video.mp4"}
        }, "https://www.tiktok.com/")
        self.assertIsNone(info)


    def test_tikwm_manual_retry_refreshes_selected_format_url(self):
        original = ytdlp_runner._tikwm_fallback
        try:
            ytdlp_runner._tikwm_fallback = lambda url: {
                "formats": [
                    {"format_id": "tikwm-hd", "url": "https://cdn.tiktokcdn.com/fresh.mp4"},
                    {"format_id": "tikwm-audio", "url": "https://cdn.tiktokcdn.com/fresh.mp3"},
                ]
            }
            self.assertEqual(
                ytdlp_runner.refresh_tikwm_media_url("https://www.tiktok.com/@user/video/1", "tikwm-audio"),
                "https://cdn.tiktokcdn.com/fresh.mp3",
            )
            self.assertEqual(
                ytdlp_runner.refresh_tikwm_media_url("https://www.tiktok.com/@user/video/1", "missing"),
                "",
            )
        finally:
            ytdlp_runner._tikwm_fallback = original


    def test_instagram_carousel_embedded_display_urls_are_all_extracted(self):
        page = (
            '{"carousel_media":[{"display_url":"https:\\/\\/scontent.cdninstagram.com\\/one.jpg"},'
            '{"display_url":"https:\\/\\/scontent.cdninstagram.com\\/two.jpg"}]}'
        )
        images = ytdlp_runner._extract_instagram_embedded_images(page)
        self.assertEqual(len(images), 2)
        self.assertTrue(images[0].endswith("/one.jpg"))
        self.assertTrue(images[1].endswith("/two.jpg"))

    def test_instagram_embedded_image_host_is_allowlisted(self):
        images = ytdlp_runner._extract_instagram_embedded_images(
            '{"display_url":"https://evil.example/fake.jpg"}'
        )
        self.assertEqual(images, [])


    def test_android_download_service_has_no_background_retry_loop(self):
        from pathlib import Path
        root = Path(__file__).resolve().parents[2]
        source = (root / "app/src/main/java/com/zyro/downloader/DownloadService.java").read_text(encoding="utf-8")
        self.assertNotIn("Retrying (", source)
        self.assertNotIn("runDownloadAttempt(id, control, attempt + 1", source)


    def test_about_branding_uses_only_zak_developer_label(self):
        from pathlib import Path
        root = Path(__file__).resolve().parents[2]
        source = (root / "app/src/main/java/com/zyro/downloader/MainActivity.java").read_text(encoding="utf-8")
        self.assertIn("Developer : Z - A - K", source)
        self.assertNotIn("Zahid Ali Achakzai", source)
        self.assertNotIn("Zayed Ali Achakzai", source)

    def test_platform_and_diagnostics_cards_use_neutral_surfaces_and_compact_chips(self):
        from pathlib import Path
        root = Path(__file__).resolve().parents[2]
        source = (root / "app/src/main/java/com/zyro/downloader/MainActivity.java").read_text(encoding="utf-8")
        platform_start = source.index('LinearLayout platformAccess = ui.card(this);')
        storage_start = source.index('LinearLayout storage = ui.card(this);', platform_start)
        diagnostics_start = source.index('LinearLayout diagnostics = ui.card(this);', storage_start)
        about_start = source.index('LinearLayout about = ui.card(this);', diagnostics_start)
        self.assertNotIn("GradientDrawable.Orientation.TL_BR", source[platform_start:storage_start])
        self.assertNotIn("GradientDrawable.Orientation.TL_BR", source[diagnostics_start:about_start])
        self.assertIn("Anonymous public mode", source)
        self.assertIn("ui.smallButton(this", source)
        self.assertNotIn("Sign in inside Zyro", source)
        self.assertIn("diagnosticsStatus.setPadding(dp(8), dp(3), dp(8), dp(3))", source)

    def test_battery_optimization_state_and_request_intent_are_present(self):
        from pathlib import Path
        root = Path(__file__).resolve().parents[2]
        source = (root / "app/src/main/java/com/zyro/downloader/MainActivity.java").read_text(encoding="utf-8")
        self.assertIn("onResume()", source)
        self.assertIn("isIgnoringBatteryOptimizations", source)
        self.assertIn("ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS", source)
        self.assertIn("ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS", source)


    def test_settings_debug_report_has_local_copy_save_and_traceback_frames(self):
        from pathlib import Path
        root = Path(__file__).resolve().parents[2]
        activity = (root / "app/src/main/java/com/zyro/downloader/MainActivity.java").read_text(encoding="utf-8")
        report = (root / "app/src/main/java/com/zyro/downloader/DebugReport.java").read_text(encoding="utf-8")
        self.assertIn("Create Debug Report", activity)
        self.assertIn("Copy JSON", activity)
        self.assertIn("Save JSON", activity)
        self.assertIn("traceback_frames", report)
        self.assertIn("exception_type", report)
        self.assertIn("exception_module", report)

    def test_download_limit_ui_has_numeric_input_and_no_unlimited_choice(self):
        from pathlib import Path
        root = Path(__file__).resolve().parents[2]
        activity = (root / "app/src/main/java/com/zyro/downloader/MainActivity.java").read_text(encoding="utf-8")
        self.assertIn("TYPE_CLASS_NUMBER", activity)
        self.assertIn("Choose a positive whole number from 1 to 100", activity)
        self.assertNotIn("Unlimited", activity)
        self.assertNotIn("unlimited", activity)

    def test_direct_media_download_uses_curl_cffi_request_director(self):
        import tempfile
        import os
        class FakeRequest:
            def __init__(self, url, headers=None, extensions=None):
                self.url, self.headers, self.extensions = url, headers, extensions
        class FakeResponse:
            status = 200
            headers = {"content-type": "video/mp4"}
            def __init__(self): self.chunks = [b"media-bytes", b""]
            def read(self, size): return self.chunks.pop(0)
            def close(self): pass
        class FakeYDL:
            def __init__(self, options): self.options = options; self.request = None
            def __enter__(self): return self
            def __exit__(self, *args): return False
            def urlopen(self, request): self.request = request; return FakeResponse()
        original_youtube_dl = ytdlp_runner._youtube_dl
        original_select = ytdlp_runner._select_request_handler
        original_request = networking_stub.Request if hasattr(networking_stub, "Request") else None
        captured = {}
        def factory(options):
            captured["ydl"] = FakeYDL(options)
            return captured["ydl"]
        try:
            networking_stub.Request = FakeRequest
            ytdlp_runner._youtube_dl = factory
            ytdlp_runner._select_request_handler = lambda url, options: "curl_cffi"
            with tempfile.NamedTemporaryFile(delete=False) as output:
                path = output.name
            try:
                count = ytdlp_runner.download_direct_media(
                    "https://video.xx.fbcdn.net/video.mp4", path,
                    "https://www.facebook.com/watch/"
                )
                self.assertEqual(count, len(b"media-bytes"))
                self.assertEqual(open(path, "rb").read(), b"media-bytes")
                request = captured["ydl"].request
                self.assertEqual(request.extensions["impersonate"].value, "chrome-152")
                self.assertEqual(request.headers["Referer"], "https://www.facebook.com/watch/")
            finally:
                os.unlink(path)
        finally:
            ytdlp_runner._youtube_dl = original_youtube_dl
            ytdlp_runner._select_request_handler = original_select
            if original_request is None:
                delattr(networking_stub, "Request")
            else:
                networking_stub.Request = original_request

    def test_microlink_api_does_not_pass_browser_impersonation(self):
        import inspect
        source = inspect.getsource(ytdlp_runner._microlink_fallback)
        self.assertNotIn("impersonate=", source)

    def test_direct_fallback_worker_uses_selected_url_without_reextracting(self):
        from pathlib import Path
        root = Path(__file__).resolve().parents[2]
        source = (root / "app/src/main/java/com/zyro/downloader/YtDlpMediaEngine.java").read_text(encoding="utf-8")
        self.assertIn("resolveFreshDirectMedia(url, descriptor)", source)
        self.assertIn('descriptor.optString("source", "yt_dlp")', source)
        self.assertIn('"fallback_adapter".equals(sourceKind)', source)
        self.assertIn("String freshUrl = directUrl == null ? \"\" : directUrl.trim()", source)
        self.assertNotIn("extractMetadataJson(context, pageUrl, true)", source)

    def test_root_applies_status_bar_and_cutout_insets(self):
        from pathlib import Path
        root = Path(__file__).resolve().parents[2]
        source = (root / "app/src/main/java/com/zyro/downloader/MainActivity.java").read_text(encoding="utf-8")
        self.assertIn("WindowCompat.setDecorFitsSystemWindows(getWindow(), false)", source)
        self.assertIn("ViewCompat.setOnApplyWindowInsetsListener(content", source)
        self.assertIn("WindowInsetsCompat.Type.statusBars()", source)
        self.assertIn("WindowInsetsCompat.Type.displayCutout()", source)

    def test_x_api_uses_syndication_without_cookies_and_graphql_with_cookies(self):
        public_options = {}
        ytdlp_runner._apply_x_api_preference("https://x.com/user/status/123", public_options)
        self.assertEqual(public_options["extractor_args"]["twitter"]["api"], ["syndication"])
        cookie_options = {"cookiefile": "/tmp/cookies.txt"}
        ytdlp_runner._apply_x_api_preference("https://twitter.com/user/status/123", cookie_options)
        self.assertEqual(cookie_options["extractor_args"]["twitter"]["api"], ["graphql"])

    def test_x_http_403_is_classified_as_auth_or_session_rejected(self):
        try:
            raise RuntimeError("HTTP Error 403: Forbidden")
        except RuntimeError as exc:
            data = ytdlp_runner._capture_python_exception(exc, "metadata_extraction", "https://x.com/user/status/123")
        self.assertEqual(data["provider_name"], "X")
        self.assertEqual(data["provider_http_status"], 403)
        self.assertEqual(data["final_failure_reason"], "AUTH_REQUIRED_OR_SESSION_REJECTED")

    def test_twitter_legacy_extractor_args(self):
        options = ytdlp_runner._cli_to_opts([
            "--extractor-args", "twitter:api=legacy"
        ])
        self.assertEqual(
            options["extractor_args"],
            {"twitter": {"api": ["legacy"]}},
        )

    def test_headers_and_extractor_args_coexist(self):
        options = ytdlp_runner._cli_to_opts([
            "--add-header", "Referer:https://x.com/user/status/1",
            "--extractor-args", "twitter:api=legacy",
        ])
        self.assertEqual(
            options["http_headers"]["Referer"],
            "https://x.com/user/status/1",
        )
        self.assertEqual(options["extractor_args"]["twitter"]["api"], ["legacy"])

    def test_audio_options_apply_when_before_extract_audio(self):
        options = ytdlp_runner._cli_to_opts([
            "--audio-format", "m4a",
            "--audio-quality", "5",
            "-x",
        ])
        self.assertTrue(options["extractaudio"])
        self.assertEqual(options["postprocessors"], [{
            "key": "FFmpegExtractAudio",
            "preferredcodec": "m4a",
            "preferredquality": "5",
        }])

    def test_audio_options_apply_when_after_extract_audio(self):
        options = ytdlp_runner._cli_to_opts([
            "-x",
            "--audio-format", "opus",
            "--audio-quality", "0",
        ])
        self.assertEqual(options["postprocessors"][0]["preferredcodec"], "opus")
        self.assertEqual(options["postprocessors"][0]["preferredquality"], "0")

    def test_audio_options_require_extract_audio(self):
        with self.assertRaisesRegex(ValueError, "require -x"):
            ytdlp_runner._cli_to_opts(["--audio-format", "m4a"])

    def test_extract_audio_defaults_are_stable(self):
        options = ytdlp_runner._cli_to_opts(["-x"])
        self.assertEqual(options["postprocessors"][0]["preferredcodec"], "mp3")
        self.assertEqual(options["postprocessors"][0]["preferredquality"], "192")

    def test_unknown_flag_is_rejected(self):
        with self.assertRaises(ValueError):
            ytdlp_runner._cli_to_opts(["--not-a-real-ytdlp-option"])

    def test_malformed_extractor_args_are_rejected(self):
        with self.assertRaises(ValueError):
            ytdlp_runner._cli_to_opts(["--extractor-args", "twitter"])


    def test_missing_option_value_is_rejected(self):
        with self.assertRaisesRegex(ValueError, "Missing value"):
            ytdlp_runner._cli_to_opts(["--format"])

    def test_empty_option_value_is_rejected(self):
        with self.assertRaisesRegex(ValueError, "Empty value"):
            ytdlp_runner._cli_to_opts(["--format", ""])

    def test_invalid_header_is_rejected(self):
        with self.assertRaisesRegex(ValueError, "Invalid --add-header"):
            ytdlp_runner._cli_to_opts(["--add-header", "Referer"])

    def test_extractor_argument_whitespace_is_normalized(self):
        options = ytdlp_runner._cli_to_opts([
            "--extractor-args", " twitter : api = legacy "
        ])
        self.assertEqual(options["extractor_args"], {"twitter": {"api": ["legacy"]}})


    def test_python_exception_traceback_is_structural_and_redacted(self):
        try:
            raise RuntimeError("403 https://private.example/video?token=secret cookie=private")
        except RuntimeError as exc:
            data = ytdlp_runner._capture_python_exception(exc, "metadata_extraction")
        self.assertEqual(data["extraction_stage"], "metadata_extraction")
        self.assertEqual(data["python_traceback_frames"][-1]["exception_type"], "RuntimeError")
        self.assertNotIn("secret", data["final_failure_reason"])
        self.assertNotIn("private", data["final_failure_reason"])
        serialized = ytdlp_runner.last_error_traceback()
        self.assertIn('File "', serialized)
        self.assertNotIn("https://", serialized)


    def test_resolve_fresh_download_uses_new_provider_url_and_selected_format(self):
        original = ytdlp_runner._provider_fallback_info
        try:
            ytdlp_runner._provider_fallback_info = lambda url, cookiefile=None: {
                "id": "tikwm", "_zyro_fallback": "tikwm_api",
                "formats": [
                    {"format_id": "tikwm-hd", "url": "https://cdn.example/fresh-1080.mp4",
                     "ext": "mp4", "height": 1080, "vcodec": "h264", "acodec": "none"},
                    {"format_id": "tikwm-sd", "url": "https://cdn.example/fresh-720.mp4",
                     "ext": "mp4", "height": 720, "vcodec": "h264", "acodec": "none"},
                    {"format_id": "tikwm-audio", "url": "https://cdn.example/audio.mp3",
                     "ext": "mp3", "vcodec": "none", "acodec": "aac"},
                ],
            }
            descriptor = {"source": "fallback_adapter", "provider": "tikwm_api",
                          "format_id": "tikwm-hd", "media_type": "video",
                          "height": 1080, "quality_label": "1080p", "container": "mp4"}
            result = json.loads(ytdlp_runner.resolve_fresh_download(
                "TikTok", "https://www.tiktok.com/@u/video/1", json.dumps(descriptor)))
            self.assertTrue(result["ok"])
            self.assertEqual(result["fresh_url"], "https://cdn.example/fresh-1080.mp4")
            self.assertNotIn("stale", result["fresh_url"])
            self.assertEqual(result["matched_format_id"], "tikwm-hd")
            self.assertEqual(result["actual_request_handler"], "curl_cffi")
            self.assertIn("Referer", result["headers"])
        finally:
            ytdlp_runner._provider_fallback_info = original

    def test_resolve_fresh_download_rejects_missing_format_and_type_switch(self):
        original = ytdlp_runner._provider_fallback_info
        try:
            ytdlp_runner._provider_fallback_info = lambda url, cookiefile=None: {
                "id": "tikwm", "formats": [
                    {"format_id": "audio", "url": "https://cdn.example/audio.mp3",
                     "ext": "mp3", "vcodec": "none", "acodec": "aac"}
                ]}
            descriptor = {"source": "fallback_adapter", "provider": "tikwm",
                          "format_id": "gone", "media_type": "video",
                          "height": 1080, "container": "mp4"}
            result = json.loads(ytdlp_runner.resolve_fresh_download(
                "TikTok", "https://www.tiktok.com/@u/video/1", json.dumps(descriptor)))
            self.assertFalse(result["ok"])
            self.assertEqual(result["error"], "FORMAT_NO_LONGER_AVAILABLE")
        finally:
            ytdlp_runner._provider_fallback_info = original

    def test_resolve_fresh_download_yt_dlp_returns_same_dash_selector(self):
        descriptor = {"source": "yt_dlp", "media_type": "video",
                      "format_id": "137", "extra_selector": "137+140", "container": "mp4"}
        result = json.loads(ytdlp_runner.resolve_fresh_download(
            "YouTube", "https://youtu.be/example", json.dumps(descriptor)))
        self.assertTrue(result["ok"])
        self.assertEqual(result["directive"], "yt_dlp")
        self.assertEqual(result["format_selector"], "137+140")
        self.assertEqual(result["merge_output_format"], "mp4")

    def test_video_descriptor_is_serialized_with_dash_pair_and_source(self):
        from pathlib import Path
        root = Path(__file__).resolve().parents[2]
        source = (root / "app/src/main/java/com/zyro/downloader/YtDlpMediaEngine.java").read_text(encoding="utf-8")
        self.assertIn('json.put("selectedFormatDescriptor", descriptor)', source)
        self.assertIn('descriptor.put("extra_selector", option.audioFormatId.isEmpty() ? option.formatId : option.formatId + "+" + option.audioFormatId)', source)
        self.assertIn('descriptor.put("media_type", "video")', source)
        self.assertIn('descriptor.put("media_type", "audio")', source)



    def test_direct_media_download_writes_nonzero_bytes_with_mocked_http_200(self):
        import tempfile
        from unittest.mock import patch
        class FakeResponse:
            status = 200
            headers = {"content-type": "video/mp4"}
            def __init__(self): self.chunks = [b"zyro-video-bytes", b""]
            def read(self, size): return self.chunks.pop(0)
            def close(self): pass
        class FakeYdl:
            def __enter__(self): return self
            def __exit__(self, *args): return False
            def urlopen(self, request): return FakeResponse()
        networking = types.ModuleType("yt_dlp.networking")
        class FakeRequest:
            def __init__(self, url, headers=None, extensions=None):
                self.url, self.headers, self.extensions = url, headers, extensions
        networking.Request = FakeRequest
        with tempfile.TemporaryDirectory() as directory:
            output = str(Path(directory) / "mock-video.mp4")
            with patch.dict(sys.modules, {"yt_dlp.networking": networking}), \
                 patch.object(ytdlp_runner, "_select_request_handler", return_value="curl_cffi"), \
                 patch.object(ytdlp_runner, "_youtube_dl", return_value=FakeYdl()):
                written = ytdlp_runner._download_direct_media_impl(
                    "https://cdn.example/video.mp4", output, "https://www.tiktok.com/post")
            self.assertGreater(written, 0)
            self.assertTrue(Path(output).is_file())
            self.assertGreater(Path(output).stat().st_size, 0)
            self.assertEqual(Path(output).suffix, ".mp4")

    def test_direct_media_download_rejects_non_media_http_response(self):
        import tempfile
        from unittest.mock import patch
        class FakeResponse:
            status = 403
            headers = {"content-type": "text/html"}
            def read(self, size): return b""
            def close(self): pass
        class FakeYdl:
            def __enter__(self): return self
            def __exit__(self, *args): return False
            def urlopen(self, request): return FakeResponse()
        networking = types.ModuleType("yt_dlp.networking")
        networking.Request = lambda *args, **kwargs: object()
        with tempfile.TemporaryDirectory() as directory:
            output = str(Path(directory) / "blocked.mp4")
            with patch.dict(sys.modules, {"yt_dlp.networking": networking}), \
                 patch.object(ytdlp_runner, "_select_request_handler", return_value="curl_cffi"), \
                 patch.object(ytdlp_runner, "_youtube_dl", return_value=FakeYdl()):
                with self.assertRaisesRegex(RuntimeError, "HTTP error 403"):
                    ytdlp_runner._download_direct_media_impl(
                        "https://cdn.example/video.mp4", output, "https://www.tiktok.com/post")


    def test_resolve_fresh_image_uses_selected_carousel_slide(self):
        original = ytdlp_runner._provider_fallback_info
        try:
            ytdlp_runner._provider_fallback_info = lambda url, cookiefile=None: {
                "_zyro_provider": "instagram",
                "formats": [
                    {"format_id": "slide-0", "image_index": 0, "url": "https://cdn.example/slide0.jpg",
                     "ext": "jpg", "width": 1080, "height": 1080},
                    {"format_id": "slide-1", "image_index": 1, "url": "https://cdn.example/fresh-slide1.webp",
                     "ext": "webp", "width": 1440, "height": 1800},
                ]}
            descriptor = {"source": "fallback_adapter", "provider": "instagram",
                          "format_id": "stale-id", "media_type": "image",
                          "image_index": 1, "slide_index": 1,
                          "width": 1440, "height": 1800, "container": "webp"}
            result = json.loads(ytdlp_runner.resolve_fresh_download(
                "Instagram", "https://www.instagram.com/p/example/", json.dumps(descriptor)))
            self.assertTrue(result["ok"])
            self.assertEqual(result["fresh_url"], "https://cdn.example/fresh-slide1.webp")
            self.assertEqual(result["media_type"], "image")
            self.assertEqual(result["container"], "webp")
        finally:
            ytdlp_runner._provider_fallback_info = original

    def test_resolve_fresh_image_rejects_missing_slide_without_type_switch(self):
        original = ytdlp_runner._provider_fallback_info
        try:
            ytdlp_runner._provider_fallback_info = lambda url, cookiefile=None: {
                "formats": [
                    {"format_id": "video", "url": "https://cdn.example/video.mp4",
                     "ext": "mp4", "vcodec": "h264", "acodec": "none"}
                ]}
            descriptor = {"source": "fallback_adapter", "provider": "threads",
                          "format_id": "missing-slide", "media_type": "image",
                          "image_index": 2, "slide_index": 2, "container": "jpg"}
            result = json.loads(ytdlp_runner.resolve_fresh_download(
                "Threads", "https://www.threads.net/@u/post/1", json.dumps(descriptor)))
            self.assertFalse(result["ok"])
            self.assertEqual(result["error"], "FORMAT_NO_LONGER_AVAILABLE")
        finally:
            ytdlp_runner._provider_fallback_info = original


    def test_selected_platform_format_persists_and_starts_real_service(self):
        from pathlib import Path
        root = Path(__file__).resolve().parents[2]
        main = (root / "app/src/main/java/com/zyro/downloader/MainActivity.java").read_text(encoding="utf-8")
        service = (root / "app/src/main/java/com/zyro/downloader/DownloadService.java").read_text(encoding="utf-8")
        self.assertIn("enqueuePlatformDownload(it)", main)
        self.assertIn('spec.optJSONObject("selectedFormatDescriptor")', main)
        self.assertIn("id = db.insert(item)", main)
        self.assertIn("db.getItem(id)", main)
        self.assertIn("DownloadService.start(this, id)", main)
        self.assertIn("ctx.startForegroundService(i)", service)
        self.assertIn("startForeground(FG_ID, startup, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)", service)
        self.assertIn("startForeground(FG_ID, startup)", service)
        self.assertIn("buildStartupNotification()", service)
        self.assertIn("downloadPlatform(it, control)", service)
        self.assertIn("YtDlpMediaEngine.download(this, it.id, it.url, it.filename, it.extra", service)
        self.assertIn("result.length() <= 0", service)

    def test_debug_report_dialog_has_preview_copy_save_share_and_visible_failure(self):
        from pathlib import Path
        root = Path(__file__).resolve().parents[2]
        main = (root / "app/src/main/java/com/zyro/downloader/MainActivity.java").read_text(encoding="utf-8")
        report = (root / "app/src/main/java/com/zyro/downloader/DebugReport.java").read_text(encoding="utf-8")
        self.assertIn('TextView preview = ui.text(this, report', main)
        self.assertIn('new ScrollView(this)', main)
        self.assertIn('"Copy JSON"', main)
        self.assertIn('"Save JSON"', main)
        self.assertIn('"Share Diagnostics"', main)
        self.assertIn('Intent.ACTION_SEND', main)
        self.assertIn('Intent.EXTRA_STREAM', main)
        self.assertIn('Could not generate debug report:', main)
        self.assertIn('throw new IllegalStateException("Debug report generation failed:', report)


    def test_audio_fallback_extracts_audio_from_snapchat_muxed_video(self):
        original = ytdlp_runner._provider_fallback_info
        try:
            ytdlp_runner._provider_fallback_info = lambda url, cookiefile=None: {
                "_zyro_provider": "snapchat",
                "formats": [{"format_id": "snapchat-spotlight",
                    "url": "https://cf-st.sc-cdn.net/fresh-spotlight.mp4",
                    "ext": "mp4", "vcodec": "unknown", "acodec": "unknown"}],
            }
            descriptor = {"source": "fallback_adapter", "provider": "snapchat_next_data",
                "format_id": "snapchat-spotlight", "media_type": "audio", "container": "mp4"}
            result = json.loads(ytdlp_runner.resolve_fresh_download(
                "Snapchat", "https://www.snapchat.com/spotlight/example", json.dumps(descriptor)))
            self.assertTrue(result["ok"])
            self.assertTrue(result["extract_audio_from_video"])
            self.assertEqual(result["fresh_url"], "https://cf-st.sc-cdn.net/fresh-spotlight.mp4")
        finally:
            ytdlp_runner._provider_fallback_info = original

    def test_audio_fallback_extracts_audio_from_x_muxed_video(self):
        original = ytdlp_runner._provider_fallback_info
        try:
            ytdlp_runner._provider_fallback_info = lambda url, cookiefile=None: {
                "_zyro_provider": "x_syndication",
                "formats": [{"format_id": "x-video-1",
                    "url": "https://video.twimg.com/fresh.mp4",
                    "ext": "mp4", "vcodec": "unknown", "acodec": "unknown"}],
            }
            descriptor = {"source": "fallback_adapter", "provider": "x_syndication",
                "format_id": "x-video-1", "media_type": "audio", "container": "mp4"}
            result = json.loads(ytdlp_runner.resolve_fresh_download(
                "X", "https://x.com/user/status/123", json.dumps(descriptor)))
            self.assertTrue(result["ok"])
            self.assertTrue(result["extract_audio_from_video"])
            self.assertEqual(result["media_type"], "audio")
        finally:
            ytdlp_runner._provider_fallback_info = original

    def test_facebook_video_and_audio_fallback_chain_returns_muxed_audio_source(self):
        from provider_adapters import parse_fdown
        info = parse_fdown('<a href="https://video.xx.fbcdn.net/reel.mp4">HD Video</a>')
        self.assertTrue(info["formats"])
        original = ytdlp_runner._provider_fallback_info
        try:
            ytdlp_runner._provider_fallback_info = lambda url, cookiefile=None: info
            descriptor = {"source": "fallback_adapter", "provider": "fdown_html",
                "format_id": info["formats"][0]["format_id"], "media_type": "audio", "container": "mp4"}
            result = json.loads(ytdlp_runner.resolve_fresh_download(
                "Facebook", "https://www.facebook.com/share/v/example", json.dumps(descriptor)))
            self.assertTrue(result["ok"])
            self.assertTrue(result["extract_audio_from_video"])
        finally:
            ytdlp_runner._provider_fallback_info = original

    def test_threads_video_parser_and_instagram_size_estimation(self):
        from provider_adapters import parse_threads, parse_instagram
        thread = parse_threads(
            '<meta content="https://cdn.threads.net/reel.mp4" property="og:video">',
            "https://www.threads.net/@user/post/1")
        self.assertTrue(any(item["vcodec"] != "none" for item in thread["formats"]))
        insta = parse_instagram(
            '<script id="__NEXT_DATA__" type="application/json">'
            '{"props":{"video_versions":[{"url":"https://scontent.cdninstagram.com/reel.mp4"}]}}'
            '</script>', "https://www.instagram.com/reel/abc/")
        self.assertTrue(any(item["format_id"] == "instagram-progressive" for item in insta["formats"]))
        self.assertEqual(ytdlp_runner._estimated_size_bytes(
            {"filesize": 1200, "filesize_approx": 2000, "tbr": 800}, 10), 1200)
        self.assertEqual(ytdlp_runner._estimated_size_bytes(
            {"filesize_approx": 2000, "tbr": 800}, 10), 2000)
        self.assertEqual(ytdlp_runner._estimated_size_bytes({"tbr": 800}, 10), 1000000)

    def test_debug_report_preserves_versions_and_bridges_python_traceback(self):
        from pathlib import Path
        root = Path(__file__).resolve().parents[2]
        sanitizer = (root / "app/src/main/java/com/zyro/downloader/DiagnosticSanitizer.java").read_text(encoding="utf-8")
        report = (root / "app/src/main/java/com/zyro/downloader/DebugReport.java").read_text(encoding="utf-8")
        engine = (root / "app/src/main/java/com/zyro/downloader/YtDlpMediaEngine.java").read_text(encoding="utf-8")
        self.assertIn("VERSION_FIELD", sanitizer)
        self.assertIn("safeVersion(ytDlpVersion)", report)
        self.assertIn("capturePythonDiagnosticsFromBridge", engine)
        self.assertIn('callAttr("last_error_diagnostics_json")', engine)
        self.assertIn('callAttr("last_error_traceback")', engine)
        self.assertIn("lastProviderHttpStatus", report)
        self.assertIn("lastDownloadHttpStatus", report)

    def test_format_extension_is_allowlisted_and_dash_uses_ffmpegkit_merge(self):
        from pathlib import Path
        root = Path(__file__).resolve().parents[2]
        engine = (root / "app/src/main/java/com/zyro/downloader/YtDlpMediaEngine.java").read_text(encoding="utf-8")
        self.assertIn("safeMediaExtension(ext", engine)
        self.assertIn('runFfmpeg("-y -i " + quote(merged.getAbsolutePath())', engine)
        self.assertIn('-map 0:v:0? -map 0:a:0? -c copy', engine)
        self.assertIn("FFmpegKit.execute(command)", engine)


    def test_audio_fallback_extracts_instagram_progressive_video(self):
        original = ytdlp_runner._provider_fallback_info
        try:
            ytdlp_runner._provider_fallback_info = lambda url, cookiefile=None: {
                "_zyro_provider": "instagram_fresh_page",
                "duration": 12,
                "formats": [{"format_id": "instagram-progressive",
                    "url": "https://scontent.cdninstagram.com/fresh-reel.mp4",
                    "ext": "mp4", "vcodec": "h264", "acodec": "aac"}],
            }
            descriptor = {"source": "fallback_adapter", "provider": "instagram_fresh_page",
                "format_id": "instagram-progressive", "media_type": "audio", "container": "mp4"}
            result = json.loads(ytdlp_runner.resolve_fresh_download(
                "Instagram", "https://www.instagram.com/reel/example/", json.dumps(descriptor)))
            self.assertTrue(result["ok"])
            self.assertTrue(result["extract_audio_from_video"])
            self.assertEqual(result["estimated_bytes"], 1200000)
        finally:
            ytdlp_runner._provider_fallback_info = original

    def test_fresh_resolution_failure_contains_sanitized_python_frames(self):
        original = ytdlp_runner._provider_fallback_info
        try:
            ytdlp_runner._provider_fallback_info = lambda url, cookiefile=None: None
            descriptor = {"source": "fallback_adapter", "provider": "snapchat",
                "format_id": "missing", "media_type": "audio", "container": "mp4"}
            result = json.loads(ytdlp_runner.resolve_fresh_download(
                "Snapchat", "https://www.snapchat.com/spotlight/example", json.dumps(descriptor)))
            self.assertFalse(result["ok"])
            self.assertTrue(result["message"])
            self.assertTrue(result["python_traceback_frames"])
            self.assertIn("fresh_url_resolution", ytdlp_runner.last_error_diagnostics_json())
        finally:
            ytdlp_runner._provider_fallback_info = original

    def test_youtube_progressive_fallback_selector_is_wired(self):
        from pathlib import Path
        root = Path(__file__).resolve().parents[2]
        engine = (root / "app/src/main/java/com/zyro/downloader/YtDlpMediaEngine.java").read_text(encoding="utf-8")
        self.assertIn("bestaudio[protocol^=http]/best[protocol^=http]", engine)
        self.assertIn("best[protocol^=http][vcodec!=none][acodec!=none]", engine)
        self.assertIn("android_vr,web_safari,ios", engine)

    def test_clean_stream_priority_precedes_stale_watermarked_format_id(self):
        original = ytdlp_runner._provider_fallback_info
        try:
            ytdlp_runner._provider_fallback_info = lambda url, cookiefile=None: {
                "_zyro_provider": "tikwm",
                "formats": [
                    {"format_id": "old-watermarked", "url": "https://cdn.tiktokcdn.com/wm.mp4", "ext": "mp4", "vcodec": "h264", "acodec": "aac", "no_watermark": False},
                    {"format_id": "tikwm-hd", "url": "https://cdn.tiktokcdn.com/clean.mp4", "ext": "mp4", "vcodec": "h264", "acodec": "aac", "no_watermark": True},
                ],
            }
            descriptor = {"source": "fallback_adapter", "provider": "tikwm", "format_id": "old-watermarked", "media_type": "video", "container": "mp4"}
            result = json.loads(ytdlp_runner.resolve_fresh_download("TikTok", "https://www.tiktok.com/@u/video/1", json.dumps(descriptor)))
            self.assertTrue(result["ok"])
            self.assertEqual(result["fresh_url"], "https://cdn.tiktokcdn.com/clean.mp4")
        finally:
            ytdlp_runner._provider_fallback_info = original

    def test_attempt_state_reset_is_wired_before_inspect_and_download(self):
        from pathlib import Path
        root = Path(__file__).resolve().parents[2]
        engine = (root / "app/src/main/java/com/zyro/downloader/YtDlpMediaEngine.java").read_text(encoding="utf-8")
        self.assertIn("private static void resetAttemptState", engine)
        self.assertGreaterEqual(engine.count("resetAttemptState(url,"), 2)

    def test_java_video_options_prioritize_and_label_clean_formats(self):
        from pathlib import Path
        root = Path(__file__).resolve().parents[2]
        engine = (root / "app/src/main/java/com/zyro/downloader/YtDlpMediaEngine.java").read_text(encoding="utf-8")
        self.assertIn('row.noWatermark = f.optBoolean("no_watermark", false)', engine)
        self.assertIn('Boolean.compare(b.noWatermark, a.noWatermark)', engine)
        self.assertIn('option.noWatermark = row.noWatermark', engine)
        self.assertIn('No Watermark', engine)

if __name__ == "__main__":
    unittest.main()
