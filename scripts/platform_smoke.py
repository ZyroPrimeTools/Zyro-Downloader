#!/usr/bin/env python3
"""Public, no-cookie live smoke tests for Zyro's four priority extractors.

Uses yt-dlp 2026.12.12 and downloads/validates a short media segment.
Results are informational because public test posts can be removed, login-gated,
geo-blocked, rate-limited, or changed by the platform.
"""
import argparse
import base64
import json
import io
import os
import re
import shutil
import subprocess
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
import zipfile
from pathlib import Path

from yt_dlp import YoutubeDL
from yt_dlp.utils import download_range_func

BROWSER_UA = (
    "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
)

CASES = [
    ("Facebook", "share-v", "https://www.facebook.com/share/v/1AADRF1sbv/"),
    ("Facebook", "public-video", "https://www.facebook.com/cnn/videos/10155529876156509/"),
    ("Instagram", "reel", "https://www.instagram.com/reel/Chunk8-jurw/"),
    ("Instagram", "post", "https://www.instagram.com/p/BQ0eAlwhDrw/"),
    ("TikTok", "vm-short", "https://vm.tiktok.com/ZTR45GpSF/"),
    ("TikTok", "public-video", "https://www.tiktok.com/@patroxofficial/video/6742501081818877190?langCountry=en"),
    ("Twitter/X", "x-com-post", "https://x.com/SpaceX/status/2077785645645209727"),
    ("Twitter/X", "twitter-com-post", "https://twitter.com/starwars/status/665052190608723968"),
    ("Twitter/X", "x-legacy-profile", "https://x.com/SpaceX/status/2077785645645209727"),
]


def headers_for(url):
    parsed = urllib.parse.urlparse(url)
    return {
        "User-Agent": BROWSER_UA,
        "Accept-Language": "en-US,en;q=0.9",
        "Referer": url,
        "Origin": f"{parsed.scheme}://{parsed.netloc}",
    }


def same_platform(provider, url):
    host = (urllib.parse.urlparse(url).hostname or "").lower()
    hosts = {
        "Facebook": ("facebook.com", "fb.watch"),
        "Instagram": ("instagram.com",),
        "TikTok": ("tiktok.com", "tiktokv.com"),
        "Twitter/X": ("x.com", "twitter.com", "t.co"),
    }[provider]
    return any(host == item or host.endswith("." + item) for item in hosts)


class SilentLogger:
    """Suppress yt-dlp diagnostics so cookie rows/tokens can never reach CI logs."""
    def debug(self, message):
        pass

    def warning(self, message):
        pass

    def error(self, message):
        pass


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def should_resolve(provider, url):
    parsed = urllib.parse.urlparse(url)
    host = (parsed.hostname or "").lower()
    path = parsed.path.lower()
    if provider == "Facebook":
        return host == "fb.watch" or path.startswith("/share/")
    if provider == "Instagram":
        return path.startswith("/share/")
    if provider == "TikTok":
        return host in ("vm.tiktok.com", "vt.tiktok.com") or path.startswith("/t/")
    if provider == "Twitter/X":
        return host == "t.co"
    return False


def is_tiktok_media_url(url):
    parsed = urllib.parse.urlparse(url)
    host = (parsed.hostname or "").lower()
    path = parsed.path.lower()
    if host in ("vm.tiktok.com", "vt.tiktok.com"):
        return bool(re.fullmatch(r"/[a-z0-9]+/?", path))
    return bool(
        re.fullmatch(r"/@[^/]+/video/\d+/?", path)
        or re.fullmatch(r"/share/video/\d+/?", path)
        or re.fullmatch(r"/t/[a-z0-9]+/?", path)
        or re.fullmatch(r"/(?:embed|v)/\d+/?", path)
    )


