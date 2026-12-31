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
        user_msg = "Sign-in or authorization is required. Only access media you own or have permission to save."
    elif re.search(r"\b(geo[- ]?block(?:ed)?|geo[- ]?restrict(?:ed)?|not available in your country|blocked in your region)\b", msg):
        code = ERROR_GEO_BLOCKED
        user_msg = "This media is restricted in your region."
    elif re.search(r"\b(429|too many requests|rate[- ]?limit(?:ed)?|throttl(?:ed|ing)|captcha)\b", msg):
        code = ERROR_RATE_LIMITED
        user_msg = "Source rate-limited this request. Wait a moment before retrying."
    elif re.search(r"\b(no space left|enospc|disk full|out of space|storage full)\b", msg):
        code = ERROR_STORAGE_FULL
        user_msg = "Not enough free storage space for download and merge."
    elif re.search(r"\b(requested format|format (?:is )?not available|no video formats|no video in this post|there is no video)\b", msg):
        code = ERROR_FORMAT_UNAVAILABLE
        user_msg = "No video format found for this link; checking photos and gallery media."
    elif re.search(r"\b(unsupported url|unable to extract|extractor|nsig|signature extraction|engine_outdated)\b", msg):
        code = ERROR_ENGINE_OUTDATED
        user_msg = "The site layout changed or this link requires an updated yt-dlp build."
    elif re.search(r"\b(timed out|timeout|connection reset|network|unreachable|gaierror|ssl|eof)\b", msg):
        code = ERROR_NETWORK_DROP
        user_msg = "Network connection dropped. Retry when your connection stabilizes."
    else:
        code = ERROR_NETWORK_DROP
        user_msg = "Unable to process this link right now."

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


