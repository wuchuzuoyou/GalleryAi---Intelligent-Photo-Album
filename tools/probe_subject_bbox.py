#!/usr/bin/env python3
"""【已弃用,仅作选型留档】逐边裁剪方案的复算脚本。

最终实现用的是 `tools/probe_subject_box_algo.py` 的连通块累计质量方案
(`SubjectSegmenter.subjectBoxByMass`)。本脚本保留是因为它记录了第一版的
量化依据——也正是它暴露了方案缺陷:

  trim85 在**单块主导**的图上会把框无谓缩小(0.83→0.67、1.00→0.80),
  等于放宽"不许截主体"的 P1 铁律;且在均匀前景上会交替裁上下/左右,框往右下漂。

`trim_bbox` 与 Kotlin 侧已删除的 `trimBBoxToMass` 保持同一算法,供以后回看。

量化"主体框过大"到底有多严重,并验证"按质量裁剪 bbox"能不能治。

背景(vc171 真机日志):一张夜景街拍的候选池 raw=42 dedup=15,地平线候选 4 条只活下 1 条。
追下去发现同一个根因:u2netp 的 mask 是**散布**的(路面+建筑+横幅),
而 bbox 取的是**所有前景像素的外接框** —— 前景一散布到画面四角,bbox 就逼近全幅,
即使前景占比只有 30%。于是:
  - 大多数尺度装不下 bbox → 被跳过(149 条理论候选只剩 42)
  - 锚点被 bbox 夹紧 → 塌缩去重(42 → 15)
  - 地平线候选被"不许截主体"挡掉

本脚本用同一个 onnx 模型、同一套预处理(320² / ImageNet 归一 / min-max + 0.5 阈值)
在真图上复算,对比三种 bbox 口径:
  raw      = 全部前景像素的外接框(现状)
  trim80/90 = 从四边逐边裁掉前景质量,直到剩下的框含 80%/90% 前景质量
并统计"能装下 bbox 的 (画幅,尺度) 组合数"(即 appendCandidates 的通过率)。

用法: python tools/probe_subject_bbox.py [--dir benchmark_set]
"""
import argparse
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


def bbox(mask):
    ys, xs = np.nonzero(mask)
    if len(xs) == 0:
        return None
    return xs.min() / SIZE, ys.min() / SIZE, (xs.max() + 1) / SIZE, (ys.max() + 1) / SIZE


def trim_bbox(mask, keep):
    """从四边逐次裁掉**质量最少**的那条边,直到再裁就跌破 keep 前景质量。

    与 Kotlin `SubjectSegmenter.trimBBoxToMass` **逐行等价**(真机数与离线数必须同源):
      - 初始框 = 前景实际外接框(不是整幅图,否则 keep=1.0 会把空白当可裁质量);
      - 候选边顺序固定 上→下→左→右,严格小于才换边 → 同质量时选上边;
      - 某方向只剩一条边时该方向不可裁(否则裁出负尺寸框);
      - need 用 ceil(total*keep)。
    改这里必须同步改 Kotlin,否则真机日志与 CSV 对不上。
    """
    total = int(mask.sum())
    if total == 0:
        return None
    need = math.ceil(total * min(max(float(keep), 0.0), 1.0))
    # 逐行/逐列的前景计数;裁剪时同步扣减,保证只统计"当前框内"的质量
    row = mask.sum(axis=1).astype(np.int64)
    col = mask.sum(axis=0).astype(np.int64)
    top = 0
    while top < SIZE and row[top] == 0:
        top += 1
    if top >= SIZE:
        return None
    bottom = SIZE - 1
    while bottom > top and row[bottom] == 0:
        bottom -= 1
    left = 0
    while left < SIZE and col[left] == 0:
        left += 1
    right = SIZE - 1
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
            col[left:right + 1] -= mask[top, left:right + 1].astype(np.int64)
            row[top] = 0
            top += 1
        elif side == 1:
            col[left:right + 1] -= mask[bottom, left:right + 1].astype(np.int64)
            row[bottom] = 0
            bottom -= 1
        elif side == 2:
            row[top:bottom + 1] -= mask[top:bottom + 1, left].astype(np.int64)
            col[left] = 0
            left += 1
        else:
            row[top:bottom + 1] -= mask[top:bottom + 1, right].astype(np.int64)
            col[right] = 0
            right -= 1
    return left / SIZE, top / SIZE, (right + 1) / SIZE, (bottom + 1) / SIZE


def _selftest():
    """与 Kotlin `SubjectSegmenterTest` 用同一批合成 mask,断言两边结论一致。"""
    def mk(spec):
        m = np.zeros((SIZE, SIZE), dtype=bool)
        for (x0, y0, x1, y1) in spec:
            m[y0:y1 + 1, x0:x1 + 1] = True
        return m

    # 1) 空 mask → None
    assert trim_bbox(np.zeros((SIZE, SIZE), dtype=bool), 0.85) is None
    # 2) keep=1.0 → 原外接框(不裁),且不是整幅图
    m = mk([(100, 120, 199, 219)])
    b = trim_bbox(m, 1.0)
    assert abs(b[0] - 100 / SIZE) < 1e-6 and abs(b[1] - 120 / SIZE) < 1e-6
    assert abs(b[2] - 200 / SIZE) < 1e-6 and abs(b[3] - 220 / SIZE) < 1e-6, b
    # 3) 单行前景:左右仍可裁,上下不可裁 → 不能出负高度
    m = mk([(50, 160, 60, 160)])
    b = trim_bbox(m, 0.0)
    assert b[3] > b[1] and b[2] > b[0], b
    # 4) 主体 + 稀疏干扰:干扰被裁掉,主体留下
    m = mk([(20, 20, 25, 25), (140, 140, 179, 179)])
    b = trim_bbox(m, 0.85)
    assert b[0] >= 130 / SIZE and b[1] >= 130 / SIZE, b
    print("selftest ok")


