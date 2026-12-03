#!/usr/bin/env python3
"""生成 LUT 评测卡：一张专门用来看 LUT 行为的合成场景图。

为什么需要它：仓库里的基准集全是 App 截图，不适合判断色彩；而 LUT 的好坏必须
看图。这张卡把"会被 LUT 影响出问题的东西"集中到一屏：

    上：天空渐变（看高光滚降、蓝色纯度）
    中：植被与肤色并列（看绿/橙的分离度，以及肤色是否被毁）
    下：日落暖带（看暖色是否溢出）+ 灰阶 21 级（看影调曲线）+ 饱和色阶（看溢出）
    角：中性灰卡 3 级（看白平衡是否被破坏）

用法：
    python tools/lut/make_chart.py -o outputs/lut-analysis/chart/lut_chart.png
"""

from __future__ import annotations

import argparse
import pathlib

import numpy as np
from PIL import Image, ImageDraw, ImageFont

W, H = 1200, 900
FONT_CANDIDATES = [r"C:\Windows\Fonts\msyh.ttc", r"C:\Windows\Fonts\simhei.ttf"]


def font(size: int):
    for p in FONT_CANDIDATES:
        if pathlib.Path(p).exists():
            try:
                return ImageFont.truetype(p, size)
            except OSError:
                continue
    return ImageFont.load_default()


def vgrad(top, bottom, h, w):
    """竖向渐变。top/bottom 为 0..1 的 RGB。"""
    t = np.linspace(0.0, 1.0, h, dtype=np.float32)[:, None, None]
    a = np.array(top, dtype=np.float32)[None, None, :]
    b = np.array(bottom, dtype=np.float32)[None, None, :]
    row = a + (b - a) * t
    return np.repeat(row, w, axis=1)


def hgrad(left, right, h, w):
    t = np.linspace(0.0, 1.0, w, dtype=np.float32)[None, :, None]
    a = np.array(left, dtype=np.float32)[None, None, :]
    b = np.array(right, dtype=np.float32)[None, None, :]
    return np.repeat(a + (b - a) * t, h, axis=0)


def build() -> Image.Image:
    img = np.zeros((H, W, 3), dtype=np.float32)

    horizon = 360
    # 天空：深蓝 → 近白
    img[:horizon] = vgrad((0.16, 0.36, 0.72), (0.80, 0.88, 0.96), horizon, W)
    # 地面：植被绿 → 深绿
    img[horizon:] = vgrad((0.35, 0.52, 0.22), (0.12, 0.22, 0.10), H - horizon, W)

    # 远处山脊：中性灰蓝（看中间调偏色）
    ridge = np.zeros((H, W), dtype=bool)
    for x in range(W):
        top = horizon - 70 * np.sin(x / 150.0) ** 2 - 20
        ridge[int(top):horizon, x] = True
    img[ridge] = np.array([0.42, 0.46, 0.52], dtype=np.float32)

    pil = Image.fromarray(np.clip(img * 255 + 0.5, 0, 255).astype(np.uint8), "RGB")
    d = ImageDraw.Draw(pil)
    f = font(16)

    # 肤色椭圆（三种深浅）：LUT 最容易毁掉的东西
    skins = [((0.92, 0.79, 0.71), "浅肤色"), ((0.78, 0.60, 0.49), "中肤色"),
             ((0.55, 0.38, 0.29), "深肤色")]
    for i, (c, label) in enumerate(skins):
        x = 70 + i * 150
        d.ellipse([x, 420, x + 120, 540], fill=tuple(int(v * 255) for v in c))
        d.text((x + 18, 546), label, fill=(255, 255, 255), font=f)

    # 日落暖带：看暖色溢出
    band = hgrad((0.95, 0.62, 0.28), (0.85, 0.40, 0.18), 90, W)
    pil.paste(Image.fromarray(np.clip(band * 255 + 0.5, 0, 255).astype(np.uint8), "RGB"),
              (0, 600))
    d.text((8, 604), "日落暖带", fill=(255, 255, 255), font=f)

    # 灰阶 21 级 + 饱和色阶
    for i in range(21):
        v = int(round(i / 20 * 255))
        x0 = 40 + i * 53
        d.rectangle([x0, 710, x0 + 49, 770], fill=(v, v, v), outline=(20, 20, 20))
    d.text((8, 712), "灰阶", fill=(255, 255, 255), font=f)

    hues = [((0.85, 0.15, 0.15), "R"), ((0.85, 0.85, 0.15), "Y"),
            ((0.15, 0.85, 0.15), "G"), ((0.15, 0.85, 0.85), "C"),
            ((0.15, 0.15, 0.85), "B"), ((0.85, 0.15, 0.85), "M")]
    for i, (c, label) in enumerate(hues):
        x0 = 40 + i * 96
        d.rectangle([x0, 790, x0 + 88, 860], fill=tuple(int(v * 255) for v in c))
        d.text((x0 + 36, 862), label, fill=(255, 255, 255), font=f)

    # 中性灰卡三级：白平衡被破坏会在这里立刻看出来
    for i, v in enumerate((0.18, 0.45, 0.90)):
        x0 = 640 + i * 100
        c = int(round(v * 255))
        d.rectangle([x0, 790, x0 + 92, 860], fill=(c, c, c), outline=(30, 30, 30))
    d.text((640, 862), "中性灰卡", fill=(255, 255, 255), font=f)

    return pil


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("-o", "--out", default="outputs/lut-analysis/chart/lut_chart.png")
    args = ap.parse_args()
    out = pathlib.Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    build().save(out)
    print(f"已写 {out}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
