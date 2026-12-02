"""Hızlı kesim (Short/Reels) vuruş planı.

Metni kod böler: her vuruş ekranda ~2-3 sn kalacak 4-10 kelimelik parça; mümkünse virgül,
nokta gibi duraklarda kırılır. Böylece vuruşlar metni birebir kapsar (model kelime ekleyip
silemez). Model sadece her vuruşun görselini seçer: yapay görsel (Flux komutu) ya da gerçek
fotoğraf (stok arama sorgusu). Kurgu her görseli, vuruşunun ilk kelimesi söylendiği an keser.
"""
from __future__ import annotations

import json
import re

TARGET_WORDS = 7            # ~2.5 sn (XTTS ~2.5 kelime/sn)
MIN_WORDS = 4
MAX_WORDS = 10
STOCK_QUERY_MAX_WORDS = 6
STOCK_SHARE_DIVISOR = 3     # önce yapay görsel: stok en fazla vuruşların 1/3'ü
PAUSES = ",.;:?!—"

PROMPT = """Sen '{name}' kanalının kısa video yönetmenisin. Kanal: {description}.
Dikey (9:16) bir Short/Reels için seslendirme metni aşağıda numaralı VURUŞLARA bölündü; her vuruş
ekranda 2-3 saniye kalacak. Her vuruş için TEK bir görsel seç.

GÖRSEL TÜRÜ (varsayılan "ai"; "stock" sadece gerçekten gerektiğinde):
- "ai": yapay görsel. Varsayılan seçim. Hayal ürünü, sembolik, tarihsel canlandırma, karakterler ve
  gerçekte fotoğrafı olmayan her sahne. "prompt": İngilizce tek cümlelik yoğun sahne tarifi (stil ekleme;
  stil otomatik eklenir).
- "stock": gerçek fotoğraf (stok fotoğraf sitesinden aranır). SADECE izleyicinin tanıdığı gerçek bir
  şeyin gerçek görünmesi gerektiğinde (bilinen bir şehir silüeti, gerçek bir hayvan, uzaydan Dünya).
  "query": 2-{qmax} kelimelik İngilizce arama sorgusu (somut ve aranabilir: "new york skyline night").
  En fazla {stock_max} vuruş "stock" olabilir.
- Ardışık vuruşlar farklı çekimler olsun (geniş, yakın, detay).
- Gerçek bir kişiyi ya da belirli bir olay anını stok fotoğrafla gösteriyormuş gibi yapma.
{visual_rules}

SADECE şu JSON'u döndür, vuruş sayısı kadar öğe, aynı sırayla:
{{"beats": [{{"source": "stock", "query": "..."}}, {{"source": "ai", "prompt": "..."}}]}}

KONU: {topic}

VURUŞLAR:
{numbered}"""


def split_beats(text: str) -> list[str]:
    """Metni sırayla, eksiksiz vuruşlara böler (kelime bölünmez, metin aynen korunur)."""
    words = text.split()
    beats, current = [], []
    for i, word in enumerate(words):
        current.append(word)
        if word[-1] in PAUSES and len(current) >= MIN_WORDS:
            beats.append(current)        # durakta (virgül, nokta...) kır
            current = []
        elif len(current) >= TARGET_WORDS:
            # Yakında durak varsa ("...inside the | wall.") oraya kadar bekle, en fazla MAX_WORDS
            upcoming = words[i + 1:i + 3]
            if not (any(w[-1] in PAUSES for w in upcoming) and len(current) + len(upcoming) <= MAX_WORDS):
                beats.append(current)
                current = []
    if current:
        if beats and len(current) < MIN_WORDS:
            beats[-1] += current
        else:
            beats.append(current)
    return [" ".join(b) for b in beats]


def build_prompt(topic: str, beats: list[str], profile) -> str:
    numbered = "\n".join(f"{i}. {b}" for i, b in enumerate(beats, start=1))
    return PROMPT.format(name=profile.name, description=profile.description, qmax=STOCK_QUERY_MAX_WORDS,
                         stock_max=max_stock(len(beats)), visual_rules=profile.visualRules,
                         topic=topic, numbered=numbered)


def max_stock(count: int) -> int:
    """Bir videoda izin verilen en fazla stok fotoğraf: vuruşların üçte biri (aşağı yuvarlanır)."""
    return count // STOCK_SHARE_DIVISOR


def parse(raw: str) -> list[dict]:
    cleaned = re.sub(r"^```(json)?|```$", "", raw.strip(), flags=re.MULTILINE).strip()
    data = json.loads(cleaned)
    items = data.get("beats") if isinstance(data, dict) else None
    if not isinstance(items, list):
        raise ValueError("'beats' listesi yok")
    out = []
    for item in items:
        item = item if isinstance(item, dict) else {}
        out.append({"source": str(item.get("source") or "").strip().lower(),
                    "prompt": re.sub(r"\s+", " ", str(item.get("prompt") or "")).strip(),
                    "query": re.sub(r"\s+", " ", str(item.get("query") or "")).strip()})
    return out


def validate(plan: list[dict], count: int) -> list[str]:
    errors = []
    if len(plan) != count:
        errors.append(f"Tam {count} vuruş için görsel gerekli ({len(plan)}).")
    for i, item in enumerate(plan, start=1):
        if item["source"] not in ("ai", "stock"):
            errors.append(f"Vuruş {i}: source 'ai' ya da 'stock' olmalı.")
        elif item["source"] == "ai" and len(item["prompt"]) < 15:
            errors.append(f"Vuruş {i}: 'ai' için 'prompt' sahne tarifi gerekli.")
        elif item["source"] == "stock" and not 1 <= len(item["query"].split()) <= STOCK_QUERY_MAX_WORDS:
            errors.append(f"Vuruş {i}: 'stock' için 1-{STOCK_QUERY_MAX_WORDS} kelimelik 'query' gerekli.")
    stock = sum(1 for item in plan if item["source"] == "stock")
    if stock > max_stock(count):
        errors.append(f"Çok fazla stok fotoğraf ({stock}); en fazla {max_stock(count)}. "
                      "Gerçek görünmesi şart olmayanları 'ai' yap.")
    return errors
