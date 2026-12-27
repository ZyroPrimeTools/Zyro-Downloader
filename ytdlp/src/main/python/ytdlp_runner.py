"""
Zyro Downloader embedded yt-dlp runner (Chaquopy / Python 3.14).
"""
import importlib.metadata
import json
import os
import re
import html as html_lib
import platform
import shutil
import shlex
import subprocess
import traceback
from html.parser import HTMLParser
from urllib.parse import urljoin, urlparse
import yt_dlp

DEFAULT_IMPERSONATE_TARGET = "chrome-152"
_CURL_PREFERENCE_INSTALLED = False
_LAST_ERROR_DIAGNOSTICS = {}
_LAST_FALLBACK_ATTEMPTS = []
_ANDROID_FFMPEGKIT = None
_ANDROID_FFMPEGKIT_RETURNCODE = None
_ANDROID_FFMPEGKIT_MERGER_INSTALLED = False
_ANDROID_FFMPEGKIT_ERROR = ""


def _ffmpegkit_merge_run(self, info):
    """Run yt-dlp's DASH merge through the app's FFmpegKit Java API."""
    files = list(info.get("__files_to_merge") or [])
    formats = list(info.get("requested_formats") or [])
    filename = info.get("filepath") or ""
    if len(files) < 2 or not filename or not formats:
        raise RuntimeError("FFmpegKit merge received incomplete DASH inputs")
    root, ext = os.path.splitext(filename)
    temp_filename = root + ".temp" + (ext or ".mp4")
    if os.path.exists(temp_filename):
        os.remove(temp_filename)
    args = ["-y"]
    for path in files:
        args.extend(["-i", str(path)])
    maps = []
    for index, fmt in enumerate(formats):
        if fmt.get("acodec") != "none":
            maps.extend(["-map", str(index) + ":a:0"])
        if fmt.get("vcodec") != "none":
            maps.extend(["-map", str(index) + ":v:0"])
    if not maps:
        raise RuntimeError("FFmpegKit merge found no audio/video streams")
    args.extend(maps)
    args.extend(["-c", "copy", "-movflags", "+faststart", temp_filename])
    command = " ".join(shlex.quote(str(arg)) for arg in args)
    session = _ANDROID_FFMPEGKIT.execute(command)
    if session is None or not _ANDROID_FFMPEGKIT_RETURNCODE.isSuccess(session.getReturnCode()):
        if os.path.exists(temp_filename):
            os.remove(temp_filename)
        fallback = ["-y"]
        for path in files:
            fallback.extend(["-i", str(path)])
        fallback.extend(maps)
        fallback.extend([
            "-c:v", "libx264", "-preset", "ultrafast", "-crf", "23",
            "-c:a", "aac", "-b:a", "192k", "-movflags", "+faststart",
            temp_filename,
        ])
        fallback_command = " ".join(shlex.quote(str(arg)) for arg in fallback)
        session = _ANDROID_FFMPEGKIT.execute(fallback_command)
        if session is None or not _ANDROID_FFMPEGKIT_RETURNCODE.isSuccess(session.getReturnCode()):
            detail = "" if session is None else str(session.getOutput() or "")[-600:]
            if os.path.exists(temp_filename):
                os.remove(temp_filename)
            raise RuntimeError("FFmpegKit MP4 merge/transcode failed: " + detail)
    if not os.path.isfile(temp_filename) or os.path.getsize(temp_filename) <= 0:
        raise RuntimeError("FFmpegKit produced an empty DASH MP4")
    os.replace(temp_filename, filename)
    return files, info


def _install_android_ffmpegkit_merger():
    """Replace yt-dlp's CLI merger on Android; keep stock behavior in host CI."""
    global _ANDROID_FFMPEGKIT, _ANDROID_FFMPEGKIT_RETURNCODE
    global _ANDROID_FFMPEGKIT_MERGER_INSTALLED, _ANDROID_FFMPEGKIT_ERROR
    if _ANDROID_FFMPEGKIT_MERGER_INSTALLED:
        return True
    try:
        from java import jclass
        from yt_dlp.postprocessor.ffmpeg import FFmpegMergerPP
        _ANDROID_FFMPEGKIT = jclass("com.arthenica.ffmpegkit.FFmpegKit")
        _ANDROID_FFMPEGKIT_RETURNCODE = jclass("com.arthenica.ffmpegkit.ReturnCode")
        FFmpegMergerPP.run = _ffmpegkit_merge_run
        _ANDROID_FFMPEGKIT_MERGER_INSTALLED = True
        _ANDROID_FFMPEGKIT_ERROR = ""
        return True
    except Exception as error:
        _ANDROID_FFMPEGKIT_ERROR = type(error).__name__ + ": " + str(error)[:200]
        return False


_install_android_ffmpegkit_merger()


DESKTOP_CHROME_UA = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/152.0.0.0 Safari/537.36"
)


def to_impersonate_target(value):
    """Normalize to the object required by yt-dlp 2026.12.x."""
    try:
        from yt_dlp.networking.impersonate import ImpersonateTarget
    except Exception:
        return None
    if isinstance(value, (list, tuple)):
        value = value[0] if value else None
    if isinstance(value, ImpersonateTarget):
        return value
    candidates = [value.strip().lower()] if isinstance(value, str) and value.strip() else []
    candidates.extend((DEFAULT_IMPERSONATE_TARGET, "chrome"))
    for candidate in candidates:
        try:
            target = ImpersonateTarget.from_str(candidate)
            if isinstance(target, ImpersonateTarget):
                return target
        except Exception:
            pass
    return None


def normalize_ytdlp_options(options):
    """Validate bridge option containers and normalize impersonation."""
    opts = dict(options or {})
    for key in ("http_headers", "extractor_args", "js_runtimes"):
        value = opts.get(key)
        if value is not None and not isinstance(value, dict):
            raise TypeError(key + " must be a dict")
    if isinstance(opts.get("http_headers"), dict):
        opts["http_headers"] = {str(k): str(v) for k, v in opts["http_headers"].items()
                                if k is not None and v is not None}
    if isinstance(opts.get("extractor_args"), dict):
        normalized = {}
        for namespace, values in opts["extractor_args"].items():
            if not isinstance(values, dict):
                raise TypeError("extractor_args namespace must be a dict")
            normalized[str(namespace)] = {
                str(key): (list(value) if isinstance(value, (list, tuple, set)) else [str(value)])
                for key, value in values.items()
            }
        opts["extractor_args"] = normalized
    # Prefer the exact Android-private qjs path; PATH lookup alone is not reliable
    # across Chaquopy subprocess environments.
    qjs_path = os.environ.get("ZYRO_QJS_PATH") or shutil.which("qjs")
    if qjs_path and os.path.isfile(qjs_path) and os.access(qjs_path, os.X_OK):
        opts["js_runtimes"] = {"quickjs": {"path": qjs_path}}
    elif "js_runtimes" not in opts:
        runtime_path = shutil.which("deno")
        runtime_name = "deno"
        if not runtime_path:
            runtime_path = shutil.which("node")
            runtime_name = "node"
        if runtime_path:
            opts["js_runtimes"] = {runtime_name: {"path": runtime_path}}
    if isinstance(opts.get("js_runtimes"), dict):
        normalized_js = {}
        for name, config in opts["js_runtimes"].items():
            if isinstance(config, str):
                normalized_js[str(name)] = {"path": config}
            elif isinstance(config, dict):
                normalized_js[str(name)] = dict(config)
            else:
                raise TypeError("js_runtimes entry must be a dict or executable path")
        opts["js_runtimes"] = normalized_js
    if opts.get("impersonate") not in (None, False, ""):
        opts["impersonate"] = to_impersonate_target(opts["impersonate"])
    # Zyro exposes manual Retry in the queue; never let yt-dlp spin in an
    # invisible automatic retry loop after a provider failure.
    opts["retries"] = 0
    opts["fragment_retries"] = 0
    opts["extractor_retries"] = 0
    return opts


def _install_curl_cffi_preference():
    """Prefer CurlCFFIRH whenever a request explicitly carries an impersonation target."""
    global _CURL_PREFERENCE_INSTALLED
    if _CURL_PREFERENCE_INSTALLED:
        return True
    try:
        from yt_dlp.networking.common import _RH_PREFERENCES
        from yt_dlp.networking._curlcffi import CurlCFFIRH
        def prefer_zyro_curl(handler, request):
            extensions = getattr(request, "extensions", {}) or {}
            if isinstance(handler, CurlCFFIRH) and extensions.get("impersonate") is not None:
                return 1000
            return 0
        _RH_PREFERENCES.add(prefer_zyro_curl)
        _CURL_PREFERENCE_INSTALLED = True
        return True
    except Exception:
        return False


