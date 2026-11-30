import unittest
from tempfile import TemporaryDirectory
from unittest.mock import patch

import metadata
import thumbnail
from test_script import main, short_script

# main'in kullandığı sınıfı al: diğer testler main'i yeniden yükleyince modülün ikinci kopyası oluşabiliyor
ChannelProfile, DEFAULTS, resolve = main.ChannelProfile, main.PROFILE_DEFAULTS, main.resolve_profile

# Curiosity'den farklı bir konsept: aydınlık, merak odaklı, soruyla bitmek zorunda değil
OTHER = ChannelProfile(name="Tiny Wonders", description="bright science facts for curious kids and parents",
                       tone="- Ton: neşeli, hızlı, şaşırtıcı.", review="- Bilgi doğru ve heyecanlı mı?",
                       visualRules="- Renkli, aydınlık sahneler.", visualStyle="bright pastel 3D render",
                       thumbnailStyle="a colorful cartoon scene with one big smiling object", questionEnding=False)


class ProfileTest(unittest.TestCase):
    def test_blank_fields_fall_back_to_curiosity_defaults(self):
        resolved = resolve(ChannelProfile(name="  ", tone="custom"))
        self.assertEqual(DEFAULTS["name"], resolved.name)
        self.assertEqual("custom", resolved.tone)
        self.assertTrue(resolved.questionEnding)
        self.assertEqual(DEFAULTS, main.profile_defaults())

    def test_script_prompt_uses_the_channel_and_its_closing_rule(self):
        default = main.script_prompt(main.ScriptRequest(topic="t"))
        self.assertIn("Curiosity of Things", default)
        self.assertIn("Gerilim baştan sona TIRMANIR", default)
        self.assertIn("soru işaretiyle (?) bitmek ZORUNDA", default)
        other = main.script_prompt(main.ScriptRequest(topic="t", format="SHORT", channel=OTHER))
        self.assertIn("Tiny Wonders", other)
        self.assertIn("neşeli, hızlı", other)
        self.assertNotIn("Curiosity", other)
        self.assertNotIn("ZORUNDA", other)
        self.assertNotIn("Son soru", other)
        # Herkes için sabit kurallar kalır
        self.assertIn("250 karakteri geçmesin", other)
        self.assertIn("markdown işareti", other)

    def test_question_ending_is_only_enforced_when_the_channel_wants_it(self):
        plain = short_script().replace("and why does it know your name?", "and it knows your name.")
        self.assertTrue(any("soru" in e for e in main.validate_script(plain, is_short=True)))
        self.assertEqual([], main.validate_script(plain, is_short=True, question_ending=False))
        with patch.object(main, "ask", lambda p, u, a: plain):
            result = main.generate_script(main.ScriptRequest(topic="t", format="SHORT", channel=OTHER))
        self.assertTrue(result["valid"], result["errors"])

    def test_review_short_ideas_and_visuals_follow_the_profile(self):
        prompts = []

        def fake_ask(prompt, usage, allow_paid):
            prompts.append(prompt)
            if "approved" in prompt:
                return '{"approved": true, "verdict": "ok", "issues": []}'
            return '[["a"]]'

        with patch.object(main, "ask", fake_ask):
            main.review_script(main.ReviewRequest(topic="t", script="Fine.", channel=OTHER))
            main.generate_image_prompts(main.ImagePromptRequest(topic="t", parts=["x"], channel=OTHER))
        self.assertIn("Bilgi doğru ve heyecanlı mı?", prompts[0])
        self.assertIn("Kapanış güçlü ve akılda kalıcı mı", prompts[0])
        self.assertNotIn("Curiosity", prompts[0])
        self.assertIn("Renkli, aydınlık sahneler", prompts[1])
        self.assertNotIn("İnsan yüzü gösterme", prompts[1])

        ideas = main.SHORT_IDEAS_PROMPT.format(count=3, hook_max=16, topic="t", script="s", name="Tiny Wonders",
                                               description=OTHER.description, ending="")
        self.assertNotIn("unresolved question", ideas)

        sent = []
        with TemporaryDirectory() as d, patch.object(main, "flux_image", lambda p, s: sent.append(p) or (b"x", "jpg")):
            main.generate_image(main.ImageRequest(prompt="a lab", outputDir=d, index=1, channel=OTHER))
            main.generate_image(main.ImageRequest(prompt="a lab", outputDir=d, index=2))
        self.assertEqual("a lab, bright pastel 3D render", sent[0])
        self.assertIn("VHS", sent[1])                       # varsayılan Curiosity stili

    def test_metadata_and_thumbnail_prompts_follow_the_profile(self):
        meta_prompt = metadata.build_prompt("t", ["a"], True, OTHER)
        self.assertIn("Tiny Wonders", meta_prompt)
        self.assertNotIn("open question", meta_prompt)
        self.assertIn("open question", metadata.build_prompt("t", ["a"], True))
        thumb_prompt = thumbnail.build_prompt("t", "Title", ["a"], False, OTHER)
        self.assertIn("a colorful cartoon scene with one big smiling object", thumb_prompt)
        self.assertNotIn("Curiosity", thumb_prompt)


if __name__ == "__main__":
    unittest.main()
