"""Gerilim anları: senaryoda gerilimin tırmandığı cümlelerden sonra kısa bir duraklama + kütüphaneden
uygun bir ses (darbe, kalp atışı, kapı vuruşu...).

Model hangi cümleden sonra ve hangi tür ses geleceğini seçer; kurallar KODLA doğrulanır:
  - ses türü kütüphanede olmalı (assets/library/sfx/{tür}-NN.mp3; tür = dosya adının ilk parçası)
  - cümle var olmalı; videonun ilk cümlesine ve son cümlesine (kapanış sorusu) konmaz
  - uzun video: en az MIN_WORDS_BETWEEN kelime arayla, toplamda en fazla kelime/WORDS_PER_CUE
  - Short: en fazla 1 an ve duraklama yok (izleyici kaçar); ses cümle sonunda vurur
Duraklama seslendirmede eklenir (bkz. tts_pauses), kurgu sesi o boşluğa koyar (render.py).
"""
from __future__ import annotations

import json
import re
from pathlib import Path

PAUSE_SECONDS = 1.6          # uzun videoda gerilim anından sonraki sessizlik
WORDS_PER_CUE = 375          # ~2,5 dakikada bir (150 kelime/dk)
MIN_WORDS_BETWEEN = 220      # iki an arası en az ~1,5 dakika
SHORT_MAX_CUES = 1
SOUND_EXTENSIONS = (".mp3", ".wav")

# Türlerin modele anlatımı (kütüphanede olmayan tür modele hiç gösterilmez)
DESCRIPTIONS = {
    "impact": "derin darbe/boom: şok edici gerçek, ifşa, ani dönüm noktası",
    "heartbeat": "kalp atışı: korku, birinin yakalanmak üzere olması, gerilimin bedende hissedilmesi",
    "drone": "karanlık uğultu/rüzgâr: ıssızlık, bilinmeyenin ağırlığı, bir yerin boşluğu",
    "whisper": "fısıltı/uzak mırıltı: açıklanamayan bir varlık, birinin orada olduğu hissi",
    "glitch": "VHS cızırtısı: kayıt, kaset, kamera, bozulan sinyal, belgenin kendisi",
    "creak": "kapı gıcırtısı: bir kapının açılması, birinin içeri girmesi",
    "knock": "kapı vuruşu: biri kapıyı çaldığında ya da vuruş sesinden söz edildiğinde",
    "breath": "titrek nefes: saklanma, karanlıkta bekleme, korkuyla susma",
    "ringing": "kulak çınlaması: patlama, ani şok, her şeyin bir anda durması",
    "riser": "yükselen gerilim: cümle boyunca yükselir, cümle bitince keser (büyük bir ifşadan hemen önce)",
}

PROMPT = """Sen '{name}' kanalının ses tasarımcısısın. Kanal: {description}.
Aşağıdaki seslendirme metninde gerilimin tırmandığı EN GÜÇLÜ {limit} anı seç. Seçtiğin cümleden sonra
{pause} gelir ve oraya bir ses konur. Sadece gerçekten vurgulanması gereken anları seç; her gerilimli
cümle değil, izleyicinin nefesini tutacağı dönüm noktaları.

SES TÜRLERİ (sadece bunlar):
{sounds}

KURALLAR:
- Sesin anlamı cümleye uysun (kapı vuruşundan söz edilen cümleye "knock", ifşaya "impact").
- İlk cümleye ve son cümleye ses koyma.
- İki an arasında en az {gap} kelime olsun.

SADECE şu JSON'u döndür (cümle numaraları aşağıdaki listeden):
{{"cues": [{{"sentence": 12, "sound": "impact"}}]}}

KONU: {topic}

CÜMLELER:
{numbered}"""


def split_sentences(text: str) -> list[str]:
    """main.split_sentences ile aynı kural (seslendirme de bu sınırlarla bölünür)."""
    return [s.strip() for s in re.split(r'(?<=[.!?])\s+', text.strip()) if s.strip()]


def library_sounds(sfx_dir: Path | None) -> dict[str, list[Path]]:
    """{tür: [dosyalar]}; tür = dosya adının '-' öncesi (impact-02.mp3 -> impact)."""
    sounds: dict[str, list[Path]] = {}
    if sfx_dir and sfx_dir.is_dir():
        for f in sorted(sfx_dir.iterdir()):
            if f.suffix.lower() in SOUND_EXTENSIONS and f.is_file():
                sounds.setdefault(f.stem.split("-")[0].lower(), []).append(f)
    return sounds


