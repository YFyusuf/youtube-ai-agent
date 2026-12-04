"""Veo sahne klibi (veo.py, /agent/scene-video, /agent/veo-models). Google'a gerçek istek atılmaz."""
import os
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
from unittest.mock import patch

from fastapi.testclient import TestClient

import main
import veo


class FakeModels:
    def __init__(self, video_bytes=b"mp4-bytes"):
        self.calls, self.video_bytes = [], video_bytes

    def generate_videos(self, **kwargs):
        self.calls.append(kwargs)
        return SimpleNamespace(done=False, name="op-1")


class FakeClient:
    def __init__(self, video_bytes=b"mp4-bytes"):
        self.models = FakeModels(video_bytes)
        self.polls = 0
        self.operations = SimpleNamespace(get=self._get)

    def _get(self, op):
        self.polls += 1
        videos = [SimpleNamespace(video=SimpleNamespace(video_bytes=self.models.video_bytes))] \
            if self.models.video_bytes else []
        return SimpleNamespace(done=True, error=None,
                               response=SimpleNamespace(generated_videos=videos,
                                                        rai_media_filtered_reasons=["person"]))


class HelpersTest(unittest.TestCase):
    def test_duration_covers_the_scene_and_lite_is_cheaper(self):
        self.assertEqual([4, 4, 6, 8, 8], [veo.pick_duration(s) for s in (None, 3.2, 5, 7.9, 20)])
        self.assertLess(veo.estimated_cost("LITE", 4), veo.estimated_cost("FAST", 4))
        self.assertEqual("LITE", veo.DEFAULT_MODEL)

    def test_tags_become_names_and_nobody_talks(self):
        prompt = veo.motion_prompt("close-up of [ADAM] in the rain, [CLARA] behind him.", {"ADAM": "Adam"})
        self.assertTrue(prompt.startswith("close-up of Adam in the rain, Clara behind him."))
        self.assertIn("nobody talks", prompt)


class GenerateTest(unittest.TestCase):
    def test_clip_is_written_with_the_chosen_model_and_vertical_frame(self):
        with TemporaryDirectory() as d:
            image, out = Path(d) / "s.jpg", Path(d) / "c" / "clip.mp4"
            image.write_bytes(b"jpg")
            fake = FakeClient()
            with patch.object(veo, "_client", return_value=fake), patch.object(veo, "POLL_SECONDS", 0):
                veo.generate(image, "a prompt", "FAST", True, 6, out)
            self.assertEqual(b"mp4-bytes", out.read_bytes())
            call = fake.models.calls[0]
            self.assertEqual("veo-3.1-fast-generate-001", call["model"])
            self.assertEqual("9:16", call["config"].aspect_ratio)
            self.assertEqual(6, call["config"].duration_seconds)
            self.assertFalse(call["config"].generate_audio)

    def test_filtered_result_and_bad_input_are_readable_errors(self):
        with TemporaryDirectory() as d:
            image, out = Path(d) / "s.jpg", Path(d) / "clip.mp4"
            image.write_bytes(b"jpg")
            with patch.object(veo, "_client", return_value=FakeClient(video_bytes=None)), \
                    patch.object(veo, "POLL_SECONDS", 0):
                with self.assertRaises(veo.VeoError) as ctx:
                    veo.generate(image, "p", "LITE", True, 4, out)
            self.assertIn("güvenlik filtresi", str(ctx.exception))
            self.assertFalse(out.exists())
            with self.assertRaises(veo.VeoError):
                veo.generate(image, "p", "ULTRA", True, 4, out)
            with self.assertRaises(veo.VeoError):
                veo.generate(Path(d) / "yok.jpg", "p", "LITE", True, 4, out)

    def test_missing_project_is_explained(self):
        with patch.dict(os.environ, {"GOOGLE_CLOUD_PROJECT": ""}):
            with self.assertRaises(veo.VeoError) as ctx:
                veo._client()
        self.assertIn("GOOGLE_CLOUD_PROJECT", str(ctx.exception))


class FilteringClient(FakeClient):
    """İlk çıktıyı filtreler, ikinciyi verir."""
    def _get(self, op):
        self.polls += 1
        if self.polls == 1:
            return SimpleNamespace(done=True, error=None,
                                   response=SimpleNamespace(generated_videos=[], rai_media_filtered_reasons=["x"]))
        return super()._get(op)


