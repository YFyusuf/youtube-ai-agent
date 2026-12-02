"""Ses yüksekliği ölçümü ve dengeleme kazancı (kurgu karışımı için).

Kütüphanedeki sesler çok farklı seviyelerde gelir (ör. bir darbe -5 LUFS, bir fısıltı -45 LUFS).
Karışımdan önce her ses aynı referans yüksekliğe (REFERENCE) çekilir; sonra türüne göre
(anlatım, müzik, geçiş sesi, vurgu) sabit dB farkıyla karışır. Böylece hangi dosya gelirse gelsin
vurgu duyulur ama anlatımı ezmez.

Ölçüm: ffmpeg loudnorm (EBU R128) -> entegre yükseklik (LUFS) + gerçek tepe (dBTP).
Ölçümler dosya yolu + boyut + değişiklik zamanıyla önbelleğe yazılır (her render'da yeniden ölçülmez).
"""
from __future__ import annotations

import json
import re
import shutil
import subprocess
from pathlib import Path

REFERENCE = -20.0       # her ses karışımdan önce bu yüksekliğe çekilir (LUFS)
CEILING = -3.0          # dengeleme kazancı tepeyi bunun üstüne çıkaramaz (dBTP); fısıltı yükseltilirken patlamasın


def measure(path: Path) -> tuple[float | None, float | None]:
    """(entegre yükseklik LUFS, gerçek tepe dBTP). Sessiz dosyada None döner."""
    integrated, peak = _measure(path, loops=0)
    if integrated is None:
        # ~1 sn'den kısa sesler (ör. 1,5 sn'lik cızırtı) tek geçişte ölçülemiyor: dosya art arda
        # çalınıp ölçülür; tekrar eden sesin yüksekliği aynıdır
        integrated, peak = _measure(path, loops=5)
    return integrated, peak


def _measure(path: Path, loops: int) -> tuple[float | None, float | None]:
    ffmpeg = shutil.which("ffmpeg")
    if not ffmpeg:
        return None, None
    proc = subprocess.run([ffmpeg, "-hide_banner", "-nostats", "-stream_loop", str(loops), "-i", str(path),
                           "-af", "loudnorm=print_format=json", "-f", "null", "-"],
                          capture_output=True, text=True, encoding="utf-8", errors="replace")
    found = re.search(r"\{[^{}]*\"input_i\"[^{}]*\}", proc.stderr or "")
    if not found:
        return None, None
    data = json.loads(found.group(0))

    def number(key: str) -> float | None:
        try:
            value = float(data.get(key))
        except (TypeError, ValueError):
            return None
        return value if value > -70 else None     # -inf / mutlak sessizlik: ölçülemez

    return number("input_i"), number("input_tp")


def gain_db(integrated: float | None, true_peak: float | None,
            target: float = REFERENCE, ceiling: float = CEILING) -> float:
    """Sesi hedef yüksekliğe çeken kazanç. Yükseltirken tepe ceiling'i aşacaksa o kadar sınırlanır
    (kısmak hiçbir zaman zorunlu değil: hedeften alçak ama tepesi yüksek ses olduğu gibi kalır).
    Ölçülemeyen ses olduğu gibi kalır (0 dB)."""
    if integrated is None:
        return 0.0
    gain = target - integrated
    if gain > 0 and true_peak is not None:
        gain = min(gain, max(ceiling - true_peak, 0.0))
    return round(gain, 2)


class Cache:
    """Ölçüm önbelleği (JSON). Anahtar: tam yol + boyut + değişiklik zamanı."""

    def __init__(self, file: Path | None):
        self.file = file
        self.data: dict = {}
        if file and file.is_file():
            try:
                self.data = json.loads(file.read_text(encoding="utf-8"))
            except (ValueError, OSError):
                self.data = {}

    def gain(self, path: Path, target: float = REFERENCE) -> float:
        st = path.stat()
        key = f"{path.resolve()}|{st.st_size}|{st.st_mtime_ns}"
        if key not in self.data:
            self.data[key] = list(measure(path))
            if self.file:
                self.file.parent.mkdir(parents=True, exist_ok=True)
                self.file.write_text(json.dumps(self.data, indent=1), encoding="utf-8")
        integrated, peak = self.data[key]
        return gain_db(integrated, peak, target)