def _select_request_handler(url, options):
    """Return the first handler that validates for the exact impersonated request."""
    from yt_dlp.networking import Request
    opts = normalize_ytdlp_options(options)
    _install_curl_cffi_preference()
    with yt_dlp.YoutubeDL(opts) as ydl:
        request = Request(
            str(url),
            headers=opts.get("http_headers") or {},
            extensions={"impersonate": opts.get("impersonate")},
        )
        for handler in ydl._request_director._get_handlers(request):
            try:
                handler.validate(request)
                return handler.RH_NAME
            except Exception:
                continue
    return "unavailable"


def _youtube_dl(options):
    """Single construction boundary: normalized options and curl preference precede every instance."""
    _install_curl_cffi_preference()
    return yt_dlp.YoutubeDL(normalize_ytdlp_options(options))


def _sanitize_exception_message(value):
    """Redact credentials, complete cookie headers, and URL-bearing error text."""
    message = str(value or "")
    message = re.sub(
        r"(?im)^\s*(?:cookie2?|set-cookie|authorization|proxy-authorization|x-[a-z0-9-]*(?:token|key|auth)[a-z0-9-]*)\s*:\s*[^\r\n]*",
        "[REDACTED_HEADER]", message,
    )
    message = re.sub(r"(?i)\bBearer\s+[A-Za-z0-9._~+/=-]+", "Bearer [REDACTED]", message)
    message = re.sub(
        r"(?i)(cookie2?|set-cookie|authorization|proxy-authorization|access[_-]?token|refresh[_-]?token|id[_-]?token|csrf|signature|sig|api[_-]?key|session(?:id)?|password)(\s*[:=]\s*)[^\s,;]+",
        r"\1\2[REDACTED]", message,
    )
    # Failure URLs may carry signed query strings and fragments. The report has
    # a separate sanitized host/path field, so redact complete URLs here.
    message = re.sub(r"https?://[^\s\"'<>]+", "[URL_REDACTED]", message, flags=re.I)
    return message[:500]


def _capture_python_exception(exc, stage, url=""):
    """Keep structural Python frames and a redacted exception message for local diagnostics."""
    global _LAST_ERROR_DIAGNOSTICS
    frames = []
    for frame in traceback.extract_tb(exc.__traceback__):
        frames.append({
            "file": frame.filename.rsplit("/", 1)[-1].replace("\\", "/").rsplit("/", 1)[-1],
            "line": int(frame.lineno),
            "func": frame.name,
            "exception_type": type(exc).__name__,
        })
    host = (urlparse(str(url)).hostname or "").lower() if url else ""
    provider = next((name for name, domains in {
        "TikTok": ("tiktok.com",), "Instagram": ("instagram.com",),
        "Facebook": ("facebook.com", "fb.watch"), "Snapchat": ("snapchat.com",),
        "X": ("x.com", "twitter.com"), "Threads": ("threads.net", "threads.com"),
        "YouTube": ("youtube.com", "youtu.be", "youtube-nocookie.com"),
    }.items() if any(host == domain or host.endswith("." + domain) for domain in domains)), "unknown")
    message = str(exc or "")
    status_match = re.search(r"(?i)(?:HTTP\s*(?:Error|status)?\s*[:=]?\s*|status\s+code\s+)(4\d\d|5\d\d)", message)
    status = int(status_match.group(1)) if status_match else None
    failure = ("AUTH_REQUIRED_OR_SESSION_REJECTED" if provider == "X" and status == 403
               else _sanitize_exception_message(exc))
    _LAST_ERROR_DIAGNOSTICS = {
        "extraction_stage": str(stage),
        "download_stage": str(stage) if "download" in str(stage) else "",
        "direct_vs_ytdlp": "direct" if "direct" in str(stage) else ("ytdlp" if "download" in str(stage) else "metadata"),
        "provider_name": provider,
        "provider_http_status": status,
        "http_status": status,
        "exception_type": type(exc).__name__,
        "message": failure,
        "requested_request_handler": "curl_cffi",
        "actual_request_handler": "unavailable",
        "js_runtime_status": "available" if any(shutil.which(x) for x in ("qjs", "deno", "node")) else "unavailable",
        "final_failure_reason": failure,
        "python_traceback_frames": frames[-40:],
        "fallback_attempts": list(_LAST_FALLBACK_ATTEMPTS),
        "outcome": "failed",
    }
    return _LAST_ERROR_DIAGNOSTICS


def last_error_traceback():
    """Compact sanitized Python traceback text for Chaquopy; excludes source lines and locals."""
    data = _LAST_ERROR_DIAGNOSTICS or {}
    lines = ["Python traceback (sanitized):"]
    for frame in data.get("python_traceback_frames", []):
        lines.append('  File "' + frame.get("file", "unknown") + '", line '
                     + str(frame.get("line", 0)) + ", in " + frame.get("func", "unknown"))
    if data.get("final_failure_reason"):
        lines.append(data.get("final_failure_reason"))
    return "\n".join(lines)


def last_error_diagnostics_json():
    return json.dumps(_LAST_ERROR_DIAGNOSTICS, sort_keys=True)



def runtime_diagnostics():
    """Return safe, non-secret runtime/package/impersonation diagnostics."""
    _install_android_ffmpegkit_merger()
    result = {
        "ffmpeg_merge_backend": "ffmpegkit" if _ANDROID_FFMPEGKIT_MERGER_INSTALLED else "yt-dlp-cli",
        "ffmpeg_merge_backend_error": _ANDROID_FFMPEGKIT_ERROR,
        "python_version": platform.python_version(),
        "js_runtime": "unavailable",
        "yt_dlp_version": "",
        "curl_cffi_available": False,
        "curl_cffi_native_loaded": False,
        "curl_cffi_version": "",
        "curl_cffi_error": "",
        "impersonate_api_available": False,
        "impersonate_target_checks": {},
        "curl_cffi_handler_registered": False,
        "requested_request_handler": "curl_cffi",
        "actual_request_handler": "unavailable",
        "active_request_handler": "unavailable",
    }
    # yt-dlp EJS expects an executable runtime (qjs/deno/node), not merely
    # the unrelated Python quickjs module.
    configured_qjs = os.environ.get("ZYRO_QJS_PATH") or shutil.which("qjs")
    runtime_paths = {
        "quickjs": configured_qjs if configured_qjs and os.path.isfile(configured_qjs) else "",
        "deno": shutil.which("deno"),
        "node": shutil.which("node"),
    }
    result["js_runtime"] = next((name for name, path in runtime_paths.items() if path), "unavailable")
    result["js_runtime_path"] = next((path for path in runtime_paths.values() if path), "")
    try:
        result["yt_dlp_ejs_version"] = importlib.metadata.version("yt-dlp-ejs")
    except Exception:
        result["yt_dlp_ejs_version"] = "unavailable"

    try:
        from yt_dlp.version import __version__ as ytdlp_version
        result["yt_dlp_version"] = ytdlp_version
    except Exception as exc:
        result["yt_dlp_version"] = "unavailable: " + type(exc).__name__

    try:
        import curl_cffi
        from curl_cffi import requests as curl_requests  # forces _wrapper.abi3.so native load
        result["curl_cffi_available"] = True
        result["curl_cffi_native_loaded"] = True
        result["curl_cffi_version"] = (
            getattr(curl_cffi, "__version__", "") or
            importlib.metadata.version("curl_cffi")
        )
    except Exception as exc:
        result["curl_cffi_error"] = type(exc).__name__ + ": " + str(exc)[:240]

    try:
        from yt_dlp.networking.impersonate import ImpersonateTarget
        from yt_dlp.networking.common import _REQUEST_HANDLERS
        from yt_dlp.networking._curlcffi import CurlCFFIRH
        result["impersonate_api_available"] = True
        result["curl_cffi_handler_registered"] = (
            CurlCFFIRH.RH_NAME == "curl_cffi"
            and any(handler is CurlCFFIRH for handler in _REQUEST_HANDLERS.values())
        )
        if result["curl_cffi_available"] and result["curl_cffi_native_loaded"] and result["curl_cffi_handler_registered"]:
            try:
                probe_url = "https://www.instagram.com/"
                probe_options = {
                    "quiet": True, "no_warnings": True,
                    "http_headers": {"User-Agent": DESKTOP_CHROME_UA},
                    "impersonate": ImpersonateTarget.from_str(DEFAULT_IMPERSONATE_TARGET),
                }
                _install_curl_cffi_preference()
                result["actual_request_handler"] = _select_request_handler(probe_url, probe_options)
            except Exception as handler_error:
                result["handler_selection_error"] = type(handler_error).__name__
        result["active_request_handler"] = result["actual_request_handler"]
        for target in ("chrome-152", "chrome", "chrome-150", "safari"):
            try:
                parsed = ImpersonateTarget.from_str(target)
                supported = any(
                    parsed in supported_target
                    for supported_target in CurlCFFIRH._SUPPORTED_IMPERSONATE_TARGET_MAP
                )
                result["impersonate_target_checks"][target] = (
                    "supported" if parsed is not None and supported else "unsupported"
                )
            except Exception as exc:
                result["impersonate_target_checks"][target] = (
                    "unavailable: " + type(exc).__name__
                )
    except Exception as exc:
        result["impersonate_error"] = type(exc).__name__ + ": " + str(exc)[:240]
    binary_paths = {
        "qjs": runtime_paths.get("quickjs") or "",
        "ffmpeg": shutil.which("ffmpeg") or "",
        "ffprobe": shutil.which("ffprobe") or "",
        "aria2c": shutil.which("aria2c") or "",
    }
    curl_ok = bool(result.get("curl_cffi_available") and result.get("curl_cffi_native_loaded")
                   and result.get("curl_cffi_handler_registered"))
    qjs_smoke_test = False
    result["qjs_smoke_command"] = "qjs --version"
    if not binary_paths["qjs"]:
        result["qjs_smoke_error"] = "qjs executable not found"
    elif not os.access(binary_paths["qjs"], os.X_OK):
        result["qjs_smoke_error"] = "qjs file exists but is not executable"
    else:
        try:
            smoke = subprocess.run([binary_paths["qjs"], "--version"],
                                   stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                   text=True, timeout=5, check=False)
            qjs_smoke_test = smoke.returncode == 0
            result["qjs_smoke_exit_code"] = smoke.returncode
            result["qjs_version"] = (smoke.stdout or smoke.stderr or "").strip()[:160]
            if not qjs_smoke_test:
                result["qjs_smoke_error"] = (
                    "qjs --version exited " + str(smoke.returncode) + ": "
                    + (smoke.stderr or smoke.stdout or "no output").strip()[:240]
                )
        except Exception as smoke_error:
            result["qjs_smoke_error"] = (
                smoke_error.__class__.__name__ + ": " + str(smoke_error)[:200]
            )
    result["qjs_smoke_test"] = qjs_smoke_test
    result["qjs_path"] = binary_paths["qjs"]
    result["ffmpeg_path"] = binary_paths["ffmpeg"]
    result["ffprobe_path"] = binary_paths["ffprobe"]
    result["aria2c_path"] = binary_paths["aria2c"]
    result["runtime_components"] = {
        "python": {"status": "PASS", "version": result["python_version"]},
        "yt_dlp": {"status": "PASS" if result["yt_dlp_version"] and not result["yt_dlp_version"].startswith("unavailable") else "FAIL",
                   "version": result["yt_dlp_version"]},
        "curl_cffi": {"status": "PASS" if curl_ok else "FAIL", "version": result["curl_cffi_version"]},
        "qjs": {"status": "PASS" if qjs_smoke_test else "FAIL",
                "path": binary_paths["qjs"]},
        "ffmpeg": {"status": "PASS" if binary_paths["ffmpeg"] else "NOT_ON_PATH", "path": binary_paths["ffmpeg"]},
        "ffprobe": {"status": "PASS" if binary_paths["ffprobe"] else "NOT_ON_PATH", "path": binary_paths["ffprobe"]},
        "aria2c": {"status": "PASS" if binary_paths["aria2c"] else "NOT_USED", "path": binary_paths["aria2c"]},
    }
    return result


