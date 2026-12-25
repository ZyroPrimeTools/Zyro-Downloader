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


if __name__ == "__main__":
    unittest.main()
