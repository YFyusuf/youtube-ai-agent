import importlib
import json
import sys
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import MagicMock, patch

from PIL import Image, ImageStat

import thumbnail


def candidate(lines=("YOUR MEMORY", "IS LYING"), accent=2, side="right",
              scene="a dark interrogation room, a single man seated under a hanging lamp, deep shadows"):
    return {"lines": list(lines), "accent": accent, "side": side, "scene": scene}


def three(**overrides):
    # 3. aday minimal: yazısız
    texts = [("YOUR MEMORY", "IS LYING", 2), ("WHO SIGNED", "THIS?", 2), (0,)]
    return [candidate(lines=t[:-1], **{"accent": t[-1], **overrides}) for t in texts]


def gradient_background(path: Path) -> Path:
    img = Image.linear_gradient("L").resize((1024, 576)).convert("RGB")
    img.save(path)
    return path


class ValidationTest(unittest.TestCase):
    def test_good_candidates_pass(self):
        self.assertEqual([], thumbnail.validate(three(), "The Files the CIA Tried to Burn"))

    def test_rule_breaks_are_reported(self):
        bad = [candidate(lines=("THIS LINE IS FAR TOO LONG",)),
               candidate(lines=("lower case",), accent=2, side="middle", scene="short"),
               candidate(lines=("ONE",), scene="a poster with big text and a logo on the wall of a hallway")]
        errors = " ".join(thumbnail.validate(bad, "x"))
        for expected in ("en fazla 14", "sadece büyük harf", "accent", "side", "çok kısa",
                         "kelime olmalı", "yazı/harf istenmemeli"):
            self.assertIn(expected, errors)

    def test_third_candidate_is_minimal(self):
        self.assertIn("candidate 3 is MINIMAL", thumbnail.build_prompt("t", "Title", ["x"]))
        c = three()
        c[2] = candidate(lines=("WATCH",), accent=1)            # tek kelime de olur
        self.assertEqual([], thumbnail.validate(c, "Title"))
        c[2] = candidate(lines=("YOUR MEMORY", "IS LYING"))     # iki satır olmaz
        self.assertTrue(any("MİNİMAL" in e for e in thumbnail.validate(c, "Title")))
        # parse 3. adayı işaretler; yazısız sahne ortada, minimal stil ekli
        raw = json.dumps({"candidates": three()})
        parsed = thumbnail.parse(raw)
        self.assertEqual([False, False, True], [x["minimal"] for x in parsed])
        prompt = thumbnail.scene_prompt(parsed[2])
        self.assertIn("single subject centered", prompt)
        self.assertIn("minimalist composition", prompt)
        self.assertNotIn("minimalist", thumbnail.scene_prompt(parsed[0]))

    def test_repeating_the_title_or_each_other_is_rejected(self):
        c = three()
        c[1] = candidate(lines=("YOUR MEMORY", "IS LYING"))
        errors = " ".join(thumbnail.validate(c, "your memory is lying"))
        self.assertIn("başlığı tekrar", errors)
        self.assertIn("farklı olmalı", errors)

    def test_parse_uppercases_and_normalizes(self):
        raw = '```json\n{"candidates": [{"lines": ["what  happened", "here?"], "accent": "1", "side": "Left", "scene": "s"}]}\n```'
        c = thumbnail.parse(raw)[0]
        self.assertEqual((["WHAT HAPPENED", "HERE?"], 1, "left"), (c["lines"], c["accent"], c["side"]))

    def test_scene_prompt_puts_subject_opposite_the_text(self):
        self.assertIn("subject on the left third", thumbnail.scene_prompt(candidate(side="right")))
        self.assertIn("no text", thumbnail.scene_prompt(candidate()))


