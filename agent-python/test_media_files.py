from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from media_files import cached_media, new_media_file


class MediaFilesTest(unittest.TestCase):
    def test_only_existing_nonempty_artifact_for_this_part_is_reused(self):
        with TemporaryDirectory() as directory:
            path = Path(directory) / "part-01.wav"
            def lookup():
                return cached_media(directory, str(path), "part", 1, ("wav",))
            self.assertIsNone(lookup())
            path.touch()
            self.assertIsNone(lookup())
            path.write_bytes(b"audio")
            self.assertEqual(str(path), lookup())
            self.assertIsNone(cached_media(directory, str(path), "part", 2, ("wav",)))
            self.assertIsNone(cached_media(path.parent.parent, str(path), "part", 1, ("wav",)))

    def test_regeneration_and_failure_preserve_previous_versions(self):
        with TemporaryDirectory() as directory:
            with new_media_file(directory, "part", 1, "png") as (staging, old):
                Path(staging).write_bytes(b"old")
            with new_media_file(directory, "part", 1, "png") as (staging, new):
                self.assertIsNone(cached_media(directory, new, "part", 1, ("png",)))
                Path(staging).write_bytes(b"new")
            with self.assertRaises(OSError):
                with new_media_file(directory, "part", 1, "png") as (_, failed):
                    pass
            self.assertFalse(Path(failed).exists())
            self.assertEqual(b"old", Path(old).read_bytes())
            self.assertEqual(new, cached_media(directory, new, "part", 1, ("png",)))


class AgentMediaEndpointTest(unittest.TestCase):
    def test_tts_reuses_remote_file_and_regenerates_missing_or_forced_output(self):
        from fastapi.testclient import TestClient
        # Import the app without reading local secrets or creating a provider client.
        with patch("dotenv.load_dotenv"), patch("google.genai.Client"):
            import main
        with TemporaryDirectory() as directory, patch.object(main.voice_engines, "get") as model:
            speaker = Path(directory) / "reference.wav"
            speaker.touch()
            def synthesize(text, speaker_path, target):
                Path(target).write_bytes(b"mock audio")
            model.return_value.synth.side_effect = synthesize
            request = {"text": "Test.", "index": 1, "outputDir": directory}
            with patch.object(main, "SPEAKER_WAV", str(speaker)), TestClient(main.app) as client:
                def generate(**extra):
                    response = client.post("/agent/tts", json={**request, **extra})
                    self.assertEqual(200, response.status_code)
                    return response.json()["file"]
                first = generate()
                self.assertEqual(first, generate(cachedFile=first))
                self.assertEqual(1, model.call_count)
                Path(first).unlink()
                replacement = generate(cachedFile=first)
                self.assertEqual(2, model.call_count)
                self.assertNotEqual(replacement, generate())
                self.assertEqual(3, model.call_count)
                self.assertEqual(b"mock audio", Path(replacement).read_bytes())

    def test_tts_uses_channel_voice_from_request(self):
        from fastapi.testclient import TestClient
        with patch("dotenv.load_dotenv"), patch("google.genai.Client"):
            import main
        with TemporaryDirectory() as directory, patch.object(main.voice_engines, "get") as model:
            voice = Path(directory) / "channel-voice.wav"
            voice.touch()
            def synthesize(text, speaker_path, target):
                Path(target).write_bytes(b"mock audio")
            model.return_value.synth.side_effect = synthesize
            with patch.object(main, "SPEAKER_WAV", str(Path(directory) / "missing.wav")), \
                    TestClient(main.app) as client:
                ok = client.post("/agent/tts", json={"text": "Test.", "index": 3, "outputDir": directory,
                                                     "speakerWav": str(voice)})
                self.assertEqual(200, ok.status_code)
                self.assertEqual("part-03.wav", Path(ok.json()["file"]).name)
                self.assertEqual(voice, model.return_value.synth.call_args.args[1])
                self.assertEqual("QWEN", model.call_args.args[0])          # boş motor = varsayılan
                self.assertEqual("Qwen3-TTS", ok.json()["engine"])
                xtts = client.post("/agent/tts", json={"text": "Test.", "index": 5, "outputDir": directory,
                                                       "speakerWav": str(voice), "engine": "xtts"})
                self.assertEqual(200, xtts.status_code)
                self.assertEqual("XTTS", model.call_args.args[0])
                unknown = client.post("/agent/tts", json={"text": "Test.", "index": 6, "outputDir": directory,
                                                          "speakerWav": str(voice), "engine": "piper"})
                self.assertEqual(400, unknown.status_code)
                missing = client.post("/agent/tts", json={"text": "Test.", "index": 4, "outputDir": directory})
                self.assertEqual(500, missing.status_code)
