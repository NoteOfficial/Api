"""
FluxFetch (TK Fetch Pro) — Chaquopy + yt-dlp Bridge Module
Author: TK OFFICIAL / Mr TK

Designed to run strictly off the main UI thread via Kotlin Coroutines (Dispatchers.IO).
Never touches Android UI classes directly. Emits structured JSON payloads and throttled
progress callbacks to the Kotlin orchestration layer.
"""

from __future__ import annotations

import ipaddress
import json
import os
import re
import shutil
import socket
import time
from typing import Any, Callable, Dict, List, Optional
from urllib.parse import urlparse


def _ensure_ssl_certs() -> None:
    """Use bundled certifi CA bundle on Android so HTTPS extraction works reliably."""
    if os.environ.get("SSL_CERT_FILE"):
        return
    try:
        import certifi  # type: ignore

        ca_path = certifi.where()
        if ca_path and os.path.isfile(ca_path):
            os.environ["SSL_CERT_FILE"] = ca_path
            os.environ.setdefault("REQUESTS_CA_BUNDLE", ca_path)
    except Exception:
        pass


_ensure_ssl_certs()

DEFAULT_SOCKET_TIMEOUT_SEC = 20
DEFAULT_RETRIES = 2
PROGRESS_THROTTLE_SEC = 0.25
MAX_FILENAME_LENGTH = 120

ERROR_DRM_PROTECTED = "DRM_PROTECTED"
ERROR_AUTH_REQUIRED = "AUTH_REQUIRED"
ERROR_GEO_BLOCKED = "GEO_BLOCKED"
ERROR_RATE_LIMITED = "RATE_LIMITED"
ERROR_NETWORK_DROP = "NETWORK_DROP"
ERROR_FORMAT_UNAVAILABLE = "FORMAT_UNAVAILABLE"
ERROR_STORAGE_FULL = "STORAGE_FULL"
ERROR_ENGINE_OUTDATED = "ENGINE_OUTDATED"
ERROR_INVALID_URL = "INVALID_URL"

NON_RETRYABLE_ERRORS = {
    ERROR_DRM_PROTECTED,
    ERROR_AUTH_REQUIRED,
    ERROR_GEO_BLOCKED,
    ERROR_FORMAT_UNAVAILABLE,
    ERROR_STORAGE_FULL,
    ERROR_INVALID_URL,
}

_SENSITIVE_KV_PATTERN = re.compile(
    r"(?i)\b(cookie|set-cookie|authorization|x-auth-token|x-api-key|sessionid|csrftoken|access_token|sid)\s*([:=])\s*[^\s;&\"']+"
)
_BEARER_PATTERN = re.compile(r"(?i)\b(bearer\s+)[A-Za-z0-9\-._~+/]+=*")
_QUERY_SECRET_PATTERN = re.compile(
    r"(?i)([?&](?:token|key|sig|signature|auth|expires|policy|credential|access_token|x-amz-signature)=)[^&\s]+"
)
_NETSCAPE_COOKIE_PATTERN = re.compile(
    r"(?m)^([^\s#]+\t(?:TRUE|FALSE)\t[^\t]+\t(?:TRUE|FALSE)\t\d+\t[^\t]+\t)[^\r\n]+"
)


def mask_sensitive(text: str) -> str:
    """Redact cookies, Netscape cookie values, tokens, headers, and signed query parameters."""
    if not text:
        return ""
    masked = str(text)
    masked = _NETSCAPE_COOKIE_PATTERN.sub(r"\1***REDACTED***", masked)
    masked = _BEARER_PATTERN.sub(lambda m: f"{m.group(1)}***REDACTED***", masked)
    masked = _SENSITIVE_KV_PATTERN.sub(lambda m: f"{m.group(1)}{m.group(2)}***REDACTED***", masked)
    masked = _QUERY_SECRET_PATTERN.sub(lambda m: f"{m.group(1)}***REDACTED***", masked)
    return masked


