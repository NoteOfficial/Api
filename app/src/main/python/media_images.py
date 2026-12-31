"""
FluxFetch (TK Fetch Pro) — Multi-Platform Photo, Carousel & Thumbnail Extractor
Author: TK OFFICIAL / Mr TK

Pure-Python (stdlib + optional certifi) extraction engine complementing yt-dlp:
- Instagram single photo & multi-photo carousel posts (/p/, /reel/, embed fallback)
- TikTok Photo Mode slideshows (imagePost.images) & video covers
- Facebook public photo/share posts (OpenGraph + embedded CDN JSON)
- YouTube verified thumbnails (MaxRes/SD/HQ) & community post images
- Generic webpage image galleries (og:image, twitter:image, JSON-LD, srcset)

Enforces public-URL validation (SSRF guard), explicit timeouts, optional Cookie Vault
usage (Netscape format), and masked errors.
"""

from __future__ import annotations

import html as html_lib
import http.cookiejar
import json
import os
import re
import ssl
import urllib.error
import urllib.parse
import urllib.request
from typing import Any, Dict, List, Optional, Tuple

DEFAULT_TIMEOUT_SEC = 18
MAX_HTML_BYTES = 4 * 1024 * 1024
MAX_GALLERY_ITEMS = 40

DESKTOP_UA = (
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) "
    "AppleWebKit/537.36 (KHTML, like Gecko) "
    "Chrome/130.0.0.0 Mobile Safari/537.36"
)
CRAWLER_UA = "facebookexternalhit/1.1 (+http://www.facebook.com/externalhit_uatext.php)"

_BLOCKED_IMG_KEYWORDS = (
    "sprite", "emoji", "favicon", "avatar", "profile_pic", "s150x150",
    "s100x100", "rsrc.php", "static.xx.fbcdn", "blank.gif", "pixel",
    "1x1", "spacer", "badge", "logo_small",
)


def _make_ssl_context() -> ssl.SSLContext:
    ca_file = os.environ.get("SSL_CERT_FILE")
    if not ca_file:
        try:
            import certifi  # type: ignore

            ca_file = certifi.where()
        except Exception:
            ca_file = None
    if ca_file and os.path.isfile(ca_file):
        return ssl.create_default_context(cafile=ca_file)
    return ssl.create_default_context()


def _load_cookies(cookie_file: Optional[str]) -> Optional[http.cookiejar.MozillaCookieJar]:
    if not cookie_file or not os.path.isfile(cookie_file):
        return None
    jar = http.cookiejar.MozillaCookieJar()
    try:
        jar.load(cookie_file, ignore_discard=True, ignore_expires=True)
        return jar
    except Exception:
        pass

    # Fallback parser for Netscape lines missing header or containing #HttpOnly_ / stray blank lines
    try:
        loaded = 0
        with open(cookie_file, "r", encoding="utf-8", errors="replace") as fh:
            for raw_line in fh:
                line = raw_line.rstrip("\r\n")
                if line.startswith("#HttpOnly_"):
                    line = line[len("#HttpOnly_"):]
                elif not line.strip() or line.lstrip().startswith("#"):
                    continue
                parts = line.split("\t")
                if len(parts) < 7:
                    continue
                domain, flag, path, secure_str, expires_str, name, value = parts[:7]
                domain = domain.strip()
                name = name.strip()
                if not domain or not name or "." not in domain:
                    continue
                try:
                    expires_val = int(float(expires_str.strip())) if expires_str.strip() else 0
                except ValueError:
                    expires_val = 0
                domain_specified = flag.strip().upper() == "TRUE" or domain.startswith(".")
                cookie = http.cookiejar.Cookie(
                    version=0,
                    name=name,
                    value=value,
                    port=None,
                    port_specified=False,
                    domain=domain,
                    domain_specified=domain_specified,
                    domain_initial_dot=domain.startswith("."),
                    path=path.strip() or "/",
                    path_specified=True,
                    secure=secure_str.strip().upper() == "TRUE",
                    expires=expires_val if expires_val > 0 else None,
                    discard=expires_val <= 0,
                    comment=None,
                    comment_url=None,
                    rest={},
                    rfc2109=False,
                )
                jar.set_cookie(cookie)
                loaded += 1
        return jar if loaded > 0 else None
    except Exception:
        return None


