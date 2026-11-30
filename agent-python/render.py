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
     Sonuç YouTube seviyesine (-14 LUFS) dengelenir.

Short/Reels (short=True): siyahtan açılış, outro ve kararış yok (ilk kare kanca,
son kare döngüye temiz keser); part metinleri ekrana yanan altyazı olarak basılır
(bkz. captions.py).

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

import captions
import transcribe

VERSION = 1                 # kurgu mantığı değişirse önbellek geçersiz olsun diye artır
FPS = 30
FADE = 0.6                  # sahneler arası geçiş (sn)
OPEN_FADE = 1.0             # siyahtan açılış (sn)
CLOSE_FADE = 1.5            # siyaha kararış (sn)
OUTRO_TAIL = 1.5            # outro sesinden sonra görüntünün kalma süresi (sn)
SHORT_TAIL = 0.4            # Short: son kelimeden sonra kısa nefes, sonra kesme (döngü)
MOTION_AMOUNT = 0.12        # hareketin şiddeti (en fazla %12 zoom)
GROUP_SIZE = 12             # tek ffmpeg çağrısında birleştirilen sahne sayısı
MUSIC_VOLUME = 0.22         # fon müziği taban seviyesi (ducking öncesi)
LOUDNESS = "I=-14:TP=-1.5:LRA=11"
MUSIC_EXTENSIONS = (".mp3", ".wav", ".m4a", ".ogg", ".flac")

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


def plan_scenes(images: list[Path], durations: list[float], seed: int) -> list[Scene]:
    """Her görsele bir hareket ata; art arda iki sahne aynı hareketi almaz."""
    scenes = []
    for i, (image, duration) in enumerate(zip(images, durations)):
        motion = MOTION_ORDER[(seed + i) % len(MOTION_ORDER)]
        scenes.append(Scene(image, duration, motion))
    return scenes


def clip_lengths(scenes: list[Scene], fade: float = FADE) -> list[float]:
    """Sahne klip süreleri: sonuncu hariç her klip geçiş payı kadar uzun."""
    return [s.duration + (fade if i < len(scenes) - 1 else 0.0) for i, s in enumerate(scenes)]


def motion_filter(scene: Scene, frames: int, w: int, h: int) -> str:
    z, x, y = (part.format(a=MOTION_AMOUNT, n=max(frames - 1, 1)) for part in MOTIONS[scene.motion])
    # 2 kat büyük tuvalde hareket: zoompan tam sayıya yuvarladığı için titremeyi azaltır
    W, H = w * 2, h * 2
    return (f"scale={W}:{H}:force_original_aspect_ratio=increase,crop={W}:{H},setsar=1,"
            f"zoompan=z='{z}':x='{x}':y='{y}':d=1:s={W}x{H}:fps={FPS},"
            f"scale={w}:{h}:flags=lanczos,format=yuv420p")


def render_clip(scene: Scene, length: float, out: Path, w: int, h: int, codec: str) -> None:
    frames = max(1, round(length * FPS))
    tmp = out.with_suffix(".tmp.mp4")
    run([tool("ffmpeg"), "-hide_banner", "-loglevel", "error", "-y",
         "-loop", "1", "-framerate", FPS, "-i", scene.image,
         "-vf", motion_filter(scene, frames, w, h), "-frames:v", frames, "-r", FPS, "-an",
         *encode_args(codec), "-video_track_timescale", "90000", tmp])
    os.replace(tmp, out)


def clip_key(scene: Scene, length: float, w: int, h: int, codec: str) -> str:
    st = scene.image.stat()
    data = dict(v=VERSION, img=str(scene.image.resolve()), size=st.st_size, mtime=st.st_mtime_ns,
                len=round(length, 4), motion=scene.motion, w=w, h=h, codec=codec, amount=MOTION_AMOUNT)
    return hashlib.sha256(json.dumps(data, sort_keys=True).encode()).hexdigest()[:20]


def xfade_chain(clips: list[Path], lengths: list[float], out: Path, codec: str,
                extra_filter: str = "", cwd: Path | None = None) -> None:
    """Klipleri sırayla crossfade ile birleştirir; extra_filter sonuca eklenir (ör. açılış/kararış)."""
    if len(clips) == 1 and not extra_filter:
        shutil.copyfile(clips[0], out)
        return
    args = [tool("ffmpeg"), "-hide_banner", "-loglevel", "error", "-y"]
    for clip in clips:
        args += ["-i", clip]
    chains, current, elapsed = [], "0:v", lengths[0]
    for i in range(1, len(clips)):
        label = f"x{i}"
        chains.append(f"[{current}][{i}:v]xfade=transition=fade:duration={FADE:.3f}:"
                      f"offset={elapsed - FADE:.4f}[{label}]")
        elapsed += lengths[i] - FADE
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


