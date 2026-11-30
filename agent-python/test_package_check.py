import shutil
import subprocess
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory

from PIL import Image

from package_check import check

HAS_FFMPEG = bool(shutil.which("ffmpeg"))


def make_video(path: Path, w: int, h: int, seconds: float, audio: bool = True):
    args = ["ffmpeg", "-hide_banner", "-loglevel", "error", "-y",
            "-f", "lavfi", "-i", f"color=c=black:s={w}x{h}:d={seconds}"]
    if audio:
        args += ["-f", "lavfi", "-i", f"sine=duration={seconds}", "-shortest"]
    subprocess.run(args + ["-c:v", "libx264", "-pix_fmt", "yuv420p", str(path)], check=True)


@unittest.skipUnless(HAS_FFMPEG, "ffmpeg yok")
class PackageCheckTest(unittest.TestCase):
    def test_good_package_passes(self):
        with TemporaryDirectory() as d:
            video, thumb = Path(d) / "v.mp4", Path(d) / "t.jpg"
            make_video(video, 1920, 1080, 61)
            Image.new("RGB", (1280, 720)).save(thumb)
            result = check(video, thumb, 1920, 1080, is_short=False)
            self.assertTrue(result["ok"], result["problems"])
            self.assertTrue(result["video"]["hasAudio"])

    def test_problems_are_listed_in_plain_language(self):
        with TemporaryDirectory() as d:
            video, thumb = Path(d) / "v.mp4", Path(d) / "t.jpg"
            make_video(video, 1280, 720, 3, audio=False)
            Image.new("RGB", (1024, 576)).save(thumb)
            problems = " ".join(check(video, thumb, 1920, 1080, is_short=False)["problems"])
            for expected in ("çözünürlüğü 1280x720", "ses yok", "en az 60 sn", "Kapak 1024x576"):
                self.assertIn(expected, problems)

    def test_missing_files_and_short_limits(self):
        with TemporaryDirectory() as d:
            problems = " ".join(check(Path(d) / "yok.mp4", Path(d) / "yok.jpg", 1080, 1920, True)["problems"])
            self.assertIn("Video dosyası yok", problems)
            self.assertIn("Kapak görseli yok", problems)
            video, thumb = Path(d) / "s.mp4", Path(d) / "t.jpg"
            make_video(video, 1080, 1920, 4)
            Image.new("RGB", (1280, 720)).save(thumb)
            problems = " ".join(check(video, thumb, 1080, 1920, True)["problems"])
            self.assertIn("Short süresi", problems)
            # Short kapağı dikey olmalı
            self.assertIn("beklenen 1080x1920", problems)
            Image.new("RGB", (1080, 1920)).save(thumb)
            self.assertNotIn("Kapak", " ".join(check(video, thumb, 1080, 1920, True)["problems"]))


if __name__ == "__main__":
    unittest.main()
