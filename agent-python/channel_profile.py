"""Kanal profili: üretim talimatlarının kanala özel kısımları.

Spring her istekte kanalın profilini gönderir (Ayarlar > Kanallar). Boş bırakılan alan
aşağıdaki varsayılanı alır; varsayılanlar Curiosity of Things'in talimatlarıdır, yani
profili boş bir kanal bugünkü Curiosity çıktısını üretir. Metinlerin tek kaynağı burası:
Ayarlar ekranı da varsayılanları /agent/profile-defaults ile buradan okur.

Herkes için sabit kalan (kanala bağlı olmayan) kurallar burada DEĞİL: 250 karakter cümle
sınırı, markdown yasağı, uzunluk sınırları main.py'de kodla denetlenir.
"""
from __future__ import annotations

from pydantic import BaseModel

DEFAULTS: dict = {
    "name": "Curiosity of Things",
    # Kanalın konusu, kitlesi ve sunumu (İngilizce: hem Türkçe hem İngilizce talimatlara girer)
    "description": "a faceless English documentary channel about dark history, unsolved mysteries and "
                   "psychology; cinematic, atmospheric narration like a documentary narrator",
    # Senaryo yazarının ton ve yapı kuralları (editör de aynı kurallarla değerlendirir)
    "tone": """- Ton: sinematik, atmosferik, merak uyandıran; bir belgesel anlatıcısının sesi gibi.
- Gerilim baştan sona TIRMANIR; ortada zirve yapıp çözülmez. 'It was over', 'finally', 'the siege ended'
  gibi rahatlama anı yok; olay bitse bile anlatı daha karanlık bir soruya geçer.
- İzleyici baştan sona işin içinde: her bölümde en az bir kez izleyiciye doğrudan dönen ('you') bir an olsun.
  Bunu sona yığma.
- Ders kitabı gibi görüş listesi yok ('Some psychologists believe... Others... Critics...'). Fikirleri
  izleyicinin kendine dair şüphesine dönüştür.
- Epilog ve özet paragrafı yok: kapanıştan önceki paragraflar olanları özetlemesin, gerilimi düşürmesin.
- Klişe belgesel geçişleri ve yapay kalıplar yok: 'little did they know', 'only the beginning',
  'X was right, though not in the way he imagined', 'a detail that is rarely mentioned',
  'worth pausing on'. 'Not X, but Y' yapısını en fazla bir kez kullan.
- Söyleyen sıfatlar ('remarkable', 'extraordinary', 'bizarre') yerine olayı gösteren somut detaylar.
- Doğrulanamayan söylentiyi kesin gerçek gibi sunma.""",
    # Editörün kanal kimliği (incelemede bunlara göre onaylar/reddeder)
    "review": """- Ton: sürekli tırmanan huzursuzluk; rahatlama anı yok, gerilim çözülmez.
- Açı mümkünse izleyicinin kendi psikolojisine döner; izleyici işin içine çekilir.
- Kapanış: çözülmemiş, akılda günlerce kalacak bir soru. Düz özet/kapanış kabul edilemez.""",
    # Görsel yönetmenin kuralları (görsel komutları yazılırken)
    "visualRules": "- İnsan yüzü gösterme: figürler arkası dönük, bulanık ya da anonim olsun.",
    # Her görsel komutunun sonuna eklenen sabit stil (fal.ai Flux)
    "visualStyle": "cinematic eerie liminal atmosphere, degraded analog memory aesthetic, faded nineteen-nineties "
                   "VHS and home video look, subtle chromatic aberration and scanline artifacts, muted nostalgic "
                   "palette of dusty beige, faded red and cold television blue, soft haze and floating dust motes, "
                   "quiet empty spaces, uncanny feeling that something is subtly wrong, faces obscured turned away "
                   "or out of focus, anonymous figures, dreamlike unreliable memory mood, heavy film grain, strong "
                   "vignetting, shallow depth of field, ultra detailed, sharp focus, no text, no logos, no "
                   "watermarks, no gore",
    # Kapak tarzı (İngilizce; ardından yazının yeri eklenir)
    "thumbnailStyle": "one dark, cinematic, high-contrast scene with a single strong subject, "
                      "and 2 lines of huge bold uppercase text",
    # Curiosity kapanış kuralları: senaryo ve açıklama açık bir soruyla biter, düz kapanış/CTA yasak
    "questionEnding": True,
}


class ChannelProfile(BaseModel):
    name: str | None = None
    description: str | None = None
    tone: str | None = None
    review: str | None = None
    visualRules: str | None = None
    visualStyle: str | None = None
    thumbnailStyle: str | None = None
    questionEnding: bool | None = None


def resolve(profile: ChannelProfile | None) -> ChannelProfile:
    """Boş alanları varsayılanla doldurulmuş profil."""
    values = {}
    for key, default in DEFAULTS.items():
        value = getattr(profile, key, None) if profile else None
        empty = value is None or (isinstance(value, str) and not value.strip())
        values[key] = default if empty else (value.strip() if isinstance(value, str) else value)
    return ChannelProfile(**values)