def _decode_json_url(raw: str) -> str:
    if not raw:
        return ""
    s = raw
    for _ in range(2):
        s = html_lib.unescape(s)
        s = (
            s.replace(r"\\/", "/")
            .replace(r"\/", "/")
            .replace(r"\\u0026", "&")
            .replace(r"\u0026", "&")
            .replace(r"\\u002F", "/")
            .replace(r"\u002F", "/")
            .replace(r"\\u002f", "/")
            .replace(r"\u002f", "/")
            .replace(r"\\u003d", "=")
            .replace(r"\u003d", "=")
            .replace(r"\\u0025", "%")
            .replace(r"\u0025", "%")
            .replace(r"\x26", "&")
            .replace(r"\x3d", "=")
            .replace(r"\x2f", "/")
            .replace("&amp;", "&")
            .strip()
        )
    return s


def _canonical_img_key(url: str) -> str:
    parsed = urllib.parse.urlparse(url)
    # Strip query signature only for deduplication; preserve full URL for downloading
    return f"{parsed.netloc.lower()}{parsed.path}"


def _guess_ext(url: str, fallback: str = "jpg") -> str:
    path = urllib.parse.urlparse(url).path.lower()
    for ext in ("jpg", "jpeg", "png", "webp", "gif", "avif", "mp4", "m4a", "mp3"):
        if path.endswith(f".{ext}"):
            return "jpg" if ext == "jpeg" else ext
    return fallback


def _is_usable_image_url(url: str) -> bool:
    if not url or not url.startswith(("http://", "https://")):
        return False
    low = url.lower()
    if low.endswith(".svg") or "data:image" in low:
        return False
    if any(bad in low for bad in _BLOCKED_IMG_KEYWORDS):
        return False
    return True


def _make_item(
    url: str,
    idx: int,
    label: str = "",
    width: int = 0,
    height: int = 0,
    is_video: bool = False,
    is_thumbnail: bool = False,
    referer: str = "",
    ext: Optional[str] = None,
) -> Dict[str, Any]:
    clean_url = _decode_json_url(url)
    resolved_ext = ext or _guess_ext(clean_url, "mp4" if is_video else "jpg")
    default_label = (
        f"Video {idx}" if is_video else (
            label or (f"Thumbnail {idx}" if is_thumbnail else f"Photo {idx}")
        )
    )
    return {
        "id": f"{'vid' if is_video else 'img'}_{idx}",
        "url": clean_url,
        "previewUrl": clean_url,
        "label": default_label,
        "ext": resolved_ext,
        "width": int(width or 0),
        "height": int(height or 0),
        "estimatedBytes": 0,
        "isVideo": bool(is_video),
        "isThumbnail": bool(is_thumbnail),
        "referer": referer,
    }


def _dedupe_items(items: List[Dict[str, Any]]) -> List[Dict[str, Any]]:
    best: Dict[str, Dict[str, Any]] = {}
    order: List[str] = []
    for item in items:
        url = item.get("url") or ""
        if not url.startswith(("http://", "https://")):
            continue
        key = _canonical_img_key(url)
        area = item.get("width", 0) * item.get("height", 0)
        if key not in best:
            best[key] = item
            order.append(key)
        else:
            prev_area = best[key].get("width", 0) * best[key].get("height", 0)
            if area > prev_area:
                best[key] = item
    result: List[Dict[str, Any]] = []
    for i, key in enumerate(order[:MAX_GALLERY_ITEMS], start=1):
        entry = dict(best[key])
        entry["id"] = f"{'vid' if entry.get('isVideo') else 'img'}_{i}"
        result.append(entry)
    return result


class _SafeRedirectHandler(urllib.request.HTTPRedirectHandler):
    def __init__(self, url_validator):
        super().__init__()
        self._validator = url_validator

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        if self._validator:
            self._validator(newurl)
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def _http_get(
    url: str,
    user_agent: str = DESKTOP_UA,
    cookie_file: Optional[str] = None,
    referer: Optional[str] = None,
    accept_language: str = "en-US,en;q=0.9",
    url_validator=None,
) -> Tuple[str, str, int]:
    """Return (final_url, body_text, status_code)."""
    if url_validator:
        url_validator(url)
    handlers: List[Any] = [
        urllib.request.HTTPSHandler(context=_make_ssl_context()),
        _SafeRedirectHandler(url_validator),
    ]
    jar = _load_cookies(cookie_file)
    if jar is not None:
        handlers.append(urllib.request.HTTPCookieProcessor(jar))
    opener = urllib.request.build_opener(*handlers)

    headers = {
        "User-Agent": user_agent,
        "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,image/webp,*/*;q=0.8",
        "Accept-Language": accept_language,
    }
    if referer:
        headers["Referer"] = referer
    req = urllib.request.Request(url, headers=headers)
    try:
        with opener.open(req, timeout=DEFAULT_TIMEOUT_SEC) as resp:
            raw = resp.read(MAX_HTML_BYTES)
            charset = resp.headers.get_content_charset() or "utf-8"
            return resp.geturl(), raw.decode(charset, errors="replace"), resp.getcode()
    except urllib.error.HTTPError as err:
        raw = err.read(MAX_HTML_BYTES) if err.fp else b""
        return err.geturl() or url, raw.decode("utf-8", errors="replace"), err.code


