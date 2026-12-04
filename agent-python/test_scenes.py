"""Dizi sahne planı: her replik ayrı sahne, görselinde konuşan karakter (scenes.py, /agent/scenes)."""
import json
import unittest
from unittest.mock import patch

import dialogue
import main
import scenes

TEXT = ('Rain hammered the window. The coffee had gone cold an hour ago. Adam did not look up. '
        '[ADAM]: "Then go. I don\'t care anymore." Clara stood very still. [CLARA]: "Okay." '
        'The door closed softly behind her. He counted to ten. Then he ran.')
CAST = [main.SeriesCharacterInfo(tag="ADAM", name="Adam"), main.SeriesCharacterInfo(tag="CLARA", name="Clara")]


class SplitTest(unittest.TestCase):
    def test_each_line_is_its_own_scene_and_words_match_what_is_spoken(self):
        result = scenes.split_scenes(TEXT, "SHORT", main.split_sentences)
        # Kurgu sahne başlarını kelime sırasıyla bulur: kelimeler söylenen metinle birebir aynı
        self.assertEqual(dialogue.plain(TEXT).split(), [w for s in result for w in s.text.split()])
        speech = [s for s in result if s.speaker]
        self.assertEqual([("ADAM", '"Then go. I don\'t care anymore."'), ("CLARA", '"Okay."')],
                         [(s.speaker, s.text) for s in speech])
        narration = [s for s in result if not s.speaker]
        self.assertTrue(all(len(s.text.split()) <= scenes.NARRATION_MAX["SHORT"] for s in narration))

    def test_long_episode_uses_longer_narration_scenes(self):
        long_text = " ".join(["The road was empty and the rain kept falling on the glass."] * 12)
        self.assertLess(len(scenes.split_scenes(long_text, "LONG", main.split_sentences)),
                        len(scenes.split_scenes(long_text, "SHORT", main.split_sentences)))


class ConversationTest(unittest.TestCase):
    def test_each_speaker_gets_own_scene_and_long_lines_are_split(self):
        text = ('[ADAM]: "Then go." [CLARA]: "Okay." Rain. '
                '[ADAM]: "' + " ".join(["I was wrong about everything."] * 6) + '"')
        result = scenes.split_scenes(text, "SHORT", main.split_sentences)
        self.assertEqual(dialogue.plain(text).split(), [w for s in result for w in s.text.split()])
        # Veo sesi duymaz: iki kişi tek klipte konuşursa ağızlar karışır, her replik ayrı sahne
        self.assertEqual(['"Then go."', '"Okay."', "Rain."], [s.text for s in result[:3]])
        self.assertEqual([["ADAM"], ["CLARA"]], [s.speakers for s in result[:2]])
        long_line = result[3:]
        self.assertGreater(len(long_line), 1)                     # 30 kelime: 8 sn'ye sığmaz, bölünür
        self.assertTrue(all(len(s.text.split()) <= scenes.SPEECH_MAX_WORDS for s in long_line))
        self.assertTrue(long_line[0].text.startswith('"') and long_line[-1].text.endswith('"'))
        self.assertTrue(all(s.speakers == ["ADAM"] for s in long_line))

    def test_same_speakers_short_pieces_stay_together(self):
        text = '[A]: "One." [A]: "Two." [B]: "Three."'
        result = scenes.split_scenes(text, "SHORT", main.split_sentences)
        self.assertEqual([("A", '"One." "Two."'), ("B", '"Three."')], [(s.speaker, s.text) for s in result])