def ffmpeg_executable_path():
    """Return a real executable path only; Android normally uses the FFmpegKit bridge."""
    path = shutil.which("ffmpeg") or ""
    return path if path and os.path.isfile(path) and os.access(path, os.X_OK) else ""


def configure_runtime_paths(qjs_path=""):
    """Register the bundled Android qjs executable for yt-dlp EJS subprocess discovery."""
    path = str(qjs_path or "")
    if path and os.path.isfile(path) and os.access(path, os.X_OK):
        os.environ["ZYRO_QJS_PATH"] = path
        parent = os.path.dirname(path)
        current = os.environ.get("PATH", "")
        if parent and parent not in current.split(os.pathsep):
            os.environ["PATH"] = parent + os.pathsep + current
        return {"status": "PASS", "qjs_path": path}
    os.environ.pop("ZYRO_QJS_PATH", None)
    return {"status": "FAIL", "qjs_path": ""}


def runtime_diagnostics_json():
    return json.dumps(runtime_diagnostics(), sort_keys=True)


def _apply_x_api_preference(url, opts):
    """Use public syndication without cookies and authenticated GraphQL with imported cookies."""
    host = (urlparse(str(url)).hostname or "").lower()
    if not (host == "x.com" or host.endswith(".x.com") or host == "twitter.com" or host.endswith(".twitter.com")):
        return
    extractor_args = dict(opts.get("extractor_args") or {})
    twitter_args = dict(extractor_args.get("twitter") or {})
    twitter_args.setdefault("api", ["graphql" if opts.get("cookiefile") else "syndication"])
    extractor_args["twitter"] = twitter_args
    opts["extractor_args"] = extractor_args


def _apply_youtube_client_fallbacks(url, opts):
    """Prefer stable web clients and retain Safari/iOS as yt-dlp extractor fallbacks."""
    host = (urlparse(str(url)).hostname or "").lower()
    if not any(host == domain or host.endswith("." + domain)
               for domain in ("youtube.com", "youtu.be", "youtube-nocookie.com")):
        return
    extractor_args = dict(opts.get("extractor_args") or {})
    youtube_args = dict(extractor_args.get("youtube") or {})
    # Keep Android SDK-less excluded; web_safari and iOS are alternate player APIs.
    youtube_args["player_client"] = ["default", "-android_sdkless", "android_vr", "ios", "web_safari"]
    extractor_args["youtube"] = youtube_args
    opts["extractor_args"] = extractor_args


def _reset_attempt_state():
    """Clear mutable diagnostics before starting a new extraction/download attempt."""
    global _LAST_ERROR_DIAGNOSTICS, _LAST_FALLBACK_ATTEMPTS
    _LAST_ERROR_DIAGNOSTICS = {}
    _LAST_FALLBACK_ATTEMPTS = []


def extract_metadata_json(url, options):
    """Extract and sanitize metadata using the same transport policy as downloads."""
    _reset_attempt_state()
    opts = normalize_ytdlp_options(options)
    _apply_provider_impersonation(url, opts)
    _apply_youtube_client_fallbacks(url, opts)
    _apply_x_api_preference(url, opts)
    # Snapchat Spotlight frequently rejects the generic yt-dlp page request with
    # HTTP 403. Run its dedicated Chrome-152/Next.js resolver first so a valid
    # public video/image URL is not lost to the generic extractor failure.
    host = (urlparse(str(url)).hostname or "").lower()
    if host == "snapchat.com" or host.endswith(".snapchat.com"):
        snapchat_info = _provider_fallback_info(url, opts.get("cookiefile"))
        if snapchat_info is not None:
            return json.dumps(_normalize_format_metadata(snapchat_info), sort_keys=True)
    try:
        with _youtube_dl(opts) as ydl:
            info = ydl.extract_info(url, download=False)
            if info is None:
                return ""
            formats = info.get("formats") or []
            has_playable = any(
                (item.get("url") and
                 (item.get("vcodec") not in (None, "none") or item.get("acodec") not in (None, "none")))
                for item in formats if isinstance(item, dict)
            )
            if not has_playable:
                from provider_adapters import extract_provider_media
                fallback = extract_provider_media(url, opts.get("cookiefile"))
                if fallback is None:
                    fallback = _open_graph_media_fallback(url, opts)
                if "tiktok.com" in (urlparse(str(url)).hostname or "").lower():
                    tikwm = _tikwm_fallback(url)
                    if tikwm is not None:
                        fallback = tikwm
                if fallback is None:
                    fallback = _microlink_fallback(url)
                if fallback is not None:
                    if info.get("duration") and not fallback.get("duration"):
                        fallback["duration"] = info.get("duration")
                    return json.dumps(_normalize_format_metadata(fallback), sort_keys=True)
            return json.dumps(_normalize_format_metadata(ydl.sanitize_info(info)), sort_keys=True)
    except Exception as exc:
        _capture_python_exception(exc, "metadata_extraction", url)
        from provider_adapters import extract_provider_media
        fallback = extract_provider_media(url, opts.get("cookiefile"))
        if fallback is None:
            fallback = _open_graph_media_fallback(url, opts)
        if "tiktok.com" in (urlparse(str(url)).hostname or "").lower():
            tikwm = _tikwm_fallback(url)
            if tikwm is not None:
                fallback = tikwm
        if fallback is None:
            fallback = _microlink_fallback(url)
        if fallback is not None:
            if not fallback.get("duration"):
                try:
                    fallback["duration"] = locals().get("info", {}).get("duration")
                except Exception:
                    pass
            _LAST_ERROR_DIAGNOSTICS["fallback_attempts"] = list(_LAST_FALLBACK_ATTEMPTS)
            _LAST_ERROR_DIAGNOSTICS["outcome"] = "fallback_metadata_success"
            return json.dumps(fallback, sort_keys=True)
        _LAST_ERROR_DIAGNOSTICS["fallback_attempts"] = list(_LAST_FALLBACK_ATTEMPTS)
        raise