def _http_head_ok(url: str, url_validator=None) -> Tuple[bool, int]:
    try:
        if url_validator:
            url_validator(url)
        req = urllib.request.Request(url, method="HEAD", headers={"User-Agent": DESKTOP_UA})
        ctx = _make_ssl_context()
        with urllib.request.urlopen(req, timeout=8, context=ctx) as resp:
            length = int(resp.headers.get("Content-Length") or 0)
            return 200 <= resp.getcode() < 300, length
    except Exception:
        return False, 0


def _extract_meta_tags(page_html: str) -> List[Tuple[str, str]]:
    tags: List[Tuple[str, str]] = []
    for match in re.finditer(r"<meta\s+[^>]*>", page_html, re.IGNORECASE):
        tag = match.group(0)
        key_m = re.search(r'(?:property|name)=["\']([^"\']+)["\']', tag, re.IGNORECASE)
        val_m = re.search(r'content=["\']([^"\']+)["\']', tag, re.IGNORECASE)
        if key_m and val_m:
            tags.append((key_m.group(1).lower().strip(), html_lib.unescape(val_m.group(1).strip())))
    return tags


def _extract_title(page_html: str, metas: List[Tuple[str, str]], fallback: str) -> str:
    for k, v in metas:
        if k in ("og:title", "twitter:title") and v:
            return v.strip()[:120]
    m = re.search(r"<title[^>]*>(.*?)</title>", page_html, re.IGNORECASE | re.DOTALL)
    if m:
        return html_lib.unescape(re.sub(r"\s+", " ", m.group(1))).strip()[:120]
    return fallback


# ---------------- Platform Extractors ---------------- #

def extract_youtube_id(url: str) -> Optional[str]:
    patterns = [
        r"(?:youtube\.com/watch\?.*?v=|youtu\.be/|youtube\.com/shorts/|youtube\.com/embed/|youtube\.com/live/)([A-Za-z0-9_-]{11})",
    ]
    for pat in patterns:
        m = re.search(pat, url)
        if m:
            return m.group(1)
    return None


def parse_youtube_thumbnails(video_id: str, verify_head: bool = True, url_validator=None) -> List[Dict[str, Any]]:
    candidates = [
        (f"https://i.ytimg.com/vi/{video_id}/maxresdefault.jpg", "MaxRes 1280×720 JPG", 1280, 720),
        (f"https://i.ytimg.com/vi/{video_id}/sddefault.jpg", "SD 640×480 JPG", 640, 480),
        (f"https://i.ytimg.com/vi/{video_id}/hqdefault.jpg", "HQ 480×360 JPG", 480, 360),
    ]
    out: List[Dict[str, Any]] = []
    for idx, (thumb_url, label, w, h) in enumerate(candidates, start=1):
        if verify_head:
            ok, size = _http_head_ok(thumb_url, url_validator=url_validator)
            if not ok:
                continue
        else:
            size = 0
        item = _make_item(thumb_url, idx, label=label, width=w, height=h, is_thumbnail=True, referer="https://www.youtube.com/", ext="jpg")
        item["estimatedBytes"] = size
        out.append(item)
    return out


