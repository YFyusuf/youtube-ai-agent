"""Belgesel kurgusu: part görselleri + anlatım -> tek video (ffmpeg).

Akış:
  1. Her part (bölüm) bir ses dosyasıdır; bölümün görselleri ses boyunca sırayla
     ekrana gelir (süre görsellere eşit bölünür, her görsel bir sahne).
     Sona outro sahnesi (outro.png + kanalın kapanış seslerinden biri) eklenir.
  2. Her sahne ayrı klip olarak üretilir: yavaş, sahneden sahneye değişen
     kamera hareketi (zoom in/out, sağa/sola kaydırma). Klipler önbelleğe
     alınır; tek görsel değişirse sadece o sahne yeniden işlenir.
  3. Klipler yumuşak geçişlerle (crossfade) birleştirilir. Bellek için önce
     12'li gruplar, sonra gruplar birleştirilir. Baş siyahtan açılır, son kararır.
  4. Ses: part sesleri + outro sesi art arda; varsa fon müziği alçak seste
     döngüde, anlatım konuşurken kendiliğinden kısılır (ducking).
     Karışımdan önce her dosya (anlatım, müzik, efekt) aynı referans yüksekliğe çekilir
     (loudness.py); sonra türüne göre sabit dB farkıyla karışır. Sonuç YouTube seviyesine
     (-14 LUFS) dengelenir, en sonda sınırlayıcı hiçbir anın tavanı (-1,5 dB) geçmesine izin vermez.

Short/Reels (short=True): siyahtan açılış, outro ve kararış yok (ilk kare kanca,
son kare döngüye temiz keser); part metinleri ekrana yanan altyazı olarak basılır
(bkz. captions.py).

Hızlı kesim (fast=True, FAST kanalın Short'u): her görsel bir vuruştur (4-10 kelime, bkz.
beats.py). Görsel, vuruşunun ilk kelimesi söylendiği anda sert kesimle gelir (Whisper kelime
zamanları; yoksa harf sayısına göre tahmin). Yumuşak geçiş yok, kamera hareketi daha belirgin.
Her kesimde alçak bir whoosh, ilk karede bir vuruş (hit) sesi. Sesler assets/sfx'ten
(whoosh*.wav, hit*.wav; kendi seslerini koyabilirsin), yoksa ffmpeg ile bir kez üretilir.

Senkron: geçiş, yeni part'ın sesi başladığı anda başlar. Bunun için her sahne
(sonuncusu hariç) geçiş süresi kadar uzatılır; böylece toplam görüntü süresi
toplam ses süresine eşit kalır.
"""
from __future__ import annotations

import hashlib
import json
import os
import shutil
import subprocess
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass
from pathlib import Path

from PIL import Image, ImageDraw

import captions
import cues as cue_library
import dialogue
import loudness
import transcribe

