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

    def __init__(self):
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


class ExtractorError(Exception):
    pass


class PlatformDiagnosticsTest(unittest.TestCase):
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
        preview = platform_smoke.safe_body_preview({"message": "blocked", "opaque": secret})
        self.assertNotIn(secret, preview)
        self.assertIn("[LONG_SECRET_REDACTED]", preview)

    def test_preview_is_truncated_to_500_chars(self):
        preview = platform_smoke.safe_body_preview("IP blocked. " + ("ordinary diagnostic text " * 40))
        self.assertLessEqual(len(preview), 503)
        self.assertTrue(preview.endswith("..."))

    def test_extractor_error_captures_response_from_traceback_frame(self):
        response = FakeResponse()
        data = {
            "message": "Your IP address is blocked from accessing this post",
            "token": "must-not-appear",
        }

        def extractor_frame():
            raise ExtractorError("platform returned an extractor error")

        try:
            extractor_frame()
        except ExtractorError as exc:
            # Attach locals to the raising frame to simulate yt-dlp extractor code.
            tb = exc.__traceback__
            while tb.tb_next is not None:
                tb = tb.tb_next
            tb.tb_frame.f_locals["response"] = response
            tb.tb_frame.f_locals["data"] = data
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

    def test_network_exception_is_classified_separately(self):
        chain = [{"type": "HTTPError"}, {"type": "DownloadError"}]
        self.assertEqual(platform_smoke.exception_path_kind(chain), "network_level")


if __name__ == "__main__":
    unittest.main()
