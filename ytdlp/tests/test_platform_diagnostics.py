import importlib.util
import sys
import types
import unittest
from pathlib import Path

# The diagnostics helpers do not need a live yt-dlp runtime. Stub only the
# import surface so this suite runs before CI installs the live smoke extractor.
yt_dlp = types.ModuleType("yt_dlp")
yt_dlp.YoutubeDL = object
networking = types.ModuleType("yt_dlp.networking")
impersonate = types.ModuleType("yt_dlp.networking.impersonate")
utils = types.ModuleType("yt_dlp.utils")


class ImpersonateTarget:
    @classmethod
    def from_str(cls, value):
        return value


impersonate.ImpersonateTarget = ImpersonateTarget
utils.download_range_func = lambda *args, **kwargs: None
yt_dlp.networking = networking
networking.impersonate = impersonate
yt_dlp.utils = utils
sys.modules.setdefault("yt_dlp", yt_dlp)
sys.modules.setdefault("yt_dlp.networking", networking)
sys.modules.setdefault("yt_dlp.networking.impersonate", impersonate)
sys.modules.setdefault("yt_dlp.utils", utils)

ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location(
    "platform_smoke_under_test", ROOT / "scripts" / "platform_smoke.py"
)
platform_smoke = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(platform_smoke)


class FakeResponse:
    status_code = 200

    def __init__(self, body=b""):
        self.body = body
        self.read_calls = 0
        self.headers = {
            "x-tt-logid": "log-123",
            "x-tt-trace-id": "trace-456",
            "content-type": "application/json",
            "date": "Fri, 25 Dec 2026 20:00:00 GMT",
            "server": "tiktok-edge",
            "set-cookie": "session=do-not-leak",
            "authorization": "Bearer do-not-leak",
            "x-private-debug": "do-not-leak",
        }

    def read(self, *args, **kwargs):
        self.read_calls += 1
        amount = args[0] if args else kwargs.get("amt")
        return self.body if amount is None else self.body[:amount]


class FakeYDL:
    def __init__(self, response):
        self.response = response

    def urlopen(self, request):
        return self.response


class ExtractorError(Exception):
    pass