VERSION = 1                 # kurgu mantığı değişirse önbellek geçersiz olsun diye artır
FPS = 30
FADE = 0.6                  # sahneler arası geçiş (sn)
OPEN_FADE = 1.0             # siyahtan açılış (sn)
CLOSE_FADE = 1.5            # siyaha kararış (sn)
OUTRO_TAIL = 1.5            # outro sesinden sonra görüntünün kalma süresi (sn)
SHORT_TAIL = 0.4            # Short: son kelimeden sonra kısa nefes, sonra kesme (döngü)
MOTION_AMOUNT = 0.12        # hareketin şiddeti (en fazla %12 zoom)
FAST_MOTION_AMOUNT = 0.16   # hızlı kesim: 2-3 sn'lik sahnede hareket fark edilsin
MIN_BEAT = 0.4              # hızlı kesimde bir görselin ekranda kalacağı en kısa süre (sn)
# Dizi bölümü (scenes=True): görsel sahnesinin ilk kelimesinde gelir, kısa yumuşak geçişle
SCENE_FADE = 0.3
SCENE_MIN = 0.8             # kısa replik ('Go.') bile en az bu kadar ekranda kalsın
# Dizi bölümü sonu: kararmış ekranda beyaz yazı ("TO BE CONTINUED..."), altında kütüphaneden darbe sesi
END_CARD_SECONDS = 2.2
END_CARD_SOUNDS = ("impact", "drone", "heartbeat")   # ilk bulunan tür kullanılır
END_CARD_MOTION = 0.04      # yazıya çok yavaş yaklaşma
GROUP_SIZE = 12             # tek ffmpeg çağrısında birleştirilen sahne sayısı
MUSIC_VOLUME = 0.22         # fon müziği taban seviyesi (ducking öncesi; müzik önce referansa çekilir)
LIMIT = 0.84                # son sınırlayıcı tavanı (~ -1,5 dBFS): hiçbir an bunu geçemez
LOUDNESS = "I=-14:TP=-1.5:LRA=11"
MUSIC_EXTENSIONS = (".mp3", ".wav", ".m4a", ".ogg", ".flac")
# Efekt seviyeleri: anlatıma göre dB (her efekt önce anlatımla aynı referans yüksekliğe çekilir)
WHOOSH_DB = -14.0           # geçiş sesi: anlatımın altında, fark edilir ama yormaz
HIT_DB = -4.0               # açılış vuruşu: vurgu, ama anlatımdan yüksek değil
ACCENT_DB = -3.0            # gerilim anı (duraklamada): anlatımın hemen altında, net
RISER_DB = -8.0             # yükselen gerilim cümlenin altında çalar: anlatımı bastırmasın
CUE_FADE = 0.5              # gerilim sesi duraklama bitince bu sürede kısılarak biter
SHORT_CUE_RING = 1.0        # Short'ta duraklama yok: ses bu kadar çalıp kısılır
WHOOSH_LEAD = 0.12          # whoosh kesimden biraz önce başlar (kesim sesin tepesine denk gelir)
# Hazır ses yoksa ffmpeg ile üretilen varsayılanlar (lavfi kaynak + şekillendirme)
SFX_RECIPES = {
    # pembe gürültü patlaması: hızlı yükselip sönen, tizleri kırpılmış "vuşş"
    "whoosh-default.wav": ("anoisesrc=d=0.45:c=pink:a=0.8:r=48000",
                           "highpass=f=250,lowpass=f=3500,afade=t=in:d=0.18:curve=exp,"
                           "afade=t=out:st=0.18:d=0.27:curve=exp,volume=1.6"),
    # alçak frekanslı darbe: sinema "boom"u
    "hit-default.wav": ("sine=f=48:d=1.4:r=48000",
                        "volume=2.5,afade=t=in:d=0.01,afade=t=out:st=0.05:d=1.35:curve=exp"),
}

# Kamera hareketleri: zoompan ifadeleri. p = 0..1 arası ilerleme (yumuşak başlayıp biten)
_P = "(on/{n})"
_EASE = f"({_P}*{_P}*(3-2*{_P}))"
MOTIONS = {
    "zoom_in": ("1+{a}*" + _EASE, "iw/2-iw/zoom/2", "ih/2-ih/zoom/2"),
    "pan_right": ("1+{a}", "(iw-iw/zoom)*" + _EASE, "ih/2-ih/zoom/2"),
    "zoom_out": ("1+{a}*(1-" + _EASE + ")", "iw/2-iw/zoom/2", "ih/2-ih/zoom/2"),
    "pan_left": ("1+{a}", "(iw-iw/zoom)*(1-" + _EASE + ")", "ih/2-ih/zoom/2"),
    "rise": ("1+{a}*0.6+{a}*0.4*" + _EASE, "iw/2-iw/zoom/2", "(ih-ih/zoom)*(1-" + _EASE + ")"),
}
MOTION_ORDER = list(MOTIONS)


class RenderError(Exception):
    """Kullanıcıya gösterilebilir kurgu hatası."""


@dataclass(frozen=True)
class Scene:
    image: Path
    duration: float     # sahnenin ekranda görünmesi gereken süre (ses süresi)
    motion: str
    amount: float = MOTION_AMOUNT
    video: Path | None = None   # Veo klibi varsa görsel yerine oynar (sessiz; kısaysa son kare bekler)


def run(cmd: list, cwd: Path | None = None) -> None:
    proc = subprocess.run([str(c) for c in cmd], capture_output=True, text=True,
                          encoding="utf-8", errors="replace", cwd=cwd)
    if proc.returncode != 0:
        tail = " ".join((proc.stderr or "").split()[-40:])
        raise RenderError(f"ffmpeg hata verdi: {tail}")


def tool(name: str) -> str:
    path = shutil.which(name)
    if not path:
        raise RenderError(f"{name} bulunamadı (PATH'te olmalı).")
    return path


def probe_duration(path: Path) -> float:
    out = subprocess.run(
        [tool("ffprobe"), "-v", "error", "-show_entries", "format=duration",
         "-of", "default=noprint_wrappers=1:nokey=1", str(path)],
        capture_output=True, text=True)
    try:
        return float(out.stdout.strip())
    except ValueError:
        raise RenderError(f"Süresi okunamadı: {path.name}") from None


_encoder_cache: dict[str, str] = {}


