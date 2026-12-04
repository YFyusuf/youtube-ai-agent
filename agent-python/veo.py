"""Sahne görselini kısa sessiz video klibe çevirir (Google Veo, Vertex AI).

Giriş: bilgisayardaki Google girişi (gcloud auth application-default login); proje .env'de
GOOGLE_CLOUD_PROJECT (ve isteğe bağlı GOOGLE_CLOUD_LOCATION, varsayılan us-central1).
Ücret kullanıcının Google Cloud hesabına (kredisine) yazılır; klip sadece kullanıcı arayüzde
"Hareketlendir"e basınca üretilir, pipeline kendiliğinden çağırmaz.

Klip sessizdir: diyalog ve anlatım kendi ses katmanında kalır. Dudak senkronu yok; komut
konuşma/ağız hareketi istemez, sadece doğal hareket (yağmur, saç, nefes, bakış, kamera).
"""
from __future__ import annotations

import os
import re
import time
from pathlib import Path

# Arayüzdeki seçenekler. Fiyat saniye başına, sessiz 720p (Vertex fiyat sayfası, 2026-12; tahmini)
MODELS = {
    "LITE": {"id": "veo-3.1-lite-generate-001", "perSecond": 0.03, "label": "Veo 3.1 Lite"},
    "FAST": {"id": "veo-3.1-fast-generate-001", "perSecond": 0.08, "label": "Veo 3.1 Fast"},
}
DEFAULT_MODEL = "LITE"
# Karakterli sahne: Veo gerçekçi yüzü görselden canlandırmıyor ("ünlü" filtresi), ama onaylı kartlar
# referans (ASSET) verilirse sahneyi metinden çekiyor. Bu özellik Lite'ta yok ve sadece 8 sn destekleniyor.
REFERENCE_MODEL = "FAST"
REFERENCE_SECONDS = 8
MAX_REFERENCES = 3
DURATIONS = (4, 6, 8)          # Veo'nun kabul ettiği klip süreleri (sn)
POLL_SECONDS = 10
TIMEOUT_SECONDS = 600
TAG = re.compile(r"\[([A-Z0-9]+(?:_[A-Z0-9]+)*)\]")

MOTION_SUFFIX = ("Subtle, slow, realistic natural motion only: breathing, blinking, small head and eye "
                 "movements, hair and clothes moving slightly, rain, light and reflections. Cinematic, "
                 "mostly static camera with a very slow push-in. Keep faces and identities exactly as in "
                 "the image. Silent scene: nobody talks, mouths stay closed or still.")
NEGATIVE = ("talking, lip movement, open mouth speaking, subtitles, text, watermark, morphing faces, "
            "extra people, extra limbs, fast camera movement")
# Konuşma klibinde ağız hareketi istenir: olumsuz komutta konuşma yasağı yok
NEGATIVE_TALK = "subtitles, text, watermark, morphing faces, extra limbs, fast camera movement"


TALK_SUFFIX = ("Only {speakers} talks, facing the camera, with natural lip and jaw movement, as if saying a few "
               "short lines; small head movements, blinking, breathing.{listeners} Mostly static camera, slow push-in. "
               "Cinematic, moody, realistic. Keep each person's face, hair and clothes exactly as in their reference "
               "image. No subtitles, no text.")
# Konuşmayan karakter: Veo sesi duymaz, ağzını oynatmasın diye dinlediği ve arkadan göründüğü açıkça yazılır
LISTEN_SUFFIX = (" {listeners} only listens in silence with mouth closed, seen from behind or over the shoulder, "
                 "face turned away from the camera.")
# Çıktı filtresine takılırsa (yüz yakın plan) bir kez daha geniş kadrajla denenir
WIDER = "Medium-wide shot, the people are seen from a little further away. "


class VeoError(Exception):
    """Kullanıcıya gösterilebilir sebep (Spring adım loguna / karta yazar)."""


def pick_duration(seconds: float | None) -> int:
    """Sahneyi kaplayan en kısa klip süresi; uzun sahnede 8 sn (kurgu son kareyi bekletir)."""
    for d in DURATIONS:
        if seconds is None or seconds <= d:
            return d
    return DURATIONS[-1]


def estimated_cost(model: str, seconds: int) -> float:
    return round(MODELS[model]["perSecond"] * seconds, 2)


def motion_prompt(scene_prompt: str, names: dict[str, str]) -> str:
    """Sahne komutundaki [ETİKET]ler adla değişir (Veo görseli zaten görür), sonuna hareket kuralları."""
    text = TAG.sub(lambda m: names.get(m.group(1), m.group(1).replace("_", " ").title()), scene_prompt or "")
    return f"{text.strip().rstrip('.')}. {MOTION_SUFFIX}"


def _client():
    project = os.getenv("GOOGLE_CLOUD_PROJECT", "").strip()
    if not project:
        raise VeoError("GOOGLE_CLOUD_PROJECT tanımlı değil (agent-python/.env).")
    try:
        from google import genai
    except ImportError:
        raise VeoError("google-genai kurulu değil (agent-python/requirements.txt).")
    try:
        return genai.Client(vertexai=True, project=project,
                            location=os.getenv("GOOGLE_CLOUD_LOCATION", "us-central1").strip() or "us-central1")
    except Exception as ex:   # google.auth.exceptions.DefaultCredentialsError vb.
        raise VeoError("Google girişi bulunamadı; terminalde 'gcloud auth application-default login' çalıştır. "
                       f"({type(ex).__name__})")


