"""render.py testleri. Entegrasyon testleri gerçek ffmpeg ile küçük üretilmiş
dosyalar (renkli görseller, sinüs sesleri) üzerinde çalışır."""
import shutil
import subprocess
import unittest
from unittest.mock import patch
from pathlib import Path
from tempfile import TemporaryDirectory

from PIL import Image

import render
from render import (FADE, MIN_BEAT, MOTION_ORDER, Scene, beat_durations, clip_lengths, find_music,
                    find_outro, plan_scenes, render_video, RenderError)

HAS_FFMPEG = bool(shutil.which("ffmpeg") and shutil.which("ffprobe"))


def ffmpeg(*args):
    subprocess.run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", *map(str, args)], check=True)


def make_image(path: Path, color: str):
    ffmpeg("-f", "lavfi", "-i", f"testsrc2=s=640x360,drawbox=c={color}@0.5:t=fill", "-frames:v", 1, path)


def make_tone(path: Path, seconds: float, freq: int = 440):
    ffmpeg("-f", "lavfi", "-i", f"sine=frequency={freq}:duration={seconds}", "-ar", 24000, path)


def probe(path: Path, entry: str) -> str:
    return subprocess.run(["ffprobe", "-v", "error", "-show_entries", entry,
                           "-of", "default=noprint_wrappers=1:nokey=1", str(path)],
                          capture_output=True, text=True).stdout.strip()


class PlanTest(unittest.TestCase):
    def test_consecutive_scenes_never_share_a_motion(self):
        scenes = plan_scenes([Path(f"{i}.jpg") for i in range(20)], [5.0] * 20, seed=7)
        for a, b in zip(scenes, scenes[1:]):
            self.assertNotEqual(a.motion, b.motion)
        self.assertEqual(set(MOTION_ORDER), {s.motion for s in scenes})

    def test_crossfade_handles_keep_video_as_long_as_audio(self):
        scenes = [Scene(Path("a"), d, "zoom_in") for d in (10.0, 12.5, 9.0)]
        lengths = clip_lengths(scenes)
        self.assertEqual([10.0 + FADE, 12.5 + FADE, 9.0], lengths)
        # crossfade her geçişte FADE kadar örtüşür -> toplam görüntü = toplam ses
        self.assertAlmostEqual(sum(s.duration for s in scenes), sum(lengths) - FADE * 2)

    def test_outro_and_music_are_optional_and_rotate_by_seed(self):
        with TemporaryDirectory() as d:
            brand = Path(d)
            self.assertIsNone(find_outro(brand, 0))
            self.assertIsNone(find_music(brand / "yok", 0))
            (brand / "outro.png").write_bytes(b"x")
            for i in (1, 2):
                (brand / f"outro-voice-0{i}.wav").write_bytes(b"x")
            self.assertEqual("outro-voice-02.wav", find_outro(brand, 1)[1].name)
            self.assertEqual("outro-voice-01.wav", find_outro(brand, 2)[1].name)



class BeatCutTest(unittest.TestCase):
    TEXT = "Nobody heard it. Why?"
    BEATS = ["Nobody heard it.", "Why?"]

    def test_each_image_starts_when_its_first_word_is_spoken(self):
        heard = [(0.2, 0.6), (0.7, 1.0), (1.1, 1.4), (3.0, 3.5)]
        durations, mode = beat_durations(self.BEATS, self.TEXT, 4.0, heard)
        self.assertEqual("whisper", mode)
        self.assertEqual([3.0, 1.0], durations)        # ilk görsel 0'dan, ikincisi "Why?" anında

    def test_without_whisper_cuts_are_estimated_by_letters(self):
        durations, mode = beat_durations(self.BEATS, self.TEXT, 4.0, None)
        self.assertEqual("tahmini", mode)
        self.assertAlmostEqual(4.0, sum(durations))
        self.assertGreater(durations[0], durations[1])  # 3 kelime > 1 kelime

    def test_edited_text_cannot_be_matched(self):
        self.assertIsNone(beat_durations(self.BEATS, "Somebody heard it. Why?", 4.0, None))
        self.assertIsNone(beat_durations(self.BEATS, self.TEXT, 0.5, None))   # her görsele yer yok

    def test_every_image_stays_at_least_min_beat(self):
        beats = ["a b", "c d", "e f"]
        heard = [(0.0, 0.1), (0.1, 0.2), (0.2, 0.3), (0.3, 0.4), (0.4, 0.5), (0.5, 0.6)]
        durations, _ = beat_durations(beats, "a b c d e f", 2.0, heard)
        self.assertAlmostEqual(2.0, sum(durations))
        self.assertTrue(all(d >= MIN_BEAT - 1e-9 for d in durations), durations)


