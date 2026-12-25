import sys
import types
import unittest
from pathlib import Path

# The runner module only needs yt_dlp when its public execute functions are called.
# Stub it so option parsing can be tested on the CI host without Android/Chaquopy.
sys.modules.setdefault("yt_dlp", types.SimpleNamespace(YoutubeDL=object))
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src" / "main" / "python"))
import ytdlp_runner


class RunnerOptionsTest(unittest.TestCase):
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

    def test_unknown_flag_is_rejected(self):
        with self.assertRaises(ValueError):
            ytdlp_runner._cli_to_opts(["--not-a-real-ytdlp-option"])

    def test_malformed_extractor_args_are_rejected(self):
        with self.assertRaises(ValueError):
            ytdlp_runner._cli_to_opts(["--extractor-args", "twitter"])


if __name__ == "__main__":
    unittest.main()
