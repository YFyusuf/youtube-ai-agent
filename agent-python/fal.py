"""fal.ai Flux Schnell ile görsel üretimi (IMAGES ve THUMBNAIL adımları ortak kullanır)."""
from __future__ import annotations

import os

FLUX_URL = "https://fal.run/fal-ai/flux/schnell"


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


def flux_image(prompt: str, image_size, timeout: int = 120) -> tuple[bytes, str]:
    """image_size: "landscape_16_9" gibi hazır ad ya da {"width": .., "height": ..}.
    Döner: (görsel baytları, uzantı)."""
    import requests  # ağ paketi sadece gerçekten görsel üretilirken gerekir

    key = os.getenv("FAL_KEY")
    if not key:
        raise FalError("FAL_KEY tanımlı değil (agent-python/.env).")
    try:
        response = requests.post(
            FLUX_URL,
            headers={"Authorization": f"Key {key}", "Content-Type": "application/json"},
            json={"prompt": prompt, "image_size": image_size, "num_inference_steps": 4, "num_images": 1},
            timeout=timeout,
        )
        response.raise_for_status()
        info = response.json()["images"][0]
        download = requests.get(info["url"], timeout=timeout)
        download.raise_for_status()
    except requests.HTTPError as ex:
        raise FalError(http_error_text(ex.response)) from None
    except requests.RequestException as ex:
        raise FalError(f"fal.ai'ye ulaşılamadı ({type(ex).__name__}); internet bağlantısını kontrol et.") from None
    except (KeyError, IndexError, ValueError):
        raise FalError("fal.ai beklenmeyen bir cevap döndürdü.") from None
    # Uzantıyı içerik türünden seç (flux genelde jpeg döndürür)
    ext = "png" if "png" in info.get("content_type", "image/jpeg") else "jpg"
    return download.content, ext