def parse_instagram_html(page_html: str, source_url: str) -> Tuple[str, List[Dict[str, Any]]]:
    """Pure parser for Instagram embed / page HTML (unit-testable offline)."""
    items: List[Dict[str, Any]] = []
    metas = _extract_meta_tags(page_html)
    title = _extract_title(page_html, metas, "Instagram Post")
    referer = "https://www.instagram.com/"

    # 1. Embedded JSON carousel (edge_sidecar_to_children / display_resources)
    for m in re.finditer(r'"display_url"\s*:\s*"([^"]+)"', page_html):
        u = _decode_json_url(m.group(1))
        if _is_usable_image_url(u):
            items.append(_make_item(u, len(items) + 1, label=f"Photo {len(items) + 1}", referer=referer))

    # 2. High-res display_resources / image_versions2 candidates
    for m in re.finditer(
        r'"src"\s*:\s*"(https?:\\?/\\?/[^"]+(?:cdninstagram|fbcdn)[^"]+)"\s*,\s*"config_width"\s*:\s*(\d+)\s*,\s*"config_height"\s*:\s*(\d+)',
        page_html,
    ):
        u = _decode_json_url(m.group(1))
        w, h = int(m.group(2)), int(m.group(3))
        if w >= 400 and _is_usable_image_url(u):
            items.append(_make_item(u, len(items) + 1, label=f"{w}×{h} Photo", width=w, height=h, referer=referer))

    for m in re.finditer(
        r'"width"\s*:\s*(\d+)\s*,\s*"height"\s*:\s*(\d+)\s*,\s*"url"\s*:\s*"(https?:\\?/\\?/[^"]+(?:cdninstagram|fbcdn)[^"]+)"',
        page_html,
    ):
        w, h, u = int(m.group(1)), int(m.group(2)), _decode_json_url(m.group(3))
        if w >= 400 and _is_usable_image_url(u):
            items.append(_make_item(u, len(items) + 1, label=f"{w}×{h} Photo", width=w, height=h, referer=referer))

    # 3. Direct EmbeddedMediaImage / <img class="EmbeddedMediaImage" src="...">
    for m in re.finditer(r'<img[^>]+class=["\'][^"\']*EmbeddedMediaImage[^"\']*["\'][^>]+src=["\']([^"\']+)["\']', page_html, re.IGNORECASE):
        u = _decode_json_url(m.group(1))
        if _is_usable_image_url(u):
            items.append(_make_item(u, len(items) + 1, label=f"Photo {len(items) + 1}", referer=referer))

    # 4. Embedded video URLs if present
    for m in re.finditer(r'"video_url"\s*:\s*"([^"]+)"', page_html):
        u = _decode_json_url(m.group(1))
        if u.startswith(("http://", "https://")):
            items.append(_make_item(u, len(items) + 1, label="Instagram Video MP4", is_video=True, referer=referer, ext="mp4"))

    # 5. OpenGraph fallback
    if not items:
        for k, v in metas:
            if k in ("og:image", "og:image:secure_url", "twitter:image") and _is_usable_image_url(v):
                items.append(_make_item(v, len(items) + 1, label=f"Photo {len(items) + 1}", referer=referer))
            elif k in ("og:video", "og:video:secure_url") and v.startswith(("http://", "https://")):
                items.append(_make_item(v, len(items) + 1, label="Video MP4", is_video=True, referer=referer, ext="mp4"))

    deduped = _dedupe_items(items)
    for idx, entry in enumerate(deduped, start=1):
        if not entry["isVideo"] and not entry["isThumbnail"] and entry["label"].startswith("Photo "):
            entry["label"] = f"Slide {idx}" if len(deduped) > 1 else "HD Photo"
    return title, deduped


def parse_tiktok_html(page_html: str, source_url: str) -> Tuple[str, List[Dict[str, Any]], Optional[str]]:
    """Pure parser for TikTok photo-mode slideshows & video covers (unit-testable offline)."""
    items: List[Dict[str, Any]] = []
    audio_url: Optional[str] = None
    metas = _extract_meta_tags(page_html)
    title = _extract_title(page_html, metas, "TikTok Media")
    referer = "https://www.tiktok.com/"

    script_patterns = [
        r'<script[^>]+id="__UNIVERSAL_DATA_FOR_REHYDRATION__"[^>]*>(.*?)</script>',
        r'<script[^>]+id="SIGI_STATE"[^>]*>(.*?)</script>',
    ]
    for pat in script_patterns:
        sm = re.search(pat, page_html, re.DOTALL | re.IGNORECASE)
        if not sm:
            continue
        try:
            data = json.loads(sm.group(1))
        except Exception:
            continue

        # Walk JSON recursively for imagePost / itemStruct
        def _walk(node: Any) -> None:
            nonlocal title, audio_url
            if isinstance(node, dict):
                if "imagePost" in node and isinstance(node.get("desc"), str) and node["desc"].strip():
                    title = node["desc"].strip()[:120]
                elif "desc" in node and isinstance(node["desc"], str) and node["desc"].strip() and title == "TikTok Media":
                    title = node["desc"].strip()[:120]
                if "imagePost" in node and isinstance(node["imagePost"], dict):
                    imgs = node["imagePost"].get("images") or []
                    for i, img in enumerate(imgs, start=1):
                        if isinstance(img, dict):
                            url_list = (img.get("imageURL") or {}).get("urlList") or []
                            if url_list:
                                u = _decode_json_url(str(url_list[0]))
                                if _is_usable_image_url(u):
                                    items.append(
                                        _make_item(
                                            u, i,
                                            label=f"Slide {i} HD",
                                            width=int(img.get("imageWidth") or 0),
                                            height=int(img.get("imageHeight") or 0),
                                            referer=referer,
                                        )
                                    )
                if "music" in node and isinstance(node["music"], dict):
                    play_url = node["music"].get("playUrl")
                    if isinstance(play_url, str) and play_url.startswith("http") and not audio_url:
                        audio_url = _decode_json_url(play_url)
                if "video" in node and isinstance(node["video"], dict):
                    vid = node["video"]
                    cover = vid.get("originCover") or vid.get("dynamicCover") or vid.get("cover")
                    if isinstance(cover, str) and _is_usable_image_url(cover):
                        items.append(_make_item(cover, len(items) + 1, label="Cover Image", is_thumbnail=True, referer=referer))
                for v in node.values():
                    _walk(v)
            elif isinstance(node, list):
                for el in node:
                    _walk(el)

        _walk(data)

    # OpenGraph fallback
    if not items:
        for k, v in metas:
            if k in ("og:image", "twitter:image") and _is_usable_image_url(v):
                items.append(_make_item(v, len(items) + 1, label="Cover Photo", is_thumbnail=True, referer=referer))

    return title, _dedupe_items(items), audio_url


