"""Dizi bölümünde sahne planı: konuşma = konuşanın karesi.

Belgesel düzende bölümün sesi 5 görsele eşit bölünür; görselin metinle bağı yoktur. Dizide bu,
Adam konuşurken ekranda Clara görünmesine yol açar. Burada metni KOD sahnelere böler:
- her replik ([ETİKET]: "...") kendi sahnesidir ve görselinde konuşan karakter OLMAK ZORUNDA,
- anlatım cümle sınırında ~hedef kelimelik parçalara ayrılır.
Model her sahneye bir görsel komutu yazar, kod doğrular. Sahne metni ekranda söylenen metnin
birebir parçasıdır (etiketsiz, `dialogue.plain` biçimi): kurgu her görseli kendi sahnesinin ilk
kelimesi söylendiği anda başlatır (render.beat_durations, Whisper zamanlaması).
"""
from __future__ import annotations

import json
import re
from dataclasses import dataclass

import dialogue

# Anlatım parçası: Short'ta ~5 sn, uzun bölümde ~15 sn ekranda kalır
NARRATION_TARGET = {"SHORT": 14, "LONG": 40}
NARRATION_MAX = {"SHORT": 24, "LONG": 60}
# Konuşma sahnesi Veo'da karakter kartlarıyla 8 sn'lik klip olur. Her konuşmacının repliği AYRI sahnedir
# (Veo sesi duymaz; iki kişi tek klipte konuşursa ağızları karışır). Aynı kişinin art arda kısa parçaları
# birleşir, uzun replik cümle sınırında bölünür (~2,5 kelime/sn -> 8 sn ≈ 20 kelime)
SPEECH_MAX_WORDS = 20
# Ortamı yansıtan, hareketlenecek anlatım sahnesi sayısı üst sınırı (Veo Lite, karaktersiz)
MAX_AMBIENT = {"SHORT": 3, "LONG": 8}
PROMPT_TAG = re.compile(r"\[([^\]\n]{1,40})\]")
MAX_CHARACTERS_PER_IMAGE = 2


@dataclass(frozen=True)
class Scene:
    text: str                 # ekranda o an söylenen metin (etiketsiz; replik tırnaklı)
    speaker: str | None       # replikse konuşanın etiketi, anlatımsa None

    @property
    def speakers(self) -> list[str]:
        return [self.speaker] if self.speaker else []


def _speech_pieces(chunk: str, split_sentences) -> list[str]:
    """Uzun repliği cümle sınırında ≤SPEECH_MAX_WORDS parçalara böler; tırnak baştaki ve sondaki parçada."""
    if len(chunk.split()) <= SPEECH_MAX_WORDS:
        return [f'"{chunk}"']
    pieces: list[list[str]] = [[]]
    count = 0
    for sentence in split_sentences(chunk):
        words = len(sentence.split())
        if pieces[-1] and count + words > SPEECH_MAX_WORDS:
            pieces.append([])
            count = 0
        pieces[-1].append(sentence)
        count += words
    texts = [" ".join(p) for p in pieces]
    texts[0] = '"' + texts[0]
    texts[-1] = texts[-1] + '"'
    return texts


def split_scenes(text: str, fmt: str, split_sentences) -> list[Scene]:
    """Bölüm metnini sahnelere böler; sahnelerin kelimeleri art arda dialogue.plain(text) kelimeleridir."""
    target = NARRATION_TARGET.get(fmt, NARRATION_TARGET["LONG"])
    limit = NARRATION_MAX.get(fmt, NARRATION_MAX["LONG"])
    scenes: list[Scene] = []
    talk: list[tuple[str, str]] = []   # açık konuşma sahnesi: (konuşan, parça); hep aynı konuşan

    def close_talk():
        if talk:
            scenes.append(Scene(" ".join(p for _, p in talk), talk[0][0]))
            talk.clear()

    for tag, chunk in dialogue.segments(text):
        if tag is not None:
            for piece in _speech_pieces(chunk, split_sentences):
                words = sum(len(p.split()) for _, p in talk) + len(piece.split())
                if talk and (words > SPEECH_MAX_WORDS or talk[0][0] != tag):
                    close_talk()
                talk.append((tag, piece))
            continue
        close_talk()
        current: list[str] = []
        count = 0
        for sentence in split_sentences(chunk):
            words = len(sentence.split())
            # Hedefe ulaşıldıysa ya da bu cümle sınırı aşacaksa parçayı kapat
            if current and (count >= target or count + words > limit):
                scenes.append(Scene(" ".join(current), None))
                current, count = [], 0
            current.append(sentence)
            count += words
        if current:
            scenes.append(Scene(" ".join(current), None))
    close_talk()
    return scenes