class PlatformDiagnosticsTest(unittest.TestCase):
    def test_control_characters_are_stripped_but_newlines_preserved(self):
        hostile = "captcha\\x1b[2J\\x1b[H\\x00hidden\\rline\\x7f\\x85\\nnext"
        cleaned = platform_smoke.sanitize_diagnostic_text(hostile)
        for control in ("\\x1b", "\\x00", "\\r", "\\x7f", "\\x85"):
            self.assertNotIn(control, cleaned)
        self.assertIn("\\n", cleaned)
        self.assertIn("captcha", cleaned)
        self.assertIn("next", cleaned)

    def test_tiktok_header_allowlist_is_exact(self):
        summary = platform_smoke.safe_response_summary(FakeResponse(), "TikTok")
        self.assertEqual(summary["status"], 200)
        self.assertEqual(
            set(summary["headers"]),
            {"x-tt-logid", "x-tt-trace-id", "content-type", "date", "server"},
        )
        self.assertNotIn("set-cookie", summary["headers"])
        self.assertNotIn("authorization", summary["headers"])

    def test_body_preview_redacts_credentials_and_preserves_error(self):
        payload = {
            "message": "Your IP address is blocked from accessing this post",
            "token": "secret-token-value",
            "cookie": "session=private-cookie",
            "authorization": "Bearer private-auth",
            "session_id": "private-session",
            "csrf_token": "private-csrf",
            "contact": "person@example.com",
        }
        preview = platform_smoke.safe_body_preview(payload)
        self.assertIn("Your IP address is blocked", preview)
        for secret in (
            "secret-token-value", "private-cookie", "private-auth",
            "private-session", "private-csrf", "person@example.com",
        ):
            self.assertNotIn(secret, preview)
        self.assertGreaterEqual(preview.count("[REDACTED]"), 5)

    def test_long_opaque_values_are_redacted(self):
        secret = "A" * 64
        preview = platform_smoke.safe_body_preview({"message": "blocked " + secret})
        self.assertNotIn(secret, preview)
        self.assertIn("[LONG_SECRET_REDACTED]", preview)

    def test_preview_is_truncated_to_500_chars(self):
        preview = platform_smoke.safe_body_preview("IP blocked. " + ("ordinary diagnostic text " * 40))
        self.assertLessEqual(len(preview), 500)
        self.assertTrue(preview.endswith("..."))

    def test_extractor_error_captures_response_from_traceback_frame(self):
        def extractor_frame():
            response = FakeResponse()
            data = {
                "message": "Your IP address is blocked from accessing this post",
                "token": "must-not-appear",
            }
            raise ExtractorError("platform returned an extractor error")

        try:
            extractor_frame()
        except ExtractorError as exc:
            details = platform_smoke.exception_diagnostics(exc, provider="TikTok")

        self.assertEqual(details["exception_path"], "extractor_level")
        self.assertEqual(details["response_status"], 200)
        self.assertEqual(
            set(details["response_headers"]),
            {"x-tt-logid", "x-tt-trace-id", "content-type", "date", "server"},
        )
        self.assertIn("Your IP address is blocked", details["response_body_preview"])
        self.assertNotIn("must-not-appear", details["response_body_preview"])
        self.assertEqual(details["body_preview_source"], "extractor_local_payload")

    def test_response_observer_captures_consumed_json_without_extra_read(self):
        body = (
            b'{"message":"Your IP address is blocked from accessing this post",'
            b'"token":"private-token","user_id":"private-user-id"}'
        )
        response = FakeResponse(body)
        ydl = FakeYDL(response)
        capture = platform_smoke.TikTokResponseCapture()
        platform_smoke.install_tiktok_response_capture(ydl, capture)

        returned = ydl.urlopen("https://api.tiktok.example/aweme")
        consumed = returned.read()

        self.assertEqual(consumed, body)
        self.assertEqual(response.read_calls, 1)
        snapshot = capture.snapshot()
        self.assertEqual(snapshot["response_status"], 200)
        self.assertEqual(
            set(snapshot["response_headers"]),
            {"x-tt-logid", "x-tt-trace-id", "content-type", "date", "server"},
        )
        self.assertIn("Your IP address is blocked", snapshot["response_body_preview"])
        self.assertNotIn("private-token", snapshot["response_body_preview"])
        self.assertNotIn("private-user-id", snapshot["response_body_preview"])
        self.assertEqual(snapshot["body_preview_source"], "response_read_observer")

    def test_html_error_preview_keeps_only_generic_error_text(self):
        html = (
            b"<html><body><h1>Your IP address is blocked from accessing this post</h1>"
            b"<p>Account: Alice Example</p><a href='https://example.test/user/alice'>profile</a>"
            b"</body></html>"
        )
        preview = platform_smoke.safe_body_preview(html)
        self.assertIn("Your IP address is blocked from accessing this post", preview)
        self.assertNotIn("Alice Example", preview)
        self.assertNotIn("example.test", preview)

    def test_html_response_is_observed_without_extra_read(self):
        body = b"<html><body><h1>Your IP address is blocked</h1><p>User: private</p></body></html>"
        response = FakeResponse(body)
        response.headers["content-type"] = "text/html; charset=utf-8"
        ydl = FakeYDL(response)
        capture = platform_smoke.TikTokResponseCapture()
        platform_smoke.install_tiktok_response_capture(ydl, capture)
        returned = ydl.urlopen("https://www.tiktok.com/video")
        self.assertEqual(returned.read(), body)
        self.assertEqual(response.read_calls, 1)
        snapshot = capture.snapshot()
        self.assertIn("Your IP address is blocked", snapshot["response_body_preview"])
        self.assertNotIn("private", snapshot["response_body_preview"])

    def test_response_attached_to_network_exception_is_observed(self):
        body = b'{"message":"IP blocked","token":"private-token"}'
        response = FakeResponse(body)

        class NetworkError(Exception):
            def __init__(self, attached_response):
                super().__init__("network error")
                self.response = attached_response

        class FailingYDL:
            def urlopen(self, request):
                raise NetworkError(response)

        capture = platform_smoke.TikTokResponseCapture()
        ydl = FailingYDL()
        platform_smoke.install_tiktok_response_capture(ydl, capture)
        with self.assertRaises(NetworkError):
            ydl.urlopen("https://api.tiktok.example/aweme")
        response.read()

        snapshot = capture.snapshot()
        self.assertEqual(snapshot["response_status"], 200)
        self.assertIn("IP blocked", snapshot["response_body_preview"])
        self.assertNotIn("private-token", snapshot["response_body_preview"])

    def test_network_exception_is_classified_separately(self):
        chain = [{"type": "HTTPError"}, {"type": "DownloadError"}]
        self.assertEqual(platform_smoke.exception_path_kind(chain), "network_level")


if __name__ == "__main__":
    unittest.main()