def parse_facebook_html(page_html: str, source_url: str) -> Tuple[str, List[Dict[str, Any]], bool]:
    """Pure parser for Facebook public photo/share/post HTML. Returns (title, items, looks_like_login_wall)."""
    items: List[Dict[str, Any]] = []
    metas = _extract_meta_tags(page_html)
    title = _extract_title(page_html, metas, "Facebook Post")
    referer = "https://www.facebook.com/"

    # 1. High-res embedded JSON photo & video URIs first (higher resolution than og:image thumbnails)
    json_patterns = [
        r'"photo_image"\s*:\s*\{[^}]*?"uri"\s*:\s*"(https?:\\?/\\?/[^"]*fbcdn[^"]+)"',
        r'"image"\s*:\s*\{[^}]*?"uri"\s*:\s*"(https?:\\?/\\?/[^"]*fbcdn[^"]+)"',
        r'"uri"\s*:\s*"(https?:\\?/\\?/scontent[^"]*fbcdn\.net[^"]+)"',
        r'"browser_native_hd_url"\s*:\s*"(https?:\\?/\\?/[^"]+)"',
        r'"playable_url_quality_hd"\s*:\s*"(https?:\\?/\\?/[^"]+)"',
        r'"browser_native_sd_url"\s*:\s*"(https?:\\?/\\?/[^"]+)"',
        r'"playable_url"\s*:\s*"(https?:\\?/\\?/[^"]+)"',
    ]
    for pat in json_patterns:
        is_vid = ("playable_url" in pat) or ("browser_native_" in pat)
        for m in re.finditer(pat, page_html):
            u = _decode_json_url(m.group(1))
            if is_vid and u.startswith("http"):
                label = "Facebook HD Video" if "hd" in pat else "Facebook SD Video"
                items.append(_make_item(u, len(items) + 1, label=label, is_video=True, referer=referer, ext="mp4"))
            elif _is_usable_image_url(u) and "emoji" not in u.lower() and "/rsrc.php/" not in u.lower():
                items.append(_make_item(u, len(items) + 1, label=f"Photo {len(items) + 1}", referer=referer))

    # 2. OpenGraph & Twitter cards (most reliable fallback for /share/p/ & photo links)
    for k, v in metas:
        decoded = _decode_json_url(v)
        if k in ("og:image", "og:image:secure_url", "twitter:image") and _is_usable_image_url(decoded):
            items.append(_make_item(decoded, len(items) + 1, label=f"Photo {len(items) + 1}", referer=referer))
        elif k in ("og:video", "og:video:secure_url") and decoded.startswith(("http://", "https://")):
            items.append(_make_item(decoded, len(items) + 1, label="Facebook Video MP4", is_video=True, referer=referer, ext="mp4"))

    deduped = _dedupe_items(items)
    low_html = page_html.lower()
    login_wall = (not deduped) and ("login" in low_html or "you must log in" in low_html or "log into facebook" in low_html)
    return title, deduped, login_wall


