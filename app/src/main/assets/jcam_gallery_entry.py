"""Select the upstream raster path for inputs without Bayer data."""

from pathlib import Path
import os
import sys
from types import SimpleNamespace

import engine
import mobile
from PIL import Image


path = Path(sys.argv[1])
if path.suffix.lower().lstrip(".") not in engine.RAW:
    mobile.first_look = lambda *_args: None
if os.environ.get("JTL_GALLERY_SRGB") == "1":
    engine.ImageCms = SimpleNamespace(
        ImageCmsProfile=lambda profile: profile,
        createProfile=lambda profile: profile,
        profileToProfile=lambda image, *_args, **_kwargs: image,
    )
if "JTL_GALLERY_ISO" in os.environ:
    mobile.eng.texture.source_iso = lambda _path: int(os.environ["JTL_GALLERY_ISO"])

original_save = Image.Image.save


def save_high_quality_jpeg(image, target, format=None, **options):
    if format == "JPEG" and options.get("quality") == 80:
        options.update(quality=100, subsampling=0)
    return original_save(image, target, format, **options)


Image.Image.save = save_high_quality_jpeg

try:
    mobile.worker(path)
except Exception as error:
    mobile.send("error", id=0, text=str(error))
    raise SystemExit(1) from error
