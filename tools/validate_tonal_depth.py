#!/usr/bin/env python3
"""离线复算两个新轴(纵深分层 / 影调层次),用真实照片看分布,而不是靠猜阈值。

为什么要有这个脚本:两轴的公式都是纯函数,但"阈值定在多少才不冤枉合格照片"
只能靠真图分布来定。Kotlin 侧跑不了(需要 Bitmap/真机),这里把同样的算式
按 Kotlin 的**同一口径**复算:灰度 = 0.299R+0.587G+0.114B、Sobel 幅值、
工作图缩放(min 边 > 384 时缩到 384)、上/中/下三带、16 档直方图。

用法: python tools/validate_tonal_depth.py [--dir benchmark_set] [--csv out.csv]
"""
import argparse
import pathlib

import numpy as np
from PIL import Image

ROOT = pathlib.Path(__file__).resolve().parents[1]


def gray_of(path):
    """与 CompositionRules.fillGrayscale 同口径的灰度图(0..255 float)。"""
    im = Image.open(path).convert("RGB")
    w, h = im.size
    # Kotlin 只缩 min 边到 384,短边 > 384 才缩
    if min(w, h) > 384:
        f = 384.0 / min(w, h)
        im = im.resize((max(2, int(w * f)), max(2, int(h * f))), Image.BILINEAR)
    a = np.asarray(im, dtype=np.float64)
    g = 0.299 * a[:, :, 0] + 0.587 * a[:, :, 1] + 0.114 * a[:, :, 2]
    return np.clip(g, 0, 255)


def sobel(g):
    """中心差分幅值(与 fillSobel 的 |dx|,|dy| 口径一致的近似)。"""
    dx = np.zeros_like(g)
    dy = np.zeros_like(g)
    dx[1:-1, 1:-1] = g[1:-1, 2:] - g[1:-1, :-2]
    dy[1:-1, 1:-1] = g[2:, 1:-1] - g[:-2, 1:-1]
    return np.hypot(dx, dy)


def score_depth(nc, mc, fc, nl, ml, fl, min_contrast=12.0):
    if not max(nc, mc, fc) >= min_contrast:
        return 0.5
    cp = (nc > mc) + (mc > fc) + (nc > fc)
    lp = (fl > ml) + (ml > nl) + (fl > nl)
    mono = 0.5 * (cp / 3.0) + 0.5 * (lp / 3.0)
    gap = np.clip((nc - fc) / (nc + fc + 1e-3) / 0.5, 0, 1)
    evidence = np.clip((max(nc, mc, fc) - min_contrast) / min_contrast, 0, 1)
    q = np.clip((0.6 * mono + 0.4 * gap) * (0.5 + 0.5 * evidence), 0, 1)
    return float(np.clip(0.5 + 0.5 * q, 0, 1))


def score_tonal(hist, total):
    if total <= 0:
        return 0.5
    cut = max(1, int(total * 0.01))
    p01 = next(i for i in range(16) if hist[: i + 1].sum() >= cut)
    p99 = next(i for i in range(15, -1, -1) if hist[i:].sum() >= cut)
    span = np.clip((p99 - p01) / 15.0, 0, 1)
    span_score = np.clip((span - 0.25) / 0.55, 0, 1)
    peak = hist.max() / total
    flat = np.clip((0.55 - peak) / 0.40, 0, 1)
    return float(np.clip(0.6 * span_score + 0.4 * flat, 0, 1))


def analyze(path):
    g = gray_of(path)
    h, w = g.shape
    e = sobel(g)
    # 与 Kotlin 一致:循环从 1 到 h-2 / w-2,三带按 y 切
    inner = e[1:-1, 1:-1]
    gg = g[1:-1, 1:-1]
    b1, b2 = h // 3, (h * 2) // 3
    # 注意:slice 的 y 索引与整图对应,内层循环少 1 行,带划分沿用整图 y
    def band(lo, hi):
        m = np.zeros_like(e, dtype=bool)
        m[lo:hi, 1:-1] = True
        m[0, :] = False
        m[-1, :] = False
        cnt = m.sum()
        if cnt == 0:
            return 0.0, 0.0
        return float(e[m].mean()), float(g[m].mean() / 255.0)

    fc, fl = band(0, b1)       # 上 = 远
    mc, ml = band(b1, b2)      # 中
    nc, nl = band(b2, h)       # 下 = 近
    hist, _ = np.histogram(gg, bins=16, range=(0, 256))
    depth = score_depth(nc, mc, fc, nl, ml, fl)
    tonal = score_tonal(hist, int(inner.size))
    return {
        "near_c": nc, "mid_c": mc, "far_c": fc,
        "near_l": nl, "mid_l": ml, "far_l": fl,
        "peak_bin": float(hist.max() / max(1, inner.size)),
        "span": int(np.nonzero(hist)[0].max() - np.nonzero(hist)[0].min()) / 15.0,
        "depth": depth, "tonal": tonal,
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dir", default="benchmark_set")
    ap.add_argument("--csv", default="outputs/validate-tonal-depth-2026-11-07.csv")
    a = ap.parse_args()
    imgs = sorted((ROOT / a.dir).glob("*.jpg"))
    rows = []
    print(f"{'image':14} {'depth':>6} {'tonal':>6} {'nearC':>6} {'farC':>6} "
          f"{'nearL':>6} {'farL':>6} {'peak':>5} {'span':>5}")
    for p in imgs:
        r = analyze(p)
        rows.append((p.name, r))
        print(f"{p.name:14} {r['depth']:6.3f} {r['tonal']:6.3f} {r['near_c']:6.1f} "
              f"{r['far_c']:6.1f} {r['near_l']:6.2f} {r['far_l']:6.2f} "
              f"{r['peak_bin']:5.2f} {r['span']:5.2f}")

    if rows:
        d = np.array([r["depth"] for _, r in rows])
        t = np.array([r["tonal"] for _, r in rows])
        print(f"\ndepth  min={d.min():.3f} p25={np.percentile(d,25):.3f} "
              f"median={np.median(d):.3f} p75={np.percentile(d,75):.3f} max={d.max():.3f}")
        print(f"tonal  min={t.min():.3f} p25={np.percentile(t,25):.3f} "
              f"median={np.median(t):.3f} p75={np.percentile(t,75):.3f} max={t.max():.3f}")
        print(f"tonal<=0.35 (会触发「发灰」点评):{int((t <= 0.35).sum())}/{len(t)}")
        print(f"depth>=0.72 (会触发「纵深」夸奖):{int((d >= 0.72).sum())}/{len(d)}")
        dest = ROOT / a.csv
        dest.parent.mkdir(parents=True, exist_ok=True)
        with dest.open("w", encoding="utf-8") as f:
            keys = ["depth", "tonal", "near_c", "mid_c", "far_c",
                    "near_l", "mid_l", "far_l", "peak_bin", "span"]
            f.write("image," + ",".join(keys) + "\n")
            for name, r in rows:
                f.write(name + "," + ",".join(f"{r[k]:.4f}" for k in keys) + "\n")
        print("saved", dest)


if __name__ == "__main__":
    main()