def pick_encoder() -> str:
    """NVENC (ekran kartı) varsa onu, yoksa libx264 (işlemci) kullan."""
    if "codec" not in _encoder_cache:
        probe = subprocess.run(
            [tool("ffmpeg"), "-hide_banner", "-loglevel", "error", "-f", "lavfi",
             "-i", "color=c=black:s=1280x720:r=30:d=0.2", "-c:v", "h264_nvenc", "-f", "null", "-"],
            capture_output=True)
        _encoder_cache["codec"] = "h264_nvenc" if probe.returncode == 0 else "libx264"
    return _encoder_cache["codec"]


def encode_args(codec: str, final: bool = False) -> list[str]:
    # Ara klipler bir kez daha kodlanacağı için biraz daha yüksek kalitede
    quality = "20" if final else "18"
    if codec == "h264_nvenc":
        return ["-c:v", codec, "-preset", "p5", "-rc", "vbr", "-cq", quality, "-b:v", "0",
                "-pix_fmt", "yuv420p"]
    return ["-c:v", codec, "-preset", "medium", "-crf", quality, "-pix_fmt", "yuv420p"]


def plan_scenes(images: list[Path], durations: list[float], seed: int,
                amount: float = MOTION_AMOUNT, videos: list[Path | None] | None = None) -> list[Scene]:
    """Her görsele bir hareket ata; art arda iki sahne aynı hareketi almaz. videos: görselle aynı sırada klip."""
    scenes = []
    for i, (image, duration) in enumerate(zip(images, durations)):
        motion = MOTION_ORDER[(seed + i) % len(MOTION_ORDER)]
        video = videos[i] if videos and i < len(videos) else None
        scenes.append(Scene(image, duration, motion, amount, video))
    return scenes


def beat_durations(beats: list[str], text: str, duration: float,
                   times: list[tuple[float, float]] | None,
                   min_len: float = MIN_BEAT) -> tuple[list[float], str] | None:
    """Hızlı kesim: her vuruşun görseli, vuruşun ilk kelimesi söylendiği an başlar.
    times: part metninin kelime zamanları (part başına göre, Whisper); None ise harf sayısıyla tahmin.
    Döner: (vuruş süreleri, "whisper" | "tahmini"); vuruşlar metni birebir kapsamıyorsa None."""
    words = text.split()
    if not beats or [w for b in beats for w in b.split()] != words:
        return None             # metin vuruş planından sonra düzenlenmiş: eşleştirilemez
    n = len(beats)
    if duration < n * min_len:
        return None
    first_word, k = [], 0
    for b in beats:
        first_word.append(k)
        k += len(b.split())
    if times and len(times) == len(words):
        cuts, mode = [times[i][0] for i in first_word], "whisper"
    else:
        weights = [len(w) + 1 for w in words]
        total, position, acc = sum(weights), [], 0
        for w in weights:
            position.append(duration * acc / total)
            acc += w
        cuts, mode = [position[i] for i in first_word], "tahmini"
    cuts[0] = 0.0               # ilk görsel videonun ilk karesinde
    # Her görsel en az min_len kalsın: önce ileri (sıra bozulmasın), sonra geri (sona yer kalsın)
    for i in range(1, n):
        cuts[i] = max(cuts[i], cuts[i - 1] + min_len)
    for i in range(n - 1, 0, -1):
        limit = cuts[i + 1] - min_len if i + 1 < n else duration - min_len
        cuts[i] = min(cuts[i], limit)
    bounds = cuts + [duration]
    return [bounds[i + 1] - bounds[i] for i in range(n)], mode


def clip_lengths(scenes: list[Scene], fade: float = FADE) -> list[float]:
    """Sahne klip süreleri: sonuncu hariç her klip geçiş payı kadar uzun."""
    return [s.duration + (fade if i < len(scenes) - 1 else 0.0) for i, s in enumerate(scenes)]


def motion_filter(scene: Scene, frames: int, w: int, h: int) -> str:
    z, x, y = (part.format(a=scene.amount, n=max(frames - 1, 1)) for part in MOTIONS[scene.motion])
    # 2 kat büyük tuvalde hareket: zoompan tam sayıya yuvarladığı için titremeyi azaltır
    W, H = w * 2, h * 2
    return (f"scale={W}:{H}:force_original_aspect_ratio=increase,crop={W}:{H},setsar=1,"
            f"zoompan=z='{z}':x='{x}':y='{y}':d=1:s={W}x{H}:fps={FPS},"
            f"scale={w}:{h}:flags=lanczos,format=yuv420p")