class ComposeTest(unittest.TestCase):
    def test_minimal_without_text_keeps_the_scene_untouched(self):
        with TemporaryDirectory() as d:
            bg = gradient_background(Path(d) / "bg.png")
            out = thumbnail.compose(bg, [], 0, "right", None, Path(d) / "t.jpg")
            with Image.open(out) as img:
                self.assertEqual((1280, 720), img.size)
                # Koyu geçiş yok: yazı tarafı (sağ) kararmaz, gradyan ortalaması (~127) kalır
                self.assertGreater(ImageStat.Stat(img.crop((1180, 0, 1280, 720)).convert("L")).mean[0], 110)

    def test_text_fills_its_side_and_output_meets_youtube_limits(self):
        font = thumbnail.find_font(None)
        with TemporaryDirectory() as d:
            bg = gradient_background(Path(d) / "bg.png")
            out = thumbnail.compose(bg, ["YOUR MEMORY", "IS LYING"], 2, "right", font, Path(d) / "t.jpg")
            img = Image.open(out)
            self.assertEqual((1280, 720), img.size)
            self.assertLessEqual(out.stat().st_size, thumbnail.MAX_BYTES)
            # Vurgu satırı kırmızı: sağ alt çeyrekte belirgin kırmızı piksel olmalı
            r, g, b = img.crop((700, 380, 1240, 600)).split()
            red_pixels = sum(1 for pr, pg in zip(r.get_flattened_data(), g.get_flattened_data()) if pr > 180 and pg < 90)
            self.assertGreater(red_pixels, 2000)
            # Yazı tarafı koyulaştırıldı ama yazı beyazı var; sol üst (yazısız) taraf yazı içermez
            self.assertGreater(ImageStat.Stat(img.crop((700, 120, 1240, 360)).convert("L")).extrema[0][1], 240)

    def test_vertical_cover_has_centered_text_in_instagram_safe_area(self):
        font = thumbnail.find_font(None)
        with TemporaryDirectory() as d:
            bg = gradient_background(Path(d) / "bg.png")
            out = thumbnail.compose(bg, ["WHO KNOCKS", "AT 3 AM?"], 2, "top", font, Path(d) / "v.jpg")
            img = Image.open(out)
            self.assertEqual((1080, 1920), img.size)
            gray = img.convert("L")
            # Beyaz yazı üst bölgede ve Instagram'ın gösterdiği orta 3:4 alanın (y 240-1680) içinde
            self.assertGreater(ImageStat.Stat(gray.crop((60, 240, 1020, 900))).extrema[0][1], 240)
            self.assertLess(ImageStat.Stat(gray.crop((0, 0, 1080, 240))).extrema[0][1], 200)
            # Ortalı: sol ve sağ kenar şeritleri yazısız
            self.assertLess(ImageStat.Stat(gray.crop((0, 240, 50, 900))).extrema[0][1], 200)
            self.assertLess(ImageStat.Stat(gray.crop((1030, 240, 1080, 900))).extrema[0][1], 200)

    def test_vertical_rules_require_top_and_prompt_mentions_vertical(self):
        top = [candidate(lines=(f"LINE {i}", "HERE?"), side="top") for i in range(2)] + [candidate(lines=(), accent=0, side="top")]
        self.assertEqual([], thumbnail.validate(top, "Title", vertical=True))
        self.assertTrue(any("side" in e for e in thumbnail.validate(three(), "Title", vertical=True)))
        self.assertTrue(any("side" in e for e in thumbnail.validate(top, "Title")))
        self.assertIn("vertical 9:16", thumbnail.build_prompt("t", "Title", ["a"], vertical=True))
        self.assertIn("lower half", thumbnail.scene_prompt(top[0]))

    def test_long_lines_get_a_smaller_font_but_still_fit(self):
        font = thumbnail.find_font(None)
        short = thumbnail.fit_size(["LIE"], font, 640, 560)
        long = thumbnail.fit_size(["WHAT HAPPENED"], font, 640, 560)
        self.assertGreater(short, long)
        f = thumbnail._font(font, long)
        box = f.getbbox("WHAT HAPPENED")
        self.assertLessEqual(box[2] - box[0], 640)

    def test_font_falls_back_and_prefers_channel_font(self):
        with TemporaryDirectory() as d:
            self.assertNotEqual(Path(d) / "thumbnail.ttf", thumbnail.find_font(Path(d)))
            impact = Path("C:/Windows/Fonts/impact.ttf")
            if impact.is_file():
                (Path(d) / "thumbnail.ttf").write_bytes(impact.read_bytes())
                self.assertEqual(Path(d) / "thumbnail.ttf", thumbnail.find_font(Path(d)))


def import_main():
    with patch.dict(sys.modules, {"dotenv": MagicMock(), "requests": MagicMock()}):
        sys.modules.pop("main", None)
        return importlib.import_module("main")


class EndpointTest(unittest.TestCase):
    def test_invalid_candidates_are_retried_then_three_thumbnails_are_made(self):
        main = import_main()
        bad = json.dumps({"candidates": three()[:2]})
        good = json.dumps({"candidates": three()})
        answers = iter([bad, good])
        with TemporaryDirectory() as d, \
                patch.object(main, "ask", side_effect=lambda p, u, a: next(answers)), \
                patch.object(main, "make_background", side_effect=lambda p, stem, vertical=False: gradient_background(stem.with_suffix(".png"))):
            result = main.generate_thumbnails(main.ThumbnailRequest(
                topic="T", title="The Files", parts=["a"], outputDir=str(Path(d) / "thumbs")))
            self.assertTrue(result["valid"])
            self.assertEqual(2, result["attempts"])
            self.assertEqual(3, len(result["candidates"]))
            for c in result["candidates"]:
                self.assertTrue(Path(c["file"]).is_file())


if __name__ == "__main__":
    unittest.main()
