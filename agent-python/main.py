import os
import tempfile
import re
import json
from media_files import cached_media, new_media_file
from fastapi import FastAPI, HTTPException
from pydantic import BaseModel
from dotenv import load_dotenv
from llm import LlmChain, LlmError, LlmUsage, PaidApiApprovalRequired
from render import RenderError, probe_duration, render_video
import metadata
import thumbnail
import package_check
import beats
import cues
import stock_images
import voice_engines
import dialogue
import scenes
import veo
from fal import FalError, flux_image, seedream_edit, seedream_image
from channel_profile import DEFAULTS as PROFILE_DEFAULTS, ChannelProfile, resolve as resolve_profile
from pathlib import Path

load_dotenv()

app = FastAPI(title="Curiosity Agent")

# Metin üretimi: abonelik CLI'leri -> (onaylıysa) ücretli API'ler, bkz. llm.py
llm = LlmChain.from_env()


@app.get("/")
def health():
    return {"status": "ok", "service": "curiosity-agent"}


@app.get("/agent/profile-defaults")
def profile_defaults():
    """Kanal profilinin varsayılanları (Curiosity); Ayarlar ekranında düzenlemek için gösterilir."""
    return PROFILE_DEFAULTS


@app.get("/ping")
def ping():
    return {"message": "Python agent buradan selam gönderiyor"}


class ScriptRequest(BaseModel):
    topic: str
    format: str = "LONG"       # LONG | SHORT
    # Uzun videodan türetilen Short: kaynak senaryo + odaklanılacak an + önerilen kanca
    sourceScript: str | None = None
    angle: str | None = None
    hook: str | None = None
    # Editör önceki versiyonu reddettiyse: o versiyon + editörün notları (yeniden yazım)
    previousScript: str | None = None
    reviewNotes: list[str] = []
    channel: ChannelProfile | None = None   # kanal profili (boş alanlar Curiosity varsayılanı)
    series: "SeriesInfo | None" = None      # dizi bölümüyse dizi, bölüm ve karakterler
    # Kullanıcı onay vermedikçe ücretli API çağrılmaz
    allowPaidApi: bool = False


class SeriesCharacterInfo(BaseModel):
    tag: str                   # senaryodaki etiket ([MIRA_VALE]: "...")
    name: str
    personality: str | None = None


class SeriesInfo(BaseModel):
    name: str
    premise: str | None = None
    episode: int | None = None
    characters: list[SeriesCharacterInfo] = []
    dialogueShare: int | None = None   # konuşma payı sınırı, yüzde (None = %35)

    def tags(self) -> list[str]:
        return [c.tag for c in self.characters]

    def share_limit(self) -> float:
        return dialogue.max_share(self.dialogueShare)


ScriptRequest.model_rebuild()

SOURCE_MAX_CHARS = 16000           # uzun senaryo (eski 15 dk ~2300 kelime ≈ 14 bin karakter; yeni ~9 bin)

# Dizi bölümü: anlatıcı anlatır, karakterler kısa repliklerle konuşur (biçim ve denetim: dialogue.py)
SERIES_RULES = """
DİZİ BÖLÜMÜ: Bu senaryo '{series}' adlı kurgu dizisinin {episode}. bölümü.
Dizinin dünyası: {premise}
KARAKTERLER (etiket, ad, kişilik):
{characters}

Bu bir kurgu hikâye: anlatıcı hikâyeyi anlatır, karakterler zaman zaman kısa repliklerle konuşur.
REPLİK BİÇİMİ (ZORUNLU, kod denetler):
- Konuşma her zaman etiket + iki nokta + çift tırnak: [ETİKET]: "konuşma"
  Örnek: The door was already open. [{example}]: "You shouldn't have come back here." Nobody answered.
- SADECE yukarıdaki etiketleri kullan; yeni karakter konuşturma (gerekirse anlatıcı aktarır).
- Konuşmanın içinde çift tırnak kullanma (gerekirse tek tırnak).
- Replikler kısa olsun (1-2 cümle). Konuşmalar metnin en fazla %{share}'i; gerisini anlatıcı taşır.
- Uzun bölümde en az 4, Short'ta en az 1 replik olsun.
- Karakterler kişiliklerine uygun konuşsun; anlatıcı karakterlerin adını kullanabilir."""

NO_BRACKETS_RULE = "- Sahne yönergesi, kamera notu, köşeli parantez YOK. Sadece seslendirilecek anlatı metni."
SERIES_BRACKETS_RULE = ("- Sahne yönergesi ve kamera notu YOK. Köşeli parantez SADECE replik etiketinde "
                        "([ETİKET]: \"...\"); başka hiçbir yerde kullanma.")


def series_rules(series: SeriesInfo) -> str:
    characters = "\n".join(f"- [{c.tag}] {c.name}: {c.personality or 'kişilik belirtilmedi'}"
                           for c in series.characters) or "- (henüz karakter yok; sadece anlatıcı)"
    return (SERIES_RULES.replace("{series}", series.name)
            .replace("{episode}", str(series.episode or 1))
            .replace("{premise}", series.premise or "belirtilmedi")
            .replace("{characters}", characters)
            .replace("{share}", str(round(100 * series.share_limit())))
            .replace("{example}", series.characters[0].tag if series.characters else "TAG"))

DERIVED_RULES = """
KAYNAK: Bu Short, kanalın aşağıdaki uzun videosundan türetiliyor.
- SADECE şu ana odaklan: {angle}
- Önerilen kanca: "{hook}" (iyileştirebilirsin ama aynı etkiyi koru, kanca kuralına uy).
- Kaynaktaki gerçekleri, isimleri, tarihleri değiştirme; kaynakta olmayan olay uydurma.
- Kaynak cümleleri kopyalama; Short için baştan, daha sıkı yaz.

KAYNAK SENARYO:
{source}
"""


def script_prompt(request: ScriptRequest) -> str:
    is_short = request.format == "SHORT"
    profile = resolve_profile(request.channel)
    short_rules = SHORT_FORMAT_RULES.replace("{short_closing}", SHORT_QUESTION_CLOSING if profile.questionEnding else "")
    rules = (SCRIPT_SYSTEM_RULES.replace("{format_rules}", short_rules if is_short else LONG_FORMAT_RULES)
             .replace("{name}", profile.name).replace("{description}", profile.description)
             .replace("{tone}", profile.tone)
             .replace("{closing}", QUESTION_CLOSING if profile.questionEnding else OPEN_CLOSING))
    derived = ""
    if request.sourceScript:
        derived = (DERIVED_RULES.replace("{angle}", request.angle or "kaynağın en çarpıcı anı")
                   .replace("{hook}", request.hook or "")
                   .replace("{source}", request.sourceScript[:SOURCE_MAX_CHARS]))
    series = ""
    if request.series:
        rules = rules.replace(NO_BRACKETS_RULE, SERIES_BRACKETS_RULE)
        series = series_rules(request.series)
    revision = ""
    if request.previousScript and request.reviewNotes:
        notes = "\n".join(f"- {n}" for n in request.reviewNotes)
        revision = (REVISION_RULES.replace("{notes}", notes)
                    .replace("{previous}", request.previousScript[:SOURCE_MAX_CHARS]))
    return f"{rules}{series}{derived}{revision}\n\nKONU: {request.topic}\n\nŞimdi bu konu için tam senaryoyu yaz:"


REVISION_RULES = """
YENİDEN YAZIM: Editör aşağıdaki önceki versiyonu reddetti. Notların HEPSİNİ düzelterek senaryoyu
baştan yaz. İyi çalışan bölümleri (güçlü imgeler, doğru gerçekler) koru; notlarda sorunlu denen
kısımları değiştir ya da çıkar. Yukarıdaki tüm kurallar aynen geçerli.

EDİTÖR NOTLARI:
{notes}

ÖNCEKİ VERSİYON:
{previous}
"""


# Formata göre uzunluk ve açılış kuralları (ortak kurallar SCRIPT_SYSTEM_RULES'ta)
LONG_FORMAT_RULES = """- Uzunluk: yaklaşık 1200-1500 kelime (≈8-10 dk). Akıcı, sürükleyici, dolgusuz bir anlatı;
  her paragraf izleyiciyi bir sonrakine taşısın, tekrar ve uzun arka plan yok.
- AÇILIŞ (ilk ~30 sn, ilk 80 kelime) videonun kaderini belirler; izleyicinin çoğu burada gider:
  * İLK CÜMLE kancadır: en fazla 20 kelime; konunun en çarpıcı/rahatsız edici detayı ya da
    doğrudan izleyiciye dönük bir iddia. Tarihle, yer/isimle, arka planla ya da
    'In nineteen fifty-nine...', 'On a cold night...' gibi yavaş bir girişle BAŞLAMA.
  * İlk 80 kelime içinde videonun peşine düşeceği merkezi SORUYU açıkça sor (soru işaretiyle);
    cevabı hemen verme, izleyici cevabı merak ederek kalsın.
  * 'In this video', 'today we', 'welcome', 'let's dive in' gibi tanıtım/kanal cümleleri YOK.
  * Arka plan bilgisi kancadan ve sorudan SONRA gelir."""

SHORT_FORMAT_RULES = """- Bu bir YouTube Shorts / Instagram Reels senaryosu: dikey video, yaklaşık 45-70 saniye.
- Uzunluk: 110-170 kelime. Tek bir çarpıcı an ya da fikir; arka plan anlatma,
  doğrudan olayın en tuhaf noktasına gir. Dolgu cümle yok.
- İLK CÜMLE kancadır: en fazla 14 kelime, izleyiciyi ilk saniyede durdurmalı
  (çarpıcı bir iddia, rahatsız edici bir detay ya da doğrudan izleyiciye dönük bir cümle).
  Tarihle, isimle ya da 'In nineteen fifty-nine...' gibi yavaş bir girişle başlama.
- Her cümle bir öncekinden daha güçlü olsun; merak ve gerilim hiç düşmesin.{short_closing}"""

