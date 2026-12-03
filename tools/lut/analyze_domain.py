#!/usr/bin/env python3
"""确定输入域判别式：找出暗部斜率的真实分布与阈值。"""

from __future__ import annotations

import json
import pathlib

import numpy as np

REG = "outputs/lut-analysis/lut_registry.json"


def main() -> None:
    d = json.loads(pathlib.Path(REG).read_text(encoding="utf-8"))
    recs = [r for r in d["records"] if "profile" in r]

    print("=== 全库暗部斜率直方图（0.05 一档）===")
    ss = np.array([r["profile"]["shadow_slope"] for r in recs])
    bins = np.arange(0.0, 2.3, 0.1)
    hist, edges = np.histogram(np.clip(ss, 0, 2.2), bins=bins)
    for h, e in zip(hist, edges):
        bar = "#" * int(h)
        print(f"  {e:4.2f} {h:>3} {bar}")

    print("\n=== 低斜率（<0.45）的文件，按标注分组 ===")
    low = [r for r in recs if r["profile"]["shadow_slope"] < 0.45]
    for dom in ("VLOG", "SLOG3", "STD"):
        sub = [r for r in low if r["domain"] == dom]
        print(f"\n-- {dom}  {len(sub)} 个 --")
        for r in sorted(sub, key=lambda x: x["profile"]["shadow_slope"]):
            p = r["profile"]
            print(f"  slope={p['shadow_slope']:>6.3f} mid={p['mid_shift']:>+7.4f} "
                  f"hl={p['highlight_roll']:>+7.4f} bk={p['black_delta']:>6.4f} "
                  f"mae={p['identity_mae']:>6.4f} mono={p['mono_index']:>5.3f}  {r['rel']}")

    print("\n=== 各域多指标中位数对比 ===")
    keys = ["shadow_slope", "black_delta", "mid_shift", "highlight_roll",
            "identity_mae", "contrast_gain", "mono_index"]
    print(f"{'metric':>16} | {'VLOG':>9} {'SLOG3':>9} {'STD':>9}")
    for k in keys:
        row = []
        for dom in ("VLOG", "SLOG3", "STD"):
            v = [r["profile"][k] for r in recs if r["domain"] == dom]
            row.append(np.median(v) if v else float("nan"))
        print(f"{k:>16} | {row[0]:>9.4f} {row[1]:>9.4f} {row[2]:>9.4f}")

    print("\n=== 疑似混入 STD 的对数域文件（斜率<0.35 且非黑白）===")
    for r in sorted([x for x in recs if x["domain"] == "STD"
                     and x["profile"]["shadow_slope"] < 0.35
                     and x["profile"]["mono_index"] > 0.3],
                    key=lambda x: x["profile"]["shadow_slope"]):
        p = r["profile"]
        print(f"  slope={p['shadow_slope']:>6.3f} mid={p['mid_shift']:>+7.4f} "
              f"mae={p['identity_mae']:>6.4f}  {r['rel']}")


if __name__ == "__main__":
    main()