def _build_base_opts(
    cookie_file: Optional[str] = None,
    max_rate_bytes: Optional[int] = None,
    ffmpeg_location: Optional[str] = None,
) -> Dict[str, Any]:
    opts: Dict[str, Any] = {
        "noplaylist": True,
        "quiet": True,
        "no_warnings": True,
        "socket_timeout": DEFAULT_SOCKET_TIMEOUT_SEC,
        "retries": 3,
        "extractor_retries": 3,
        "fragment_retries": 3,
        "ignoreerrors": False,
        "nocheckcertificate": False,
        "restrictfilenames": True,
        "geo_bypass": False,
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

            if has_video:
                suffix = " • Mux" if requires_merge else " • Ready"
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
            })

        # Always guarantee at least one direct muxed option when a site exposes formats weirdly
        if not formats_out or not any(f["hasVideo"] and f["hasAudio"] for f in formats_out):
            formats_out.append({
                "formatId": "best[ext=mp4]/best",
                "label": "Best Video MP4 • Auto",
                "ext": "mp4",
                "height": int(info.get("height") or 0),
                "bitrateKbps": 0,
                "estimatedBytes": int(info.get("filesize") or info.get("filesize_approx") or 0),
                "hasVideo": True,
                "hasAudio": True,
                "requiresMerge": False,
            })

        # Sort ready-to-play combined MP4 formats first so one-tap download works without FFmpeg
        formats_out.sort(
            key=lambda f: (
                2 if (f["hasVideo"] and f["hasAudio"] and f["ext"] == "mp4") else (1 if (f["hasVideo"] and f["hasAudio"]) else 0),
                1 if f["hasVideo"] else 0,
                f["height"],
                f["bitrateKbps"],
            ),
            reverse=True,
        )

        gallery_items: List[Dict[str, Any]] = []
        try:
            import media_images  # type: ignore

            yt_id = media_images.extract_youtube_id(safe_url)
            if yt_id:
                gallery_items = media_images.parse_youtube_thumbnails(
                    yt_id, verify_head=True, url_validator=validate_public_url
                )
            elif info.get("thumbnail"):
                gallery_items = [
                    media_images._make_item(
                        str(info.get("thumbnail")),
                        1,
                        label="Cover / Thumbnail",
                        is_thumbnail=True,
                        referer=safe_url,
                    )
                ]
        except Exception:
            if info.get("thumbnail"):
                gallery_items = [{
                    "id": "img_1",
                    "url": str(info.get("thumbnail")),
                    "previewUrl": str(info.get("thumbnail")),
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
            "thumbnailUrl": str(info.get("thumbnail") or (gallery_items[0]["url"] if gallery_items else "")),
            "sourceName": str(info.get("extractor_key") or urlparse(safe_url).netloc or "Web"),
            "engineVersion": get_engine_version(),
            "mediaKind": "mixed" if gallery_items else "video",
            "formats": formats_out[:12],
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
        if cancel_flag_path and os.path.exists(cancel_flag_path):
            raise RuntimeError("CANCELLED_BY_USER")

        status = d.get("status")
        if status == "downloading":
            downloaded = int(d.get("downloaded_bytes") or 0)
            total = int(d.get("total_bytes") or d.get("total_bytes_estimate") or 0)
            speed = float(d.get("speed") or 0.0)
            eta = int(d.get("eta") or -1)
            progress = (downloaded / total) if total > 0 else 0.0
            _emit({
                "state": "DOWNLOADING",
                "downloadedBytes": downloaded,
                "totalBytes": total,
                "progress": max(0.0, min(1.0, progress)),
                "speedBytesPerSec": speed,
                "etaSeconds": eta,
            })
        elif status == "finished":
            filename = str(d.get("filename") or "")
            if filename and os.path.isfile(filename):
                downloaded_parts.append(filename)
            _emit({
                "state": "MERGING" if requires_merge else "EXPORTING",
                "progress": 0.96 if requires_merge else 0.99,
                "filename": os.path.basename(filename),
            }, force=True)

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

        # Without FFmpeg on Android, download separate video & audio streams cleanly so
        # Kotlin's MediaMuxerProcessor merges them without yt-dlp throwing an FFmpeg error.
        if requires_merge and not ffmpeg_available and format_id and "+" not in format_id and "/" not in format_id:
            video_opts = dict(base_opts)
            video_opts.update({
                "format": format_id,
                "outtmpl": os.path.join(out_dir, "%(title).90s_%(id)s_v.%(ext)s"),
            })
            with yt_dlp.YoutubeDL(video_opts) as ydl:
                info = ydl.extract_info(safe_url, download=True)
                video_part = ydl.prepare_filename(info)

            audio_opts = dict(base_opts)
            audio_opts.update({
                "format": "bestaudio[ext=m4a]/bestaudio",
                "outtmpl": os.path.join(out_dir, "%(title).90s_%(id)s_a.%(ext)s"),
            })
            with yt_dlp.YoutubeDL(audio_opts) as ydl:
                audio_info = ydl.extract_info(safe_url, download=True)
                audio_part = ydl.prepare_filename(audio_info)

            if os.path.isfile(video_part) and os.path.isfile(audio_part):
                return json.dumps({
                    "ok": True,
                    "filePath": "",
                    "videoPath": video_part,
                    "audioPath": audio_part,
                    "title": sanitize_filename((info or {}).get("title") or "FluxFetch Media"),
                    "ext": "mp4",
                    "bytesWritten": os.path.getsize(video_part) + os.path.getsize(audio_part),
                    "sourceName": str((info or {}).get("extractor_key") or "Web"),
                    "engineVersion": get_engine_version(),
                })
            final_path = video_part if os.path.isfile(video_part) else ""
        else:
            selected_format = resolve_format_selector(format_id, requires_merge=requires_merge and ffmpeg_available)
            if not ffmpeg_available and ("+" in selected_format):
                selected_format = "best[ext=mp4]/best"

            opts = dict(base_opts)
            opts.update({
                "format": selected_format,
                "outtmpl": os.path.join(out_dir, "%(title).100s_%(id)s.%(ext)s"),
            })
            if ffmpeg_available:
                opts["merge_output_format"] = "mp4"

            with yt_dlp.YoutubeDL(opts) as ydl:
                info = ydl.extract_info(safe_url, download=True)
                final_path = ydl.prepare_filename(info)

            if not os.path.isfile(final_path):
                stem, _ = os.path.splitext(final_path)
                candidate_mp4 = f"{stem}.mp4"
                if os.path.isfile(candidate_mp4):
                    final_path = candidate_mp4

        video_part = None
        audio_part = None
        if not os.path.isfile(final_path) and len(downloaded_parts) >= 2:
            video_part = downloaded_parts[0]
            audio_part = downloaded_parts[1]

        return json.dumps({
            "ok": True,
            "filePath": final_path if os.path.isfile(final_path) else "",
            "videoPath": video_part or "",
            "audioPath": audio_part or "",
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
