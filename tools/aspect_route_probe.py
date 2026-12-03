#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""§2.3 画幅动态提权的离线取证。

按 ComposeEngine.detectScene 的 Kotlin 口径**逐行复刻** 96px 场景统计,在
benchmark_set 上统计:
  1. 每张图的 symmetry / flatRatio / greenRatio / skyRatio 与题材判定;
  2. 动态路由相对静态 preset 到底多提权了哪些画幅(1:1 / 16:9);
  3. 提权会让候选池多长多少(优先画幅 4尺度x9锚点 vs 普通 3x5)。

**已知局限**:离线没有人脸检测,faceCount/maxFaceArea 一律 0,因此
PORTRAIT / STREET 永不触发(那两类在真机上会由 MLKit 判出)。这里只用于
回答"1:1 与 16:9 的提权在真实画面上到底触发几次",不用于替代真机验证。
"""
import argparse
import glob
import os
import sys

from PIL import Image

S = 96

# 与 ScenePresets.preferredAspects 对齐
BASELINE = {
    "GENERAL": {"4:3", "3:2"},
    "LANDSCAPE": {"3:2", "4:3", "16:9"},
    "ARCHITECTURE": {"2:3", "3:4", "1:1"},
    "STREET": {"3:2", "4:3", "2:3"},
    "MINIMAL": {"1:1", "4:3", "16:9"},
    "ANIMAL": {"3:2", "4:3", "2:3"},
    "FLOWER_MACRO": {"1:1", "4:3"},
    "PORTRAIT": {"3:4", "2:3", "9:16"},
}
SQUARE_SYMMETRY_THRESHOLD = 0.75
PRIORITY_CELLS = 4 * 9          # priorityScales x fullAnchors
BASE_CELLS = 3 * 5              # baseScales x basicAnchors


def scene_stats(path):
    im = Image.open(path).convert("RGB").resize((S, S), Image.BILINEAR)
    px = im.load()
    green = 0
    sky_cnt = 0
    sky_total = 0
    sym_diff = 0.0
    lum = [[0.0] * S for _ in range(S)]
    for y in range(S):
        for x in range(S):
            r, g, b = px[x, y]
            lum[y][x] = r * 0.299 + g * 0.587 + b * 0.114
            if g > r + 15 and g > b + 15 and g > 60:
                green += 1
            if y < S * 0.4:
                sky_total += 1
                if (r + g + b) / 3 > 170 and b >= r - 10:
                    sky_cnt += 1
    for y in range(S):
        for x in range(S):
            sym_diff += abs(lum[y][x] - lum[y][S - 1 - x])

    flat = 0
    flat_total = 0
    for y in range(1, S - 1):
        for x in range(1, S - 1):
            surround = (lum[y - 1][x] + lum[y + 1][x] + lum[y][x - 1] + lum[y][x + 1]) / 4.0
            flat_total += 1
            if abs(lum[y][x] - surround) < 6.0:
                flat += 1

    return {
        "greenRatio": green / (S * S),
        "skyRatio": sky_cnt / sky_total if sky_total else 0.0,
        "flatRatio": flat / max(flat_total, 1),
        "symmetry": min(max(1.0 - sym_diff / (S * S) / 60.0, 0.0), 1.0),
    }


def classify(st):
    # 人脸统计离线拿不到,恒为 0
    if st["greenRatio"] > 0.22 or st["skyRatio"] > 0.28:
        return "LANDSCAPE"
    if st["symmetry"] > 0.80:
        return "ARCHITECTURE"
    if st["flatRatio"] > 0.60:
        return "MINIMAL"
    return "GENERAL"


def route(scene, symmetry, horizon_found, landscape):
    out = set(BASELINE[scene])
    if symmetry >= SQUARE_SYMMETRY_THRESHOLD or scene == "MINIMAL":
        out.add("1:1")
    if landscape and (horizon_found or scene == "LANDSCAPE"):
        out.add("16:9")
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dir", default="benchmark_set")
    ap.add_argument(
        "--horizon", default="",
        help="逗号分隔的图片序号,视为检出地平线(离线无地平线检测,用来做上界估计)",
    )
    args = ap.parse_args()

    horizon_set = {int(x) for x in args.horizon.split(",") if x.strip().isdigit()}

    files = sorted(glob.glob(os.path.join(args.dir, "*.jpg")))
    if not files:
        print("no images in", args.dir)
        return 1

    rows = []
    add_square = add_wide = 0
    for i, f in enumerate(files):
        st = scene_stats(f)
        scene = classify(st)
        w, h = Image.open(f).size
        landscape = w > h
        base = BASELINE[scene]
        routed = route(scene, st["symmetry"], i in horizon_set, landscape)
        d1 = "1:1" in routed and "1:1" not in base
        d2 = "16:9" in routed and "16:9" not in base
        add_square += 1 if d1 else 0
        add_wide += 1 if d2 else 0
        rows.append((os.path.basename(f), f"{w}x{h}", scene, st, sorted(routed - base)))

    print(f"{'file':12} {'size':11} {'scene':12} {'sym':>5} {'flat':>5} {'green':>5} {'sky':>5}  promoted")
    for name, size, scene, st, extra in rows:
        print(
            f"{name:12} {size:11} {scene:12} "
            f"{st['symmetry']:5.2f} {st['flatRatio']:5.2f} {st['greenRatio']:5.2f} {st['skyRatio']:5.2f}  "
            f"{','.join(extra) if extra else '-'}"
        )

    n = len(rows)
    print()
    print(f"1:1 提权 {add_square}/{n}  16:9 提权 {add_wide}/{n}"
          f"  (horizon 序号集合={sorted(horizon_set) if horizon_set else '空,仅风光题材触发'})")
    # 候选池增量上界:每多一个优先画幅,+PRIORITY_CELLS-BASE_CELLS 个格点
    extra_cells = (add_square + add_wide) * (PRIORITY_CELLS - BASE_CELLS)
    print(f"候选池增量上界 +{extra_cells} 格点(未计主体框放不下的跳过)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