def _tikwm_response_to_info(payload, page_url):
    """Convert TikWM JSON to yt-dlp-compatible video/image formats without trusting arbitrary hosts."""
    if not isinstance(payload, dict) or payload.get("code") != 0:
        return None
    data = payload.get("data")
    if not isinstance(data, dict):
        return None
    allowed = ("tikwm.com", "tiktokcdn.com", "tiktokcdn-us.com",
               "byteoversea.com", "ibytedtos.com", "muscdn.com")
    def safe_url(value):
        if not isinstance(value, str) or not value:
            return ""
        absolute = urljoin("https://www.tikwm.com/", value)
        parsed = urlparse(absolute)
        host = (parsed.hostname or "").lower()
        if parsed.scheme != "https" or not any(
            host == domain or host.endswith("." + domain) for domain in allowed
        ):
            return ""
        return absolute

    formats = []
    video = safe_url(data.get("hdplay") or data.get("play") or "")
    if video:
        formats.append({
            "format_id": "tikwm-hd",
            "url": video,
            "ext": "mp4",
            "vcodec": "unknown",
            "acodec": "none",
            "filesize": int(data.get("hd_size") or data.get("size") or 0) or None,
            "http_headers": {"Referer": "https://www.tiktok.com/", "User-Agent": DESKTOP_CHROME_UA},
            "no_watermark": True,
        })
    audio = safe_url(data.get("music") or "")
    if audio:
        formats.append({
            "format_id": "tikwm-audio",
            "url": audio,
            "ext": "mp3",
            "vcodec": "none",
            "acodec": "mp3",
            "filesize": int(data.get("music_size") or 0) or None,
            "http_headers": {"Referer": "https://www.tiktok.com/", "User-Agent": DESKTOP_CHROME_UA},
        })
    for index, image in enumerate(data.get("images") or []):
        if isinstance(image, dict):
            image = image.get("url") or image.get("url_list") or image.get("image")
            if isinstance(image, list):
                image = image[0] if image else ""
        image_url = safe_url(image)
        if image_url:
            formats.append({
                "format_id": "tikwm-slide-" + str(index + 1),
                "url": image_url,
                "ext": "jpeg",
                "vcodec": "none",
                "acodec": "none",
            })
    if not formats:
        return None
    return {
        "id": str(data.get("id") or ""),
        "title": str(data.get("title") or "TikTok media"),
        "duration": data.get("duration") or 0,
        "thumbnail": safe_url(data.get("cover") or ""),
        "formats": formats,
        "_zyro_fallback": "tikwm_api",
    }


def _tikwm_fallback(url):
    """Single-request public TikWM fallback; never forwards imported user cookies."""
    try:
        from curl_cffi import requests as curl_requests
        response = curl_requests.get(
            "https://www.tikwm.com/api/",
            params={"url": str(url), "hd": "1"},
            headers={"User-Agent": DESKTOP_CHROME_UA, "Referer": "https://www.tiktok.com/"},
            impersonate=DEFAULT_IMPERSONATE_TARGET,
            timeout=18,
        )
        if response.status_code != 200:
            return None
        return _tikwm_response_to_info(response.json(), str(url))
    except Exception:
        return None



def refresh_tikwm_media_url(page_url, format_id):
    """Re-query TikWM on manual retry and return the selected fresh media URL."""
    info = _tikwm_fallback(page_url)
    if not info:
        return ""
    for item in info.get("formats") or []:
        if item.get("format_id") == format_id:
            return item.get("url") or ""
    return ""


def _load_netscape_cookies(cookiefile, target_url=None):
    """Read only Netscape cookie name/value pairs for curl_cffi fallback requests."""
    if not cookiefile:
        return None
    cookies = {}
    target_host = (urlparse(str(target_url)).hostname or "").lower() if target_url else ""
    try:
        with open(cookiefile, "r", encoding="utf-8", errors="replace") as source:
            for line in source:
                line = line.strip()
                if not line or (line.startswith("#") and not line.startswith("#HttpOnly_")):
                    continue
                if line.startswith("#HttpOnly_"):
                    line = line[len("#HttpOnly_"):]
                fields = line.split("\t")
                if len(fields) >= 7 and fields[5] and fields[6]:
                    cookie_domain = fields[0].lstrip(".").lower()
                    if target_host and not (target_host == cookie_domain or target_host.endswith("." + cookie_domain)):
                        continue
                    if target_host or not target_url:
                        cookies[fields[5]] = fields[6]
    except Exception:
        return None
    return cookies or None




def _extract_instagram_embedded_images(page_html):
    """Collect every public display_url from Instagram post/carousel hydration JSON."""
    found = []
    for raw in re.findall(r'"display_url"\s*:\s*"((?:\\.|[^"\\])*)"', page_html or ""):
        try:
            value = json.loads('"' + raw + '"')
        except Exception:
            value = html_lib.unescape(raw).replace("\\/", "/")
        absolute = urljoin("https://www.instagram.com/", value)
        parsed = urlparse(absolute)
        host = (parsed.hostname or "").lower()
        if parsed.scheme == "https" and (
            host == "cdninstagram.com" or host.endswith(".cdninstagram.com")
            or host == "fbcdn.net" or host.endswith(".fbcdn.net")
        ) and absolute not in found:
            found.append(absolute)
    return found


def _extract_tiktok_embedded_media(page_html, page_url, allowed_hosts):
    """Extract public TikTok carousel/video URLs from hydration JSON, with CDN allowlisting."""
    match = re.search(
        r'(?is)<script[^>]+id=["\\\']__UNIVERSAL_DATA_FOR_REHYDRATION__["\\\'][^>]*>(.*?)</script>',
        page_html or "",
    )
    if not match:
        return []
    try:
        root = json.loads(html_lib.unescape(match.group(1)))
    except Exception:
        return []

    def media_url(value):
        if isinstance(value, str):
            candidates = [value]
        elif isinstance(value, dict):
            candidates = value.get("urlList") or value.get("url_list") or value.get("UrlList") or []
            if isinstance(candidates, str):
                candidates = [candidates]
        else:
            candidates = []
        for candidate in candidates:
            absolute = urljoin(page_url, str(candidate))
            parsed = urlparse(absolute)
            host = (parsed.hostname or "").lower()
            if parsed.scheme == "https" and any(
                host == domain or host.endswith("." + domain) for domain in allowed_hosts
            ):
                return absolute
        return ""

    images = []
    videos = []

    def walk(node):
        if isinstance(node, dict):
            image_post = node.get("imagePost")
            if isinstance(image_post, dict):
                for item in image_post.get("images") or []:
                    if not isinstance(item, dict):
                        continue
                    image = item.get("imageURL") or item.get("image_url") or item.get("display_url")
                    candidate = media_url(image)
                    if candidate and candidate not in images:
                        images.append(candidate)
            for key in ("download_no_watermark_addr", "downloadAddr", "play_addr", "playAddr"):
                candidate = media_url(node.get(key))
                if candidate and candidate not in videos:
                    videos.append(candidate)
            for value in node.values():
                walk(value)
        elif isinstance(node, list):
            for value in node:
                walk(value)

    walk(root)
    formats = []
    if videos:
        formats.append({
            "format_id": "tiktok-embedded-video",
            "url": videos[0],
            "ext": "mp4",
            "vcodec": "unknown",
            "acodec": "unknown",
            "http_headers": {"Referer": page_url, "User-Agent": DESKTOP_CHROME_UA},
        })
    for index, image in enumerate(images):
        formats.append({
            "format_id": "tiktok-slide-" + str(index + 1),
            "url": image,
            "ext": "jpeg",
            "vcodec": "none",
            "acodec": "none",
        })
    return formats