class CharacterClipTest(unittest.TestCase):
    def test_cards_are_references_fast_8s_and_mouths_may_move(self):
        with TemporaryDirectory() as d:
            card, out = Path(d) / "adam.jpg", Path(d) / "clip.mp4"
            card.write_bytes(b"jpg")
            fake = FakeClient()
            with patch.object(veo, "_client", return_value=fake), patch.object(veo, "POLL_SECONDS", 0):
                veo.generate_with_characters("[ADAM] faces [CLARA] in the kitchen", {"ADAM": "Adam", "CLARA": "Clara"},
                                             [("Adam", card), ("Clara", card)], ["ADAM"], True, out)
            call = fake.models.calls[0]
            self.assertEqual("veo-3.1-fast-generate-001", call["model"])
            self.assertEqual(8, call["config"].duration_seconds)
            self.assertEqual(2, len(call["config"].reference_images))
            self.assertNotIn("talking", call["config"].negative_prompt)
            self.assertIsNone(call["source"].image)
            self.assertIn("Adam faces Clara in the kitchen", call["source"].prompt)
            self.assertIn("Only Adam talks", call["source"].prompt)
            # Komutta olup konuşmayan dinler: ağzı kapalı, arkadan
            self.assertIn("Clara only listens in silence with mouth closed", call["source"].prompt)

    def test_filtered_output_is_retried_once_wider(self):
        with TemporaryDirectory() as d:
            card, out = Path(d) / "c.jpg", Path(d) / "clip.mp4"
            card.write_bytes(b"jpg")
            fake = FilteringClient()
            with patch.object(veo, "_client", return_value=fake), patch.object(veo, "POLL_SECONDS", 0):
                veo.generate_with_characters("[CLARA] by the door", {"CLARA": "Clara"}, [("Clara", card)],
                                             ["CLARA"], True, out)
            self.assertEqual(2, len(fake.models.calls))
            self.assertTrue(fake.models.calls[1]["source"].prompt.startswith(veo.WIDER))
            self.assertTrue(out.is_file())

    def test_missing_card_is_explained(self):
        with self.assertRaises(veo.VeoError) as ctx:
            veo.generate_with_characters("p", {}, [("Clara", Path("yok.jpg"))], [], True, Path("o.mp4"))
        self.assertIn("Clara", str(ctx.exception))


class EndpointTest(unittest.TestCase):
    def setUp(self):
        self.client = TestClient(main.app)

    def test_models_list_shows_prices(self):
        body = self.client.get("/agent/veo-models").json()
        self.assertEqual("LITE", body["default"])
        prices = {m["key"]: m["clip4s"] for m in body["models"]}
        self.assertLess(prices["LITE"], prices["FAST"])

    def test_scene_video_uses_names_and_returns_cost(self):
        with TemporaryDirectory() as d:
            image, out = Path(d) / "s.jpg", Path(d) / "clip.mp4"
            image.write_bytes(b"jpg")
            fake = FakeClient()
            with patch.object(veo, "_client", return_value=fake), patch.object(veo, "POLL_SECONDS", 0):
                r = self.client.post("/agent/scene-video", json={
                    "image": str(image), "prompt": "[ADAM] at the window", "outputFile": str(out),
                    "seconds": 5.1, "characters": [{"tag": "ADAM", "name": "Adam"}]})
            self.assertEqual(200, r.status_code, r.text)
            self.assertEqual({"model": "LITE", "seconds": 6, "estimatedCost": 0.18},
                             {k: r.json()[k] for k in ("model", "seconds", "estimatedCost")})
            self.assertIn("Adam at the window", fake.models.calls[0]["source"].prompt)

    def test_character_scene_uses_references(self):
        with TemporaryDirectory() as d:
            card, out = Path(d) / "adam.jpg", Path(d) / "clip.mp4"
            card.write_bytes(b"jpg")
            fake = FakeClient()
            with patch.object(veo, "_client", return_value=fake), patch.object(veo, "POLL_SECONDS", 0):
                r = self.client.post("/agent/scene-video", json={
                    "image": str(Path(d) / "still.jpg"), "prompt": "[ADAM] at the sink", "outputFile": str(out),
                    "model": "LITE", "references": [{"tag": "ADAM", "name": "Adam", "image": str(card)}],
                    "speakers": ["ADAM"]})
            self.assertEqual(200, r.status_code, r.text)
            self.assertEqual({"model": "FAST", "seconds": 8, "estimatedCost": 0.64},
                             {k: r.json()[k] for k in ("model", "seconds", "estimatedCost")})
        models = self.client.get("/agent/veo-models").json()
        self.assertEqual({"model": "FAST", "seconds": 8, "cost": 0.64}, models["characterClip"])

    def test_errors_are_422(self):
        r = self.client.post("/agent/scene-video", json={"image": "x.jpg", "prompt": "p", "outputFile": "o.mp4",
                                                         "model": "ULTRA"})
        self.assertEqual(422, r.status_code)


if __name__ == "__main__":
    unittest.main()