# Kanal profilinde "soruyla biter" açıksa (Curiosity)
SHORT_QUESTION_CLOSING = """
- 'Follow for more', 'part two', 'like and subscribe' gibi çağrılar YOK.
- Son soru izleyiciyi videoyu baştan izlemeye itsin."""

# Kanala özel kısımlar ({name}, {description}, {tone}, {closing}) kanal profilinden gelir (channel_profile.py)
SCRIPT_SYSTEM_RULES = """Sen '{name}' adlı bir YouTube kanalı için senaryo yazan usta bir yazarsın.
Kanal: {description}.

TEMEL KURALLAR:
- Senaryoyu İNGİLİZCE yaz.
{format_rules}
- Yılları rakamla değil yazıyla yaz (örn. '1947' DEĞİL 'nineteen forty-seven').
""" + NO_BRACKETS_RULE + """
- Hiçbir cümle 250 karakteri geçmesin. Uzun cümleleri doğal yerlerden böl.

RİTİM VE CÜMLE YAPISI — EN ÖNEMLİ KURAL:
Cümle uzunluklarını ÇEŞİTLENDİR. Kısa, orta ve uzun cümleleri harmanla.
Aşağıdaki iki hata YAPAY ve UCUZ durur; ASLA yapma:

  HATA 1 — Art arda çok kısa, parçalı cümleler:
  KÖTÜ: "No wreckage. No bodies. No explanation. Just silence."
  İYİ: "There was no wreckage, no bodies, no explanation left behind — only a silence that refused to answer."

  HATA 2 — Aynı kelimeyle başlayan paralel cümle dizisi:
  KÖTÜ: "It did not fall quietly. It did not fall alone. It did not fall without a trace."
  İYİ: "It fell in a way no one could explain, dragging its silence down with it, leaving nothing behind to study."

Kural: Peş peşe İKİDEN fazla cümle aynı kelimeyle başlamasın.
Kural: Peş peşe üç cümlenin üçü de altı kelimeden kısa olmasın.
Virgül, uzun tire ve bağlaçlarla cümleleri birbirine bağlayarak akış yarat; makineli tüfek gibi kısa cümlelerle değil.

TON VE YAPI (editör senaryoyu bu kurallarla değerlendirir):
{tone}
- Başlık, markdown işareti (#, *, **), madde işareti ya da bölüm adı YOK. İlk satır doğrudan anlatının ilk cümlesi.

{closing}
"""

QUESTION_CLOSING = """KAPANIŞ:
- ASLA düz bir kapanışla bitirme ('that's the story', 'thanks for watching' gibi).
- Sonu, geriye çekilip düşündüren bir SORU ya da çözülmemiş bir gizemle bitir.
- Senaryonun SON cümlesi soru işaretiyle (?) bitmek ZORUNDA.
- Bu kapanış izleyicinin aklında günlerce kalmalı."""

# Kanal profilinde "soruyla biter" kapalıysa
OPEN_CLOSING = """KAPANIŞ:
- Düz bir özetle bitirme; güçlü ve akılda kalan bir son yaz."""

# --- Doğrulama katmanı ---
# Kurallar prompt'ta da yazıyor ama LLM'e güvenmiyoruz:
# burada deterministik olarak kontrol edilir, ihlal varsa hata geri
# beslenip senaryo yeniden ürettirilir (CLAUDE.md, Bölüm 4.2).

MAX_SENTENCE_LENGTH = 250          # XTTS v2 cümle başına limit
# Uzun video 8-10 dk (2026-12-04, Studio: 13-15 dk'lık videolar ortalama 2-3 dk izleniyordu, ~%22)
LONG_TARGET_WORDS = "1200-1500"
MIN_WORD_COUNT = 1050              # hedefin çok altı kabul edilmez
MAX_WORD_COUNT = 1700              # model uzatmaya meyilli; üstü yeniden yazdırılır
SHORT_MIN_WORDS = 100              # Short hedefi 110-170 kelime (≈45-70 sn)
SHORT_MAX_WORDS = 180
SHORT_HOOK_MAX_WORDS = 16          # Short'un ilk cümlesi (kanca) kısa olmalı
LONG_HOOK_MAX_WORDS = 20           # uzun videonun ilk cümlesi (kanca)
OPENING_WORDS = 80                 # uzun video: ilk ~30 sn; merkezi soru burada sorulmalı
# İlk cümlede yavaş giriş: tarih/zaman/masal kalıbıyla başlamak (Studio: izleyici ilk dakikada gidiyor)
SLOW_OPENING = re.compile(
    # "In nineteen fifty-nine", "On the night of", "On a cold night", "Once upon", "It was a quiet evening"
    r"^(?:(?:in|on|by|during|back in)\s+(?:(?:the|a|an)\s+(?:\w+\s+)?)?(?:year|summer|winter|spring|autumn|fall|"
    r"night|morning|evening|day|early|late|nineteen|eighteen|seventeen|sixteen|two thousand|\d{3,4})\b|once upon|"
    r"long ago|it was (?:a|an|the) (?:\w+ )?(?:night|day|morning|evening|afternoon|winter|summer|autumn|spring)\b)",
    re.IGNORECASE)
# Açılışta tanıtım/kanal cümlesi: izleyiciye "bekle" der, merak değil
OPENING_FILLER = ["in this video", "today we", "today, we", "welcome to", "welcome back", "let's dive",
                  "let's take a look", "before we begin", "before we start", "don't forget to subscribe"]
MAX_GENERATION_ATTEMPTS = 3        # validate başarısızsa en fazla bu kadar yeniden üretim

# Satır başında başlık/markdown/madde işareti (#, *, -, >, "1.")
MARKUP_LINE = re.compile(r"^\s*(#|\*|-\s|>|\d+[.)]\s)")

# Editörün yapay bulduğu belgesel klişeleri (küçük harfle aranır)
BANNED_CLICHES = [
    "little did they know",
    "only the beginning",
    "though not in the way he imagined",
    "though not in the way she imagined",
    "though not in the way they imagined",
    "rarely mentioned",
    "worth pausing on",
]

# Kapanışta geçmesi yasak kalıplar (küçük harfe çevrilip aranır)
BANNED_CLOSING_PATTERNS = [
    "that's the story",
    "that is the story",
    "thanks for watching",
    "thank you for watching",
    "in conclusion",
    "to sum up",
    "and that's how",
    "the end.",
    "subscribe",
    "follow for more",
    "part 2",
    "part two",
]


def split_sentences(script: str) -> list[str]:
    # Cümlelere böl (basit ama iş görür)
    sentences = re.split(r'(?<=[.!?])\s+', script.strip())
    return [s.strip() for s in sentences if s.strip()]


def validate_script(script: str, check_min_length: bool = True, is_short: bool = False,
                    question_ending: bool = True, series_tags: list[str] | None = None,
                    dialogue_share: float = dialogue.MAX_DIALOGUE_SHARE) -> list[str]:
    """Deterministik kural kontrolleri. Boş liste dönerse senaryo geçerli.
    Hata mesajları LLM'e geri beslenir, o yüzden spesifik yazılır.
    check_min_length=False: elle girilen senaryolar kelime sayısına
    takılmadan kontrol edilir. is_short: Shorts/Reels uzunluk ve kanca kuralları."""
    errors: list[str] = []
    sentences = split_sentences(script)

    if not sentences:
        return ["Senaryo boş."]

    # 0) Biçimlendirme: başlık/markdown satırları seslendirmede aynen okunur
    marked = [l.strip() for l in script.splitlines() if MARKUP_LINE.match(l) or "**" in l or "__" in l]
    if marked:
        errors.append(
            "Başlık, markdown ya da madde işareti var; seslendirmede okunur. Sadece düz anlatı metni yaz: "
            f"\"{marked[0][:60]}\""
        )

    # 0b) Klişe belgesel kalıpları (editörün yapay bulduğu ifadeler)
    lowered = script.lower()
    cliches = [c for c in BANNED_CLICHES if c in lowered]
    if cliches:
        errors.append(f"Klişe kalıplar var, kullanma: {', '.join(cliches)}.")

    # 1) XTTS v2 limiti: 250 karakteri geçen cümle olamaz
    long_sentences = [s for s in sentences if len(s) > MAX_SENTENCE_LENGTH]
    for s in long_sentences[:5]:
        errors.append(
            f"{len(s)} karakterlik cümle var, limit {MAX_SENTENCE_LENGTH}. "
            f"Bu cümleyi doğal bir yerinden böl: \"{s[:80]}...\""
        )

    # 2) Kapanış çözülmemiş bir soruyla bitmek zorunda (Curiosity kimliği; kanal profilinden)
    if question_ending and not sentences[-1].endswith("?"):
        errors.append(
            "Senaryonun son cümlesi soru işaretiyle bitmiyor. "
            "Kapanış, izleyicinin aklında kalacak çözülmemiş bir SORU olmalı."
        )

    # 3) Yasaklı kapanış kalıpları (son ~400 karakterde aranır)
    tail = script.strip()[-400:].lower()
    for pattern in (BANNED_CLOSING_PATTERNS if question_ending else []):
        if pattern in tail:
            errors.append(
                f"Kapanışta yasaklı kalıp geçiyor: \"{pattern}\". "
                "Düz kapanış yasak; gizemi çözmeden soruyla bitir."
            )

    # 4) Art arda üç cümle aynı kelimeyle başlayamaz
    for i in range(len(sentences) - 2):
        starts = [sent.split()[0].lower() for sent in sentences[i:i + 3] if sent.split()]
        if len(starts) == 3 and starts[0] == starts[1] == starts[2]:
            errors.append(
                f"Peş peşe üç cümle \"{starts[0]}\" kelimesiyle başlıyor. "
                "Cümle başlangıçlarını çeşitlendir."
            )
            break  # aynı türden tek hata yeter, LLM'i boğma

    # 5) Uzunluk
    word_count = len(script.split())
    if check_min_length and not is_short and not MIN_WORD_COUNT <= word_count <= MAX_WORD_COUNT:
        errors.append(
            f"Senaryo {word_count} kelime; en az {MIN_WORD_COUNT}, en fazla {MAX_WORD_COUNT} "
            f"(hedef {LONG_TARGET_WORDS}, ≈8-10 dk)."
            + (" Dolguyu kes, en güçlü anları bırak." if word_count > MAX_WORD_COUNT else "")
        )
    if check_min_length and is_short and not SHORT_MIN_WORDS <= word_count <= SHORT_MAX_WORDS:
        errors.append(
            f"Short senaryosu {word_count} kelime; {SHORT_MIN_WORDS}-{SHORT_MAX_WORDS} arası olmalı "
            "(hedef 110-170, ≈45-70 sn)."
        )

    # 6) Short'un ilk cümlesi kancadır: kaydıran izleyiciyi ilk saniyede durdurmalı
    if is_short:
        hook = len(sentences[0].split())
        if hook > SHORT_HOOK_MAX_WORDS:
            errors.append(
                f"İlk cümle {hook} kelime; Short'ta kanca en fazla {SHORT_HOOK_MAX_WORDS} kelime olmalı. "
                "Doğrudan en çarpıcı detayla başla."
            )

    # 6b) Açılış (her format): yavaş giriş ve tanıtım cümlesi yok; uzun videoda kanca kısa ve
    #     ilk ~30 sn'de merkezi soru (dizi bölümü hariç: orada sahneyle açılır)
    opening_text = " ".join(dialogue.plain(script).split()[:OPENING_WORDS])
    first = dialogue.plain(sentences[0]).strip(' "')
    if SLOW_OPENING.match(first):
        errors.append(
            f"Yavaş giriş: \"{first[:60]}\". Tarih/zaman ya da masal kalıbıyla başlama; "
            "ilk cümle konunun en çarpıcı detayı ya da izleyiciye dönük bir iddia olsun."
        )
    filler = [f for f in OPENING_FILLER if f in opening_text.lower()]
    if filler:
        errors.append(f"Açılışta tanıtım cümlesi var (\"{filler[0]}\"); doğrudan kancayla başla.")
    if not is_short:
        hook = len(sentences[0].split())
        if hook > LONG_HOOK_MAX_WORDS:
            errors.append(
                f"İlk cümle {hook} kelime; kanca en fazla {LONG_HOOK_MAX_WORDS} kelime olmalı. "
                "Doğrudan en çarpıcı detayla başla."
            )
        if series_tags is None and "?" not in opening_text:
            errors.append(
                f"İlk {OPENING_WORDS} kelimede (≈30 sn) soru yok. Videonun peşine düşeceği merkezi soruyu "
                "açılışta açıkça sor; cevabı hemen verme."
            )

    # 7) Dizi bölümü: replik biçimi, etiketler, anlatım ağırlığı (dialogue.py)
    if series_tags is not None:
        errors.extend(dialogue.validate(script, series_tags, "SHORT" if is_short else "LONG", dialogue_share))

    return errors


