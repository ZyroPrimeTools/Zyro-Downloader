"""
Zyro Downloader embedded yt-dlp runner (Chaquopy / Python 3.14).
"""
import importlib.metadata
import json
import platform
import yt_dlp


def runtime_diagnostics():
    """Return safe, non-secret runtime/package/impersonation diagnostics."""
    result = {
        "python_version": platform.python_version(),
        "yt_dlp_version": "",
        "curl_cffi_available": False,
        "curl_cffi_version": "",
        "curl_cffi_error": "",
        "impersonate_api_available": False,
        "impersonate_target_checks": {},
    }
    try:
        from yt_dlp.version import __version__ as ytdlp_version
        result["yt_dlp_version"] = ytdlp_version
    except Exception as exc:
        result["yt_dlp_version"] = "unavailable: " + type(exc).__name__

    try:
        import curl_cffi
        result["curl_cffi_available"] = True
        result["curl_cffi_version"] = (
            getattr(curl_cffi, "__version__", "") or
            importlib.metadata.version("curl_cffi")
        )
    except Exception as exc:
        result["curl_cffi_error"] = type(exc).__name__ + ": " + str(exc)[:240]

    try:
        from yt_dlp.networking.impersonate import ImpersonateTarget
        result["impersonate_api_available"] = True
        for target in ("chrome", "chrome-120", "safari"):
            try:
                parsed = ImpersonateTarget.from_str(target)
                result["impersonate_target_checks"][target] = (
                    "parsed" if parsed is not None else "unavailable"
                )
            except Exception as exc:
                result["impersonate_target_checks"][target] = (
                    "unavailable: " + type(exc).__name__
                )
    except Exception as exc:
        result["impersonate_error"] = type(exc).__name__ + ": " + str(exc)[:240]
    return result


def runtime_diagnostics_json():
    return json.dumps(runtime_diagnostics(), sort_keys=True)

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
    '--restrict-filenames':  ('restrictfilenames',    False),
    '--newline':             ('newline',              False),
    '--no-playlist':         ('noplaylist',           False),
    '-F':                    ('listformats',          False),
    '-x':                    ('_extract_audio',       False),
    '--extract-audio':       ('_extract_audio',       False),
    '--audio-format':        ('_audio_format',        True),
    '--audio-quality':       ('_audio_quality',       True),
    '--write-sub':           ('writesubtitles',       False),
    '--sub-lang':            ('subtitleslangs',       True),
    '--merge-output-format': ('merge_output_format',  True),
    '--extractor-args':       ('_extractor_args',       True),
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
    return _run(url, output_template, cli_flags, progress_callback=progress_callback)


def execute_debug(url, output_template, cli_flags,
                  log_callback=None,
                  progress_callback=None):
    """
    Like execute but forwards ALL yt-dlp log lines to log_callback.
    Use for debugging integration issues.
    """
    opts = _cli_to_opts(cli_flags or [])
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
    with yt_dlp.YoutubeDL(opts) as ydl:
        return ydl.download([url])


# ---------------------------------------------------------------------------
# Internal implementation
# ---------------------------------------------------------------------------

def _run(url, output_template, cli_flags, progress_callback):
    opts = _cli_to_opts(cli_flags or [])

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

    with yt_dlp.YoutubeDL(opts) as ydl:
        return ydl.download([url])