def resolve_public_share_url(provider, url):
    """Follow only same-platform short/share redirects and canonical metadata."""
    if not should_resolve(provider, url) or not same_platform(provider, url):
        return url
    opener = urllib.request.build_opener(NoRedirect())
    current = url
    request_headers = {"User-Agent": BROWSER_UA, "Accept-Language": "en-US,en;q=0.9"}
    for _ in range(5):
        request = urllib.request.Request(current, headers=request_headers, method="GET")
        try:
            response = opener.open(request, timeout=15)
            code = response.getcode()
            response_headers = response.headers
            body = response.read(1024 * 1024).decode("utf-8", "replace") if code < 300 else ""
            response.close()
            if 300 <= code < 400:
                location = response_headers.get("Location", "")
                candidate = urllib.parse.urljoin(current, location) if location else ""
                if candidate and same_platform(provider, candidate):
                    current = candidate
                    continue
            if body:
                patterns = (
                    r"(?is)<link\b(?=[^>]*\brel=[\"']canonical[\"'])[^>]*\bhref=[\"']([^\"']+)",
                    r"(?is)<meta\b(?=[^>]*\b(?:property|name)=[\"']og:url[\"'])[^>]*\bcontent=[\"']([^\"']+)",
                )
                for pattern in patterns:
                    match = re.search(pattern, body)
                    if match:
                        candidate = urllib.parse.urljoin(
                            current, match.group(1).replace("&amp;", "&")
                        )
                        if same_platform(provider, candidate):
                            path = urllib.parse.urlparse(candidate).path.lower()
                            if not any(token in path for token in (
                                "/login", "/checkpoint", "/accounts/login"
                            )):
                                if provider == "TikTok" and not is_tiktok_media_url(candidate):
                                    continue
                                return candidate
            break
        except urllib.error.HTTPError as exc:
            if 300 <= exc.code < 400:
                candidate = urllib.parse.urljoin(
                    current, exc.headers.get("Location", "")
                )
                if candidate and same_platform(provider, candidate):
                    current = candidate
                    continue
            break
        except Exception:
            break
    if provider == "TikTok" and not is_tiktok_media_url(current):
        # Do not replace an original vm/vt short link with a TikTok homepage.
        return url
    return current


def playable_formats(info):
    result = []
    for fmt in info.get("formats") or []:
        media_url = fmt.get("url")
        vcodec = fmt.get("vcodec") or "none"
        acodec = fmt.get("acodec") or "none"
        if media_url and (vcodec != "none" or acodec != "none"):
            result.append(fmt)
    return result


AUTH_FAILURE_HINTS = (
    "login", "log in", "sign in", "authentication", "cookie",
    "checkpoint", "challenge", "captcha", "rate limit", "too many requests",
    "http error 401", "http error 403", "http error 429", "forbidden",
    "private", "not available", "unavailable", "no video found",
    "empty media response", "confirm you are", "temporarily blocked",
)


def safe_error(exc):
    """Return a non-secret diagnostic; never include cookie/token query values."""
    message = str(exc) or exc.__class__.__name__
    if "invalid netscape format cookies file" in message.lower():
        return "Invalid Netscape cookie row (cookie contents redacted)"
    message = re.sub(
        r"(?i)(cookie|authorization|access_token|auth_token|token|sessionid)"
        r"(=|%3d)[^&\s]+",
        r"\1\2[REDACTED]", message,
    )
    message = re.sub(r"(?i)\bBearer\s+[^\s]+", "Bearer [REDACTED]", message)
    return message[:1200]


def is_auth_or_access_block(exc):
    message = safe_error(exc).lower()
    return any(hint in message for hint in AUTH_FAILURE_HINTS)


def valid_image_file(path):
    try:
        header = path.read_bytes()[:16]
    except OSError:
        return False
    return (
        header.startswith(b"\\xff\\xd8\\xff")
        or header.startswith(b"\\x89PNG\\r\\n\\x1a\\n")
        or header.startswith((b"GIF87a", b"GIF89a"))
        or (header.startswith(b"RIFF") and header[8:12] == b"WEBP")
        or header.startswith(b"\\x00\\x00\\x00")  # ISO-BMFF/HEIF family
    )


def extract_metadata(provider, url, headers, force_legacy=False, cookiefile=None):
    def extract(legacy=False):
        options = {
            "quiet": True,
            "no_warnings": True,
            "logger": SilentLogger(),
            "noplaylist": True,
            "http_headers": headers,
            "socket_timeout": 20,
            "retries": 1,
            "fragment_retries": 1,
        }
        if cookiefile:
            options["cookiefile"] = cookiefile
        if legacy:
            options["extractor_args"] = {"twitter": {"api": ["legacy"]}}
        with YoutubeDL(options) as ydl:
            return ydl.extract_info(url, download=False)

    if force_legacy:
        if provider != "Twitter/X":
            raise RuntimeError("The legacy extractor profile is only supported for Twitter/X")
        legacy = extract(True)
        if isinstance(legacy, dict) and playable_formats(legacy):
            return legacy, True
        raise RuntimeError("The forced Twitter/X legacy profile returned no playable media")

    primary = None
    primary_error = None
    try:
        primary = extract(False)
        if isinstance(primary, dict) and playable_formats(primary):
            return primary, False
    except Exception as exc:
        primary_error = exc

    if provider == "Twitter/X":
        try:
            legacy = extract(True)
            if isinstance(legacy, dict) and playable_formats(legacy):
                return legacy, True
        except Exception:
            pass
    if primary_error:
        raise primary_error
    return primary, False