def analyze_script(script: str) -> dict:
    # Bilgilendirme amaçlı metrikler (doğrulamadan bağımsız)
    sentences = split_sentences(script)
    long_sentences = [s for s in sentences if len(s) > MAX_SENTENCE_LENGTH]
    return {
        "wordCount": len(script.split()),
        "sentenceCount": len(sentences),
        "longSentenceCount": len(long_sentences),
    }


def ask(prompt: str, usage: LlmUsage, allow_paid: bool) -> str:
    """Zincirden metin ister. Ücretli API onayı gerekiyorsa 402, hiçbir model
    cevap veremezse 503 döner; Spring bu mesajı adım loguna yazar."""
    try:
        return usage.add(llm.complete(prompt, allow_paid=allow_paid))
    except PaidApiApprovalRequired as ex:
        raise HTTPException(status_code=402, detail={"code": "PAID_API_APPROVAL_REQUIRED", "message": str(ex)})
    except LlmError as ex:
        raise HTTPException(status_code=503, detail=str(ex))


@app.post("/agent/script")
def generate_script(request: ScriptRequest):
    """generate → validate → regenerate döngüsü.
    Doğrulama hataları bir sonraki denemenin prompt'una geri beslenir.
    MAX_GENERATION_ATTEMPTS denemede geçemezse son senaryo valid=False ile döner;
    kabul/ret kararı orkestratörün (Spring)."""
    topic = request.topic
    is_short = request.format == "SHORT"
    base_prompt = script_prompt(request)

    script = ""
    errors: list[str] = []
    attempt_errors: list[list[str]] = []   # geçemeyen her denemenin hataları (adım loguna yazılır)
    usage = LlmUsage()

    for attempt in range(1, MAX_GENERATION_ATTEMPTS + 1):
        prompt = base_prompt
        if errors:
            feedback = "\n".join(f"- {e}" for e in errors)
            prompt += (
                "\n\nÖNCEKİ DENEMEN AŞAĞIDAKİ KURALLARI İHLAL ETTİ. "
                "BU HATALARIN HİÇBİRİNİ TEKRARLAMADAN SENARYOYU BAŞTAN YAZ:\n"
                + feedback
            )

        script = ask(prompt, usage, request.allowPaidApi)
        errors = validate_script(script, is_short=is_short,
                                 question_ending=resolve_profile(request.channel).questionEnding,
                                 series_tags=request.series.tags() if request.series else None,
                                 dialogue_share=request.series.share_limit() if request.series
                                 else dialogue.MAX_DIALOGUE_SHARE)

        if not errors:
            return {
                "topic": topic,
                "script": script,
                "valid": True,
                "attempts": attempt,
                "errors": [],
                "analysis": analyze_script(script),
                "llm": usage.summary(),
                "attemptErrors": attempt_errors,
            }

        attempt_errors.append(errors)
        print(f"Deneme {attempt}: {len(errors)} doğrulama hatası, yeniden üretilecek: " + " | ".join(errors))

    return {
        "topic": topic,
        "script": script,
        "valid": False,
        "attempts": MAX_GENERATION_ATTEMPTS,
        "errors": errors,
        "analysis": analyze_script(script),
        "llm": usage.summary(),
        "attemptErrors": attempt_errors[:-1],   # sonuncusu zaten "errors"
    }


# =====================================================================
# SHORT_IDEAS — uzun videonun senaryosundan ayrı Short olacak anlar
# Model önerir, kod doğrular (sayı, kanca uzunluğu, farklılık); max 3 deneme.
# =====================================================================

class ShortIdeasRequest(BaseModel):
    topic: str
    script: str
    count: int = 3
    channel: ChannelProfile | None = None   # kanal profili (boş alanlar Curiosity varsayılanı)
    allowPaidApi: bool = False


SHORT_IDEAS_PROMPT = """You are the Shorts editor of '{name}': {description}.
Below is the script of one of our long videos.

Pick {count} DIFFERENT moments from it that would each work as a standalone 45-70 second
YouTube Short / Instagram Reel. Each must stand on its own without the rest of the video,
have one striking, disturbing detail at its core{ending}. Do not pick the
same moment twice; prefer moments that pull the viewer's own psychology in.

For each idea return:
- "title": a short working title in English (at most 60 characters)
- "hook": the opening sentence of the Short, English, at most {hook_max} words, stops the scroll
  in the first second; never start with a date or a name
- "angle": 1-2 sentences in Turkish: which moment of the script, and what makes it unsettling

Return ONLY JSON: {{"ideas": [{{"title": "...", "hook": "...", "angle": "..."}}]}}

TOPIC: {topic}

SCRIPT:
{script}"""


def parse_ideas(raw: str) -> list[dict]:
    cleaned = re.sub(r"^```(json)?|```$", "", raw.strip(), flags=re.MULTILINE).strip()
    data = json.loads(cleaned)
    ideas = data.get("ideas") if isinstance(data, dict) else None
    if not isinstance(ideas, list):
        raise ValueError("'ideas' listesi yok")
    return [{k: re.sub(r"\s+", " ", str(i.get(k) or "")).strip() for k in ("title", "hook", "angle")}
            for i in ideas if isinstance(i, dict)]


def validate_ideas(ideas: list[dict], count: int) -> list[str]:
    errors = []
    if len(ideas) != count:
        errors.append(f"Tam {count} fikir gerekli ({len(ideas)}).")
    for n, idea in enumerate(ideas, start=1):
        if not 3 <= len(idea["title"]) <= 60:
            errors.append(f"Fikir {n}: başlık 3-60 karakter olmalı ({len(idea['title'])}).")
        hook_words = len(idea["hook"].split())
        if not 3 <= hook_words <= SHORT_HOOK_MAX_WORDS:
            errors.append(f"Fikir {n}: kanca 3-{SHORT_HOOK_MAX_WORDS} kelime olmalı ({hook_words}).")
        if len(idea["angle"]) < 20:
            errors.append(f"Fikir {n}: 'angle' hangi anı anlattığını söylemeli.")
    for key, label in (("title", "başlık"), ("hook", "kanca")):
        values = [i[key].lower() for i in ideas]
        if len(set(values)) != len(values):
            errors.append(f"Fikirlerin {label}ları birbirinden farklı olmalı.")
    return errors


@app.post("/agent/short-ideas")
def short_ideas(request: ShortIdeasRequest):
    if len(request.script.split()) < 150:
        raise HTTPException(status_code=422, detail="Kaynak senaryo çok kısa; Short çıkarılacak kadar malzeme yok.")
    profile = resolve_profile(request.channel)
    base_prompt = SHORT_IDEAS_PROMPT.format(count=request.count, hook_max=SHORT_HOOK_MAX_WORDS,
                                            topic=request.topic, script=request.script[:SOURCE_MAX_CHARS],
                                            name=profile.name, description=profile.description,
                                            ending=" and end on an unresolved question" if profile.questionEnding else "")
    usage = LlmUsage()
    errors: list[str] = []
    for _ in range(MAX_GENERATION_ATTEMPTS):
        prompt = base_prompt
        if errors:
            prompt += ("\n\nYOUR PREVIOUS ANSWER BROKE THESE RULES. FIX ALL OF THEM:\n"
                       + "\n".join(f"- {e}" for e in errors))
        try:
            ideas = parse_ideas(ask(prompt, usage, request.allowPaidApi))
        except (ValueError, TypeError) as ex:
            errors = [f"Geçerli JSON döndürülmedi: {ex}"]
            continue
        errors = validate_ideas(ideas, request.count)
        if not errors:
            return {"ideas": ideas, "llm": usage.summary()}
    raise HTTPException(status_code=422, detail="Model kurallara uyan fikir üretemedi: " + " ".join(errors))


