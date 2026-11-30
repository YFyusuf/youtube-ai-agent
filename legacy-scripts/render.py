"""Reusable documentary renderer: animated photos, crossfades, narration.

Usage:
  python render.py mk_ultra --preview
  python render.py mk_ultra --preview --preview-scenes 8
  python render.py mk_ultra --part 1
  python render.py mk_ultra --full

Requires FFmpeg/ffprobe. Uses the existing config.json and timeline.json.
"""

import argparse
import hashlib
import json
import math
import shutil
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
VERSION = 6


def run(command):
    subprocess.run([str(x) for x in command], check=True)


def executable(name):
    value = shutil.which(name)
    if not value:
        raise RuntimeError(f"{name} was not found on PATH")
    return value


def encoder_for(ffmpeg, preferred):
    if preferred != "h264_nvenc":
        return preferred
    p = subprocess.run(
        [
            ffmpeg,
            "-hide_banner",
            "-loglevel",
            "error",
            "-f",
            "lavfi",
            "-i",
            "color=c=black:s=1280x720:r=30:d=0.2",
            "-frames:v",
            "2",
            "-c:v",
            "h264_nvenc",
            "-f",
            "null",
            "-",
        ],
        capture_output=True,
    )
    if p.returncode == 0:
        return "h264_nvenc"
    print("NVENC unavailable; falling back to libx264")
    return "libx264"


def encoding_options(codec):
    if codec == "h264_nvenc":
        return ["-c:v", codec, "-preset", "p4", "-cq", "23", "-b:v", "0"]
    if codec == "libx264":
        return ["-c:v", codec, "-preset", "veryfast", "-crf", "21"]
    return ["-c:v", codec]


def probe_duration(ffprobe, path):
    p = subprocess.run(
        [
            ffprobe,
            "-v",
            "error",
            "-show_entries",
            "format=duration",
            "-of",
            "default=noprint_wrappers=1:nokey=1",
            str(path),
        ],
        capture_output=True,
        text=True,
        check=True,
    )
    return float(p.stdout.strip())


def cache_key(item, w, h, fps, codec, overlap, zoom):
    source = Path(item["file"])
    st = source.stat()
    obj = dict(
        version=VERSION,
        file=str(source.resolve()),
        size=st.st_size,
        mtime=st.st_mtime_ns,
        duration=item["duration"],
        type=item["type"],
        w=w,
        h=h,
        fps=fps,
        codec=codec,
        overlap=overlap,
        zoom=zoom,
    )
    return hashlib.sha256(json.dumps(obj, sort_keys=True).encode()).hexdigest()[:20]


def create_segment(ffmpeg, item, output, w, h, fps, codec, duration, zoom):
    source = Path(item["file"])
    if not source.is_file():
        raise FileNotFoundError(source)
    frames = max(1, round(duration * fps))
    # Use a larger source canvas, then zoom continuously across output frames.
    # `on` is zoompan's output-frame index; this ensures real movement over time.
    if item["type"] == "image":
        scale_w = w * 2
        scale_h = h * 2
        final_zoom = max(1.01, float(zoom))

        filt = (
            f"scale={scale_w}:{scale_h}:"
            f"force_original_aspect_ratio=increase,"
            f"crop={scale_w}:{scale_h},"
            f"setsar=1,"
            f"zoompan="
            f"z='1+({final_zoom-1:.6f})*on/{max(frames-1,1)}':"
            f"x='iw/2-iw/zoom/2':"
            f"y='ih/2-ih/zoom/2':"
            f"d=1:s={scale_w}x{scale_h}:fps={fps},"
            f"scale={w}:{h}:flags=lanczos,"
            f"format=yuv420p"
        )

        args = ["-loop", "1", "-framerate", str(fps), "-i", str(source)]
    else:
        # Clone the final frame for the short transition handle; do not loop video.
        filt = (
            f"fps={fps},scale={w}:{h}:force_original_aspect_ratio=increase,"
            f"crop={w}:{h},setsar=1,"
            f"tpad=stop_mode=clone:stop_duration=1.5,format=yuv420p"
        )
        args = ["-i", str(source)]
    command = (
        [ffmpeg, "-hide_banner", "-loglevel", "error", "-y"]
        + args
        + ["-vf", filt, "-an", "-frames:v", str(frames), "-r", str(fps)]
        + encoding_options(codec)
        + [
            "-pix_fmt",
            "yuv420p",
            "-video_track_timescale",
            "90000",
            "-movflags",
            "+faststart",
            str(output),
        ]
    )
    run(command)


