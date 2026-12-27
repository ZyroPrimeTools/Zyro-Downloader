#!/usr/bin/env python3
"""Live smoke tests for Zyro's four priority extractors.

Supports optional Netscape cookie authentication. Trusted CI verification uses
the configured owner-provided cookie secret; local runs without cookies are
advisory public-link checks. Uses yt-dlp 2026.12.12 and downloads/validates a
short media segment. Results can still be affected by removed, login-gated,
geo-blocked, rate-limited, or changed platform content.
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
import traceback
from datetime import datetime, timezone
import urllib.error
import urllib.parse
import urllib.request
import zipfile
from pathlib import Path

from yt_dlp import YoutubeDL
from yt_dlp.networking.impersonate import ImpersonateTarget
from yt_dlp.utils import download_range_func

import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "ytdlp/src/main/python"))
import provider_adapters
import ytdlp_runner

# Desktop Chrome UA: TikTok's web extractor expects desktop browser headers.
# Do not use Android/WebView UA strings for TikTok; they can produce status code 0.
BROWSER_UA = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
)

# Canonical fixtures selected from yt-dlp's supported extractor URL forms.
# Facebook: watch/?v= is the native video URL, not a redirect/share wrapper.
# Instagram: this reel was observed downloading successfully in authenticated Run #172.
# TikTok: canonical @user/video/<id> form (also used in yt-dlp's extractor tests).
# X: canonical x.com/<user>/status/<id>, previously verified by a real media download.
CASES = [
    ("Facebook", "watch-video", "https://www.facebook.com/watch/?v=647537299265662"),
    ("Instagram", "public-reel", "https://www.instagram.com/reel/Chunk8-jurw/"),
    ("TikTok", "canonical-video", "https://www.tiktok.com/@leenabhushan/video/6748451240264420610"),
    ("Twitter/X", "canonical-post", "https://x.com/SpaceX/status/2082186658162626898"),
]


def headers_for(url):
    parsed = urllib.parse.urlparse(url)
    # Leave User-Agent unset so yt-dlp supplies its own desktop default.
    # In particular, do not override TikTok with an Android/WebView UA.
    return {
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


class DiagnosticLogger:
    """Buffer bounded, sanitized yt-dlp diagnostics without printing to CI logs."""
    MAX_LINES = 50
    MAX_LINE_CHARS = 1000

    def __init__(self):
        self.lines = []

    def _add(self, message):
        self.lines.append(sanitize_diagnostic_text(str(message))[:self.MAX_LINE_CHARS])
        del self.lines[:-self.MAX_LINES]

    def debug(self, message):
        self._add(message)

    def warning(self, message):
        self._add(message)

    def error(self, message):
        self._add(message)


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
    "login required", "login to continue", "log in to continue",
    "sign in to continue", "authentication required", "cookies are missing",
    "cookie has expired", "invalid cookie", "checkpoint", "challenge",
    "captcha", "verify you are human", "confirm you are not a bot",
    "http error 401", "http error 403", "http error 429",
    "forbidden", "private video", "account is suspended",
)
DEPENDENCY_FAILURE_HINTS = (
    "impersonate target", "curl_cffi", "curl-cffi",
    "no supported impersonation", "request handler",
)
URL_FAILURE_HINTS = (
    "unsupported url", "no suitable extractor", "unable to extract",
    "invalid url", "unsupported webpage url",
)


def classify_failure(exc):
    message = safe_error(exc).lower()
    if any(hint in message for hint in ("your ip address is blocked", "ip address is blocked", "captcha", "challenge")):
        return "PLATFORM_IP_BLOCK_OR_CAPTCHA"
    if any(hint in message for hint in DEPENDENCY_FAILURE_HINTS):
        return "DEPENDENCY_MISSING_OR_UNAVAILABLE"
    if any(hint in message for hint in URL_FAILURE_HINTS):
        return "UNSUPPORTED_OR_INVALID_URL"
    if any(hint in message for hint in AUTH_FAILURE_HINTS):
        return "AUTH_REQUIRED_OR_SESSION_REJECTED"
    if "video not available" in message or "status code 0" in message:
        return "MEDIA_UNAVAILABLE_OR_PLATFORM_RESPONSE"
    return "EXTRACTOR_OR_PLATFORM_ERROR"


def impersonation_for(provider):
    # CI discovers the newest installed Chrome target from yt-dlp's own list.
    # Never assume chrome-99 or a generic alias exists on the runner.
    if provider in ("Facebook", "Instagram", "TikTok"):
        return os.environ.get("ZYRO_IMPERSONATE_TARGET") or None
    return None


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
    return sanitize_diagnostic_text(message)[:1200]


SAFE_RESPONSE_HEADERS = {"content-type", "x-request-id", "server", "cf-ray", "date"}
TIKTOK_ALLOWED_HEADERS = {
    "x-tt-logid", "x-tt-trace-id", "content-type", "date", "server",
}


def utc_timestamp():
    return datetime.now(timezone.utc).isoformat(timespec="milliseconds").replace("+00:00", "Z")


def sanitize_url(url):
    """Keep only scheme, host, optional port, and path; drop credentials/query/fragment."""
    try:
        parsed = urllib.parse.urlsplit(str(url))
        host = parsed.hostname
        if parsed.scheme not in ("http", "https") or not host:
            return "[URL REDACTED]"
        if ":" in host and not host.startswith("["):
            host = f"[{host}]"
        port = f":{parsed.port}" if parsed.port is not None else ""
        return urllib.parse.urlunsplit((parsed.scheme, host + port, parsed.path, "", ""))[:500]
    except Exception:
        return "[URL REDACTED]"


def sanitize_diagnostic_text(value):
    # Remove terminal/control sequences before redaction and log serialization.
    # Preserve LF for readable multi-line diagnostics; strip CR and all other
    # C0/C1 controls, including ESC, NUL, DEL, and ANSI escape introducers.
    text = re.sub(r"[\x00-\x08\x0b-\x1f\x7f-\x9f]", "", str(value))
    text = re.sub(
        r"(?im)\b(cookie|set-cookie|authorization)\s*:\s*[^\r\n]+",
        r"\1: [REDACTED]", text,
    )
    text = re.sub(
        r"(?i)(cookie|set-cookie|authorization|access_token|auth_token|token|sessionid)(:|=|%3d)\s*[^,;\s]+",
        r"\1\2[REDACTED]", text,
    )
    text = re.sub(r"(?i)\bBearer\s+[^\s]+", "Bearer [REDACTED]", text)

    def strip_query(match):
        raw = match.group(0).rstrip(".,);]")
        suffix = match.group(0)[len(raw):]
        try:
            parsed = urllib.parse.urlsplit(raw)
            return urllib.parse.urlunsplit((parsed.scheme, parsed.netloc, parsed.path, "", "")) + suffix
        except Exception:
            return "[URL REDACTED]"

    return re.sub(r"https?://[^\s<>\"]+", strip_query, text)[:1000]


def safe_response_summary(response, provider=None):
    """Return only status and explicitly allowlisted response headers."""
    if response is None:
        return None
    nested = getattr(response, "response", None)
    status = None
    for candidate in (response, nested):
        if candidate is None:
            continue
        status = next((
            getattr(candidate, attr, None)
            for attr in ("status_code", "status", "code")
            if isinstance(getattr(candidate, attr, None), (str, int, float))
            and not isinstance(getattr(candidate, attr, None), bool)
        ), None)
        if status is not None:
            break
    selected = {}
    headers = getattr(response, "headers", None)
    if headers is None and nested is not None:
        headers = getattr(nested, "headers", None)
    if headers is not None:
        try:
            allowed = TIKTOK_ALLOWED_HEADERS if provider == "TikTok" else SAFE_RESPONSE_HEADERS
            for key, value in headers.items():
                key = str(key).lower()
                if key in allowed or (provider != "TikTok" and key.startswith("x-rate-limit-")):
                    selected[key] = sanitize_diagnostic_text(value)[:200]
        except Exception:
            pass
    return {"status": status, "headers": selected}


def safe_body_preview(value, max_chars=500):
    """Sanitize an already-materialized body/payload without consuming a response stream."""
    if value is None:
        return None

    sensitive_key = re.compile(
        r"(?i)(token|cookie|authorization|session|csrf|password|secret|"
        r"user|author|nickname|unique.?id|sec.?uid|open.?id|email|phone|"
        r"avatar|device.?id|client.?ip)"
    )
    safe_keys = {
        "message", "status_msg", "error", "error_message", "error_code",
        "status_code", "code", "description", "detail", "log_id",
        "trace_id", "status", "success", "reason", "type", "data",
    }

    def safe_payload(item, depth=0):
        if depth > 4:
            return "[NESTED_VALUE_OMITTED]"
        if isinstance(item, dict):
            cleaned = {}
            for key, child in list(item.items())[:40]:
                key_text = str(key)
                normalized = key_text.lower().replace("-", "_")
                if sensitive_key.search(normalized):
                    cleaned[key_text] = "[REDACTED]"
                elif normalized in safe_keys:
                    if normalized == "data" and not isinstance(child, (dict, list, tuple)):
                        continue
                    cleaned[key_text] = safe_payload(child, depth + 1)
            return cleaned
        if isinstance(item, (list, tuple)):
            return [safe_payload(child, depth + 1) for child in item[:10]]
        if isinstance(item, bytes):
            if len(item) > 10000:
                return "[BODY OMITTED: source exceeds 10000 bytes]"
            return item.decode("utf-8", "replace")
        if isinstance(item, str):
            return item if len(item) <= 10000 else "[BODY OMITTED: source exceeds 10000 characters]"
        if isinstance(item, (int, float, bool)) or item is None:
            return item
        return "[VALUE_OMITTED]"

    try:
        if isinstance(value, bytes):
            if len(value) > 10000:
                return "[BODY OMITTED: source exceeds 10000 bytes]"
            value = value.decode("utf-8", "replace")
        if isinstance(value, str):
            if re.search(r"(?is)<(?:!doctype|html|head|body|div|script|meta)\b", value):
                safe_error_phrases = re.compile(
                    r"(?i)your ip address is blocked(?: from accessing this post)?|"
                    r"ip address is blocked|access denied|forbidden|unauthorized|"
                    r"too many requests|rate limit(?: exceeded)?|login required|"
                    r"video unavailable|not available|captcha|challenge"
                )
                matches = safe_error_phrases.findall(value)
                if not matches:
                    return "[HTML BODY OMITTED: no safe generic error phrase]"
                value = " | ".join(matches[:5])
            else:
                try:
                    parsed = json.loads(value)
                except (TypeError, ValueError):
                    parsed = None
                if isinstance(parsed, (dict, list, tuple)):
                    value = parsed
        if isinstance(value, (dict, list, tuple)):
            raw = json.dumps(safe_payload(value), ensure_ascii=False)
        else:
            raw = safe_payload(value)
            if not isinstance(raw, str):
                raw = json.dumps(raw, ensure_ascii=False)
        if len(raw) > 10000:
            return "[BODY OMITTED: sanitized source exceeds 10000 characters]"
    except Exception:
        return "[BODY OMITTED: unavailable]"

    # Redact sensitive key/value patterns in text bodies before truncation.
    raw = re.sub(
        r'''(?i)(["']?(?:access[_-]?token|refresh[_-]?token|token|cookie|set-cookie|authorization|session[_-]?id|csrf[_-]?token|password|secret)["']?\s*[:=]\s*)(?:"[^"]*"|'[^']*'|[^,\s}\]]+)''',
        r'\1"[REDACTED]"',
        raw,
    )
    raw = re.sub(r"(?i)\bBearer\s+[^\s,;]+", "Bearer [REDACTED]", raw)
    raw = re.sub(r"(?i)\beyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+", "[JWT_REDACTED]", raw)
    raw = re.sub(r"(?<![A-Za-z0-9])[A-Za-z0-9_-]{40,}(?![A-Za-z0-9])", "[LONG_SECRET_REDACTED]", raw)
    raw = re.sub(r"(?i)\b[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}\b", "[EMAIL_REDACTED]", raw)
    raw = re.sub(r"(?<!\w)\+?\d[\d .()/-]{7,}\d(?!\w)", "[PHONE_REDACTED]", raw)
    raw = re.sub(r"https?://[^\s<>\"]+", "[URL_REDACTED]", raw)
    return raw[:max_chars - 3] + "..." if len(raw) > max_chars else raw


def exception_path_kind(chain):
    """Differentiate transport failures from extractor-raised platform errors."""
    names = {str(item.get("type", "")).lower() for item in chain}
    network_types = (
        "httperror", "urlerror", "requesterror", "transporterror",
        "proxyerror", "sslerror", "connectionerror", "timeouterror",
    )
    if any(any(token in name for token in network_types) for name in names):
        return "network_level"
    if any("extractorerror" in name for name in names):
        return "extractor_level"
    if any("downloaderror" in name for name in names):
        return "ytdlp_download_level"
    return "other"


class TikTokResponseCapture:
    """Observe response metadata and bytes already read by yt-dlp; never read separately."""
    MAX_CAPTURE_BYTES = 10000

    def __init__(self):
        self.status = None
        self.headers = {}
        self.body = bytearray()
        self.body_capture_enabled = False
        self.read_hook_installed = False

    def attach(self, response):
        summary = safe_response_summary(response, provider="TikTok") or {}
        self.status = summary.get("status")
        self.headers = summary.get("headers", {})
        content_type = self.headers.get("content-type", "").lower()
        self.body = bytearray()
        self.body_capture_enabled = "json" in content_type or "text/html" in content_type
        self.read_hook_installed = False
        if not self.body_capture_enabled:
            return
        original_read = getattr(response, "read", None)
        if not callable(original_read):
            return

        def tracked_read(*args, **kwargs):
            chunk = original_read(*args, **kwargs)
            if isinstance(chunk, (bytes, bytearray)):
                remaining = self.MAX_CAPTURE_BYTES - len(self.body)
                if remaining > 0:
                    self.body.extend(chunk[:remaining])
            return chunk

        try:
            # Instance-level wrapper preserves the original Response type and
            # returns the exact bytes read by yt-dlp; no extra read is issued.
            response.read = tracked_read
            self.read_hook_installed = True
        except Exception:
            self.read_hook_installed = False

    def snapshot(self):
        preview = safe_body_preview(bytes(self.body)) if self.body else None
        return {
            "response_status": self.status,
            "response_headers": dict(self.headers),
            "response_body_preview": preview,
            "body_preview_source": "response_read_observer" if preview else None,
        }


def install_tiktok_response_capture(ydl, capture):
    """Wrap YoutubeDL.urlopen only for TikTok; leave request and response behavior intact."""
    if capture is None:
        return
    original_urlopen = ydl.urlopen

    def observed_urlopen(request):
        try:
            response = original_urlopen(request)
        except Exception as exc:
            error_response = getattr(exc, "response", None)
            if error_response is not None:
                capture.attach(error_response)
            raise
        capture.attach(response)
        return response

    ydl.urlopen = observed_urlopen


def safe_local_value(name, value, provider=None):
    if name == "response":
        return safe_response_summary(value, provider=provider)
    if name == "target":
        return {
            "type": type(value).__name__,
            "module": type(value).__module__,
            "client": getattr(value, "client", None),
            "version": getattr(value, "version", None),
            "os": getattr(value, "os", None),
            "os_version": getattr(value, "os_version", None),
            "value": str(value)[:200] if type(value).__name__ == "ImpersonateTarget" else None,
        }
    if name == "self":
        return {
            "type": type(value).__name__,
            "module": type(value).__module__,
            "handler_name": getattr(value, "RH_NAME", None),
            "supported_targets": [
                {
                    "client": getattr(item, "client", None),
                    "version": getattr(item, "version", None),
                    "os": getattr(item, "os", None),
                    "os_version": getattr(item, "os_version", None),
                }
                for item in (getattr(value, "supported_targets", ()) or ())
            ][:40],
        }
    if name == "url":
        try:
            return sanitize_url(value)[:200]
        except Exception:
            return "[URL REDACTED]"
    if name in ("info", "data") and isinstance(value, dict):
        out = {}
        for key in ("id", "title", "extractor", "extractor_key", "video_id"):
            item = value.get(key)
            if isinstance(item, (str, int, float)) and not isinstance(item, bool):
                out[key] = sanitize_diagnostic_text(item)[:200]
        if isinstance(value.get("formats"), (list, tuple)):
            out["format_count"] = len(value["formats"])
        return out
    if name == "formats" and isinstance(value, (list, tuple)):
        return {"count": len(value)}
    if isinstance(value, str):
        return sanitize_diagnostic_text(value)[:200]
    if isinstance(value, (int, float, bool)) or value is None:
        return value
    return {"type": type(value).__name__}


def exception_diagnostics(exc, provider=None):
    frames = traceback.extract_tb(exc.__traceback__)[-8:]
    tb = exc.__traceback__
    frame_nodes = []
    if provider == "TikTok":
        while tb is not None and len(frame_nodes) < 64:
            frame_nodes.append(tb.tb_frame)
            tb = tb.tb_next
    else:
        while tb is not None and tb.tb_next is not None:
            tb = tb.tb_next
        if tb is not None:
            frame_nodes.append(tb.tb_frame)

    allowed = {"info", "data", "response", "status", "url", "video_id", "formats", "target", "self"}
    if provider == "TikTok":
        allowed.update({"body", "response_body", "response_data", "content", "text"})
    locals_out = {}
    response = None
    body_preview = None
    body_preview_source = None
    # Search the full bounded traceback, not only its final frame: extractors
    # can parse a response in an earlier frame before raising an ExtractorError.
    for frame in frame_nodes:
        local_values = frame.f_locals
        for name in sorted(allowed.intersection(local_values)):
            if frame is frame_nodes[-1]:
                locals_out[name] = safe_local_value(name, local_values[name], provider=provider)
            if name == "response":
                summary = safe_response_summary(local_values[name], provider=provider)
                if summary and (summary.get("status") is not None or summary.get("headers")):
                    response = summary
            if provider == "TikTok" and name == "status" and response is None:
                status_value = local_values[name]
                if isinstance(status_value, (str, int, float)) and not isinstance(status_value, bool):
                    response = {"status": status_value, "headers": {}}
            if provider == "TikTok" and body_preview is None and name in (
                "body", "data", "response_body", "response_data", "content", "text"
            ):
                candidate = local_values[name]
                if isinstance(candidate, (str, bytes, dict, list, tuple)):
                    body_preview = safe_body_preview(candidate)
                    body_preview_source = "extractor_local_payload"

    # Walk wrapped exceptions without recording messages, request bodies,
    # credentials, or arbitrary object representations.
    chain, seen = [], set()
    current = exc
    while current is not None and id(current) not in seen and len(chain) < 8:
        seen.add(id(current))
        entry = {"type": type(current).__name__, "module": type(current).__module__}
        summary = safe_response_summary(current, provider=provider)
        if summary and (summary.get("status") is not None or summary.get("headers")):
            entry["response_status"] = summary.get("status")
            entry["response_headers"] = summary.get("headers", {})
            if response is None:
                response = summary
        chain.append(entry)
        current = (
            getattr(current, "cause", None)
            or getattr(current, "__cause__", None)
            or getattr(current, "__context__", None)
        )

    result = {
        "frames": [{"file": Path(x.filename).name, "line": x.lineno, "func": x.name} for x in frames],
        "locals": locals_out,
        "exception_chain": chain,
    }
    if provider == "TikTok":
        result["exception_path"] = exception_path_kind(chain)
    if response is not None:
        result["response_status"] = response.get("status")
        result["response_headers"] = response.get("headers", {})
    if body_preview is not None:
        result["response_body_preview"] = body_preview
        result["body_preview_source"] = body_preview_source
    return result


def is_auth_or_access_block(exc):
    message = safe_error(exc).lower()
    return any(hint in message for hint in AUTH_FAILURE_HINTS)


def valid_image_file(path):
    try:
        header = path.read_bytes()[:16]
    except OSError:
        return False
    return (
        header.startswith(b"\xff\xd8\xff")
        or header.startswith(b"\x89PNG\r\n\x1a\n")
        or header.startswith((b"GIF87a", b"GIF89a"))
        or (header.startswith(b"RIFF") and header[8:12] == b"WEBP")
        or header.startswith(b"\x00\x00\x00")  # ISO-BMFF/HEIF family
    )


def extract_metadata(provider, url, headers, force_legacy=False, cookiefile=None,
                     diagnostic_lines=None, response_capture=None):
    def extract(legacy=False):
        logger = DiagnosticLogger()
        options = {
            "quiet": True,
            "no_warnings": True,
            "logger": logger,
            "verbose": True,
            "noplaylist": True,
            "http_headers": headers,
            "socket_timeout": 20,
            "retries": 1,
            "fragment_retries": 1,
        }
        impersonate = impersonation_for(provider)
        if impersonate:
            # YoutubeDL's Python API expects an ImpersonateTarget instance.
            # The CLI parses strings before constructing YoutubeDL; this script
            # calls the API directly, so perform that conversion explicitly.
            options["impersonate"] = ImpersonateTarget.from_str(impersonate)
        if cookiefile:
            options["cookiefile"] = cookiefile
        if provider == "Twitter/X":
            options["extractor_args"] = {"twitter": {"api": ["syndication"]}}
        try:
            with YoutubeDL(options) as ydl:
                if provider == "TikTok":
                    install_tiktok_response_capture(ydl, response_capture)
                return ydl.extract_info(url, download=False)
        finally:
            if diagnostic_lines is not None:
                diagnostic_lines.extend(logger.lines[-DiagnosticLogger.MAX_LINES:])

    if force_legacy:
        if provider != "Twitter/X":
            raise RuntimeError("The legacy extractor profile is only supported for Twitter/X")
        legacy = extract(True)
        if isinstance(legacy, dict) and playable_formats(legacy):
            return legacy, True, False
        raise RuntimeError("The forced Twitter/X legacy profile returned no playable media")

    # Primary yt-dlp extraction first; anonymous adapter fallbacks are used only
    # when public extraction is blocked and never require a manual cookie file.
    try:
        primary = extract(False)
        if isinstance(primary, dict) and playable_formats(primary):
            return primary, provider == "Twitter/X", False
    except Exception:
        primary = None
    if provider in ("TikTok", "Twitter/X"):
        fallback = ytdlp_runner._provider_fallback_info(url, cookiefile)
        if isinstance(fallback, dict) and playable_formats(fallback):
            return fallback, False, True
    if primary is not None:
        return primary, False, False
    adapter_diagnostics = provider_adapters.last_provider_diagnostics()
    raise RuntimeError("Primary extractor and anonymous provider fallback returned no playable media; "
                       + json.dumps(adapter_diagnostics, sort_keys=True))


def run_case(provider, route, url, cookiefile=None):
    started = time.time()
    attempt_started_utc = utc_timestamp()
    resolved_url = resolve_public_share_url(provider, url)
    record = {
        "provider": provider,
        "route": route,
        "attempt_started_utc": attempt_started_utc,
        "test_url": sanitize_url(url),
        "url": sanitize_url(url),
        "resolved_url": sanitize_url(resolved_url),
        "impersonation_target": impersonation_for(provider),
        "metadata": "NOT_RUN",
        "download": "NOT_RUN",
    }
    if provider == "Twitter/X":
        record["request_diagnostics"] = {
            "extractor_args": {"twitter": {"api": ["syndication"]}},
            "impersonation_target": impersonation_for(provider),
        }
    elif provider == "TikTok":
        record["request_diagnostics"] = {
            "response_status": None,
            "response_headers": {},
            "response_body_preview": None,
            "exception_path": None,
        }
    diagnostic_lines = []
    download_logger = None
    response_capture = TikTokResponseCapture() if provider == "TikTok" else None
    case_dir = Path(tempfile.mkdtemp(prefix="zyro-smoke-"))
    try:
        headers = headers_for(resolved_url)
        force_legacy = route == "x-legacy-profile"
        info, used_legacy, used_adapter = extract_metadata(
            provider, resolved_url, headers, force_legacy=force_legacy,
            cookiefile=cookiefile, diagnostic_lines=diagnostic_lines,
            response_capture=response_capture,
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
            if provider == "Instagram":
                record["metadata"] = "SKIP_PHOTO_ONLY_OR_NO_MEDIA_METADATA"
                record["download"] = "SKIPPED"
                record["failure_class"] = "INSTAGRAM_PHOTO_ONLY_OR_NO_MEDIA"
                record["skip_reason"] = (
                    "Instagram returned no video/audio formats or downloadable thumbnail; "
                    "this fixture may be a photo-only post or the provider withheld media metadata."
                )
                return record
            raise RuntimeError(
                "No downloadable audio/video formats or image thumbnail were returned"
            )
        record["metadata"] = "PASS"
        record["title"] = (info.get("title") or "")[:160]
        record["format_count"] = len(formats)
        record["video_format_count"] = len(video_formats)
        record["audio_format_count"] = len(audio_formats)
        record["image_available"] = bool(thumbnails)
        record["extractor_profile"] = "provider_adapter" if used_adapter else "twitter_syndication" if used_legacy else "default"

        download_logger = DiagnosticLogger()
        download_opts = {
            "quiet": True,
            "no_warnings": True,
            "logger": download_logger,
            "verbose": True,
            "noplaylist": True,
            "http_headers": headers,
            "socket_timeout": 20,
            "retries": 1,
            "fragment_retries": 1,
            "outtmpl": str(case_dir / "%(id)s.%(ext)s"),
            "overwrites": True,
        }
        impersonate = impersonation_for(provider)
        if impersonate:
            download_opts["impersonate"] = ImpersonateTarget.from_str(impersonate)
        if cookiefile:
            download_opts["cookiefile"] = cookiefile
        if provider == "Twitter/X":
            download_opts["extractor_args"] = {"twitter": {"api": ["syndication"]}}

        if formats:
            download_opts.update({
                "format": "bestvideo[height<=720]+bestaudio/best[height<=720]/best",
                "download_ranges": download_range_func(None, [(0, 8)]),
                "max_filesize": 20 * 1024 * 1024,
            })
            with YoutubeDL(download_opts) as ydl:
                if provider == "TikTok":
                    install_tiktok_response_capture(ydl, response_capture)
                if used_adapter:
                    ydl.process_ie_result(info, download=True)
                else:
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
                if provider == "TikTok":
                    install_tiktok_response_capture(ydl, response_capture)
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
        record["failure_class"] = classify_failure(exc)
        details = exception_diagnostics(exc, provider=provider)
        exception_types = {
            str(item.get("type", "")).lower()
            for item in (details.get("exception_chain") or [])
            if isinstance(item, dict)
        }
        environment_evidence = " ".join([
            str(record.get("error", "")),
            " ".join(diagnostic_lines),
            json.dumps(details, sort_keys=True),
        ]).lower()
        if "impersonateerror" in exception_types or "impersonateerror" in environment_evidence:
            record["failure_class"] = "ENVIRONMENT_BLOCK"
            record["environment_reason"] = "IMPERSONATION_UNAVAILABLE"
        elif any(marker in environment_evidence for marker in (
            "your ip address is blocked", "ip address is blocked", "captcha",
            "challenge", "verify you are human", "confirm you are not a bot",
        )):
            record["failure_class"] = "PLATFORM_IP_BLOCK_OR_CAPTCHA"
            record["environment_reason"] = "IP_BLOCK_OR_CAPTCHA"
        if provider == "TikTok" and response_capture is not None:
            captured = response_capture.snapshot()
            if captured.get("response_status") is not None:
                details["response_status"] = captured["response_status"]
            if captured.get("response_headers"):
                details["response_headers"] = captured["response_headers"]
            if captured.get("response_body_preview") is not None:
                details["response_body_preview"] = captured["response_body_preview"]
                details["body_preview_source"] = captured["body_preview_source"]
        record["exception_diagnostics"] = details
        if download_logger is not None:
            diagnostic_lines.extend(download_logger.lines[-DiagnosticLogger.MAX_LINES:])
        if diagnostic_lines:
            record["yt_dlp_log_tail"] = diagnostic_lines[-DiagnosticLogger.MAX_LINES:]
        if provider in ("Twitter/X", "TikTok"):
            record["request_diagnostics"]["response_status"] = details.get("response_status")
            record["request_diagnostics"]["response_headers"] = details.get("response_headers", {})
        if provider == "TikTok":
            record["request_diagnostics"]["response_body_preview"] = details.get("response_body_preview")
            record["request_diagnostics"]["exception_path"] = details.get("exception_path")
            if details.get("body_preview_source"):
                record["request_diagnostics"]["body_preview_source"] = details["body_preview_source"]
            challenge_evidence = " ".join([
                str(record.get("error", "")),
                str(details.get("response_body_preview", "")),
                " ".join(diagnostic_lines),
            ]).lower()
            if any(marker in challenge_evidence for marker in (
                    "your ip address is blocked", "ip address is blocked", "captcha", "challenge")):
                record["failure_class"] = "PLATFORM_IP_BLOCK_OR_CAPTCHA"
        if record["failure_class"] == "AUTH_REQUIRED_OR_SESSION_REJECTED":
            record["auth_status"] = (
                "COOKIE_REJECTED_EXPIRED_OR_CHALLENGED" if cookiefile
                else "LOGIN_OR_PLATFORM_GATE_WITHOUT_COOKIES"
            )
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
            cookie_bytes = first.rstrip(b"\r\n") + b"\n" + second.lstrip(b"\r\n")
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
    required = sum(
        item.get("download") != "SKIPPED" for item in results
    )
    provider_summary = {}
    for provider in sorted({item["provider"] for item in results}):
        provider_results = [item for item in results if item["provider"] == provider]
        provider_passed = sum(
            item["metadata"] == "PASS" and item["download"] == "PASS"
            for item in provider_results
        )
        provider_skipped = sum(
            item.get("download") == "SKIPPED" for item in provider_results
        )
        provider_summary[provider] = {
            "passed": provider_passed,
            "total": len(provider_results),
            "required": len(provider_results) - provider_skipped,
            "skipped": provider_skipped,
            "complete": provider_passed == len(provider_results) - provider_skipped,
        }
    report = {
        "generated_at_utc": utc_timestamp(),
        "yt_dlp_version": version,
        "environment": (
            "GitHub-hosted Linux runner; " +
            ("authorized Netscape cookies configured" if cookie_file else "public links; no cookies") +
            "; curl_cffi Chrome impersonation for Facebook/Instagram/TikTok; short media segments"
        ),
        "results": results,
        "provider_summary": provider_summary,
        "passed": passed,
        "total": len(results),
        "required_routes": required,
        "skipped_routes": len(results) - required,
        "all_routes_passed": passed == required,
        "cookies_configured": bool(cookie_file),
        "gate_mode": "AUTHENTICATED_REQUIRED" if cookie_file else "PUBLIC_ADVISORY",
    }
    Path("platform-smoke-results.json").write_text(
        json.dumps(report, indent=2), encoding="utf-8"
    )
    for item in results:
        print(
            f"[{item['provider']} / {item['route']}] "
            f"metadata={item['metadata']} download={item['download']} "
            f"failure_class={item.get('failure_class', 'NONE')} "
            f"elapsed={item['elapsed_seconds']}s"
        )
        if item.get("error"):
            print("  " + item["error"])
    print(
        f"Live public route smoke tests: {report['passed']}/{report['required_routes']} required passed "
        f"({report['skipped_routes']} explicitly skipped)"
    )
    for provider, summary in provider_summary.items():
        print(
            f"  {provider}: {summary['passed']}/{summary['total']} "
            f"{'PASS' if summary['complete'] else 'BLOCKED/FAIL'}"
        )
    if args.enforce and not report["all_routes_passed"]:
        failed = [item for item in results if item.get("download") != "SKIPPED" and not (
            item["metadata"] == "PASS" and item["download"] == "PASS"
        )]
        if cookie_file:
            auth_rejected = any(
                item.get("auth_status") == "COOKIE_REJECTED_EXPIRED_OR_CHALLENGED"
                for item in failed
            )
            dependency_failed = any(
                item.get("failure_class") == "DEPENDENCY_MISSING_OR_UNAVAILABLE"
                for item in failed
            )
            url_failed = any(
                item.get("failure_class") == "UNSUPPORTED_OR_INVALID_URL"
                for item in failed
            )
            if auth_rejected:
                raise SystemExit(
                    "Authenticated smoke gate failed: a provider explicitly required "
                    "login or rejected the session. Refresh ZYRO_PLATFORM_COOKIES_PART_1/"
                    "ZYRO_PLATFORM_COOKIES_PART_2 (or ZYRO_PLATFORM_COOKIES_B64); "
                    "cookie values and names were not logged."
                )
            if dependency_failed or url_failed:
                reasons = []
                if dependency_failed:
                    reasons.append("missing impersonation/dependency support")
                if url_failed:
                    reasons.append("unsupported/invalid test URL")
                raise SystemExit(
                    "Authenticated smoke gate failed due to test infrastructure: "
                    + " and ".join(reasons)
                    + ". This is not evidence that cookies expired; fix the dependency "
                    "or fixture URL. Cookie values and names were not logged."
                )
            raise SystemExit(
                "Authenticated smoke gate failed: configured route extraction/download "
                "failed for an extractor or platform response reason. See route failure_class; "
                "do not refresh cookies unless auth_status explicitly reports rejection."
            )
        # Without credentials this is only a public-link diagnostic. Public
        # links can be login-gated, challenged, geo/rate limited, removed, or
        # changed; do not block the APK build on those external conditions.
        print(
            "WARNING: public smoke results are advisory because no cookie secret "
            "is configured. Authenticated release verification remains required."
        )


if __name__ == "__main__":
    main()