# =====================================================================
# SCRIPT_REVIEW — senaryoyu içerik/kalite açısından incele
# İki katman: deterministik kural kontrolleri (kelime sayısı hariç)
# + Gemini'nin editör gözüyle ton/ritim/kapanış değerlendirmesi.
# =====================================================================

class ReviewRequest(BaseModel):
    topic: str
    script: str
    format: str = "LONG"       # LONG | SHORT
    channel: ChannelProfile | None = None   # kanal profili (boş alanlar Curiosity varsayılanı)
    series: SeriesInfo | None = None        # dizi bölümüyse: replikler ve karakterler de denetlenir
    # Kullanıcı onay vermedikçe ücretli API çağrılmaz
    allowPaidApi: bool = False


SERIES_REVIEW_NOTE = """6. Bu bir kurgu dizinin bölümü. Anlatıcı metni ve [ETİKET]: "..." biçimli karakter replikleri
   var; bu biçim DOĞRU ve zorunlu, kusur sayma. Karakterler tutarlı ve kişiliklerine uygun mu konuşuyor:
{characters}
   Replikler doğal mı, yoksa hikâyeyi açıklamak için zorla mı konuşuyorlar?"""


REVIEW_PROMPT = """Sen '{name}' adlı YouTube kanalının acımasız ama adil baş editörüsün.
Kanal: {description}.
Aşağıdaki İngilizce senaryoyu incele. Kanalın kimliği şu:
{review}

ŞUNLARI DENETLE:
1. Ton tutarlı mı, gerilim gerçekten tırmanıyor mu, ortada sarkan/sıkıcı bölüm var mı?
2. Yapay zeka ürünü olduğu belli olan kalıplar var mı: aynı yapıda peş peşe cümleler,
   makineli tüfek gibi kısa cümle dizileri, klişe belgesel dili ("little did they know" vb.)?
3. {closing_check}
4. AÇILIŞ (en önemli ölçüt; izleyicinin çoğu ilk 30 sn'de gidiyor): ilk cümle tek başına izleyiciyi
   durduruyor mu? İlk ~30 sn'de izleyicinin cevabını merak edeceği bir soru/açık döngü kuruluyor mu?
   Arka planla, tarihle ya da yavaş bir sahne tasviriyle mi açılıyor? Açılış zayıfsa approved=false
   ve issues'a açılışın nasıl güçleneceğini yaz.
{format_note}

SADECE şu formatta bir JSON nesnesi döndür, başka hiçbir şey yazma:
{"approved": true/false, "verdict": "tek cümlelik genel değerlendirme (Türkçe)", "issues": ["sorun 1 (Türkçe)", "sorun 2", ...]}

approved=false ise issues boş olamaz. Küçük üslup önerileri approved=true iken de issues'a yazılabilir.

KONU: {topic}

SENARYO:
{script}"""


SHORT_REVIEW_NOTE = """5. Bu bir Shorts/Reels senaryosu (≈60 sn, dikey): ilk cümle kaydıran izleyiciyi tek başına
   durduruyor mu? Dolgu ya da arka plan anlatımı var mı? Kısa olması kusur DEĞİL."""


@app.post("/agent/review")
def review_script(request: ReviewRequest):
    # 1) Deterministik kontroller — kelime sayısı hariç (elle girilen
    #    kısa test senaryoları da incelenebilsin)
    is_short = request.format == "SHORT"
    profile = resolve_profile(request.channel)
    hard_errors = validate_script(request.script, check_min_length=False, is_short=is_short,
                                  question_ending=profile.questionEnding,
                                  series_tags=request.series.tags() if request.series else None,
                                  dialogue_share=request.series.share_limit() if request.series
                                  else dialogue.MAX_DIALOGUE_SHARE)

    # 2) Editör incelemesi (kanal kimliği profilden)
    notes = SHORT_REVIEW_NOTE if is_short else ""
    if request.series:
        characters = "\n".join(f"   - [{c.tag}] {c.name}: {c.personality or '-'}" for c in request.series.characters)
        notes += "\n" + SERIES_REVIEW_NOTE.replace("{characters}", characters or "   - (karakter yok)")
    prompt = (REVIEW_PROMPT.replace("{format_note}", notes)
              .replace("{name}", profile.name).replace("{description}", profile.description)
              .replace("{review}", profile.review)
              .replace("{closing_check}", "Kapanış sorusu gerçekten güçlü mü, yoksa zorlama/basmakalıp mı?"
                       if profile.questionEnding else "Kapanış güçlü ve akılda kalıcı mı, yoksa düz bir özet mi?")
              .replace("{topic}", request.topic).replace("{script}", request.script))

    last_error = "bilinmiyor"
    usage = LlmUsage()
    for _ in range(3):
        raw = ask(prompt, usage, request.allowPaidApi)
        try:
            cleaned = re.sub(r"^```(json)?|```$", "", raw.strip(), flags=re.MULTILINE).strip()
            data = json.loads(cleaned)
            if isinstance(data, dict) and "approved" in data:
                gemini_approved = bool(data.get("approved"))
                issues = [str(i) for i in data.get("issues", [])]
                verdict = str(data.get("verdict", ""))
                return {
                    # Kural ihlali varsa Gemini onaylasa bile geçemez
                    "approved": gemini_approved and not hard_errors,
                    "verdict": verdict,
                    "issues": issues,
                    "hardErrors": hard_errors,
                    "llm": usage.summary(),
                }
            last_error = "JSON'da 'approved' alanı yok"
        except (json.JSONDecodeError, TypeError) as e:
            last_error = f"JSON parse hatası: {e}"
        print(f"Review yanıtı geçersiz döndü ({last_error}), yeniden denenecek.")

    raise HTTPException(
        status_code=502,
        detail=f"Model geçerli bir inceleme döndürmedi: {last_error}"
    )


# =====================================================================
# SCRIPT_SPLIT — senaryoyu part'lara böl
# Bir part = bir ses dosyası (audio/part-01.wav) + bir görsel (images/part-01.jpg)
# =====================================================================

# Bölüm (part) başına hedef kelime: ~280 kelime ≈ 2 dk anlatım = 1 ses dosyası.
# Her bölümün sesi boyunca IMAGES_PER_PART görsel sırayla döner (kullanıcının eski düzeni:
# az sayıda uzun ses dosyası, ses başına birkaç görsel). 10 dk'lık video ≈ 5 bölüm.
PART_TARGET_WORDS = 280
# Short (110-170 kelime) tek bölüm: bir ses dosyası + 5 görsel
SHORT_PART_TARGET_WORDS = 400

# Elle bölme ayracı: tek başına bir satırda üç veya daha fazla tire (---)
PART_SEPARATOR = re.compile(r"^\s*-{3,}\s*$", re.MULTILINE)


class SplitRequest(BaseModel):
    script: str
    format: str = "LONG"       # LONG | SHORT


def auto_split(script: str, target: int = PART_TARGET_WORDS) -> list[str]:
    # Cümle cümle biriktir, ~target kelimede bir part kapat. Karakter repliği bölünmez (dialogue.units)
    sentences = dialogue.units(script, split_sentences) if dialogue.has_dialogue(script) else split_sentences(script)
    parts: list[str] = []
    current: list[str] = []
    word_count = 0

    for sentence in sentences:
        current.append(sentence)
        word_count += len(sentence.split())
        if word_count >= target:
            parts.append(" ".join(current))
            current, word_count = [], 0

    if current:
        tail = " ".join(current)
        # Kuyruk çok kısaysa ayrı bir part yapma, son parta yapıştır
        if parts and len(tail.split()) < target // 2:
            parts[-1] += " " + tail
        else:
            parts.append(tail)

    return parts


@app.post("/agent/split")
def split_script(request: SplitRequest):
    script = request.script.strip()
    if not script:
        raise HTTPException(status_code=400, detail="Senaryo boş, bölünecek bir şey yok.")

    if PART_SEPARATOR.search(script):
        # Kullanıcı part'ları --- ile elle ayırmış: aynen kullan,
        # kelime hesabına hiç girme (bir blok = bir part)
        parts = [p.strip() for p in PART_SEPARATOR.split(script) if p.strip()]
        mode = "manual"
    else:
        parts = auto_split(script, SHORT_PART_TARGET_WORDS if request.format == "SHORT" else PART_TARGET_WORDS)
        mode = "auto"

    if not parts:
        raise HTTPException(status_code=400, detail="Bölme sonucunda hiç part çıkmadı.")

    # Güvenlik: 250 karakteri aşan cümle TTS'te patlar; hangi modda olursa
    # olsun burada yakala ki hata TTS adımında değil bölme anında görülsün
    problems: list[str] = []
    for i, part in enumerate(parts, start=1):
        for s in split_sentences(part):
            if len(s) > MAX_SENTENCE_LENGTH:
                problems.append(
                    f"Part {i}: {len(s)} karakterlik cümle var, limit {MAX_SENTENCE_LENGTH}. "
                    f"Cümle: \"{s[:80]}...\""
                )
    if problems:
        raise HTTPException(
            status_code=400,
            detail="Bölme durduruldu; seslendirmede patlayacak cümleler var:\n"
                   + "\n".join(problems)
        )

    return {"parts": parts, "partCount": len(parts), "mode": mode}


# =====================================================================
# IMAGE_PROMPT — her part için Gemini'den görsel prompt'u iste
# =====================================================================

