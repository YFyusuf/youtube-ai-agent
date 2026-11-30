"""PUBLISH öncesi kalite kontrolü: yüklenecek video ve kapak YouTube'un beklediği gibi mi?

Eksik/bozuk paketin yüklenmesini engeller. Sorunları insan diliyle listeler.
"""
from __future__ import annotations

import json
import subprocess
from pathlib import Path

from PIL import Image

THUMB_SIZE = (1280, 720)
SHORT_THUMB_SIZE = (1080, 1920)    # Shorts/Reels dikey kapak
THUMB_MAX_BYTES = 2 * 1024 * 1024
LONG_MIN_SECONDS = 60
SHORT_MAX_SECONDS = 180            # YouTube Shorts üst sınırı
SHORT_MIN_SECONDS = 5


def probe_video(path: Path) -> dict:
    out = subprocess.run(
        ["ffprobe", "-v", "error", "-show_entries", "stream=codec_type,width,height:format=duration",
         "-of", "json", str(path)], capture_output=True, text=True)
    if out.returncode != 0:
        return {}
    data = json.loads(out.stdout or "{}")
    streams = data.get("streams", [])
    video = next((s for s in streams if s.get("codec_type") == "video"), {})
    return {
        "width": video.get("width"),
        "height": video.get("height"),
        "hasAudio": any(s.get("codec_type") == "audio" for s in streams),
        "duration": round(float(data.get("format", {}).get("duration") or 0), 2),
    }


def check(video: Path, thumbnail: Path, width: int, height: int, is_short: bool) -> dict:
    problems = []
    info = {}
    if not video.is_file() or video.stat().st_size == 0:
        problems.append("Video dosyası yok. Önce Video kurgusu adımını çalıştır.")
    else:
        info = probe_video(video)
        if not info:
            problems.append("Video dosyası okunamadı (bozuk olabilir). Kurguyu yeniden çalıştır.")
        else:
            if (info["width"], info["height"]) != (width, height):
                problems.append(f"Video çözünürlüğü {info['width']}x{info['height']}, beklenen {width}x{height}.")
            if not info["hasAudio"]:
                problems.append("Videoda ses yok.")
            d = info["duration"]
            if is_short and not SHORT_MIN_SECONDS <= d <= SHORT_MAX_SECONDS:
                problems.append(f"Short süresi {SHORT_MIN_SECONDS}-{SHORT_MAX_SECONDS} sn olmalı ({d:.0f} sn).")
            if not is_short and d < LONG_MIN_SECONDS:
                problems.append(f"Uzun video en az {LONG_MIN_SECONDS} sn olmalı ({d:.0f} sn).")

    thumb = {}
    if not thumbnail.is_file():
        problems.append("Kapak görseli yok. Önce Kapak görseli adımını çalıştır.")
    else:
        try:
            with Image.open(thumbnail) as img:
                thumb = {"width": img.width, "height": img.height, "bytes": thumbnail.stat().st_size}
        except OSError:
            problems.append("Kapak görseli açılamadı (bozuk olabilir).")
        else:
            expected = SHORT_THUMB_SIZE if is_short else THUMB_SIZE
            if (thumb["width"], thumb["height"]) != expected:
                problems.append(f"Kapak {thumb['width']}x{thumb['height']}, beklenen {expected[0]}x{expected[1]}.")
            if thumb["bytes"] > THUMB_MAX_BYTES:
                problems.append("Kapak 2 MB'dan büyük; YouTube kabul etmez.")
    return {"ok": not problems, "problems": problems, "video": info, "thumbnail": thumb}