def parse_generic_gallery_html(page_html: str, source_url: str) -> Tuple[str, List[Dict[str, Any]]]:
    """Extract og:image, twitter:image, JSON-LD image, and srcset/img gallery items from any webpage."""
    items: List[Dict[str, Any]] = []
    metas = _extract_meta_tags(page_html)
    parsed_base = urllib.parse.urlparse(source_url)
    host = parsed_base.netloc or "Web"
    title = _extract_title(page_html, metas, f"Media from {host}")

    # 1. OpenGraph & Twitter meta images
    for k, v in metas:
        if k in ("og:image", "og:image:secure_url", "twitter:image", "twitter:image:src"):
            abs_url = urllib.parse.urljoin(source_url, v)
            if _is_usable_image_url(abs_url):
                items.append(_make_item(abs_url, len(items) + 1, label="Featured Photo", referer=source_url))

    # 2. <img> tags (prefer data-src / highest srcset candidate)
    for m in re.finditer(r"<img\s+[^>]*>", page_html, re.IGNORECASE):
        tag = m.group(0)
        candidate = ""
        srcset_m = re.search(r'(?:data-srcset|srcset)=["\']([^"\']+)["\']', tag, re.IGNORECASE)
        if srcset_m:
            best_w = -1
            for part in srcset_m.group(1).split(","):
                tokens = part.strip().split()
                if not tokens:
                    continue
                u = tokens[0]
                w = 0
                if len(tokens) > 1 and tokens[1].endswith("w"):
                    try:
                        w = int(tokens[1][:-1])
                    except ValueError:
                        w = 0
                if w > best_w:
                    best_w = w
                    candidate = u
        if not candidate:
            src_m = re.search(r'(?:data-original|data-lazy-src|data-src|src)=["\']([^"\']+)["\']', tag, re.IGNORECASE)
            if src_m:
                candidate = src_m.group(1)
        if not candidate:
            continue
        abs_url = urllib.parse.urljoin(source_url, html_lib.unescape(candidate))
        if _is_usable_image_url(abs_url):
            items.append(_make_item(abs_url, len(items) + 1, label=f"Image {len(items) + 1}", referer=source_url))

    return title, _dedupe_items(items)


def _extract_instagram_shortcode(url: str) -> Optional[str]:
    m = re.search(r"instagram\.com/(?:p|reel|reels|tv)/([A-Za-z0-9_-]+)", url)
    return m.group(1) if m else None