class MotionTest(unittest.TestCase):
    PLAN = [scenes.Scene("Rain fell.", None), scenes.Scene('"Go."', "ADAM"),
            scenes.Scene("The car left.", None)]
    PROMPTS = ["rain streaks down a dark window at night", "over the shoulder of [CLARA], facing [ADAM] in the kitchen",
               "a silver car drives away into the rain"]

    def test_speech_is_always_video_and_chosen_ambient_scenes_move(self):
        self.assertEqual([None, "speech", "ambient"], [scenes.motion(s, i, [3]) for i, s in enumerate(self.PLAN, 1)])
        self.assertEqual([], scenes.validate(self.PROMPTS, self.PLAN, ["ADAM", "CLARA"], [3]))

    def test_speaker_must_be_in_frame(self):
        prompts = [self.PROMPTS[0], "[CLARA] stands alone in the kitchen", self.PROMPTS[2]]
        errors = scenes.validate(prompts, self.PLAN, ["ADAM", "CLARA"])
        self.assertTrue(any("[ADAM] konuşuyor" in e for e in errors), errors)

    def test_ambient_rules(self):
        errors = scenes.validate(self.PROMPTS, self.PLAN, ["ADAM", "CLARA"], [2])
        self.assertTrue(any("konuşma sahnesi" in e for e in errors), errors)
        tagged = [self.PROMPTS[0], self.PROMPTS[1], "[ADAM] watches the car leave"]
        errors = scenes.validate(tagged, self.PLAN, ["ADAM", "CLARA"], [3])
        self.assertTrue(any("karakter etiketi olmasın" in e for e in errors), errors)
        errors = scenes.validate(self.PROMPTS, self.PLAN, ["ADAM", "CLARA"], [1, 3, 9])
        self.assertTrue(any("geçerli bir sahne" in e for e in errors), errors)
        many = [scenes.Scene(f"Line {i}.", None) for i in range(5)]
        errors = scenes.validate(["a quiet empty street at night"] * 5, many, [], [1, 2, 3, 4], "SHORT")
        self.assertTrue(any("En fazla 3" in e for e in errors), errors)


class ValidateTest(unittest.TestCase):
    PLAN = [scenes.Scene("Rain fell.", None), scenes.Scene('"Then go."', "ADAM")]

    def test_speaker_must_be_in_the_line_scene(self):
        errors = scenes.validate(["Rain on a dark window at night", "[CLARA] looks at him in silence"],
                                 self.PLAN, ["ADAM", "CLARA"])
        self.assertTrue(any("[ADAM] konuşuyor" in e for e in errors), errors)
        self.assertEqual([], scenes.validate(["Rain on a dark window at night",
                                              "close-up of [ADAM], jaw tight, [CLARA] blurred behind him"],
                                             self.PLAN, ["ADAM", "CLARA"]))

    def test_unknown_tag_and_wrong_count(self):
        errors = scenes.validate(["[TOM] waits by the window", "close-up of [ADAM] shouting"],
                                 self.PLAN, ["ADAM", "CLARA"])
        self.assertTrue(any("[TOM]" in e for e in errors), errors)
        self.assertIn("Tam 2 sahne", scenes.validate(["only one prompt here"], self.PLAN, ["ADAM"])[0])


class EndpointTest(unittest.TestCase):
    def test_plan_is_retried_until_the_speaker_is_on_screen(self):
        split = scenes.split_scenes(TEXT, "SHORT", main.split_sentences)
        answers = []

        def fake_ask(prompt, usage, allow_paid):
            answers.append(prompt)
            if len(answers) == 1:   # ilk cevap konuşanları unutur
                return json.dumps({"prompts": ["a wide shot of a rainy street at night"] * len(split)})
            return json.dumps({"prompts": [f"close-up of [{s.speaker}] speaking in the kitchen" if s.speaker
                                           else "a rainy kitchen window at night, cold coffee" for s in split]})

        with patch.object(main, "ask", fake_ask):
            result = main.plan_scenes(main.ScenesRequest(topic="Episode 1", parts=[TEXT], format="SHORT",
                                                         characters=CAST))
        self.assertEqual(2, len(answers))
        self.assertIn("[ADAM] konuşuyor", answers[1])          # hata modele geri beslendi
        self.assertIn("KONUŞAN [ADAM] Adam", answers[0])       # model kimin konuştuğunu görür
        beats = result["beats"][0]
        self.assertEqual([s.text for s in split], [b["text"] for b in beats])
        self.assertEqual(2, result["speechScenes"])
        self.assertTrue(all(b["source"] == "ai" and b["prompt"] for b in beats))
        self.assertEqual(["speech" if s.speaker else None for s in split], [b["motion"] for b in beats])
        self.assertEqual([s.speaker for s in split], [b["speaker"] for b in beats])   # Spring Veo'ya sadece bunu verir


if __name__ == "__main__":
    unittest.main()