def render_clip(scene: Scene, length: float, out: Path, w: int, h: int, codec: str) -> None:
    frames = max(1, round(length * FPS))
    tmp = out.with_suffix(".tmp.mp4")
    if scene.video is not None:
        # Klip kadraja oturtulur; sahneden uzunsa kesilir, kısaysa son karesi bekletilir. Ses alınmaz.
        run([tool("ffmpeg"), "-hide_banner", "-loglevel", "error", "-y", "-i", scene.video,
             "-vf", (f"scale={w}:{h}:force_original_aspect_ratio=increase,crop={w}:{h},setsar=1,fps={FPS},"
                     f"tpad=stop_mode=clone:stop_duration={length:.3f},format=yuv420p"),
             "-frames:v", frames, "-r", FPS, "-an", *encode_args(codec), "-video_track_timescale", "90000", tmp])
        os.replace(tmp, out)
        return
    run([tool("ffmpeg"), "-hide_banner", "-loglevel", "error", "-y",
         "-loop", "1", "-framerate", FPS, "-i", scene.image,
         "-vf", motion_filter(scene, frames, w, h), "-frames:v", frames, "-r", FPS, "-an",
         *encode_args(codec), "-video_track_timescale", "90000", tmp])
    os.replace(tmp, out)


def clip_key(scene: Scene, length: float, w: int, h: int, codec: str) -> str:
    st = scene.image.stat()
    data = dict(v=VERSION, img=str(scene.image.resolve()), size=st.st_size, mtime=st.st_mtime_ns,
                len=round(length, 4), motion=scene.motion, w=w, h=h, codec=codec, amount=scene.amount)
    if scene.video is not None:
        vs = scene.video.stat()
        data.update(video=str(scene.video.resolve()), vsize=vs.st_size, vmtime=vs.st_mtime_ns)
    return hashlib.sha256(json.dumps(data, sort_keys=True).encode()).hexdigest()[:20]


def xfade_chain(clips: list[Path], lengths: list[float], out: Path, codec: str,
                extra_filter: str = "", cwd: Path | None = None, fade: float = FADE) -> None:
    """Klipleri sırayla crossfade ile birleştirir (fade=0: sert kesim, uç uca ekleme);
    extra_filter sonuca eklenir (ör. açılış/kararış)."""
    if len(clips) == 1 and not extra_filter:
        shutil.copyfile(clips[0], out)
        return
    args = [tool("ffmpeg"), "-hide_banner", "-loglevel", "error", "-y"]
    for clip in clips:
        args += ["-i", clip]
    chains, current, elapsed = [], "0:v", lengths[0]
    if fade <= 0:
        if len(clips) > 1:
            current = "cut"
            chains.append("".join(f"[{i}:v]" for i in range(len(clips)))
                          + f"concat=n={len(clips)}:v=1:a=0[{current}]")
    else:
        for i in range(1, len(clips)):
            label = f"x{i}"
            chains.append(f"[{current}][{i}:v]xfade=transition=fade:duration={fade:.3f}:"
                          f"offset={elapsed - fade:.4f}[{label}]")
            elapsed += lengths[i] - fade
            current = label
    if extra_filter:
        chains.append(f"[{current}]{extra_filter}[final]")
        current = "final"
    graph = ";".join(chains) if chains else f"[0:v]null[{current}]"
    run(args + ["-filter_complex", graph, "-map", f"[{current}]", "-an", "-r", FPS,
                *encode_args(codec), "-video_track_timescale", "90000", out], cwd=cwd)


def caption_timing(text: str, audio: Path) -> list[tuple[float, float]] | None:
    """Bölümün kelime zamanları (Whisper); yoksa/eşleşmezse None -> tahmini zamanlama."""
    if not text.strip():
        return None
    try:
        heard = transcribe.word_times(audio)
    except Exception as ex:  # altyazı yüzünden kurgu durmasın
        print(f"Altyazı zamanlaması alınamadı: {type(ex).__name__}")
        return None
    return captions.align(text.split(), heard) if heard else None


def find_outro(brand_dir: Path | None, seed: int) -> tuple[Path, Path] | None:
    if not brand_dir:
        return None
    image = brand_dir / "outro.png"
    voices = sorted(brand_dir.glob("outro-voice-*.wav"))
    if not image.is_file() or not voices:
        return None
    return image, voices[seed % len(voices)]


def find_music(music_dir: Path | None, seed: int) -> Path | None:
    if not music_dir or not music_dir.is_dir():
        return None
    tracks = sorted(p for p in music_dir.iterdir() if p.suffix.lower() in MUSIC_EXTENSIONS)
    return tracks[seed % len(tracks)] if tracks else None


