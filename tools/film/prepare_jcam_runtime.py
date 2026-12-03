"""Stage the verified JCam 0.14.0 Android renderer for arm64 GalleryAI builds."""

import argparse
import hashlib
from pathlib import Path
from shutil import copyfileobj
from zipfile import ZipFile

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("apk", type=Path)
args = parser.parse_args()
expected = "97be1c364fbbf7157ceb22a37afa22ced65e95f09904c6ecaee42200a9af846c"
with args.apk.open("rb") as source:
    if hashlib.file_digest(source, "sha256").hexdigest() != expected:
        raise ValueError("APK does not match the pinned JCam 0.14.0-beta release")

root = Path(__file__).resolve().parents[2] / "local-jcam-runtime"
assets = root / "assets"
native = root / "jniLibs" / "arm64-v8a"
assets.mkdir(parents=True, exist_ok=True)
native.mkdir(parents=True, exist_ok=True)
excluded = {"libprism.so", "libprism_hdr.so", "libc++_shared.so"}
old_name, new_name = b"libonnxruntime.so\0", b"libjcamortcore.so\0"
assert len(old_name) == len(new_name)

with ZipFile(args.apk) as package:
    with package.open("assets/jtl-runtime.zip") as source, (assets / "jtl-runtime.zip").open("wb") as output:
        copyfileobj(source, output)
    for entry in package.infolist():
        if entry.is_dir() or not entry.filename.startswith("lib/arm64-v8a/"):
            continue
        name = Path(entry.filename).name
        if name in excluded:
            continue
        source = package.read(entry)
        if name in {"libonnxruntime.so", "libjtlort.so", "libjtlbayer.so", "libjtlrunner.so"}:
            if source.count(old_name) != 1:
                raise ValueError(f"Unexpected ELF string table for {name}")
            source = source.replace(old_name, new_name)
            if name == "libonnxruntime.so":
                name = "libjcamortcore.so"
        (native / name).write_bytes(source)