def _microlink_response_to_info(payload, page_url):
    """Convert Microlink's public metadata response into validated downloadable formats."""
    if not isinstance(payload, dict) or payload.get("status") not in (None, "success"):
        return None
    data = payload.get("data")
    if not isinstance(data, dict):
        return None

    def safe_media_url(value):
        if not isinstance(value, str) or not value.strip():
            return ""
        absolute = urljoin(page_url, html_lib.unescape(value.strip()))
        parsed = urlparse(absolute)
        return absolute if parsed.scheme == "https" and parsed.hostname else ""

    def positive_size(value):
        try:
            number = int(float(value))
            return number if number > 0 else None
        except (TypeError, ValueError, OverflowError):
            return None

    formats = []
    video = data.get("video") if isinstance(data.get("video"), dict) else {}
    video_url = safe_media_url(video.get("url"))
    if video_url:
        leaf = urlparse(video_url).path.rsplit("/", 1)[-1]
        ext = leaf.rsplit(".", 1)[-1].lower() if "." in leaf else "mp4"
        formats.append({
            "format_id": "microlink-video", "url": video_url, "ext": ext,
            "vcodec": "unknown", "acodec": "unknown",
            "filesize": positive_size(video.get("size")),
            "width": positive_size(video.get("width")),
            "height": positive_size(video.get("height")),
            "http_headers": {"Referer": page_url, "User-Agent": DESKTOP_CHROME_UA},
        })
    image = data.get("image") if isinstance(data.get("image"), dict) else {}
    image_url = safe_media_url(image.get("url"))
    if image_url:
        leaf = urlparse(image_url).path.rsplit("/", 1)[-1]
        ext = leaf.rsplit(".", 1)[-1].lower() if "." in leaf else "jpg"
        formats.append({
            "format_id": "microlink-image", "url": image_url, "ext": ext,
            "vcodec": "none", "acodec": "none",
        })
    if not formats:
        return None
    return {
        "id": "microlink", "title": str(data.get("title") or "Media"),
        "duration": video.get("duration") or 0,
        "thumbnail": image_url, "formats": formats,
        "_zyro_fallback": "microlink_api",
    }


def _microlink_fallback(url):
    """One bounded public Microlink lookup; no credentials or imported cookies are sent."""
    try:
        from curl_cffi import requests as curl_requests
        response = curl_requests.get(
            "https://api.microlink.io/",
            params={"url": str(url), "video": "true"},
            headers={"User-Agent": DESKTOP_CHROME_UA, "Accept": "application/json"},
            timeout=18, allow_redirects=True,
        )
        _LAST_FALLBACK_ATTEMPTS.append({
            "provider": "microlink", "http_status": int(response.status_code),
            "outcome": "response" if response.status_code == 200 else "http_error",
        })
        if response.status_code == 429:
            _LAST_FALLBACK_ATTEMPTS[-1]["outcome"] = "rate_limited_skipped"
            return None
        if response.status_code != 200:
            return None
        return _microlink_response_to_info(response.json(), str(url))
    except Exception as exc:
        _LAST_FALLBACK_ATTEMPTS.append({
            "provider": "microlink", "http_status": "unknown",
            "outcome": type(exc).__name__,
        })
        return None


def _open_graph_media_fallback(url, opts):
    """curl_cffi-backed OG video/image fallback for Threads and Snapchat Spotlight."""
    host = (urlparse(str(url)).hostname or "").lower()
    if not any(host == h or host.endswith("." + h)
               for h in ("threads.net", "threads.com", "snapchat.com",
                         "facebook.com", "fb.watch", "tiktok.com", "instagram.com")):
        return None
    try:
        from curl_cffi import requests as curl_requests
        headers = dict(opts.get("http_headers") or {})
        headers.setdefault("User-Agent", DESKTOP_CHROME_UA)
        headers.setdefault("Accept", "text/html,application/xhtml+xml")
        response = curl_requests.get(
            str(url), headers=headers, cookies=_load_netscape_cookies(opts.get("cookiefile"), str(url)),
            impersonate=DEFAULT_IMPERSONATE_TARGET, timeout=20, allow_redirects=True)
        if response.status_code < 200 or response.status_code >= 300:
            return None

        class _MetadataParser(HTMLParser):
            def __init__(self):
                super().__init__(convert_charrefs=True)
                self.values = {}
            def handle_starttag(self, tag, attrs):
                if tag.lower() != "meta":
                    return
                values = {str(k).lower(): (v or "") for k, v in attrs}
                key = (values.get("property") or values.get("name") or "").lower()
                if key in ("og:title", "og:image", "og:video", "og:video:url",
                           "og:video:secure_url", "twitter:image", "twitter:player:stream"):
                    self.values.setdefault(key, values.get("content", ""))

        parser = _MetadataParser()
        page_html = response.text[:2 * 1024 * 1024]
        parser.feed(page_html)
        # Instagram carousel slide URLs are repeated in public post hydration JSON.
        if "instagram.com" in host:
            slide_urls = _extract_instagram_embedded_images(page_html)
            if slide_urls:
                return {
                    "title": parser.values.get("og:title") or "Instagram media",
                    "thumbnail": slide_urls[0],
                    "formats": [{
                        "format_id": "instagram-slide-" + str(index + 1),
                        "url": image_url,
                        "ext": "jpeg",
                        "vcodec": "none",
                        "acodec": "none",
                    } for index, image_url in enumerate(slide_urls)],
                    "_zyro_fallback": "curl_cffi_open_graph_image",
                }
        # TikTok image carousels and video URLs may be present in public hydration JSON.
        if "tiktok.com" in host:
            embedded = _extract_tiktok_embedded_media(page_html, response.url, allowed_hosts=(
                "tiktokcdn.com", "tiktokcdn-us.com", "byteoversea.com",
                "ibytedtos.com", "muscdn.com"))
            if embedded:
                return {
                    "title": parser.values.get("og:title") or "TikTok media",
                    "thumbnail": "",
                    "formats": embedded,
                    "_zyro_fallback": (
                        "curl_cffi_open_graph_video"
                        if any(item.get("vcodec") != "none" for item in embedded)
                        else "curl_cffi_open_graph_image"
                    ),
                }
        allowed_video = ("sc-cdn.net", "snapkit.com", "snapchat.com",
                         "fbcdn.net", "cdninstagram.com", "fbsbx.com", "threads.net", "threads.com",
                         "tiktokcdn.com", "tiktokcdn-us.com", "byteoversea.com",
                         "ibytedtos.com", "muscdn.com")
        allowed_image = allowed_video
        video = (parser.values.get("og:video:secure_url")
                 or parser.values.get("og:video")
                 or parser.values.get("og:video:url")
                 or parser.values.get("twitter:player:stream") or "")
        if not video and "snapchat.com" in host:
            snap_match = re.search(r'"videoUrl"\s*:\s*"([^"]+)"', page_html)
            if snap_match:
                video = html_lib.unescape(snap_match.group(1)).replace("\\/", "/")
        if video:
            video_url = urljoin(response.url, video)
            video_host = (urlparse(video_url).hostname or "").lower()
            if (video_url.startswith("https://") and any(
                    video_host == domain or video_host.endswith("." + domain)
                    for domain in allowed_video)):
                video_path = urlparse(video_url).path.lower()
                video_ext = video_path.rsplit(".", 1)[-1] if "." in video_path.rsplit("/", 1)[-1] else "mp4"
                if video_ext not in ("mp4", "m4v", "mov", "webm"):
                    video_ext = "mp4"
                return {
                    "title": parser.values.get("og:title") or "Social media video",
                    "thumbnail": "",
                    "formats": [{
                        "format_id": "og-video",
                        "url": video_url,
                        "ext": video_ext,
                        "vcodec": "unknown",
                        "acodec": "unknown",
                        "http_headers": {
                            "User-Agent": headers["User-Agent"],
                            "Referer": response.url,
                        },
                    }],
                    "_zyro_fallback": "curl_cffi_open_graph_video",
                }
        image = parser.values.get("og:image") or parser.values.get("twitter:image") or ""
        if not image:
            return None
        image_url = urljoin(response.url, image)
        media_host = (urlparse(image_url).hostname or "").lower()
        if not image_url.startswith("https://") or not any(
                media_host == domain or media_host.endswith("." + domain)
                for domain in allowed_image):
            return None
        path = urlparse(image_url).path.lower()
        ext = path.rsplit(".", 1)[-1] if "." in path.rsplit("/", 1)[-1] else "jpg"
        if ext not in ("jpg", "jpeg", "png", "webp", "gif", "avif"):
            ext = "jpg"
        return {
            "title": parser.values.get("og:title") or "Social media image",
            "thumbnail": image_url,
            "formats": [{
                "format_id": "og-image",
                "url": image_url,
                "ext": ext,
                "vcodec": "none",
                "acodec": "none",
            }],
            "_zyro_fallback": "curl_cffi_open_graph_image",
        }
    except Exception as fallback_error:
        print("ZYRO_OG_FALLBACK unavailable: " + type(fallback_error).__name__)
        return None