PROMPT = """Sen '{name}' kanalının görsel yönetmenisin. Kanal: {description}.
Bu bir kurgu dizinin bölümü. Seslendirme metni aşağıda numaralı SAHNELERE bölündü; her sahne
söylendiği süre boyunca ekranda TEK bir görselle gösterilecek. Her sahne için İngilizce, tek cümlelik
yoğun bir text-to-image komutu yaz.

KARAKTERLER: {cast}
- Karakter görünüyorsa komutta adını değil etiketini köşeli parantezle yaz: "[{example}] stands in the rain".
- Karakterin yüzünü, saçını, yaşını, kıyafetini TARİF ETME (onaylı karakter görselinden gelir); sadece ne
  yaptığını, nerede olduğunu, duruşunu, ifadesini ve kamera açısını yaz.
- KONUŞMA SAHNESİ (yanında KONUŞAN yazar): bu sahne 8 sn'lik VİDEO olarak çekilir ve SADECE konuşan
  konuşur. Konuşan karakter kadrajda, yüzü kameraya dönük, orta çekim. Karşısındaki karakter sahnedeyse
  SADECE arkadan ya da omzunun üstünden görünsün (over-the-shoulder; yüzü ve ağzı görünmesin), komutta bunu
  açıkça yaz: "over the shoulder of [B], facing [A]". Aşırı yakın yüz çekimi yazma. Ne yaptıklarını,
  duruşlarını, ifadelerini yaz; ağız hareketini yazmana gerek yok.
- ANLATIM SAHNESİ: anlatılan anı göster; karakter, mekân, nesne ya da atmosfer olabilir.
- HAREKETLİ ORTAM: anlatım sahnelerinden ortamı yansıtan en fazla {ambient} tanesini seç (yağmur, giden araba,
  titreyen ışık, akan su gibi hareketin anlam kattığı anlar); bunlar kısa videoya çevrilir. Bu sahnelerin
  komutunda KARAKTER ETİKETİ OLMASIN (yüz içermeyen kare; uzaktan silüet olabilir). Hiçbiri uygun değilse boş bırak.
- Bir görselde en fazla {max} karakter. Köşeli parantezi etiket dışında hiçbir şey için kullanma.
- Ardışık sahneler aynı mekândaysa mekân ve ışık tutarlı kalsın; çekim ölçeği değişsin (geniş, yakın, detay).
- Stil ekleme (film grain, VHS vb. YAZMA), metin/logo isteme.
{visual_rules}{vertical}

SADECE şu JSON'u döndür, sahne sayısı kadar komut (aynı sırayla) ve hareketli ortam sahnelerinin numaraları:
{{"prompts": ["sahne 1 komutu", "sahne 2 komutu", ...], "moving": [3, 7]}}

BÖLÜMÜN OLAYI: {topic}

SAHNELER:
{numbered}"""

VERTICAL = ("\n- Görsel DİKEY (9:16) kadrajda: ana özne kadrajın ortasında, dikey kompozisyon; geniş "
            "panorama ya da yan yana dizilmiş öğeler yok.")


