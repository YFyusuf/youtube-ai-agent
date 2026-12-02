"""loudness.py ve karışım seviyeleri. Seviye testleri gerçek ffmpeg ile bitmiş sesi ölçer:
vurgu sesi kaynağı ne kadar yüksek ya da alçak olursa olsun anlatımın biraz altında duyulmalı,
hiçbir an tavanı geçmemeli."""
import shutil
import subprocess
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch

import loudness
import render

HAS_FFMPEG = bool(shutil.which("ffmpeg") and shutil.which("ffprobe"))


def ffmpeg(*args):
    subprocess.run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", *map(str, args)], check=True)


def segment_loudness(path: Path, start: float, length: float, work: Path) -> float:
    cut = work / f"cut-{start}.wav"
    ffmpeg("-ss", start, "-t", length, "-i", path, cut)
    integrated, _ = loudness.measure(cut)
    return integrated


class GainTest(unittest.TestCase):
    def test_gain_brings_sound_to_reference(self):
        self.assertEqual(-15.0, loudness.gain_db(-5.0, -10.0))      # çok yüksek darbe: kısılır
        self.assertEqual(5.0, loudness.gain_db(-25.0, -20.0))       # alçak ses: yükseltilir

    def test_gain_never_pushes_peak_over_ceiling(self):
        # -45 LUFS fısıltı 25 dB yükseltilmek istenir ama tepesi -24 dBTP: en fazla 21 dB
        self.assertEqual(21.0, loudness.gain_db(-45.0, -24.0))
        # Hedeften alçak ama tepesi zaten yüksek müzik: kısılmaz, olduğu gibi kalır (sınırlayıcı korur)
        self.assertEqual(0.0, loudness.gain_db(-22.3, -0.05))

    def test_unmeasurable_sound_is_left_as_is(self):
        self.assertEqual(0.0, loudness.gain_db(None, None))

    def test_cache_measures_each_file_once(self):
        with TemporaryDirectory() as d:
            f = Path(d) / "a.wav"
            f.write_bytes(b"x")
            with patch.object(loudness, "measure", return_value=(-30.0, -20.0)) as measured:
                cache = loudness.Cache(Path(d) / "c.json")
                self.assertEqual(10.0, cache.gain(f))
                self.assertEqual(10.0, loudness.Cache(Path(d) / "c.json").gain(f))   # dosyadan okundu
            measured.assert_called_once()


@unittest.skipUnless(HAS_FFMPEG, "ffmpeg yok")
class MixLevelTest(unittest.TestCase):
    def mix(self, root: Path, sfx_amplitude: float) -> tuple[float, float, Path]:
        voice, fx, out = root / "voice.wav", root / f"fx-{sfx_amplitude}.wav", root / f"mix-{sfx_amplitude}.wav"
        # Anlatım bilerek alçak (-30 dB civarı), efekt ya çok yüksek ya çok alçak üretilir
        ffmpeg("-f", "lavfi", "-i", "sine=frequency=220:duration=2,volume=0.05", "-ar", 24000, voice)
        ffmpeg("-f", "lavfi", "-i", f"anoisesrc=d=1.2:c=pink:a={sfx_amplitude}", "-ar", 48000, fx)
        # Efekt anlatım bitince, duraklamada: anlatıma göre -3 dB (gerilim vurgusu)
        render.build_audio([voice], tail=2.0, total=4.0, music=None, out=out,
                           sfx=[(2.3, fx, -3.0, None)], levels=loudness.Cache(root / "l.json"))
        return (segment_loudness(out, 0.3, 1.4, root), segment_loudness(out, 2.4, 0.9, root), out)

    def test_accent_is_audible_but_never_louder_than_narration(self):
        with TemporaryDirectory() as d:
            root = Path(d)
            for amplitude in (1.0, 0.003):          # patlayan darbe / neredeyse duyulmayan fısıltı
                voice, accent, out = self.mix(root, amplitude)
                self.assertLessEqual(accent, voice + 1.0, f"efekt anlatımı eziyor ({amplitude})")
                self.assertGreaterEqual(accent, voice - 9.0, f"efekt duyulmuyor ({amplitude})")
                _, peak = loudness.measure(out)
                self.assertLessEqual(peak, -1.0, "tavan aşıldı")

    def test_short_sounds_are_measured_like_long_ones(self):
        with TemporaryDirectory() as d:
            short, long = Path(d) / "s.wav", Path(d) / "l.wav"
            ffmpeg("-f", "lavfi", "-i", "anoisesrc=d=0.6:c=pink:a=0.5", "-ar", 48000, short)
            ffmpeg("-f", "lavfi", "-i", "anoisesrc=d=4:c=pink:a=0.5", "-ar", 48000, long)
            self.assertAlmostEqual(loudness.measure(long)[0], loudness.measure(short)[0], delta=1.0)
