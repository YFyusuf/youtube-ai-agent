"""Short/Reels altyazısı: part metinlerinden ekrana yanan ASS altyazı dosyası.

Zamanlama iki yoldan biriyle:
  1. Whisper (transcribe.py) sesteki her kelimenin zamanını verir; align() bunları
     senaryodaki kelimelerle eşleştirir. Whisper bir kelimeyi farklı yazarsa
     ("nineteen seventy-four" -> "1974") o kelimenin zamanı komşulardan hesaplanır.
  2. Whisper yoksa: bölümün ses süresi kelimelere harf sayısı + noktalama
     duraklamasıyla orantılı dağıtılır (tahmini; uzun bölümde sona doğru kayabilir).

Hızlı kesim (highlight=True): grup ekranda dururken o an söylenen kelime sarı yanar
(karaoke gibi); grup yine tek seferde belirir, kelime değiştikçe sadece renk kayar.
"""
from __future__ import annotations

import re
from dataclasses import dataclass
from difflib import SequenceMatcher
from pathlib import Path

MAX_WORDS = 3               # ekranda aynı anda en fazla kaç kelime
MAX_CHARS = 18              # grup en fazla bu kadar harf: büyük puntoda en fazla 2 satır
PAUSE_COMMA = 4             # virgülden sonraki duraklama (harf karşılığı)
PAUSE_STOP = 8              # cümle sonundan sonraki duraklama
EDGE_SILENCE = 0.12         # XTTS'in part başında/sonunda bıraktığı sessizlik (sn)
MIN_MATCH = 0.5             # Whisper kelimelerinin en az yarısı eşleşmezse zamanlamaya güvenilmez
HOLD_GAP = 0.6              # gruplar arası bu kadar kısa boşlukta yazı ekranda kalır (titremesin)
HIGHLIGHT = "&H00D7FF&"     # aktif kelime rengi (ASS BGR sırası): altın sarısı #FFD700
BASE = "&HFFFFFF&"          # diğer kelimeler beyaz (stil rengiyle aynı)

# Dikey 1080x1920 tuval; yazı alt-ortada, telefondaki başlık/buton alanının üstünde
HEADER = """[Script Info]
ScriptType: v4.00+
PlayResX: {w}
PlayResY: {h}
WrapStyle: 0
ScaledBorderAndShadow: yes

[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: Caption,{font},{size},&H00FFFFFF,&H00FFFFFF,&H00000000,&H64000000,-1,0,0,0,100,100,1,0,1,{outline},3,2,{margin_x},{margin_x},{margin_v},1

[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
"""


@dataclass(frozen=True)
class Chunk:
    text: str
    start: float
    end: float
    # Gruptaki her kelimenin başlangıç zamanı (mutlak, sn); aktif kelime vurgusu için
    word_starts: tuple[float, ...] = ()


def split_words(text: str) -> list[list[str]]:
    """Kelimeleri en fazla MAX_WORDS'lük gruplara ayırır; noktalamada grup kapanır."""
    groups, current = [], []
    for word in text.split():
        # Uzun kelimeler 3 satıra taşmasın: grup MAX_CHARS'ı geçecekse önce kapat
        if current and len(" ".join(current + [word])) > MAX_CHARS:
            groups.append(current)
            current = []
        current.append(word)
        if len(current) >= MAX_WORDS or word[-1] in ",.;:?!—":
            groups.append(current)
            current = []
    if current:
        groups.append(current)
    return groups


def weight(words: list[str]) -> float:
    last = words[-1][-1]
    pause = PAUSE_STOP if last in ".?!" else PAUSE_COMMA if last in ",;:—" else 0
    return sum(len(w) + 1 for w in words) + pause


def normalize(word: str) -> str:
    return re.sub(r"[^a-z0-9']", "", word.lower())


def align(script_words: list[str], heard: list[tuple[str, float, float]]) -> list[tuple[float, float]] | None:
    """Senaryodaki her kelimeye (başlangıç, bitiş) zamanı verir. Eşleşme zayıfsa None."""
    if not script_words or not heard:
        return None
    a = [normalize(w) for w in script_words]
    b = [normalize(w) for w, _, _ in heard]
    times: list[tuple[float, float] | None] = [None] * len(a)
    matched = 0
    for block in SequenceMatcher(None, a, b, autojunk=False).get_matching_blocks():
        for k in range(block.size):
            _, start, end = heard[block.b + k]
            times[block.a + k] = (start, end)
            matched += 1
    if matched < MIN_MATCH * len(a):
        return None
    # Eşleşmeyen kelimeler: önceki ve sonraki eşleşen kelime arasına harf sayısıyla dağıtılır
    i = 0
    while i < len(a):
        if times[i] is not None:
            i += 1
            continue
        j = i
        while j < len(a) and times[j] is None:
            j += 1
        left = times[i - 1][1] if i > 0 else heard[0][1]
        right = times[j][0] if j < len(a) else heard[-1][2]
        right = max(right, left)
        total = sum(len(w) + 1 for w in script_words[i:j])
        t = left
        for k in range(i, j):
            length = (right - left) * (len(script_words[k]) + 1) / total
            times[k] = (t, t + length)
            t += length
        i = j
    return [t for t in times if t is not None]


