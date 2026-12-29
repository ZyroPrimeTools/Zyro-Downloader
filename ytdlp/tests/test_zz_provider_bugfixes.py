import sys
import types
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src/main/python"))
import provider_adapters as pa



class ProviderBugfixTests(unittest.TestCase):
    def test_json_escapes_in_instagram_video_url(self):
        body = r'{"video_url":"https:\/\/a.cdninstagram.com\/v.mp4?x=1\u0026y=2"}'
        info = pa.parse_instagram(body, "https://www.instagram.com/p/a/")
        self.assertEqual(info["formats"][0]["url"], "https://a.cdninstagram.com/v.mp4?x=1&y=2")

    def test_x_skips_hls_and_keeps_size(self):
        info = pa.parse_x_syndication({"mediaDetails": [{"video_info": {"variants": [
            {"content_type": "application/x-mpegURL", "url": "https://video.twimg.com/a.m3u8"},
            {"content_type": "video/mp4", "bitrate": 832000,
             "url": "https://video.twimg.com/vid/640x360/a.mp4"}]}}]})
        self.assertEqual(len(info["formats"]), 1)
        self.assertEqual(info["formats"][0]["height"], 360)

    def test_x_fallback_is_reachable(self):
        with mock.patch.object(pa, "_session", return_value=object()), \
             mock.patch.object(pa, "_x_syndication", return_value={"ok": 1}):
            self.assertEqual(pa.extract_provider_media("https://x.com/u/status/1"), {"ok": 1})

    def test_threads_embed_url_with_query(self):
        seen = []
        def page(session, url, referer):
            seen.append(url)
            return types.SimpleNamespace(text="", url=url)
        with mock.patch.object(pa, "_session", return_value=object()), \
             mock.patch.object(pa, "_request_page", page):
            pa.extract_provider_media("https://www.threads.com/@u/post/abc?xmt=1")
        self.assertEqual(seen[-1], "https://www.threads.com/@u/post/abc/embed")

    def test_tikwm_video_has_sound(self):
        import ytdlp_runner
        info = ytdlp_runner._tikwm_response_to_info(
            {"code": 0, "data": {"play": "https://v.tiktokcdn.com/a.mp4"}}, "u")
        self.assertNotEqual(info["formats"][0]["acodec"], "none")


if __name__ == "__main__":
    unittest.main()
