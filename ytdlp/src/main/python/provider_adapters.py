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
        self._form = None
    def handle_starttag(self, tag, attrs):
        a = {str(k).lower(): (v or "") for k, v in attrs}
        tag = tag.lower()
        if tag == "a" and a.get("href"):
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
    # Embedded JSON often leaves "\\u0026" and "\\/" escapes inside CDN URLs.
    value = html.unescape(value.strip())
    value = re.sub(r"\\+u0026", "&", value)
    value = re.sub(r"\\+/", "/", value)
    absolute = urljoin(base or "https://example.invalid/", value)
    p = urlparse(absolute)
    host = (p.hostname or "").lower()
    allowed = CDN_SUFFIXES + tuple(extra)
    if p.scheme != "https" or not any(host == d or host.endswith("." + d) for d in allowed):
        return ""
    return absolute

def _format(url, ident, ext="mp4", image=False, audio=False, referer=""):
    item = {"format_id": ident, "url": url, "ext": ext,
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
    for source in (original, decoded):
        for raw in re.findall(r"""(?is)["'](?:videoUrl|video_url)["']\s*:\s*["']([^"']+)""", source):
            candidates.append(raw)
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
            formats.insert(0, _format(u, "snapchat-spotlight", "mp4", False, False, REFERERS["snapchat"]))
    info = _info(title, formats, "snapchat_next_data")
    if info and raw_id:
        info["id"] = raw_id
    return info

def _x_video(url, variant, index, prefix="x-video-"):
    """MP4 variants only: an HLS playlist saved as .mp4 is not a playable file."""
    kind = str(variant.get("type") or variant.get("content_type") or "").lower()
    if "mpegurl" in kind or urlparse(url).path.lower().endswith(".m3u8"):
        return None
    item = _format(url, prefix + str(index), "mp4", False, False, REFERERS["x"])
    size = re.search(r"/(\d{2,5})x(\d{2,5})/", url)
    if size:
        item["width"], item["height"] = int(size.group(1)), int(size.group(2))
    if isinstance(variant.get("bitrate"), (int, float)):
        item["tbr"] = variant["bitrate"] / 1000
    return item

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
            item = _x_video(u, var, i+1) if u else None
            if item: formats.append(item)
    photos=payload.get("photos") or []
    media_details=payload.get("mediaDetails") or (payload.get("extended_entities") or {}).get("media") or []
    for item in media_details:
        video_info=item.get("video_info") or {}
        for index, variant in enumerate(video_info.get("variants") or []):
            u=_safe_url(variant.get("url") or "")
            video_item = _x_video(u, variant, len(formats)+1) if u else None
            if video_item: formats.append(video_item)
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
                        video_item = _x_video(u, variant, len(formats)+1, "x-unified-video-") if u else None
                        if video_item: formats.append(video_item)
                    raw_image=media.get("media_url_https") or media.get("url")
                    u=_safe_url(raw_image or "")
                    if u: formats.append(_format(u,"x-unified-image-"+str(len(formats)+1),"jpg",True,False,REFERERS["x"]))
    unique = {}
    for item in formats:
        unique.setdefault(item["url"], item)
    formats = list(unique.values())
    return _info(payload.get("text") or payload.get("full_text") or "X post",formats,"x_syndication")

def parse_threads(body, page_url):
    p = _HTML(); p.feed(body or "")
    formats=[]
    for obj in _json_blobs(body or ""):
        for item in _walk(obj):
            for v in item.get("video_versions") or []:
                u=_safe_url(v.get("url") or "",page_url)
                if u: formats.append(_format(u,"threads-video","mp4",False,False,REFERERS["threads"]))
            cand=(item.get("image_versions2") or {}).get("candidates") or []
            for i,v in enumerate(cand):
                u=_safe_url(v.get("url") or "",page_url)
                if u: formats.append(_format(u,"threads-image-"+str(i+1),"jpg",True,False,REFERERS["threads"]))
    meta = re.findall(r'(?is)<meta[^>]+property=["\']og:(video|image)["\'][^>]+content=["\']([^"\']+)',body or "")
    for kind,raw in meta:
        u=_safe_url(raw,page_url)
        if u: formats.append(_format(u,"threads-og-"+kind,"mp4" if kind=="video" else "jpg",kind=="image",False,REFERERS["threads"]))
    return _info("Threads post",formats,"threads_embedded_json")

def parse_instagram(body, page_url):
    p = _HTML(); p.feed(body or "")
    formats=[]
    for raw in re.findall(r'(?is)["\']display_url["\']\s*:\s*["\']((?:\\.|[^"\\])*)',body or ""):
        u=_safe_url(raw.replace("\\/","/"),page_url)
        if u: formats.append(_format(u,"instagram-photo-"+str(len(formats)+1),"jpg",True,False,REFERERS["instagram"]))
    for raw in re.findall(r'(?is)<meta[^>]+property=["\']og:image["\'][^>]+content=["\']([^"\']+)',body or ""):
        u=_safe_url(raw,page_url)
        if u: formats.append(_format(u,"instagram-og-image","jpg",True,False,REFERERS["instagram"]))
    for raw in re.findall(r'(?is)["\']video_url["\']\s*:\s*["\']([^"\']+)',body or ""):
        u=_safe_url(raw,page_url)
        if u: formats.append(_format(u,"instagram-progressive","mp4",False,False,REFERERS["instagram"]))
    unique={x["url"]:x for x in formats}
    ordered=sorted(unique.values(),key=lambda x: 0 if x["format_id"]=="instagram-progressive" else 1)
    return _info("Instagram media",ordered,"instagram_fresh_page")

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
        if response.status_code==403:
            raise RuntimeError("AUTH_REQUIRED_OR_SESSION_REJECTED")
        if response.status_code!=200: return None
        return parse_x_syndication(response.json())
    except Exception as exc:
        if "AUTH_REQUIRED_OR_SESSION_REJECTED" in str(exc): raise
        return None

def _session():
    from curl_cffi import requests
    return requests.Session(impersonate="chrome-152")

def _token(html_body, name):
    m=re.search(r'(?is)<input[^>]+name=["\']'+re.escape(name)+r'["\'][^>]+value=["\']([^"\']+)',html_body or "")
    if m: return html.unescape(m.group(1))
    m=re.search(r'(?i)'+re.escape(name)+r'\s*:\s*["\']([\w-]+)',html_body or "")
    return m.group(1) if m else ""

def _request_page(session,url,referer):
    return session.get(url,headers={"User-Agent":UA,"Referer":referer,"Accept":"text/html,application/xhtml+xml"},timeout=20,allow_redirects=True)

def extract_provider_media(url,cookiefile=None):
    """Single-pass provider fallback; upstream failures are isolated and return None."""
    host=(urlparse(str(url)).hostname or "").lower()
    provider=next((k for k,domains in {
        "tiktok":("tiktok.com","vm.tiktok.com","vt.tiktok.com"),
        "facebook":("facebook.com","fb.watch"),
        "snapchat":("snapchat.com","shortt.snapchat.com"),
        "threads":("threads.net","threads.com"),
        "instagram":("instagram.com",),
        "x":("x.com","twitter.com"),
    }.items() if any(host==d or host.endswith("."+d) for d in domains)),None)
    if provider is None: return None
    try:
        s=_session()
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
                parsed=parse_fdown(r.text)
                if parsed:return parsed
            except Exception: pass
            try:
                r=s.post("https://snapsave.app/action.php?lang=en",data={"url":str(url)},headers=dict(headers,**{"Referer":"https://snapsave.app/","Origin":"https://snapsave.app"}),timeout=25)
                parsed=parse_snapsave(r.text)
                if parsed:return parsed
            except Exception: pass
            try:
                page=_request_page(s,"https://snapwc.com/facebook","https://snapwc.com/")
                form=_HTML(); form.feed(page.text)
                action=next((f.get("action") for f in form.forms if f.get("action")),"https://snapwc.com/facebook")
                endpoint=urljoin("https://snapwc.com/",action)
                r=s.post(endpoint,data={"url":str(url)},headers=headers,timeout=25)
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
            if not cookiefile:
                parsed=_x_syndication(s,str(url))
                if parsed:return parsed
        elif provider=="threads":
            r=_request_page(s,str(url),REFERERS["threads"])
            parsed=parse_threads(r.text,r.url)
            if parsed:return parsed
            # Shared links carry "?xmt=..."; "/embed" must go on the path, not after the query.
            parts=urlparse(str(url))
            embed=parts._replace(path=parts.path.rstrip("/")+"/embed",query="",fragment="").geturl()
            r=_request_page(s,embed,REFERERS["threads"])
            parsed=parse_threads(r.text,r.url)
            if parsed:return parsed
        elif provider=="instagram":
            r=_request_page(s,str(url),REFERERS["instagram"])
            parsed=parse_instagram(r.text,r.url)
            if parsed:return parsed
    except Exception as exc:
        # No exception content, request URL, cookies or token is written to logs.
        print("ZYRO_PROVIDER_FALLBACK unavailable: "+type(exc).__name__)
    return None