def extract_media_items(
    url: str,
    cookie_file: Optional[str] = None,
    url_validator=None,
) -> str:
    """
    Public bridge entrypoint called by Kotlin (via Chaquopy) and downloader.py fallback.
    Returns structured JSON: { ok, sourceName, title, mediaKind, items: [...], audioUrl?, errorCode?, message? }
    """
    try:
        if url_validator:
            safe_url = url_validator(url)
        else:
            safe_url = url.strip()
        host = urllib.parse.urlparse(safe_url).netloc.lower()
    except ValueError as exc:
        return json.dumps({
            "ok": False,
            "errorCode": "INVALID_URL",
            "message": str(exc),
            "retryable": False,
        })

    try:
        # 1. Direct Image URL
        if _guess_ext(safe_url, "") in ("jpg", "png", "webp", "gif", "avif"):
            return json.dumps({
                "ok": True,
                "url": safe_url,
                "title": os.path.basename(urllib.parse.urlparse(safe_url).path) or "Image",
                "uploader": host,
                "sourceName": host.replace("www.", ""),
                "mediaKind": "image",
                "items": [_make_item(safe_url, 1, label="Original Image", referer=f"https://{host}/")],
            })

        # 2. YouTube Thumbnails & Community Post Images
        if "youtube.com" in host or "youtu.be" in host:
            vid_id = extract_youtube_id(safe_url)
            if vid_id:
                thumbs = parse_youtube_thumbnails(vid_id, verify_head=True, url_validator=url_validator)
                if thumbs:
                    return json.dumps({
                        "ok": True,
                        "url": safe_url,
                        "title": f"YouTube_{vid_id}_Thumbnails",
                        "uploader": "YouTube",
                        "sourceName": "YouTube",
                        "mediaKind": "carousel" if len(thumbs) > 1 else "image",
                        "items": thumbs,
                    })
            final_url, body, _ = _http_get(safe_url, cookie_file=cookie_file, url_validator=url_validator)
            title, items = parse_generic_gallery_html(body, final_url)
            if items:
                return json.dumps({
                    "ok": True,
                    "url": final_url,
                    "title": title,
                    "uploader": "YouTube",
                    "sourceName": "YouTube",
                    "mediaKind": "carousel" if len(items) > 1 else "image",
                    "items": items,
                })

        # 3. Instagram Photos & Carousels (embed endpoint + page fallback)
        if "instagram.com" in host or "instagr.am" in host:
            shortcode = _extract_instagram_shortcode(safe_url)
            collected: List[Dict[str, Any]] = []
            title = "Instagram Post"
            if shortcode:
                embed_url = f"https://www.instagram.com/p/{shortcode}/embed/captioned/"
                _, embed_body, code = _http_get(embed_url, user_agent=DESKTOP_UA, cookie_file=cookie_file, url_validator=url_validator)
                if code == 200 and embed_body:
                    t, items = parse_instagram_html(embed_body, embed_url)
                    if items:
                        title = t
                        collected.extend(items)
            if not collected:
                final_url, body, code = _http_get(safe_url, user_agent=DESKTOP_UA, cookie_file=cookie_file, url_validator=url_validator)
                if body:
                    t, items = parse_instagram_html(body, final_url)
                    if items:
                        title = t
                        collected.extend(items)
            if not collected:
                # Crawler UA fallback for public posts that return og:image to link-preview bots
                final_url, bot_body, _ = _http_get(safe_url, user_agent=CRAWLER_UA, cookie_file=cookie_file, url_validator=url_validator)
                if bot_body:
                    t, items = parse_instagram_html(bot_body, final_url)
                    if items:
                        title = t
                        collected.extend(items)
            deduped = _dedupe_items(collected)
            if deduped:
                has_vid = any(i["isVideo"] for i in deduped)
                has_img = any(not i["isVideo"] for i in deduped)
                kind = "mixed" if (has_vid and has_img) else ("carousel" if len(deduped) > 1 else ("video" if has_vid else "image"))
                return json.dumps({
                    "ok": True,
                    "url": safe_url,
                    "title": title,
                    "uploader": "Instagram",
                    "sourceName": "Instagram",
                    "mediaKind": kind,
                    "items": deduped,
                })
            return json.dumps({
                "ok": False,
                "errorCode": "AUTH_REQUIRED",
                "message": "This Instagram post may be private or rate-limited. For posts you own or have permission to access, enable Cookie Vault in Vault & Settings.",
                "retryable": False,
            })

        # 4. TikTok Photo Mode / Slideshows & Covers
        if "tiktok.com" in host:
            final_url, body, _ = _http_get(safe_url, user_agent=DESKTOP_UA, cookie_file=cookie_file, url_validator=url_validator)
            title, items, audio_url = parse_tiktok_html(body, final_url)
            if not items:
                _, bot_body, _ = _http_get(final_url, user_agent=CRAWLER_UA, cookie_file=cookie_file, url_validator=url_validator)
                t2, items2, audio2 = parse_tiktok_html(bot_body, final_url)
                if items2:
                    title, items, audio_url = t2, items2, audio_url or audio2
            if items:
                return json.dumps({
                    "ok": True,
                    "url": final_url,
                    "title": title,
                    "uploader": "TikTok",
                    "sourceName": "TikTok",
                    "mediaKind": "carousel" if len(items) > 1 else "image",
                    "items": items,
                    "audioUrl": audio_url or "",
                })
            return json.dumps({
                "ok": False,
                "errorCode": "FORMAT_UNAVAILABLE",
                "message": "Could not extract public photos or slides from this TikTok link.",
                "retryable": False,
            })

        # 5. Facebook Public Photo / Share Posts
        if "facebook.com" in host or "fb.watch" in host or "fb.com" in host:
            # Try link-preview crawler UA first for public /share/p/ & photo links, then browser UA
            final_url, bot_body, _ = _http_get(safe_url, user_agent=CRAWLER_UA, cookie_file=cookie_file, url_validator=url_validator)
            title, items, login_wall = parse_facebook_html(bot_body, final_url)
            if not items:
                final_url2, web_body, _ = _http_get(final_url, user_agent=DESKTOP_UA, cookie_file=cookie_file, url_validator=url_validator)
                t2, items2, lw2 = parse_facebook_html(web_body, final_url2)
                if items2:
                    title, items, login_wall = t2, items2, False
                else:
                    login_wall = login_wall or lw2
            if items:
                has_vid = any(i["isVideo"] for i in items)
                has_img = any(not i["isVideo"] for i in items)
                kind = "mixed" if (has_vid and has_img) else ("carousel" if len(items) > 1 else ("video" if has_vid else "image"))
                return json.dumps({
                    "ok": True,
                    "url": final_url,
                    "title": title,
                    "uploader": "Facebook",
                    "sourceName": "Facebook",
                    "mediaKind": kind,
                    "items": items,
                })
            if login_wall:
                return json.dumps({
                    "ok": False,
                    "errorCode": "AUTH_REQUIRED",
                    "message": "This Facebook post requires sign-in (private or login-gated). For posts you own or have permission to save, import cookies in Vault & Settings.",
                    "retryable": False,
                })

        # 6. Generic Webpage Gallery (Pinterest, news, blogs, X/Reddit OG images, etc.)
        final_url, body, _ = _http_get(safe_url, user_agent=DESKTOP_UA, cookie_file=cookie_file, url_validator=url_validator)
        title, items = parse_generic_gallery_html(body, final_url)
        if items:
            return json.dumps({
                "ok": True,
                "url": final_url,
                "title": title,
                "uploader": host.replace("www.", ""),
                "sourceName": host.replace("www.", ""),
                "mediaKind": "carousel" if len(items) > 1 else "image",
                "items": items,
            })

        return json.dumps({
            "ok": False,
            "errorCode": "FORMAT_UNAVAILABLE",
            "message": "No downloadable public videos or photos were found on this page.",
            "retryable": False,
        })
    except ValueError as exc:
        return json.dumps({
            "ok": False,
            "errorCode": "INVALID_URL",
            "message": str(exc),
            "retryable": False,
        })
    except Exception as exc:
        return json.dumps({
            "ok": False,
            "errorCode": "NETWORK_DROP",
            "message": "Could not inspect photos from this link right now.",
            "sanitizedDetail": str(exc)[:240],
            "retryable": True,
        })