def fits(box, img_aspect):
    """appendCandidates 的通过率:多少 (画幅,尺度) 组合能装下这个 bbox。"""
    bw = box[2] - box[0]
    bh = box[3] - box[1]
    ok = 0
    total = 0
    for ratio, _ in ASPECTS:
        if ratio >= img_aspect:
            maxW, maxH = 1.0, img_aspect / ratio
        else:
            maxH, maxW = 1.0, ratio / img_aspect
        for s in SCALES:
            total += 1
            if bw <= maxW * s + 1e-6 and bh <= maxH * s + 1e-6:
                ok += 1
    return ok, total


KEEPS = [0.80, 0.85, 0.90]   # 0.85 = Kotlin SubjectSegmenter.KEEP_MASS


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dir", default="benchmark_set")
    ap.add_argument("--csv", default="outputs/probe-subject-bbox-2026-11-07.csv")
    ap.add_argument("--selftest", action="store_true", help="只跑 trim_bbox 自检")
    a = ap.parse_args()
    if a.selftest:
        _selftest()
        return

    sess = ort.InferenceSession(str(MODEL), providers=["CPUExecutionProvider"])
    imgs = sorted((ROOT / a.dir).glob("*.jpg"))
    head = f"{'image':13} {'area':>5} | {'rawA':>5} {'fit':>4}"
    for k in KEEPS:
        head += f" | {'t%02dA' % round(k * 100):>5} {'fit':>4}"
    print(head)
    rows = []
    for p in imgs:
        im = Image.open(p)
        ia = im.width / im.height
        m = mask_of(sess, p)
        area = m.sum() / (SIZE * SIZE)
        raw = bbox(m)
        if raw is None:
            print(f"{p.name:13} 空 mask")
            continue
        trims = [trim_bbox(m, k) for k in KEEPS]
        if any(t is None for t in trims):
            print(f"{p.name:13} 空 mask")
            continue

        def boxarea(b):
            return (b[2] - b[0]) * (b[3] - b[1])

        fit_raw = fits(raw, ia)[0]
        line = f"{p.name:13} {area:5.2f} | {boxarea(raw):5.2f} {fit_raw:2d}/{fits(raw, ia)[1]}"
        rec = [p.name, area, boxarea(raw), fit_raw]
        for t in trims:
            line += f" | {boxarea(t):5.2f} {fits(t, ia)[0]:2d}/{fits(t, ia)[1]}"
            rec += [boxarea(t), fits(t, ia)[0]]
        rows.append(rec)
        print(line)

    if not rows:
        return
    arr = np.array([r[1:] for r in rows], dtype=float)
    full = len(ASPECTS) * len(SCALES)
    print(f"\n=== {len(rows)} 图统计 ===")
    print(f"{'metric':16} {'raw':>8} " + " ".join(f"{'t%02d' % round(k*100):>8}" for k in KEEPS))
    cols = {"areaRatio": 0, "boxArea": 1, "fitCount": 2, "bigBox(>0.8)": None, "shrinkVsRaw": None}
    for label, idx in cols.items():
        if label == "areaRatio":
            vals = [arr[:, 0].mean(), "", "", ""]
        elif label == "boxArea":
            vals = [arr[:, 1].mean()] + [arr[:, 2 + 2 * i].mean() for i in range(len(KEEPS))]
        elif label == "fitCount":
            vals = [arr[:, 2].mean()] + [arr[:, 3 + 2 * i].mean() for i in range(len(KEEPS))]
        elif label == "bigBox(>0.8)":
            vals = [int((arr[:, 1] > 0.8).sum())] + [
                int((arr[:, 2 + 2 * i] > 0.8).sum()) for i in range(len(KEEPS))]
        else:
            base = arr[:, 1]
            vals = ["", ] + [
                float(np.median(1 - arr[:, 2 + 2 * i] / np.maximum(base, 1e-6))) for i in range(len(KEEPS))]
        def fmt(v):
            return v if isinstance(v, str) else f"{v:.3f}"
        print(f"{label:16} {fmt(vals[0]):>8} " + " ".join(f"{fmt(v):>8}" for v in vals[1:]))
    print(f"\n候选通过率满格 = {full}")

    dest = ROOT / a.csv
    dest.parent.mkdir(parents=True, exist_ok=True)
    with dest.open("w", encoding="utf-8") as f:
        hdr = ["image", "area_ratio", "raw_box_area", "raw_fit"]
        for k in KEEPS:
            hdr += [f"t{round(k*100)}_box_area", f"t{round(k*100)}_fit"]
        f.write(",".join(hdr) + "\n")
        for r in rows:
            f.write(",".join([r[0]] + [f"{v:.4f}" for v in r[1:]]) + "\n")
    print("saved", dest)


if __name__ == "__main__":
    main()
