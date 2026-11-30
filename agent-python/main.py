import os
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
import stock_images
from fal import FalError, flux_image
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
    # Kullanıcı onay vermedikçe ücretli API çağrılmaz
    allowPaidApi: bool = False


SOURCE_MAX_CHARS = 16000           # uzun senaryo ~2300 kelime ≈ 14 bin karakter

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
    revision = ""
    if request.previousScript and request.reviewNotes:
        notes = "\n".join(f"- {n}" for n in request.reviewNotes)
        revision = (REVISION_RULES.replace("{notes}", notes)
                    .replace("{previous}", request.previousScript[:SOURCE_MAX_CHARS]))
    return f"{rules}{derived}{revision}\n\nKONU: {request.topic}\n\nŞimdi bu konu için tam senaryoyu yaz:"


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
LONG_FORMAT_RULES = """- Uzunluk: yaklaşık 1900-2300 kelime. Akıcı, sürükleyici bir anlatı.
- İlk iki cümlede izleyiciyi yakala; güçlü, atmosferik bir açılış yap."""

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
- Sahne yönergesi, kamera notu, köşeli parantez YOK. Sadece seslendirilecek anlatı metni.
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
MIN_WORD_COUNT = 1500              # hedef 1900-2300; bunun çok altı kabul edilmez
SHORT_MIN_WORDS = 100              # Short hedefi 110-170 kelime (≈45-70 sn)
SHORT_MAX_WORDS = 180
SHORT_HOOK_MAX_WORDS = 16          # Short'un ilk cümlesi (kanca) kısa olmalı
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
                    question_ending: bool = True) -> list[str]:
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
    if check_min_length and not is_short and word_count < MIN_WORD_COUNT:
        errors.append(
            f"Senaryo {word_count} kelime; en az {MIN_WORD_COUNT}, hedef 1900-2300 kelime."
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
                                 question_ending=resolve_profile(request.channel).questionEnding)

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
    # Kullanıcı onay vermedikçe ücretli API çağrılmaz
    allowPaidApi: bool = False


REVIEW_PROMPT = """Sen '{name}' adlı YouTube kanalının acımasız ama adil baş editörüsün.
Kanal: {description}.
Aşağıdaki İngilizce senaryoyu incele. Kanalın kimliği şu:
{review}

ŞUNLARI DENETLE:
1. Ton tutarlı mı, gerilim gerçekten tırmanıyor mu, ortada sarkan/sıkıcı bölüm var mı?
2. Yapay zeka ürünü olduğu belli olan kalıplar var mı: aynı yapıda peş peşe cümleler,
   makineli tüfek gibi kısa cümle dizileri, klişe belgesel dili ("little did they know" vb.)?
3. {closing_check}
4. Açılış ilk iki cümlede yakalıyor mu?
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
                                  question_ending=profile.questionEnding)

    # 2) Editör incelemesi (kanal kimliği profilden)
    prompt = (REVIEW_PROMPT.replace("{format_note}", SHORT_REVIEW_NOTE if is_short else "")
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
# az sayıda uzun ses dosyası, ses başına birkaç görsel). 15 dk'lık video ≈ 7-8 bölüm.
PART_TARGET_WORDS = 280
# Short (110-170 kelime) tek bölüm: bir ses dosyası + 5 görsel
SHORT_PART_TARGET_WORDS = 400

# Elle bölme ayracı: tek başına bir satırda üç veya daha fazla tire (---)
PART_SEPARATOR = re.compile(r"^\s*-{3,}\s*$", re.MULTILINE)


class SplitRequest(BaseModel):
    script: str
    format: str = "LONG"       # LONG | SHORT


def auto_split(script: str, target: int = PART_TARGET_WORDS) -> list[str]:
    # Cümle cümle biriktir, ~target kelimede bir part kapat
    sentences = split_sentences(script)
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
    # Kullanıcı onay vermedikçe ücretli API çağrılmaz
    allowPaidApi: bool = False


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

SADECE şu formatta bir JSON dizisi döndür, başka hiçbir şey yazma:
[["part 1 görsel 1", ..., "part 1 görsel {n}"], ["part 2 görsel 1", ...], ...]

{numbered}"""

    last_error = "bilinmiyor"
    usage = LlmUsage()
    for _ in range(3):
        raw = ask(prompt, usage, request.allowPaidApi)
        try:
            # Gemini bazen ```json ... ``` bloğuna sarar, temizle
            cleaned = re.sub(r"^```(json)?|```$", "", raw.strip(), flags=re.MULTILINE).strip()
            prompts = json.loads(cleaned)
            last_error = check_prompt_lists(prompts, len(request.parts), n)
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
# TTS_GENERATE — XTTS v2 ile part başına seslendirme
# Model ilk istekte bir kez yüklenir (yükleme dakikalar sürebilir).
# =====================================================================

SPEAKER_WAV = os.getenv("SPEAKER_WAV", "referans.wav")

_tts_model = None


def get_tts_model():
    global _tts_model
    if _tts_model is None:
        # Ağır importlar bilerek burada: TTS kurulu olmasa da agent ayağa kalkabilsin
        import torch
        from TTS.api import TTS as CoquiTTS
        device = "cuda" if torch.cuda.is_available() else "cpu"
        print(f"XTTS v2 yükleniyor, cihaz: {device}")
        _tts_model = CoquiTTS("tts_models/multilingual/multi-dataset/xtts_v2").to(device)
    return _tts_model


class TtsRequest(BaseModel):
    text: str
    outputDir: str
    index: int
    cachedFile: str | None = None
    # Kanalın referans sesi (Spring gönderir); boşsa SPEAKER_WAV kullanılır
    speakerWav: str | None = None


@app.post("/agent/tts")
def generate_tts(request: TtsRequest):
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

    with new_media_file(request.outputDir, "part", request.index, "wav") as (staging, file_path):
        get_tts_model().tts_to_file(
            text=request.text, speaker_wav=speaker, language="en", file_path=staging,
        )
    return {"file": file_path}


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
    split = [beats.split_beats(text) for text in request.parts]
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
    try:
        size = "portrait_16_9" if request.format == "SHORT" else "landscape_16_9"
        content, ext = flux_image(request.prompt + ", " + resolve_profile(request.channel).visualStyle, size)
    except FalError as ex:
        # 422: sebep (anahtar, bakiye, bağlantı) Spring üzerinden adım loguna yazılır
        raise HTTPException(status_code=422, detail=str(ex))
    with new_media_file(request.outputDir, prefix, number, ext) as (staging, file_path):
        with open(staging, "wb") as f:
            f.write(content)

    return {"file": file_path}


# =====================================================================
# RENDER — part görselleri + sesleri -> final video (ffmpeg), bkz. render.py
# Uzun sürebilir (dakikalar); Spring bu çağrıyı uzun zaman aşımıyla yapar.
# =====================================================================

class RenderPart(BaseModel):
    audio: str
    images: list[str]        # bölümün sesi boyunca sırayla gösterilecek görseller
    text: str = ""           # Short altyazısı için anlatım metni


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


@app.post("/agent/render")
def render_endpoint(request: RenderRequest):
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
