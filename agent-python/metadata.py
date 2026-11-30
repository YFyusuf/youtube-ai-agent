"""METADATA: YouTube başlığı, açıklaması, etiketleri ve bölümleri.

Model sadece yaratıcı kısmı yazar (başlık adayları, açıklama gövdesi, etiketler,
bölüm başlıkları ve bölümün hangi part'ta başladığı). Kurallar kodla doğrulanır;
zaman damgaları ve son açıklama metni (gövde + bölümler + hashtag) kodla kurulur.
"""
from __future__ import annotations

import json
import re

TITLE_MAX = 100
TITLE_TARGET = (40, 75)       # okunurluk için hedef aralık
DESCRIPTION_BODY_MAX = 4000    # bölümler + hashtag için yer kalsın (YouTube sınırı 5000)
DESCRIPTION_BODY_MIN = 150
TAGS_TOTAL_MAX = 500           # YouTube: etiketlerin toplam uzunluğu
TAG_COUNT = (10, 30)
CHAPTER_MIN = 3
CHAPTER_MIN_SECONDS = 10
SHORTS_TAG = "#shorts"

PROMPT = """You are the YouTube packaging editor of '{name}': {description}.{tension}

Write the metadata for the video below.

RULES
- "titles": exactly 3 different title options, each {tmin}-{tmax} characters, maximum {tlimit}.
  Use 3 different angles: (1) an unanswered question, (2) the viewer's own mind or life,
  (3) the most disturbing true fact. No clickbait lies, no ALL CAPS, no emojis, no hashtags.
- "description": 2-4 short paragraphs, {dmin}-{dmax} characters. The first two lines are
  the hook (they show before "...more"). Summarize without revealing any resolution.
{question_rule}  Do NOT write timestamps, chapters, hashtags or links; they are added automatically.
- "tags": {cmin}-{cmax} search tags, lowercase, no "#", total length under {tagmax} characters.
- "hashtags": exactly 3 hashtags like "#darkhistory".
{chapter_rule}
Return ONLY a JSON object, nothing else:
{{"titles": ["...", "...", "..."], "description": "...", "tags": ["..."], "hashtags": ["#...", "#...", "#..."]{chapter_shape}}}

TOPIC: {topic}

SCRIPT PARTS (numbered):
{parts}"""

CHAPTER_RULE = """- "chapters": 4-7 chapters that follow the story. Each item is {{"part": <number of the part
  where the chapter starts>, "title": "<2-6 words>"}}. The first chapter MUST start at part 1.
  Part numbers must increase."""


def build_prompt(topic: str, part_texts: list[str], is_short: bool, profile=None) -> str:
    from channel_profile import resolve
    profile = resolve(profile)
    numbered = "\n".join(f"{i}. {t}" for i, t in enumerate(part_texts, start=1))
    title_limit = TITLE_MAX - (len(SHORTS_TAG) + 1 if is_short else 0)
    return PROMPT.format(
        name=profile.name, description=profile.description,
        tension=(" The tone is unsettling and curious; the viewer is pulled into the mystery. "
                 "Never resolve the tension.") if profile.questionEnding else "",
        question_rule='  The LAST sentence must be an open question that ends with "?".\n' if profile.questionEnding else "",
        tmin=TITLE_TARGET[0], tmax=min(TITLE_TARGET[1], title_limit), tlimit=title_limit,
        dmin=DESCRIPTION_BODY_MIN, dmax=DESCRIPTION_BODY_MAX // 2,
        cmin=TAG_COUNT[0], cmax=TAG_COUNT[1] - 5, tagmax=TAGS_TOTAL_MAX,
        chapter_rule="" if is_short else CHAPTER_RULE,
        chapter_shape="" if is_short else ', "chapters": [{"part": 1, "title": "..."}]',
        topic=topic, parts=numbered)


def parse(raw: str) -> dict:
    cleaned = re.sub(r"^```(json)?|```$", "", raw.strip(), flags=re.MULTILINE).strip()
    data = json.loads(cleaned)
    if not isinstance(data, dict):
        raise ValueError("JSON nesnesi değil")
    return data


def normalize(data: dict) -> dict:
    """Biçimsel küçük farkları düzelt (bunlar için modeli yeniden çağırmaya gerek yok)."""
    tags, seen = [], set()
    for tag in data.get("tags") or []:
        tag = str(tag).strip().lstrip("#").strip().lower()
        if tag and tag not in seen:
            seen.add(tag)
            tags.append(tag)
    hashtags = []
    for h in data.get("hashtags") or []:
        h = re.sub(r"\s+", "", str(h).strip())
        if h:
            hashtags.append(h if h.startswith("#") else "#" + h)
    return {
        "titles": [str(t).strip() for t in data.get("titles") or []],
        "description": str(data.get("description") or "").strip(),
        "tags": tags,
        "hashtags": hashtags[:3],
        "chapters": data.get("chapters") or [],
    }


def chapter_starts(durations: list[float]) -> list[float]:
    """Part k'nın videodaki başlangıç saniyesi = önceki part seslerinin toplamı."""
    starts, t = [], 0.0
    for d in durations:
        starts.append(t)
        t += d
    return starts


