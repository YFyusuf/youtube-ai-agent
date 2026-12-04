import importlib
import sys
import unittest
from tempfile import TemporaryDirectory
from unittest.mock import MagicMock, patch


def import_main():
    # main.py'yi .env okumadan ve ağ paketleri kurulu olmasa da yükle
    with patch.dict(sys.modules, {"dotenv": MagicMock(), "requests": MagicMock()}):
        sys.modules.pop("main", None)
        return importlib.import_module("main")


main = import_main()

STARTS = ["Nobody", "The", "Every", "Some", "In", "When", "Its", "A", "Even", "Those", "What", "Then"]


def short_script(sentences: int = 12, hook: str = "Nobody has ever explained the knocking under room thirteen.") -> str:
    # Her cümle farklı kelimeyle başlar, ~11 kelime; son cümle soru
    body = [f"{STARTS[i % len(STARTS)]} night the hallway grew colder and the silence felt heavier somehow."
            for i in range(1, sentences - 1)]
    return " ".join([hook, *body, "So who is still knocking, and why does it know your name?"])


class ShortScriptRulesTest(unittest.TestCase):
    def test_valid_short_passes_without_long_word_minimum(self):
        script = short_script()
        self.assertTrue(main.SHORT_MIN_WORDS <= len(script.split()) <= main.SHORT_MAX_WORDS, len(script.split()))
        self.assertEqual([], main.validate_script(script, is_short=True))
        # Aynı metin uzun video için yetersiz
        self.assertTrue(any("en az" in e for e in main.validate_script(script)))

    def test_short_length_and_hook_are_enforced(self):
        too_long = short_script(sentences=20)
        self.assertTrue(any("Short senaryosu" in e for e in main.validate_script(too_long, is_short=True)))
        slow = short_script(hook="In nineteen fifty-nine a quiet family moved into a small old house at the very end of a long road.")
        self.assertTrue(any("kanca" in e for e in main.validate_script(slow, is_short=True)))
        # Tarihle açılış her formatta yavaş giriş sayılır
        self.assertTrue(any("Yavaş giriş" in e for e in main.validate_script(slow, check_min_length=False)))

    def test_call_to_action_ending_is_banned(self):
        script = short_script().replace("So who", "Follow for more. So who")
        self.assertTrue(any("follow for more" in e for e in main.validate_script(script, is_short=True)))