class ImagePromptRequest(BaseModel):
    topic: str
    parts: list[str]
    format: str = "LONG"       # LONG | SHORT
    perPart: int = 1           # bölüm başına görsel sayısı (Spring 5 gönderir)
    channel: ChannelProfile | None = None   # kanal profili (boş alanlar Curiosity varsayılanı)
    # Dizi bölümü: karakter geçen görsel komutta [ETİKET] ile yazılır; görünüş onaylı karttan gelir
    characters: list[SeriesCharacterInfo] = []
    # Kullanıcı onay vermedikçe ücretli API çağrılmaz
    allowPaidApi: bool = False


MAX_CHARACTERS_PER_IMAGE = 2
PROMPT_TAG = re.compile(r"\[([^\]\n]{1,40})\]")

CHARACTER_IMAGE_RULES = """
KARAKTERLER: Bu bir kurgu dizinin bölümü. Bir görselde dizi karakteri görünüyorsa komutta adını değil
etiketini köşeli parantezle yaz, örneğin: "[{example}] stands at the top of a spiral staircase, holding a lantern".
- Karakterin yüzünü, saçını, yaşını, kıyafetini TARİF ETME: görünüşü onaylı karakter görselinden alınır.
  Sadece ne yaptığını, nerede durduğunu, duruşunu ve ifadesini yaz.
- Bir görselde en fazla {max} karakter. Her görselde karakter olmak zorunda değil; mekân, nesne ve
  atmosfer görselleri de olsun. Konuşan ya da anlatılan karaktere o anın görselinde yer ver.
- Sadece şu etiketler: {tags}. Köşeli parantezi başka hiçbir şey için kullanma."""


def check_character_tags(prompts: list[list[str]], tags: list[str]) -> str | None:
    """Görsel komutlarındaki [ETİKET]ler dizide var mı, görsel başına sınır aşılmış mı."""
    known = set(tags)
    for p, group in enumerate(prompts, start=1):
        for i, prompt in enumerate(group, start=1):
            found = PROMPT_TAG.findall(str(prompt))
            unknown = [t for t in found if t not in known]
            if unknown:
                return (f"Part {p} görsel {i}: '[{unknown[0]}]' dizide yok; sadece "
                        + ", ".join(f"[{t}]" for t in tags) + " kullan.")
            if len(set(found)) > MAX_CHARACTERS_PER_IMAGE:
                return f"Part {p} görsel {i}: en fazla {MAX_CHARACTERS_PER_IMAGE} karakter olabilir."
    return None


def check_prompt_lists(prompts, part_count: int, per_part: int) -> str | None:
    """Model cevabı part sayısı kadar liste ve her listede per_part dolu prompt mu? Değilse sebep."""
    if not isinstance(prompts, list) or len(prompts) != part_count:
        return f"beklenen {part_count} liste, gelen {len(prompts) if isinstance(prompts, list) else 'dizi değil'}"
    for i, group in enumerate(prompts, start=1):
        if not isinstance(group, list) or len(group) != per_part or any(not str(p).strip() for p in group):
            return f"part {i}: tam {per_part} dolu prompt gerekli"
    return None


@app.post("/agent/image-prompts")
def generate_image_prompts(request: ImagePromptRequest):
    numbered = "\n\n".join(
        f"PART {i}:\n{p}" for i, p in enumerate(request.parts, start=1)
    )
    # Short'ta görsel telefonda dikey (9:16) görünür; geniş panorama kenarlardan kırpılır
    vertical = ("\n- Görsel DİKEY (9:16) kadrajda gösterilecek: ana konu kadrajın ortasında, "
                "yukarıdan aşağı uzanan dikey kompozisyon; geniş panorama ya da yan yana dizilmiş öğeler yok."
                if request.format == "SHORT" else "")

    n = max(1, request.perPart)
    profile = resolve_profile(request.channel)
    tags = [c.tag for c in request.characters]
    characters = ""
    if tags:
        characters = (CHARACTER_IMAGE_RULES.replace("{example}", tags[0])
                      .replace("{max}", str(MAX_CHARACTERS_PER_IMAGE))
                      .replace("{tags}", ", ".join(f"[{c.tag}] {c.name}" for c in request.characters)))
    prompt = f"""Sen '{profile.name}' kanalının görsel yönetmenisin. Kanal: {profile.description}.
Aşağıda '{request.topic}' konulu videonun seslendirme part'ları (bölümleri) var.
Her part seslendirilirken ekranda sırayla {n} görsel gösterilecek. Her part için bu {n}
görselin İngilizce text-to-image prompt'larını, anlatımdaki sırayla (part'ın başından sonuna) yaz.

KURALLAR:
- Her prompt İngilizce ve tek cümlelik yoğun bir sahne tarifi olsun.
- Aynı part'ın {n} görseli birbirinden farklı çekimler olsun (geniş mekân, yakın detay, nesne,
  atmosfer...) ama aynı olayın aynı dünyasında kalsın; anlatım ilerledikçe görsel de ilerlesin.
- Stil ekleme (film grain, VHS, vignette vb. YAZMA) — stil son eki üretim sırasında otomatik ekleniyor.
{profile.visualRules}
- Metin, logo, watermark isteme.
- Part sayısı kadar liste döndür; her listede tam {n} prompt olsun, sıra part sırasıyla aynı olsun.{vertical}
{characters}
SADECE şu formatta bir JSON dizisi döndür, başka hiçbir şey yazma:
[["part 1 görsel 1", ..., "part 1 görsel {n}"], ["part 2 görsel 1", ...], ...]

{numbered}"""

    last_error = "bilinmiyor"
    usage = LlmUsage()
    for attempt in range(3):
        # Önceki cevabın hatası geri beslenir (ör. dizide olmayan karakter etiketi)
        retry = f"\n\nÖNCEKİ CEVABIN ŞU KURALI BOZDU, DÜZELT: {last_error}" if attempt else ""
        raw = ask(prompt + retry, usage, request.allowPaidApi)
        try:
            # Gemini bazen ```json ... ``` bloğuna sarar, temizle
            cleaned = re.sub(r"^```(json)?|```$", "", raw.strip(), flags=re.MULTILINE).strip()
            prompts = json.loads(cleaned)
            last_error = check_prompt_lists(prompts, len(request.parts), n)
            if last_error is None and tags:
                last_error = check_character_tags(prompts, tags)
            if last_error is None:
                return {"prompts": [[str(p).strip() for p in group] for group in prompts], "llm": usage.summary()}
        except (json.JSONDecodeError, TypeError) as e:
            last_error = f"JSON parse hatası: {e}"
        print(f"Görsel prompt üretimi geçersiz döndü ({last_error}), yeniden denenecek.")

    raise HTTPException(
        status_code=502,
        detail=f"Model geçerli prompt listesi döndürmedi: {last_error}"
    )


# =====================================================================
# TTS_GENERATE — part başına seslendirme; motor Qwen3-TTS (varsayılan) ya da XTTS v2
# (bkz. voice_engines.py). Model ilk istekte bir kez yüklenir (yükleme dakikalar sürebilir).
# =====================================================================

SPEAKER_WAV = os.getenv("SPEAKER_WAV", "referans.wav")


class TtsRequest(BaseModel):
    text: str
    outputDir: str
    index: int
    cachedFile: str | None = None
    # Kanalın referans sesi (Spring gönderir); boşsa SPEAKER_WAV kullanılır
    speakerWav: str | None = None
    # Gerilim anları: bu cümlelerden (part içi, 1'den başlar) sonra pauseSeconds sessizlik
    pauses: list[int] = []
    pauseSeconds: float = 0.0
    # Ses motoru: "QWEN" | "XTTS"; boşsa voice_engines.DEFAULT_ENGINE
    engine: str | None = None
    # Dizi bölümü: karakter etiketi -> onaylı karakter sesi (WAV). Doluysa [ETİKET]: "..." replikleri o sesle,
    # anlatım speakerWav ile okunur. Boşsa her şeyi anlatıcı okur (etiketler okunmaz).
    voices: dict[str, str] = {}


TURN_GAP_SECONDS = 0.3     # anlatıcı ile karakter arasında söz geçişi


def join_wavs(pieces: list[Path], target: Path, gap: float) -> None:
    """Parçaları aralarına kısa sessizlik koyarak tek WAV'da birleştirir (aynı örnekleme hızı şart)."""
    import numpy as np
    import soundfile as sf
    chunks, rate = [], None
    for i, piece in enumerate(pieces):
        data, r = sf.read(str(piece), dtype="float32")
        if data.ndim > 1:
            data = data.mean(axis=1)
        if rate is None:
            rate = r
        elif r != rate:
            raise HTTPException(status_code=422, detail=f"Sesler farklı örnekleme hızında ({rate} / {r}).")
        if i:
            chunks.append(np.zeros(int(rate * gap), dtype=np.float32))
        chunks.append(data)
    sf.write(str(target), np.concatenate(chunks), rate, subtype="PCM_16")


