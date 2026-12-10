"""Leica L-Log -> Rec.709 LUT（.cube）-> GalleryAI 资产（ArriLut 格式，[b][g][r][c]）。

L-Log LUT 不随仓库分发；本地自备 .cube 后生成 assets/film/llog/<look>.bin。
文件名按 AnyCam `llog.find_lut` 的口径匹配：llog_<look>_65.cube / llog_<look>_33.cube / <look>.cube。

用法：python tools/llog/convert_luts.py --src <含 .cube 的目录> [--src <另一目录>] --out app/src/main/assets/film/llog
"""
from __future__ import annotations

import argparse
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "arri"))
from convert_luts import read_cube, write_bin  # noqa: E402

LOOKS = [
    "pure", "cine", "classic", "contemporary", "eternal", "brass", "teal", "chrome", "bleach", "blue",
    "formulaone", "stevemccurry", "gregwilliams", "silver", "selenium", "sepia",
]


def find(dirs: list[Path], look: str) -> Path | None:
    for d in dirs:
        for name in (f"llog_{look}_65", f"llog_{look}_33", look):
            for ext in (".CUBE", ".cube"):
                p = d / f"{name}{ext}"
                if p.is_file():
                    return p
    return None


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--src", action="append", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--dtype", choices=["float16", "float32"], default="float16")
    args = ap.parse_args()
    dirs = [Path(s) for s in args.src]
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    for look in LOOKS:
        src = find(dirs, look)
        if src is None:
            print(f"skip {look}: not found")
            continue
        n, data = read_cube(src)
        size = write_bin(out / f"{look}.bin", n, data, args.dtype)
        print(f"{look}.bin  {n}^3  {size / 1024:.0f} KB  <- {src.name}")


if __name__ == "__main__":
    main()