def build_audio(voice_files: list[Path], tail: float, total: float, music: Path | None,
                out: Path) -> None:
    """Anlatım (+ outro sesi) art arda, sonuna sessizlik; varsa müzik ducking ile; -14 LUFS."""
    args = [tool("ffmpeg"), "-hide_banner", "-loglevel", "error", "-y"]
    for f in voice_files:
        args += ["-i", f]
    n = len(voice_files)
    norm = "aresample=48000,aformat=sample_fmts=fltp:channel_layouts=stereo,asetpts=PTS-STARTPTS"
    graph = [f"[{i}:a]{norm}[v{i}]" for i in range(n)]
    graph.append(f"aevalsrc=0:c=stereo:s=48000:d={tail:.3f}[pad]")
    graph.append("".join(f"[v{i}]" for i in range(n)) + f"[pad]concat=n={n + 1}:v=0:a=1[voice]")
    if music:
        args += ["-stream_loop", "-1", "-i", music]
        graph.append("[voice]asplit=2[vmix][vkey]")
        graph.append(f"[{n}:a]{norm},volume={MUSIC_VOLUME},atrim=0:{total:.3f},"
                     f"afade=t=in:d=2,afade=t=out:st={max(total - 3, 0):.3f}:d=3[bed]")
        # Anlatım konuşurken müzik kısılır, susunca geri gelir
        graph.append("[bed][vkey]sidechaincompress=threshold=0.03:ratio=8:attack=20:release=500[ducked]")
        graph.append("[vmix][ducked]amix=inputs=2:normalize=0:duration=first[mixed]")
        source = "mixed"
    else:
        source = "voice"
    graph.append(f"[{source}]loudnorm={LOUDNESS},aresample=48000[aout]")
    run(args + ["-filter_complex", ";".join(graph), "-map", "[aout]", "-t", f"{total:.3f}",
                "-c:a", "pcm_s16le", out])


def render_video(parts: list[dict], output: Path, work_dir: Path, width: int, height: int,
                 brand_dir: Path | None = None, music_dir: Path | None = None, seed: int = 0,
                 workers: int = 4, short: bool = False) -> dict:
    """parts: [{"audio": yol, "images": [yol, ...], "text": anlatım}, ...] sırayla
    (eski tek görselli kayıtlar için "image": yol da kabul edilir). Sonucu output'a yazar.
    short=True: Shorts/Reels kurgusu (açılış/outro/kararış yok, altyazı var)."""
    if not parts:
        raise RenderError("Kurgulanacak part yok.")
    part_images, voices = [], []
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
        part_images.append(images_of_part)
        voices.append(audio)
    durations = [probe_duration(a) for a in voices]
    too_short = [i + 1 for i, d in enumerate(durations) if d < 1.0]
    if too_short:
        raise RenderError(f"Ses çok kısa (1 sn altı): part {too_short}.")

    voice_durations = list(durations)
    # Sahneler: her bölümün ses süresi, bölümün görsellerine eşit bölünür
    images, durations = [], []
    for images_of_part, length in zip(part_images, voice_durations):
        images += images_of_part
        durations += [length / len(images_of_part)] * len(images_of_part)
    outro = None if short else find_outro(brand_dir, seed)
    if outro:
        outro_image, outro_voice = outro
        images.append(outro_image)
        voices.append(outro_voice)
        durations.append(probe_duration(outro_voice) + OUTRO_TAIL)
        tail = OUTRO_TAIL
    else:
        # outro yoksa son görüntü kararırken sessizlik; Short'ta kısa nefes ve kesme
        tail = SHORT_TAIL if short else CLOSE_FADE

    if not outro:
        durations[-1] += tail
    scenes = plan_scenes(images, durations, seed)
    lengths = clip_lengths(scenes)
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
        xfade_chain(part_clips, part_lengths, group_out, codec)
        groups.append(group_out)
        group_lengths.append(sum(part_lengths) - FADE * (len(part_lengths) - 1))

    # 2. seviye: gruplar + siyahtan açılış / siyaha kararış (Short'ta yerine altyazı)
    chunks, caption_mode = [], None
    if short:
        texts = [str(p.get("text") or "") for p in parts]
        timings = [caption_timing(text, audio) for text, audio in zip(texts, voices)]
        caption_mode = ("whisper" if all(t is not None for t in timings)
                        else "tahmini" if all(t is None for t in timings) else "kısmen whisper")
        chunks = captions.plan_chunks(texts, voice_durations, timings)
        if chunks:
            # ass filtresine Windows yolu (C:) kaçışsız verilemiyor: göreli ad + cwd
            captions.write_ass(chunks, work_dir / "captions.ass", width, height)
        edges = "ass=captions.ass,format=yuv420p" if chunks else ""
    else:
        edges = (f"fade=t=in:st=0:d={OPEN_FADE},"
                 f"fade=t=out:st={max(total - CLOSE_FADE, 0):.3f}:d={CLOSE_FADE},format=yuv420p")
    silent = work_dir / "video_silent.mp4"
    xfade_chain(groups, group_lengths, silent, codec, extra_filter=edges, cwd=work_dir)

    audio = work_dir / "audio_mix.wav"
    music = find_music(music_dir, seed)
    build_audio(voices, tail, total, music, audio)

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
    }