@app.post("/agent/tts")
def generate_tts(request: TtsRequest):
    try:
        engine_name = voice_engines.normalize(request.engine)
    except ValueError as ex:
        raise HTTPException(status_code=400, detail=str(ex))
    cached = cached_media(request.outputDir, request.cachedFile, "part", request.index, ("wav",))
    if cached:
        return {"file": cached}
    speaker = request.speakerWav or SPEAKER_WAV
    if not os.path.isfile(speaker):
        raise HTTPException(
            status_code=500,
            detail=f"Referans ses dosyası bulunamadı: {speaker}. "
                   "Kanalın ses dosyasını assets/voices altına koy."
        )

    voices = {tag: Path(path) for tag, path in request.voices.items()}
    if voices:
        # Seslendirme başlamadan: konuşan her karakterin sesi var mı, duraklama bir repliği bölüyor mu?
        missing = sorted({tag for tag, _ in dialogue.SPEECH.findall(request.text)} - set(voices))
        if missing:
            raise HTTPException(status_code=422, detail=f"Karakter sesi yok: {', '.join(missing)}.")
        absent = [tag for tag, path in voices.items() if not path.is_file()]
        if absent:
            raise HTTPException(status_code=422, detail=f"Karakter ses dosyası bulunamadı: {', '.join(absent)}.")
        open_quote = cues.inside_quotes(request.text)
        cut = [n for n in request.pauses if 1 <= n <= len(open_quote) and open_quote[n - 1]]
        if cut:
            raise HTTPException(status_code=422, detail=f"Duraklama bir repliğin ortasında (cümle {cut[0]}).")

    def speak(text: str, voice: Path, target: Path) -> None:
        # Ekran kartı tek: karakter ses tasarımı aynı anda çalışmasın
        with voice_engines.GPU_LOCK:
            voice_engines.get(engine_name).synth(text, voice, target)

    def synth(text: str, target) -> None:
        segments = dialogue.segments(text) if voices else []
        if not any(tag for tag, _ in segments):
            # Tek ses: anlatıcı okur; replik etiketi varsa okunmaz
            speak(dialogue.plain(text), Path(speaker), Path(target))
            return
        # Çok sesli: anlatım kanal sesiyle, her replik kendi karakterinin sesiyle. Aynı sesin parçaları
        # toplu üretilir (voice_engines.synth_many), sonra senaryodaki sırayla birleştirilir.
        with tempfile.TemporaryDirectory() as pieces_dir:
            pieces = [Path(pieces_dir) / f"segment-{i:03d}.wav" for i in range(len(segments))]
            voice_engines.synth_many(engine_name, [(chunk, voices[tag] if tag else Path(speaker), piece)
                                                   for (tag, chunk), piece in zip(segments, pieces)])
            join_wavs(pieces, Path(target), TURN_GAP_SECONDS)

    cue_times: list[float] = []
    with new_media_file(request.outputDir, "part", request.index, "wav") as (staging, file_path):
        if request.pauses:
            # Gerilim anlarında bölünüp sessizlikle birleştirilir; anların zamanı kurguya gider
            with tempfile.TemporaryDirectory() as work:
                cue_times = cues.synthesize_with_pauses(request.text, request.pauses, request.pauseSeconds,
                                                        synth, Path(staging), Path(work))
        else:
            synth(request.text, staging)
    spoken = sorted({tag for tag, _ in dialogue.SPEECH.findall(request.text)}) if voices else []
    return {"file": file_path, "cueTimes": cue_times, "engine": voice_engines.LABELS[engine_name],
            "characters": spoken}


# =====================================================================
# GERİLİM ANLARI — model seçer, kod doğrular (bkz. cues.py). Sesler tek seferlik kütüphaneden.
# =====================================================================

class CuesRequest(BaseModel):
    topic: str
    parts: list[str]
    format: str = "LONG"
    sfxDir: str | None = None          # assets/library/sfx
    channel: ChannelProfile | None = None
    allowPaidApi: bool = False


@app.post("/agent/cues")
def plan_cues(request: CuesRequest):
    """Bölüm başına [{sentence, sound}] ve duraklama süresi. Kütüphane boşsa model çağrılmaz."""
    short = request.format == "SHORT"
    pause = 0.0 if short else cues.PAUSE_SECONDS
    kinds = sorted(cues.library_sounds(Path(request.sfxDir) if request.sfxDir else None))
    empty = {"cues": [[] for _ in request.parts], "pauseSeconds": pause, "llm": None}
    if not kinds or not any(p.strip() for p in request.parts):
        return empty
    profile = resolve_profile(request.channel)
    base_prompt, index = cues.build_prompt(request.topic, request.parts, kinds, short, profile)
    if len(index) < 3:
        return empty            # ilk ve son cümle hariç seçilecek yer yok
    usage = LlmUsage()
    errors: list[str] = []
    for _ in range(MAX_GENERATION_ATTEMPTS):
        prompt = base_prompt
        if errors:
            prompt += ("\n\nÖNCEKİ CEVABIN ŞU KURALLARI BOZDU, HEPSİNİ DÜZELT:\n"
                       + "\n".join(f"- {e}" for e in errors))
        try:
            plan = cues.parse(ask(prompt, usage, request.allowPaidApi))
        except (ValueError, TypeError) as ex:
            errors = [f"Geçerli JSON döndürülmedi: {ex}"]
            continue
        errors = cues.validate(plan, request.parts, kinds, short)
        if not errors:
            return {"cues": cues.group_by_part(plan, index, len(request.parts)), "pauseSeconds": pause,
                    "llm": usage.summary()}
    raise HTTPException(status_code=422, detail="Gerilim anları kurallara uymadı: " + " ".join(errors))


# =====================================================================
# IMAGE_GENERATE — fal.ai Flux Schnell ile part başına görsel
# =====================================================================

# Kanalın sabit görsel stili; part prompt'unun sonuna eklenir
# Varsayılan stil eki (Curiosity); üretimde kanalın profilindeki visualStyle kullanılır
STYLE_SUFFIX = ", " + PROFILE_DEFAULTS["visualStyle"]


class ImageRequest(BaseModel):
    prompt: str
    outputDir: str
    index: int
    cachedFile: str | None = None
    format: str = "LONG"       # SHORT: dikey 9:16 (aynı piksel sayısı, aynı maliyet)
    slot: int = 0              # bölümdeki görsel sırası (1..5) -> part-01-03.jpg; 0: eski part-01.jpg
    channel: ChannelProfile | None = None   # kanal profili (boş alanlar Curiosity varsayılanı)
    # Dizi bölümü: onaylı karakter kartları. Komutta [ETİKET] geçerse sahne bu kartlar referans
    # verilerek Seedream ile üretilir (yüz/kıyafet korunur); geçmezse Flux.
    characters: list["CharacterReference"] = []


class CharacterReference(BaseModel):
    tag: str
    name: str
    image: str                 # onaylı karakter görseli (image.jpg)


ImageRequest.model_rebuild()

SCENE_SIZE = {"LONG": {"width": 1536, "height": 864}, "SHORT": {"width": 864, "height": 1536}}   # ≥921.600 px


def scene_prompt(prompt: str, characters: list[CharacterReference]) -> tuple[str, list[str]]:
    """Komuttaki [ETİKET]leri referans görsellere bağlar. Döner: (Seedream komutu, referans dosyaları).
    Referansı olmayan etiket sadece adıyla yazılır (referans listesi boş kalırsa Flux kullanılır)."""
    by_tag = {c.tag: c for c in characters}
    used: list[CharacterReference] = []
    for tag in PROMPT_TAG.findall(prompt):
        if tag in by_tag and by_tag[tag] not in used:
            used.append(by_tag[tag])
    text = PROMPT_TAG.sub(lambda m: by_tag[m.group(1)].name if m.group(1) in by_tag else m.group(1).title(), prompt)
    if not used:
        return text, []
    who = " ".join(f"Image {i} shows {c.name}." for i, c in enumerate(used, start=1))
    keep = ("Keep each person's face, hair, age and clothing exactly as in their reference image; "
            "place them naturally into the new scene, do not copy the reference background or pose.")
    return f"{who} {keep} Scene: {text}", [c.image for c in used]


# =====================================================================
# HIZLI KESİM — vuruş planı (beats.py) ve gerçek fotoğraf (stock_images.py, Pexels)
# =====================================================================

class BeatsRequest(BaseModel):
    topic: str
    parts: list[str]           # bölüm metinleri (Short'ta tek bölüm)
    channel: ChannelProfile | None = None
    allowPaidApi: bool = False


@app.post("/agent/beats")
def plan_beats(request: BeatsRequest):
    """Metni kod vuruşlara böler; model her vuruşun görselini (yapay/gerçek) seçer, kod doğrular."""
    profile = resolve_profile(request.channel)
    # Vuruş metni ekranda altyazıyla eşleşir: replik etiketi girmez
    split = [beats.split_beats(dialogue.plain(text)) for text in request.parts]
    flat = [b for part in split for b in part]
    if not flat:
        raise HTTPException(status_code=422, detail="Vuruşlara bölünecek metin yok.")
    base_prompt = beats.build_prompt(request.topic, flat, profile)
    usage = LlmUsage()
    errors: list[str] = []
    for _ in range(MAX_GENERATION_ATTEMPTS):
        prompt = base_prompt
        if errors:
            prompt += ("\n\nÖNCEKİ CEVABIN ŞU KURALLARI BOZDU, HEPSİNİ DÜZELT:\n"
                       + "\n".join(f"- {e}" for e in errors))
        try:
            plan = beats.parse(ask(prompt, usage, request.allowPaidApi))
        except (ValueError, TypeError) as ex:
            errors = [f"Geçerli JSON döndürülmedi: {ex}"]
            continue
        errors = beats.validate(plan, len(flat))
        if not errors:
            result, k = [], 0
            for part in split:
                group = []
                for text in part:
                    item = plan[k]
                    group.append({"text": text, "source": item["source"],
                                  "prompt": item["prompt"] if item["source"] == "ai" else None,
                                  "query": item["query"] if item["source"] == "stock" else None})
                    k += 1
                result.append(group)
            return {"beats": result, "llm": usage.summary()}
    raise HTTPException(status_code=422, detail="Vuruş planı kurallara uymadı: " + " ".join(errors))


class ScenesRequest(BaseModel):
    topic: str
    parts: list[str]           # bölüm metinleri ([ETİKET]: "..." replikleriyle)
    format: str = "SHORT"      # LONG | SHORT
    characters: list[SeriesCharacterInfo] = []
    channel: ChannelProfile | None = None
    allowPaidApi: bool = False