def plan_chunks(texts: list[str], durations: list[float],
                word_times: list[list[tuple[float, float]] | None] | None = None) -> list[Chunk]:
    """Her part kendi ses süresi içinde; part başlangıcı önceki sürelerin toplamı.
    word_times[i]: i. part'ın kelime zamanları (part başına göre); yoksa tahmini dağıtım."""
    chunks, offset = [], 0.0
    for index, (text, duration) in enumerate(zip(texts, durations)):
        groups = split_words(text)
        times = word_times[index] if word_times and index < len(word_times) else None
        if groups and times and len(times) == sum(len(g) for g in groups):
            chunks += _timed_groups(groups, times, offset, duration)
        elif groups:
            start = offset + min(EDGE_SILENCE, duration / 10)
            span = max(duration - 2 * min(EDGE_SILENCE, duration / 10), 0.1)
            total = sum(weight(g) for g in groups)
            for g in groups:
                length = span * weight(g) / total
                chunks.append(Chunk(" ".join(g), start, start + length, _spread(g, start, length)))
                start += length
        offset += duration
    return chunks


def _timed_groups(groups: list[list[str]], times: list[tuple[float, float]], offset: float,
                  duration: float) -> list[Chunk]:
    """Grup, ilk kelimesi söylenince belirir; son kelimesi bitince (kısa boşlukta bir sonrakine kadar) kalır."""
    spans, firsts, k = [], [], 0
    for g in groups:
        spans.append((times[k][0], times[k + len(g) - 1][1]))
        firsts.append(k)
        k += len(g)
    result = []
    for n, (g, (start, end)) in enumerate(zip(groups, spans)):
        start = min(max(start, 0.0), duration)
        if n + 1 < len(spans) and spans[n + 1][0] - end < HOLD_GAP:
            end = spans[n + 1][0]
        else:
            end = end + 0.2
        end = min(max(end, start + 0.1), duration)
        # Kelime başları grubun içinde kalsın ve sırası bozulmasın
        starts, last = [], start
        for i in range(len(g)):
            last = min(max(times[firsts[n] + i][0], last), end)
            starts.append(offset + last)
        result.append(Chunk(" ".join(g), offset + start, offset + end, tuple(starts)))
    return result


def _spread(words: list[str], start: float, length: float) -> tuple[float, ...]:
    """Tahmini zamanlama: grubun süresi kelimelere harf sayısıyla dağıtılır."""
    total = sum(len(w) + 1 for w in words)
    starts, t = [], start
    for w in words:
        starts.append(t)
        t += length * (len(w) + 1) / total
    return tuple(starts)


def clean(text: str) -> str:
    # ASS etiket karakterleri metinde görünmesin
    return text.replace("\\", "/").replace("{", "(").replace("}", ")").upper()


def stamp(seconds: float) -> str:
    cs = max(0, round(seconds * 100))
    return f"{cs // 360000}:{cs // 6000 % 60:02d}:{cs // 100 % 60:02d}.{cs % 100:02d}"


def write_ass(chunks: list[Chunk], out: Path, width: int, height: int, font: str = "Arial Black",
              highlight: bool = False) -> Path:
    size = round(width * 0.075)       # 1080 genişlikte ~81 px: okunur ama görüntüyü kapatmaz
    # Alt kenar ekranın ~%78'inde: TikTok/Reels'in alttaki açıklama/kullanıcı adı bandının hemen üstü
    header = HEADER.format(w=width, h=height, font=font, size=size, outline=round(size * 0.09),
                           margin_x=round(width * 0.09), margin_v=round(height * 0.22))
    # Her grup kısa bir büyüme ile belirir (dikkat çeker, göz yormaz)
    pop = r"{\fscx112\fscy112\t(0,90,\fscx100\fscy100)}"
    lines = []
    for c in chunks:
        words = c.text.split()
        if not highlight or len(c.word_starts) != len(words):
            lines.append(f"Dialogue: 0,{stamp(c.start)},{stamp(c.end)},Caption,,0,0,0,,{pop}{clean(c.text)}")
            continue
        # Kelime başına bir satır: aynı grup, sadece o an söylenen kelime sarı; büyüme sadece ilkinde
        bounds = list(c.word_starts) + [c.end]
        for i in range(len(words)):
            start, end = (c.start if i == 0 else bounds[i]), bounds[i + 1]
            if round(end * 100) <= round(start * 100) and i + 1 < len(words):
                continue        # çok kısa kelime (aynı santisaniye): bir sonraki kelime devralır
            text = " ".join((f"{{\\c{HIGHLIGHT}}}{clean(w)}{{\\c{BASE}}}" if k == i else clean(w))
                            for k, w in enumerate(words))
            lines.append(f"Dialogue: 0,{stamp(start)},{stamp(end)},Caption,,0,0,0,,{pop if i == 0 else ''}{text}")
    out.write_text(header + "\n".join(lines) + "\n", encoding="utf-8")
    return out
