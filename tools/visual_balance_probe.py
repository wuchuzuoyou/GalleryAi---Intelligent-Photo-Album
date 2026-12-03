#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""§2.4 视觉重量升级的离线取证:visualBalance 指纹变化量。

逐行复刻 CompositionRules 的 gray / sobel / fillVisualWeights /
scoreVisualBalance 口径,对比「旧口径(亮度+边缘)」与「新口径(+色度显著性)」
在全画幅上的 visualBalance 分值差。

用人脸引力核需要 MLKit 脸框,离线拿不到 —— 这里只量化色度权重这一半。
输出:
  - 每张图的 old / new / delta
  - delta 分布(p50 / p90 / max)
  - 零重叠校验:无高饱和暖色像素的图必须 delta == 0(新口径在退化情形下逐位一致)
"""
import argparse
import glob
import math
import os
import sys

from PIL import Image

EDGE = 384            # 与 Kotlin 评分源同档(短边上限 384)
CHROMA_GAIN = 0.45    # 方案 §2.4 的 0.45
HUE_PEAK_DEG = 30.0   # 暖色峰:橙/琥珀

# max(0, cos(H - 30°)) 的 360 项查表(与 Kotlin 侧同一张表)
COS_TABLE = [max(0.0, math.cos(math.radians(h - HUE_PEAK_DEG))) for h in range(360)]


def load_rgb(path):
    im = Image.open(path).convert("RGB")
    w, h = im.size
    f = EDGE / min(w, h)
    if f < 1.0:
        im = im.resize((max(2, int(w * f)), max(2, int(h * f))), Image.BILINEAR)
    return im


def gray_and_sobel(im):
    w, h = im.size
    px = [(r << 16) | (g << 8) | b for (r, g, b) in im.getdata()]
    gray = [int(0.299 * ((p >> 16) & 0xFF) + 0.587 * ((p >> 8) & 0xFF) + 0.114 * (p & 0xFF)) for p in px]
    edges = [0.0] * (w * h)
    for y in range(1, h - 1):
        for x in range(1, w - 1):
            gx = (-gray[(y - 1) * w + (x - 1)] + gray[(y - 1) * w + (x + 1)]
                  - 2 * gray[y * w + (x - 1)] + 2 * gray[y * w + (x + 1)]
                  - gray[(y + 1) * w + (x - 1)] + gray[(y + 1) * w + (x + 1)])
            gy = (-gray[(y - 1) * w + (x - 1)] - 2 * gray[(y - 1) * w + x] - gray[(y - 1) * w + (x + 1)]
                  + gray[(y + 1) * w + (x - 1)] + 2 * gray[(y + 1) * w + x] + gray[(y + 1) * w + (x + 1)])
            edges[y * w + x] = math.sqrt(float(gx * gx + gy * gy))
    return gray, edges, px


def hue_sat(r, g, b):
    mx = max(r, g, b)
    mn = min(r, g, b)
    if mx == 0:
        return None, 0.0
    s = (mx - mn) / mx
    if s <= 0.0:
        return None, 0.0
    d = mx - mn
    if mx == r:
        hh = ((g - b) / d) % 6.0
    elif mx == g:
        hh = (b - r) / d + 2.0
    else:
        hh = (r - g) / d + 4.0
    return int(hh * 60.0) % 360, s


def weights(gray, edges, px, w, h, use_chroma):
    n = w * h
    max_edge = 1.0
    for i in range(n):
        if edges[i] > max_edge:
            max_edge = edges[i]
    out = [0.0] * n
    boost_px = 0
    for i in range(n):
        base = 0.5 * (gray[i] / 255.0) + 0.5 * (edges[i] / max_edge)
        if use_chroma:
            r = (px[i] >> 16) & 0xFF
            g = (px[i] >> 8) & 0xFF
            b = px[i] & 0xFF
            hue, sat = hue_sat(r, g, b)
            if hue is not None and sat > 0.0:
                c = COS_TABLE[hue]
                if c > 0.0:
                    base *= 1.0 + CHROMA_GAIN * sat * c
                    boost_px += 1
        out[i] = base
    return out, boost_px, n


def visual_balance(wt, w, h):
    mid_x, mid_y = w // 2, h // 2
    tl = tr = bl = br = 0.0
    for y in range(h):
        row = y * w
        for x in range(w):
            v = wt[row + x]
            if x < mid_x and y < mid_y:
                tl += v
            elif x >= mid_x and y < mid_y:
                tr += v
            elif x < mid_x and y >= mid_y:
                bl += v
            else:
                br += v
    total = tl + tr + bl + br + 1e-6
    h_bal = 1.0 - abs(tl + bl - tr - br) / total
    v_bal = 1.0 - abs(tl + tr - bl - br) / total
    return min(max((h_bal + v_bal) / 2.0, 0.0), 1.0)


FACE_GRAVITY = 0.45   # 与 CompositionRules.FACE_GRAVITY 一致


def apply_face_kernel(wt, w, h, cx_n, cy_n, size_n):
    """抛物线人脸引力核(与 Kotlin 同口径):中心满额、椭圆边界归零。"""
    cx, cy = cx_n * w, cy_n * h
    hw = max(size_n * w * 0.5, 0.5)
    hh = max(size_n * h * 0.5, 0.5)
    x0 = max(int(cx - hw), 0)
    x1 = min(int(cx + hw), w - 1)
    y0 = max(int(cy - hh), 0)
    y1 = min(int(cy + hh), h - 1)
    for y in range(y0, y1 + 1):
        ny = (y + 0.5 - cy) / hh
        ny2 = ny * ny
        if ny2 >= 1.0:
            continue
        row = y * w
        for x in range(x0, x1 + 1):
            nx = (x + 0.5 - cx) / hw
            d2 = nx * nx + ny2
            if d2 >= 1.0:
                continue
            wt[row + x] += FACE_GRAVITY * (1.0 - d2)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dir", default="benchmark_set")
    ap.add_argument("--limit", type=int, default=0)
    ap.add_argument(
        "--face-sweep", action="store_true",
        help="额外跑一遍人脸引力核敏感度:脸面积 2%%/5%%/10%%(居中和左上各一组)",
    )
    args = ap.parse_args()

    files = sorted(glob.glob(os.path.join(args.dir, "*.jpg")))
    if args.limit:
        files = files[: args.limit]
    if not files:
        print("no images")
        return 1

    rows = []
    for f in files:
        im = load_rgb(f)
        w, h = im.size
        gray, edges, px = gray_and_sobel(im)
        old, _, n = weights(gray, edges, px, w, h, False)
        new, boosted, _ = weights(gray, edges, px, w, h, True)
        vb_old = visual_balance(old, w, h)
        vb_new = visual_balance(new, w, h)
        rows.append((os.path.basename(f), f"{w}x{h}", boosted / n, vb_old, vb_new, vb_new - vb_old))

    print(f"{'file':12} {'size':10} {'warm%':>7} {'vb_old':>7} {'vb_new':>7} {'delta':>8}")
    for name, size, frac, a, b, d in rows:
        print(f"{name:12} {size:10} {frac*100:6.2f}% {a:7.4f} {b:7.4f} {d:+8.4f}")

    deltas = sorted(abs(r[5]) for r in rows)
    n = len(deltas)
    p50 = deltas[n // 2]
    p90 = deltas[min(n - 1, int(n * 0.9))]
    print()
    print(f"|delta| p50={p50:.4f} p90={p90:.4f} max={deltas[-1]:.4f}  (n={n})")
    zero = [r[0] for r in rows if r[2] == 0.0]
    print(f"无暖色高饱和像素(必须 delta==0)的图 {len(zero)} 张: {','.join(zero) if zero else '-'}")
    bad = [r[0] for r in rows if r[2] == 0.0 and abs(r[5]) > 1e-6]
    print("违反逐位一致:", bad if bad else "无")

    if args.face_sweep:
        print()
        print("人脸引力核敏感度(不含色度项,只看核本身的杠杆):")
        print(f"{'file':12} {'face':>8} {'pos':>8} {'vb_base':>8} {'vb_face':>8} {'delta':>8}")
        for f in files[:6]:
            im = load_rgb(f)
            w, h = im.size
            gray, edges, px = gray_and_sobel(im)
            wt, _, _ = weights(gray, edges, px, w, h, False)
            vb_base = visual_balance(wt, w, h)
            for frac in (0.02, 0.05, 0.10):
                size = math.sqrt(frac)          # 归一化边长(面积 = size^2)
                for cx_n, cy_n, tag in ((0.5, 0.5, "center"), (0.30, 0.30, "topleft")):
                    wt2 = list(wt)
                    apply_face_kernel(wt2, w, h, cx_n, cy_n, size)
                    vb = visual_balance(wt2, w, h)
                    print(f"{os.path.basename(f):12} {frac*100:7.0f}% {tag:>8} "
                          f"{vb_base:8.4f} {vb:8.4f} {vb - vb_base:+8.4f}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