def _image(path: Path):
    from google.genai import types
    mime = "image/png" if path.suffix.lower() == ".png" else "image/jpeg"
    return types.Image(image_bytes=path.read_bytes(), mime_type=mime)


def generate(image: Path, prompt: str, model: str, vertical: bool, seconds: int, output: Path) -> Path:
    """Görselden sessiz klip üretir, output'a atomik yazar."""
    if model not in MODELS:
        raise VeoError(f"Bilinmeyen model: {model}. Seçenekler: {', '.join(MODELS)}.")
    if seconds not in DURATIONS:
        raise VeoError(f"Klip süresi {', '.join(map(str, DURATIONS))} sn olabilir.")
    if not image.is_file():
        raise VeoError(f"Sahne görseli yok: {image.name}. Önce görseli üret.")
    from google.genai import types
    return _run(model, types.GenerateVideosSource(prompt=prompt, image=_image(image)),
                dict(aspect_ratio="9:16" if vertical else "16:9", duration_seconds=seconds), output)


def character_prompt(scene_prompt: str, names: dict[str, str], speakers: list[str]) -> str:
    """Sahne komutu + konuşanlar: [ETİKET] adla değişir, kimin konuştuğu söylenir."""
    text = TAG.sub(lambda m: names.get(m.group(1), m.group(1).replace("_", " ").title()), scene_prompt or "")
    who = " and ".join(names.get(t, t.title()) for t in speakers) or "the person"
    # Komutta geçip konuşmayanlar dinleyicidir
    silent = [t for t in dict.fromkeys(TAG.findall(scene_prompt or "")) if t not in speakers]
    listeners = LISTEN_SUFFIX.format(listeners=" and ".join(names.get(t, t.title()) for t in silent)) if silent else ""
    return f"{text.strip().rstrip('.')}. {TALK_SUFFIX.format(speakers=who, listeners=listeners)}"


def generate_with_characters(scene_prompt: str, names: dict[str, str], references: list[tuple[str, Path]],
                             speakers: list[str], vertical: bool, output: Path) -> Path:
    """Karakterli sahne: onaylı kartlar referans, sahne metinden çekilir (Fast, 8 sn). Çıktı filtreye
    takılırsa bir kez geniş kadrajla tekrar denenir (reddedilen istek ücretlendirilmez)."""
    if not references:
        raise VeoError("Karakter kartı yok.")
    missing = [name for name, path in references if not path.is_file()]
    if missing:
        raise VeoError("Onaylı karakter görseli bulunamadı: " + ", ".join(missing) + ".")
    from google.genai import types
    refs = [types.VideoGenerationReferenceImage(image=_image(path), reference_type="ASSET")
            for _, path in references[:MAX_REFERENCES]]
    prompt = character_prompt(scene_prompt, names, speakers)
    config = dict(aspect_ratio="9:16" if vertical else "16:9", duration_seconds=REFERENCE_SECONDS,
                  reference_images=refs)
    try:
        return _run(REFERENCE_MODEL, types.GenerateVideosSource(prompt=prompt), config, output, NEGATIVE_TALK)
    except FilteredError:
        return _run(REFERENCE_MODEL, types.GenerateVideosSource(prompt=WIDER + prompt), config, output,
                    NEGATIVE_TALK)


class FilteredError(VeoError):
    """Veo çıktıyı güvenlik filtresine takıp video döndürmedi (ücret kesilmez)."""


def _run(model: str, source, config: dict, output: Path, negative: str = NEGATIVE) -> Path:
    from google.genai import types
    client = _client()
    try:
        op = client.models.generate_videos(
            model=MODELS[model]["id"], source=source,
            config=types.GenerateVideosConfig(resolution="720p", generate_audio=False, number_of_videos=1,
                                              person_generation="allow_adult", negative_prompt=negative, **config))
        waited = 0
        while not op.done:
            if waited >= TIMEOUT_SECONDS:
                raise VeoError(f"Veo {TIMEOUT_SECONDS // 60} dakikada bitirmedi; tekrar dene.")
            time.sleep(POLL_SECONDS)
            waited += POLL_SECONDS
            op = client.operations.get(op)
    except VeoError:
        raise
    except Exception as ex:   # izin, kota, fatura, ağ: mesaj kullanıcıya gider
        raise VeoError(f"Veo isteği başarısız: {str(ex)[:300]}")
    if op.error:
        raise VeoError(f"Veo hata döndürdü: {str(op.error)[:300]}")
    videos = op.response.generated_videos if op.response else None
    if not videos or not videos[0].video or not videos[0].video.video_bytes:
        reasons = getattr(op.response, "rai_media_filtered_reasons", None) if op.response else None
        raise FilteredError("Veo video döndürmedi" + (f" (güvenlik filtresi: {reasons})" if reasons else "")
                            + "; sahne komutunu yumuşatıp tekrar dene.")
    output.parent.mkdir(parents=True, exist_ok=True)
    tmp = output.with_name(output.stem + ".tmp.mp4")
    tmp.write_bytes(videos[0].video.video_bytes)
    os.replace(tmp, output)
    return output
