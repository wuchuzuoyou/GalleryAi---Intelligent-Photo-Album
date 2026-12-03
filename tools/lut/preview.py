#!/usr/bin/env python3
"""把短名单 LUT 套到真实照片上，出联络表（contact sheet）。

这是唯一能验证"选得对不对"的手段：画像数值只保证量级合理，风格好坏必须看图。

用法：
    python tools/lut/preview.py                    # 用 lut_library.json + 基准集前 3 张
    python tools/lut/preview.py --imgs 4 --strength 0.8
    python tools/lut/preview.py --ladder warm_portrait   # 出强度阶梯图
"""

from __future__ import annotations

import argparse
import json
import pathlib
import sys

import numpy as np
from PIL import Image, ImageDraw, ImageFont

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))

from cube_io import read_cube                                  # noqa: E402
from lut_reference import apply_with_strength                  # noqa: E402

LUT_ROOT = pathlib.Path("D:/百度网盘下载软件/胡子的松下Lut")
LIB = pathlib.Path("outputs/lut-analysis/lut_library.json")
BENCH = pathlib.Path("benchmark_set")
OUT = pathlib.Path("outputs/lut-analysis/preview")

FONT_CANDIDATES = [
    r"C:\Windows\Fonts\msyh.ttc",
    r"C:\Windows\Fonts\msyhbd.ttc",
    r"C:\Windows\Fonts\simhei.ttf",
]


def load_font(size: int):
    for p in FONT_CANDIDATES:
        if pathlib.Path(p).exists():
            try:
                return ImageFont.truetype(p, size)
            except OSError:
                continue
    return ImageFont.load_default()


def to_np(img: Image.Image) -> np.ndarray:
    return np.asarray(img.convert("RGB"), dtype=np.float32) / 255.0


def to_img(arr: np.ndarray) -> Image.Image:
    return Image.fromarray(np.clip(arr * 255.0 + 0.5, 0, 255).astype(np.uint8), "RGB")


def sheet(photo: pathlib.Path, luts: list[dict], cell: int, strength: float,
          cols: int = 4) -> Image.Image:
    src = Image.open(photo).convert("RGB")
    w, h = src.size
    scale = cell / min(w, h)
    src = src.resize((max(1, int(w * scale)), max(1, int(h * scale))), Image.LANCZOS)
    cw, ch = src.size
    base = to_np(src)

    items = [("原图", base)]
    for it in luts:
        lut = read_cube(LUT_ROOT / it["source"])
        items.append((it["displayName"], apply_with_strength(lut, base, strength)))

    label_h = 30
    pad = 10
    rows = (len(items) + cols - 1) // cols
    W = cols * cw + (cols + 1) * pad
    H = rows * (ch + label_h) + (rows + 1) * pad
    canvas = Image.new("RGB", (W, H), (26, 26, 28))
    draw = ImageDraw.Draw(canvas)
    f = load_font(19)

    for i, (name, arr) in enumerate(items):
        r, c = divmod(i, cols)
        x = pad + c * (cw + pad)
        y = pad + r * (ch + label_h + pad)
        canvas.paste(to_img(arr), (x, y))
        color = (150, 200, 255) if i == 0 else (235, 235, 235)
        draw.text((x + 4, y + ch + 5), f"{name}" + ("" if i == 0 else f"  ({strength:.0%})"),
                  fill=color, font=f)
    return canvas


def ladder(photo: pathlib.Path, lut: dict, cell: int, steps: list[float]) -> Image.Image:
    src = Image.open(photo).convert("RGB")
    w, h = src.size
    scale = cell / min(w, h)
    src = src.resize((max(1, int(w * scale)), max(1, int(h * scale))), Image.LANCZOS)
    cw, ch = src.size
    base = to_np(src)
    cube = read_cube(LUT_ROOT / lut["source"])

    items = [("原图", base)] + [(f"{lut['displayName']} {t:.0%}", apply_with_strength(cube, base, t))
                                for t in steps]
    label_h, pad = 30, 10
    W = len(items) * cw + (len(items) + 1) * pad
    H = ch + label_h + 2 * pad
    canvas = Image.new("RGB", (W, H), (26, 26, 28))
    draw = ImageDraw.Draw(canvas)
    f = load_font(19)
    for i, (name, arr) in enumerate(items):
        x = pad + i * (cw + pad)
        canvas.paste(to_img(arr), (x, pad))
        draw.text((x + 4, pad + ch + 5), name, fill=(235, 235, 235), font=f)
    return canvas


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--imgs", type=int, default=3)
    ap.add_argument("--cell", type=int, default=320)
    ap.add_argument("--strength", type=float, default=1.0)
    ap.add_argument("--ladder")
    ap.add_argument("--ladder-photo", type=int, default=0)
    ap.add_argument("--chart", action="store_true", help="用评测卡代替基准集照片")
    args = ap.parse_args()

    OUT.mkdir(parents=True, exist_ok=True)
    lib = json.loads(LIB.read_text(encoding="utf-8"))["luts"]
    if args.chart:
        photos = [pathlib.Path("outputs/lut-analysis/chart/lut_chart.png")]
    else:
        photos = sorted(BENCH.glob("*.jpg"))

    if args.ladder:
        lut = next((x for x in lib if x["id"] == args.ladder), None)
        if lut is None:
            print(f"库里没有 {args.ladder}"); return 1
        img = ladder(photos[args.ladder_photo], lut, args.cell, [0.0, 0.25, 0.5, 0.75, 1.0])
        p = OUT / f"ladder-{args.ladder}.png"
        img.save(p)
        print(f"已写 {p}")
        return 0

    for i, photo in enumerate(photos[:args.imgs]):
        img = sheet(photo, lib, args.cell, args.strength)
        p = OUT / f"sheet-{photo.stem}.png"
        img.save(p)
        print(f"已写 {p}  {img.size[0]}x{img.size[1]}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