def sanitize_filename(name: str, fallback: str = "fluxfetch_media") -> str:
    """Strip path traversal sequences and filesystem-unsafe symbols."""
    base = (name or "").replace("..", "_").strip()
    cleaned = re.sub(r"[\\/:*?\"<>|\x00-\x1f]+", "_", base)
    cleaned = re.sub(r"\s+", " ", cleaned).strip(" ._-")
    if not cleaned:
        cleaned = fallback
    return cleaned[:MAX_FILENAME_LENGTH]


def _is_blocked_ip(ip_obj: ipaddress._BaseAddress) -> bool:
    return (
        ip_obj.is_private
        or ip_obj.is_loopback
        or ip_obj.is_link_local
        or ip_obj.is_reserved
        or ip_obj.is_multicast
        or ip_obj.is_unspecified
    )


def validate_public_url(raw_url: str) -> str:
    """Restrict schemes to http/https and block loopback/private/link-local/unspecified targets."""
    url = (raw_url or "").strip()
    parsed = urlparse(url)
    if parsed.scheme.lower() not in ("http", "https") or not parsed.netloc:
        raise ValueError("Only valid http:// or https:// URLs are supported.")

    hostname = (parsed.hostname or "").strip().lower()
    if not hostname or hostname in ("localhost", "localhost.localdomain"):
        raise ValueError("Localhost targets are not allowed.")

    try:
        ip = ipaddress.ip_address(hostname)
        if _is_blocked_ip(ip):
            raise ValueError("Private or reserved IP targets are blocked.")
    except ValueError as exc:
        if "blocked" in str(exc) or "not allowed" in str(exc):
            raise
        try:
            for info in socket.getaddrinfo(hostname, None):
                resolved = ipaddress.ip_address(info[4][0])
                if _is_blocked_ip(resolved):
                    raise ValueError("Host resolves to a restricted network address.")
        except socket.gaierror:
            # Allow extractor to surface NETWORK_DROP with proper code
            pass

    return url


def map_error_code(error_message: str) -> Dict[str, Any]:
    """Map raw yt-dlp / IO error text into the FluxFetch error taxonomy using word-boundary matching."""
    msg = (error_message or "").lower()

    if re.search(r"\b(drm|widevine|fairplay|playready|encrypted)\b", msg):
        code = ERROR_DRM_PROTECTED
        user_msg = "This media is DRM-protected and cannot be downloaded."
    elif re.search(r"\b(sign in|login|private video|http error 401|http error 403|401|403|cookies?|authentication)\b", msg):
        code = ERROR_AUTH_REQUIRED
        user_msg = "Sign-in or authorization is required. Connect your account in Vault & Settings."
    elif re.search(r"\b(geo[- ]?block(?:ed)?|geo[- ]?restrict(?:ed)?|not available in your country|blocked in your region)\b", msg):
        code = ERROR_GEO_BLOCKED
        user_msg = "This media is restricted in your region."
    elif re.search(r"\b(429|too many requests|rate[- ]?limit(?:ed)?|throttl(?:ed|ing)|captcha)\b", msg):
        code = ERROR_RATE_LIMITED
        user_msg = "Source rate-limited this request. Wait a moment before retrying."
    elif re.search(r"\b(no space left|enospc|disk full|out of space|storage full)\b", msg):
        code = ERROR_STORAGE_FULL
        user_msg = "Not enough free storage space for download and merge."
    elif re.search(r"\b(requested format|format (?:is )?not available|no video formats|no video in this post|there is no video|http error 400|http error 404|http error 410|bad request|ffmpeg is not installed|merging of multiple formats)\b", msg):
        code = ERROR_FORMAT_UNAVAILABLE
        user_msg = "This format/link expired or is unavailable. Re-inspect the link or pick a Ready MP4 format."
    elif re.search(r"\b(unsupported url|unable to extract|extractor|nsig|signature extraction|engine_outdated)\b", msg):
        code = ERROR_ENGINE_OUTDATED
        user_msg = "The site layout changed or this link requires an updated yt-dlp build."
    elif re.search(r"\b(timed out|timeout|connection reset|network|unreachable|gaierror|ssl|eof|remote end closed|broken pipe)\b", msg):
        code = ERROR_NETWORK_DROP
        user_msg = "Network connection dropped. Retry when your connection stabilizes."
    else:
        code = ERROR_NETWORK_DROP
        user_msg = f"Download failed: {mask_sensitive(error_message)[:140]}"

    return {
        "errorCode": code,
        "message": user_msg,
        "retryable": code not in NON_RETRYABLE_ERRORS,
        "sanitizedDetail": mask_sensitive(error_message)[:320],
    }


