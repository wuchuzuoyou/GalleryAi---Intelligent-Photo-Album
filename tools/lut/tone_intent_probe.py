#!/usr/bin/env python3
"""高低调意图指数基线探针(方案 §1.1 的前置取证)。

在动 `toneFit` / `intensityFit` 之前先回答一个可证伪的问题:
**方案给的那组阈值(0.30/0.72/0.045、0.62/0.68/0.08)在本仓库的基准集上
到底能不能被触发?** 若触发率为 0,说明阈值是拍脑袋的,改代码只会引入
不可观测的分支;若触发率 100%,说明判据过宽、把普通照片也判成"刻意暗调"。

复用 `replay_recommend.compute_color_stats`(与 ColorStatsCalculator.kt 同口径),
保证这里的数字和端上一致。

用法:
    python tools/lut/tone_intent_probe.py --images benchmark_set
"""

from __future__ import annotations

import argparse
import pathlib
import sys

import numpy as np

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))

from replay_recommend import compute_color_stats, load_image  # noqa: E402

ROOT = pathlib.Path(__file__).resolve().parents[2]
STAT_SIZE = 512


def clip(v: float, lo: float = 0.0, hi: float = 1.0) -> float:
    return max(lo, min(hi, v))


def tone_intent(s: dict) -> dict:
    """方案 §1.1 的三个派生量(逐字复刻公式,含触发条件)。"""
    p50, p95 = s["p50Lum"], s["p95Lum"]
    hi_anchor = clip((p95 - p50) / 0.45)

    low_key = 0.0
    if p50 < 0.30 and p95 > 0.72 and s["noiseProxy"] < 0.045:
        low_key = clip((0.32 - p50) / 0.18) * clip((p95 - 0.65) / 0.25)

    high_key = 0.0
    if p50 > 0.68 and s["clipHighlight"] < 0.08:
        high_key = clip((p50 - 0.62) / 0.20) * (1.0 - clip(s["clipHighlight"] / 0.12))

    return {"hiAnchor": hi_anchor, "lowKey": low_key, "highKey": high_key}


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--images", default="benchmark_set")
    ap.add_argument("--edge", type=int, default=STAT_SIZE,
                    help="统计最长边:512=基准集口径,1024=端上 scoringSource 口径")
    args = ap.parse_args()

    folder = ROOT / args.images
    files = sorted(p for p in folder.glob("*.jpg"))
    if not files:
        print(f"没有找到图片:{folder}")
        return 1

    print(f"# 高低调意图基线({len(files)} 张,统计边长 {STAT_SIZE})")
    print()
    print("| 图 | p05 | p50 | p95 | clipHi | clipLo | noise | C全局 | 肤色 | warmth "
          "| hiAnchor | lowKey | highKey |")
    print("|---|---|---|---|---|---|---|---|---|---|---|---|---|")

    lows, highs, anchors = [], [], []
    for f in files:
        arr, w, h = load_image(f, args.edge)
        s = compute_color_stats(arr.reshape(-1, 3), w, h)
        t = tone_intent(s)
        lows.append(t["lowKey"])
        highs.append(t["highKey"])
        anchors.append(t["hiAnchor"])
        print(
            f"| {f.stem} | {s['p05Lum']:.3f} | {s['p50Lum']:.3f} | {s['p95Lum']:.3f} "
            f"| {s['clipHighlight']:.3f} | {s['clipShadow']:.3f} | {s['noiseProxy']:.3f} "
            f"| {s['contrastGlobal']:.3f} | {s['skinRatio']:.3f} | {s['warmth']:+.4f} "
            f"| {t['hiAnchor']:.3f} | {t['lowKey']:.3f} | {t['highKey']:.3f} |"
        )

    la, ha = np.array(lows), np.array(highs)
    print()
    print("## 判读")
    print()
    print(f"- lowKey>0.5: {(la > 0.5).sum()}/{len(la)}; >0(触发): {(la > 0).sum()}/{len(la)}; max={la.max():.3f}")
    print(f"- highKey>0.5: {(ha > 0.5).sum()}/{len(ha)}; >0(触发): {(ha > 0).sum()}/{len(ha)}; max={ha.max():.3f}")
    print(f"- hiAnchor: p50={np.median(anchors):.3f} min={min(anchors):.3f} max={max(anchors):.3f}")
    print()
    print("阈值可触发且不泛滥 = 分支可被真机样本验证;两个都是 0 则公式需先按实测重定。")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
