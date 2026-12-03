#!/usr/bin/env python3
"""选"主体框"的算法 —— 四种口径在 24 张基准图上的对比。

背景:u2netp 的显著图是**散布**的,取"全部前景像素的外接框"会被噪声撑到接近全幅
(前景 4% 的图,框能占 74%),于是候选池近乎全被"装不下主体"跳过、地平线候选被
"不许截主体"挡掉。

第一版尝试「逐边裁掉质量最少的边」,在满幅/横带主体上会暴露两个问题:
  1. 裁一条边会降低**对向**边的质量,导致上→左→上→左 交替裁,框往右下漂;
  2. "边质量少" ≠ "噪声"。横带主体的左右边质量也很少,按该判据裁会切主体。
所以改测「按连通块质量选主体」——噪声的特征是**碎片化**,不是"边薄"。

四种口径:
  raw       = 全部前景像素的外接框(现状)
  trim85    = 逐边裁到保留 85% 质量(第一版)
  top1      = 最大连通块的外接框
  blocks85  = 按块质量降序累计到 85%,取这些块的并集框(多主体保留、碎片丢弃)

指标:框面积、>0.8 的图数、能装下框的 (画幅,尺度) 组合数、框中心相对 raw 的偏移、
blocks85 是否覆盖最大块(切主体检查)。

用法: python tools/probe_subject_box_algo.py [--dir benchmark_set]
"""
import argparse
import collections
import math
import pathlib

import numpy as np
import onnxruntime as ort
from PIL import Image

ROOT = pathlib.Path(__file__).resolve().parents[1]
MODEL = ROOT / "feature/composition/src/main/assets/models/u2netp.onnx"
MEAN = np.array([0.485, 0.456, 0.406], dtype=np.float32)
STD = np.array([0.229, 0.224, 0.225], dtype=np.float32)
SIZE = 320
ASPECTS = [(4 / 3, "4:3"), (3 / 2, "3:2")]
SCALES = [1.0, 0.9, 0.8, 0.7]
KEEP = 0.85


def mask_of(sess, path):
    im = Image.open(path).convert("RGB").resize((SIZE, SIZE), Image.BILINEAR)
    a = np.asarray(im, dtype=np.float32) / 255.0
    a = (a - MEAN) / STD
    x = np.transpose(a, (2, 0, 1))[None, ...].astype(np.float32)
    out = sess.run(None, {sess.get_inputs()[0].name: x})[0]
    m = np.asarray(out).reshape(SIZE, SIZE)
    mn, mx = m.min(), m.max()
    m = (m - mn) / max(mx - mn, 1e-6)
    return m >= 0.5


def components(mask):
    """4 连通块标记,返回 [(mass, minX, minY, maxX, maxY)],按 mass 降序。

    与 Kotlin 侧 `subjectBoxByMass` 同口径(4 连通、行主序、升序邻居)。
    """
    h, w = mask.shape
    seen = np.zeros((h, w), dtype=bool)
    out = []
    ys, xs = np.nonzero(mask)
    for y0, x0 in zip(ys.tolist(), xs.tolist()):
        if seen[y0, x0]:
            continue
        q = collections.deque([(y0, x0)])
        seen[y0, x0] = True
        mass = 0
        mnx = mxx = x0
        mny = mxy = y0
        while q:
            y, x = q.popleft()
            mass += 1
            if x < mnx: mnx = x
            if x > mxx: mxx = x
            if y < mny: mny = y
            if y > mxy: mxy = y
            if y > 0 and mask[y - 1, x] and not seen[y - 1, x]:
                seen[y - 1, x] = True; q.append((y - 1, x))
            if y + 1 < h and mask[y + 1, x] and not seen[y + 1, x]:
                seen[y + 1, x] = True; q.append((y + 1, x))
            if x > 0 and mask[y, x - 1] and not seen[y, x - 1]:
                seen[y, x - 1] = True; q.append((y, x - 1))
            if x + 1 < w and mask[y, x + 1] and not seen[y, x + 1]:
                seen[y, x + 1] = True; q.append((y, x + 1))
        out.append((mass, mnx, mny, mxx, mxy))
    out.sort(key=lambda t: -t[0])
    return out


