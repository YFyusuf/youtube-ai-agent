import unittest
from pathlib import Path
from tempfile import TemporaryDirectory

import captions


class CaptionsTest(unittest.TestCase):
    def test_groups_close_at_punctuation_and_max_three_words(self):
        groups = captions.split_words("Nobody heard it, not once in forty years of silence?")
        self.assertEqual([["Nobody", "heard", "it,"], ["not", "once", "in"], ["forty", "years", "of"], ["silence?"]],
                         groups)
        self.assertEqual([["They", "ran."], ["Why?"]], captions.split_words("They ran. Why?"))
        # Uzun kelimeler: grup 18 harfi geçmez (en fazla 2 satır)
        self.assertEqual([["NINETEEN"], ["SEVENTY-FOUR"], ["COUNTED", "IT", "FOR"]],
                         captions.split_words("NINETEEN SEVENTY-FOUR COUNTED IT FOR"))

    def test_chunks_stay_inside_their_part_and_are_ordered(self):
        chunks = captions.plan_chunks(["One two three four.", "Five six, seven?"], [2.0, 3.0])
        self.assertEqual(["One two three", "four.", "Five six,", "seven?"], [c.text for c in chunks])
        first, second = chunks[:2], chunks[2:]
        self.assertTrue(all(0 <= c.start < c.end <= 2.0 for c in first))
        self.assertTrue(all(2.0 <= c.start < c.end <= 5.0 for c in second))
        self.assertTrue(all(a.end <= b.start + 1e-9 for a, b in zip(chunks, chunks[1:])))
        # Uzun kelime grubu daha uzun ekranda kalır
        self.assertGreater(first[0].end - first[0].start, first[1].end - first[1].start)

    def test_whisper_words_are_aligned_even_when_spelled_differently(self):
        script = "In nineteen seventy-four the knocking began, again?".split()
        # Whisper sayıyı rakamla yazdı, "began," noktalamasız; zamanlar sesteki gerçek anlar
        heard = [("In", 0.10, 0.25), ("1974", 0.30, 1.40), ("the", 1.50, 1.60), ("knocking", 1.65, 2.10),
                 ("began", 2.15, 2.60), ("again?", 3.40, 3.90)]
        times = captions.align(script, heard)
        self.assertEqual(len(script), len(times))
        self.assertEqual((0.10, 0.25), times[0])
        self.assertEqual((1.65, 2.10), times[4])          # "knocking"
        self.assertEqual((3.40, 3.90), times[6])          # "again?"
        # Eşleşmeyen "nineteen seventy-four" komşu kelimelerin arasına düşer
        self.assertTrue(0.25 <= times[1][0] < times[2][1] <= 1.50, times[1:3])
        # Hiç tutmayan transkripsiyon: güvenilmez, tahmini zamanlamaya düşülür
        self.assertIsNone(captions.align(script, [("completely", 0, 1), ("different", 1, 2)]))

    def test_timed_chunks_follow_speech_not_proportions(self):
        text = "Nobody heard it. Then the door opened?"
        words = text.split()
        # Uzun sessizlik: "Then" ancak 6. saniyede söyleniyor
        times = [(0.1, 0.5), (0.6, 0.9), (1.0, 1.3), (6.0, 6.3), (6.4, 6.6), (6.7, 7.0), (7.1, 7.6)]
        chunks = captions.plan_chunks([text], [8.0], [times])
        self.assertEqual(["Nobody heard it.", "Then the door", "opened?"], [c.text for c in chunks])
        self.assertAlmostEqual(0.1, chunks[0].start)
        self.assertAlmostEqual(1.5, chunks[0].end)        # boşluk uzun: yazı kalkar (0.2 sn sonra)
        self.assertAlmostEqual(6.0, chunks[1].start)
        self.assertAlmostEqual(7.1, chunks[1].end)        # kısa boşluk: bir sonraki gruba kadar kalır
        # Tahmini dağıtım aynı metinde "Then"i 6. saniyeden çok önce gösterirdi
        guessed = captions.plan_chunks([text], [8.0])
        self.assertLess(guessed[1].start, 5.0)

    def test_ass_file_is_escaped_uppercase_and_timed(self):
        with TemporaryDirectory() as d:
            out = captions.write_ass([captions.Chunk("a {b} \\c", 61.5, 62.25)], Path(d) / "c.ass", 1080, 1920)
            text = out.read_text(encoding="utf-8")
        self.assertIn("PlayResX: 1080", text)
        self.assertIn("Dialogue: 0,0:01:01.50,0:01:02.25,Caption", text)
        self.assertIn("A (B) /C", text)

    def test_chunks_know_when_each_word_starts(self):
        text = "Nobody heard it. Then the door opened?"
        times = [(0.1, 0.5), (0.6, 0.9), (1.0, 1.3), (6.0, 6.3), (6.4, 6.6), (6.7, 7.0), (7.1, 7.6)]
        chunks = captions.plan_chunks(["Intro words.", text], [2.0, 8.0], [None, times])
        # 2. part 2. saniyede başlar: zamanlar mutlak
        self.assertEqual((8.0, 8.4, 8.7), chunks[2].word_starts)
        # Tahmini zamanlamada da her kelimenin bir başı var, grup içinde sıralı
        guessed = chunks[0]
        self.assertEqual(2, len(guessed.word_starts))
        self.assertAlmostEqual(guessed.start, guessed.word_starts[0])
        self.assertLess(guessed.word_starts[0], guessed.word_starts[1])
        self.assertLess(guessed.word_starts[1], guessed.end)

    def test_active_word_is_highlighted_one_line_per_word(self):
        chunk = captions.Chunk("nobody heard it", 1.0, 2.5, (1.0, 1.5, 2.0))
        with TemporaryDirectory() as d:
            lines = [l for l in captions.write_ass([chunk], Path(d) / "c.ass", 1080, 1920, highlight=True)
                     .read_text(encoding="utf-8").splitlines() if l.startswith("Dialogue")]
            plain = [l for l in captions.write_ass([chunk], Path(d) / "p.ass", 1080, 1920)
                     .read_text(encoding="utf-8").splitlines() if l.startswith("Dialogue")]
        self.assertEqual(3, len(lines))
        self.assertTrue(lines[1].startswith("Dialogue: 0,0:00:01.50,0:00:02.00,"), lines[1])
        self.assertIn("NOBODY {\\c&H00D7FF&}HEARD{\\c&HFFFFFF&} IT", lines[1])
        self.assertIn("fscx112", lines[0])              # grup sadece ilk belirişte büyür
        self.assertNotIn("fscx112", lines[1])
        self.assertEqual(1, len(plain))                   # belgesel Short: eskisi gibi tek satır
        self.assertNotIn("H00D7FF", plain[0])


if __name__ == "__main__":
    unittest.main()