def resolve_format_selector(format_id: str, requires_merge: bool = False) -> str:
    """
    Ensure video-only selections automatically pair with best available audio so
    merged downloads never end up silent.
    """
    raw = (format_id or "").strip()
    if not raw:
        return "bestvideo+bestaudio/best"
    if "+" in raw or "/" in raw or raw.startswith("best"):
        return raw
    if requires_merge:
        return f"{raw}+bestaudio[ext=m4a]/{raw}+bestaudio/{raw}"
    return raw


def _import_ytdlp():
    try:
        import yt_dlp  # type: ignore
        return yt_dlp
    except ImportError as exc:
        raise RuntimeError(
            "ENGINE_OUTDATED: yt-dlp Python package is not bundled in this build."
        ) from exc


def _has_ffmpeg(ffmpeg_location: Optional[str] = None) -> bool:
    if ffmpeg_location and os.path.exists(ffmpeg_location):
        return True
    return bool(shutil.which("ffmpeg"))


def _is_muxer_friendly_codec(vcodec: str, acodec: str, ext: str) -> bool:
    """True when Android MediaMuxer (MP4) can safely remux this stream without FFmpeg."""
    ext_l = (ext or "").lower()
    vc = (vcodec or "none").lower()
    ac = (acodec or "none").lower()
    video_ok = vc == "none" or vc.startswith(("avc", "h264", "hev", "hvc", "h265", "mp4v"))
    audio_ok = ac == "none" or ac.startswith(("mp4a", "aac"))
    return ext_l in ("mp4", "m4a", "m4v") and video_ok and audio_ok


def _pick_best_thumbnail(info: Dict[str, Any]) -> str:
    direct = str(info.get("thumbnail") or "").strip()
    if direct.startswith("https://"):
        return direct
    thumbs = info.get("thumbnails") or []
    best_url = direct
    best_score = -1
    for t in thumbs:
        if not isinstance(t, dict):
            continue
        u = str(t.get("url") or "").strip()
        if not u.startswith(("https://", "http://")):
            continue
        score = int(t.get("width") or 0) * int(t.get("height") or 0)
        if u.startswith("https://"):
            score += 100
        if score >= best_score:
            best_score = score
            best_url = u
    return best_url


def _build_base_opts(
    cookie_file: Optional[str] = None,
    max_rate_bytes: Optional[int] = None,
    ffmpeg_location: Optional[str] = None,
) -> Dict[str, Any]:
    opts: Dict[str, Any] = {
        "noplaylist": True,
        "quiet": True,
        "no_warnings": True,
        "socket_timeout": 25,
        "retries": 4,
        "extractor_retries": 4,
        "fragment_retries": 4,
        "ignoreerrors": False,
        "nocheckcertificate": False,
        "restrictfilenames": True,
        "geo_bypass": False,
        "http_headers": {
            "User-Agent": (
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
            ),
            "Accept-Language": "en-US,en;q=0.9",
        },
    }
    if cookie_file and os.path.isfile(cookie_file):
        opts["cookiefile"] = cookie_file
    if max_rate_bytes and int(max_rate_bytes) > 0:
        opts["ratelimit"] = int(max_rate_bytes)
    if ffmpeg_location and os.path.exists(ffmpeg_location):
        opts["ffmpeg_location"] = ffmpeg_location
    return opts


