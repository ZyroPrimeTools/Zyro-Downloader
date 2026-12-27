import base64
import json
import unittest
from pathlib import Path
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src" / "main" / "python"))
import provider_adapters as p

class ProviderAdapterFixtureTests(unittest.TestCase):
    def test_ssstik_htmx_direct_links_and_base64_slides(self):
        slides=base64.b64encode(json.dumps(["https://tikcdn.io/ssstik/slide1.jpg","https://tikcdn.io/ssstik/slide2.jpg"]).encode()).decode()
        body=f'<a class="without_watermark" href="https://tikcdn.io/ssstik/video.mp4">Download</a><a href="https://cdn.example.org/music.mp3">Audio</a><div slides_data="{slides}"></div>'
        info=p.parse_ssstik(body)
        self.assertEqual(len(info["formats"]),3)
        self.assertEqual(info["formats"][-1]["format_id"],"ssstik-slide-2")
    def test_dean_edwards_packer_unpacks_link_html_without_eval(self):
        packed = """eval(function(p,a,c,k,e,d){return p;}('0',62,1,'<a href="https://snaptik.app/get?id=1">MP4</a>'.split('|'),0,{}))"""
        self.assertIn("snaptik.app/get", p.unpack_dean_edwards(packed))
    def test_snaptik_packed_response_fallback_html(self):
        body='<a href="https://snaptik.app/get?id=abc">Download MP4</a><a href="https://tikcdn.io/ssstik/audio.mp3">Download Audio</a>'
        info=p.parse_snaptik(body)
        self.assertEqual(len(info["formats"]),2)
    def test_savett_json_html_mp4_mp3_and_slides(self):
        info=p.parse_savett({"status":"ok","data":'<a href="https://tikcdn.io/ssstik/hd.mp4">HD MP4</a><a href="https://tikcdn.io/ssstik/a.mp3">MP3</a><a href="https://tikcdn.io/ssstik/s.jpg">Photo</a>'})
        self.assertEqual(len(info["formats"]),3)
    def test_fdown_share_reel_hd_sd_and_thumbnail(self):
        info=p.parse_fdown('<h2>Post title</h2><a href="https://video.xx.fbcdn.net/hd.mp4">HD</a><a href="https://video.xx.fbcdn.net/sd.mp4">SD</a><img src="https://scontent.xx.fbcdn.net/thumb.jpg"/>')
        self.assertEqual(len(info["formats"]),3)
    def test_snapsave_and_snapwc_html(self):
        self.assertIsNotNone(p.parse_snapsave('<a href="https://video.xx.fbcdn.net/v.mp4">HD</a>'))
        self.assertIsNotNone(p.parse_snapwc('<a href="https://video.xx.fbcdn.net/v.mp4">SD</a>'))
    def test_snapchat_next_data_video_and_og_image(self):
        body='<meta property="og:image" content="https://cf-st.sc-cdn.net/thumb.jpg"><script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"rawSnapId":"abc","videoUrl":"https://cf-st.sc-cdn.net/v.mp4"}}}</script>'
        info=p.parse_snapchat(body,"https://www.snapchat.com/spotlight/abc")
        self.assertEqual(info["formats"][0]["ext"],"mp4")
    def test_snapchat_next_flight_streamed_video_url(self):
        body = r'<script>self.__next_f.push([1, "{\\"props\\":{\\"pageProps\\":{\\"rawSnapId\\":\\"snap-123\\",\\"videoUrl\\":\\"https://cf-st.sc-cdn.net/spotlight.mp4\\"}}}"])</script>'
        info = p.parse_snapchat(body, "https://www.snapchat.com/spotlight/snap-123")
        self.assertIsNotNone(info)
        self.assertEqual(info["formats"][0]["url"], "https://cf-st.sc-cdn.net/spotlight.mp4")
        self.assertEqual(info["id"], "snap-123")
        self.assertTrue(info["formats"][0]["no_watermark"])

    def test_snapchat_next_flight_extracts_audio_and_raw_video_urls(self):
        body = r'<script>self.__next_f.push([1, "{\\"props\\":{\\"pageProps\\":{\\"rawSnapId\\":\\"snap-audio\\",\\"videoUrl\\":\\"https://cf-st.sc-cdn.net/raw.mp4\\",\\"audioUrl\\":\\"https://cf-st.sc-cdn.net/audio.m4a\\"}}}"])</script>'
        info = p.parse_snapchat(body, "https://www.snapchat.com/spotlight/snap-audio")
        self.assertIsNotNone(info)
        self.assertTrue(any(x.get("no_watermark") for x in info["formats"] if x["format_id"] == "snapchat-spotlight"))
        self.assertTrue(any(x["format_id"].startswith("snapchat-audio-") and x["ext"] == "m4a" for x in info["formats"]))

    def test_provider_hint_forces_known_provider_branch_and_reports_host(self):
        from unittest.mock import patch
        class Response:
            status_code = 403
            text = ""
            url = "https://api.fxtwitter.com/2/status/123"
            def json(self): return {}
        class Session:
            cookies = type("Jar", (), {"set": lambda *args, **kwargs: None})()
            def get(self, url, **kwargs): return Response()
        with patch.object(p, "_session", return_value=Session()):
            result = p.extract_provider_media("https://short.example/SpaceX/status/123", provider_hint="x")
        self.assertIsNone(result)
        diag = p.last_provider_diagnostics()
        self.assertEqual(diag["provider"], "x_fxtwitter")
        self.assertEqual(diag["host"], "short.example")
        self.assertEqual(diag["http_status"], 403)

    def test_x_fxtwitter_public_fallback_after_syndication_403(self):
        from unittest.mock import patch
        class Response:
            def __init__(self, status, payload=None):
                self.status_code = status
                self._payload = payload or {}
                self.url = "https://api.fxtwitter.com/SpaceX/status/2077785645645209727"
            def json(self):
                return self._payload
        class Session:
            cookies = type("Jar", (), {"set": lambda *args, **kwargs: None})()
            def get(self, url, **kwargs):
                if "syndication.twimg.com" in url:
                    return Response(403)
                return Response(200, {"status": {"text": "public post", "media": {
                    "videos": [{"url": "https://video.twimg.com/ext_tw_video/1/pu/vid/avc1/720x1280/test.mp4",
                                "formats": [{"url": "https://video.twimg.com/ext_tw_video/1/pu/vid/avc1/720x1280/format.mp4"}]}],
                    "photos": [{"url": "https://pbs.twimg.com/media/photo.jpg"}]
                }}})
        with patch.object(p, "_session", return_value=Session()):
            info = p.extract_provider_media("https://x.com/SpaceX/status/2077785645645209727")
        self.assertIsNotNone(info)
        self.assertEqual(info["_zyro_fallback"], "x_fxtwitter")
        self.assertTrue(any(f.get("no_watermark") for f in info["formats"] if f["vcodec"] != "none"))
        self.assertTrue(any(f["vcodec"] == "none" for f in info["formats"]))

    def test_x_syndication_video_and_photo(self):
        info=p.parse_x_syndication({"text":"post","video":{"variants":[{"src":"https://video.twimg.com/v.mp4"}]},"photos":[{"url":"https://pbs.twimg.com/photo.jpg"}]})
        self.assertEqual(len(info["formats"]),2)
    def test_x_syndication_media_details_and_unified_card(self):
        payload={"text":"post","mediaDetails":[{"media_url_https":"https://pbs.twimg.com/photo.jpg","video_info":{"variants":[{"url":"https://video.twimg.com/v.mp4"}]}}]}
        info=p.parse_x_syndication(payload)
        self.assertEqual(len(info["formats"]),2)
    def test_musicdown_hidden_form_fields_and_links(self):
        info=p.parse_musicdown('<a href="https://tikcdn.io/ssstik/hd.mp4">HD MP4</a><a href="https://tikcdn.io/ssstik/audio.mp3">MP3</a>')
        self.assertEqual(len(info["formats"]),2)
    def test_threads_embedded_json_and_carousel(self):
        body='<script id="__NEXT_DATA__" type="application/json">{"props":{"post":{"video_versions":[{"url":"https://cdn.threads.net/v.mp4"}],"image_versions2":{"candidates":[{"url":"https://cdn.threads.net/a.jpg"},{"url":"https://cdn.threads.net/b.jpg"}]}}}}</script>'
        info=p.parse_threads(body,"https://www.threads.net/@u/post/1")
        self.assertEqual(len(info["formats"]),3)
    def test_instagram_progressive_and_display_url(self):
        body='{"video_url":"https://scontent.cdninstagram.com/video.mp4","display_url":"https://scontent.cdninstagram.com/photo.jpg"}'
        info=p.parse_instagram(body,"https://www.instagram.com/p/abc/")
        self.assertEqual(info["formats"][0]["format_id"],"instagram-progressive")
        self.assertEqual(len(info["formats"]),2)
    def test_rejects_untrusted_non_https_links(self):
        self.assertIsNone(p.parse_fdown('<a href="http://video.xx.fbcdn.net/v.mp4">HD</a>'))
        self.assertIsNone(p.parse_fdown('<a href="https://evil.example/v.mp4">HD</a>'))


    def test_threads_og_video_meta_attribute_order_is_independent(self):
        info = p.parse_threads(
            '<meta content="https://cdn.threads.net/video.mp4" property="og:video:secure_url">',
            "https://www.threads.net/@u/post/1")
        self.assertTrue(any(item["format_id"] == "threads-og-video" for item in info["formats"]))

    def test_instagram_video_versions_and_og_video_are_extracted(self):
        body = (
            '<script id="__NEXT_DATA__" type="application/json">'
            '{"props":{"video_versions":[{"url":"https://scontent.cdninstagram.com/reel.mp4"}]}}'
            '</script><meta content="https://scontent.cdninstagram.com/og.mp4" property="og:video">'
        )
        info = p.parse_instagram(body, "https://www.instagram.com/reel/example/")
        self.assertGreaterEqual(len([x for x in info["formats"] if x["vcodec"] != "none"]), 2)

    def test_fallback_format_parser_recovers_real_container_and_clean_format_id(self):
        item = p._format("https://cdn.example.org/video.webm?sig=secret", "bad id!", "irzxsoy")
        self.assertEqual(item["ext"], "webm")
        self.assertEqual(item["container"], "webm")
        self.assertEqual(item["format_id"], "bad-id")

    def test_x_fxtwitter_public_fallback_not_disabled_by_empty_cookiefile(self):
        import tempfile
        from unittest.mock import patch
        class Response:
            def __init__(self, status, payload=None):
                self.status_code = status
                self._payload = payload or {}
                self.url = "https://api.fxtwitter.com/2/status/2077785645645209727"
            def json(self):
                return self._payload
        class Session:
            cookies = type("Jar", (), {"set": lambda *args, **kwargs: None})()
            def get(self, url, **kwargs):
                if "syndication.twimg.com" in url:
                    return Response(403)
                return Response(200, {"code": 200, "status": {"text": "public post", "media": {
                    "videos": [{"url": "https://video.twimg.com/ext_tw_video/1/video.mp4"}],
                    "photos": [{"url": "https://pbs.twimg.com/media/photo.jpg"}]
                }}})
        with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8") as cookie_file:
            cookie_file.flush()
            with patch.object(p, "_session", return_value=Session()):
                info = p.extract_provider_media(
                    "https://x.com/SpaceX/status/2077785645645209727",
                    cookiefile=cookie_file.name)
        self.assertIsNotNone(info)
        self.assertEqual(info["_zyro_fallback"], "x_fxtwitter")
        self.assertEqual(info["id"], "2077785645645209727")
        self.assertTrue(any(item["url"].endswith("video.mp4") for item in info["formats"]))
        self.assertTrue(any(item["url"].endswith("photo.jpg") for item in info["formats"]))

    def test_x_fxtwitter_v2_formats_and_legacy_route_are_parsed(self):
        from unittest.mock import patch
        seen = []
        class Response:
            status_code = 200
            url = "https://api.fxtwitter.com/2/status/1234567890"
            def __init__(self, payload): self.payload = payload
            def json(self): return self.payload
        class Session:
            cookies = type("Jar", (), {"set": lambda *args, **kwargs: None})()
            def get(self, url, **kwargs):
                seen.append(url)
                if "/2/status/" in url:
                    return Response({"code": 200, "status": {"text": "post", "media": {
                        "formats": [{"url": "https://video.twimg.com/v2.mp4", "container": "mp4", "bitrate": 900}],
                        "external": {"type": "video", "url": "https://video.twimg.com/external.mp4"},
                        "photos": [{"url": "https://pbs.twimg.com/media/v2.jpg"}]
                    }}})
                return Response({"code": 200, "tweet": {"text": "legacy", "media": {
                    "videos": [{"url": "https://video.twimg.com/legacy.mp4"}]
                }}})
        with patch.object(p, "_session", return_value=Session()):
            info = p.extract_provider_media("https://x.com/SpaceX/status/1234567890")
        self.assertIsNotNone(info)
        self.assertTrue(any("v2.mp4" in item["url"] for item in info["formats"]))
        self.assertTrue(any("external.mp4" in item["url"] for item in info["formats"]))
        self.assertTrue(any("v2.jpg" in item["url"] for item in info["formats"]))

if __name__=="__main__": unittest.main()
