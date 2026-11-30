"""File ownership and cache checks run on the host that writes the media."""
# Dosya adı: {prefix}-{index:02d}.{uzantı} (ör. part-01.wav); çakışmada _{uuid} eklenir.
import os
import re
import tempfile
from contextlib import contextmanager
from pathlib import Path
from uuid import uuid4


def cached_media(directory, candidate, prefix, index, extensions):
    if not candidate:
        return None
    path = Path(candidate)
    pattern = rf"{prefix}-{index:02d}(?:_[0-9a-f]{{32}})?"
    try:
        if (re.fullmatch(pattern, path.stem)
                and path.suffix[1:] in extensions
                and path.resolve().parent == Path(directory).resolve()
                and path.is_file() and path.stat().st_size > 0):
            return candidate
    except (OSError, ValueError, RuntimeError):
        pass
    return None


@contextmanager
def new_media_file(directory, prefix, index, extension):
    os.makedirs(directory, exist_ok=True)
    path = Path(directory) / f"{prefix}-{index:02d}.{extension}"
    while True:
        try:
            path.touch(exist_ok=False)
            break
        except FileExistsError:
            path = path.with_name(f"{prefix}-{index:02d}_{uuid4().hex}.{extension}")
    # Only publish complete output. A process crash can leave an empty reservation,
    # which cached_media rejects even when an old database row names the same file.
    temporary = None
    try:
        with tempfile.NamedTemporaryFile(dir=directory, suffix=f".{extension}", delete=False) as staging:
            temporary = Path(staging.name)
        yield str(temporary), str(path)
        if not temporary.stat().st_size:
            raise OSError("Medya dosyası boş.")
        os.replace(temporary, path)
    except BaseException:
        path.unlink(missing_ok=True)
        raise
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)
