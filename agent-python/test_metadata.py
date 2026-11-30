import importlib
import json
import sys
import unittest
from unittest.mock import MagicMock, patch

import metadata


def good(**overrides):
    data = {
        "titles": ["The Room Nobody Was Allowed to Enter",
                   "Why Your Mind Refuses to Forget This Door",
                   "Forty Patients Entered. The Records Stop at Thirty-Nine."],
        "description": ("In 1953 a hospital wing was sealed overnight. No one explained why.\n"
                        "The files that survived tell a story that never quite adds up. "
                        "Some names appear once and never again. Who decided they should disappear?"),
        "tags": [f"tag {i}" for i in range(15)],
        "hashtags": ["#darkhistory", "unsolved", "#mystery"],
        "chapters": [{"part": 1, "title": "The Sealed Wing"}, {"part": 3, "title": "Missing Names"},
                     {"part": 5, "title": "What Remains"}],
    }
    data.update(overrides)
    return metadata.normalize(data)


DURATIONS = [11.0, 12.0, 10.5, 9.0, 13.0, 12.0]  # part başına ses süresi


class ValidationTest(unittest.TestCase):
    def test_valid_metadata_passes_and_is_assembled_with_real_timestamps(self):
        meta = good()
        self.assertEqual([], metadata.validate(meta, DURATIONS, is_short=False))
        result = metadata.assemble(meta, DURATIONS, is_short=False)
        self.assertEqual(["0:00", "0:23", "0:42"], [c["label"] for c in result["chapters"]])
        self.assertIn("0:23 Missing Names", result["description"])
        self.assertTrue(result["description"].endswith("#darkhistory #unsolved #mystery"))
        self.assertEqual(meta["titles"][0], result["title"])

    def test_rule_breaks_are_reported(self):
        meta = good(titles=["X" * 120, "ALL CAPS TITLE THAT SHOUTS", "ALL CAPS TITLE THAT SHOUTS"],
                    description="Too short and no question.",
                    tags=["a"] * 3,
                    chapters=[{"part": 2, "title": "Late start"}])
        errors = " ".join(metadata.validate(meta, DURATIONS, is_short=False))
        for expected in ("karakteri aşıyor", "BÜYÜK HARF", "farklı olmalı", "soruyla", "etiket gerekli",
                         "En az 3 bölüm", "1. part'ta başlamalı"):
            self.assertIn(expected, errors)

    def test_chapters_must_be_at_least_ten_seconds(self):
        meta = good(chapters=[{"part": 1, "title": "A"}, {"part": 2, "title": "B"}, {"part": 3, "title": "C"}])
        errors = metadata.validate(meta, [11.0, 4.0, 12.0], is_short=False)
        self.assertTrue(any("en az 10 sn" in e and "B" in e for e in errors), errors)

    def test_tags_are_deduplicated_and_length_capped(self):
        meta = good(tags=["Dark History", "dark history", "#Mystery"] + [f"long tag number {i:02d}" for i in range(28)])
        self.assertEqual("dark history", meta["tags"][0])
        self.assertEqual("mystery", meta["tags"][1])
        self.assertTrue(any("toplamı" in e for e in metadata.validate(meta, DURATIONS, False)))

    def test_shorts_get_shorts_tag_and_no_chapters(self):
        meta = good(chapters=[])
        self.assertEqual([], metadata.validate(meta, [], is_short=True))
        result = metadata.assemble(meta, [], is_short=True)
        self.assertTrue(all(t.endswith("#shorts") for t in result["titles"]))
        self.assertEqual("#shorts", result["hashtags"][0])
        self.assertEqual([], result["chapters"])
        self.assertTrue(all(len(t) <= metadata.TITLE_MAX for t in result["titles"]))

    def test_long_videos_get_hour_timestamps(self):
        self.assertEqual("1:02:05", metadata.timestamp(3725))
        self.assertEqual("9:07", metadata.timestamp(547.9))


def import_main():
    # main.py'yi .env okumadan ve ağ paketleri kurulu olmasa da yükle
    with patch.dict(sys.modules, {"dotenv": MagicMock(), "requests": MagicMock()}):
        sys.modules.pop("main", None)
        return importlib.import_module("main")


class EndpointLoopTest(unittest.TestCase):
    def test_rule_errors_are_fed_back_until_valid(self):
        main = import_main()
        bad = json.dumps({**good(), "description": "No question at the end."})
        ok = json.dumps(good())
        prompts = []

        def fake_ask(prompt, usage, allow_paid):
            prompts.append(prompt)
            return bad if len(prompts) == 1 else ok

        request = main.MetadataRequest(topic="Test", parts=[
            main.MetadataPart(text=f"Part {i}.", audio=f"p{i}.wav") for i in range(1, 7)])
        with patch.object(main, "ask", side_effect=fake_ask), \
                patch.object(main, "probe_duration", side_effect=DURATIONS):
            result = main.generate_metadata(request)
        self.assertTrue(result["valid"])
        self.assertEqual(2, result["attempts"])
        self.assertIn("soruyla", prompts[1])  # ilk denemenin hatası ikinci prompt'ta

    def test_long_video_without_audio_is_rejected(self):
        main = import_main()
        request = main.MetadataRequest(topic="T", parts=[main.MetadataPart(text="a")])
        with self.assertRaises(main.HTTPException) as ctx:
            main.generate_metadata(request)
        self.assertEqual(422, ctx.exception.status_code)


if __name__ == "__main__":
    unittest.main()
