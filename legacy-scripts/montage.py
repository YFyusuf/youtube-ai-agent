import json
import subprocess
import sys
from pathlib import Path
from itertools import cycle

BASE_DIR = Path(__file__).resolve().parent

with open(BASE_DIR / "config.json", "r", encoding="utf-8") as f:
    config = json.load(f)


def get_duration(file_path):
    result = subprocess.run(
        [
            "ffprobe",
            "-v",
            "error",
            "-show_entries",
            "format=duration",
            "-of",
            "default=noprint_wrappers=1:nokey=1",
            str(file_path),
        ],
        capture_output=True,
        text=True,
        check=True,
    )

    return float(result.stdout.strip())


def find_image(image_dir, number):
    prefix = f"{number:02d}_"

    matches = [p for p in image_dir.glob("*.png") if p.name.startswith(prefix)]

    if len(matches) != 1:
        raise ValueError(
            f"Gorsel eslesmesi hatali: {prefix} " f"({len(matches)} sonuc)"
        )

    return matches[0]


def find_video(video_dir, prefix):
    matches = [
        p for p in video_dir.glob("*.mp4") if p.name.lower().startswith(prefix.lower())
    ]

    if len(matches) != 1:
        raise ValueError(f"Video eslesmesi hatali: {prefix} " f"({len(matches)} sonuc)")

    return matches[0]


def create_part_timeline(images, videos, audio_duration, start_time):
    """
    Her ses bolumu icin goruntu zamanlamasi olusturur.

    - Fotograflar yaklasik 8 saniye gosterilir.
    - Flow videolari birer kez kullanilir.
    - Fotograflar gerektiginde tekrar kullanilir.
    - Toplam sure ses dosyasina esit olur.
    """

    media = []
    current_time = start_time

    remaining = audio_duration

    image_duration = min(8.0, float(config["editing"]["image_max_duration"]))

    # Flow videolarinin surelerini onceden hesapla
    video_queue = [
        {"file": str(v), "name": v.name, "duration": get_duration(v)} for v in videos
    ]

    total_video_duration = sum(v["duration"] for v in video_queue)

    if total_video_duration > audio_duration:
        raise ValueError("Flow videolarinin toplam suresi " "ses bolumunden uzun.")

    if not images:
        raise ValueError("Bolumde fotograf bulunamadi.")

    image_iterator = cycle(images)
    image_count = 0

    def add_media(media_type, file, name, duration):
        nonlocal current_time, remaining

        duration = min(duration, remaining)

        media.append(
            {
                "type": media_type,
                "file": str(file),
                "name": name,
                "start": round(current_time, 4),
                "duration": round(duration, 4),
            }
        )

        current_time += duration
        remaining -= duration

    while remaining > 0.0001:

        # Videolari 2 fotograf arayla yerlestir
        if video_queue and image_count >= 2:
            video = video_queue.pop(0)

            add_media("video", video["file"], video["name"], video["duration"])

            image_count = 0
            continue

        # Kalan Flow videolarina yer ayir
        reserved = sum(v["duration"] for v in video_queue)

        available_for_images = remaining - reserved

        if available_for_images <= 0.0001:
            if video_queue:
                video = video_queue.pop(0)

                add_media("video", video["file"], video["name"], video["duration"])
                continue

            break

        image = next(image_iterator)

        duration = min(image_duration, available_for_images)

        add_media("image", image, image.name, duration)

        image_count += 1

    return media


def create_timeline(project_name):

    project_dir = Path(config["project_root"]) / project_name

    if not project_dir.is_dir():
        raise FileNotFoundError(project_dir)

    folders = config["folders"]

    audio_dir = project_dir / folders["audio"]
    image_dir = project_dir / folders["images"]
    video_dir = project_dir / folders["videos"]
    output_dir = project_dir / folders["output"]

    output_dir.mkdir(parents=True, exist_ok=True)

    with open(project_dir / "scenes.json", "r", encoding="utf-8") as f:
        scene_config = json.load(f)

    timeline = []
    global_time = 0.0

    for scene in scene_config["scenes"]:

        part = scene["part"]

        audio_file = audio_dir / f"voice_{part}.wav"

        if not audio_file.exists():
            raise FileNotFoundError(audio_file)

        audio_duration = get_duration(audio_file)

        images = [find_image(image_dir, number) for number in scene["images"]]

        videos = [find_video(video_dir, prefix) for prefix in scene["videos"]]

        media = create_part_timeline(images, videos, audio_duration, global_time)

        timeline.append(
            {
                "part": part,
                "audio": str(audio_file),
                "start": round(global_time, 4),
                "duration": round(audio_duration, 4),
                "media": media,
            }
        )

        image_scenes = sum(1 for m in media if m["type"] == "image")

        video_scenes = sum(1 for m in media if m["type"] == "video")

        print(
            f"Part {part} | "
            f"Ses: {audio_duration:.1f} sn | "
            f"Fotograf sahnesi: {image_scenes} | "
            f"Flow videosu: {video_scenes}"
        )

        global_time += audio_duration

    output_file = output_dir / "timeline.json"

    with open(output_file, "w", encoding="utf-8") as f:
        json.dump(
            {
                "project": project_name,
                "total_duration": round(global_time, 4),
                "timeline": timeline,
            },
            f,
            indent=4,
            ensure_ascii=False,
        )

    print("\nZaman cizelgesi basariyla olusturuldu.")
    print(f"Toplam sure: {global_time / 60:.2f} dakika")
    print(f"Kaydedildi: {output_file}")


if __name__ == "__main__":

    if len(sys.argv) < 2:
        print("Kullanim: python montage.py mk_ultra")
        sys.exit(1)

    create_timeline(sys.argv[1])
