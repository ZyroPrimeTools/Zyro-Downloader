import pathlib
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]


class AppContractTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.activity = (ROOT / "app/src/main/java/com/zyro/downloader/MainActivity.java").read_text()
        cls.ui = (ROOT / "app/src/main/java/com/zyro/downloader/Ui.java").read_text()
        cls.runtime = (ROOT / "app/src/main/java/com/zyro/downloader/RuntimeSelfCheck.java").read_text()
        cls.service = (ROOT / "app/src/main/java/com/zyro/downloader/DownloadService.java").read_text()
        cls.gradle = (ROOT / "app/build.gradle").read_text()

    def test_test9_version_and_application_identity(self):
        self.assertIn("versionCode 47", self.gradle)
        self.assertIn('versionName "1.7.6-test9"', self.gradle)
        self.assertIn('applicationId "com.zyro.downloader"', self.gradle)

    def test_ytdlp_java_python_flag_parity_is_exact_for_supported_request_flags(self):
        import re
        policy = (ROOT / "app/src/main/java/com/zyro/downloader/YtDlpOptionPolicy.java").read_text()
        runner = (ROOT / "ytdlp/src/main/python/ytdlp_runner.py").read_text()
        java_flags = set(re.findall(r'"(--?[a-z][a-z0-9-]*)"', policy))
        runner_map = runner.split("_FLAG_MAP = {", 1)[1].split("\n}", 1)[0]
        python_flags = set(re.findall(r"['\"](--?[a-z][a-z0-9-]*)['\"]\\s*:", runner_map))
        required = {
            "--retries", "--fragment-retries", "--extractor-retries",
            "--js-runtimes", "--merge-output-format", "--impersonate",
            "--ffmpeg-location", "--cookies", "--add-header", "--referer",
            "--user-agent", "--no-playlist", "--no-warnings", "--newline",
        }
        self.assertTrue(required.issubset(java_flags), sorted(required - java_flags))
        self.assertTrue(required.issubset(python_flags), sorted(required - python_flags))
        self.assertEqual(required, required & java_flags & python_flags)
        self.assertIn("runtime_name, sep, runtime_path = str(val).partition(':')", runner)
        self.assertIn('opts["retries"] = 0', runner)
        self.assertIn('opts["fragment_retries"] = 0', runner)
        self.assertIn('opts["extractor_retries"] = 0', runner)

    def test_format_popup_uses_short_codec_labels_and_hides_missing_size(self):
        activity = self.activity
        self.assertIn("shortCodecName(videoCodec)", activity)
        self.assertIn('codec.startsWith("av01")', activity)
        self.assertNotIn(' : "Size unavailable"', activity)

    def test_video_fallback_never_publishes_mkv_and_transcodes_when_needed(self):
        engine = (ROOT / "app/src/main/java/com/zyro/downloader/YtDlpMediaEngine.java").read_text()
        service = (ROOT / "app/src/main/java/com/zyro/downloader/DownloadService.java").read_text()
        self.assertIn('if ("mkv".equals(freshExt))', engine)
        self.assertIn('safeBase + ".source.mkv"', engine)
        self.assertIn('safeBase + ".mp4"', engine)
        self.assertIn('-c:v libx264 -preset ultrafast -crf 23', engine)
        self.assertIn('if ("mkv".equals(sourceExt)) sourceExt = "mp4"', engine)
        self.assertNotIn('"mkv".equals(ext)', service)

    def test_format_popup_compact_codecs_original_dedup_and_size_source(self):
        activity = self.activity
        engine = (ROOT / "app/src/main/java/com/zyro/downloader/YtDlpMediaEngine.java").read_text()
        estimator = (ROOT / "app/src/main/java/com/zyro/downloader/MediaSizeEstimator.java").read_text()
        self.assertIn('"MP4"', activity)
        self.assertIn('"M4A"', activity)
        self.assertIn('"MP3"', activity)
        for codec in ('"AV1"', '"H.264"', '"VP9"', '"AAC"', '"Opus"'):
            self.assertIn(codec, activity)
        self.assertNotIn('value.append("  ·  ").append(id)', activity)
        self.assertIn('String key = row.height > 0 ? String.valueOf(row.height) : "original"', engine)
        self.assertIn('!hasCodec(row.videoCodec) && !hasCodec(row.audioCodec) && row.size <= 0', engine)
        self.assertIn('estimateDisplayBytes(option.size, -1, option.durationSeconds', activity)
        self.assertIn('format.optLong("filesize_approx", -1)', engine)
        self.assertIn('durationSeconds * bitrateKbps * 1000.0 / 8.0', estimator)

    def test_front_screen_platform_login_and_settings_has_no_large_sign_in(self):
        self.assertIn('setContentDescription("Platform login")', self.activity)
        self.assertIn('private void showPlatformChooser()', self.activity)
        session = (ROOT / "app/src/main/java/com/zyro/downloader/PlatformSessionManager.java").read_text()
        self.assertIn("web.goBack()", session)
        self.assertIn("web.goForward()", session)
        self.assertIn("web.reload()", session)
        settings = self.activity[self.activity.index("private void buildSettings"):self.activity.index("private void showLocalDebugReport")]
        self.assertNotIn('Sign in inside Zyro', settings)
        self.assertIn('Import cookies.txt', settings)

    def test_compact_emerald_design_tokens(self):
        self.assertIn('#00875A', self.ui)
        self.assertIn('#007A4D', self.ui)
        self.assertNotIn('#1E9E6B', self.ui)
        self.assertIn('dp(c, 18)', self.ui)

    def test_runtime_reports_working_directory_and_android_storage_backend(self):
        self.assertIn('"working_directory"', self.runtime)
        self.assertIn('qjs_smoke_error', self.runtime)
        self.assertIn('"public_storage"', self.runtime)
        self.assertIn('MediaStore scoped storage', self.runtime)

    def test_android_7_9_uses_legacy_downloads_with_nonzero_file_verification(self):
        self.assertIn('Build.VERSION.SDK_INT < 29', self.service)
        self.assertIn('WRITE_EXTERNAL_STORAGE', self.service)
        self.assertIn('target.length() <= 0', self.service)
        self.assertIn('Environment.DIRECTORY_DOWNLOADS', self.service)

    def test_format_size_uses_duration_and_bitrate_estimate(self):
        self.assertIn('MediaSizeEstimator.estimateBytes(option.size, -1, option.durationSeconds, option.bitrate)', self.activity)

    def test_dash_video_audio_merge_prefers_playable_mp4_over_mkv(self):
        engine = (ROOT / "app/src/main/java/com/zyro/downloader/YtDlpMediaEngine.java").read_text()
        self.assertIn('new File(root, safeBase + ".mp4")', engine)
        self.assertIn('-map 0:v:0? -map 0:a:0? -c copy -movflags +faststart', engine)
        self.assertIn('-c:v libx264 -preset ultrafast -crf 23', engine)
        self.assertIn('if (option == null) return "mp4";', engine)
        self.assertIn('safeMediaExtension(ext, "mp4")', engine)

    def test_twitter_extractor_is_still_in_the_existing_provider_adapter(self):
        adapter = (ROOT / "ytdlp/src/main/python/provider_adapters.py").read_text()
        self.assertIn('def _x_syndication', adapter)
        self.assertIn('def _x_fxtwitter', adapter)
        self.assertIn('parse_x_syndication', adapter)

    def test_tiktok_ip_block_and_captcha_have_clear_non_retryable_message(self):
        mapper = (ROOT / "app/src/main/java/com/zyro/downloader/DownloadErrorMapper.java").read_text()
        self.assertIn("your ip address is blocked", mapper)
        self.assertIn("TikTok is blocking this network/IP or showing a CAPTCHA.", mapper)
        self.assertIn("Zyro cannot bypass that restriction.", mapper)


    def test_mediastore_is_verified_before_pending_row_is_published(self):
        service = self.service
        link_logic = (ROOT / "app/src/main/java/com/zyro/downloader/LinkLogic.java").read_text()
        self.assertIn('return "Download/Zyro/Video"', link_logic)
        self.assertIn('return "Download/Zyro/Audio"', link_logic)
        self.assertIn('return "Download/Zyro/Images"', link_logic)
        self.assertIn("validOutputExtension(finalName, it.kind)", service)
        self.assertIn("MediaStore save verification failed", service)
        self.assertIn("MediaStore could not publish the verified file.", service)
        self.assertIn("getContentResolver().delete(uri, null, null)", service)
        self.assertIn("SAF save verification failed", service)
        self.assertIn("android.provider.OpenableColumns.DISPLAY_NAME", service)
        self.assertIn("android.provider.OpenableColumns.SIZE", service)
        self.assertIn("validOutputExtension(YtDlpMediaEngine.lastOutputFilename, it.kind)", service)
        self.assertLess(service.index("recordFinalFile(uri, finalName, folder)"),
                        service.index("done.put(MediaStore.MediaColumns.IS_PENDING, 0)"))
        self.assertIn('Arrays.asList("mp4", "m4v", "mov", "webm")', service)
        self.assertIn('Arrays.asList("m4a", "mp3", "aac", "ogg", "opus", "wav")', service)
        self.assertIn('Arrays.asList("jpg", "jpeg", "png", "webp", "gif", "avif")', service)

    def test_quickjs_uses_extracted_native_library_and_executes_before_python_setup(self):
        runtime_assets = (ROOT / "app/src/main/java/com/zyro/downloader/PlatformRuntimeAssets.java").read_text()
        engine = (ROOT / "app/src/main/java/com/zyro/downloader/YtDlpMediaEngine.java").read_text()
        runner = (ROOT / "ytdlp/src/main/python/ytdlp_runner.py").read_text()
        self.assertIn('new File(context.getApplicationInfo().nativeLibraryDir, "libqjs.so")', runtime_assets)
        self.assertNotIn("getFilesDir()", runtime_assets)
        self.assertNotIn("android.system.Os.chmod", runtime_assets)
        self.assertIn('new ProcessBuilder(target.getAbsolutePath(), "--version")', runtime_assets)
        self.assertIn("ProcessBuilder", runtime_assets)
        self.assertLess(engine.index("PlatformRuntimeAssets.installQuickJs"), engine.index("YtDlp.init"))
        self.assertIn('opts["js_runtimes"] = {"quickjs": {"path": qjs_path}}', runner)
        self.assertIn('subprocess.run([binary_paths["qjs"], "--version"]', runner)

    def test_quickjs_install_failures_are_not_silently_discarded(self):
        assets = (ROOT / "app/src/main/java/com/zyro/downloader/PlatformRuntimeAssets.java").read_text()
        engine = (ROOT / "app/src/main/java/com/zyro/downloader/YtDlpMediaEngine.java").read_text()
        runtime = (ROOT / "app/src/main/java/com/zyro/downloader/RuntimeSelfCheck.java").read_text()
        self.assertIn("native QuickJS library missing", assets)
        self.assertIn("qjs --version exit=", assets)
        self.assertIn("nativeLibraryDir", assets)
        self.assertIn('runtime.put("qjs_install_error", PlatformRuntimeAssets.lastError())', engine)
        self.assertIn('runtime.optString("qjs_install_error", "")', runtime)

    def test_runtime_self_check_reports_qjs_pass_only_after_executable_smoke_test(self):
        runtime = self.runtime
        self.assertIn('runtime.optBoolean("qjs_smoke_test")', runtime)
        self.assertIn('put(checks, "qjs", qjsReady ? "PASS" : "FAIL", qjsDetail)', runtime)
        assets = (ROOT / "app/src/main/java/com/zyro/downloader/PlatformRuntimeAssets.java").read_text()
        self.assertIn('lastError = "qjs --version exit=', assets)
        self.assertIn('lastVersion = result.substring', assets)
        gradle = (ROOT / "app/build.gradle").read_text()
        manifest = (ROOT / "app/src/main/AndroidManifest.xml").read_text()
        workflow = (ROOT / ".github/workflows/build-apk.yml").read_text()
        self.assertIn("useLegacyPackaging = true", gradle)
        self.assertIn('android:extractNativeLibs="true"', manifest)
        self.assertIn("app/src/main/jniLibs/arm64-v8a/libqjs.so", workflow)
        self.assertIn('lib/arm64-v8a/libqjs.so', workflow)
        self.assertIn('DYN (Position-Independent Executable file)', workflow)
        self.assertIn('/system/bin/linker64', workflow)


    def test_test9_preserves_compact_ui_webview_controls_and_manual_queue_retry(self):
        activity = self.activity
        session = (ROOT / "app/src/main/java/com/zyro/downloader/PlatformSessionManager.java").read_text()
        runner = (ROOT / "ytdlp/src/main/python/ytdlp_runner.py").read_text()
        workflow = (ROOT / ".github/workflows/build-apk.yml").read_text()
        self.assertIn("Developer : Z - A - K", activity)
        self.assertIn('setContentDescription("Platform login")', activity)
        for action in ("web.goBack()", "web.goForward()", "web.reload()", "web.stopLoading()"):
            self.assertIn(action, session)
        self.assertIn("MediaSizeEstimator.estimateBytes", activity)
        self.assertIn("MediaSizeEstimator.estimateDisplayBytes", activity)
        self.assertNotIn('estimated > 0 ? "~" + LinkLogic.formatSize(estimated) : "Size unavailable"', activity)
        self.assertNotIn('chosen.size > 0 ? "~" + LinkLogic.formatSize(chosen.size) : "Size unavailable"', activity)
        estimator = (ROOT / "app/src/main/java/com/zyro/downloader/MediaSizeEstimator.java").read_text()
        self.assertIn("fallbackKbps = 128.0", estimator)
        self.assertIn("10L * 1024L * 1024L", estimator)
        self.assertIn('opts["retries"] = 0', runner)
        self.assertIn('opts["fragment_retries"] = 0', runner)
        self.assertIn('"rate_limited_skipped"', runner)
        self.assertIn('("Facebook", "Instagram", "Twitter/X")', workflow)
        smoke = (ROOT / "scripts/platform_smoke.py").read_text()
        self.assertIn("2082186658162626898", smoke)
        self.assertNotIn("2077785645645209727", smoke)
        self.assertIn('row.get("failure_class") == "PLATFORM_IP_BLOCK_OR_CAPTCHA"', workflow)
        self.assertIn('successful(provider)', workflow)


    def test_android_dash_merge_bridge_is_reported_by_runtime_selfcheck(self):
        runner = (ROOT / "ytdlp/src/main/python/ytdlp_runner.py").read_text()
        runtime = (ROOT / "app/src/main/java/com/zyro/downloader/RuntimeSelfCheck.java").read_text()
        self.assertIn("from java import jclass", runner)
        self.assertIn("FFmpegMergerPP.run = _ffmpegkit_merge_run", runner)
        self.assertIn('"ffmpeg_merge_backend": "ffmpegkit" if', runner)
        self.assertIn('put(checks, "dash_merge", dashMerge ? "PASS" : "FAIL"', runtime)


    def test_engine_runtime_card_does_not_dump_private_paths(self):
        runtime = (ROOT / "app/src/main/java/com/zyro/downloader/RuntimeSelfCheck.java").read_text()
        self.assertIn("QuickJS executable verified", runtime)
        self.assertIn("Private staging/temp directories writable", runtime)
        self.assertNotIn('qjsPath + " • "', runtime)
        self.assertNotIn('stage.getAbsolutePath()', runtime)
        self.assertNotIn('temp.getAbsolutePath()', runtime)

if __name__ == "__main__":
    unittest.main()