def download_binary_url(
    url: str,
    out_path: str,
    referer: Optional[str] = None,
    cookie_file: Optional[str] = None,
    max_bytes: int = 80 * 1024 * 1024,
    url_validator=None,
) -> str:
    """
    Multi-profile fallback downloader for social CDN images (Facebook fbcdn/fbsbx, Instagram,
    TikTok, YouTube) when a direct OkHttp request gets HTTP 400/403 due to Referer or User-Agent.
    """
    try:
        clean_url = _decode_json_url(url)
        if url_validator:
            url_validator(clean_url)
        os.makedirs(os.path.dirname(out_path) or ".", exist_ok=True)
        host = urllib.parse.urlparse(clean_url).netloc.lower()

        profiles = [
            {
                "User-Agent": DESKTOP_UA,
                "Accept": "image/avif,image/webp,image/apng,image/*,*/*;q=0.8",
                "Accept-Language": "en-US,en;q=0.9",
                "Referer": referer or "",
            },
            {
                "User-Agent": DESKTOP_UA,
                "Accept": "*/*",
                "Accept-Language": "en-US,en;q=0.9",
                "Referer": "",
            },
        ]
        if any(k in host for k in ("fbcdn", "fbsbx", "facebook", "instagram", "cdninstagram")):
            profiles.append({
                "User-Agent": CRAWLER_UA,
                "Accept": "image/*,*/*;q=0.8",
                "Accept-Language": "en-US,en;q=0.9",
                "Referer": "",
            })

        last_status = 0
        last_err = ""
        for prof in profiles:
            try:
                handlers: List[Any] = [
                    urllib.request.HTTPSHandler(context=_make_ssl_context()),
                    _SafeRedirectHandler(url_validator),
                ]
                if not any(k in host for k in ("fbcdn", "cdninstagram", "tiktokcdn", "ytimg")):
                    jar = _load_cookies(cookie_file)
                    if jar is not None:
                        handlers.append(urllib.request.HTTPCookieProcessor(jar))
                opener = urllib.request.build_opener(*handlers)
                headers = {k: v for k, v in prof.items() if v}
                req = urllib.request.Request(clean_url, headers=headers)
                with opener.open(req, timeout=DEFAULT_TIMEOUT_SEC) as resp:
                    last_status = resp.getcode()
                    ctype = (resp.headers.get("Content-Type") or "image/jpeg").split(";")[0].strip().lower()
                    if "text/html" in ctype:
                        last_err = "CDN returned HTML instead of image bytes."
                        continue
                    written = 0
                    with open(out_path, "wb") as out_fh:
                        while True:
                            chunk = resp.read(64 * 1024)
                            if not chunk:
                                break
                            written += len(chunk)
                            if written > max_bytes:
                                raise RuntimeError("Image exceeded maximum safe download size.")
                            out_fh.write(chunk)
                    if written > 0:
                        ext = "jpg"
                        if "png" in ctype:
                            ext = "png"
                        elif "webp" in ctype:
                            ext = "webp"
                        elif "gif" in ctype:
                            ext = "gif"
                        elif "avif" in ctype:
                            ext = "avif"
                        elif "mp4" in ctype:
                            ext = "mp4"
                        return json.dumps({
                            "ok": True,
                            "filePath": out_path,
                            "bytesWritten": written,
                            "contentType": ctype,
                            "ext": ext,
                        })
            except urllib.error.HTTPError as he:
                last_status = he.code
                last_err = f"HTTP {he.code}"
            except Exception as ex:
                last_err = str(ex)[:180]

        code = "AUTH_REQUIRED" if last_status in (401, 403) else "FORMAT_UNAVAILABLE" if last_status in (400, 404, 410) else "NETWORK_DROP"
        return json.dumps({
            "ok": False,
            "errorCode": code,
            "message": f"Photo CDN rejected the download ({last_err or 'failed'}). Re-inspect the post to refresh expired links.",
            "sanitizedDetail": last_err,
        })
    except Exception as exc:
        return json.dumps({
            "ok": False,
            "errorCode": "NETWORK_DROP",
            "message": "Photo download fallback failed.",
            "sanitizedDetail": str(exc)[:200],
        })

