from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from media_files import cached_media, new_media_file


class MediaFilesTest(unittest.TestCase):
    def test_only_existing_nonempty_artifact_for_this_part_is_reused(self):
        with TemporaryDirectory() as directory:
            path = Path(directory) / "voice_1.wav"
            def lookup():
                return cached_media(directory, str(path), "voice", 1, ("wav",))
            self.assertIsNone(lookup())
            path.touch()
            self.assertIsNone(lookup())
            path.write_bytes(b"audio")
            self.assertEqual(str(path), lookup())
            self.assertIsNone(cached_media(directory, str(path), "voice", 2, ("wav",)))
            self.assertIsNone(cached_media(path.parent.parent, str(path), "voice", 1, ("wav",)))

    def test_regeneration_and_failure_preserve_previous_versions(self):
        with TemporaryDirectory() as directory:
            with new_media_file(directory, "image", 1, "png") as (staging, old):
                Path(staging).write_bytes(b"old")
            with new_media_file(directory, "image", 1, "png") as (staging, new):
                self.assertIsNone(cached_media(directory, new, "image", 1, ("png",)))
                Path(staging).write_bytes(b"new")
            with self.assertRaises(OSError):
                with new_media_file(directory, "image", 1, "png") as (_, failed):
                    pass
            self.assertFalse(Path(failed).exists())
            self.assertEqual(b"old", Path(old).read_bytes())
            self.assertEqual(new, cached_media(directory, new, "image", 1, ("png",)))


class AgentMediaEndpointTest(unittest.TestCase):
    def test_tts_reuses_remote_file_and_regenerates_missing_or_forced_output(self):
        from fastapi.testclient import TestClient
        # Import the app without reading local secrets or creating a provider client.
        with patch("dotenv.load_dotenv"), patch("google.genai.Client"):
            import main
        with TemporaryDirectory() as directory, patch.object(main, "get_tts_model") as model:
            speaker = Path(directory) / "reference.wav"
            speaker.touch()
            def synthesize(**kwargs):
                Path(kwargs["file_path"]).write_bytes(b"mock audio")
            model.return_value.tts_to_file.side_effect = synthesize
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
