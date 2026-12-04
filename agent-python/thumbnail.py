"""THUMBNAIL: kanalın kapak dili (koyu sinematik sahne + 2 satır kalın büyük harf yazı).

Model 3 aday yazar (kapak yazısı, kırmızı vurgu satırı, yazı tarafı, yazısız sahne
tarifi); kurallar kodla doğrulanır. Sahne fal.ai ile 1280x720 üretilir, yazıyı
Pillow basar: yazı tarafına koyu geçiş, ekranı dolduran boyut, kalın siyah
kontur, yumuşak gölge. Yazıyı modele çizdirmiyoruz: görsel modelleri harfleri bozar.

3. aday MİNİMAL (2026-12-04, Studio: en çok tıklanan kapaklar yazısız, karanlıkta tek özne;
yazı kalabalık kapaklar en az tıklananlardı): yazısız ya da tek satır 1-2 kelime, sahnede tek çarpıcı
özne. Kullanıcı hangisinin tıklandığını kendi kanalında görsün diye her üretimde bir tane gelir.

Short/Reels (vertical=True): 1080x1920 dikey kapak, yazı üstte ortalı ("top"),
konu alt yarıda. Yazı, Instagram profil ızgarasının kırptığı orta 3:4 alanın içinde kalır.
"""
from __future__ import annotations

import json
import re
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter, ImageFont, ImageOps

WIDTH, HEIGHT = 1280, 720          # YouTube kapak boyutu
VERTICAL_SIZE = (1080, 1920)       # Shorts/Reels kapağı
MAX_BYTES = 2 * 1024 * 1024        # YouTube sınırı
LINE_MAX = 14                      # satır başına en fazla karakter
WORDS = (2, 5)
MINIMAL_INDEX = 3                  # kaçıncı aday minimal (1'den)
MINIMAL_WORDS = (0, 2)             # minimal aday: yazısız ya da 1-2 kelime
TEXT_AREA = 0.54                   # yazının kapladığı genişlik oranı
MARGIN = 56
WHITE, RED = (255, 255, 255), (229, 57, 53)
FORBIDDEN_IN_SCENE = ("text", "letters", "words", "typography", "caption", "title", "logo", "sign that says")
ALLOWED = re.compile(r"^[A-Z0-9 ?!'’\-.,:]+$")

PROMPT = """You design YouTube thumbnails for '{name}': {description}.
The style: {style} {text_place},
e.g. "YOUR MEMORY / IS LYING", "WHAT HAPPENED / HERE?", "THE SECRET / MEETING".

The video title is: "{title}"
Topic: {topic}
Story excerpt:
{excerpt}

Create 3 DIFFERENT thumbnail candidates. RULES for each:
- "lines": 1 or 2 lines, {wmin}-{wmax} words in total, each line at most {lmax} characters,
  UPPERCASE. It must COMPLEMENT the title (curiosity gap), never repeat the title.
  EXCEPTION - candidate 3 is MINIMAL (on this channel minimal thumbnails get the most clicks):
  "lines" is [] (no text at all) or ONE line of 1-2 words; its "scene" is ONE striking subject only
  (a single light, a silhouette, one object, one face in shadow) in near-total darkness, strong contrast,
  nothing else in the frame.
- "accent": which line is red (1 or 2), or 0 for none.
{side_rule}
- "scene": an English text-to-image prompt (one or two sentences) for the background:
  {scene_rule} Never ask for any text, letters, signs or logos in the image.

Return ONLY JSON: {{"candidates": [{{"lines": ["...", "..."], "accent": 2, "side": "right", "scene": "..."}}]}}"""


# Formata göre yazı yeri ve sahne kuralı: yatayda yazı bir yanda, dikeyde üstte
LAYOUT = {
    False: dict(
        text_place="on one side",
        side_rule='- "side": "left" or "right" - where the text goes. The subject must be on the OTHER side.',
        scene_rule="dark, cinematic, one clear subject placed on the side opposite the text, "
                   "the text side mostly empty and dark."),
    True: dict(
        text_place="at the top of a vertical 9:16 Shorts/Reels cover",
        side_rule='- "side": always "top" - the text goes in the upper third. The subject must be in the lower half.',
        scene_rule="vertical composition, dark, cinematic, one clear subject in the lower half, "
                   "the upper third mostly empty and dark."),
}


def build_prompt(topic: str, title: str, part_texts: list[str], vertical: bool = False, profile=None) -> str:
    from channel_profile import resolve
    profile = resolve(profile)
    excerpt = " ".join(part_texts)[:1500]
    return PROMPT.format(title=title, topic=topic, excerpt=excerpt, name=profile.name,
                         description=profile.description, style=profile.thumbnailStyle,
                         wmin=WORDS[0], wmax=WORDS[1], lmax=LINE_MAX, **LAYOUT[vertical])