@app.post("/agent/scenes")
def plan_scenes(request: ScenesRequest):
    """Dizi bölümü: kod metni sahnelere böler (her replik ayrı sahne), model her sahneye görsel komutu
    yazar; replik sahnesinde konuşan karakter zorunlu (kod denetler). Cevap /agent/beats ile aynı biçimde."""
    profile = resolve_profile(request.channel)
    split = [scenes.split_scenes(text, request.format, split_sentences) for text in request.parts]
    flat = [s for part in split for s in part]
    if not flat:
        raise HTTPException(status_code=422, detail="Sahnelere bölünecek metin yok.")
    tags = [c.tag for c in request.characters]
    base_prompt = scenes.build_prompt(request.topic, flat, request.characters, profile, request.format)
    usage = LlmUsage()
    errors: list[str] = []
    for _ in range(MAX_GENERATION_ATTEMPTS):
        prompt = base_prompt
        if errors:
            prompt += ("\n\nÖNCEKİ CEVABIN ŞU KURALLARI BOZDU, HEPSİNİ DÜZELT:\n"
                       + "\n".join(f"- {e}" for e in errors[:10]))
        try:
            prompts, moving = scenes.parse(ask(prompt, usage, request.allowPaidApi))
        except (ValueError, TypeError) as ex:
            errors = [f"Geçerli JSON döndürülmedi: {ex}"]
            continue
        errors = scenes.validate(prompts, flat, tags, moving, request.format)
        if not errors:
            result, k = [], 0
            for part in split:
                result.append([{"text": s.text, "source": "ai", "prompt": prompts[k + j], "query": None,
                                "motion": scenes.motion(s, k + j + 1, moving), "speaker": s.speaker}
                               for j, s in enumerate(part)])
                k += len(part)
            speech = sum(1 for s in flat if s.speaker)
            return {"beats": result, "llm": usage.summary(), "speechScenes": speech,
                    "ambientScenes": len(set(moving))}
    raise HTTPException(status_code=422, detail="Sahne planı kurallara uymadı: " + " ".join(errors[:5]))


class SceneVideoRequest(BaseModel):
    image: str                 # sahnenin görseli (onaylı/üretilmiş)
    prompt: str                # sahne komutu ([ETİKET]ler adla değiştirilir)
    outputFile: str            # Spring verir (images/ altında .mp4)
    model: str = veo.DEFAULT_MODEL     # LITE | FAST
    format: str = "SHORT"      # SHORT: dikey 9:16
    seconds: float | None = None       # sahnenin tahmini süresi; klip süresi buna göre 4/6/8
    characters: list[SeriesCharacterInfo] = []
    # Doluysa karakterli sahne: görselden değil, onaylı kartlar referans verilerek metinden çekilir
    # (Veo gerçekçi yüzü görselden canlandırmaz; referanslı çekim Fast + 8 sn). speakers: SADECE konuşan;
    # komuttaki diğer karakterler dinler (ağzı kapalı)
    references: list[CharacterReference] = []
    speakers: list[str] = []


@app.get("/agent/veo-models")
def veo_models():
    """Arayüzdeki model seçimi: ad, saniye fiyatı, 4 sn'lik klip tahmini maliyeti (tek kaynak veo.MODELS)."""
    return {"default": veo.DEFAULT_MODEL,
            "models": [{"key": key, "label": m["label"], "perSecond": m["perSecond"],
                        "clip4s": veo.estimated_cost(key, 4)} for key, m in veo.MODELS.items()],
            # Karakterli sahne her zaman bu modelle ve bu sürede (seçim uygulanmaz)
            "characterClip": {"model": veo.REFERENCE_MODEL, "seconds": veo.REFERENCE_SECONDS,
                              "cost": veo.estimated_cost(veo.REFERENCE_MODEL, veo.REFERENCE_SECONDS)}}


@app.post("/agent/scene-video")
def scene_video(request: SceneVideoRequest):
    """Sahne görselinden sessiz klip (Veo). Ücretli: Spring sadece kullanıcı butona basınca çağırır."""
    if not request.outputFile.lower().endswith(".mp4"):
        raise HTTPException(status_code=422, detail="Klip .mp4 olarak kaydedilir.")
    names = {c.tag: c.name for c in [*request.characters, *request.references]}
    try:
        if request.references:
            refs = [(r.name, Path(r.image)) for r in request.references]
            out = veo.generate_with_characters(request.prompt, names, refs, request.speakers,
                                               request.format == "SHORT", Path(request.outputFile))
            model, seconds = veo.REFERENCE_MODEL, veo.REFERENCE_SECONDS
        else:
            model, seconds = request.model, veo.pick_duration(request.seconds)
            out = veo.generate(Path(request.image), veo.motion_prompt(request.prompt, names), model,
                               request.format == "SHORT", seconds, Path(request.outputFile))
    except veo.VeoError as ex:
        raise HTTPException(status_code=422, detail=str(ex))
    return {"file": str(out).replace("\\", "/"), "model": model, "seconds": seconds,
            "estimatedCost": veo.estimated_cost(model, seconds)}


class StockImageRequest(BaseModel):
    query: str
    outputDir: str
    index: int                 # bölüm
    slot: int                  # bölümdeki görsel sırası -> part-01-03.jpg
    exclude: list[str] = []    # bu videoda zaten kullanılan Pexels fotoğrafları
    cachedFile: str | None = None


@app.post("/agent/stock-image")
def stock_image(request: StockImageRequest):
    prefix = f"part-{request.index:02d}"
    cached = cached_media(request.outputDir, request.cachedFile, prefix, request.slot, ("png", "jpg"))
    if cached:
        return {"file": cached, "stockId": None, "credit": None}
    try:
        photo = stock_images.search(request.query, set(request.exclude))
        content = stock_images.download(photo["url"])
    except stock_images.StockError as ex:
        raise HTTPException(status_code=422, detail=str(ex))
    os.makedirs(request.outputDir, exist_ok=True)
    with new_media_file(request.outputDir, prefix, request.slot, "jpg") as (staging, file_path):
        with open(staging, "wb") as f:
            f.write(content)
    return {"file": file_path, "stockId": photo["id"], "credit": photo["credit"]}


@app.post("/agent/image")
def generate_image(request: ImageRequest):
    # Bölüm başına birden fazla görsel: ad part-{bölüm}-{sıra}
    prefix, number = (f"part-{request.index:02d}", request.slot) if request.slot else ("part", request.index)
    cached = cached_media(request.outputDir, request.cachedFile, prefix, number, ("png", "jpg"))
    if cached:
        return {"file": cached}
    os.makedirs(request.outputDir, exist_ok=True)
    style = resolve_profile(request.channel).visualStyle
    text, references = scene_prompt(request.prompt, request.characters)
    missing = [r for r in references if not os.path.isfile(r)]
    if missing:
        raise HTTPException(status_code=422, detail=f"Karakter görseli bulunamadı: {missing[0]}")
    try:
        if references:
            # Karakterli sahne: onaylı kart(lar) referans, kanal stili sahneye eklenir
            content, ext = seedream_edit(text + ", " + style, references,
                                         SCENE_SIZE["SHORT" if request.format == "SHORT" else "LONG"])
        else:
            size = "portrait_16_9" if request.format == "SHORT" else "landscape_16_9"
            content, ext = flux_image(text + ", " + style, size)
    except FalError as ex:
        # 422: sebep (anahtar, bakiye, bağlantı) Spring üzerinden adım loguna yazılır
        raise HTTPException(status_code=422, detail=str(ex))
    with new_media_file(request.outputDir, prefix, number, ext) as (staging, file_path):
        with open(staging, "wb") as f:
            f.write(content)

    return {"file": file_path}


# =====================================================================
# KARAKTER KARTI — dizi karakterinin referans görseli (Seedream 4.0). Kullanıcı adaylar arasından
# onaylar; karakterli sahneler ve hareketli klipler sonradan bu görseli referans alır.
# =====================================================================

CHARACTER_SIZE = {"width": 1152, "height": 1536}    # 3:4 dikey; Seedream en az 960x960 piksel ister
# Kanalın stil eki (VHS, toz, glitch) bilerek eklenmez: referans temiz olmalı, yoksa bozulmalar her sahneye
# kopyalanır. Stil, sahne görselleri üretilirken eklenir.
CHARACTER_PROMPT = ("Character reference portrait of {name}: {appearance}. Upper body, facing the camera, "
                    "neutral expression, plain dark grey background, soft even light, sharp focus, "
                    "photorealistic, clean image without film grain, dust or glitch effects, "
                    "single person, no text, no watermark.")


class CharacterImageRequest(BaseModel):
    name: str
    appearance: str
    outputFile: str                       # Spring verir (assets/characters/... altında .jpg)
    channel: ChannelProfile | None = None


def character_prompt(name: str, appearance: str) -> str:
    return CHARACTER_PROMPT.format(name=name.strip(), appearance=appearance.strip().rstrip("."))


@app.post("/agent/character-image")
def character_image(request: CharacterImageRequest):
    if not request.appearance.strip():
        raise HTTPException(status_code=422, detail="Karakterin görünüş tarifi boş.")
    if not request.outputFile.lower().endswith(".jpg"):
        raise HTTPException(status_code=422, detail="Karakter görseli .jpg olarak kaydedilir.")
    prompt = character_prompt(request.name, request.appearance)
    try:
        content, _ = seedream_image(prompt, CHARACTER_SIZE)
    except FalError as ex:
        raise HTTPException(status_code=422, detail=str(ex))
    import io
    from PIL import Image
    target = Path(request.outputFile)
    target.parent.mkdir(parents=True, exist_ok=True)
    staging = target.with_suffix(".tmp")
    # PNG gelse de JPG yazılır (dosya adı sabit uzantılı); yarım dosya görünmesin diye geçici addan taşınır
    Image.open(io.BytesIO(content)).convert("RGB").save(staging, "JPEG", quality=92)
    os.replace(staging, target)
    return {"file": str(target)}


# Karakter sesi: ses tarifinden örnek (Qwen VoiceDesign, yerelde, ücretsiz). Kullanıcı onaylayınca karakter
# bölümlerde bu örnekten klonlanır (Qwen referans yazısını Whisper'la çıkarır, bkz. voice_engines.reference_for).
class CharacterVoiceRequest(BaseModel):
    voiceDescription: str
    outputFile: str                       # Spring verir (assets/characters/... altında .wav)


@app.post("/agent/character-voice")
def character_voice(request: CharacterVoiceRequest):
    instruct = request.voiceDescription.strip()
    if not instruct:
        raise HTTPException(status_code=422, detail="Karakterin ses tarifi boş.")
    if len(instruct) > 600:
        raise HTTPException(status_code=422, detail="Ses tarifi en fazla 600 karakter olabilir.")
    if not request.outputFile.lower().endswith(".wav"):
        raise HTTPException(status_code=422, detail="Karakter sesi .wav olarak kaydedilir.")
    target = Path(request.outputFile)
    target.parent.mkdir(parents=True, exist_ok=True)
    staging = target.with_name(target.stem + ".tmp.wav")
    try:
        voice_engines.design_voice(instruct, staging)
    except ImportError:
        raise HTTPException(status_code=422, detail="qwen-tts kurulu değil (agent-python/requirements.txt).")
    os.replace(staging, target)
    return {"file": str(target)}


