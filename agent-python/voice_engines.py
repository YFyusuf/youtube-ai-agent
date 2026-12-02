"""Ses motorları: Qwen3-TTS (varsayılan) ve XTTS v2.

İkisi de "şu metni şu referans sesle oku, şu WAV'a yaz" işini yapar; seçimi istekteki
`engine` alanı belirler (Spring kanalın ayarını gönderir, boşsa varsayılan).

Ekran kartı 8 GB: Qwen tek başına ~7 GB kullanıyor. Bu yüzden aynı anda tek motor yüklü
kalır; diğerine geçerken önceki bellekten atılır (`unload`). Kurgu Whisper'ı yüklemeden
önce de `unload` çağrılır.

Qwen referans sesin ne söylediğini de ister. İlk kullanımda referansın başından, bir cümle
sonunda biten ≤15 sn'lik parça kesilir, Whisper ile yazıya dökülür ve
`{ses klasörü}/qwen-ref/{ad}.wav|.txt` olarak saklanır. .txt elle düzeltilebilir.
Whisper yoksa Qwen sadece ses rengiyle (x-vector) klonlar; kalite düşer, log uyarır.
"""
from __future__ import annotations

import gc
import os
import re
import threading
from pathlib import Path

from cues import split_sentences

QWEN = "QWEN"
XTTS = "XTTS"
DESIGN = "DESIGN"          # tariften ses (karakter kartı); seslendirme motoru değil
ENGINES = (QWEN, XTTS)
DEFAULT_ENGINE = QWEN
LABELS = {QWEN: "Qwen3-TTS", XTTS: "XTTS v2", DESIGN: "Qwen3-TTS VoiceDesign"}

QWEN_MODEL = os.getenv("QWEN_TTS_MODEL", "Qwen/Qwen3-TTS-12Hz-1.7B-Base")
DESIGN_MODEL = os.getenv("QWEN_DESIGN_MODEL", "Qwen/Qwen3-TTS-12Hz-1.7B-VoiceDesign")
# Karakter ses örneğinin metni: ~12 sn (klon referansı ≤15 sn), soru tonlaması da içerir
DESIGN_SAMPLE_TEXT = ("Some nights I still hear it. A knock, three times, always after midnight. "
                      "I tell myself it's only the wind. But the wind doesn't know my name, does it?")
REF_MAX_SECONDS = 15.0
REF_DIR = "qwen-ref"
CHUNK_CHARS = 400          # Qwen'e tek seferde verilen metin (uzun metinde kayma olmasın)
CHUNK_GAP_SECONDS = 0.12   # parçalar arası kısa nefes
QWEN_BATCH = int(os.getenv("QWEN_TTS_BATCH", "4"))   # aynı anda üretilen parça (8 GB kartta 4)


def normalize(engine: str | None) -> str:
    """Boş → varsayılan; bilinmeyen ad → ValueError (sessizce başka motora düşmesin)."""
    name = (engine or DEFAULT_ENGINE).strip().upper()
    if name not in ENGINES:
        raise ValueError(f"Bilinmeyen ses motoru: {engine}. Geçerli: {', '.join(ENGINES)}")
    return name


class XttsEngine:
    name = XTTS

    def __init__(self):
        import torch
        from TTS.api import TTS as CoquiTTS
        device = "cuda" if torch.cuda.is_available() else "cpu"
        print(f"XTTS v2 yükleniyor, cihaz: {device}")
        self.model = CoquiTTS("tts_models/multilingual/multi-dataset/xtts_v2").to(device)

    def synth(self, text: str, speaker: Path, target: Path) -> None:
        self.model.tts_to_file(text=text, speaker_wav=str(speaker), language="en", file_path=str(target))


