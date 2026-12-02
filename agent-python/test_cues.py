"""Gerilim anları: model planı kod kurallarıyla doğrulanır, seslendirmeye duraklama eklenir,
kurgu sesi o boşluğa koyar."""
import json
import shutil
import subprocess
import unittest
import wave
from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
from unittest.mock import patch

import cues
import render
from test_script import main

HAS_FFMPEG = bool(shutil.which("ffmpeg") and shutil.which("ffprobe"))
PROFILE = SimpleNamespace(name="Curiosity", description="dark history")


def words(n: int, end: str = ".") -> str:
    return " ".join(["word"] * (n - 1)) + " last" + end


def fake_wav(path: Path, seconds: float, rate: int = 24000) -> None:
    with wave.open(str(path), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(rate)
        w.writeframes(b"\x10\x00" * int(seconds * rate))


def seconds_of(path: Path) -> float:
    with wave.open(str(path), "rb") as w:
        return w.getnframes() / w.getframerate()


class LibraryTest(unittest.TestCase):
    def test_kinds_come_from_file_names(self):
        with TemporaryDirectory() as d:
            for name in ("impact-01.mp3", "impact-02.mp3", "knock-01.mp3", "notes.txt"):
                (Path(d) / name).write_bytes(b"x")
            sounds = cues.library_sounds(Path(d))
            self.assertEqual(["impact", "knock"], sorted(sounds))
            self.assertEqual(2, len(sounds["impact"]))
            self.assertEqual("impact-02.mp3", cues.pick_sound("impact", sounds, seed=1).name)
            self.assertIsNone(cues.pick_sound("riser", sounds, seed=0))
        self.assertEqual({}, cues.library_sounds(None))


class ValidateTest(unittest.TestCase):
    # 3 bölüm, her biri 10 cümle x 30 kelime = 900 kelime -> en fazla 2 an (900 // 375)
    PARTS = [" ".join(words(30) for _ in range(10)) for _ in range(3)]
    KINDS = ["impact", "knock"]

    def test_good_plan_passes_and_maps_to_part_sentences(self):
        plan = [{"sentence": 5, "sound": "impact"}, {"sentence": 25, "sound": "knock"}]
        self.assertEqual([], cues.validate(plan, self.PARTS, self.KINDS, short=False))
        _, index = cues.build_prompt("T", self.PARTS, self.KINDS, False, PROFILE)
        grouped = cues.group_by_part(plan, index, 3)
        self.assertEqual([[{"sentence": 5, "sound": "impact"}], [], [{"sentence": 5, "sound": "knock"}]], grouped)

    def test_rules_are_enforced_by_code(self):
        errors = " ".join(cues.validate([
            {"sentence": 1, "sound": "impact"},      # ilk cümle
            {"sentence": 30, "sound": "impact"},     # son cümle (kapanış sorusu)
            {"sentence": 12, "sound": "scream"},     # kütüphanede yok
        ], self.PARTS, self.KINDS, short=False))
        for expected in ("En fazla 2 an", "Cümle 1: ilk ve son", "Cümle 30: ilk ve son", "'scream' ses türü yok"):
            self.assertIn(expected, errors)

    def test_cues_must_be_spaced_apart(self):
        errors = cues.validate([{"sentence": 5, "sound": "impact"}, {"sentence": 7, "sound": "knock"}],
                               self.PARTS, self.KINDS, short=False)
        self.assertTrue(any("arası 60 kelime" in e for e in errors), errors)

    def test_short_gets_at_most_one_cue_and_no_pause_in_prompt(self):
        part = [" ".join(words(8) for _ in range(6))]
        self.assertEqual([], cues.validate([{"sentence": 3, "sound": "impact"}], part, self.KINDS, short=True))
        errors = cues.validate([{"sentence": 2, "sound": "impact"}, {"sentence": 4, "sound": "knock"}],
                               part, self.KINDS, short=True)
        self.assertIn("En fazla 1 an", " ".join(errors))
        prompt, _ = cues.build_prompt("T", part, self.KINDS, True, PROFILE)
        self.assertIn("duraklama olmadan", prompt)
        self.assertNotIn('"riser"', prompt)                 # kütüphanede olmayan tür modele gösterilmez


class PauseTest(unittest.TestCase):
    def test_silence_is_inserted_after_chosen_sentences(self):
        spoken = []

        def synth(text, target):
            spoken.append(text)
            fake_wav(Path(target), 1.0 + 0.5 * len(spoken))     # 1.5 sn, 2.0 sn, 2.5 sn

        with TemporaryDirectory() as d:
            out = Path(d) / "part-01.wav"
            times = cues.synthesize_with_pauses("One. Two. Three. Four.", [1, 3], 1.6, synth, out, Path(d) / "w")
            self.assertEqual(["One.", "Two. Three.", "Four."], spoken)
            self.assertEqual([1.5, 1.5 + 1.6 + 2.0], times)
            self.assertAlmostEqual(1.5 + 2.0 + 2.5 + 2 * 1.6, seconds_of(out), places=3)

    def test_tts_endpoint_returns_cue_times(self):
        engine = SimpleNamespace(synth=lambda text, speaker, target: fake_wav(Path(target), 1.0))
        with TemporaryDirectory() as d, patch.object(main.voice_engines, "get", return_value=engine):
            speaker = Path(d) / "voice.wav"
            fake_wav(speaker, 1.0)
            result = main.generate_tts(main.TtsRequest(text="A. B.", outputDir=d, index=1, speakerWav=str(speaker),
                                                       pauses=[1], pauseSeconds=1.6))
            self.assertEqual([1.0], result["cueTimes"])
            self.assertAlmostEqual(3.6, seconds_of(Path(result["file"])), places=3)
            plain = main.generate_tts(main.TtsRequest(text="A. B.", outputDir=d, index=2, speakerWav=str(speaker)))
            self.assertEqual([], plain["cueTimes"])


class EndpointTest(unittest.TestCase):
    PARTS = [" ".join(words(30) for _ in range(10)), " ".join(words(30) for _ in range(10))]

    def test_plan_is_retried_until_rules_pass(self):
        answers = iter([json.dumps({"cues": [{"sentence": 1, "sound": "impact"}]}),
                        json.dumps({"cues": [{"sentence": 14, "sound": "impact"}]})])
        prompts = []

        def fake_ask(prompt, usage, allow_paid):
            prompts.append(prompt)
            return next(answers)

        with TemporaryDirectory() as d, patch.object(main, "ask", fake_ask):
            (Path(d) / "impact-01.mp3").write_bytes(b"x")
            result = main.plan_cues(main.CuesRequest(topic="T", parts=self.PARTS, sfxDir=d))
        self.assertEqual([[], [{"sentence": 4, "sound": "impact"}]], result["cues"])
        self.assertEqual(cues.PAUSE_SECONDS, result["pauseSeconds"])
        self.assertIn("ilk ve son cümleye", prompts[1])          # hata geri beslendi

    def test_empty_library_never_calls_the_model(self):
        with TemporaryDirectory() as d, patch.object(main, "ask", side_effect=AssertionError("çağrılmamalı")):
            result = main.plan_cues(main.CuesRequest(topic="T", parts=self.PARTS, sfxDir=d))
        self.assertEqual([[], []], result["cues"])


@unittest.skipUnless(HAS_FFMPEG, "ffmpeg yok")
class RenderCueTest(unittest.TestCase):
    def ffmpeg(self, *args):
        subprocess.run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", *map(str, args)], check=True)

    def test_sound_lands_in_the_pause_and_riser_ends_where_pause_starts(self):
        with TemporaryDirectory() as d:
            lib = Path(d) / "sfx"; lib.mkdir()
            self.ffmpeg("-f", "lavfi", "-i", "anoisesrc=d=3:c=pink:a=0.5", lib / "impact-01.wav")
            self.ffmpeg("-f", "lavfi", "-i", "anoisesrc=d=2:c=pink:a=0.5", lib / "riser-01.wav")
            parts = [{"cues": [{"time": 2.0, "sound": "impact", "pause": 1.6}]},
                     {"cues": [{"time": 3.0, "sound": "riser", "pause": 1.6}, {"time": 4.0, "sound": "scream"}]}]
            events = render.plan_cues(parts, [5.0, 6.0], lib, seed=0)
            self.assertEqual(2, len(events))                        # bilinmeyen tür atlanır
            self.assertEqual((2.0, lib / "impact-01.wav", render.ACCENT_DB, 1.6), events[0])
            start, path, level, fade = events[1]
            self.assertAlmostEqual(5.0 + 3.0 - 2.0, start, places=2)   # bölüm 2'de, duraklamada biter
            self.assertEqual((render.RISER_DB, None), (level, fade))

    def test_render_mixes_cue_and_keeps_length(self):
        with TemporaryDirectory() as d:
            root = Path(d)
            lib = root / "sfx"; lib.mkdir()
            self.ffmpeg("-f", "lavfi", "-i", "anoisesrc=d=3:c=pink:a=0.9", lib / "impact-01.wav")
            img, wav = root / "p.png", root / "p.wav"
            self.ffmpeg("-f", "lavfi", "-i", "color=c=gray:s=640x360", "-frames:v", 1, img)
            self.ffmpeg("-f", "lavfi", "-i", "sine=frequency=220:duration=4", "-ar", 24000, wav)
            part = {"audio": str(wav), "images": [str(img)], "cues": [{"time": 1.5, "sound": "impact", "pause": 1.6}]}
            result = render.render_video([part], root / "v.mp4", root / "w", 640, 360, cue_dir=lib)
            self.assertEqual(1, result["cues"])
            self.assertEqual(0, result["sfx"])
            self.assertAlmostEqual(4.0 + render.CLOSE_FADE, result["durationSeconds"], delta=0.05)


if __name__ == "__main__":
    unittest.main()