def _download_direct_media_impl(media_url, output_path, page_url, cookiefile=None, headers_json=None):
    """Download a refreshed provider URL through yt-dlp's CurlCFFIRH RequestDirector."""
    from yt_dlp.networking import Request
    headers = {
        "User-Agent": DESKTOP_CHROME_UA,
        "Accept": "*/*",
        "Accept-Language": "en-US,en;q=0.9",
        "Referer": str(page_url),
    }
    if headers_json:
        try:
            supplied = json.loads(headers_json) if isinstance(headers_json, str) else dict(headers_json)
            headers.update({str(k): str(v) for k, v in supplied.items() if k and v is not None})
        except Exception:
            raise ValueError("Invalid direct media request headers")
    options = normalize_ytdlp_options({
        "quiet": True, "no_warnings": True, "http_headers": headers,
        "impersonate": DEFAULT_IMPERSONATE_TARGET,
        "cookiefile": cookiefile if cookiefile else None,
        "retries": 0, "fragment_retries": 0, "extractor_retries": 0,
    })
    target = options.get("impersonate")
    request = Request(str(media_url), headers=headers, extensions={"impersonate": target})
    selected_handler = _select_request_handler(str(media_url), options)
    if selected_handler != "curl_cffi":
        raise RuntimeError("Required media request handler unavailable: " + str(selected_handler))
    total = 0
    with _youtube_dl(options) as ydl:
        response = ydl.urlopen(request)
        status = getattr(response, "status", 0)
        if status < 200 or status >= 300:
            raise RuntimeError("Direct media HTTP error " + str(status))
        content_type = (response.headers.get("content-type") or "").lower()
        if "text/html" in content_type:
            raise RuntimeError("Direct media endpoint returned HTML instead of media bytes")
        try:
            with open(output_path, "wb") as output:
                while True:
                    chunk = response.read(1024 * 256)
                    if not chunk:
                        break
                    output.write(chunk)
                    total += len(chunk)
        finally:
            response.close()
    if total <= 0:
        raise RuntimeError("Direct media endpoint returned an empty file")
    return total


def download_direct_media(media_url, output_path, page_url, cookiefile=None, headers_json=None):
    """Capture sanitized direct-media failures for Java Debug Report."""
    try:
        return _download_direct_media_impl(media_url, output_path, page_url, cookiefile, headers_json)
    except Exception as exc:
        _capture_python_exception(exc, "direct_media_download", page_url)
        raise


# ---------------------------------------------------------------------------
# CLI flag → YoutubeDL option mapping
# ---------------------------------------------------------------------------
_FLAG_MAP = {
    '-f':                    ('format',              True),
    '--format':              ('format',              True),
    '-o':                    ('outtmpl',             True),
    '--output':              ('outtmpl',             True),
    '--cookies':             ('cookiefile',           True),
    '--proxy':               ('proxy',               True),
    '--add-header':          ('_header',              True),
    '--user-agent':          ('_user_agent',          True),
    '--referer':              ('referer',             True),
    '--restrict-filenames':  ('restrictfilenames',    False),
    '--newline':             ('newline',              False),
    '--no-warnings':         ('no_warnings',          False),
    '--no-playlist':         ('noplaylist',           False),
    '--retries':             ('retries',              True),
    '--fragment-retries':    ('fragment_retries',     True),
    '--extractor-retries':   ('extractor_retries',    True),
    '-F':                    ('listformats',          False),
    '-x':                    ('_extract_audio',       False),
    '--extract-audio':       ('_extract_audio',       False),
    '--audio-format':        ('_audio_format',        True),
    '--audio-quality':       ('_audio_quality',       True),
    '--write-sub':           ('writesubtitles',       False),
    '--sub-lang':            ('subtitleslangs',       True),
    '--merge-output-format': ('merge_output_format',  True),
    '--extractor-args':       ('_extractor_args',       True),
    '--js-runtimes':           ('_js_runtimes',          True),
    '--impersonate':           ('impersonate',           True),
    '--ffmpeg-location':       ('ffmpeg_location',       True),
}


def _cli_to_opts(cli_flags):
    """Convert a list of CLI-style flag strings to a YoutubeDL opts dict."""
    opts = {}
    flags = list(cli_flags)
    extract_audio = False
    audio_format = 'mp3'
    audio_quality = '192'
    i = 0
    while i < len(flags):
        flag = flags[i]
        mapping = _FLAG_MAP.get(flag)
        if mapping is None:
            raise ValueError('Unsupported yt-dlp option: ' + str(flag))
        key, needs_value = mapping
        if not needs_value:
            if key == '_extract_audio':
                extract_audio = True
            else:
                opts[key] = True
            i += 1
        else:
            if i + 1 >= len(flags):
                raise ValueError('Missing value for yt-dlp option: ' + str(flag))
            val = flags[i + 1]
            if val is None or not str(val).strip():
                raise ValueError('Empty value for yt-dlp option: ' + str(flag))
            if key == '_header':
                name, sep, value = val.partition(':')
                if not sep or not name.strip():
                    raise ValueError('Invalid --add-header value')
                opts.setdefault('http_headers', {})[name.strip()] = value.strip()
            elif key == '_user_agent':
                opts.setdefault('http_headers', {})['User-Agent'] = val
            elif key == '_audio_format':
                audio_format = val
            elif key == '_audio_quality':
                audio_quality = val
            elif key == '_js_runtimes':
                runtime_name, sep, runtime_path = str(val).partition(':')
                if not sep or not runtime_name.strip() or not runtime_path.strip():
                    raise ValueError('Invalid --js-runtimes value; expected runtime:path')
                opts.setdefault('js_runtimes', {})[runtime_name.strip()] = {'path': runtime_path.strip()}
            elif key == '_extractor_args':
                # Narrow, explicit parser for yt-dlp's namespace:key=value form.
                # Values become lists, matching the YoutubeDL extractor_args API.
                namespace, sep, arguments = val.partition(':')
                namespace = namespace.strip()
                if not sep or not namespace or not arguments.strip():
                    raise ValueError('Invalid --extractor-args value')
                namespace_opts = opts.setdefault('extractor_args', {}).setdefault(namespace, {})
                for argument in arguments.split(','):
                    name, eq, raw_value = argument.partition('=')
                    name = name.strip()
                    raw_value = raw_value.strip()
                    if not name or not eq or not raw_value:
                        raise ValueError('Invalid extractor argument: ' + argument)
                    namespace_opts[name] = [raw_value]
            elif key in ("retries", "fragment_retries", "extractor_retries"):
                try:
                    opts[key] = int(val)
                except (TypeError, ValueError):
                    raise ValueError("Retry options must be non-negative integers")
                if opts[key] < 0:
                    raise ValueError("Retry options must be non-negative integers")
            else:
                opts[key] = val
            i += 2

    # CLI option order must not affect postprocessor configuration. The app may
    # emit --audio-format/--audio-quality before -x; apply them after parsing.
    if extract_audio:
        opts['extractaudio'] = True
        opts.setdefault('postprocessors', []).append({
            'key': 'FFmpegExtractAudio',
            'preferredcodec': audio_format,
            'preferredquality': audio_quality,
        })
    elif any(flag in ('--audio-format', '--audio-quality') for flag in flags):
        raise ValueError('--audio-format and --audio-quality require -x/--extract-audio')

    return opts


# ---------------------------------------------------------------------------
# Public API (called from Java via Chaquopy)
# ---------------------------------------------------------------------------

def _format_media_type(item):
    ext = str(item.get("ext") or "").lower()
    if ext in ("jpg", "jpeg", "png", "webp", "gif", "avif", "heic"):
        return "image"
    video = item.get("vcodec") not in (None, "", "none")
    audio = item.get("acodec") not in (None, "", "none")
    if video:
        return "video"
    if audio:
        return "audio"
    return "image" if item.get("url") else ""


def _estimated_size_bytes(item, duration_seconds=0):
    """Return exact, approximate, bitrate-derived, or resolution-estimated bytes."""
    for value in (item.get("filesize"), item.get("filesize_approx")):
        try:
            size = int(value or 0)
            if size > 0:
                return size
        except (TypeError, ValueError):
            pass
    try:
        duration = float(item.get("duration") or duration_seconds or 0)
        bitrate = float(item.get("tbr") or item.get("abr") or 0)
        if duration <= 0:
            return 0
        if bitrate <= 0:
            height = int(item.get("height") or 0)
            bitrate = (5000 if height >= 1080 else 2800 if height >= 720
                       else 1400 if height >= 480 else 800)
        return int(duration * bitrate * 1000 / 8)
    except (TypeError, ValueError, OverflowError):
        return 0