class QwenEngine:
    name = QWEN

    def __init__(self):
        import torch
        from qwen_tts import Qwen3TTSModel
        device = "cuda:0" if torch.cuda.is_available() else "cpu"
        print(f"Qwen3-TTS yükleniyor ({QWEN_MODEL}), cihaz: {device}")
        self.model = Qwen3TTSModel.from_pretrained(QWEN_MODEL, device_map=device, dtype=torch.bfloat16)
        self._prompts: dict[str, object] = {}

    def _prompt(self, speaker: Path):
        key = str(speaker.resolve())
        if key not in self._prompts:
            clip, text = reference_for(speaker)
            if text:
                self._prompts[key] = self.model.create_voice_clone_prompt(
                    ref_audio=str(clip), ref_text=text, x_vector_only_mode=False)
            else:
                print("Qwen3-TTS: referans yazısı yok, sadece ses rengiyle klonlanıyor (kalite düşer).")
                self._prompts[key] = self.model.create_voice_clone_prompt(
                    ref_audio=str(clip), x_vector_only_mode=True)
        return self._prompts[key]

    def synth(self, text: str, speaker: Path, target: Path) -> None:
        self.synth_batch([text], speaker, [target])

    def synth_batch(self, texts: list[str], speaker: Path, targets: list[Path]) -> None:
        """Aynı sesle birden çok metin: hepsinin parçaları birlikte, QWEN_BATCH'lik gruplarla üretilir
        (sırayla üretmekten ~2 kat hızlı; her parça yine bağımsız üretilir, kalite değişmez).
        Benzer uzunluktaki parçalar aynı gruba düşsün diye uzunluğa göre sıralanır, sonra yerine konur."""
        import numpy as np
        import soundfile as sf
        prompt = self._prompt(speaker)
        jobs = sorted(((i, n, chunk) for i, text in enumerate(texts) for n, chunk in enumerate(chunk_text(text))),
                      key=lambda job: len(job[2]))
        outputs: dict[tuple[int, int], np.ndarray] = {}
        rate = None
        for start in range(0, len(jobs), QWEN_BATCH):
            group = jobs[start:start + QWEN_BATCH]
            wavs, rate = self.model.generate_voice_clone(text=[chunk for _, _, chunk in group],
                                                         language=["English"] * len(group),
                                                         voice_clone_prompt=prompt)
            for (i, n, _), wav in zip(group, wavs):
                outputs[(i, n)] = np.asarray(wav, dtype=np.float32)
        gap = np.zeros(int((rate or 24000) * CHUNK_GAP_SECONDS), dtype=np.float32)
        for i, target in enumerate(targets):
            pieces = [outputs[key] for key in sorted(k for k in outputs if k[0] == i)]
            joined = []
            for n, piece in enumerate(pieces):
                if n:
                    joined.append(gap)
                joined.append(piece)
            sf.write(str(target), np.concatenate(joined) if joined else np.zeros(1, dtype=np.float32),
                     rate or 24000, subtype="PCM_16")


class DesignEngine:
    """Tariften ses (Qwen3-TTS VoiceDesign): dizi karakterinin ses örneği bir kere bundan üretilir,
    bölümlerde karakter bu örnekten Qwen ile klonlanır. Seslendirme motoru değildir (normalize kabul etmez)."""
    name = DESIGN

    def __init__(self):
        import torch
        from qwen_tts import Qwen3TTSModel
        device = "cuda:0" if torch.cuda.is_available() else "cpu"
        print(f"Qwen3-TTS VoiceDesign yükleniyor ({DESIGN_MODEL}), cihaz: {device}")
        self.model = Qwen3TTSModel.from_pretrained(DESIGN_MODEL, device_map=device, dtype=torch.bfloat16)

    def design(self, text: str, instruct: str, target: Path) -> None:
        import soundfile as sf
        wavs, rate = self.model.generate_voice_design(text=text, instruct=instruct, language="English")
        sf.write(str(target), wavs[0], rate, subtype="PCM_16")


_FACTORIES = {XTTS: XttsEngine, QWEN: QwenEngine, DESIGN: DesignEngine}
_active = None
# Ekran kartı tek: seslendirme, ses tasarımı ve boşaltma aynı anda çalışmasın (FastAPI istekleri paralel)
GPU_LOCK = threading.RLock()


def _load(name: str):
    global _active
    if _active is None or _active.name != name:
        unload()
        _active = _FACTORIES[name]()
    return _active


def get(engine: str | None):
    """İstenen motoru döndürür; başka motor yüklüyse önce onu bellekten atar."""
    return _load(normalize(engine))


