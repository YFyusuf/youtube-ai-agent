"""Gerçek fotoğraf (Pexels): ücretsiz API, ticari kullanım serbest, kaynak göstermek zorunlu değil.

Anahtar: agent-python/.env içinde PEXELS_API_KEY=... (pexels.com/api, ücretsiz).
Dikey fotoğraf aranır; aynı videoda kullanılan fotoğraflar (exclude) atlanır, böylece
"başka görsel" sıradaki sonucu getirir.
"""
from __future__ import annotations

import os

SEARCH_URL = "https://api.pexels.com/v1/search"
PER_PAGE = 30
TARGET_HEIGHT = 2000         # 1080x1920'ye kırpılacak; gereğinden büyük indirme


class StockError(Exception):
    """Kullanıcıya gösterilebilir stok fotoğraf hatası."""


def search(query: str, exclude: set[str], timeout: int = 30) -> dict:
    """İlk kullanılmamış dikey fotoğraf: {"id", "url", "credit"}."""
    import requests  # ağ paketi sadece gerçekten fotoğraf aranırken gerekir

    key = os.getenv("PEXELS_API_KEY")
    if not key:
        raise StockError("PEXELS_API_KEY tanımlı değil (agent-python/.env).")
    try:
        response = requests.get(SEARCH_URL, headers={"Authorization": key}, timeout=timeout,
                                params={"query": query, "orientation": "portrait", "per_page": PER_PAGE})
    except requests.RequestException as ex:
        raise StockError(f"Pexels'e ulaşılamadı ({type(ex).__name__}).") from None
    if response.status_code in (401, 403):
        raise StockError(f"Pexels anahtarı geçersiz ({response.status_code}). agent-python/.env içindeki PEXELS_API_KEY'i kontrol et.")
    if response.status_code == 429:
        raise StockError("Pexels istek sınırı doldu (saatte 200). Biraz sonra tekrar dene.")
    if response.status_code != 200:
        raise StockError(f"Pexels araması başarısız ({response.status_code}).")
    photos = response.json().get("photos") or []
    for photo in photos:
        photo_id = str(photo.get("id"))
        original = (photo.get("src") or {}).get("original")
        if photo_id in exclude or not original:
            continue
        return {"id": photo_id, "url": f"{original}?auto=compress&cs=tinysrgb&h={TARGET_HEIGHT}",
                "credit": f"{photo.get('photographer') or 'Pexels'} / Pexels"}
    raise StockError(f"'{query}' için uygun fotoğraf bulunamadı" + (" (hepsi zaten kullanıldı)" if photos else "")
                     + ". Sorguyu değiştir ya da yapay görsele çevir.")


def download(url: str, timeout: int = 60) -> bytes:
    import requests
    try:
        response = requests.get(url, timeout=timeout)
        response.raise_for_status()
    except requests.RequestException as ex:
        raise StockError(f"Fotoğraf indirilemedi ({type(ex).__name__}).") from None
    return response.content