def get_engine_version() -> str:
    """Return installed yt-dlp version string or 'not-bundled'."""
    try:
        yt_dlp = _import_ytdlp()
        return str(getattr(yt_dlp.version, "__version__", "unknown"))
    except Exception:
        return "not-bundled"


def fetch_info(url: str, cookie_file: Optional[str] = None) -> str:
    """
    Inspect a media URL without downloading and return a structured JSON string.
    Schema: { ok, title, uploader, durationSec, thumbnailUrl, sourceName, engineVersion, formats: [...] }
    """
    try:
        safe_url = validate_public_url(url)
    except ValueError as exc:
        return json.dumps({
            "ok": False,
            "errorCode": ERROR_INVALID_URL,
            "message": str(exc),
            "retryable": False,
            "sanitizedDetail": mask_sensitive(str(exc)),
        })

    try:
        yt_dlp = _import_ytdlp()
        opts = _build_base_opts(cookie_file=cookie_file or None)
        opts["skip_download"] = True

        with yt_dlp.YoutubeDL(opts) as ydl:
            info = ydl.extract_info(safe_url, download=False)

        if not info:
            raise RuntimeError("No metadata returned for this URL.")

        if info.get("_has_drm") or info.get("drm"):
            return json.dumps({
                "ok": False,
                "errorCode": ERROR_DRM_PROTECTED,
                "message": "This media is DRM-protected and cannot be downloaded.",
                "retryable": False,
                "sanitizedDetail": "DRM flag detected in metadata.",
            })

        formats_out: List[Dict[str, Any]] = []
        raw_formats = info.get("formats") or []
        seen_keys = set()

        for fmt in raw_formats:
            fmt_id = str(fmt.get("format_id") or "")
            if not fmt_id or fmt.get("has_drm"):
                continue
            vcodec = fmt.get("vcodec") or "none"
            acodec = fmt.get("acodec") or "none"
            if vcodec == "none" and acodec == "none":
                continue

            ext = str(fmt.get("ext") or "mp4")
            height = fmt.get("height") or 0
            abr = fmt.get("abr") or 0
            size = fmt.get("filesize") or fmt.get("filesize_approx") or 0
            has_video = vcodec != "none"
            has_audio = acodec != "none"
            requires_merge = has_video and not has_audio
            muxer_friendly = _is_muxer_friendly_codec(vcodec, acodec, ext)

            if has_video:
                if not requires_merge:
                    suffix = " • Ready"
                elif muxer_friendly:
                    suffix = " • Mux"
                else:
                    suffix = " • HD Auto"
                label = (f"{height}p {ext.upper()}" if height else f"Video {ext.upper()}") + suffix
            else:
                label = f"Audio {int(abr)}kbps {ext.upper()}" if abr else f"Audio {ext.upper()}"

            dedupe_key = (label, has_video, has_audio, ext)
            if dedupe_key in seen_keys:
                continue
            seen_keys.add(dedupe_key)

            formats_out.append({
                "formatId": fmt_id,
                "label": label,
                "ext": ext,
                "height": int(height),
                "bitrateKbps": int(abr) if abr else 0,
                "estimatedBytes": int(size) if size else 0,
                "hasVideo": has_video,
                "hasAudio": has_audio,
                "requiresMerge": requires_merge,
                "muxerFriendly": muxer_friendly,
            })

        # Always guarantee a ready-to-play auto fallback so one-tap downloads succeed even without FFmpeg
        if not any(f["hasVideo"] and f["hasAudio"] and f["ext"] == "mp4" for f in formats_out):
            formats_out.append({
                "formatId": "best[ext=mp4][vcodec!=none][acodec!=none]/best[ext=mp4]/best",
                "label": "Best Video MP4 • Ready",
                "ext": "mp4",
                "height": int(info.get("height") or 0),
                "bitrateKbps": 0,
                "estimatedBytes": int(info.get("filesize") or info.get("filesize_approx") or 0),
                "hasVideo": True,
                "hasAudio": True,
                "requiresMerge": False,
                "muxerFriendly": True,
            })

        # Priority: 1) Progressive MP4 Ready, 2) Progressive other, 3) Android MediaMuxer-compatible H.264/HEVC MP4, 4) Exotic codecs, 5) Audio
        def _fmt_sort_key(f: Dict[str, Any]):
            if f["hasVideo"] and f["hasAudio"] and f["ext"] == "mp4":
                tier = 4
            elif f["hasVideo"] and f["hasAudio"]:
                tier = 3
            elif f["hasVideo"] and f.get("muxerFriendly", False):
                tier = 2
            elif f["hasVideo"]:
                tier = 1
            else:
                tier = 0
            return (tier, f["height"], f["bitrateKbps"])

        formats_out.sort(key=_fmt_sort_key, reverse=True)

        best_thumb = _pick_best_thumbnail(info)
        gallery_items: List[Dict[str, Any]] = []
        try:
            import media_images  # type: ignore

            yt_id = media_images.extract_youtube_id(safe_url)
            if yt_id:
                gallery_items = media_images.parse_youtube_thumbnails(
                    yt_id, verify_head=True, url_validator=validate_public_url
                )
            elif best_thumb:
                gallery_items = [
                    media_images._make_item(
                        best_thumb,
                        1,
                        label="Cover / Thumbnail",
                        is_thumbnail=True,
                        referer=safe_url,
                    )
                ]
        except Exception:
            if best_thumb:
                gallery_items = [{
                    "id": "img_1",
                    "url": best_thumb,
                    "previewUrl": best_thumb,
                    "label": "Cover / Thumbnail",
                    "ext": "jpg",
                    "width": 0,
                    "height": 0,
                    "estimatedBytes": 0,
                    "isVideo": False,
                    "isThumbnail": True,
                    "referer": safe_url,
                }]

        return json.dumps({
            "ok": True,
            "url": safe_url,
            "title": sanitize_filename(info.get("title") or "Untitled Media"),
            "uploader": str(info.get("uploader") or info.get("channel") or "Unknown source")[:80],
            "durationSec": int(info.get("duration") or 0),
            "thumbnailUrl": best_thumb or (gallery_items[0]["url"] if gallery_items else ""),
            "sourceName": str(info.get("extractor_key") or urlparse(safe_url).netloc or "Web"),
            "engineVersion": get_engine_version(),
            "mediaKind": "mixed" if gallery_items else "video",
            "formats": formats_out[:14],
            "galleryItems": gallery_items,
        })
    except Exception as exc:
        err = map_error_code(str(exc))
        # Automatically fall back to photo / carousel / public OG extractor when yt-dlp
        # fails on photo posts (Instagram /p/, TikTok /photo/, Facebook /share/p/, web pages).
        if err["errorCode"] in (ERROR_FORMAT_UNAVAILABLE, ERROR_AUTH_REQUIRED, ERROR_ENGINE_OUTDATED):
            try:
                import media_images  # type: ignore

                img_payload = json.loads(
                    media_images.extract_media_items(
                        safe_url,
                        cookie_file=cookie_file or None,
                        url_validator=validate_public_url,
                    )
                )
                if img_payload.get("ok") and img_payload.get("items"):
                    items = img_payload["items"]
                    formats_fallback: List[Dict[str, Any]] = []
                    # Expose any embedded videos as regular format choices too
                    for it in items:
                        if it.get("isVideo"):
                            formats_fallback.append({
                                "formatId": f"direct_url::{it['url']}",
                                "label": f"{it.get('label') or 'Video'} MP4 • Direct",
                                "ext": it.get("ext") or "mp4",
                                "height": int(it.get("height") or 0),
                                "bitrateKbps": 0,
                                "estimatedBytes": int(it.get("estimatedBytes") or 0),
                                "hasVideo": True,
                                "hasAudio": True,
                                "requiresMerge": False,
                            })
                    # Expose TikTok slideshow background music if present
                    audio_url = img_payload.get("audioUrl") or ""
                    if audio_url:
                        formats_fallback.append({
                            "formatId": f"direct_url::{audio_url}",
                            "label": "Slideshow Audio MP3 • Direct",
                            "ext": "mp3",
                            "height": 0,
                            "bitrateKbps": 0,
                            "estimatedBytes": 0,
                            "hasVideo": False,
                            "hasAudio": True,
                            "requiresMerge": False,
                        })
                    first_thumb = next((x["url"] for x in items if not x.get("isVideo")), "")
                    return json.dumps({
                        "ok": True,
                        "url": img_payload.get("url") or safe_url,
                        "title": sanitize_filename(img_payload.get("title") or "FluxFetch Photos"),
                        "uploader": str(img_payload.get("uploader") or "Web")[:80],
                        "durationSec": 0,
                        "thumbnailUrl": first_thumb,
                        "sourceName": str(img_payload.get("sourceName") or "Web"),
                        "engineVersion": get_engine_version(),
                        "mediaKind": img_payload.get("mediaKind") or ("carousel" if len(items) > 1 else "image"),
                        "formats": formats_fallback,
                        "galleryItems": items,
                    })
                elif img_payload.get("errorCode") == ERROR_AUTH_REQUIRED:
                    img_payload["sanitizedDetail"] = err.get("sanitizedDetail", "")
                    return json.dumps(img_payload)
            except Exception:
                pass
        err["ok"] = False
        return json.dumps(err)