def crossfade_part(ffmpeg, clips, durations, output, fade, fps, codec, w, h):
    """Combine clips with actual video-to-video dissolves, not black fades."""
    if len(clips) == 1:
        shutil.copyfile(clips[0], output)
        return
    args = [ffmpeg, "-hide_banner", "-loglevel", "error", "-y"]
    for clip in clips:
        args += ["-i", str(clip)]
    chains = []
    current = "0:v"
    elapsed = durations[0]
    for i in range(1, len(clips)):
        dest = f"xf{i}"
        offset = max(0, elapsed - fade)
        chains.append(
            f"[{current}][{i}:v]xfade=transition=fade:duration={fade:.6f}:"
            f"offset={offset:.6f}[{dest}]"
        )
        elapsed += durations[i] - fade
        current = dest
    args += (
        [
            "-filter_complex",
            ";".join(chains),
            "-map",
            f"[{current}]",
            "-an",
            "-r",
            str(fps),
        ]
        + encoding_options(codec)
        + ["-pix_fmt", "yuv420p", "-video_track_timescale", "90000", str(output)]
    )
    run(args)


def concat_files(ffmpeg, clips, output):
    listing = output.parent / "render_segments.txt"
    listing.write_text(
        "".join(
            "file '" + str(p.resolve()).replace("\\", "/").replace("'", "'\\''") + "'\n"
            for p in clips
        ),
        encoding="utf-8",
    )
    run(
        [
            ffmpeg,
            "-hide_banner",
            "-loglevel",
            "error",
            "-y",
            "-f",
            "concat",
            "-safe",
            "0",
            "-i",
            str(listing),
            "-c",
            "copy",
            str(output),
        ]
    )


