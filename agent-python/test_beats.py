import json
import unittest
from pathlib import Path
from types import SimpleNamespace
from tempfile import TemporaryDirectory
from unittest.mock import patch

import beats
from test_script import main

STORY = ("Every night at three, the same knock came from inside the wall. The family who lived there in "
         "nineteen seventy-four counted it for eleven months, always nine slow knocks. So tell me, if you "
         "heard it tonight, would you knock back?")


class SplitTest(unittest.TestCase):
    def test_beats_cover_the_text_exactly_and_stay_short(self):
        parts = beats.split_beats(STORY)
        self.assertEqual(STORY.split(), " ".join(parts).split())      # kelime eklenmez/silinmez
        self.assertTrue(all(len(p.split()) <= beats.MAX_WORDS for p in parts), parts)
        self.assertTrue(all(len(p.split()) >= beats.MIN_WORDS for p in parts[:-1]), parts)
        # Cümlenin son kelimesi bir sonraki vuruşa sarkmaz
        self.assertIn("the same knock came from inside the wall.", parts)
        self.assertEqual(["Short one."], beats.split_beats("Short one."))

    def test_plan_rules(self):
        good = [{"source": "stock", "prompt": "", "query": "old lighthouse at night"},
                {"source": "ai", "prompt": "a shadow behind frosted glass in a dark hallway", "query": ""},
                {"source": "ai", "prompt": "a hand pressed against a fogged window at night", "query": ""}]
        self.assertEqual([], beats.validate(good, 3))
        bad = [{"source": "video", "prompt": "", "query": ""}, {"source": "stock", "prompt": "", "query": ""}]
        errors = " ".join(beats.validate(bad, 3))
        for expected in ("Tam 3", "Vuruş 1: source", "Vuruş 2: 'stock'"):
            self.assertIn(expected, errors)

    def test_stock_photos_are_capped_at_a_third(self):
        stock = {"source": "stock", "prompt": "", "query": "city skyline night"}
        ai = {"source": "ai", "prompt": "a shadow behind frosted glass in a dark hallway", "query": ""}
        self.assertEqual([], beats.validate([stock, stock, ai, ai, ai, ai], 6))       # 2/6 olur
        errors = " ".join(beats.validate([stock, stock, stock, ai, ai, ai], 6))       # 3/6 fazla
        self.assertIn("Çok fazla stok fotoğraf (3); en fazla 2", errors)
        self.assertIn("En fazla 2 vuruş", beats.build_prompt("x", ["a"] * 6, SimpleNamespace(name="C", description="d", visualRules="")))


class EndpointTest(unittest.TestCase):
    def test_media_plan_is_retried_until_valid_and_grouped_per_part(self):
        count = len(beats.split_beats(STORY))
        bad = json.dumps({"beats": [{"source": "ai", "prompt": "short"}]})
        good = json.dumps({"beats": [{"source": "stock" if i == 1 else "ai", "query": "dark empty hallway",
                                      "prompt": "a lonely lighthouse in a storm at night"} for i in range(count)]})
        answers, prompts = iter([bad, good]), []

        def fake_ask(prompt, usage, allow_paid):
            prompts.append(prompt)
            return next(answers)

        with patch.object(main, "ask", fake_ask):
            result = main.plan_beats(main.BeatsRequest(topic="Knocks", parts=[STORY]))
        group = result["beats"][0]
        self.assertEqual(count, len(group))
        self.assertEqual(STORY.split(), " ".join(b["text"] for b in group).split())
        self.assertEqual("ai", group[0]["source"])
        self.assertIsNone(group[0]["query"])
        self.assertEqual("dark empty hallway", group[1]["query"])
        self.assertIsNone(group[1]["prompt"])
        self.assertIn("Tam ", prompts[1])                      # hata geri beslendi
        self.assertIn("1. Every night at three,", prompts[0])

    def test_stock_photo_is_saved_skipping_used_ones(self):
        found = []

        def fake_search(query, exclude):
            found.append((query, exclude))
            return {"id": "42", "url": "https://images.pexels.com/x.jpeg?h=2000", "credit": "Ann / Pexels"}

        with TemporaryDirectory() as d, patch.object(main.stock_images, "search", fake_search), \
                patch.object(main.stock_images, "download", lambda url: b"jpeg-bytes"):
            result = main.stock_image(main.StockImageRequest(query="old lighthouse", outputDir=d, index=1, slot=3,
                                                             exclude=["7"]))
            self.assertTrue(result["file"].endswith("part-01-03.jpg"), result)
            self.assertEqual(b"jpeg-bytes", Path(result["file"]).read_bytes())
        self.assertEqual(("42", "Ann / Pexels"), (result["stockId"], result["credit"]))
        self.assertEqual([("old lighthouse", {"7"})], found)

    def test_stock_errors_are_readable(self):
        with patch.dict("os.environ", {"PEXELS_API_KEY": ""}), self.assertRaises(main.stock_images.StockError) as ctx:
            main.stock_images.search("x", set())
        self.assertIn("PEXELS_API_KEY", str(ctx.exception))

        def failing(query, exclude):
            raise main.stock_images.StockError("Pexels anahtarı geçersiz (401).")

        with TemporaryDirectory() as d, patch.object(main.stock_images, "search", failing), \
                self.assertRaises(main.HTTPException) as ctx:
            main.stock_image(main.StockImageRequest(query="x", outputDir=d, index=1, slot=1))
        self.assertEqual(422, ctx.exception.status_code)
        self.assertIn("401", ctx.exception.detail)


if __name__ == "__main__":
    unittest.main()
