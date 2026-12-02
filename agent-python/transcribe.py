"""Whisper ile kelime zamanları (Short altyazısını sese tam oturtmak için).

faster-whisper kurulu değilse ya da çalışmazsa None döner; altyazı o zaman tahmini
zamanlamaya düşer, kurgu hiçbir zaman bu yüzden durmaz. Model ilk kullanımda bir kez
yüklenir (ilk seferde indirilir). Ekran kartı (CUDA) olmazsa işlemcide çalışır.
Kurulum: C:\\Projeler\\tts_env\\Scripts\\python -m pip install faster-whisper
"""
from __future__ import annotations

import os
from pathlib import Path

# İngilizce anlatım için yeterince isabetli ve hızlı; WHISPER_MODEL ile değiştirilebilir
DEFAULT_MODEL = "small.en"

_model = None
_device = None
_cuda_failed = False       # kart bir kez çalışmadıysa her seferinde yeniden denenmez


def available() -> bool:
    try:
        import faster_whisper  # noqa: F401
        return True
    except ImportError:
        return False


def _load(device: str):
    global _model, _device
    if _model is None or _device != device:
        if device == "cuda":
            # ctranslate2 ekran kartı kütüphanelerini (cublas) kendi getirmez; torch'unkiler
            # (cu128) yüklenince bulur. Agent yeniden başlayıp XTTS'ten önce kurgu çalışırsa gerekli.
            try:
                import torch  # noqa: F401
            except ImportError:
                pass
        from faster_whisper import WhisperModel
        name = os.getenv("WHISPER_MODEL", DEFAULT_MODEL)
        _model = WhisperModel(name, device=device, compute_type="float16" if device == "cuda" else "int8")
        _device = device
    return _model


def release() -> None:
    """Modeli bellekten atar (ekran kartı ses motoruna lazım olduğunda); sonraki çağrı yeniden yükler."""
    global _model, _device
    _model = None
    _device = None


def current_device() -> str | None:
    """Son transkripsiyonun çalıştığı yer: "cuda" (ekran kartı) ya da "cpu"."""
    return _device


def word_times(audio: Path) -> list[tuple[str, float, float]] | None:
    """[(kelime, başlangıç sn, bitiş sn), ...]; Whisper yoksa ya da hata verirse None."""
    global _cuda_failed
    if not available():
        return None
    for device in ("cpu",) if _cuda_failed else ("cuda", "cpu"):
        try:
            segments, _ = _load(device).transcribe(str(audio), language="en", word_timestamps=True, beam_size=5)
            return [(w.word.strip(), float(w.start), float(w.end)) for s in segments for w in (s.words or [])]
        except Exception as ex:  # CUDA kütüphanesi yoksa işlemciyle bir kez daha dene
            print(f"Whisper ({device}) çalışmadı: {type(ex).__name__}: {ex}")
            if device == "cuda":
                _cuda_failed = True
    return None