def render(project, preview=False, preview_scenes=5, part=None, full=False):
    ffmpeg, ffprobe = executable("ffmpeg"), executable("ffprobe")
    config = json.loads((HERE / "config.json").read_text(encoding="utf-8"))
    project_dir = Path(config["project_root"]) / project
    out = project_dir / config["folders"]["output"]
    timeline_path = out / "timeline.json"
    contents = json.loads(timeline_path.read_text(encoding="utf-8"))
    parts = contents["timeline"]
    if part is not None:
        parts = [p for p in parts if p["part"] == part]
        if not parts:
            raise ValueError(f"Part {part} is missing")
    if preview:
        parts = parts[:1]
    # For preview, do not render the full project.
    selected = []
    for p in parts:
        media = p["media"][:preview_scenes] if preview else p["media"]
        selected.append((p, media))
    if not selected or not any(media for _, media in selected):
        raise ValueError("No scenes were found")
    w, h = config["output"]["resolution"] if full else (1280, 720)
    fps = int(config["output"]["fps"])
    codec = encoder_for(ffmpeg, config["output"].get("video_codec", "h264_nvenc"))
    editing = config.get("editing", {})
    fade = float(editing.get("transition_duration", 0.5))
    fade = min(max(fade, 0.1), 1.0)
    zoom = max(1.01, float(editing.get("image_zoom", 1.08)))
    cache = out / "render_cache"
    cache.mkdir(parents=True, exist_ok=True)
    out.mkdir(parents=True, exist_ok=True)
    total_count = sum(len(m) for _, m in selected)
    print(
        f"Rendering {total_count} scenes at {w}x{h}, {fps} fps using {codec}.",
        flush=True,
    )
    rendered_parts = []
    total_duration = 0.0
    count = 0
    for p, media in selected:
        base = [float(x["duration"]) for x in media]
        # Add transition handles: crossfading overlaps 0.5s, so the merged
        # video's length still matches the narration timeline.
        handles = [
            min(fade, base[i + 1] / 3, base[i] / 3) for i in range(len(base) - 1)
        ]
        # A uniform xfade duration is needed; all our scenes are >= seconds long.
        local_fade = min(handles) if handles else 0.0
        durations = [
            d + (local_fade if i < len(base) - 1 else 0.0) for i, d in enumerate(base)
        ]
        clips = []
        for i, (item, duration) in enumerate(zip(media, durations)):
            count += 1
            key = cache_key(item, w, h, fps, codec, duration - base[i], zoom)
            clip = cache / f"scene_{key}.mp4"
            if not clip.exists() or clip.stat().st_size == 0:
                print(f"[{count}/{total_count}] {item['name']}", flush=True)
                create_segment(ffmpeg, item, clip, w, h, fps, codec, duration, zoom)
            else:
                print(f"[{count}/{total_count}] Cached: {item['name']}", flush=True)
            clips.append(clip)
        part_out = out / f"render_part_{p['part']}{'_preview' if preview else ''}.mp4"
        crossfade_part(ffmpeg, clips, durations, part_out, local_fade, fps, codec, w, h)
        rendered_parts.append(part_out)
        total_duration += sum(base)
    silent = out / "render_silent.mp4"
    concat_files(ffmpeg, rendered_parts, silent)

    audio_files = [Path(p["audio"]) for p, _ in selected]
    for a in audio_files:
        if not a.is_file():
            raise FileNotFoundError(a)
    audio_args = []
    for a in audio_files:
        audio_args.extend(["-i", str(a)])
    expressions = []
    for i in range(len(audio_files)):
        expressions.append(
            f"[{i+1}:a:0]aresample=48000,"
            f"aformat=sample_fmts=fltp:channel_layouts=stereo,"
            f"asetpts=PTS-STARTPTS[a{i}]"
        )
    expressions.append(
        "".join(f"[a{i}]" for i in range(len(audio_files)))
        + f"concat=n={len(audio_files)}:v=0:a=1[aout]"
    )
    name = (
        f"{project}_preview.mp4"
        if preview
        else (
            f"{project}_part_{part}.mp4" if part is not None else f"{project}_final.mp4"
        )
    )
    final = out / name
    cmd = (
        [ffmpeg, "-hide_banner", "-loglevel", "error", "-y", "-i", str(silent)]
        + audio_args
        + [
            "-filter_complex",
            ";".join(expressions),
            "-map",
            "0:v:0",
            "-map",
            "[aout]",
            "-c:v",
            "copy",
            "-c:a",
            "aac",
            "-b:a",
            "192k",
            "-t",
            f"{total_duration:.4f}",
            "-movflags",
            "+faststart",
            str(final),
        ]
    )
    print("Merging scenes and narration...", flush=True)
    run(cmd)
    print(f"Finished: {final}", flush=True)


def main():
    p = argparse.ArgumentParser()
    p.add_argument("project")
    p.add_argument("--preview", action="store_true")
    p.add_argument("--preview-scenes", type=int, default=5)
    p.add_argument("--part", type=int)
    p.add_argument("--full", action="store_true")
    a = p.parse_args()
    if a.preview and a.part is not None:
        p.error("Use either --preview or --part")
    try:
        render(a.project, a.preview, a.preview_scenes, a.part, a.full)
    except (OSError, RuntimeError, ValueError, subprocess.CalledProcessError) as e:
        print(f"ERROR: {e}", file=sys.stderr)
        sys.exit(1)


if __name__ == "__main__":
    main()
