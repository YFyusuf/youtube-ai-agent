"""Dizi senaryosunda karakter replikleri.

Biçim: anlatım düz metin; karakter konuşması etiket + çift tırnak:
    The door opened. [ELIAS]: "You shouldn't have come back here. Who else has a key?" She froze.
Konuşmanın sınırı tırnaklardır (satır sonu değil): bölme adımı cümleleri boşlukla birleştirir,
satır sonları kaybolur. Konuşma içinde çift tırnak olmaz (gerekirse tek tırnak).
Etiket karakterin sabit etiketidir (SeriesCharacter.tag, ör. MIRA_VALE).

Kod denetler (LLM'e güvenilmez): etiket dizide var mı, biçim doğru mu, anlatım çoğunlukta mı.
Seslendirmede konuşma o karakterin sesiyle okunur; altyazı ve vuruşlarda etiket görünmez (`plain`).
"""
from __future__ import annotations

import re

SPEECH = re.compile(r'\[([A-Z0-9]+(?:_[A-Z0-9]+)*)\]:\s*"([^"]+)"')
ANY_TAG = re.compile(r"\[([^\]\n]{1,40})\]")
MAX_DIALOGUE_SHARE = 0.35      # varsayılan: konuşma kelimeleri toplamın en fazla %35'i (anlatım ağırlıklı)
# Dizi kendi sınırını seçebilir (Series.dialogueShare, yüzde); bu aralığın dışı kabul edilmez
DIALOGUE_SHARE_RANGE = (10, 90)
MIN_LINES = {"LONG": 4, "SHORT": 1}


def segments(text: str) -> list[tuple[str | None, str]]:
    """Metni sırayla (etiket, metin) parçalarına ayırır; anlatım için etiket None."""
    out: list[tuple[str | None, str]] = []
    pos = 0
    for match in SPEECH.finditer(text):
        narration = text[pos:match.start()].strip()
        if narration:
            out.append((None, narration))
        out.append((match.group(1), match.group(2).strip()))
        pos = match.end()
    tail = text[pos:].strip()
    if tail:
        out.append((None, tail))
    return out


def plain(text: str) -> str:
    """Etiketsiz metin (altyazı, vuruş, eski tek sesli seslendirme): [ELIAS]: "X" → "X"."""
    return SPEECH.sub(lambda m: f'"{m.group(2).strip()}"', text)


def units(text: str, split_sentences) -> list[str]:
    """Bölme birimleri: anlatım cümle cümle, her konuşma bölünmeden tek birim
    (bir konuşma iki bölüme bölünürse ikinci yarısı anlatıcıya kalırdı)."""
    result: list[str] = []
    for tag, chunk in segments(text):
        if tag is None:
            result.extend(split_sentences(chunk))
        else:
            result.append(f'[{tag}]: "{chunk}"')
    return result


def has_dialogue(text: str) -> bool:
    return SPEECH.search(text) is not None


def max_share(percent: int | None) -> float:
    """Dizinin konuşma payı sınırı (0-1). None ya da aralık dışı → varsayılan %35."""
    low, high = DIALOGUE_SHARE_RANGE
    if percent is None or not low <= percent <= high:
        return MAX_DIALOGUE_SHARE
    return percent / 100


def validate(script: str, tags: list[str], fmt: str = "LONG",
             share_limit: float = MAX_DIALOGUE_SHARE) -> list[str]:
    """Dizi senaryosunun replik kuralları; boş liste = geçerli. Mesajlar LLM'e geri beslenir."""
    errors: list[str] = []
    known = set(tags)
    lines = SPEECH.findall(script)
    used = {tag for tag, _ in lines}
    unknown = sorted(used - known)
    if unknown:
        errors.append(f"Dizide olmayan karakter etiketi: {', '.join(unknown)}. "
                      f"Sadece şunları kullan: {', '.join(sorted(known))}.")
    # Biçimi bozuk etiket: [ELIAS] tek başına, tırnaksız konuşma, sahne notu [Pause] gibi
    covered = {m.start() for m in SPEECH.finditer(script)}
    broken = [m.group(0) for m in ANY_TAG.finditer(script) if m.start() not in covered]
    if broken:
        errors.append(f'Biçimi bozuk köşeli parantez: {broken[0]}. Konuşma sadece [ETİKET]: "..." biçiminde '
                      "olur; sahne notu ya da başka köşeli parantez yazma.")
    minimum = MIN_LINES.get(fmt, 1) if known else 0
    if len(lines) < minimum:
        errors.append(f"Senaryoda {len(lines)} karakter repliği var; en az {minimum} replik olmalı.")
    total = len(plain(script).split())
    spoken = sum(len(speech.split()) for _, speech in lines)
    if total and spoken / total > share_limit:
        errors.append(f"Konuşmalar metnin %{round(100 * spoken / total)}'i; en fazla "
                      f"%{round(100 * share_limit)} olmalı, gerisini anlatıcı taşısın.")
    return errors