def ensure_sfx(sfx_dir: Path | None) -> tuple[list[Path], list[Path]]:
    """(whoosh sesleri, hit sesleri). Klasörde yoksa varsayılanları ffmpeg ile bir kez üretir."""
    if not sfx_dir:
        return [], []
    sfx_dir.mkdir(parents=True, exist_ok=True)
    for name, (source, shape) in SFX_RECIPES.items():
        target = sfx_dir / name
        kind = name.split("-")[0]
        if any(sfx_dir.glob(f"{kind}*.wav")):
            continue            # kullanıcının ya da önceden üretilmiş ses var
        tmp = target.with_suffix(".tmp.wav")
        run([tool("ffmpeg"), "-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i", source,
             "-af", shape, "-ac", "2", tmp])
        os.replace(tmp, target)
    return sorted(sfx_dir.glob("whoosh*.wav")), sorted(sfx_dir.glob("hit*.wav"))


def plan_sfx(durations: list[float], whooshes: list[Path], hits: list[Path],
             seed: int) -> list[tuple[float, Path, float]]:
    """(başlangıç sn, dosya, anlatıma göre dB, kısılma anı): ilk karede hit, her kesimde biraz önceden whoosh.
    Birden fazla whoosh varsa sırayla dönülür (hep aynı ses tekrar etmesin)."""
    events = []
    if hits:
        events.append((0.0, hits[seed % len(hits)], HIT_DB, None))
    if whooshes:
        t = 0.0
        for i, d in enumerate(durations[:-1]):
            t += d
            events.append((max(t - WHOOSH_LEAD, 0.0), whooshes[(seed + i) % len(whooshes)], WHOOSH_DB, None))
    return events


def plan_cues(parts: list[dict], voice_durations: list[float], cue_dir: Path | None,
              seed: int) -> list[tuple[float, Path, float, float | None]]:
    """Gerilim anları -> ses olayları. Sesler duraklamanın başında vurur ve duraklama bitince kısılır;
    "riser" ise cümlenin altında yükselip duraklamanın başında biter."""
    sounds = cue_library.library_sounds(cue_dir)
    events, offset, k = [], 0.0, 0
    for part, length in zip(parts, voice_durations):
        for cue in part.get("cues") or []:
            path = cue_library.pick_sound(str(cue.get("sound") or ""), sounds, seed + k)
            k += 1
            if path is None:
                continue
            at = offset + float(cue.get("time") or 0.0)
            pause = float(cue.get("pause") or 0.0)
            if cue.get("sound") == "riser":
                events.append((max(at - probe_duration(path), offset), path, RISER_DB, None))
            else:
                events.append((at, path, ACCENT_DB, pause if pause > 0 else SHORT_CUE_RING))
        offset += length
    return events


def make_end_card(text: str, width: int, height: int, work_dir: Path, fonts_dir: Path | None) -> Path:
    """Siyah zeminde ortalı beyaz yazı. Ad metne/boyuta/fonta göre: aynıysa yeniden yazılmaz (klip önbelleği tutar)."""
    import thumbnail   # Pillow font yardımcıları orada (font bulma, sığdırma)
    font_path = thumbnail.find_font(fonts_dir)
    key = hashlib.sha256(f"{text}|{width}x{height}|{font_path}".encode()).hexdigest()[:12]
    work_dir.mkdir(parents=True, exist_ok=True)
    out = work_dir / f"end-card-{key}.png"
    if out.is_file():
        return out
    image = Image.new("RGB", (width, height), (0, 0, 0))
    draw = ImageDraw.Draw(image)
    size = min(thumbnail.fit_size([text], font_path, int(width * 0.8), int(height * 0.2)), int(height * 0.06))
    font = thumbnail._font(font_path, size)
    left, top, right, bottom = draw.textbbox((0, 0), text, font=font)
    draw.text(((width - (right - left)) / 2 - left, (height - (bottom - top)) / 2 - top), text,
              font=font, fill=(235, 235, 235))
    tmp = out.with_suffix(".tmp.png")
    image.save(tmp, "PNG")
    os.replace(tmp, out)
    return out


def end_card_sound(cue_dir: Path | None, seed: int) -> Path | None:
    sounds = cue_library.library_sounds(cue_dir)
    for kind in END_CARD_SOUNDS:
        path = cue_library.pick_sound(kind, sounds, seed)
        if path is not None:
            return path
    return None