def timestamp(seconds: float) -> str:
    s = int(seconds)
    h, m, sec = s // 3600, (s % 3600) // 60, s % 60
    return f"{h}:{m:02d}:{sec:02d}" if h else f"{m}:{sec:02d}"


def validate(meta: dict, durations: list[float], is_short: bool, question_ending: bool = True) -> list[str]:
    errors = []
    title_limit = TITLE_MAX - (len(SHORTS_TAG) + 1 if is_short else 0)
    titles = meta["titles"]
    if len(titles) != 3:
        errors.append(f"Tam 3 başlık gerekli, {len(titles)} geldi.")
    for t in titles:
        if not t or len(t) > title_limit:
            errors.append(f"Başlık {title_limit} karakteri aşıyor ya da boş: \"{t[:60]}\" ({len(t)}).")
        letters = [c for c in t if c.isalpha()]
        if letters and sum(c.isupper() for c in letters) / len(letters) > 0.6:
            errors.append(f"Başlık BÜYÜK HARF ağırlıklı olamaz: \"{t[:60]}\".")
        if "#" in t:
            errors.append(f"Başlıkta hashtag olmaz: \"{t[:60]}\".")
    if len(set(t.lower() for t in titles)) != len(titles):
        errors.append("Başlık adayları birbirinden farklı olmalı.")

    body = meta["description"]
    if not DESCRIPTION_BODY_MIN <= len(body) <= DESCRIPTION_BODY_MAX:
        errors.append(f"Açıklama {DESCRIPTION_BODY_MIN}-{DESCRIPTION_BODY_MAX} karakter olmalı ({len(body)}).")
    if question_ending and not body.rstrip().endswith("?"):
        errors.append("Açıklama açık bir soruyla ('?') bitmeli.")
    if re.search(r"\b\d{1,2}:\d{2}\b", body) or "http" in body.lower():
        errors.append("Açıklamada zaman damgası ya da link olmamalı (otomatik eklenir).")

    tags = meta["tags"]
    if not TAG_COUNT[0] <= len(tags) <= TAG_COUNT[1]:
        errors.append(f"{TAG_COUNT[0]}-{TAG_COUNT[1]} etiket gerekli ({len(tags)}).")
    if len(",".join(tags)) > TAGS_TOTAL_MAX:
        errors.append(f"Etiketlerin toplamı {TAGS_TOTAL_MAX} karakteri aşıyor ({len(','.join(tags))}).")
    if len(meta["hashtags"]) < 1:
        errors.append("En az 1 hashtag gerekli.")

    if not is_short:
        errors += validate_chapters(meta["chapters"], durations)
    return errors


def validate_chapters(chapters: list, durations: list[float]) -> list[str]:
    n = len(durations)
    try:
        parts = [int(c["part"]) for c in chapters]
        titles = [str(c["title"]).strip() for c in chapters]
    except (KeyError, TypeError, ValueError):
        return ["Bölümler {\"part\": sayı, \"title\": metin} biçiminde olmalı."]
    errors = []
    if len(parts) < CHAPTER_MIN:
        errors.append(f"En az {CHAPTER_MIN} bölüm gerekli ({len(parts)}).")
    if parts and parts[0] != 1:
        errors.append("İlk bölüm 1. part'ta başlamalı.")
    if any(b <= a for a, b in zip(parts, parts[1:])) or any(not 1 <= p <= n for p in parts):
        errors.append(f"Bölüm part numaraları artan ve 1-{n} arasında olmalı.")
    elif parts:
        starts = chapter_starts(durations)
        ends = [starts[p - 1] for p in parts[1:]] + [sum(durations)]
        too_short = [titles[i] for i, p in enumerate(parts) if ends[i] - starts[p - 1] < CHAPTER_MIN_SECONDS]
        if too_short:
            errors.append(f"Bölümler en az {CHAPTER_MIN_SECONDS} sn olmalı; kısa olanlar: {too_short}.")
    if any(not t or len(t) > 60 for t in titles):
        errors.append("Bölüm başlıkları boş olamaz, en fazla 60 karakter.")
    return errors


def assemble(meta: dict, durations: list[float], is_short: bool) -> dict:
    """Doğrulanmış içerikten son metni kur: açıklama + bölümler + hashtag."""
    chapters = []
    if not is_short:
        starts = chapter_starts(durations)
        chapters = [{"start": round(starts[int(c["part"]) - 1], 2),
                     "label": timestamp(starts[int(c["part"]) - 1]),
                     "title": str(c["title"]).strip()} for c in meta["chapters"]]
    hashtags = list(meta["hashtags"])
    if is_short and SHORTS_TAG not in [h.lower() for h in hashtags]:
        hashtags.insert(0, SHORTS_TAG)
    sections = [meta["description"]]
    if chapters:
        sections.append("\n".join(f"{c['label']} {c['title']}" for c in chapters))
    sections.append(" ".join(hashtags))
    titles = [f"{t} {SHORTS_TAG}" if is_short else t for t in meta["titles"]]
    return {
        "titles": titles,
        "title": titles[0],
        "description": "\n\n".join(sections),
        "tags": meta["tags"],
        "hashtags": hashtags,
        "chapters": chapters,
    }