# =====================================================================
# RENDER — part görselleri + sesleri -> final video (ffmpeg), bkz. render.py
# Uzun sürebilir (dakikalar); Spring bu çağrıyı uzun zaman aşımıyla yapar.
# =====================================================================

class RenderPart(BaseModel):
    audio: str
    images: list[str]        # bölümün sesi boyunca sırayla gösterilecek görseller
    text: str = ""           # Short altyazısı için anlatım metni
    beats: list[str] | None = None   # hızlı kesim: görsellerle aynı sırada vuruş metinleri
    videos: list[str | None] | None = None   # Veo klipleri, görsellerle aynı sırada (klipsiz sahne null)
    cues: list[dict] | None = None   # gerilim anları: [{"time": sn, "sound": tür, "pause": sn}]


class RenderRequest(BaseModel):
    parts: list[RenderPart]
    outputFile: str          # final/video.mp4
    workDir: str             # render/ (önbellek ve ara dosyalar)
    width: int
    height: int
    brandDir: str | None = None   # outro.png + outro-voice-*.wav
    musicDir: str | None = None   # fon müzikleri (boşsa müziksiz)
    seed: int = 0                 # hareket sırası ve outro/müzik seçimi projeye göre değişsin
    format: str = "LONG"          # SHORT: açılış/outro yok, altyazı var
    editStyle: str | None = None  # FAST: Short'ta görseller vuruş başında sert kesilir;
                                  # SCENES: dizi bölümü, görsel sahnesinin ilk kelimesinde (konuşan ekranda)
    sfxDir: str | None = None     # hızlı kesim ses efektleri (whoosh*, hit*); yoksa üretilir
    musicFile: str | None = None  # kullanıcının onayladığı fon müziği (kütüphaneden); yoksa musicDir'e bakılır
    cueSfxDir: str | None = None  # gerilim sesleri kütüphanesi (assets/library/sfx)
    endCard: str | None = None    # dizi bölümü sonu kartının yazısı ("TO BE CONTINUED..."); boşsa kart yok
    fontsDir: str | None = None   # kart yazısının fontu (assets/fonts; yoksa Impact)


@app.post("/agent/render")
def render_endpoint(request: RenderRequest):
    # Ses modeli ekran kartını doldurur (Qwen ~7 GB); altyazı için Whisper'a yer açılsın
    voice_engines.unload()
    try:
        return render_video(
            parts=[p.model_dump() for p in request.parts],
            output=Path(request.outputFile),
            work_dir=Path(request.workDir),
            width=request.width,
            height=request.height,
            brand_dir=Path(request.brandDir) if request.brandDir else None,
            music_dir=Path(request.musicDir) if request.musicDir else None,
            seed=request.seed,
            short=request.format == "SHORT",
            fast=request.editStyle == "FAST",
            sfx_dir=Path(request.sfxDir) if request.sfxDir else None,
            music_file=Path(request.musicFile) if request.musicFile else None,
            cue_dir=Path(request.cueSfxDir) if request.cueSfxDir else None,
            scenes=request.editStyle == "SCENES",
            end_card=request.endCard,
            fonts_dir=Path(request.fontsDir) if request.fontsDir else None,
        )
    except RenderError as ex:
        # 422: kullanıcıya gösterilebilir kurgu hatası (Spring adım loguna yazar)
        raise HTTPException(status_code=422, detail=str(ex))


# =====================================================================
# METADATA — başlık adayları, açıklama, etiketler, bölümler (bkz. metadata.py)
# Model yazar, kod doğrular; hatalar bir sonraki denemeye geri beslenir.
# =====================================================================

class MetadataPart(BaseModel):
    text: str
    audio: str | None = None   # bölüm zaman damgaları için (uzun video)


class MetadataRequest(BaseModel):
    topic: str
    parts: list[MetadataPart]
    format: str = "LONG"       # LONG | SHORT
    channel: ChannelProfile | None = None   # kanal profili (boş alanlar Curiosity varsayılanı)
    allowPaidApi: bool = False


@app.post("/agent/metadata")
def generate_metadata(request: MetadataRequest):
    is_short = request.format == "SHORT"
    if not request.parts:
        raise HTTPException(status_code=422, detail="Part yok.")
    durations: list[float] = []
    if not is_short:
        missing = [i for i, p in enumerate(request.parts, start=1) if not p.audio]
        if missing:
            raise HTTPException(status_code=422, detail=f"Bölümler için ses gerekli; sesi olmayan part: {missing}.")
        try:
            durations = [probe_duration(Path(p.audio)) for p in request.parts]
        except RenderError as ex:
            raise HTTPException(status_code=422, detail=str(ex))

    profile = resolve_profile(request.channel)
    base_prompt = metadata.build_prompt(request.topic, [p.text for p in request.parts], is_short, profile)
    usage = LlmUsage()
    errors: list[str] = []
    for attempt in range(1, MAX_GENERATION_ATTEMPTS + 1):
        prompt = base_prompt
        if errors:
            prompt += ("\n\nYOUR PREVIOUS ANSWER BROKE THESE RULES. FIX ALL OF THEM:\n"
                       + "\n".join(f"- {e}" for e in errors))
        raw = ask(prompt, usage, request.allowPaidApi)
        try:
            meta = metadata.normalize(metadata.parse(raw))
        except (ValueError, TypeError) as ex:
            errors = [f"Geçerli JSON döndürülmedi: {ex}"]
            continue
        errors = metadata.validate(meta, durations, is_short, profile.questionEnding)
        if not errors:
            return {**metadata.assemble(meta, durations, is_short),
                    "valid": True, "attempts": attempt, "errors": [], "llm": usage.summary()}
        print(f"Metadata denemesi {attempt}: {len(errors)} kural hatası, yeniden üretilecek.")
    return {"valid": False, "attempts": MAX_GENERATION_ATTEMPTS, "errors": errors, "llm": usage.summary()}


# =====================================================================
# THUMBNAIL — 3 kapak adayı (bkz. thumbnail.py)
# Model yazıyı ve sahneyi önerir, kod doğrular; sahne fal.ai, yazı Pillow ile.
# =====================================================================

class ThumbnailRequest(BaseModel):
    topic: str
    title: str
    parts: list[str]
    outputDir: str             # final/thumbnails
    fontsDir: str | None = None
    format: str = "LONG"       # SHORT: 1080x1920 dikey kapak
    channel: ChannelProfile | None = None   # kanal profili (boş alanlar Curiosity varsayılanı)
    allowPaidApi: bool = False


def make_background(prompt: str, target_stem: Path, vertical: bool = False) -> Path:
    """Kapak arka planı: yatay 1280x720, dikey 720x1280 (aynı maliyet; Pillow 1080x1920'ye büyütür).
    Testlerde sahtesiyle değiştirilir."""
    size = {"width": 720, "height": 1280} if vertical else {"width": thumbnail.WIDTH, "height": thumbnail.HEIGHT}
    content, ext = flux_image(prompt, size)
    path = target_stem.with_suffix("." + ext)
    path.write_bytes(content)
    return path


@app.post("/agent/thumbnail")
def generate_thumbnails(request: ThumbnailRequest):
    vertical = request.format == "SHORT"
    base_prompt = thumbnail.build_prompt(request.topic, request.title, request.parts, vertical,
                                         resolve_profile(request.channel))
    usage = LlmUsage()
    errors: list[str] = []
    candidates: list[dict] = []
    for attempt in range(1, MAX_GENERATION_ATTEMPTS + 1):
        prompt = base_prompt
        if errors:
            prompt += ("\n\nYOUR PREVIOUS ANSWER BROKE THESE RULES. FIX ALL OF THEM:\n"
                       + "\n".join(f"- {e}" for e in errors))
        raw = ask(prompt, usage, request.allowPaidApi)
        try:
            candidates = thumbnail.parse(raw)
        except (ValueError, TypeError) as ex:
            errors = [f"Geçerli JSON döndürülmedi: {ex}"]
            continue
        errors = thumbnail.validate(candidates, request.title, vertical)
        if not errors:
            break
        print(f"Kapak denemesi {attempt}: {len(errors)} kural hatası, yeniden üretilecek.")
    if errors:
        return {"valid": False, "attempts": MAX_GENERATION_ATTEMPTS, "errors": errors,
                "candidates": [], "llm": usage.summary()}

    out_dir = Path(request.outputDir)
    out_dir.mkdir(parents=True, exist_ok=True)
    font = thumbnail.find_font(Path(request.fontsDir) if request.fontsDir else None)
    results = []
    try:
        for i, c in enumerate(candidates, start=1):
            background = make_background(thumbnail.scene_prompt(c), out_dir / f"background-{i:02d}", vertical)
            file = thumbnail.compose(background, c["lines"], c["accent"], c["side"], font,
                                     out_dir / f"thumbnail-{i:02d}.jpg")
            results.append({"file": str(file).replace("\\", "/"), "lines": c["lines"],
                            "accent": c["accent"], "side": c["side"]})
    except FalError as ex:
        raise HTTPException(status_code=422, detail=str(ex))
    return {"valid": True, "attempts": attempt, "errors": [], "candidates": results,
            "font": font.name if font else "varsayılan", "llm": usage.summary()}


# =====================================================================
# PUBLISH öncesi kalite kontrolü (bkz. package_check.py)
# =====================================================================

class InspectRequest(BaseModel):
    video: str
    thumbnail: str
    width: int
    height: int
    format: str = "LONG"


@app.post("/agent/inspect")
def inspect_package(request: InspectRequest):
    return package_check.check(Path(request.video), Path(request.thumbnail),
                               request.width, request.height, request.format == "SHORT")