def build_prompt(topic: str, scenes: list[Scene], characters: list, profile, fmt: str) -> str:
    names = {c.tag: c.name for c in characters}
    numbered = "\n".join(
        f"{i}. " + ("KONUŞAN " + " ve ".join(f"[{t}] {names.get(t, t)}" for t in s.speakers) + ": "
                    if s.speaker else "ANLATIM: ")
        + s.text for i, s in enumerate(scenes, start=1))
    cast = ", ".join(f"[{c.tag}] {c.name}" for c in characters) or "(yok)"
    example = characters[0].tag if characters else "TAG"
    return (PROMPT.replace("{name}", profile.name).replace("{description}", profile.description)
            .replace("{cast}", cast).replace("{example}", example)
            .replace("{max}", str(MAX_CHARACTERS_PER_IMAGE))
            .replace("{ambient}", str(MAX_AMBIENT.get(fmt, MAX_AMBIENT["LONG"])))
            .replace("{visual_rules}", profile.visualRules)
            .replace("{vertical}", VERTICAL if fmt == "SHORT" else "")
            .replace("{topic}", topic).replace("{numbered}", numbered))


def parse(raw: str) -> tuple[list[str], list[int]]:
    """(komutlar, hareketli ortam sahnelerinin 1'den başlayan numaraları)."""
    cleaned = re.sub(r"^```(json)?|```$", "", raw.strip(), flags=re.MULTILINE).strip()
    data = json.loads(cleaned)
    items = data.get("prompts") if isinstance(data, dict) else data
    if not isinstance(items, list):
        raise ValueError("'prompts' listesi yok")
    moving = data.get("moving") if isinstance(data, dict) else None
    if moving is None:
        moving = []
    if not isinstance(moving, list) or not all(isinstance(m, int) and not isinstance(m, bool) for m in moving):
        raise ValueError("'moving' sahne numaralarının listesi olmalı")
    return [re.sub(r"\s+", " ", str(p or "")).strip() for p in items], moving


def motion(scene: Scene, index: int, moving: list[int]) -> str | None:
    """Sahne klibi türü: konuşma her zaman 'speech', seçilen ortam 'ambient', diğerleri durağan (None)."""
    if scene.speaker:
        return "speech"
    return "ambient" if index in moving else None


def validate(prompts: list[str], scenes: list[Scene], tags: list[str], moving: list[int] | None = None,
             fmt: str = "SHORT") -> list[str]:
    """Kural ihlalleri (boş = geçerli); mesajlar modele geri beslenir."""
    errors: list[str] = []
    if len(prompts) != len(scenes):
        return [f"Tam {len(scenes)} sahne için komut gerekli ({len(prompts)} geldi)."]
    moving = moving or []
    limit = MAX_AMBIENT.get(fmt, MAX_AMBIENT["LONG"])
    if len(set(moving)) > limit:
        errors.append(f"En fazla {limit} hareketli ortam sahnesi seç ({len(set(moving))} seçildi).")
    for m in sorted(set(moving)):
        if not 1 <= m <= len(scenes):
            errors.append(f"'moving' içindeki {m} geçerli bir sahne numarası değil.")
        elif scenes[m - 1].speaker:
            errors.append(f"Sahne {m} konuşma sahnesi; o zaten video olur, 'moving'e yazma.")
        elif PROMPT_TAG.findall(prompts[m - 1]):
            errors.append(f"Sahne {m} hareketli ortam; komutunda karakter etiketi olmasın (yüzsüz kare).")
    known = set(tags)
    for i, (prompt, scene) in enumerate(zip(prompts, scenes), start=1):
        if len(prompt) < 15:
            errors.append(f"Sahne {i}: komut boş ya da çok kısa.")
            continue
        found = set(PROMPT_TAG.findall(prompt))
        unknown = sorted(found - known)
        if unknown:
            errors.append(f"Sahne {i}: '[{unknown[0]}]' dizide yok; sadece "
                          + ", ".join(f"[{t}]" for t in tags) + " kullan.")
        if len(found) > MAX_CHARACTERS_PER_IMAGE:
            errors.append(f"Sahne {i}: en fazla {MAX_CHARACTERS_PER_IMAGE} karakter olabilir.")
        for speaker in scene.speakers:
            if speaker not in found:
                errors.append(f"Sahne {i}: [{speaker}] konuşuyor; komutta [{speaker}] olmalı "
                              "ve kadrajda görünmeli.")
    return errors