class SfxPlanTest(unittest.TestCase):
    def test_hit_at_start_and_whoosh_just_before_each_cut(self):
        w1, w2, hit = Path("whoosh-a.wav"), Path("whoosh-b.wav"), Path("hit.wav")
        events = render.plan_sfx([1.0, 2.0, 1.5], [w1, w2], [hit], seed=0)
        self.assertEqual((0.0, hit, render.HIT_DB, None), events[0])
        self.assertEqual([1.0 - render.WHOOSH_LEAD, 3.0 - render.WHOOSH_LEAD], [round(e[0], 6) for e in events[1:]])
        self.assertEqual([w1, w2], [e[1] for e in events[1:]])    # whoosh sesleri sırayla döner
        self.assertEqual([], render.plan_sfx([2.0], [], [], seed=0))


@unittest.skipUnless(HAS_FFMPEG, "ffmpeg yok")
class RenderIntegrationTest(unittest.TestCase):
    def test_default_sfx_are_generated_once_and_user_files_win(self):
        with TemporaryDirectory() as d:
            sfx = Path(d) / "sfx"
            whooshes, hits = render.ensure_sfx(sfx)
            self.assertEqual(["whoosh-default.wav"], [p.name for p in whooshes])
            self.assertEqual(["hit-default.wav"], [p.name for p in hits])
            self.assertGreater(float(probe(whooshes[0], "format=duration")), 0.3)
            stamp = whooshes[0].stat().st_mtime_ns
            render.ensure_sfx(sfx)
            self.assertEqual(stamp, whooshes[0].stat().st_mtime_ns)     # yeniden üretilmez
            other = Path(d) / "other"; other.mkdir()
            make_tone(other / "whoosh-mine.wav", 0.5)
            whooshes, _ = render.ensure_sfx(other)
            self.assertEqual(["whoosh-mine.wav"], [p.name for p in whooshes])   # kullanıcının sesi kullanılır

    def test_full_render_with_outro_music_cache_and_single_scene_rerender(self):
        with TemporaryDirectory() as d:
            root = Path(d)
            parts = []
            for i, (color, secs) in enumerate([("red", 3.0), ("green", 2.5), ("blue", 3.5)], start=1):
                img, wav = root / f"part-0{i}.png", root / f"part-0{i}.wav"
                make_image(img, color)
                make_tone(wav, secs, 300 + 100 * i)
                parts.append({"audio": str(wav), "image": str(img)})
            brand = root / "brand"; brand.mkdir()
            make_image(brand / "outro.png", "black")
            make_tone(brand / "outro-voice-01.wav", 2.0, 900)
            music = root / "music"; music.mkdir()
            make_tone(music / "bed.wav", 4.0, 110)

            out = root / "final" / "video.mp4"
            result = render_video(parts, out, root / "render", 640, 360, brand, music, seed=3, workers=2)

            expected = 3.0 + 2.5 + 3.5 + 2.0 + render.OUTRO_TAIL
            self.assertAlmostEqual(expected, result["durationSeconds"], delta=0.05)
            self.assertAlmostEqual(expected, float(probe(out, "format=duration")), delta=0.15)
            self.assertEqual("video\naudio", probe(out, "stream=codec_type"))
            self.assertEqual("640", probe(out, "stream=width").splitlines()[0])
            self.assertEqual((4, 4, True, "bed.wav"),
                             (result["scenes"], result["renderedScenes"], result["outro"], result["music"]))
            self.assertFalse(list(out.parent.glob("*.tmp.mp4")))

            # Hiçbir şey değişmedi: sahneler önbellekten gelir
            again = render_video(parts, out, root / "render", 640, 360, brand, music, seed=3, workers=2)
            self.assertEqual(0, again["renderedScenes"])
            # Tek görsel değişti: sadece o sahne yeniden işlenir
            make_image(root / "part-02.png", "yellow")
            once = render_video(parts, out, root / "render", 640, 360, brand, music, seed=3, workers=2)
            self.assertEqual(1, once["renderedScenes"])

    def test_chosen_music_file_is_used_and_missing_one_is_a_readable_error(self):
        with TemporaryDirectory() as d:
            root = Path(d)
            img, wav, track = root / "p.png", root / "p.wav", root / "chosen.wav"
            make_image(img, "red")
            make_tone(wav, 2.0)
            make_tone(track, 3.0, 110)
            part = [{"audio": str(wav), "image": str(img)}]
            result = render_video(part, root / "v.mp4", root / "w", 640, 360, music_file=track)
            self.assertEqual("chosen.wav", result["music"])
            with self.assertRaises(RenderError) as ctx:
                render_video(part, root / "x.mp4", root / "w", 640, 360, music_file=root / "yok.mp3")
            self.assertIn("yok.mp3", str(ctx.exception))

    def test_vertical_output_and_no_outro(self):
        with TemporaryDirectory() as d:
            root = Path(d)
            img, wav = root / "p.png", root / "p.wav"
            make_image(img, "red")
            make_tone(wav, 2.0)
            out = root / "v.mp4"
            result = render_video([{"audio": str(wav), "image": str(img)}], out, root / "w", 360, 640)
            self.assertEqual(("360", "640"), (probe(out, "stream=width").splitlines()[0],
                                              probe(out, "stream=height").splitlines()[0]))
            self.assertFalse(result["outro"])
            self.assertAlmostEqual(2.0 + render.CLOSE_FADE, result["durationSeconds"], delta=0.05)

    def test_short_has_captions_no_outro_and_no_black_opening(self):
        with TemporaryDirectory() as d:
            root = Path(d)
            parts = []
            for i, secs in enumerate([2.0, 2.5], start=1):
                img, wav = root / f"p{i}.png", root / f"p{i}.wav"
                make_image(img, "white")
                make_tone(wav, secs)
                parts.append({"audio": str(wav), "image": str(img), "text": "Nobody heard the knock, again?"})
            brand = root / "brand"; brand.mkdir()
            make_image(brand / "outro.png", "black")
            make_tone(brand / "outro-voice-01.wav", 2.0, 900)
            out = root / "s.mp4"
            # Klasör adında boşluk ve iki nokta olmayan Windows yolu da çalışmalı (cwd + göreli ad)
            # Whisper yokmuş gibi: tahmini zamanlama (test gerçek modeli indirmesin)
            with patch.object(render.transcribe, "word_times", return_value=None):
                result = render_video(parts, out, root / "render dir", 360, 640, brand, short=True)
            self.assertEqual("tahmini", result["captionTiming"])
            self.assertIsNone(result["captionDevice"])
            self.assertFalse(result["outro"])
            self.assertEqual(6, result["captions"])   # 2 part x (3 + 2 kelime) -> 2 grup
            self.assertAlmostEqual(4.5 + render.SHORT_TAIL, result["durationSeconds"], delta=0.05)
            self.assertTrue((root / "render dir" / "captions.ass").is_file())
            # İlk kare siyah değil (siyahtan açılış yok): ortalama parlaklık yüksek
            luma = subprocess.run(["ffmpeg", "-v", "error", "-i", str(out), "-frames:v", "1",
                                   "-vf", "scale=1:1,format=gray", "-f", "rawvideo", "-"],
                                  capture_output=True).stdout
            self.assertGreater(luma[0], 60)

    def test_short_captions_use_whisper_word_times_when_available(self):
        with TemporaryDirectory() as d:
            root = Path(d)
            img, wav = root / "p.png", root / "p.wav"
            make_image(img, "white")
            make_tone(wav, 4.0)
            heard = [("Nobody", 0.2, 0.6), ("heard", 0.7, 1.0), ("it.", 1.1, 1.4), ("Why?", 3.0, 3.5)]
            with patch.object(render.transcribe, "word_times", return_value=heard) as whisper:
                result = render_video([{"audio": str(wav), "images": [str(img)], "text": "Nobody heard it. Why?"}],
                                      root / "s.mp4", root / "w", 360, 640, short=True)
            whisper.assert_called_once()
            self.assertEqual("whisper", result["captionTiming"])
            self.assertIn(result["captionDevice"], ("cuda", "cpu", None))
            ass = (root / "w" / "captions.ass").read_text(encoding="utf-8")
            # "WHY?" sesteki gibi 3. saniyede belirir (tahmini dağıtım ~2.6 sn'de gösterirdi)
            self.assertIn("Dialogue: 0,0:00:03.00,", ass)
            self.assertIn("Dialogue: 0,0:00:00.20,", ass)

    def test_series_episode_shows_the_speaker_when_the_line_starts(self):
        # Dizi bölümü (uzun, scenes=True): replik görseli repliğin ilk kelimesinde gelir
        with TemporaryDirectory() as d:
            root = Path(d)
            red, blue, wav = root / "r.png", root / "b.png", root / "p.wav"
            ffmpeg("-f", "lavfi", "-i", "color=c=red:s=640x360", "-frames:v", 1, red)
            ffmpeg("-f", "lavfi", "-i", "color=c=blue:s=640x360", "-frames:v", 1, blue)
            make_tone(wav, 4.0)
            heard = [("Rain", 0.2, 0.6), ("fell.", 0.7, 1.0), ("Then", 3.0, 3.3), ("go.", 3.4, 3.7)]
            part = {"audio": str(wav), "images": [str(red), str(blue)],
                    "text": 'Rain fell. [ADAM]: "Then go."', "beats": ["Rain fell.", '"Then go."']}
            out = root / "s.mp4"
            with patch.object(render.transcribe, "word_times", return_value=heard):
                result = render_video([part], out, root / "w", 640, 360, scenes=True)
            self.assertEqual("whisper", result["beatTiming"])
            self.assertEqual(0, result["sfx"])          # sahne kurgusunda whoosh yok

            def rgb_at(t):
                raw = subprocess.run(["ffmpeg", "-v", "error", "-ss", str(t), "-i", str(out), "-frames:v", "1",
                                      "-vf", "scale=1:1", "-pix_fmt", "rgb24", "-f", "rawvideo", "-"],
                                     capture_output=True).stdout
                return raw[0], raw[2]
            red_at, blue_at = rgb_at(2.0), rgb_at(3.6)
            self.assertGreater(red_at[0], red_at[1])    # anlatımda ilk sahne
            self.assertGreater(blue_at[1], blue_at[0])  # "Then go." söylenirken konuşanın sahnesi

    def test_fast_short_hard_cuts_on_the_first_word_of_each_beat(self):
        with TemporaryDirectory() as d:
            root = Path(d)
            red, blue, wav = root / "r.png", root / "b.png", root / "p.wav"
            ffmpeg("-f", "lavfi", "-i", "color=c=red:s=640x360", "-frames:v", 1, red)
            ffmpeg("-f", "lavfi", "-i", "color=c=blue:s=640x360", "-frames:v", 1, blue)
            make_tone(wav, 4.0)
            heard = [("Nobody", 0.2, 0.6), ("heard", 0.7, 1.0), ("it.", 1.1, 1.4), ("Why?", 3.0, 3.5)]
            part = {"audio": str(wav), "images": [str(red), str(blue)], "text": "Nobody heard it. Why?",
                    "beats": ["Nobody heard it.", "Why?"]}
            out = root / "f.mp4"
            with patch.object(render.transcribe, "word_times", return_value=heard):
                result = render_video([part], out, root / "w", 360, 640, short=True, fast=True, sfx_dir=root / "sfx")
            self.assertEqual("whisper", result["beatTiming"])
            self.assertEqual(2, result["sfx"])          # açılış vuruşu + tek kesimde whoosh
            self.assertAlmostEqual(4.0 + render.SHORT_TAIL, float(probe(out, "format=duration")), delta=0.15)
            self.assertIn("H00D7FF", (root / "w" / "captions.ass").read_text(encoding="utf-8"))   # aktif kelime
            self.assertAlmostEqual(4.0 + render.SHORT_TAIL, result["durationSeconds"], delta=0.05)

            def rgb_at(t):
                raw = subprocess.run(["ffmpeg", "-v", "error", "-ss", str(t), "-i", str(out), "-frames:v", "1",
                                      "-vf", "scale=1:1", "-pix_fmt", "rgb24", "-f", "rawvideo", "-"],
                                     capture_output=True).stdout
                return raw[0], raw[2]
            r, b = rgb_at(2.8)      # "Why?" (3.0 sn) öncesi: kırmızı, geçiş karışımı yok
            self.assertGreater(r, 150); self.assertLess(b, 80)
            r, b = rgb_at(3.2)      # "Why?" söylendi: sert kesimle mavi
            self.assertLess(r, 80); self.assertGreater(b, 150)
            # Belgesel Short (fast=False) aynı girdide eşit böler ve hızlı kesim bilgisi vermez
            with patch.object(render.transcribe, "word_times", return_value=heard):
                plain = render_video([part], root / "d.mp4", root / "w2", 360, 640, short=True, sfx_dir=root / "sfx")
            self.assertIsNone(plain["beatTiming"])
            self.assertEqual(0, plain["sfx"])           # belgesel Short'ta efekt yok
            self.assertNotIn("H00D7FF", (root / "w2" / "captions.ass").read_text(encoding="utf-8"))

    def test_section_audio_is_shared_by_its_images(self):
        with TemporaryDirectory() as d:
            root = Path(d)
            parts = []
            for i, secs in enumerate([3.0, 4.5], start=1):
                wav = root / f"p{i}.wav"
                make_tone(wav, secs)
                images = []
                for k, color in enumerate(["red", "green", "blue"], start=1):
                    img = root / f"part-0{i}-0{k}.png"
                    make_image(img, color)
                    images.append(str(img))
                parts.append({"audio": str(wav), "images": images})
            out = root / "s.mp4"
            result = render_video(parts, out, root / "w", 640, 360)
            # 2 bölüm x 3 görsel = 6 sahne; toplam süre sesle aynı (+ kararış)
            self.assertEqual(6, result["scenes"])
            self.assertAlmostEqual(7.5 + render.CLOSE_FADE, result["durationSeconds"], delta=0.05)
            self.assertAlmostEqual(7.5 + render.CLOSE_FADE, float(probe(out, "format=duration")), delta=0.15)
            with self.assertRaises(RenderError) as ctx:
                render_video([{"audio": parts[0]["audio"], "images": [parts[0]["images"][0], str(root / "yok.png")]}],
                             root / "x.mp4", root / "w", 640, 360)
            self.assertIn("yok.png", str(ctx.exception))

    def test_scene_video_clip_replaces_the_still_and_is_frozen_when_short(self):
        with TemporaryDirectory() as d:
            root = Path(d)
            wav, a, b = root / "p.wav", root / "a.png", root / "b.png"
            make_tone(wav, 4.0)
            make_image(a, "red")
            make_image(b, "blue")
            clip = root / "veo.mp4"   # 1 sn'lik klip, sahne ~2 sn: son kare bekletilir
            ffmpeg("-f", "lavfi", "-i", "testsrc2=s=720x1280:r=24:d=1", "-f", "lavfi", "-i", "sine=d=1",
                   "-shortest", clip)
            out = root / "v.mp4"
            result = render_video([{"audio": str(wav), "images": [str(a), str(b)], "videos": [str(clip), None]}],
                                  out, root / "w", 360, 640)
            self.assertEqual(1, result["videoClips"])
            self.assertAlmostEqual(4.0 + render.CLOSE_FADE, float(probe(out, "format=duration")), delta=0.15)
            with self.assertRaises(RenderError) as ctx:
                render_video([{"audio": str(wav), "images": [str(a)], "videos": [str(root / "gone.mp4")]}],
                             root / "x.mp4", root / "w", 360, 640)
            self.assertIn("gone.mp4", str(ctx.exception))

    def test_series_end_card_follows_the_last_scene_with_a_hit(self):
        with TemporaryDirectory() as d:
            root = Path(d)
            wav, a = root / "p.wav", root / "a.png"
            make_tone(wav, 3.0)
            make_image(a, "red")
            lib = root / "sfx"; lib.mkdir()
            make_tone(lib / "impact-01.wav", 1.0, 60)
            out = root / "v.mp4"
            result = render_video([{"audio": str(wav), "images": [str(a)]}], out, root / "w", 360, 640,
                                  short=True, cue_dir=lib, end_card="TO BE CONTINUED...")
            expected = 3.0 + render.SHORT_TAIL + render.END_CARD_SECONDS
            self.assertAlmostEqual(expected, float(probe(out, "format=duration")), delta=0.15)
            self.assertEqual(("TO BE CONTINUED...", "impact-01.wav"), (result["endCard"], result["endCardSound"]))
            # Son kare: kararmış zemin, ortada beyaz yazı
            frame = root / "last.png"
            ffmpeg("-sseof", "-0.3", "-i", out, "-frames:v", "1", frame)
            with Image.open(frame) as img:
                gray = img.convert("L")
                self.assertLess(gray.getpixel((5, 5)), 30)
                self.assertGreater(gray.crop((0, 280, 360, 360)).getextrema()[1], 200)
            # Kart yoksa eskisi gibi
            plain = render_video([{"audio": str(wav), "images": [str(a)]}], root / "n.mp4", root / "w", 360, 640,
                                 short=True, cue_dir=lib)
            self.assertIsNone(plain["endCard"])

    def test_missing_file_is_a_readable_error(self):
        with TemporaryDirectory() as d:
            with self.assertRaises(RenderError) as ctx:
                render_video([{"audio": str(Path(d) / "yok.wav"), "image": "x.png"}],
                             Path(d) / "o.mp4", Path(d), 640, 360)
            self.assertIn("Part 1", str(ctx.exception))


if __name__ == "__main__":
    unittest.main()