def run_case(provider, route, url, cookiefile=None):
    started = time.time()
    resolved_url = resolve_public_share_url(provider, url)
    record = {
        "provider": provider,
        "route": route,
        "url": url,
        "resolved_url": resolved_url,
        "metadata": "NOT_RUN",
        "download": "NOT_RUN",
    }
    case_dir = Path(tempfile.mkdtemp(prefix="zyro-smoke-"))
    try:
        headers = headers_for(resolved_url)
        force_legacy = route == "x-legacy-profile"
        info, used_legacy = extract_metadata(
            provider, resolved_url, headers, force_legacy=force_legacy,
            cookiefile=cookiefile,
        )
        if not isinstance(info, dict):
            raise RuntimeError("Extractor returned no metadata object")
        formats = playable_formats(info)
        video_formats = [
            f for f in formats if (f.get("vcodec") or "none") != "none"
        ]
        audio_formats = [
            f for f in formats if (f.get("acodec") or "none") != "none"
        ]
        thumbnails = [
            item for item in (info.get("thumbnails") or [])
            if isinstance(item, dict) and item.get("url")
        ]
        if not formats and not thumbnails:
            raise RuntimeError(
                "No downloadable audio/video formats or image thumbnail were returned"
            )
        record["metadata"] = "PASS"
        record["title"] = (info.get("title") or "")[:160]
        record["format_count"] = len(formats)
        record["video_format_count"] = len(video_formats)
        record["audio_format_count"] = len(audio_formats)
        record["image_available"] = bool(thumbnails)
        record["extractor_profile"] = "twitter_legacy" if used_legacy else "default"

        download_opts = {
            "quiet": True,
            "no_warnings": True,
            "logger": SilentLogger(),
            "noplaylist": True,
            "http_headers": headers,
            "socket_timeout": 20,
            "retries": 1,
            "fragment_retries": 1,
            "outtmpl": str(case_dir / "%(id)s.%(ext)s"),
            "overwrites": True,
        }
        if cookiefile:
            download_opts["cookiefile"] = cookiefile
        if used_legacy:
            download_opts["extractor_args"] = {"twitter": {"api": ["legacy"]}}

        if formats:
            download_opts.update({
                "format": "bestvideo[height<=720]+bestaudio/best[height<=720]/best",
                "download_ranges": download_range_func(None, [(0, 8)]),
                "max_filesize": 20 * 1024 * 1024,
            })
            with YoutubeDL(download_opts) as ydl:
                ydl.download([resolved_url])
            media_files = [
                p for p in case_dir.iterdir()
                if p.is_file() and p.stat().st_size > 1024
                and not p.name.endswith((".part", ".ytdl", ".json"))
            ]
            if not media_files:
                raise RuntimeError("Extractor returned formats but no media bytes were saved")
            media = max(media_files, key=lambda p: p.stat().st_size)
            if not shutil.which("ffprobe"):
                raise RuntimeError("ffprobe is not installed")
            probe = subprocess.run(
                [
                    "ffprobe", "-v", "error", "-show_entries", "stream=codec_type",
                    "-of", "csv=p=0", str(media),
                ],
                capture_output=True, text=True, timeout=30,
            )
            if probe.returncode != 0:
                raise RuntimeError("Downloaded media failed audio/video integrity probing")
            streams = {
                line.strip() for line in probe.stdout.splitlines() if line.strip()
            }
            if not streams.intersection({"video", "audio"}):
                raise RuntimeError("Downloaded file has no decodable audio/video stream")
            record["streams"] = sorted(streams)
            record["media_type"] = "video" if "video" in streams else "audio"
        else:
            # Image-only posts: ask yt-dlp to save the extractor-provided thumbnail.
            download_opts.update({"skip_download": True, "writethumbnail": True})
            with YoutubeDL(download_opts) as ydl:
                ydl.process_ie_result(info, download=True)
            image_files = [
                p for p in case_dir.iterdir()
                if p.is_file() and p.stat().st_size > 1024
                and valid_image_file(p)
            ]
            if not image_files:
                raise RuntimeError("Image metadata was returned but no valid image bytes were downloaded")
            media = max(image_files, key=lambda p: p.stat().st_size)
            record["media_type"] = "image"

        record["downloaded_bytes"] = media.stat().st_size
        record["downloaded_file"] = media.name
        record["download"] = "PASS"
    except Exception as exc:
        if record["metadata"] == "NOT_RUN":
            record["metadata"] = "FAIL"
        elif record["download"] == "NOT_RUN":
            record["download"] = "FAIL"
        record["error"] = safe_error(exc)
        if cookiefile and is_auth_or_access_block(exc):
            record["auth_status"] = "COOKIE_REJECTED_EXPIRED_OR_CHALLENGED"
        elif not cookiefile and is_auth_or_access_block(exc):
            record["auth_status"] = "LOGIN_OR_PLATFORM_GATE_WITHOUT_COOKIES"
    finally:
        record["elapsed_seconds"] = round(time.time() - started, 2)
        shutil.rmtree(case_dir, ignore_errors=True)
    return record


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "--enforce",
        action="store_true",
        help="Return a failing exit code unless every configured public route downloads valid media.",
    )
    args = parser.parse_args()

    # Prefer the owner's merged Netscape cookies secret. Accept whitespace
    # introduced by secret storage/copying; split ZIP secrets remain fallback.
    cookie_b64 = os.environ.get("ZYRO_PLATFORM_COOKIES_B64", "")
    cookie_part_1 = os.environ.get("ZYRO_PLATFORM_COOKIES_PART_1", "")
    cookie_part_2 = os.environ.get("ZYRO_PLATFORM_COOKIES_PART_2", "")
    cookie_dir = None
    cookie_file = None

    def decode_b64(raw):
        compact = "".join(raw.split())
        return base64.b64decode(compact, validate=True)

    try:
        if cookie_b64.strip():
            cookie_bytes = decode_b64(cookie_b64)
        elif cookie_part_1.strip() or cookie_part_2.strip():
            if not (cookie_part_1.strip() and cookie_part_2.strip()):
                raise ValueError("Both fallback cookie ZIP secrets are required")
            def read_cookie_zip(encoded, expected_name):
                archive_bytes = decode_b64(encoded)
                with zipfile.ZipFile(io.BytesIO(archive_bytes)) as archive:
                    names = [
                        name for name in archive.namelist()
                        if name.lower().endswith(".txt")
                    ]
                    if len(names) != 1 or Path(names[0]).name != expected_name:
                        raise ValueError("Cookie ZIP did not contain the expected Netscape file")
                    return archive.read(names[0])
            first = read_cookie_zip(cookie_part_1, "cookies_part1.txt")
            second = read_cookie_zip(cookie_part_2, "cookies_part2.txt")
            cookie_bytes = first.rstrip(b"\\r\\n") + b"\\n" + second.lstrip(b"\\r\\n")
        else:
            cookie_bytes = None

        if cookie_bytes is not None:
            cookie_text = cookie_bytes.decode("utf-8")
            # Some secret-generation flows preserve escaped line endings as
            # literal backslash-n text. Normalize only those line delimiters.
            cookie_text = cookie_text.replace("\\r\\n", "\n").replace("\\r", "\n")
            cookie_text = re.sub(r"(?m)\\n(?=[.#A-Za-z0-9])", "\n", cookie_text)
            cookie_text = cookie_text.replace("\r\n", "\n").replace("\r", "\n")
            lines = cookie_text.splitlines()
            if not cookie_text.strip() or not any(
                line.startswith("# Netscape HTTP Cookie File")
                or line.startswith("# HTTP Cookie File")
                for line in lines[:5]
            ):
                raise ValueError("Secret is not a Netscape-format cookies.txt file")
            cookie_rows = [
                line for line in lines
                if line and (
                    not line.startswith("#") or line.startswith("#HttpOnly_")
                )
            ]
            if not cookie_rows:
                raise ValueError("Netscape cookie file contains no cookie rows")
            for row in cookie_rows:
                fields = row.split("\t")
                if (
                    len(fields) != 7
                    or not fields[0]
                    or fields[1] not in ("TRUE", "FALSE")
                    or not fields[2].startswith("/")
                    or fields[3] not in ("TRUE", "FALSE")
                    or not fields[4].isdigit()
                    or not fields[5]
                    or "\\n" in fields[0]
                ):
                    raise ValueError("Netscape cookie row failed structural validation")
            cookie_bytes = cookie_text.encode("utf-8")
            cookie_dir = tempfile.mkdtemp(prefix="zyro-cookie-")
            cookie_file = str(Path(cookie_dir) / "cookies.txt")
            Path(cookie_file).write_bytes(cookie_bytes)
            os.chmod(cookie_file, 0o600)
    except Exception as exc:
        if cookie_dir:
            shutil.rmtree(cookie_dir, ignore_errors=True)
        raise SystemExit(
            "Invalid platform cookie secret: expected Base64 Netscape cookies.txt "
            "(or both fallback Base64 ZIP secrets); secret contents were not logged."
        ) from None

    try:
        results = [
            run_case(provider, route, url, cookiefile=cookie_file)
            for provider, route, url in CASES
        ]
    finally:
        if cookie_dir:
            shutil.rmtree(cookie_dir, ignore_errors=True)
    version = __import__(
        "yt_dlp.version", fromlist=["__version__"]
    ).__version__
    passed = sum(
        item["metadata"] == "PASS" and item["download"] == "PASS"
        for item in results
    )
    provider_summary = {}
    for provider in sorted({item["provider"] for item in results}):
        provider_results = [item for item in results if item["provider"] == provider]
        provider_passed = sum(
            item["metadata"] == "PASS" and item["download"] == "PASS"
            for item in provider_results
        )
        provider_summary[provider] = {
            "passed": provider_passed,
            "total": len(provider_results),
            "complete": provider_passed == len(provider_results),
        }
    report = {
        "yt_dlp_version": version,
        "environment": (
            "GitHub-hosted Linux runner; " +
            ("authorized Netscape cookies configured" if cookie_file else "public links; no cookies") +
            "; no paid TLS impersonation; short media segments"
        ),
        "results": results,
        "provider_summary": provider_summary,
        "passed": passed,
        "total": len(results),
        "all_routes_passed": passed == len(results),
        "cookies_configured": bool(cookie_file),
        "gate_mode": "AUTHENTICATED" if cookie_file else "PUBLIC_NO_COOKIE",
    }
    Path("platform-smoke-results.json").write_text(
        json.dumps(report, indent=2), encoding="utf-8"
    )
    for item in results:
        print(
            f"[{item['provider']} / {item['route']}] "
            f"metadata={item['metadata']} download={item['download']} "
            f"elapsed={item['elapsed_seconds']}s"
        )
        if item.get("error"):
            print("  " + item["error"])
    print(
        f"Live public route smoke tests: {report['passed']}/{report['total']} passed"
    )
    for provider, summary in provider_summary.items():
        print(
            f"  {provider}: {summary['passed']}/{summary['total']} "
            f"{'PASS' if summary['complete'] else 'BLOCKED/FAIL'}"
        )
    if args.enforce and not report["all_routes_passed"]:
        failed = [item for item in results if not (
            item["metadata"] == "PASS" and item["download"] == "PASS"
        )]
        if cookie_file:
            auth_rejected = any(
                item.get("auth_status") == "COOKIE_REJECTED_EXPIRED_OR_CHALLENGED"
                for item in failed
            )
            if auth_rejected:
                raise SystemExit(
                    "Authenticated smoke gate failed: the platform rejected the "
                    "provided session (expired/invalid cookies or account challenge). "
                    "Refresh the GitHub secret; cookie values were not logged."
                )
            raise SystemExit(
                "Authenticated smoke gate failed: every configured route must "
                "extract metadata and download valid media bytes."
            )
        if all(is_auth_or_access_block(item.get("error", "")) for item in failed):
            print(
                "WARNING: smoke gate SKIPPED because no cookie secret is configured "
                "and public routes are login/captcha/rate-limit/access gated."
            )
        else:
            raise SystemExit(
                "Unauthenticated smoke gate encountered a non-authentication error; "
                "inspect the redacted smoke report."
            )


if __name__ == "__main__":
    main()