def build_audio(voice_files: list[Path], tail: float, total: float, music: Path | None,
                out: Path, sfx: list[tuple[float, Path, float]] | None = None,
                levels: loudness.Cache | None = None) -> None:
    """Anlatım (+ outro sesi) art arda, sonuna sessizlik; varsa müzik ducking ile; varsa ses
    efektleri zamanında üstüne; her kaynak önce referans yüksekliğe çekilir; -14 LUFS + sınırlayıcı.
    sfx: (başlangıç sn, dosya, anlatıma göre dB, kısılma anı sn ya da None)."""
    levels = levels or loudness.Cache(None)
    args = [tool("ffmpeg"), "-hide_banner", "-loglevel", "error", "-y"]
    for f in voice_files:
        args += ["-i", f]
    n = len(voice_files)
    norm = "aresample=48000,aformat=sample_fmts=fltp:channel_layouts=stereo,asetpts=PTS-STARTPTS"
    graph = [f"[{i}:a]{norm},volume={levels.gain(Path(f)):.2f}dB[v{i}]" for i, f in enumerate(voice_files)]
    graph.append(f"aevalsrc=0:c=stereo:s=48000:d={tail:.3f}[pad]")
    graph.append("".join(f"[v{i}]" for i in range(n)) + f"[pad]concat=n={n + 1}:v=0:a=1[voice]")
    if music:
        args += ["-stream_loop", "-1", "-i", music]
        graph.append("[voice]asplit=2[vmix][vkey]")
        graph.append(f"[{n}:a]{norm},volume={levels.gain(Path(music)):.2f}dB,volume={MUSIC_VOLUME},atrim=0:{total:.3f},"
                     f"afade=t=in:d=2,afade=t=out:st={max(total - 3, 0):.3f}:d=3[bed]")
        # Anlatım konuşurken müzik kısılır, susunca geri gelir
        graph.append("[bed][vkey]sidechaincompress=threshold=0.03:ratio=8:attack=20:release=500[ducked]")
        graph.append("[vmix][ducked]amix=inputs=2:normalize=0:duration=first[mixed]")
        source = "mixed"
    else:
        source = "voice"
    if sfx:
        first = n + (1 if music else 0)
        labels = []
        for k, (start, path, level_db, fade_at) in enumerate(sfx):
            args += ["-i", path]
            ms = round(start * 1000)
            # Önce referansa çekilir (alçak fısıltı da), sonra baştaki sessizlik kırpılır (vurgu tam
            # zamanında), en son türün seviyesi uygulanır
            gain = levels.gain(Path(path))
            graph.append(f"[{first + k}:a]{norm},volume={gain:.2f}dB,"
                         f"silenceremove=start_periods=1:start_threshold=-50dB,"
                         f"volume={level_db:.2f}dB,"
                         + (f"afade=t=out:st={fade_at:.3f}:d={CUE_FADE},atrim=0:{fade_at + CUE_FADE:.3f},"
                            if fade_at is not None else "")
                         + f"adelay={ms}|{ms}[fx{k}]")
            labels.append(f"[fx{k}]")
        graph.append("".join(labels) + f"amix=inputs={len(labels)}:normalize=0:duration=longest[fx]")
        graph.append(f"[{source}][fx]amix=inputs=2:normalize=0:duration=first[withfx]")
        source = "withfx"
    graph.append(f"[{source}]loudnorm={LOUDNESS},aresample=48000,"
                 f"alimiter=limit={LIMIT}:attack=5:release=80:level=false[aout]")
    run(args + ["-filter_complex", ";".join(graph), "-map", "[aout]", "-t", f"{total:.3f}",
                "-c:a", "pcm_s16le", out])


