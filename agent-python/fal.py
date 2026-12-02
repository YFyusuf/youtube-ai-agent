"""fal.ai görsel üretimi: Flux Schnell (IMAGES ve THUMBNAIL), Seedream 4.0 (dizi karakter kartları ve
karakterli sahneler: onaylı kart referans verilir)."""
from __future__ import annotations

import base64
import os
import re

FLUX_URL = "https://fal.run/fal-ai/flux/schnell"
# Karakter kartı: Seedream 4.0 metinden görsel ($0,03/görsel). Karakterli sahneler ileride v4/edit ile.
SEEDREAM_URL = "https://fal.run/fal-ai/bytedance/seedream/v4/text-to-image"
# Karakterli sahne: onaylı karakter kartları referans görsel olarak verilir (en fazla 10)
SEEDREAM_EDIT_URL = "https://fal.run/fal-ai/bytedance/seedream/v4/edit"


class FalError(Exception):
    """Kullanıcıya gösterilebilir görsel üretim hatası."""


def http_error_text(response) -> str:
    """fal.ai'nin reddetme sebebini kullanıcıya gösterilecek kısa Türkçe mesaja çevirir.
    Anahtar hiçbir zaman mesaja girmez (fal.ai cevabında da yok)."""
    status = getattr(response, "status_code", None)
    if status == 401:
        return "fal.ai anahtarı geçersiz ya da okunamadı (401). agent-python/.env içindeki FAL_KEY satırını kontrol et."
    if status == 403:
        return "fal.ai erişimi reddetti (403): hesap kilitli ya da bakiye/ödeme onayı gerekiyor."
    try:
        detail = response.json().get("detail")
    except (ValueError, AttributeError):
        detail = None
    detail = detail if isinstance(detail, str) else (response.text if response is not None else "")
    return f"fal.ai isteği başarısız ({status}): {str(detail)[:200]}"


def decode_data_uri(value: str) -> tuple[bytes, str] | None:
    """"data:image/png;base64,...." → (baytlar, uzantı); data URI değilse None."""
    match = re.match(r"data:(image/[\w.+-]+)?(;base64)?,(.*)", value or "", re.S)
    if not match or not match.group(2):
        return None
    ext = "png" if "png" in (match.group(1) or "") else "jpg"
    return base64.b64decode(match.group(3)), ext


def _run(url: str, payload: dict, timeout: int) -> tuple[bytes, str]:
    """fal.ai'ye istek atar, ilk görseli döndürür. Görsel data URI olarak gelirse (sync_mode)
    indirme gerekmez; CDN linki gelirse indirilir."""
    import requests  # ağ paketi sadece gerçekten görsel üretilirken gerekir

    key = os.getenv("FAL_KEY")
    if not key:
        raise FalError("FAL_KEY tanımlı değil (agent-python/.env).")
    try:
        response = requests.post(
            url,
            headers={"Authorization": f"Key {key}", "Content-Type": "application/json"},
            json=payload,
            timeout=timeout,
        )
        response.raise_for_status()
        info = response.json()["images"][0]
        inline = decode_data_uri(info["url"])
        if inline:
            return inline
        download = requests.get(info["url"], timeout=timeout)
        download.raise_for_status()
    except requests.HTTPError as ex:
        raise FalError(http_error_text(ex.response)) from None
    except requests.RequestException as ex:
        raise FalError(f"fal.ai'ye ulaşılamadı ({type(ex).__name__}); internet bağlantısını kontrol et.") from None
    except (KeyError, IndexError, ValueError, TypeError):
        raise FalError("fal.ai beklenmeyen bir cevap döndürdü.") from None
    # Uzantıyı içerik türünden seç (flux genelde jpeg döndürür)
    ext = "png" if "png" in info.get("content_type", "image/jpeg") else "jpg"
    return download.content, ext


def flux_image(prompt: str, image_size, timeout: int = 120) -> tuple[bytes, str]:
    """image_size: "landscape_16_9" gibi hazır ad ya da {"width": .., "height": ..}.
    Döner: (görsel baytları, uzantı)."""
    return _run(FLUX_URL, {"prompt": prompt, "image_size": image_size, "num_inference_steps": 4,
                           "num_images": 1}, timeout)


def data_uri(path) -> str:
    """Yerel görseli fal'a dosya yüklemeden göndermek için base64 data URI."""
    from pathlib import Path
    file = Path(path)
    kind = "png" if file.suffix.lower() == ".png" else "jpeg"
    return f"data:image/{kind};base64," + base64.b64encode(file.read_bytes()).decode()


def seedream_edit(prompt: str, references: list, image_size, timeout: int = 240) -> tuple[bytes, str]:
    """Seedream 4.0 düzenleme: referans görsellerdeki kişileri koruyarak yeni sahne üretir.
    references: yerel dosya yolları (data URI olarak gider). Alan en az 921.600 piksel olmalı."""
    return _run(SEEDREAM_EDIT_URL, {"prompt": prompt, "image_urls": [data_uri(r) for r in references],
                                    "image_size": image_size, "num_images": 1, "sync_mode": True}, timeout)


def seedream_image(prompt: str, image_size, timeout: int = 180) -> tuple[bytes, str]:
    """Seedream 4.0 metinden görsel. Toplam piksel 960x960 ile 4096x4096 arası olmalı.
    sync_mode: görsel cevabın içinde gelir (fal.media CDN'ine ulaşılamayan ağlarda da çalışır)."""
    return _run(SEEDREAM_URL, {"prompt": prompt, "image_size": image_size, "num_images": 1,
                               "sync_mode": True}, timeout)
