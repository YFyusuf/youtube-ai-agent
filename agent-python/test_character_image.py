import base64
import io
import os
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import MagicMock, patch

from PIL import Image

import fal
from test_script import main


def png_bytes(size=(40, 50)) -> bytes:
    buffer = io.BytesIO()
    Image.new("RGB", size, (90, 20, 20)).save(buffer, "PNG")
    return buffer.getvalue()


class FalSyncTest(unittest.TestCase):
    def test_data_uri_is_decoded(self):
        raw = png_bytes()
        decoded = fal.decode_data_uri("data:image/png;base64," + base64.b64encode(raw).decode())
        self.assertEqual((raw, "png"), decoded)
        self.assertIsNone(fal.decode_data_uri("https://v3b.fal.media/x.jpg"))

    def test_seedream_uses_sync_mode_and_never_downloads(self):
        raw = png_bytes()
        response = MagicMock()
        response.json.return_value = {"images": [{"url": "data:image/png;base64," + base64.b64encode(raw).decode()}]}
        with patch.dict(os.environ, {"FAL_KEY": "test-key"}), \
                patch("requests.post", return_value=response) as post, patch("requests.get") as get:
            content, ext = fal.seedream_image("a man", {"width": 1152, "height": 1536})
        self.assertEqual((raw, "png"), (content, ext))
        self.assertTrue(post.call_args.kwargs["json"]["sync_mode"])
        self.assertIn("seedream/v4/text-to-image", post.call_args.args[0])
        get.assert_not_called()      # fal.media CDN'ine gidilmez


class CharacterImageEndpointTest(unittest.TestCase):
    def test_writes_clean_jpg_from_appearance(self):
        with TemporaryDirectory() as d, patch.object(main, "seedream_image", return_value=(png_bytes(), "png")) as gen:
            target = Path(d) / "series-1" / "MIRA" / "candidate-1.jpg"
            result = main.character_image(main.CharacterImageRequest(
                name="Mira", appearance="pale woman, red scarf.", outputFile=str(target)))
            self.assertEqual(str(target), result["file"])
            with Image.open(target) as img:
                self.assertEqual("JPEG", img.format)
            prompt = gen.call_args.args[0]
            self.assertIn("Mira: pale woman, red scarf. Upper body", prompt)
            # Kanal stili (VHS/glitch) referansa girmez: bozulmalar sahnelere kopyalanmasın
            self.assertNotIn(main.PROFILE_DEFAULTS["visualStyle"], prompt)
            self.assertIn("clean image", prompt)
            self.assertFalse(target.with_suffix(".tmp").exists())

    def test_rejects_empty_appearance_and_reports_fal_errors(self):
        with TemporaryDirectory() as d:
            with self.assertRaises(main.HTTPException) as empty:
                main.character_image(main.CharacterImageRequest(name="X", appearance=" ", outputFile=f"{d}/a.jpg"))
            self.assertEqual(422, empty.exception.status_code)
            # main'in kendi FalError'u: diğer testler modülleri yeniden yükleyebiliyor
            with patch.object(main, "seedream_image", side_effect=main.FalError("bakiye yok")), \
                    self.assertRaises(main.HTTPException) as failed:
                main.character_image(main.CharacterImageRequest(name="X", appearance="man", outputFile=f"{d}/a.jpg"))
            self.assertEqual("bakiye yok", failed.exception.detail)


class CharacterVoiceEndpointTest(unittest.TestCase):
    def test_writes_wav_from_description_atomically(self):
        def fake_design(instruct, target, text=None):
            Path(target).write_bytes(b"RIFF" + instruct.encode())

        with TemporaryDirectory() as d, patch.object(main.voice_engines, "design_voice", side_effect=fake_design):
            target = Path(d) / "MIRA" / "voice-candidate-1.wav"
            result = main.character_voice(main.CharacterVoiceRequest(voiceDescription=" low, husky ",
                                                                     outputFile=str(target)))
            self.assertEqual(str(target), result["file"])
            self.assertEqual(b"RIFFlow, husky", target.read_bytes())
            self.assertEqual([target.name], [p.name for p in target.parent.iterdir()])   # geçici dosya kalmaz

    def test_rejects_empty_or_wrong_requests(self):
        with TemporaryDirectory() as d:
            for desc, out in ((" ", f"{d}/a.wav"), ("man", f"{d}/a.mp3"), ("x" * 601, f"{d}/a.wav")):
                with self.assertRaises(main.HTTPException) as failed:
                    main.character_voice(main.CharacterVoiceRequest(voiceDescription=desc, outputFile=out))
                self.assertEqual(422, failed.exception.status_code)


class SceneImageTest(unittest.TestCase):
    REFS = None

    def refs(self, d):
        elias, mira = Path(d) / "elias.jpg", Path(d) / "mira.jpg"
        elias.write_bytes(png_bytes())
        mira.write_bytes(png_bytes())
        return [main.CharacterReference(tag="ELIAS", name="Elias", image=str(elias)),
                main.CharacterReference(tag="MIRA_VALE", name="Mira", image=str(mira))]

    def test_scene_prompt_binds_tags_to_reference_images_in_order(self):
        with TemporaryDirectory() as d:
            refs = self.refs(d)
            text, files = main.scene_prompt("[MIRA_VALE] watches [ELIAS] climb the stairs", refs)
            self.assertEqual([refs[1].image, refs[0].image], files)
            self.assertTrue(text.startswith("Image 1 shows Mira. Image 2 shows Elias."), text)
            self.assertIn("Scene: Mira watches Elias climb the stairs", text)
            plain, none = main.scene_prompt("An empty lighthouse at dusk", refs)
            self.assertEqual(("An empty lighthouse at dusk", []), (plain, none))

    def test_character_scene_uses_seedream_edit_and_others_flux(self):
        with TemporaryDirectory() as d, \
                patch.object(main, "seedream_edit", return_value=(png_bytes(), "png")) as edit, \
                patch.object(main, "flux_image", return_value=(png_bytes(), "png")) as flux:
            refs = self.refs(d)
            main.generate_image(main.ImageRequest(prompt="[ELIAS] holds a lantern", outputDir=d, index=1, slot=1,
                                                  characters=refs))
            self.assertEqual([refs[0].image], edit.call_args.args[1])
            self.assertEqual({"width": 1536, "height": 864}, edit.call_args.args[2])
            self.assertIn(main.PROFILE_DEFAULTS["visualStyle"], edit.call_args.args[0])   # kanal stili sahnede
            main.generate_image(main.ImageRequest(prompt="Fog over the sea", outputDir=d, index=1, slot=2,
                                                  characters=refs, format="SHORT"))
            flux.assert_called_once()
            self.assertEqual(1, edit.call_count)

    def test_image_prompts_reject_unknown_or_crowded_tags(self):
        tags = ["ELIAS", "MIRA_VALE"]
        self.assertIsNone(main.check_character_tags([["[ELIAS] waits", "Fog"]], tags))
        self.assertIn("[TOM]", main.check_character_tags([["[TOM] waits"]], tags))
        crowded = main.check_character_tags([["[ELIAS] and [MIRA_VALE] and [ELIAS]", "[ELIAS] [MIRA_VALE] x"]], tags)
        self.assertIsNone(crowded)   # aynı kişi iki kez sayılmaz, iki kişi sınırda
        with patch.object(main, "MAX_CHARACTERS_PER_IMAGE", 1):
            self.assertIn("en fazla 1", main.check_character_tags([["[ELIAS] and [MIRA_VALE]"]], tags))


if __name__ == "__main__":
    unittest.main()