def bbox_raw(mask):
    ys, xs = np.nonzero(mask)
    if len(xs) == 0:
        return None
    return (int(xs.min()), int(ys.min()), int(xs.max()), int(ys.max()))


def bbox_top1(comps):
    m, x0, y0, x1, y1 = comps[0]
    return (x0, y0, x1, y1)


def bbox_blocks(comps, total, keep):
    need = math.ceil(total * keep)
    acc = 0
    x0, y0, x1, y1 = comps[0][1], comps[0][2], comps[0][3], comps[0][4]
    for mass, ax0, ay0, ax1, ay1 in comps:
        acc += mass
        x0, y0 = min(x0, ax0), min(y0, ay0)
        x1, y1 = max(x1, ax1), max(y1, ay1)
        if acc >= need:
            break
    return (x0, y0, x1, y1)


def trim85(mask, keep=KEEP):
    """第一版:逐边裁掉质量最少的边(与 Kotlin 现实现同算法)。"""
    total = int(mask.sum())
    if total == 0:
        return None
    need = math.ceil(total * keep)
    row = mask.sum(axis=1).astype(np.int64)
    col = mask.sum(axis=0).astype(np.int64)
    top, bottom, left, right = 0, SIZE - 1, 0, SIZE - 1
    while top < SIZE and row[top] == 0:
        top += 1
    if top >= SIZE:
        return None
    while bottom > top and row[bottom] == 0:
        bottom -= 1
    while left < SIZE and col[left] == 0:
        left += 1
    while right > left and col[right] == 0:
        right -= 1
    remain = total
    while remain > need:
        side, best = -1, 1 << 30
        if top < bottom and row[top] < best:
            best, side = int(row[top]), 0
        if top < bottom and row[bottom] < best:
            best, side = int(row[bottom]), 1
        if left < right and col[left] < best:
            best, side = int(col[left]), 2
        if left < right and col[right] < best:
            best, side = int(col[right]), 3
        if side < 0 or remain - best < need:
            break
        remain -= best
        if side == 0:
            col[left:right + 1] -= mask[top, left:right + 1].astype(np.int64); row[top] = 0; top += 1
        elif side == 1:
            col[left:right + 1] -= mask[bottom, left:right + 1].astype(np.int64); row[bottom] = 0; bottom -= 1
        elif side == 2:
            row[top:bottom + 1] -= mask[top:bottom + 1, left].astype(np.int64); col[left] = 0; left += 1
        else:
            row[top:bottom + 1] -= mask[top:bottom + 1, right].astype(np.int64); col[right] = 0; right -= 1
    return (left, top, right, bottom)


def norm(b):
    """像素框 → 归一化 (w, h, cx, cy, area)。"""
    w = (b[2] - b[0] + 1) / SIZE
    h = (b[3] - b[1] + 1) / SIZE
    cx = ((b[0] + b[2]) / 2 + 0.5) / SIZE
    cy = ((b[1] + b[3]) / 2 + 0.5) / SIZE
    return w, h, cx, cy, w * h


