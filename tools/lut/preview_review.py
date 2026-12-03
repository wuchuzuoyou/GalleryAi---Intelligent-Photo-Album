#!/usr/bin/env python3
"""核验用：把 review 分级 + 被判对数域但有「基于标准」标注的 LUT 渲染到评测卡上。

目的：判别式是纯数值的，它必然有假阳性/假阴性。裁决只能靠看图——
对数域 LUT 的症状是「整体发灰、暗部塌成一片、高光顶死」，创意 look 不会。
看完这一张，review 档 9 个 + cine2 的去留就有了肉眼证据。

用法：
    python tools/lut/preview_review.py
"""

from __future__ import annotations

import json
import pathlib
import sys

import numpy as np
from PIL import Image, ImageDraw, ImageFont

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))

from cube_io import read_cube                                    # noqa: E402
from lut_reference import apply_with_strength                    # noqa: E402

LUT_ROOT = pathlib.Path("D:/百度网盘下载软件/胡子的松下Lut")
REG = pathlib.Path("outputs/lut-analysis/lut_registry.json")
CHART = pathlib.Path("outputs/lut-analysis/chart/lut_chart.png")
OUT = pathlib.Path("outputs/lut-analysis/preview/review-tier.png")

FONT_CANDIDATES = [r"C:\Windows\Fonts\msyh.ttc", r"C:\Windows\Fonts\simhei.ttf"]


def font(size: int):
    for p in FONT_CANDIDATES:
        if pathlib.Path(p).exists():
            try:
                return ImageFont.truetype(p, size)
            except OSError:
                continue
    return ImageFont.load_default()


def main() -> int:
    reg = json.loads(REG.read_text(encoding="utf-8"))
    recs = reg["records"]

    # ① review 档全部
    review = [r for r in recs if r.get("tier") == "review"]
    # ② 被三票判死、但所在目录带着「基于标准导入」说明文件的——判别式最可疑的受害者
    suspicious = [r for r in recs
                  if r.get("tier") == "excluded" and r.get("log_votes", 0) >= 3
                  and "cine2" in r["rel"]]
    items = review + suspicious

    src = Image.open(CHART).convert("RGB")
    w, h = src.size
    cell = 300
    scale = cell / min(w, h)
    src = src.resize((int(w * scale), int(h * scale)), Image.LANCZOS)
    base = np.asarray(src, dtype=np.float32) / 255.0
    cw, ch = src.size

    rows = [(None, "原图", "参照")] + [
        (r, r["name"], f"{r.get('log_votes','?')}票 hl={r['profile']['highlight_roll']:+.3f} "
                       f"mae={r['profile']['identity_mae']:.3f} mid={r['profile']['mid_shift']:+.3f}")
        for r in items
    ]

    label_h, pad, cols = 46, 10, 3
    nrows = (len(rows) + cols - 1) // cols
    W = cols * cw + (cols + 1) * pad
    H = nrows * (ch + label_h + pad) + pad
    canvas = Image.new("RGB", (W, H), (26, 26, 28))
    draw = ImageDraw.Draw(canvas)
    f1 = font(18)
    f2 = font(14)

    for i, (r, name, sub) in enumerate(rows):
        row, col = divmod(i, cols)
        x = pad + col * (cw + pad)
        y = pad + row * (ch + label_h + pad)
        if r is None:
            arr = base
            color = (150, 200, 255)
        else:
            lut = read_cube(LUT_ROOT / r["rel"])
            arr = apply_with_strength(lut, base, 1.0)
            color = (250, 200, 120)
        tile = Image.fromarray(np.clip(arr * 255 + 0.5, 0, 255).astype(np.uint8), "RGB")
        canvas.paste(tile, (x, y))
        draw.text((x + 4, y + ch + 4), name, fill=color, font=f1)
        draw.text((x + 4, y + ch + 24), sub, fill=(180, 180, 180), font=f2)

    OUT.parent.mkdir(parents=True, exist_ok=True)
    canvas.save(OUT)
    print(f"已写 {OUT}  {canvas.size[0]}x{canvas.size[1]}（{len(rows)} 格）")
    for r in items:
        print(f"  {r['rel']}  votes={r.get('log_votes')} tier={r['tier']}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