def render_video(parts: list[dict], output: Path, work_dir: Path, width: int, height: int,
                 brand_dir: Path | None = None, music_dir: Path | None = None, seed: int = 0,
                 workers: int = 4, short: bool = False, fast: bool = False,
                 sfx_dir: Path | None = None, music_file: Path | None = None,
                 cue_dir: Path | None = None, scenes: bool = False, end_card: str | None = None,
                 fonts_dir: Path | None = None) -> dict:
    """parts: [{"audio": yol, "images": [yol, ...], "text": anlatım, "beats": [vuruş metni, ...]}, ...]
    sırayla (eski tek görselli kayıtlar için "image": yol da kabul edilir). Sonucu output'a yazar.
    short=True: Shorts/Reels kurgusu (açılış/outro/kararış yok, altyazı var).
    fast=True (sadece short ile): görseller vuruş başında sert kesilir (beats uymazsa eşit bölünür).
    scenes=True (dizi bölümü, her format): görsel sahnesinin ilk kelimesinde kısa yumuşak geçişle gelir;
    replik sahnesinde konuşan ekrandadır (beats = sahne metinleri; uymazsa eşit bölünür).
    end_card: doluysa en sona END_CARD_SECONDS'lik kapanış kartı (siyah zemin, beyaz yazı, darbe sesi)."""
    fast = fast and short
    scene_cut = scenes and not fast
    if not parts:
        raise RenderError("Kurgulanacak part yok.")
    part_images, voices, part_videos = [], [], []
    for i, part in enumerate(parts, start=1):
        audio = Path(part["audio"])
        images_of_part = [Path(p) for p in (part.get("images") or ([part["image"]] if part.get("image") else []))]
        if not audio.is_file():
            raise RenderError(f"Part {i}: ses dosyası yok ({audio.name}).")
        if not images_of_part:
            raise RenderError(f"Part {i}: görsel yok.")
        missing = [p.name for p in images_of_part if not p.is_file()]
        if missing:
            raise RenderError(f"Part {i}: görsel dosyası yok ({', '.join(missing)}).")
        # Veo klipleri görsellerle aynı sırada (klibi olmayan sahne None)
        videos_of_part = [Path(v) if v else None for v in (part.get("videos") or [])]
        videos_of_part = (videos_of_part + [None] * len(images_of_part))[:len(images_of_part)]
        lost = [v.name for v in videos_of_part if v is not None and not v.is_file()]
        if lost:
            raise RenderError(f"Part {i}: sahne klibi yok ({', '.join(lost)}); klibi yeniden üret ya da kaldır.")
        part_images.append(images_of_part)
        part_videos.append(videos_of_part)
        voices.append(audio)
    durations = [probe_duration(a) for a in voices]
    too_short = [i + 1 for i, d in enumerate(durations) if d < 1.0]
    if too_short:
        raise RenderError(f"Ses çok kısa (1 sn altı): part {too_short}.")

    voice_durations = list(durations)
    # Short: kelime zamanları bir kez alınır; hem altyazı hem hızlı kesim kullanır
    # Dizi replik etiketi ([ELIAS]: "...") altyazıda görünmez
    texts = [dialogue.plain(str(p.get("text") or "")) for p in parts]
    timings = ([caption_timing(text, audio) for text, audio in zip(texts, voices)]
               if short or scene_cut else [])
    # Sahneler: belgeselde bölümün ses süresi görsellere eşit bölünür; hızlı kesimde vuruş başında
    images, durations, beat_modes, videos = [], [], [], []
    for index, (images_of_part, length) in enumerate(zip(part_images, voice_durations)):
        images += images_of_part
        videos += part_videos[index]
        beats = parts[index].get("beats") or []
        planned = (beat_durations(beats, texts[index], length, timings[index],
                                  SCENE_MIN if scene_cut else MIN_BEAT)
                   if (fast or scene_cut) and len(beats) == len(images_of_part) else None)
        if planned:
            durations += planned[0]
            beat_modes.append(planned[1])
        else:
            durations += [length / len(images_of_part)] * len(images_of_part)
            beat_modes.append("eşit")
    outro = None if short else find_outro(brand_dir, seed)
    if outro:
        outro_image, outro_voice = outro
        images.append(outro_image)
        videos.append(None)
        voices.append(outro_voice)
        durations.append(probe_duration(outro_voice) + OUTRO_TAIL)
        tail = OUTRO_TAIL
    else:
        # outro yoksa son görüntü kararırken sessizlik; Short'ta kısa nefes ve kesme
        tail = SHORT_TAIL if short else CLOSE_FADE

    if not outro:
        durations[-1] += tail
    card_start = None
    if end_card:
        card_start = sum(durations)
        images.append(make_end_card(end_card, width, height, work_dir, fonts_dir))
        videos.append(None)
        durations.append(END_CARD_SECONDS)
        tail += END_CARD_SECONDS      # kart boyunca anlatım yok, sadece kartın sesi
    fade = 0.0 if fast else SCENE_FADE if scene_cut else FADE
    scenes = plan_scenes(images, durations, seed, FAST_MOTION_AMOUNT if fast else MOTION_AMOUNT, videos)
    if end_card:
        scenes[-1] = Scene(scenes[-1].image, scenes[-1].duration, "zoom_in", END_CARD_MOTION)
    lengths = clip_lengths(scenes, fade)
    total = sum(s.duration for s in scenes)

    codec = pick_encoder()
    cache = work_dir / "clips"
    cache.mkdir(parents=True, exist_ok=True)
    clips = [cache / f"clip_{clip_key(s, l, width, height, codec)}.mp4" for s, l in zip(scenes, lengths)]
    todo = [(s, l, c) for s, l, c in zip(scenes, lengths, clips) if not (c.is_file() and c.stat().st_size)]
    # Sahneler birbirinden bağımsız: paralel üret (her biri tek çekirdek kullanır)
    with ThreadPoolExecutor(max_workers=max(1, workers)) as pool:
        list(pool.map(lambda job: render_clip(job[0], job[1], job[2], width, height, codec), todo))

    # 1. seviye: 12'li gruplar. Grubun son klibi (en son grup hariç) geçiş payını taşır.
    groups, group_lengths = [], []
    for g in range(0, len(clips), GROUP_SIZE):
        part_clips, part_lengths = clips[g:g + GROUP_SIZE], lengths[g:g + GROUP_SIZE]
        group_out = work_dir / f"group_{g // GROUP_SIZE:03d}.mp4"
        xfade_chain(part_clips, part_lengths, group_out, codec, fade=fade)
        groups.append(group_out)
        group_lengths.append(sum(part_lengths) - fade * (len(part_lengths) - 1))

    # 2. seviye: gruplar + siyahtan açılış / siyaha kararış (Short'ta yerine altyazı)
    chunks, caption_mode = [], None
    if short:
        caption_mode = ("whisper" if all(t is not None for t in timings)
                        else "tahmini" if all(t is None for t in timings) else "kısmen whisper")
        chunks = captions.plan_chunks(texts, voice_durations, timings)
        if chunks:
            # ass filtresine Windows yolu (C:) kaçışsız verilemiyor: göreli ad + cwd
            captions.write_ass(chunks, work_dir / "captions.ass", width, height, highlight=fast)
        edges = "ass=captions.ass,format=yuv420p" if chunks else ""
    else:
        edges = (f"fade=t=in:st=0:d={OPEN_FADE},"
                 f"fade=t=out:st={max(total - CLOSE_FADE, 0):.3f}:d={CLOSE_FADE},format=yuv420p")
    silent = work_dir / "video_silent.mp4"
    xfade_chain(groups, group_lengths, silent, codec, extra_filter=edges, cwd=work_dir, fade=fade)

    audio = work_dir / "audio_mix.wav"
    # Kullanıcının onayladığı müzik önceliklidir; verilmediyse eski davranış (klasörden seed ile)
    if music_file is not None and not music_file.is_file():
        raise RenderError(f"Seçilen müzik dosyası yok: {music_file.name}")
    music = music_file or find_music(music_dir, seed)
    sfx = plan_sfx([s.duration for s in scenes], *ensure_sfx(sfx_dir), seed) if fast else []
    cue_events = plan_cues(parts, voice_durations, cue_dir, seed)
    sfx += cue_events
    card_sound = end_card_sound(cue_dir, seed) if end_card else None
    if card_sound is not None:
        sfx.append((card_start, card_sound, ACCENT_DB, END_CARD_SECONDS))
    build_audio(voices, tail, total, music, audio, sfx, loudness.Cache(work_dir / "loudness.json"))

    output.parent.mkdir(parents=True, exist_ok=True)
    tmp = output.with_name(output.stem + ".tmp.mp4")
    run([tool("ffmpeg"), "-hide_banner", "-loglevel", "error", "-y", "-i", silent, "-i", audio,
         "-map", "0:v:0", "-map", "1:a:0", "-c:v", "copy", "-c:a", "aac", "-b:a", "192k",
         "-t", f"{total:.3f}", "-movflags", "+faststart", tmp])
    os.replace(tmp, output)
    return {
        "file": str(output).replace("\\", "/"),
        "durationSeconds": round(total, 2),
        "scenes": len(scenes),
        "renderedScenes": len(todo),
        "encoder": codec,
        "music": music.name if music else None,
        "outro": bool(outro),
        "captions": len(chunks),
        "captionTiming": caption_mode,
        # Whisper ekran kartında mı (cuda) işlemcide mi (cpu) çalıştı; kullanılmadıysa None
        "captionDevice": transcribe.current_device() if caption_mode in ("whisper", "kısmen whisper") else None,
        # Hızlı kesimde görseller nasıl zamanlandı: whisper | kısmen whisper | tahmini | eşit
        "beatTiming": summarize_beats(beat_modes) if fast or scene_cut else None,
        "sfx": len(sfx) - len(cue_events),
        "cues": len(cue_events),
        "videoClips": sum(1 for s in scenes if s.video is not None),
        # Kapanış kartı: yazı + sesi (ses kütüphanesi boşsa sessiz kart)
        "endCard": end_card or None,
        "endCardSound": card_sound.name if card_sound is not None else None,
    }


def summarize_beats(modes: list[str]) -> str:
    if "eşit" in modes:
        return "eşit"
    if all(m == "whisper" for m in modes):
        return "whisper"
    return "kısmen whisper" if "whisper" in modes else "tahmini"