def _normalize_format_metadata(info):
    """Canonicalize format metadata before it crosses the Java/JSON bridge."""
    if not isinstance(info, dict):
        return info
    valid_exts = {"mp4", "m4v", "mov", "webm", "mkv", "m4a", "mp3", "aac",
                  "ogg", "opus", "wav", "jpg", "jpeg", "png", "webp", "gif",
                  "avif", "heic"}
    for collection_name in ("formats", "requested_formats"):
        collection = info.get(collection_name)
        if isinstance(collection, dict):
            collection = [collection]
            info[collection_name] = collection
        if not isinstance(collection, list):
            continue
        for item in collection:
            if not isinstance(item, dict):
                continue
            ext = str(item.get("ext") or "").lower().lstrip(".")
            container = str(item.get("container") or "").lower().lstrip(".")
            if ext not in valid_exts:
                ext = container if container in valid_exts else ""
            if not ext:
                path_parts = urlparse(str(item.get("url") or "")).path.rsplit(".", 1)
                candidate = path_parts[-1].lower() if len(path_parts) == 2 else ""
                ext = candidate if candidate in valid_exts else ""
            if not ext:
                media_type = str(item.get("media_type") or "").lower()
                ext = "jpg" if media_type == "image" else "m4a" if media_type == "audio" else "mp4"
            item["ext"] = ext
            item["container"] = ext
            if item.get("format_id") is not None:
                item["format_id"] = str(item["format_id"]).strip()
            for key in ("width", "height"):
                try:
                    item[key] = int(float(item.get(key) or 0))
                except (TypeError, ValueError, OverflowError):
                    item.pop(key, None)
            for key in ("filesize", "filesize_approx"):
                try:
                    size = int(item.get(key) or 0)
                    if size > 0:
                        item[key] = size
                    else:
                        item.pop(key, None)
                except (TypeError, ValueError, OverflowError):
                    item.pop(key, None)
            item.setdefault("vcodec", "none" if ext in {"jpg", "jpeg", "png", "webp", "gif", "avif", "heic", "mp3", "m4a", "aac", "ogg", "opus", "wav"} else "unknown")
            item.setdefault("acodec", "none" if ext in {"jpg", "jpeg", "png", "webp", "gif", "avif", "heic"} else "unknown")
    return info


def _format_quality_label(item):
    height = item.get("height")
    if height:
        return str(int(height)) + "p"
    return str(item.get("format_note") or item.get("quality_label") or "")


def _provider_fallback_info(original_url, cookiefile=None):
    from provider_adapters import extract_provider_media
    host = (urlparse(str(original_url)).hostname or "").lower()
    fallback = None
    if "tiktok.com" in host:
        # Prefer the provider's explicitly no-watermark play/hdplay URL before generic page metadata.
        fallback = _tikwm_fallback(original_url)
    if fallback is None:
        provider_hint = "tiktok" if "tiktok.com" in host else "x" if ("x.com" in host or "twitter.com" in host) else None
        fallback = extract_provider_media(original_url, cookiefile, provider_hint=provider_hint)
    if fallback is None:
        fallback = _open_graph_media_fallback(original_url, {
            "http_headers": {"User-Agent": DESKTOP_CHROME_UA},
            "impersonate": DEFAULT_IMPERSONATE_TARGET,
            "cookiefile": cookiefile,
        })
    if fallback is None:
        fallback = _microlink_fallback(original_url)
    return fallback


def _fresh_resolution_failure(message, original_url, provider_status=None):
    try:
        raise RuntimeError(str(message or "Fresh media URL resolution failed."))
    except RuntimeError as exc:
        data = _capture_python_exception(exc, "fresh_url_resolution", original_url)
    if provider_status not in (None, "", "unknown"):
        data["provider_http_status"] = provider_status
        data["http_status"] = provider_status
    return json.dumps({
        "ok": False, "error": "FORMAT_NO_LONGER_AVAILABLE",
        "message": data.get("final_failure_reason") or "Fresh media URL resolution failed.",
        "provider_http_status": data.get("provider_http_status", "unknown"),
        "python_traceback_frames": data.get("python_traceback_frames", []),
    }, sort_keys=True)


def resolve_fresh_download(platform, original_url, selected_format_descriptor_json):
    """Refresh the selected provider stream; audio may be extracted from a muxed video."""
    _reset_attempt_state()
    try:
        descriptor = (json.loads(selected_format_descriptor_json)
                      if isinstance(selected_format_descriptor_json, str)
                      else dict(selected_format_descriptor_json or {}))
        source = str(descriptor.get("source") or "yt_dlp")
        media_type = str(descriptor.get("media_type") or "")
        if media_type not in ("video", "audio", "image"):
            raise ValueError("selected format media_type is invalid")
        if source == "yt_dlp":
            selector = str(descriptor.get("extra_selector") or descriptor.get("format_id") or "best")
            return json.dumps({
                "ok": True, "source": "yt_dlp", "directive": "yt_dlp",
                "format_selector": selector,
                "merge_output_format": "m4a" if media_type == "audio" else "mp4",
                "ffmpeg_required": "+" in selector or media_type == "audio",
                "actual_request_handler": "yt_dlp_request_director",
                "matched_format_id": str(descriptor.get("format_id") or ""),
                "media_type": media_type,
                "container": str(descriptor.get("container") or ("m4a" if media_type == "audio" else "mp4")),
            }, sort_keys=True)
        if source != "fallback_adapter":
            raise ValueError("selected format source is invalid")

        fallback = _provider_fallback_info(original_url)
        provider_status = "unknown"
        provider_error = ""
        try:
            from provider_adapters import last_provider_diagnostics
            provider_diag = last_provider_diagnostics()
            provider_status = provider_diag.get("http_status", "unknown")
            provider_error = provider_diag.get("error", "")
            if provider_diag:
                _LAST_FALLBACK_ATTEMPTS.append({
                    "provider": provider_diag.get("provider", str(platform)),
                    "http_status": provider_status,
                    "outcome": provider_diag.get("outcome", "no_media"),
                })
        except Exception:
            pass
        if not isinstance(fallback, dict):
            detail = provider_error or "Provider fallback chain returned no usable media formats."
            return _fresh_resolution_failure(detail, original_url, provider_status)

        all_formats = [item for item in (fallback.get("formats") or [])
                       if isinstance(item, dict) and item.get("url")]
        formats = [item for item in all_formats if _format_media_type(item) == media_type]
        extract_audio_from_video = False
        if media_type == "audio" and not formats:
            # Snapchat/X and some Instagram/Facebook responses expose a muxed stream only.
            formats = [item for item in all_formats if _format_media_type(item) == "video"]
            extract_audio_from_video = bool(formats)
        if not formats:
            return _fresh_resolution_failure(
                "Provider returned no " + media_type + " stream for the selected item.",
                original_url, provider_status)

        wanted_provider = str(descriptor.get("provider") or "")
        wanted_id = str(descriptor.get("format_id") or "")
        wanted_height = int(descriptor.get("height") or 0)
        wanted_width = int(descriptor.get("width") or 0)
        wanted_image_index = descriptor.get("image_index", descriptor.get("slide_index"))
        wanted_quality = str(descriptor.get("quality_label") or "")
        wanted_container = str(descriptor.get("container") or "").lower()
        wanted_watermark = descriptor.get("no_watermark")
        wanted_hd = descriptor.get("hd")
        # On TikTok/Snapchat, explicitly clean formats outrank stale format IDs.
        host = (urlparse(str(original_url)).hostname or "").lower()
        if any(host == domain or host.endswith("." + domain)
               for domain in ("tiktok.com", "snapchat.com")):
            clean_candidates = [item for item in formats if item.get("no_watermark") is True]
            if clean_candidates:
                formats = clean_candidates

        def provider_of(item):
            return str(item.get("provider") or fallback.get("_zyro_provider")
                       or fallback.get("id") or fallback.get("_zyro_fallback") or "")

        def same_flags(item):
            for key, wanted in (("no_watermark", wanted_watermark), ("hd", wanted_hd)):
                if wanted is not None and item.get(key) is not None and bool(item.get(key)) != bool(wanted):
                    return False
            return True

        exact = [item for item in formats
                 if wanted_id and str(item.get("format_id") or "") == wanted_id
                 and (not wanted_provider or provider_of(item) == wanted_provider)]
        if exact:
            chosen = exact[0]
        elif media_type == "image" and wanted_image_index is not None:
            indexed = [item for item in formats
                       if int(item.get("image_index", item.get("slide_index", -1))) == int(wanted_image_index)]
            if indexed:
                chosen = sorted(indexed, key=lambda item: (
                    abs(int(item.get("width") or 0) - wanted_width)
                    + abs(int(item.get("height") or 0) - wanted_height),
                    str(item.get("format_id") or "")))[0]
            else:
                return _fresh_resolution_failure(
                    "The selected carousel image is no longer available.", original_url, provider_status)
        else:
            strict = [item for item in formats
                      if (not wanted_height or int(item.get("height") or 0) == wanted_height)
                      and (not wanted_quality or _format_quality_label(item) == wanted_quality)
                      and (not wanted_container or str(item.get("ext") or "").lower() == wanted_container)
                      and same_flags(item)]
            candidates = strict or [item for item in formats if same_flags(item)]
            if not candidates:
                return _fresh_resolution_failure(
                    "No safe format match remains for the selected media type.", original_url, provider_status)
            def distance(item):
                height = int(item.get("height") or 0)
                height_delta = abs(height - wanted_height) if wanted_height and height else (0 if not wanted_height else 10**9)
                quality_penalty = 0 if not wanted_quality or _format_quality_label(item) == wanted_quality else 1
                container_penalty = 0 if not wanted_container or str(item.get("ext") or "").lower() == wanted_container else 1
                return (quality_penalty, height_delta, container_penalty, str(item.get("format_id") or ""))
            chosen = sorted(candidates, key=distance)[0]

        fresh_url = str(chosen.get("url") or "")
        parsed = urlparse(fresh_url)
        if parsed.scheme != "https" or not parsed.hostname:
            return _fresh_resolution_failure(
                "The provider returned an invalid media URL.", original_url, provider_status)
        headers = dict(chosen.get("http_headers") or {})
        headers["User-Agent"] = DESKTOP_CHROME_UA
        headers.setdefault("Referer", str(original_url))
        ext = str(chosen.get("ext") or "").lower()
        allowed_ext = {"mp4", "m4v", "mov", "webm", "mkv", "m4a", "mp3", "aac", "ogg",
                       "opus", "wav", "jpg", "jpeg", "png", "webp", "gif", "avif", "heic"}
        if ext not in allowed_ext:
            ext = "mp4" if media_type in ("video", "audio") else "jpg"
        duration = float(chosen.get("duration") or fallback.get("duration") or 0)
        bitrate = float(chosen.get("tbr") or chosen.get("abr") or 0)
        estimated = _estimated_size_bytes(chosen, duration)
        return json.dumps({
            "ok": True, "source": "fallback_adapter", "fresh_url": fresh_url,
            "headers": headers, "matched_format_id": str(chosen.get("format_id") or ""),
            "media_type": media_type, "container": ext,
            "actual_request_handler": "curl_cffi", "estimated_bytes": estimated,
            "provider": provider_of(chosen),
            "provider_http_status": provider_status,
            "extract_audio_from_video": extract_audio_from_video,
        }, sort_keys=True)
    except Exception as exc:
        data = _capture_python_exception(exc, "fresh_url_resolution", original_url)
        return json.dumps({
            "ok": False, "error": "FORMAT_NO_LONGER_AVAILABLE",
            "message": data.get("final_failure_reason") or _sanitize_exception_message(exc),
            "provider_http_status": data.get("provider_http_status", "unknown"),
            "python_traceback_frames": data.get("python_traceback_frames", []),
        }, sort_keys=True)