class ShortEndpointsTest(unittest.TestCase):
    def test_short_prompt_uses_short_rules(self):
        prompts = []

        def fake_ask(prompt, usage, allow_paid):
            prompts.append(prompt)
            return short_script()

        with patch.object(main, "ask", fake_ask):
            result = main.generate_script(main.ScriptRequest(topic="Room 13", format="SHORT"))
        self.assertTrue(result["valid"], result["errors"])
        self.assertIn("110-170 kelime", prompts[0])
        self.assertNotIn(main.LONG_TARGET_WORDS, prompts[0])

    def test_split_makes_two_minute_sections_and_short_is_one_section(self):
        # Short (~140 kelime) tek bölüm: bir ses dosyası
        self.assertEqual(1, len(main.split_script(main.SplitRequest(script=short_script(), format="SHORT"))["parts"]))
        # Uzun video: ~280 kelimelik bölümler (≈2 dk ses); 15 dk'lık senaryo ≈ 7-8 bölüm
        long_script = " ".join(short_script() for _ in range(15))
        parts = main.split_script(main.SplitRequest(script=long_script))["parts"]
        words = [len(p.split()) for p in parts]
        self.assertTrue(6 <= len(parts) <= 9, words)
        self.assertTrue(all(260 <= w <= 420 for w in words[:-1]), words)
        # Son bölüm yarım bölümden kısaysa öncekine eklenir; değilse en az yarım bölüm olur
        self.assertTrue(main.PART_TARGET_WORDS // 2 <= words[-1] <= 420, words)

    def test_short_images_are_vertical_and_prompts_ask_for_vertical_framing(self):
        sizes = []

        def fake_flux(prompt, size):
            sizes.append(size)
            return b"jpg", "jpg"

        with TemporaryDirectory() as d, patch.object(main, "flux_image", fake_flux):
            vertical = main.generate_image(main.ImageRequest(prompt="a door", outputDir=d, index=1, format="SHORT"))
            main.generate_image(main.ImageRequest(prompt="a door", outputDir=d, index=2))
            # Bölümün 3. görseli: part-02-03.jpg; tekrar istenince önbellekten gelir
            third = main.generate_image(main.ImageRequest(prompt="a door", outputDir=d, index=2, slot=3))
            again = main.generate_image(main.ImageRequest(prompt="a door", outputDir=d, index=2, slot=3,
                                                          cachedFile=third["file"]))
        self.assertEqual(["portrait_16_9", "landscape_16_9", "landscape_16_9"], sizes)
        self.assertTrue(vertical["file"].endswith("part-01.jpg"), vertical)
        self.assertTrue(third["file"].endswith("part-02-03.jpg"), third)
        self.assertEqual(third["file"], again["file"])

        prompts = []

        def fake_ask(prompt, usage, allow_paid):
            prompts.append(prompt)
            return '[["a"], ["b"]]'

        with patch.object(main, "ask", fake_ask):
            main.generate_image_prompts(main.ImagePromptRequest(topic="t", parts=["x", "y"], format="SHORT"))
            result = main.generate_image_prompts(main.ImagePromptRequest(topic="t", parts=["x", "y"]))
        self.assertIn("DİKEY", prompts[0])
        self.assertNotIn("DİKEY", prompts[1])
        self.assertEqual([["a"], ["b"]], result["prompts"])

    def test_five_prompts_per_section_are_enforced(self):
        answers = iter(['[["a", "b"], ["c", "d"]]', '[["1", "2", "3", "4", "5"], ["6", "7", "8", "9", "10"]]'])
        prompts = []

        def fake_ask(prompt, usage, allow_paid):
            prompts.append(prompt)
            return next(answers)

        with patch.object(main, "ask", fake_ask):
            result = main.generate_image_prompts(main.ImagePromptRequest(topic="t", parts=["x", "y"], perPart=5))
        self.assertEqual(2, len(prompts))           # eksik liste reddedildi, tekrar istendi
        self.assertIn("ekranda sırayla 5 görsel", prompts[0])
        self.assertEqual(["1", "2", "3", "4", "5"], result["prompts"][0])


class LongOpeningTest(unittest.TestCase):
    """Studio: izleyici ilk dakikada gidiyor; uzun videonun ilk ~30 sn'si kodla denetlenir."""
    HOOK = "Every person you have ever met carries a memory that never happened."
    QUESTION = "So which of yours is fake, and how would you ever know?"

    def long_script(self, hook=None, question=True):
        body = short_script(sentences=10).split(". ", 1)[1]   # soruyla biten gövde
        opening = [hook or self.HOOK] + ([self.QUESTION] if question else [])
        return " ".join(opening + [body])

    def test_strong_opening_passes(self):
        self.assertEqual([], main.validate_script(self.long_script(), check_min_length=False))

    def test_opening_must_ask_its_question_early(self):
        errors = main.validate_script(self.long_script(question=False), check_min_length=False)
        self.assertTrue(any(f"İlk {main.OPENING_WORDS} kelimede" in e for e in errors), errors)
        # Short'ta ve dizi bölümünde bu kural yok
        self.assertFalse(any("kelimede" in e for e in main.validate_script(short_script(), is_short=True)))

    def test_long_hook_slow_openers_and_intros_are_caught(self):
        long_hook = ("Every person you have ever met in your whole life carries at least one small memory "
                     "that simply never happened to them at all.")
        self.assertTrue(any("kanca en fazla" in e
                            for e in main.validate_script(self.long_script(hook=long_hook), check_min_length=False)))
        for slow in ("On a cold night in Ohio, a man woke up screaming.",
                     "In the summer of nineteen ninety, everything changed for one family.",
                     "It was a quiet evening when the phone rang."):
            errors = main.validate_script(self.long_script(hook=slow), check_min_length=False)
            self.assertTrue(any("Yavaş giriş" in e for e in errors), (slow, errors))
        intro = main.validate_script(self.long_script(hook="In this video we look at fake memories."),
                                     check_min_length=False)
        self.assertTrue(any("tanıtım" in e for e in intro), intro)
        # "In" ile başlamak tek başına yavaş değil
        fine = main.validate_script(self.long_script(hook="In your head right now sits a memory that never happened."),
                                    check_min_length=False)
        self.assertFalse(any("Yavaş giriş" in e for e in fine), fine)

    def test_long_video_targets_eight_to_ten_minutes(self):
        self.assertIn("1200-1500 kelime", main.script_prompt(main.ScriptRequest(topic="t")))
        # Uzunluk sadece üretimde denetlenir; açılış kuralları geçen gövdeyi çoğalt
        def sized(words):
            body = self.long_script()
            filler = " ".join(f"{STARTS[i % len(STARTS)]} dust settled over the empty field again." for i in range(words // 8))
            return body.replace(self.QUESTION, self.QUESTION + " " + filler, 1)
        too_long = main.validate_script(sized(1800))
        self.assertTrue(any("en fazla 1700" in e and "Dolguyu kes" in e for e in too_long), too_long)
        self.assertFalse(any("kelime;" in e for e in main.validate_script(sized(1300))))
        self.assertTrue(any("en az 1050" in e for e in main.validate_script(sized(600))))

    def test_writer_and_editor_are_told_about_the_opening(self):
        self.assertIn("İlk 80 kelime içinde", main.script_prompt(main.ScriptRequest(topic="t")))
        self.assertIn("AÇILIŞ (en önemli ölçüt", main.REVIEW_PROMPT)


class ScriptQualityTest(unittest.TestCase):
    def test_markdown_title_and_cliches_are_caught(self):
        script = "# The Vault on Norrmalmstorg\n\n" + short_script()
        self.assertTrue(any("markdown" in e for e in main.validate_script(script, is_short=True)))
        bold = short_script().replace("Nobody has ever", "**Nobody** has ever")
        self.assertTrue(any("markdown" in e for e in main.validate_script(bold, is_short=True)))
        cliche = short_script().replace("So who", "Little did they know. So who")
        self.assertTrue(any("little did they know" in e for e in main.validate_script(cliche, is_short=True)))
        # Cümle içindeki tire ve rakamsız metin sorun değil
        self.assertEqual([], main.validate_script(short_script().replace(", and why", " — and why"), is_short=True))

    def test_writer_prompt_carries_editor_rules_and_revision_notes(self):
        plain = main.script_prompt(main.ScriptRequest(topic="t"))
        self.assertIn("Gerilim baştan sona TIRMANIR", plain)
        self.assertNotIn("YENİDEN YAZIM", plain)
        revised = main.script_prompt(main.ScriptRequest(topic="t", previousScript="Old draft text.",
                                                        reviewNotes=["Epilog kesilmeli", "Kapanış soyut"]))
        self.assertIn("YENİDEN YAZIM", revised)
        self.assertIn("- Epilog kesilmeli", revised)
        self.assertIn("Old draft text.", revised)

    def test_failed_attempts_report_which_rule_broke(self):
        answers = iter(["# Title\n" + short_script(), short_script()])
        with patch.object(main, "ask", lambda p, u, a: next(answers)):
            result = main.generate_script(main.ScriptRequest(topic="t", format="SHORT"))
        self.assertTrue(result["valid"])
        self.assertEqual(2, result["attempts"])
        self.assertEqual(1, len(result["attemptErrors"]))
        self.assertTrue(any("markdown" in e for e in result["attemptErrors"][0]))


class FalErrorTextTest(unittest.TestCase):
    def test_status_codes_become_readable_reasons(self):
        import fal

        class Resp:
            def __init__(self, status, body):
                self.status_code, self._body, self.text = status, body, str(body)

            def json(self):
                return self._body

        self.assertIn("FAL_KEY", fal.http_error_text(Resp(401, {"detail": "invalid key credentials"})))
        self.assertIn("403", fal.http_error_text(Resp(403, {"detail": "locked"})))
        self.assertIn("(422): bad size", fal.http_error_text(Resp(422, {"detail": "bad size"})))


def idea(n: int, hook: str | None = None) -> dict:
    return {"title": f"The Knock {n}", "hook": hook or f"Something knocked {n} times inside the wall.",
            "angle": "Ailenin duvardaki vuruşları saydığı an; sayı her gece değişiyor."}


LONG_SOURCE = " ".join(["The family counted the knocks every night in the old house."] * 30)


class ShortIdeasTest(unittest.TestCase):
    def test_rule_errors_are_fed_back_until_three_distinct_ideas(self):
        import json
        bad = json.dumps({"ideas": [idea(1), idea(1), idea(3, hook="In nineteen seventy-four a family "
                                                                   "moved into a house that was far too quiet for anyone")]})
        good = json.dumps({"ideas": [idea(1), idea(2), idea(3)]})
        answers, prompts = iter([bad, good]), []

        def fake_ask(prompt, usage, allow_paid):
            prompts.append(prompt)
            return next(answers)

        with patch.object(main, "ask", fake_ask):
            result = main.short_ideas(main.ShortIdeasRequest(topic="Knocks", script=LONG_SOURCE))
        self.assertEqual(["The Knock 1", "The Knock 2", "The Knock 3"], [i["title"] for i in result["ideas"]])
        self.assertIn("farklı olmalı", prompts[1])
        self.assertIn("kanca", prompts[1])
        self.assertIn(LONG_SOURCE[:50], prompts[0])

    def test_too_short_source_and_endless_rule_breaking_are_readable_errors(self):
        with self.assertRaises(main.HTTPException) as ctx:
            main.short_ideas(main.ShortIdeasRequest(topic="t", script="Too short."))
        self.assertEqual(422, ctx.exception.status_code)
        with patch.object(main, "ask", lambda p, u, a: '{"ideas": []}'), self.assertRaises(main.HTTPException) as ctx:
            main.short_ideas(main.ShortIdeasRequest(topic="t", script=LONG_SOURCE))
        self.assertIn("Tam 3 fikir", ctx.exception.detail)

    def test_derived_short_prompt_carries_source_angle_and_hook(self):
        prompt = main.script_prompt(main.ScriptRequest(topic="The Knock", format="SHORT", sourceScript=LONG_SOURCE,
                                                       angle="Duvardaki vuruşlar", hook="Something knocked."))
        self.assertIn("KAYNAK SENARYO", prompt)
        self.assertIn("Duvardaki vuruşlar", prompt)
        self.assertIn("Something knocked.", prompt)
        self.assertIn("110-170 kelime", prompt)
        self.assertNotIn("KAYNAK SENARYO", main.script_prompt(main.ScriptRequest(topic="x", format="SHORT")))


if __name__ == "__main__":
    unittest.main()
