#!/usr/bin/env python3
"""Public, no-cookie live smoke tests for Zyro's four priority extractors.

Uses yt-dlp 2026.12.12 and a short media segment. Results are informational:
platform availability, authentication, geo restrictions, and rate limits vary.
"""
import json
import os
import shutil
import subprocess
import tempfile
import time
from pathlib import Path

from yt_dlp import YoutubeDL
from yt_dlp.utils import download_range_func

BROWSER_UA = (
    "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
)

CASES = {
    "Facebook": "https://www.facebook.com/cnn/videos/10155529876156509/",
    "Instagram": "https://www.instagram.com/reel/Chunk8-jurw/",
    "TikTok": "https://www.tiktok.com/@patroxofficial/video/6742501081818877190?langCountry=en",
    "Twitter/X": "https://x.com/SpaceX/status/2077785645645209727",
}

def headers_for(url):
    from urllib.parse import urlparse
    parsed = urlparse(url)
    return {
        "User-Agent": BROWSER_UA,
        "Accept-Language": "en-US,en;q=0.9",
        "Referer": url,
        "Origin": f"{parsed.scheme}://{parsed.netloc}",
    }

def playable_formats(info):
    result = []
    for fmt in info.get("formats") or []:
        media_url = fmt.get("url")
        vcodec = fmt.get("vcodec") or "none"
        acodec = fmt.get("acodec") or "none"
        if media_url and (vcodec != "none" or acodec != "none"):
            result.append(fmt)
    return result

def run_case(provider, url):
    started = time.time()
    record = {"provider": provider, "url": url, "metadata": "NOT_RUN", "download": "NOT_RUN"}
    case_dir = Path(tempfile.mkdtemp(prefix="zyro-smoke-"))
    try:
        common = {
            "quiet": True,
            "no_warnings": False,
            "noplaylist": True,
            "http_headers": headers_for(url),
            "socket_timeout": 20,
            "retries": 1,
            "fragment_retries": 1,
        }
        with YoutubeDL(common) as ydl:
            info = ydl.extract_info(url, download=False)
            if not isinstance(info, dict):
                raise RuntimeError("Extractor returned no metadata object")
            formats = playable_formats(info)
            video_formats = [f for f in formats if (f.get("vcodec") or "none") != "none"]
            audio_formats = [f for f in formats if (f.get("acodec") or "none") != "none"]
            if not formats:
                raise RuntimeError("No downloadable media formats; thumbnail-only metadata is a failure")
            record["metadata"] = "PASS"
            record["title"] = (info.get("title") or "")[:160]
            record["format_count"] = len(formats)
            record["video_format_count"] = len(video_formats)
            record["audio_format_count"] = len(audio_formats)

        output_template = str(case_dir / "%(id)s.%(ext)s")
        download_opts = dict(common)
        download_opts.update({
            "quiet": True,
            "no_warnings": False,
            "format": "bestvideo[height<=720]+bestaudio/best[height<=720]/best",
            "outtmpl": output_template,
            "download_ranges": download_range_func(None, [(0, 8)]),
            "max_filesize": 20 * 1024 * 1024,
            "overwrites": True,
        })
        with YoutubeDL(download_opts) as ydl:
            ydl.download([url])

        media_files = [
            p for p in case_dir.iterdir()
            if p.is_file() and p.stat().st_size > 1024
            and not p.name.endswith((".part", ".ytdl", ".json"))
        ]
        if not media_files:
            raise RuntimeError("Extractor returned formats but no media file was downloaded")
        media = max(media_files, key=lambda p: p.stat().st_size)
        record["downloaded_bytes"] = media.stat().st_size
        if not shutil.which("ffprobe"):
            raise RuntimeError("ffprobe is not installed; downloaded file cannot be validated")
        probe = subprocess.run(
            ["ffprobe", "-v", "error", "-show_entries", "stream=codec_type",
             "-of", "csv=p=0", str(media)],
            capture_output=True, text=True, timeout=30,
        )
        if probe.returncode != 0:
            raise RuntimeError("ffprobe rejected downloaded media: " + probe.stderr[-800:])
        streams = {line.strip() for line in probe.stdout.splitlines() if line.strip()}
        if not streams.intersection({"video", "audio"}):
            raise RuntimeError("Downloaded file contains no decodable audio/video stream")
        record["streams"] = sorted(streams)
        record["download"] = "PASS"
    except Exception as exc:
        if record["metadata"] == "NOT_RUN":
            record["metadata"] = "FAIL"
        elif record["download"] == "NOT_RUN":
            record["download"] = "FAIL"
        record["error"] = (str(exc) or exc.__class__.__name__)[:1200]
    finally:
        record["elapsed_seconds"] = round(time.time() - started, 2)
        shutil.rmtree(case_dir, ignore_errors=True)
    return record

def main():
    results = [run_case(name, url) for name, url in CASES.items()]
    report = {
        "yt_dlp_version": __import__("yt_dlp.version", fromlist=["__version__"]).__version__,
        "environment": "GitHub-hosted Linux runner; public links; no cookies or paid impersonation",
        "results": results,
        "passed": sum(r["metadata"] == "PASS" and r["download"] == "PASS" for r in results),
        "total": len(results),
    }
    Path("platform-smoke-results.json").write_text(json.dumps(report, indent=2), encoding="utf-8")
    for result in results:
        print(
            f"[{result['provider']}] metadata={result['metadata']} "
            f"download={result['download']} elapsed={result['elapsed_seconds']}s"
        )
        if result.get("error"):
            print("  " + result["error"])
    print(f"Live public provider smoke tests: {report['passed']}/{report['total']} passed")
    # This report is informational: test posts can be removed, login-gated, or geo-blocked.

if __name__ == "__main__":
    main()
