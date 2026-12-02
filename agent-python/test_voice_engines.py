import os
import time
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch

import numpy as np
import soundfile as sf

import transcribe
import voice_engines as ve


def fake_voice(path: Path, seconds: float, rate: int = 16000) -> None:
    sf.write(str(path), np.zeros(int(seconds * rate), dtype=np.float32), rate)


WORDS = [("What", 0.0, 0.3), ("if?", 0.3, 0.6), ("Not", 1.0, 1.2), ("here.", 1.2, 6.0),
         ("Right", 7.0, 7.3), ("now,", 7.3, 14.8), ("you", 15.0, 15.2), ("are.", 15.2, 16.0)]


class EngineChoiceTest(unittest.TestCase):
    def test_normalize(self):
        self.assertEqual("QWEN", ve.normalize(None))          # boş = varsayılan
        self.assertEqual("QWEN", ve.normalize(""))
        self.assertEqual("XTTS", ve.normalize(" xtts "))
        with self.assertRaises(ValueError):
            ve.normalize("piper")

    def test_only_one_engine_stays_loaded(self):
        made, dropped = [], []

        class Fake:
            def __init__(self, name):
                self.name = name
                made.append(name)

        factories = {"QWEN": lambda: Fake("QWEN"), "XTTS": lambda: Fake("XTTS")}
        with patch.object(ve, "_FACTORIES", factories), patch.object(ve, "_active", None), \
                patch.object(ve.gc, "collect", side_effect=lambda: dropped.append(1)):
            first = ve.get(None)
            self.assertIs(first, ve.get("QWEN"))               # aynı motor yeniden yüklenmez
            ve.get("XTTS")
            self.assertEqual(["QWEN", "XTTS"], made)
            self.assertEqual(1, len(dropped))                  # Qwen atıldı, sonra XTTS yüklendi
            ve.unload()
            self.assertIsNone(ve._active)


class DesignTest(unittest.TestCase):
    def test_design_is_not_a_narration_engine_but_shares_the_single_gpu_slot(self):
        with self.assertRaises(ValueError):
            ve.normalize("DESIGN")                      # seslendirme motoru olarak seçilemez
        made = []

        class Fake:
            def __init__(self, name):
                self.name = name
                made.append(name)

            def design(self, text, instruct, target):
                Path(target).write_text(f"{instruct}|{text}")

        factories = {"QWEN": lambda: Fake("QWEN"), "DESIGN": lambda: Fake("DESIGN")}
        with TemporaryDirectory() as d, patch.object(ve, "_FACTORIES", factories), patch.object(ve, "_active", None):
            ve.get("QWEN")
            ve.design_voice("old man, raspy", Path(d) / "v.wav")
            self.assertEqual(["QWEN", "DESIGN"], made)    # Qwen atıldı, tasarım modeli yüklendi
            self.assertEqual("old man, raspy|" + ve.DESIGN_SAMPLE_TEXT, (Path(d) / "v.wav").read_text())

    def test_sample_text_fits_the_clone_reference(self):
        # ~150 kelime/dk: örnek 15 sn'lik klon referansına sığmalı, tam cümlelerle bitmeli
        self.assertLessEqual(len(ve.DESIGN_SAMPLE_TEXT.split()), 35)
        self.assertTrue(ve.DESIGN_SAMPLE_TEXT.endswith("?"))