def max_cues(total_words: int, short: bool) -> int:
    return SHORT_MAX_CUES if short else max(1, total_words // WORDS_PER_CUE)


def build_prompt(topic: str, parts: list[str], kinds: list[str], short: bool, profile) -> tuple[str, list[tuple[int, int]]]:
    """Döner: (prompt, [(part sırası, part içi cümle sırası)] — numaralı listedeki her cümle için)."""
    index, lines = [], []
    for p, text in enumerate(parts):
        for s, sentence in enumerate(split_sentences(text)):
            index.append((p, s))
            lines.append(f"{len(index)}. {sentence}")
    total_words = sum(len(t.split()) for t in parts)
    sounds = "\n".join(f'- "{k}": {DESCRIPTIONS.get(k, k)}' for k in kinds)
    prompt = PROMPT.format(
        name=profile.name, description=profile.description, limit=max_cues(total_words, short),
        pause="duraklama olmadan kısa bir vurgu" if short else f"{PAUSE_SECONDS:g} saniyelik bir duraklama",
        sounds=sounds, gap=0 if short else MIN_WORDS_BETWEEN, topic=topic, numbered="\n".join(lines))
    return prompt, index


def parse(raw: str) -> list[dict]:
    cleaned = re.sub(r"^```(json)?|```$", "", raw.strip(), flags=re.MULTILINE).strip()
    data = json.loads(cleaned)
    items = data.get("cues") if isinstance(data, dict) else None
    if not isinstance(items, list):
        raise ValueError("'cues' listesi yok")
    out = []
    for item in items:
        item = item if isinstance(item, dict) else {}
        try:
            sentence = int(item.get("sentence"))
        except (TypeError, ValueError):
            sentence = -1
        out.append({"sentence": sentence, "sound": str(item.get("sound") or "").strip().lower()})
    return out


def inside_quotes(text: str) -> list[bool]:
    """Her cümle için: cümle bittiğinde hâlâ bir tırnak (karakter repliği) açık mı?
    Açıksa oradaki duraklama repliği ikiye böler ve ikinci yarısı anlatıcıya kalırdı."""
    flags, quotes = [], 0
    for sentence in split_sentences(text):
        quotes += sentence.count('"')
        flags.append(quotes % 2 == 1)
    return flags


def validate(plan: list[dict], parts: list[str], kinds: list[str], short: bool) -> list[str]:
    sentences = [s for text in parts for s in split_sentences(text)]
    open_quote = [flag for text in parts for flag in inside_quotes(text)]
    words_before, total = [], 0
    for s in sentences:
        words_before.append(total)
        total += len(s.split())
    errors = []
    limit = max_cues(total, short)
    if not plan:
        errors.append("En az 1 gerilim anı seç.")
    if len(plan) > limit:
        errors.append(f"En fazla {limit} an seçebilirsin ({len(plan)} seçildi).")
    seen = []
    for c in plan:
        n = c["sentence"]
        if not 1 <= n <= len(sentences):
            errors.append(f"Cümle {n} yok (1-{len(sentences)}).")
            continue
        if n == 1 or n == len(sentences):
            errors.append(f"Cümle {n}: ilk ve son cümleye ses konmaz.")
        if c["sound"] not in kinds:
            errors.append(f"Cümle {n}: '{c['sound']}' ses türü yok; sadece {', '.join(kinds)}.")
        if open_quote[n - 1]:
            errors.append(f"Cümle {n}: bir konuşmanın (tırnak içi) ortasında; konuşma bitmeden an seçme.")
        if n in seen:
            errors.append(f"Cümle {n} iki kez seçildi.")
        seen.append(n)
    if not short:
        ordered = sorted(n for n in seen if 1 <= n <= len(sentences))
        for a, b in zip(ordered, ordered[1:]):
            gap = words_before[b - 1] - words_before[a - 1]
            if gap < MIN_WORDS_BETWEEN:
                errors.append(f"Cümle {a} ile {b} arası {gap} kelime; en az {MIN_WORDS_BETWEEN} olmalı.")
    return errors


def group_by_part(plan: list[dict], index: list[tuple[int, int]], part_count: int) -> list[list[dict]]:
    """Düz plan -> bölüm başına [{"sentence": part içi 1'den başlayan sıra, "sound": tür}]."""
    grouped: list[list[dict]] = [[] for _ in range(part_count)]
    for c in sorted(plan, key=lambda c: c["sentence"]):
        p, s = index[c["sentence"] - 1]
        grouped[p].append({"sentence": s + 1, "sound": c["sound"]})
    return grouped


def pick_sound(kind: str, sounds: dict[str, list[Path]], seed: int) -> Path | None:
    """Türün dosyalarından biri; seed ile döner (aynı videoda/kanalda hep aynı darbe olmasın)."""
    files = sounds.get(kind) or []
    return files[seed % len(files)] if files else None


def synthesize_with_pauses(text: str, pause_after: list[int], pause_seconds: float,
                           synth, out: Path, work: Path) -> list[float]:
    """Seslendirmeyi gerilim anlarında böler: her parça ayrı seslendirilir, aralarına sessizlik
    eklenip tek WAV'da birleştirilir. pause_after: part içi cümle sıraları (1'den başlar).
    synth(metin, wav_yolu) seslendirmeyi yapar (XTTS). Döner: her anın sessizlik başlangıcı (sn)."""
    import wave

    sentences = split_sentences(text)
    cut = sorted({n for n in pause_after if 1 <= n < len(sentences) + 1})
    groups, start = [], 0
    for n in cut:
        groups.append(" ".join(sentences[start:n]))
        start = n
    if start < len(sentences):
        groups.append(" ".join(sentences[start:]))
    work.mkdir(parents=True, exist_ok=True)
    pieces = []
    for i, chunk in enumerate(groups):
        piece = work / f"segment-{i:02d}.wav"
        synth(chunk, piece)
        pieces.append(piece)
    times, elapsed, params, frames = [], 0.0, None, []
    for i, piece in enumerate(pieces):
        with wave.open(str(piece), "rb") as w:
            params = params or w.getparams()
            data = w.readframes(w.getnframes())
            elapsed += w.getnframes() / w.getframerate()
        frames.append(data)
        if i < len(cut):        # bu parçadan sonra gerilim anı: sessizlik
            times.append(round(elapsed, 3))
            silence = int(pause_seconds * params.framerate)
            frames.append(b"\x00" * silence * params.sampwidth * params.nchannels)
            elapsed += silence / params.framerate
    with wave.open(str(out), "wb") as w:
        w.setparams(params)
        for data in frames:
            w.writeframes(data)
    return times