def parse(raw: str) -> list[dict]:
    cleaned = re.sub(r"^```(json)?|```$", "", raw.strip(), flags=re.MULTILINE).strip()
    data = json.loads(cleaned)
    candidates = data.get("candidates") if isinstance(data, dict) else None
    if not isinstance(candidates, list):
        raise ValueError("'candidates' listesi yok")
    out = []
    for c in candidates:
        lines = [re.sub(r"\s+", " ", str(l)).strip().upper() for l in (c.get("lines") or []) if str(l).strip()]
        out.append({"lines": lines, "accent": int(c.get("accent") or 0),
                    "side": str(c.get("side") or "").lower().strip(), "scene": str(c.get("scene") or "").strip(),
                    "minimal": len(out) + 1 == MINIMAL_INDEX})
    return out


def validate(candidates: list[dict], title: str, vertical: bool = False) -> list[str]:
    sides = ("top",) if vertical else ("left", "right")
    errors = []
    if len(candidates) != 3:
        errors.append(f"Tam 3 aday gerekli ({len(candidates)}).")
    seen = set()
    for i, c in enumerate(candidates, start=1):
        text = " ".join(c["lines"])
        words = len(text.split())
        if i == MINIMAL_INDEX:
            if len(c["lines"]) > 1 or not MINIMAL_WORDS[0] <= words <= MINIMAL_WORDS[1]:
                errors.append(f"Aday {i} MİNİMAL: yazısız ([]) ya da tek satır 1-2 kelime olmalı (\"{text}\").")
        else:
            if not 1 <= len(c["lines"]) <= 2:
                errors.append(f"Aday {i}: 1 ya da 2 satır olmalı.")
            if not WORDS[0] <= words <= WORDS[1]:
                errors.append(f"Aday {i}: {WORDS[0]}-{WORDS[1]} kelime olmalı ({words}): \"{text}\".")
        too_long = [l for l in c["lines"] if len(l) > LINE_MAX]
        if too_long:
            errors.append(f"Aday {i}: satır en fazla {LINE_MAX} karakter: {too_long}.")
        if text and not ALLOWED.match(text):
            errors.append(f"Aday {i}: sadece büyük harf, rakam ve ?!'- kullan: \"{text}\".")
        if c["accent"] not in (0, 1, 2) or c["accent"] > len(c["lines"]):
            errors.append(f"Aday {i}: accent 0, 1 ya da 2 olmalı ve var olan bir satırı göstermeli.")
        if c["side"] not in sides:
            errors.append(f"Aday {i}: side " + " ya da ".join(repr(x) for x in sides) + " olmalı.")
        scene = c["scene"].lower()
        if len(scene) < 30:
            errors.append(f"Aday {i}: sahne tarifi çok kısa.")
        bad = [w for w in FORBIDDEN_IN_SCENE if re.search(rf"\b{re.escape(w)}\b", scene)]
        if bad:
            errors.append(f"Aday {i}: sahnede yazı/harf istenmemeli ({bad}).")
        if text and text.lower() == title.strip().lower():
            errors.append(f"Aday {i}: başlığı tekrar etmemeli.")
        if text and text in seen:
            errors.append(f"Aday {i}: yazılar birbirinden farklı olmalı.")
        seen.add(text)
    return errors


MINIMAL_STYLE = (", minimalist composition, one single striking subject, everything else lost in deep darkness, "
                 "strong light-dark contrast")


def scene_prompt(candidate: dict) -> str:
    if candidate.get("minimal") and not candidate["lines"]:
        # Yazısız kapak: yazı alanı bırakmaya gerek yok, özne ortada
        frame = "vertical 9:16 cover" if candidate["side"] == "top" else "YouTube thumbnail"
        return (candidate["scene"] + f", dramatic cinematic {frame}, single subject centered" + MINIMAL_STYLE
                + ", moody low-key lighting, sharp focus, photorealistic, no text, no letters, no logos, no watermark")
    extra = MINIMAL_STYLE if candidate.get("minimal") else ""
    if candidate["side"] == "top":
        return (candidate["scene"] + extra + ", dramatic cinematic vertical 9:16 cover background, single strong subject "
                "in the lower half, dark empty negative space in the upper third, high contrast, moody low-key "
                "lighting, sharp focus, photorealistic, no text, no letters, no logos, no watermark")
    subject_side = "left" if candidate["side"] == "right" else "right"
    return (candidate["scene"] + extra + f", dramatic cinematic YouTube thumbnail background, single strong subject on the "
            f"{subject_side} third, dark empty negative space on the {candidate['side']} side, high contrast, "
            "moody low-key lighting, sharp focus, photorealistic, no text, no letters, no logos, no watermark")