def extract_gallery(url: str, cookie_file: Optional[str] = None) -> str:
    """Dedicated entrypoint for extracting photos, carousels, slideshows, and thumbnails."""
    import media_images  # type: ignore

    return media_images.extract_media_items(
        url,
        cookie_file=cookie_file or None,
        url_validator=validate_public_url,
    )


def download_image_fallback(
    url: str,
    out_path: str,
    referer: str = "",
    cookie_file: Optional[str] = None,
) -> str:
    """Binary fallback downloader for CDN image URLs that returned HTTP 400/403 in OkHttp."""
    import media_images  # type: ignore

    return media_images.download_binary_url(
        url=url,
        out_path=out_path,
        referer=referer or None,
        cookie_file=cookie_file or None,
        url_validator=validate_public_url,
    )


def download_media(
    url: str,
    out_dir: str,
    format_id: str,
    callback: Optional[Callable[[str], None]] = None,
    cookie_file: Optional[str] = None,
    max_rate_bytes: Optional[int] = None,
    cancel_flag_path: Optional[str] = None,
    requires_merge: bool = False,
    ffmpeg_location: Optional[str] = None,
) -> str:
    """
    Download media into app-private `out_dir` and report throttled JSON progress updates
    via `callback(json_str)`. Never invokes Android UI APIs directly.
    Supports FFmpeg merge/remux when `ffmpeg_location` or system `ffmpeg` is available,
    or returns `videoPath` + `audioPath` for native Android MediaMuxer merging.
    """
    try:
        safe_url = validate_public_url(url)
    except ValueError as exc:
        return json.dumps({
            "ok": False,
            "errorCode": ERROR_INVALID_URL,
            "message": str(exc),
            "retryable": False,
            "sanitizedDetail": mask_sensitive(str(exc)),
        })

    os.makedirs(out_dir, exist_ok=True)
    last_emit = 0.0
    last_downloaded = 0
    last_total = 0
    downloaded_parts: List[str] = []

    def _emit(payload: Dict[str, Any], force: bool = False) -> None:
        nonlocal last_emit
        if callback is None or callback == "":
            return
        now = time.monotonic()
        if force or (now - last_emit) >= PROGRESS_THROTTLE_SEC:
            last_emit = now
            encoded = json.dumps(payload)
            try:
                if hasattr(callback, "emit"):
                    callback.emit(encoded)
                elif callable(callback):
                    callback(encoded)
            except Exception:
                pass

    def _progress_hook(d: Dict[str, Any]) -> None:
        nonlocal last_downloaded, last_total
        if cancel_flag_path and os.path.exists(cancel_flag_path):
            raise RuntimeError("CANCELLED_BY_USER")

        status = d.get("status")
        if status == "downloading":
            downloaded = int(d.get("downloaded_bytes") or 0)
            total = int(d.get("total_bytes") or d.get("total_bytes_estimate") or 0)
            last_downloaded = max(last_downloaded, downloaded)
            last_total = max(last_total, total)
            speed = float(d.get("speed") or 0.0)
            eta = int(d.get("eta") or -1)
            progress = (downloaded / total) if total > 0 else 0.0
            _emit({
                "state": "DOWNLOADING",
                "downloadedBytes": downloaded,
                "totalBytes": total,
                "progress": max(0.0, min(0.95, progress)),
                "speedBytesPerSec": speed,
                "etaSeconds": eta,
            })
        elif status == "finished":
            filename = str(d.get("filename") or "")
            if filename and os.path.isfile(filename):
                downloaded_parts.append(filename)
                fsize = os.path.getsize(filename)
                last_downloaded = max(last_downloaded, fsize)
                last_total = max(last_total, fsize)
            _emit({
                "state": "MERGING" if requires_merge else "EXPORTING",
                "downloadedBytes": last_downloaded,
                "totalBytes": last_total,
                "progress": 0.96 if requires_merge else 0.99,
                "filename": os.path.basename(filename),
            }, force=True)

    def _download_single(yt_dlp_mod, fmt_selector: str, base: Dict[str, Any]) -> Dict[str, Any]:
        opts = dict(base)
        opts.update({
            "format": fmt_selector,
            "outtmpl": os.path.join(out_dir, "%(title).100s_%(id)s.%(ext)s"),
        })
        if _has_ffmpeg(ffmpeg_location):
            opts["merge_output_format"] = "mp4"
        with yt_dlp_mod.YoutubeDL(opts) as ydl:
            info_local = ydl.extract_info(safe_url, download=True)
            path_local = ydl.prepare_filename(info_local)
        if not os.path.isfile(path_local):
            stem, _ = os.path.splitext(path_local)
            for candidate_ext in (".mp4", ".m4a", ".webm", ".mkv"):
                cand = f"{stem}{candidate_ext}"
                if os.path.isfile(cand):
                    path_local = cand
                    break
        if not os.path.isfile(path_local) and downloaded_parts:
            existing = [p for p in downloaded_parts if os.path.isfile(p)]
            if existing:
                path_local = max(existing, key=lambda p: os.path.getsize(p))
        return {"info": info_local, "path": path_local}

    try:
        yt_dlp = _import_ytdlp()
        ffmpeg_available = _has_ffmpeg(ffmpeg_location)
        base_opts = _build_base_opts(
            cookie_file=cookie_file or None,
            max_rate_bytes=max_rate_bytes,
            ffmpeg_location=ffmpeg_location or None,
        )
        base_opts.update({
            "restrictfilenames": True,
            "continuedl": True,
            "part": True,
            "progress_hooks": [_progress_hook],
        })

        info = None
        final_path = ""
        video_part = ""
        audio_part = ""
        progressive_fallback = "best[ext=mp4][vcodec!=none][acodec!=none]/best[ext=mp4]/best"

        # Without FFmpeg on Android, try dual-track download for H.264/HEVC+AAC streams;
        # if either track is unavailable or uses VP9/AV1/Opus (which MediaMuxer rejects),
        # automatically fall back to a ready-to-play progressive MP4 stream.
        if requires_merge and not ffmpeg_available and format_id and "+" not in format_id and "/" not in format_id:
            try:
                video_opts = dict(base_opts)
                video_opts.update({
                    "format": format_id,
                    "outtmpl": os.path.join(out_dir, "%(title).90s_%(id)s_v.%(ext)s"),
                })
                with yt_dlp.YoutubeDL(video_opts) as ydl:
                    v_info = ydl.extract_info(safe_url, download=True)
                    v_candidate = ydl.prepare_filename(v_info)
                info = v_info
                v_codec = str((v_info or {}).get("vcodec") or "")
                v_ext = os.path.splitext(v_candidate)[1].lstrip(".").lower()

                if not _is_muxer_friendly_codec(v_codec, "none", v_ext):
                    raise RuntimeError(f"INCOMPATIBLE_MUX_CODEC: {v_codec or v_ext}")

                audio_opts = dict(base_opts)
                audio_opts.update({
                    "format": "bestaudio[ext=m4a][acodec^=mp4a]/bestaudio[ext=m4a]",
                    "outtmpl": os.path.join(out_dir, "%(title).90s_%(id)s_a.%(ext)s"),
                })
                with yt_dlp.YoutubeDL(audio_opts) as ydl:
                    a_info = ydl.extract_info(safe_url, download=True)
                    a_candidate = ydl.prepare_filename(a_info)

                if os.path.isfile(v_candidate) and os.path.isfile(a_candidate):
                    return json.dumps({
                        "ok": True,
                        "filePath": "",
                        "videoPath": v_candidate,
                        "audioPath": a_candidate,
                        "title": sanitize_filename((v_info or {}).get("title") or "FluxFetch Media"),
                        "ext": "mp4",
                        "bytesWritten": os.path.getsize(v_candidate) + os.path.getsize(a_candidate),
                        "sourceName": str((v_info or {}).get("extractor_key") or "Web"),
                        "engineVersion": get_engine_version(),
                    })
                raise RuntimeError("INCOMPATIBLE_MUX_CODEC: missing compatible audio track")
            except Exception as mux_exc:
                if "CANCELLED_BY_USER" in str(mux_exc):
                    raise
                # Remove incompatible temp track parts before falling back to ready MP4
                for p in list(downloaded_parts):
                    try:
                        if os.path.isfile(p) and (p.endswith("_v.mp4") or p.endswith("_v.webm") or p.endswith("_a.m4a")):
                            os.remove(p)
                    except Exception:
                        pass
                downloaded_parts.clear()
                res = _download_single(yt_dlp, progressive_fallback, base_opts)
                info = res["info"]
                final_path = res["path"]
        else:
            selected_format = resolve_format_selector(format_id, requires_merge=requires_merge and ffmpeg_available)
            if not ffmpeg_available and ("+" in selected_format):
                selected_format = progressive_fallback
            try:
                res = _download_single(yt_dlp, selected_format, base_opts)
                info = res["info"]
                final_path = res["path"]
            except Exception as fmt_exc:
                if "CANCELLED_BY_USER" in str(fmt_exc) or selected_format == progressive_fallback:
                    raise
                res = _download_single(yt_dlp, progressive_fallback, base_opts)
                info = res["info"]
                final_path = res["path"]

        if not os.path.isfile(final_path) and len(downloaded_parts) >= 2:
            existing = [p for p in downloaded_parts if os.path.isfile(p)]
            if len(existing) >= 2:
                video_part, audio_part = existing[0], existing[1]

        return json.dumps({
            "ok": True,
            "filePath": final_path if os.path.isfile(final_path) else "",
            "videoPath": video_part,
            "audioPath": audio_part,
            "title": sanitize_filename((info or {}).get("title") or "FluxFetch Media"),
            "ext": os.path.splitext(final_path)[1].lstrip(".") or "mp4",
            "bytesWritten": os.path.getsize(final_path) if os.path.isfile(final_path) else 0,
            "sourceName": str((info or {}).get("extractor_key") or "Web"),
            "engineVersion": get_engine_version(),
        })
    except Exception as exc:
        if "CANCELLED_BY_USER" in str(exc):
            return json.dumps({
                "ok": False,
                "errorCode": "CANCELLED",
                "message": "Download cancelled.",
                "retryable": False,
                "sanitizedDetail": "User cancelled active task.",
            })
        err = map_error_code(str(exc))
        err["ok"] = False
        return json.dumps(err)
