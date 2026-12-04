import unittest
from unittest.mock import patch

import dialogue
from test_script import main

TAGS = ["ELIAS", "MIRA_VALE"]
NARRATION = ("The lighthouse had been dark for three nights when the ferry finally came. "
             "Nobody on the island would say why the keeper stopped answering the radio. "
             "The stairs were wet, although it had not rained in a week. ") * 4


def episode(*lines: str, ending: str = "Who else had a key?") -> str:
    return NARRATION + " ".join(lines) + " " + ending


LINES = ['[ELIAS]: "You shouldn\'t have come back here."', '[MIRA_VALE]: "I never left."',
         '[ELIAS]: "The light went out last night."', '[MIRA_VALE]: "Then who lit it?"']


class SegmentTest(unittest.TestCase):
    def test_segments_follow_quotes_not_lines(self):
        text = 'The door opened. [ELIAS]: "Go home. It\'s late." She stayed. [MIRA_VALE]: "No."'
        self.assertEqual([(None, "The door opened."), ("ELIAS", "Go home. It's late."), (None, "She stayed."),
                          ("MIRA_VALE", "No.")], dialogue.segments(text))
        self.assertEqual('The door opened. "Go home. It\'s late." She stayed. "No."', dialogue.plain(text))

    def test_units_keep_each_speech_whole(self):
        text = 'One. Two. [ELIAS]: "Go home. It\'s late." Three.'
        self.assertEqual(["One.", "Two.", '[ELIAS]: "Go home. It\'s late."', "Three."],
                         dialogue.units(text, main.split_sentences))


class ValidateTest(unittest.TestCase):
    def test_good_episode_passes(self):
        self.assertEqual([], dialogue.validate(episode(*LINES), TAGS, "LONG"))

    def test_unknown_tag_broken_brackets_too_few_and_too_much_dialogue(self):
        errors = dialogue.validate(episode('[TOM]: "Hello."', "[Pause]"), TAGS, "LONG")
        self.assertTrue(any("TOM" in e for e in errors), errors)
        self.assertTrue(any("[Pause]" in e for e in errors), errors)
        self.assertTrue(any("en az 4" in e for e in errors), errors)
        chatty = " ".join(f'[ELIAS]: "{"word " * 30}"' for _ in range(6)) + " Why?"
        self.assertTrue(any("en fazla %35" in e for e in dialogue.validate(chatty, TAGS, "LONG")))
        # Short'ta tek replik yeter; tırnaksız etiket bozuk biçimdir
        self.assertEqual([], dialogue.validate(episode(LINES[0]), TAGS, "SHORT"))
        self.assertTrue(dialogue.validate(episode("[ELIAS]: You shouldn't."), TAGS, "SHORT"))


    def test_series_can_raise_the_dialogue_share(self):
        # %50 konuşma: varsayılanda reddedilir, %60 sınırlı dizide geçer
        half = episode(*LINES) + " " + " ".join(f'[ELIAS]: "{"word " * 20}"' for _ in range(4))
        self.assertTrue(any("en fazla %35" in e for e in dialogue.validate(half, TAGS, "LONG")))
        self.assertEqual([], dialogue.validate(half, TAGS, "LONG", dialogue.max_share(60)))
        # Aralık dışı ya da boş değer varsayılana düşer
        self.assertEqual(dialogue.MAX_DIALOGUE_SHARE, dialogue.max_share(None))
        self.assertEqual(dialogue.MAX_DIALOGUE_SHARE, dialogue.max_share(95))


class ScriptPipelineTest(unittest.TestCase):
    SERIES = main.SeriesInfo(name="The Lighthouse", premise="An island that forgets.", episode=3, characters=[
        main.SeriesCharacterInfo(tag="ELIAS", name="Elias", personality="old, tired, curt"),
        main.SeriesCharacterInfo(tag="MIRA_VALE", name="Mira", personality=None)])

    def test_prompt_carries_series_and_allows_only_speech_brackets(self):
        prompt = main.script_prompt(main.ScriptRequest(topic="The dark light", series=self.SERIES))
        self.assertIn("'The Lighthouse' adlı kurgu dizisinin 3. bölümü", prompt)
        self.assertIn("[ELIAS] Elias: old, tired, curt", prompt)
        self.assertIn(main.SERIES_BRACKETS_RULE, prompt)
        self.assertNotIn(main.NO_BRACKETS_RULE, prompt)
        plain = main.script_prompt(main.ScriptRequest(topic="Dyatlov"))
        self.assertIn(main.NO_BRACKETS_RULE, plain)
        self.assertNotIn("DİZİ BÖLÜMÜ", plain)

    def test_prompt_states_the_series_dialogue_share(self):
        default = main.script_prompt(main.ScriptRequest(topic="x", series=self.SERIES))
        self.assertIn("en fazla %35'i", default)
        chatty = self.SERIES.model_copy(update={"dialogueShare": 65})
        self.assertIn("en fazla %65'i", main.script_prompt(main.ScriptRequest(topic="x", series=chatty)))

    def test_validation_adds_dialogue_rules_only_for_series(self):
        script = episode()
        self.assertFalse(any("replik" in e for e in main.validate_script(script, check_min_length=False)))
        errors = main.validate_script(script, check_min_length=False, series_tags=self.SERIES.tags())
        self.assertTrue(any("en az 4" in e for e in errors), errors)

    def test_split_never_cuts_a_speech(self):
        long_speech = '[ELIAS]: "' + " ".join(["The light is out."] * 10) + '"'
        script = " ".join(["Narration goes on here."] * 60) + " " + long_speech + " " + " ".join(["More."] * 5)
        parts = main.auto_split(script, target=200)
        self.assertEqual(1, sum(long_speech in p for p in parts))

    def test_tts_never_reads_the_tag_aloud(self):
        spoken = []

        class Engine:
            def synth(self, text, speaker, target):
                spoken.append(text)
                target.write_bytes(b"RIFF")

        from pathlib import Path
        from tempfile import TemporaryDirectory
        with TemporaryDirectory() as d, patch.object(main.voice_engines, "get", return_value=Engine()):
            voice = Path(d) / "v.wav"
            voice.write_bytes(b"x")
            main.generate_tts(main.TtsRequest(text='Dark. [ELIAS]: "Go home."', outputDir=d, index=1,
                                              speakerWav=str(voice)))
        self.assertEqual(['Dark. "Go home."'], spoken)


