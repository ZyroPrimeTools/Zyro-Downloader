"""Deterministic provider response parsers and curl_cffi-backed metadata fallbacks.

The parsers accept captured response bodies so CI never depends on platform egress.
Network adapters are best-effort, single-attempt and never log credentials.
"""
import base64
import html
import json
import re
from html.parser import HTMLParser
from urllib.parse import urljoin, urlparse, urlencode

UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/152.0.0.0 Safari/537.36")
REFERERS = {
    "tiktok": "https://www.tiktok.com/",
    "facebook": "https://www.facebook.com/",
    "snapchat": "https://www.snapchat.com/",
    "x": "https://x.com/",
    "threads": "https://www.threads.com/",
    "instagram": "https://www.instagram.com/",
}
CDN_SUFFIXES = (
    "tikcdn.io", "tiktokcdn.com", "tiktokcdn-us.com", "byteoversea.com",
    "ibytedtos.com", "muscdn.com", "fbcdn.net", "fbsbx.com", "sc-cdn.net",
    "cdninstagram.com", "snapkit.com", "snapsave.app", "snapwc.com",
    "ssstik.io", "snaptik.app", "twimg.com", "threads.net", "threads.com",
)

class _HTML(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.links, self.images, self.inputs, self.forms, self.text = [], [], [], [], []
        self.meta, self.video_sources = [], []
        self._form = None
    def handle_starttag(self, tag, attrs):
        a = {str(k).lower(): (v or "") for k, v in attrs}
        tag = tag.lower()
        if tag == "meta":
            self.meta.append(a)
        elif tag in ("video", "source"):
            for key in ("src", "data-src", "data-video-url"):
                if a.get(key):
                    self.video_sources.append(a[key])
        elif tag == "a" and a.get("href"):
            self.links.append((a["href"], " ".join((a.get("class",""), a.get("title",""), a.get("aria-label",""), a.get("download","")))))
        elif tag == "img" and a.get("src"):
            self.images.append(a["src"])
        elif tag == "input":
            self.inputs.append(a)
        elif tag == "form":
            self.forms.append(a)
    def handle_data(self, data):
        if data and data.strip():
            self.text.append(data.strip())

def _safe_url(value, base="", extra=()):
    if not isinstance(value, str) or not value.strip():
        return ""
    value = html.unescape(value.strip()).replace("\\/", "/").replace("&amp;", "&")
    absolute = urljoin(base or "https://example.invalid/", value)
    p = urlparse(absolute)
    host = (p.hostname or "").lower()
    allowed = CDN_SUFFIXES + tuple(extra)
    if p.scheme != "https" or not any(host == d or host.endswith("." + d) for d in allowed):
        return ""
    return absolute

def _format(url, ident, ext="mp4", image=False, audio=False, referer=""):
    valid_exts = {"mp4", "m4v", "mov", "webm", "mkv", "m4a", "mp3", "aac",
                  "ogg", "opus", "wav", "jpg", "jpeg", "png", "webp", "gif", "avif", "heic"}
    ext = str(ext or "").lower().lstrip(".")
    if ext not in valid_exts:
        # Provider payloads sometimes place opaque labels in the container field.
        # Recover the real container from the validated media URL path instead.
        leaf = urlparse(str(url or "")).path.rsplit("/", 1)[-1]
        candidate = leaf.rsplit(".", 1)[-1].lower() if "." in leaf else ""
        ext = candidate if candidate in valid_exts else ("jpg" if image else "mp3" if audio else "mp4")
    ident = re.sub(r"[^A-Za-z0-9._+-]", "-", str(ident or "provider-format")).strip("-")[:80]
    if not ident:
        ident = "provider-format"
    item = {"format_id": ident, "url": url, "ext": ext, "container": ext,
            "vcodec": "none" if image or audio else "unknown",
            "acodec": "none" if image else ("mp3" if audio else "unknown"),
            "http_headers": {"User-Agent": UA, "Referer": referer} if referer else {"User-Agent": UA}}
    return item

def _info(title, formats, source, thumbnail=""):
    if not formats:
        return None
    return {"title": html.unescape(title or "Social media media"),
            "thumbnail": thumbnail, "formats": formats, "_zyro_fallback": source}

def parse_html_links(body, base, source, referer, image_hosts=()):
    p = _HTML(); p.feed(body or "")
    formats = []
    seen = set()
    for raw, label in p.links:
        url = _safe_url(raw, base, image_hosts)
        if not url or url in seen: continue
        seen.add(url)
        lower = (label + " " + url).lower()
        image = bool(re.search(r"slide|photo|image|\.jpe?g|\.png|\.webp", lower))
        audio = bool(re.search(r"audio|music|\.mp3", lower))
        ext = "mp3" if audio else ("jpg" if image else "mp4")
        ident = ("image" if image else "audio" if audio else "video") + "-" + str(len(formats)+1)
        formats.append(_format(url, ident, ext, image, audio, referer))
    for raw in p.images:
        url = _safe_url(raw, base, image_hosts)
        if url and url not in seen:
            seen.add(url); formats.append(_format(url, "image-"+str(len(formats)+1), "jpg", True, False, referer))
    title = " ".join(p.text[:8])
    thumb = _safe_url(p.images[0], base, image_hosts) if p.images else ""
    return _info(title, formats, source, thumb)

def _decode_slide_payload(value):
    if not value: return []
    try:
        raw = base64.b64decode(value + "=" * (-len(value) % 4)).decode("utf-8")
        data = json.loads(raw)
    except Exception:
        try: data = json.loads(value)
        except Exception: return []
    if isinstance(data, dict):
        data = data.get("slides") or data.get("urls") or data.get("slide_download_urls") or data.get("slide_image_urls") or []
    if isinstance(data, str): data = [data]
    return [x if isinstance(x, str) else (x.get("url") or x.get("src") or "") for x in data if isinstance(x, (str,dict))]

def parse_ssstik(body, base="https://ssstik.io/abc?url=dl"):
    p = _HTML(); p.feed(body or "")
    info = parse_html_links(body, base, "ssstik_htmx", REFERERS["tiktok"])
    formats = list((info or {}).get("formats", []))
    for match in re.finditer(r'(?is)(?:slides_data|slide_download_urls|slide_image_urls)\s*[=:]\s*["\']([^"\']+)["\']', body or ""):
        for index, raw in enumerate(_decode_slide_payload(match.group(1))):
            url = _safe_url(raw, base)
            if url: formats.append(_format(url, "ssstik-slide-"+str(index+1), "jpg", True, False, REFERERS["tiktok"]))
    return _info((info or {}).get("title","TikTok media"), formats, "ssstik_htmx", (info or {}).get("thumbnail",""))

def unpack_dean_edwards(source):
    """Unpack common Dean Edwards P.A.C.K.E.R. output without eval/JS execution."""
    pattern = re.compile(r"\}\s*\(\s*(['\"])(.*?)\1\s*,\s*(\d+)\s*,\s*(\d+)\s*,\s*(['\"])(.*?)\5\.split\(['\"]\|['\"]\)", re.S)
    m = pattern.search(source or "")
    if not m: return source or ""
    payload, radix, count, words = m.group(2), int(m.group(3)), int(m.group(4)), m.group(6).split("|")
    def token(n):
        chars = "0123456789abcdefghijklmnopqrstuvwxyz"
        out = ""
        while n:
            n, rem = divmod(n, radix); out = chars[rem] + out
        return out or "0"
    for i in range(count-1, -1, -1):
        key = token(i)
        if i < len(words) and words[i]:
            payload = re.sub(r"\b"+re.escape(key)+r"\b", lambda _: words[i], payload)
    return payload.replace(r'\\\"', '"').replace(r"\\'", "'")

def parse_snaptik(body):
    unpacked = unpack_dean_edwards(body or "")
    return parse_html_links(unpacked, "https://snaptik.app/", "snaptik_packed_html", "https://snaptik.app/")

def parse_savett(payload):
    body = payload
    title = "TikTok media"
    if isinstance(payload, (dict,list)):
        data = payload.get("data") if isinstance(payload,dict) else payload
        if isinstance(data, str): body = data
        elif isinstance(data, dict):
            title = data.get("title") or title
            body = data.get("html") or data.get("content") or data.get("data") or ""
    info = parse_html_links(str(body or ""), "https://savett.cc/", "savett_ajax", REFERERS["tiktok"])
    if info: info["title"] = title if title != "TikTok media" else info["title"]
    return info

def parse_musicdown(body):
    return parse_html_links(body, "https://musicaldown.com/download", "musicdown_html", REFERERS["tiktok"])

def parse_fdown(body):
    return parse_html_links(body, "https://fdown.net/download.php", "fdown_html", REFERERS["facebook"])

def parse_snapsave(body):
    return parse_html_links(body, "https://snapsave.app/action.php?lang=en", "snapsave_html", REFERERS["facebook"])

def parse_snapwc(body, base="https://snapwc.com/facebook"):
    if isinstance(body, (dict,list)):
        body = json.dumps(body)
    return parse_html_links(str(body or ""), base, "snapwc_html", REFERERS["facebook"])

def _json_blobs(text):
    out = []
    for raw in re.findall(r'(?is)<script[^>]+id=["\']__NEXT_DATA__["\'][^>]*>(.*?)</script>', text or ""):
        try: out.append(json.loads(html.unescape(raw)))
        except Exception: pass
    for raw in re.findall(r'(?is)self\.__next_f\.push\(\[\s*\d+\s*,\s*("(?:\\.|[^"\\])*")\s*\]\)', text or ""):
        try:
            chunk = json.loads(raw)
            for candidate in re.findall(r'\{[^{}]{0,12000}\}', chunk):
                try: out.append(json.loads(candidate))
                except Exception: pass
            out.append(chunk)
        except Exception: pass
    return out

def _walk(obj):
    if isinstance(obj, dict):
        yield obj
        for v in obj.values(): yield from _walk(v)
    elif isinstance(obj, list):
        for v in obj: yield from _walk(v)

def parse_snapchat(body, page_url):
    p = _HTML(); p.feed(body or "")
    title = "Snapchat Spotlight"
    formats = []
    candidates = []
    raw_clean_candidates = set()
    audio_candidates = []
    raw_id = ""
    original = html.unescape(body or "")
    decoded = original
    # Next.js Flight chunks are JSON strings that may themselves contain escaped JSON.
    for _ in range(4):
        decoded = decoded.replace('\\\\"', '"').replace('\\"', '"').replace(r"\\u0026", "&")
    blobs = _json_blobs(original) + _json_blobs(decoded)
    for obj in blobs:
        for item in _walk(obj):
            if not isinstance(item, dict):
                continue
            if item.get("rawSnapId") and not raw_id:
                raw_id = str(item.get("rawSnapId"))
            for key in ("videoUrl", "video_url"):
                value = item.get(key)
                if isinstance(value, str):
                    candidates.append(value)
                    raw_clean_candidates.add(value)
            for key in ("audioUrl", "audio_url", "audioSrc", "audio_src"):
                value = item.get(key)
                if isinstance(value, str):
                    audio_candidates.append(value)
                elif isinstance(value, list):
                    audio_candidates.extend(v for v in value if isinstance(v, str))
    for source in (original, decoded):
        audio_candidates.extend(re.findall(
            r"""(?is)["'](?:audioUrl|audio_url|audioSrc|audio_src)["']\s*:\s*["']([^"']+)""",
            source,
        ))
        for raw in re.findall(r"""(?is)["'](?:videoUrl|video_url)["']\s*:\s*["']([^"']+)""", source):
            candidates.append(raw)
            raw_clean_candidates.add(raw)
        if not raw_id:
            match = re.search(r"""(?is)["']rawSnapId["']\s*:\s*["']([^"']+)""", source)
            if match:
                raw_id = match.group(1)
    for key in ("og:video", "og:video:secure_url", "og:image"):
        m = re.search(r"""(?is)<meta[^>]+(?:property|name)=["']"""+re.escape(key)+r"""["'][^>]+content=["']([^"']+)""", original)
        if m:
            if key.startswith("og:video"):
                candidates.insert(0, m.group(1))
            else:
                u = _safe_url(m.group(1), page_url)
                if u:
                    formats.append(_format(u, "snapchat-og-image", "jpg", True, False, REFERERS["snapchat"]))
    seen = set()
    for raw in candidates:
        u = _safe_url(raw, page_url)
        if u and u not in seen:
            seen.add(u)
            fmt = _format(u, "snapchat-spotlight", "mp4", False, False, REFERERS["snapchat"])
            # A raw videoUrl in Spotlight page JSON points at the original CDN media asset.
            if raw in raw_clean_candidates:
                fmt["no_watermark"] = True
            formats.insert(0, fmt)
    audio_seen = set()
    for raw in audio_candidates:
        u = _safe_url(raw, page_url)
        if not u or u in audio_seen:
            continue
        audio_seen.add(u)
        path_ext = urlparse(u).path.rsplit(".", 1)
        ext = path_ext[-1].lower() if len(path_ext) == 2 else "m4a"
        if ext not in {"m4a", "mp3", "aac", "ogg", "opus", "wav"}:
            ext = "m4a"
        audio = _format(u, "snapchat-audio-" + str(len(audio_seen)), ext,
                        False, True, REFERERS["snapchat"])
        audio["no_watermark"] = True
        formats.append(audio)
    info = _info(title, formats, "snapchat_next_data")
    if info and raw_id:
        info["id"] = raw_id
    return info

def parse_x_syndication(payload):
    if isinstance(payload,str):
        try: payload=json.loads(payload)
        except Exception: return None
    if not isinstance(payload,dict): return None
    formats=[]
    video=payload.get("video") or (payload.get("legacy") or {}).get("extended_entities",{}).get("media",[])
    if isinstance(video,dict):
        for i,var in enumerate((video.get("variants") or [])):
            u=_safe_url(var.get("src") or var.get("url") or "")
            if u: formats.append(_format(u,"x-video-"+str(i+1),"mp4",False,False,REFERERS["x"]))
    photos=payload.get("photos") or []
    media_details=payload.get("mediaDetails") or (payload.get("extended_entities") or {}).get("media") or []
    for item in media_details:
        video_info=item.get("video_info") or {}
        for index, variant in enumerate(video_info.get("variants") or []):
            u=_safe_url(variant.get("url") or "")
            if u: formats.append(_format(u,"x-video-"+str(index+1),"mp4",False,False,REFERERS["x"]))
        photo_url=item.get("media_url_https") or item.get("media_url")
        if photo_url:
            u=_safe_url(photo_url)
            if u: formats.append(_format(u,"x-photo-"+str(len(formats)+1),"jpg",True,False,REFERERS["x"]))
    for i,item in enumerate(photos):
        u=_safe_url(item.get("url") or item.get("src") or "")
        if u: formats.append(_format(u,"x-photo-"+str(i+1),"jpg",True,False,REFERERS["x"]))
    if not formats:
        card=payload.get("card") or {}
        for index, item in enumerate(_walk(card)):
            raw=item.get("image_value") or item.get("media_url_https") or ""
            if isinstance(raw,str) and raw.startswith("{"):
                try:
                    raw=json.loads(raw).get("url") or json.loads(raw).get("media_url_https") or ""
                except Exception: pass
            u=_safe_url(raw)
            if u: formats.append(_format(u,"x-card-image-"+str(index+1),"jpg",True,False,REFERERS["x"]))
        for item in _walk(card):
            raw=item.get("unified_card") or item.get("unified_card_value")
            if isinstance(raw,str):
                try: raw=json.loads(raw)
                except Exception: continue
            if isinstance(raw,dict):
                for media in (raw.get("media_entities") or {}).values() if isinstance(raw.get("media_entities"),dict) else (raw.get("media_entities") or []):
                    if not isinstance(media,dict): continue
                    for variant in (media.get("video_info") or {}).get("variants") or []:
                        u=_safe_url(variant.get("url") or "")
                        if u: formats.append(_format(u,"x-unified-video-"+str(len(formats)+1),"mp4",False,False,REFERERS["x"]))
                    raw_image=media.get("media_url_https") or media.get("url")
                    u=_safe_url(raw_image or "")
                    if u: formats.append(_format(u,"x-unified-image-"+str(len(formats)+1),"jpg",True,False,REFERERS["x"]))
    return _info(payload.get("text") or payload.get("full_text") or "X post",formats,"x_syndication")

def parse_threads(body, page_url):
    p = _HTML(); p.feed(body or "")
    formats = []
    for obj in _json_blobs(body or ""):
        for item in _walk(obj):
            for v in item.get("video_versions") or []:
                u = _safe_url(v.get("url") or "", page_url)
                if u:
                    formats.append(_format(u, "threads-video", "mp4", False, False, REFERERS["threads"]))
            raw_video = item.get("video_url") or item.get("videoUrl")
            u = _safe_url(raw_video or "", page_url)
            if u:
                formats.append(_format(u, "threads-video-embedded", "mp4", False, False, REFERERS["threads"]))
            candidates = (item.get("image_versions2") or {}).get("candidates") or []
            image_values = [item.get("display_url"), item.get("image_url")]
            image_values.extend(v.get("url") for v in candidates if isinstance(v, dict))
            for i, raw_image in enumerate(image_values):
                u = _safe_url(raw_image or "", page_url)
                if u:
                    formats.append(_format(u, "threads-image-" + str(len(formats) + i + 1),
                                           "jpg", True, False, REFERERS["threads"]))
    for meta in p.meta:
        key = (meta.get("property") or meta.get("name") or "").lower()
        raw = meta.get("content") or ""
        if key in ("og:video", "og:video:url", "og:video:secure_url", "twitter:player:stream"):
            u = _safe_url(raw, page_url)
            if u:
                formats.append(_format(u, "threads-og-video", "mp4", False, False, REFERERS["threads"]))
        elif key in ("og:image", "twitter:image"):
            u = _safe_url(raw, page_url)
            if u:
                formats.append(_format(u, "threads-og-image", "jpg", True, False, REFERERS["threads"]))
    for raw in p.video_sources:
        u = _safe_url(raw, page_url)
        if u:
            formats.append(_format(u, "threads-video-element", "mp4", False, False, REFERERS["threads"]))
    unique = {item["url"]: item for item in formats}
    return _info("Threads post", list(unique.values()), "threads_embedded_json")


def parse_instagram(body, page_url):
    p = _HTML(); p.feed(body or "")
    formats = []
    blobs = _json_blobs(body or "")
    try:
        direct_json = json.loads(body or "")
        if isinstance(direct_json, (dict, list)):
            blobs.append(direct_json)
    except Exception:
        pass
    for obj in blobs:
        for item in _walk(obj):
            video_urls = []
            if item.get("video_url"):
                video_urls.append(item.get("video_url"))
            if item.get("videoUrl"):
                video_urls.append(item.get("videoUrl"))
            for version in item.get("video_versions") or []:
                if isinstance(version, dict):
                    video_urls.append(version.get("url") or "")
            for raw in video_urls:
                u = _safe_url(raw, page_url)
                if u:
                    fmt = _format(u, "instagram-progressive", "mp4", False, False, REFERERS["instagram"])
                    size = item.get("video_size") or item.get("filesize") or item.get("file_size")
                    if size:
                        try: fmt["filesize"] = int(size)
                        except (TypeError, ValueError): pass
                    bitrate = item.get("bitrate") or item.get("video_bitrate")
                    if bitrate:
                        try: fmt["tbr"] = float(bitrate) / 1000.0
                        except (TypeError, ValueError): pass
                    duration = item.get("video_duration") or item.get("duration")
                    if duration:
                        try: fmt["duration"] = float(duration)
                        except (TypeError, ValueError): pass
                    for dimension in ("width", "height"):
                        if item.get(dimension):
                            try: fmt[dimension] = int(item[dimension])
                            except (TypeError, ValueError): pass
                    formats.append(fmt)
            image_urls = []
            if item.get("display_url"):
                image_urls.append(item.get("display_url"))
            candidates = (item.get("image_versions2") or {}).get("candidates") or []
            image_urls.extend(v.get("url") or "" for v in candidates if isinstance(v, dict))
            for raw in image_urls:
                u = _safe_url(raw, page_url)
                if u:
                    formats.append(_format(u, "instagram-photo-" + str(len(formats) + 1),
                                           "jpg", True, False, REFERERS["instagram"]))
    for meta in p.meta:
        key = (meta.get("property") or meta.get("name") or "").lower()
        raw = meta.get("content") or ""
        if key in ("og:video", "og:video:url", "og:video:secure_url", "twitter:player:stream"):
            u = _safe_url(raw, page_url)
            if u:
                formats.append(_format(u, "instagram-og-video", "mp4", False, False, REFERERS["instagram"]))
        elif key in ("og:image", "twitter:image"):
            u = _safe_url(raw, page_url)
            if u:
                formats.append(_format(u, "instagram-og-image", "jpg", True, False, REFERERS["instagram"]))
    for raw in p.video_sources:
        u = _safe_url(raw, page_url)
        if u:
            formats.append(_format(u, "instagram-video-element", "mp4", False, False, REFERERS["instagram"]))
    unique = {item["url"]: item for item in formats}
    ordered = sorted(unique.values(), key=lambda item: 0 if item.get("vcodec") != "none" else 1)
    return _info("Instagram media", ordered, "instagram_fresh_page")

def _tweet_id(url):
    m=re.search(r'/(?:status|statuses)/(\d+)',str(url))
    return m.group(1) if m else ""

def _x_syndication(session,url):
    tweet_id=_tweet_id(url)
    if not tweet_id: return None
    try:
        from yt_dlp.extractor.twitter import TwitterBaseIE
        token=TwitterBaseIE(None)._generate_syndication_token(tweet_id)
        response=session.get("https://cdn.syndication.twimg.com/tweet-result",
            params={"id":tweet_id,"token":token},
            headers={"User-Agent":UA,"Referer":REFERERS["x"],"Accept":"application/json"},
            timeout=20)
        _record_provider_response(response, "x")
        if response.status_code!=200: return None
        info = parse_x_syndication(response.json())
        if info:
            info["id"] = tweet_id
            info["display_id"] = tweet_id
        return info
    except Exception:
        return None


def _x_fxtwitter(session, url):
    """Anonymous FxTwitter v2, then legacy route; no X cookies are sent to this host."""
    parts = [part for part in urlparse(str(url)).path.split("/") if part]
    tweet_id = _tweet_id(url)
    if not tweet_id or len(parts) < 3:
        return None
    handle = parts[0].lstrip("@")
    endpoints = [
        "https://api.fxtwitter.com/2/status/" + tweet_id,
        "https://api.fxtwitter.com/" + handle + "/status/" + tweet_id,
    ]
    headers = {
        "User-Agent": UA,
        "Referer": REFERERS["x"],
        "Accept": "application/json",
    }
    last_error = ""
    for endpoint in endpoints:
        try:
            try:
                response = session.get(endpoint, headers=headers, timeout=20)
            except Exception as curl_error:
                # Fresh standard-requests fallback: deliberately no session/cookie jar.
                import requests as plain_requests
                response = plain_requests.get(endpoint, headers=headers, timeout=20)
                last_error = type(curl_error).__name__
            _record_provider_response(response, "x_fxtwitter")
            if response.status_code == 0 or response.status_code >= 500:
                # Retry transient transport/server failures with a separate anonymous transport.
                try:
                    import requests as plain_requests
                    response = plain_requests.get(endpoint, headers=headers, timeout=20)
                    _record_provider_response(response, "x_fxtwitter_requests")
                except Exception as fallback_error:
                    last_error = "FxTwitter transport failure; requests " + type(fallback_error).__name__
                    continue
            if response.status_code != 200:
                last_error = "FxTwitter HTTP " + str(response.status_code)
                continue
            payload = response.json()
            if not isinstance(payload, dict) or int(payload.get("code") or 200) != 200:
                last_error = "FxTwitter API returned a non-success code"
                continue
            tweet = payload.get("status") or payload.get("tweet") or payload
            if not isinstance(tweet, dict):
                last_error = "FxTwitter response did not contain a post object"
                continue
            media = tweet.get("media") or {}
            if not isinstance(media, dict):
                media = {}
            formats = []
            for index, video in enumerate(media.get("videos") or []):
                if not isinstance(video, dict):
                    continue
                candidates = [video.get("url"), video.get("transcode_url")]
                candidates.extend(v.get("url") for v in video.get("formats") or [] if isinstance(v, dict))
                for raw in candidates:
                    u = _safe_url(raw or "")
                    if u:
                        fmt = _format(u, "x-fxtwitter-video-" + str(index + 1), "mp4",
                                      False, False, REFERERS["x"])
                        fmt["no_watermark"] = True
                        formats.append(fmt)
            external = media.get("external") or {}
            if isinstance(external, dict) and external.get("type") == "video":
                u = _safe_url(external.get("url") or "")
                if u:
                    formats.append(_format(u, "x-fxtwitter-external-video", "mp4",
                                           False, False, REFERERS["x"]))
            for index, photo in enumerate(media.get("photos") or []):
                if not isinstance(photo, dict):
                    continue
                u = _safe_url(photo.get("url") or photo.get("src") or "")
                if u:
                    formats.append(_format(u, "x-fxtwitter-photo-" + str(index + 1),
                                           "jpg", True, False, REFERERS["x"]))
            for index, item in enumerate(media.get("formats") or []):
                if not isinstance(item, dict):
                    continue
                u = _safe_url(item.get("url") or "")
                if not u:
                    continue
                ext = str(item.get("container") or "mp4").lower()
                if ext not in ("mp4", "webm", "m3u8"):
                    ext = "mp4"
                fmt = _format(u, "x-fxtwitter-format-" + str(index + 1), ext,
                              False, False, REFERERS["x"])
                fmt["tbr"] = item.get("bitrate") or 0
                formats.append(fmt)
            unique = {item["url"]: item for item in formats}
            if unique:
                _LAST_PROVIDER_DIAGNOSTICS["outcome"] = "media_parsed"
                info = _info(tweet.get("text") or tweet.get("full_text") or "X post",
                             list(unique.values()), "x_fxtwitter")
                info["id"] = tweet_id
                info["display_id"] = tweet_id
                return info
            last_error = "FxTwitter post returned no supported video or image URLs"
        except Exception as error:
            last_error = type(error).__name__ + ": " + str(error)[:180]
            continue
    _LAST_PROVIDER_DIAGNOSTICS["error"] = last_error or "FxTwitter endpoints returned no media"
    _LAST_PROVIDER_DIAGNOSTICS["outcome"] = "no_media"
    return None

def _load_cookiefile(session, cookiefile, request_url):
    """Load only host-matching Netscape cookies into the private CurlCFFI session."""
    if not cookiefile:
        return 0
    host = (urlparse(str(request_url)).hostname or "").lower()
    if not host:
        return 0
    loaded = 0
    try:
        with open(cookiefile, "r", encoding="utf-8", errors="replace") as source:
            for raw in source:
                line = raw.rstrip("\r\n")
                if not line:
                    continue
                if line.startswith("#HttpOnly_"):
                    line = line[len("#HttpOnly_"):]
                elif line.startswith("#"):
                    continue
                fields = line.split("\t")
                if len(fields) < 7:
                    continue
                domain, include_subdomains, path, secure, expires, name, value = fields[:7]
                domain = domain.lstrip(".").lower()
                if not domain or not name or "\n" in value or "\r" in value:
                    continue
                if host != domain and not (include_subdomains.upper() == "TRUE" and host.endswith("." + domain)):
                    continue
                try:
                    session.cookies.set(name, value, domain=domain, path=path or "/")
                    loaded += 1
                except Exception:
                    continue
    except (OSError, UnicodeError):
        return loaded
    return loaded


def _session():
    from curl_cffi import requests
    return requests.Session(impersonate="chrome-152")

def _token(html_body, name):
    m=re.search(r'(?is)<input[^>]+name=["\']'+re.escape(name)+r'["\'][^>]+value=["\']([^"\']+)',html_body or "")
    if m: return html.unescape(m.group(1))
    m=re.search(r'(?i)'+re.escape(name)+r'\s*:\s*["\']([\w-]+)',html_body or "")
    return m.group(1) if m else ""

_LAST_PROVIDER_DIAGNOSTICS = {"provider": "unknown", "http_status": "unknown", "outcome": "not_started", "error": ""}

def _record_provider_response(response, provider):
    global _LAST_PROVIDER_DIAGNOSTICS
    previous_host = _LAST_PROVIDER_DIAGNOSTICS.get("host", "")
    _LAST_PROVIDER_DIAGNOSTICS = {
        "provider": str(provider or "unknown"),
        "host": previous_host,
        "http_status": int(getattr(response, "status_code", 0) or 0) or "unknown",
        "outcome": "http_" + str(getattr(response, "status_code", "unknown")),
        "error": "",
    }
    return response

def last_provider_diagnostics():
    return dict(_LAST_PROVIDER_DIAGNOSTICS)

def _request_page(session,url,referer):
    response = session.get(url,headers={"User-Agent":UA,"Referer":referer,"Accept":"text/html,application/xhtml+xml"},timeout=20,allow_redirects=True)
    host = (urlparse(str(response.url)).hostname or "").lower()
    provider = next((name for name, domains in {
        "facebook": ("facebook.com", "fb.watch"), "snapchat": ("snapchat.com",),
        "threads": ("threads.net", "threads.com"), "instagram": ("instagram.com",),
        "x": ("x.com", "twitter.com"), "tiktok": ("tiktok.com",),
    }.items() if any(host == d or host.endswith("." + d) for d in domains)), "unknown")
    return _record_provider_response(response, provider)

def extract_provider_media(url,cookiefile=None,provider_hint=None):
    """Single-pass provider fallback; upstream failures are isolated and return None."""
    global _LAST_PROVIDER_DIAGNOSTICS
    _LAST_PROVIDER_DIAGNOSTICS = {"provider": "unknown", "http_status": "unknown", "outcome": "started", "error": ""}
    host=(urlparse(str(url)).hostname or "").lower().rstrip(".")
    provider=provider_hint or next((k for k,domains in {
        "tiktok":("tiktok.com","vm.tiktok.com","vt.tiktok.com"),
        "facebook":("facebook.com","fb.watch"),
        "snapchat":("snapchat.com","shortt.snapchat.com"),
        "threads":("threads.net","threads.com"),
        "instagram":("instagram.com",),
        "x":("x.com","twitter.com"),
    }.items() if any(host==d or host.endswith("." + d) for d in domains)),None)
    if provider not in ("tiktok","facebook","snapchat","threads","instagram","x"):
        _LAST_PROVIDER_DIAGNOSTICS = {"provider":"unknown","host":host,"http_status":"unknown","outcome":"unsupported_host","error":str(host)[:200]}
        return None
    _LAST_PROVIDER_DIAGNOSTICS = {"provider":provider,"host":host,"http_status":"unknown","outcome":"started","error":""}
    try:
        s=_session()
        _load_cookiefile(s, cookiefile, url)
        headers={"User-Agent":UA,"Referer":REFERERS[provider]}
        if provider=="tiktok":
            # SSSTik first; its token is single-use and scoped to the session.
            try:
                page=_request_page(s,"https://ssstik.io/en","https://ssstik.io/en")
                token=_token(page.text,"tt")
                if token:
                    h=dict(headers,**{"HX-Request":"true","HX-Target":"target","HX-Current-URL":"https://ssstik.io/en","Origin":"https://ssstik.io","Referer":"https://ssstik.io/en","Content-Type":"application/x-www-form-urlencoded"})
                    r=s.post("https://ssstik.io/abc?url=dl",data={"id":str(url),"locale":"en","tt":token},headers=h,timeout=25)
                    parsed=parse_ssstik(r.text)
                    if parsed:return parsed
                    redirect = r.headers.get("HX-Redirect") or r.headers.get("Location")
                    if not redirect:
                        trigger = r.headers.get("HX-Trigger", "")
                        try:
                            trigger_data = json.loads(trigger)
                            redirect = trigger_data.get("redirect") or trigger_data.get("url") or ""
                        except Exception: pass
                    if redirect:
                        follow = s.get(urljoin("https://ssstik.io/", redirect), headers=h, timeout=20, allow_redirects=True)
                        parsed = parse_ssstik(follow.text)
                        if parsed:return parsed
            except Exception: pass
            try:
                _request_page(s,"https://snaptik.app/en3","https://snaptik.app/")
                r=s.post("https://snaptik.app/abc2.php",data={"url":str(url)},headers=dict(headers,**{"Referer":"https://snaptik.app/","Origin":"https://snaptik.app"}),timeout=25)
                parsed=parse_snaptik(r.text)
                if parsed:return parsed
            except Exception: pass
            # MusicalDown uses a server-rendered hidden-field form rather than ajaxSearch.
            try:
                page=_request_page(s,"https://musicaldown.com/en","https://musicaldown.com/en")
                form=_HTML(); form.feed(page.text)
                fields={}
                for item in form.inputs:
                    name=item.get("name")
                    if name: fields[name]=str(url) if item.get("id")=="link_url" else item.get("value","")
                r=s.post("https://musicaldown.com/download",data=fields,headers={"User-Agent":UA,"Referer":"https://musicaldown.com/en","Origin":"https://musicaldown.com"},timeout=25,allow_redirects=True)
                parsed=parse_musicdown(r.text)
                if parsed:return parsed
            except Exception: pass
            for root in ("https://savett.cc/en1/","https://savett.cc/en/"):
                try:
                    page=_request_page(s,root,root)
                    token=_token(page.text,"cftoken")
                    if not token: continue
                    r=s.post("https://savett.cc/api/ajaxSearch",data={"q":str(url),"lang":"en","cftoken":token},headers=headers,timeout=25)
                    parsed=parse_savett(r.json() if "json" in (r.headers.get("content-type","")) else r.text)
                    if parsed:return parsed
                except Exception: continue
        elif provider=="facebook":
            try:
                _request_page(s,"https://fdown.net/","https://fdown.net/")
                r=s.post("https://fdown.net/download.php",data={"URL":str(url)},headers=dict(headers,**{"Referer":"https://fdown.net/","Origin":"https://fdown.net"}),timeout=25)
                _record_provider_response(r, "facebook")
                parsed=parse_fdown(r.text)
                if parsed:return parsed
            except Exception: pass
            try:
                r=s.post("https://snapsave.app/action.php?lang=en",data={"url":str(url)},headers=dict(headers,**{"Referer":"https://snapsave.app/","Origin":"https://snapsave.app"}),timeout=25)
                _record_provider_response(r, "facebook")
                parsed=parse_snapsave(r.text)
                if parsed:return parsed
            except Exception: pass
            try:
                page=_request_page(s,"https://snapwc.com/facebook","https://snapwc.com/")
                form=_HTML(); form.feed(page.text)
                action=next((f.get("action") for f in form.forms if f.get("action")),"https://snapwc.com/facebook")
                endpoint=urljoin("https://snapwc.com/",action)
                r=s.post(endpoint,data={"url":str(url)},headers=headers,timeout=25)
                _record_provider_response(r, "facebook")
                parsed=parse_snapwc(r.json() if "json" in r.headers.get("content-type","") else r.text,endpoint)
                if parsed:return parsed
            except Exception: pass
        elif provider=="snapchat":
            page_url=str(url)
            if host=="shortt.snapchat.com":
                first=s.get(page_url,headers=headers,timeout=20,allow_redirects=True); page_url=first.url
            r=_request_page(s,page_url,REFERERS["snapchat"])
            parsed=parse_snapchat(r.text,page_url)
            if parsed:return parsed
            if r.status_code==403: raise RuntimeError("Snapchat HTTP 403")
        elif provider=="x":
            # These are public endpoints. An empty or expired cookie-file path
            # must not disable anonymous fallback; the session cookie jar remains
            # domain-scoped by CurlCFFI and will not forward X cookies to FxTwitter.
            parsed=_x_syndication(s,str(url))
            if parsed:return parsed
            parsed=_x_fxtwitter(s,str(url))
            if parsed:return parsed
        elif provider=="threads":
            r=_request_page(s,str(url),REFERERS["threads"])
            parsed=parse_threads(r.text,r.url)
            if parsed:return parsed
            embed=url.rstrip("/")+"/embed"
            r=_request_page(s,embed,REFERERS["threads"])
            parsed=parse_threads(r.text,r.url)
            if parsed:return parsed
        elif provider=="instagram":
            r=_request_page(s,str(url),REFERERS["instagram"])
            parsed=parse_instagram(r.text,r.url)
            if parsed:return parsed
    except Exception as exc:
        # Keep a sanitized local reason; never persist request URLs, cookies or tokens.
        message = re.sub(r"https?://[^\s]+", "[URL_REDACTED]", str(exc or ""))
        message = re.sub(r"(?i)(cookie|authorization|token|session|sig|key)(\s*[:=]\s*)[^\s,;]+", r"\1\2[REDACTED]", message)
        _LAST_PROVIDER_DIAGNOSTICS = {
            "provider": provider, "http_status": _LAST_PROVIDER_DIAGNOSTICS.get("http_status", "unknown"),
            "outcome": type(exc).__name__, "error": message[:300],
        }
        print("ZYRO_PROVIDER_FALLBACK unavailable: "+type(exc).__name__)
    return None