class BatchTest(unittest.TestCase):
    def test_qwen_batches_all_chunks_of_one_voice_and_puts_them_back_in_order(self):
        calls = []

        class FakeModel:
            def generate_voice_clone(self, text, language, voice_clone_prompt):
                calls.append(list(text))
                # Her parçanın sesi uzunluğu kadar örnek: yerine doğru konduğu ölçülebilsin
                return [np.full(len(t), float(len(t)), dtype=np.float32) for t in text], 1000

        engine = ve.QwenEngine.__new__(ve.QwenEngine)
        engine.model = FakeModel()
        engine._prompt = lambda speaker: "prompt"
        texts = ["A long first sentence here. " * 20, "Short.", "Medium sized line here."]
        with TemporaryDirectory() as d, patch.object(ve, "QWEN_BATCH", 4):
            targets = [Path(d) / f"{i}.wav" for i in range(3)]
            engine.synth_batch(texts, Path("v.wav"), targets)
            for text, target in zip(texts, targets):
                data, _ = sf.read(str(target), dtype="float32")
                chunks = ve.chunk_text(text)
                expected = sum(len(c) for c in chunks) + (len(chunks) - 1) * int(1000 * ve.CHUNK_GAP_SECONDS)
                self.assertEqual(expected, len(data))                     # parçalar kendi metnine döndü
        all_chunks = sum(len(ve.chunk_text(t)) for t in texts)
        self.assertEqual(-(-all_chunks // 4), len(calls))                 # tek tek değil, 4'erli
        self.assertEqual(sorted(sum(calls, []), key=len), sum(calls, []))  # benzer uzunluklar birlikte

    def test_synth_many_groups_by_voice_and_falls_back_for_xtts(self):
        batches, singles = [], []

        class Batching:
            name = "QWEN"

            def synth_batch(self, texts, speaker, targets):
                batches.append((speaker.name, list(texts)))

        class Single:
            name = "XTTS"

            def synth(self, text, speaker, target):
                singles.append((text, speaker.name))

        jobs = [("n1", Path("narrator.wav"), Path("1")), ("e1", Path("elias.wav"), Path("2")),
                ("n2", Path("narrator.wav"), Path("3"))]
        with patch.object(ve, "get", return_value=Batching()):
            ve.synth_many("QWEN", jobs)
        self.assertEqual([("narrator.wav", ["n1", "n2"]), ("elias.wav", ["e1"])], batches)
        with patch.object(ve, "get", return_value=Single()):
            ve.synth_many("XTTS", jobs)
        self.assertEqual([("n1", "narrator.wav"), ("e1", "elias.wav"), ("n2", "narrator.wav")], singles)


class TextTest(unittest.TestCase):
    def test_chunks_keep_sentences_whole(self):
        text = " ".join(f"Sentence number {i} is here." for i in range(40))
        chunks = ve.chunk_text(text, limit=100)
        self.assertEqual(text, " ".join(chunks))
        self.assertTrue(all(len(c) <= 100 for c in chunks))
        self.assertTrue(all(c.endswith(".") for c in chunks))

    def test_long_sentence_stays_alone(self):
        long = "word " * 50 + "end."
        self.assertEqual(["Short.", long.strip(), "Tail."], ve.chunk_text(f"Short. {long} Tail.", limit=100))

    def test_reference_ends_at_last_sentence_inside_limit(self):
        end, text = ve.pick_reference_end(WORDS, 15.0)
        self.assertEqual(6.0, end)                             # "now," cümle sonu değil, 16.0 sınır dışı
        self.assertEqual("What if? Not here.", text)

    def test_reference_without_sentence_end_uses_last_word(self):
        end, text = ve.pick_reference_end([("one", 0, 1), ("two", 1, 2), ("three", 16, 17)], 15.0)
        self.assertEqual((2, "one two"), (end, text))
        self.assertIsNone(ve.pick_reference_end([("late", 20, 21)], 15.0))


class ReferenceCacheTest(unittest.TestCase):
    def test_reference_is_cut_transcribed_once_and_reused(self):
        with TemporaryDirectory() as d:
            voice = Path(d) / "narrator.wav"
            fake_voice(voice, 40)
            with patch.object(transcribe, "available", return_value=True), \
                    patch.object(transcribe, "word_times", return_value=WORDS) as whisper, \
                    patch.object(transcribe, "release") as release:
                clip, text = ve.reference_for(voice)
                self.assertEqual("What if? Not here.", text)
                self.assertAlmostEqual(6.15, sf.info(str(clip)).duration, places=2)
                self.assertEqual(Path(d) / "qwen-ref" / "narrator.wav", clip)
                release.assert_called_once()                     # Whisper ekran kartından atıldı
                # elle düzeltilen yazı korunur, Whisper bir daha çalışmaz
                (Path(d) / "qwen-ref" / "narrator.txt").write_text("What if? Not here!", encoding="utf-8")
                self.assertEqual("What if? Not here!", ve.reference_for(voice)[1])
                self.assertEqual(1, whisper.call_count)
                # referans ses değişirse önbellek yenilenir
                later = time.time() + 5
                os.utime(voice, (later, later))
                ve.reference_for(voice)
                self.assertEqual(2, whisper.call_count)

    def test_without_whisper_only_voice_colour_is_used(self):
        with TemporaryDirectory() as d:
            voice = Path(d) / "narrator.wav"
            fake_voice(voice, 30)
            with patch.object(transcribe, "available", return_value=False):
                clip, text = ve.reference_for(voice)
                self.assertIsNone(text)
                self.assertAlmostEqual(15.0, sf.info(str(clip)).duration, places=2)
                self.assertIsNone(ve.reference_for(voice)[1])


if __name__ == "__main__":
    unittest.main()