def find_font(fonts_dir: Path | None) -> Path | None:
    if fonts_dir and fonts_dir.is_dir():
        preferred = fonts_dir / "thumbnail.ttf"
        if preferred.is_file():
            return preferred
        any_font = sorted(p for p in fonts_dir.iterdir() if p.suffix.lower() in (".ttf", ".otf"))
        if any_font:
            return any_font[0]
    impact = Path("C:/Windows/Fonts/impact.ttf")
    return impact if impact.is_file() else None


def _font(path: Path | None, size: int):
    return ImageFont.truetype(str(path), size) if path else ImageFont.load_default(size)


def fit_size(lines: list[str], font_path: Path | None, max_width: int, max_height: int) -> int:
    """Satırların hepsi alana sığacak en büyük ortak punto."""
    size = 260
    while size > 24:
        font = _font(font_path, size)
        widths = [font.getbbox(l)[2] - font.getbbox(l)[0] for l in lines]
        height = int(size * 1.0 * len(lines))
        if max(widths) <= max_width and height <= max_height:
            return size
        size -= 4
    return size


def compose(background: Path, lines: list[str], accent: int, side: str, font_path: Path | None,
            output: Path) -> Path:
    """side: left/right (yatay 1280x720) ya da top (dikey 1080x1920)."""
    top_layout = side == "top"
    W, H = VERTICAL_SIZE if top_layout else (WIDTH, HEIGHT)
    img = ImageOps.fit(Image.open(background).convert("RGB"), (W, H), Image.LANCZOS)
    if not lines:
        return _save(img, output)   # yazısız (minimal) kapak: sahne olduğu gibi

    # Yazı tarafında koyu geçiş: kenarda %85 siyah, ortaya doğru sıfır
    if top_layout:
        shade = Image.new("L", (1, H))
        span = int(H * 0.55)
        for y in range(H):
            shade.putpixel((0, y), int(217 * max(0.0, 1 - y / span) ** 1.2))
    else:
        shade = Image.new("L", (W, 1))
        span = int(W * 0.62)
        for x in range(W):
            dist = x if side == "left" else W - 1 - x
            shade.putpixel((x, 0), int(217 * max(0.0, 1 - dist / span) ** 1.2))
    img = Image.composite(Image.new("RGB", img.size, (0, 0, 0)), img, shade.resize(img.size))

    if top_layout:
        # Instagram ızgarası orta 3:4'ü gösterir (y: 240-1680); yazı 0.17H'den başlar
        size = fit_size(lines, font_path, W - 2 * MARGIN, int(H * 0.26))
    else:
        size = fit_size(lines, font_path, int(W * TEXT_AREA) - MARGIN, int(H * 0.78))
    font = _font(font_path, size)
    line_h = int(size * 1.02)
    top = int(H * 0.17) if top_layout else (H - line_h * len(lines)) // 2 - int(size * 0.08)
    stroke = max(4, size // 14)

    shadow = Image.new("L", img.size, 0)
    text_layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
    sd, td = ImageDraw.Draw(shadow), ImageDraw.Draw(text_layer)
    for i, line in enumerate(lines, start=1):
        box = font.getbbox(line)
        w = box[2] - box[0]
        if top_layout:
            x = (W - w) // 2 - box[0]
        else:
            x = MARGIN - box[0] if side == "left" else W - MARGIN - w - box[0]
        y = top + (i - 1) * line_h - box[1] + int(size * 0.1)
        sd.text((x + size // 18, y + size // 14), line, font=font, fill=200,
                stroke_width=stroke, stroke_fill=200)
        td.text((x, y), line, font=font, fill=RED if i == accent else WHITE,
                stroke_width=stroke, stroke_fill=(0, 0, 0))
    img = Image.composite(Image.new("RGB", img.size, (0, 0, 0)), img,
                          shadow.filter(ImageFilter.GaussianBlur(size // 10)).point(lambda v: int(v * 0.8)))
    img.paste(text_layer, (0, 0), text_layer)
    return _save(img, output)


def _save(img, output: Path) -> Path:
    """≤2 MB JPG (YouTube sınırı); atomik yazılır."""
    output.parent.mkdir(parents=True, exist_ok=True)
    tmp = output.with_suffix(".tmp.jpg")
    for quality in (92, 85, 78, 70):
        img.save(tmp, "JPEG", quality=quality, optimize=True)
        if tmp.stat().st_size <= MAX_BYTES:
            break
    tmp.replace(output)
    return output