def execute(url, output_template, cli_flags, progress_callback=None):
    """
    Execute a yt-dlp download.

    Args:
        url: video URL string
        output_template: yt-dlp output path template or None
        cli_flags: Java String[] / list of CLI flag strings (without URL)
        progress_callback: Java DownloadProgressCallback or None

    Returns:
        int exit code (0 = success)
    """
    try:
        return _run(url, output_template, cli_flags, progress_callback=progress_callback)
    except Exception as exc:
        _capture_python_exception(exc, "media_download", url)
        raise


def execute_debug(url, output_template, cli_flags,
                  log_callback=None,
                  progress_callback=None):
    """
    Like execute but forwards ALL yt-dlp log lines to log_callback.
    Use for debugging integration issues.
    """
    opts = normalize_ytdlp_options(_cli_to_opts(cli_flags or []))
    _apply_provider_impersonation(url, opts)
    _apply_youtube_client_fallbacks(url, opts)
    _apply_x_api_preference(url, opts)
    opts["retries"] = 0
    opts["fragment_retries"] = 0
    opts["extractor_retries"] = 0
    if output_template:
        opts['outtmpl'] = output_template
    if log_callback is not None:
        class _Logger:
            def debug(self, msg):
                log_callback.onLog('DEBUG' if msg.startswith('[debug]') else 'INFO', msg)
            def warning(self, msg):
                log_callback.onLog('WARNING', msg)
            def error(self, msg):
                log_callback.onLog('ERROR', msg)
        opts['logger'] = _Logger()
    if progress_callback is not None:
        def _hook(d):
            if d['status'] == 'downloading':
                try:
                    pct = float(d.get('_percent_str', '0.0%').strip().replace('%', ''))
                    eta = int(d.get('eta') or 0)
                    line = d.get('_default_template', '')
                    progress_callback.onProgressUpdate(pct, eta, line)
                except Exception:
                    pass
        opts['progress_hooks'] = [_hook]
    try:
        with _youtube_dl(opts) as ydl:
            return ydl.download([url])
    except Exception as exc:
        _capture_python_exception(exc, "debug_media_download", url)
        raise


# ---------------------------------------------------------------------------
# Internal implementation
# ---------------------------------------------------------------------------

def _apply_provider_impersonation(url, opts):
    """Require the pinned desktop Chrome transport for supported social providers."""
    from urllib.parse import urlsplit
    parsed_url = urlsplit(str(url))
    host = (parsed_url.hostname or "").lower()
    social_hosts = (
        "tiktok.com", "instagram.com", "facebook.com", "fb.watch",
        "twitter.com", "x.com", "snapchat.com", "threads.com", "threads.net",
        "youtube.com", "youtu.be", "youtube-nocookie.com", "googlevideo.com",
    )
    required = any(host == domain or host.endswith("." + domain) for domain in social_hosts)
    if not required:
        return
    try:
        import curl_cffi  # noqa: F401
        from curl_cffi import requests as curl_requests  # noqa: F401
        from yt_dlp.networking._curlcffi import CurlCFFIRH
        from yt_dlp.networking.impersonate import ImpersonateTarget
        target = to_impersonate_target(DEFAULT_IMPERSONATE_TARGET)
        if target is None or not any(
            target in supported_target
            for supported_target in CurlCFFIRH._SUPPORTED_IMPERSONATE_TARGET_MAP
        ):
            raise RuntimeError("Required curl_cffi target unavailable: " + DEFAULT_IMPERSONATE_TARGET)
        opts["impersonate"] = target
        headers = dict(opts.get("http_headers") or {})
        headers["User-Agent"] = DESKTOP_CHROME_UA
        headers.setdefault("Accept-Language", "en-US,en;q=0.9")
        if "instagram.com" in host:
            headers["Referer"] = "https://www.instagram.com/"
            headers["Origin"] = "https://www.instagram.com"
        elif any(domain in host for domain in ("youtube.com", "youtu.be", "googlevideo.com")):
            headers.setdefault("Referer", "https://www.youtube.com/")
        elif "tiktok.com" in host:
            headers.setdefault("Referer", "https://www.tiktok.com/")
        elif "facebook.com" in host or "fb.watch" in host:
            headers.setdefault("Referer", "https://www.facebook.com/")
        elif "threads" in host:
            headers.setdefault("Referer", "https://www.threads.com/")
        elif "snapchat.com" in host:
            headers.setdefault("Referer", "https://www.snapchat.com/")
        elif "x.com" in host or "twitter.com" in host:
            headers.setdefault("Referer", "https://x.com/")
        opts["http_headers"] = headers
        print(
            "ZYRO_IMPERSONATION active_request_handler=curl_cffi "
            f"native_requests=loaded target={DEFAULT_IMPERSONATE_TARGET} provider={host}"
        )
    except Exception as exc:
        raise RuntimeError(
            "Required curl_cffi impersonation unavailable: "
            + type(exc).__name__ + ": " + str(exc)[:200]
        ) from exc

def _run(url, output_template, cli_flags, progress_callback):
    opts = _cli_to_opts(cli_flags or [])
    _apply_provider_impersonation(url, opts)
    _apply_youtube_client_fallbacks(url, opts)
    _apply_x_api_preference(url, opts)
    opts["retries"] = 0
    opts["fragment_retries"] = 0
    opts["extractor_retries"] = 0

    if output_template:
        opts['outtmpl'] = output_template

    if progress_callback is not None:
        def _hook(d):
            if d['status'] == 'downloading':
                try:
                    pct = float(
                        d.get('_percent_str', '0.0%').strip().replace('%', '')
                    )
                    eta = int(d.get('eta') or 0)
                    line = d.get('_default_template', '')
                    progress_callback.onProgressUpdate(pct, eta, line)
                except Exception:
                    pass
        opts['progress_hooks'] = [_hook]

    with _youtube_dl(opts) as ydl:
        return ydl.download([url])