def synth_many(engine_name: str, jobs: list[tuple[str, Path, Path]]) -> None:
    """[(metin, referans ses, hedef WAV)]: aynı sesin işleri toplu üretilir (Qwen), toplu üretimi
    olmayan motorda (XTTS) sırayla. Çok sesli bölümde anlatıcı ve her karakter ayrı grup."""
    with GPU_LOCK:
        engine = get(engine_name)
        if not hasattr(engine, "synth_batch"):
            for text, speaker, target in jobs:
                engine.synth(text, speaker, target)
            return
        by_voice: dict[Path, list[tuple[str, Path]]] = {}
        for text, speaker, target in jobs:
            by_voice.setdefault(Path(speaker), []).append((text, Path(target)))
        for speaker, items in by_voice.items():
            engine.synth_batch([t for t, _ in items], speaker, [p for _, p in items])


def design_voice(instruct: str, target: Path, text: str | None = None) -> None:
    """Ses tarifinden örnek ses üretir (WAV). text yoksa sabit örnek metin okunur."""
    with GPU_LOCK:
        _load(DESIGN).design(text or DESIGN_SAMPLE_TEXT, instruct, target)


def unload() -> None:
    """Yüklü ses motorunu bellekten (ekran kartından) atar."""
    global _active
    with GPU_LOCK:
        if _active is None:
            return
        print(f"{LABELS[_active.name]} bellekten atılıyor")
        _active = None
    gc.collect()
    try:
        import torch
        if torch.cuda.is_available():
            torch.cuda.empty_cache()
    except ImportError:
        pass


def chunk_text(text: str, limit: int = CHUNK_CHARS) -> list[str]:
    """Cümleleri bölmeden ≤limit karakterlik gruplar (tek cümle uzunsa tek başına kalır)."""
    chunks, current = [], ""
    for sentence in split_sentences(text):
        candidate = f"{current} {sentence}".strip()
        if current and len(candidate) > limit:
            chunks.append(current)
            current = sentence
        else:
            current = candidate
    if current:
        chunks.append(current)
    return chunks


def pick_reference_end(words: list[tuple[str, float, float]], max_seconds: float = REF_MAX_SECONDS):
    """Referansın nerede kesileceği: ≤max_seconds içinde biten son cümlenin sonu.
    Hiç cümle sonu yoksa sınır içindeki son kelime. Döner: (bitiş sn, metin) ya da None."""
    inside = [w for w in words if w[2] <= max_seconds]
    if not inside:
        return None
    last = None
    for i, (word, _, _) in enumerate(inside):
        if re.search(r"[.!?][\"')\]]*$", word):
            last = i
    cut = inside if last is None else inside[:last + 1]
    text = re.sub(r"\s+", " ", " ".join(w[0] for w in cut)).strip()
    return cut[-1][2], text


def reference_for(speaker: Path) -> tuple[Path, str | None]:
    """Qwen için referans parçası ve yazısı; önbellekte varsa (ve kaynak değişmediyse) onu kullanır."""
    cache = speaker.parent / REF_DIR
    clip, txt = cache / f"{speaker.stem}.wav", cache / f"{speaker.stem}.txt"
    fresh = clip.exists() and clip.stat().st_mtime >= speaker.stat().st_mtime
    if fresh and txt.exists():
        return clip, txt.read_text(encoding="utf-8").strip() or None
    if fresh:
        return clip, None   # Whisper daha önce yoktu: sadece ses rengi

    import soundfile as sf
    import transcribe
    words = transcribe.word_times(speaker) if transcribe.available() else None
    transcribe.release()   # Whisper ekran kartında kalmasın, Qwen'e yer açılsın
    data, rate = sf.read(str(speaker))
    picked = pick_reference_end(words) if words else None
    end = picked[0] + 0.15 if picked else REF_MAX_SECONDS
    cache.mkdir(parents=True, exist_ok=True)
    sf.write(str(clip), data[:int(min(end, len(data) / rate) * rate)], rate)
    if picked:
        txt.write_text(picked[1], encoding="utf-8")
        return clip, picked[1]
    if txt.exists():
        txt.unlink()
    return clip, None