class MultiVoiceTtsTest(unittest.TestCase):
    """Anlatım kanal sesiyle, her replik karakterin onaylı sesiyle; parçalar birleştirilir."""

    def run_tts(self, text, voices, pauses=(), pause_seconds=0.0):
        import numpy as np
        import soundfile as sf
        from pathlib import Path
        from tempfile import TemporaryDirectory
        spoken = []

        class Engine:
            def synth(self, chunk, speaker, target):
                spoken.append((chunk, Path(speaker).name))
                sf.write(str(target), np.zeros(2400, dtype=np.float32), 24000)   # 0,1 sn

        with TemporaryDirectory() as d, patch.object(main.voice_engines, "get", return_value=Engine()):
            narrator = Path(d) / "narrator.wav"
            narrator.write_bytes(b"x")
            files = {}
            for tag in voices:
                files[tag] = Path(d) / f"{tag.lower()}.wav"
                files[tag].write_bytes(b"x")
            result = main.generate_tts(main.TtsRequest(text=text, outputDir=d, index=1, speakerWav=str(narrator),
                                                       voices={t: str(p) for t, p in files.items()},
                                                       pauses=list(pauses), pauseSeconds=pause_seconds))
            duration = sf.info(result["file"]).duration
        return spoken, result, duration

    def test_each_speech_uses_its_characters_voice(self):
        text = 'The door opened. [ELIAS]: "Go home. It\'s late." She stayed. [MIRA_VALE]: "No."'
        spoken, result, duration = self.run_tts(text, ["ELIAS", "MIRA_VALE"])
        self.assertEqual([("The door opened.", "narrator.wav"), ("Go home. It's late.", "elias.wav"),
                          ("She stayed.", "narrator.wav"), ("No.", "mira_vale.wav")], spoken)
        self.assertEqual(["ELIAS", "MIRA_VALE"], result["characters"])
        self.assertAlmostEqual(4 * 0.1 + 3 * main.TURN_GAP_SECONDS, duration, places=2)

    def test_pause_after_a_speech_still_works(self):
        text = 'Dark. [ELIAS]: "Go home." Then silence.'
        spoken, result, _ = self.run_tts(text, ["ELIAS"], pauses=[2], pause_seconds=1.0)
        self.assertEqual(["narrator.wav", "elias.wav", "narrator.wav"], [s for _, s in spoken])
        self.assertEqual(1, len(result["cueTimes"]))

    def test_missing_voice_or_pause_inside_speech_stops_before_speaking(self):
        with self.assertRaises(main.HTTPException) as missing:
            self.run_tts('Dark. [TOM]: "Hi."', ["ELIAS"])
        self.assertIn("TOM", missing.exception.detail)
        with self.assertRaises(main.HTTPException) as cut:
            self.run_tts('Dark. [ELIAS]: "Go home. It\'s late." End.', ["ELIAS"], pauses=[2], pause_seconds=1.0)
        self.assertIn("ortasında", cut.exception.detail)

    def test_without_voices_the_narrator_reads_everything(self):
        spoken, result, _ = self.run_tts('Dark. [ELIAS]: "Go home."', [])
        self.assertEqual([('Dark. "Go home."', "narrator.wav")], spoken)
        self.assertEqual([], result["characters"])

    def test_cue_planner_rejects_a_moment_inside_a_speech(self):
        import cues
        parts = ['One. Two. [ELIAS]: "Go home. It\'s late." Three. Four.']
        # Bölücü kapanış tırnağından sonra bölmez: 'It's late." Three.' tek cümle (5 cümle)
        self.assertEqual([False, False, True, False, False], cues.inside_quotes(parts[0]))
        errors = cues.validate([{"sentence": 3, "sound": "impact"}], parts, ["impact"], short=True)
        self.assertTrue(any("konuşmanın" in e for e in errors), errors)


if __name__ == "__main__":
    unittest.main()