def fits(box, img_aspect):
    w, h, _, _, _ = norm(box)
    ok = 0
    for ratio, _ in ASPECTS:
        if ratio >= img_aspect:
            maxW, maxH = 1.0, img_aspect / ratio
        else:
            maxH, maxW = 1.0, ratio / img_aspect
        for s in SCALES:
            if w <= maxW * s + 1e-6 and h <= maxH * s + 1e-6:
                ok += 1
    return ok


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dir", default="benchmark_set")
    ap.add_argument("--csv", default="outputs/probe-subject-box-algo-2026-11-07.csv")
    a = ap.parse_args()

    sess = ort.InferenceSession(str(MODEL), providers=["CPUExecutionProvider"])
    imgs = sorted((ROOT / a.dir).glob("*.jpg"))
    names = ["raw", "trim85", "top1", "blocks85"]
    rows = []
    print(f"{'image':13} {'nBlk':>4} {'top1%':>6} | " +
          " | ".join(f"{n:>13}" for n in names))
    for p in imgs:
        im = Image.open(p)
        ia = im.width / im.height
        m = mask_of(sess, p)
        total = int(m.sum())
        if total == 0:
            print(f"{p.name:13} 空 mask")
            continue
        comps = components(m)
        raw = bbox_raw(m)
        boxes = {
            "raw": raw,
            "trim85": trim85(m),
            "top1": bbox_top1(comps),
            "blocks85": bbox_blocks(comps, total, KEEP),
        }
        top1_share = comps[0][0] / total
        cells = []
        rec = [p.name, len(comps), top1_share]
        for n in names:
            b = boxes[n]
            w, h, cx, cy, area = norm(b)
            f = fits(b, ia)
            cells.append(f"{area:5.2f} f{f:2d} dx{cx - norm(raw)[2]:+.2f}")
            rec += [area, f, cx - norm(raw)[2], cy - norm(raw)[3]]
        # 切主体检查:blocks85 是否覆盖最大块的完整范围
        t1 = comps[0]
        good = boxes["blocks85"]
        covers = (good[0] <= t1[1] and good[1] <= t1[2] and
                  good[2] >= t1[3] and good[3] >= t1[4])
        rec.append(1 if covers else 0)
        rows.append(rec)
        print(f"{p.name:13} {len(comps):4d} {top1_share:6.2f} | " + " | ".join(cells))

    if not rows:
        return
    # arr 列布局:[nBlk, top1_share] + 每口径 [area, fit, dx, dy] + [covers]
    arr = np.array([r[1:] for r in rows], dtype=float)
    BASE = 2
    print(f"\n=== {len(rows)} 图统计 ===")
    print(f"{'metric':18} " + " ".join(f"{n:>10}" for n in names))
    for li, label in enumerate(["框面积均值", "框面积中位", ">0.8 的图数", "fit 通过率(均值)"]):
        vals = []
        for ni in range(len(names)):
            base = BASE + ni * 4
            col = arr[:, base]
            if li == 0:
                vals.append(f"{col.mean():.3f}")
            elif li == 1:
                vals.append(f"{np.median(col):.3f}")
            elif li == 2:
                vals.append(f"{int((col > 0.8).sum())}/{len(arr)}")
            else:
                vals.append(f"{arr[:, base + 1].mean():.2f}")
        print(f"{label:18} " + " ".join(f"{v:>10}" for v in vals))
    for ni, n in enumerate(names):
        if n == "raw":
            continue
        dx = np.abs(arr[:, BASE + ni * 4 + 2])
        dy = np.abs(arr[:, BASE + ni * 4 + 3])
        print(f"中心偏移 {n:8} mean|x|={dx.mean():.3f} max|x|={dx.max():.3f} "
              f"mean|y|={dy.mean():.3f} max|y|={dy.max():.3f}")
    cover_col = arr[:, BASE + len(names) * 4]
    print(f"blocks85 覆盖最大块:{int(cover_col.sum())}/{len(arr)}")
    print(f"满格 fit = {len(ASPECTS) * len(SCALES)}")

    dest = ROOT / a.csv
    dest.parent.mkdir(parents=True, exist_ok=True)
    with dest.open("w", encoding="utf-8") as f:
        hdr = ["image", "n_blocks", "top1_share"]
        for n in names:
            hdr += [f"{n}_area", f"{n}_fit", f"{n}_dx", f"{n}_dy"]
        hdr.append("blocks85_covers_top1")
        f.write(",".join(hdr) + "\n")
        for r in rows:
            f.write(",".join([r[0]] + [f"{v:.4f}" for v in r[1:]]) + "\n")
    print("saved", dest)


if __name__ == "__main__":
    main()
