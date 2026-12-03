#!/usr/bin/env python3
"""从 lut_registry.json 做探索性查询（开发期用）。"""

from __future__ import annotations

import json
import pathlib
import sys

import numpy as np


def load(path: str = "outputs/lut-analysis/lut_registry.json") -> dict:
    return json.loads(pathlib.Path(path).read_text(encoding="utf-8"))


def table(rows, cols, title):
    print(f"\n=== {title} ({len(rows)}) ===")
    for c in cols:
        print(f"{c:>18}", end="")
    print()
    for r in rows:
        p = r.get("profile", {})
        for c in cols:
            v = p.get(c, r.get(c, ""))
            if isinstance(v, float):
                print(f"{v:>18.4f}", end="")
            else:
                print(f"{str(v)[:18]:>18}", end="")
        print(f"  {r['rel']}")


def main() -> None:
    d = load()
    recs = [r for r in d["records"] if "profile" in r]
    print(f"总计 {d['count']}，画像 {len(recs)}")
    print("轴序校验：", d["axis_order_verdict"])
    print("输入域：", d["domain_stats"])
    print("轴序校验失败文件：", d["axis_check_failed"])

    std = [r for r in recs if r["domain"] == "STD"]
    ss = np.array([r["profile"]["shadow_slope"] for r in std])
    print(f"\nSTD 暗部斜率分布：min={ss.min():.3f} p1={np.percentile(ss,1):.3f} "
          f"p5={np.percentile(ss,5):.3f} p50={np.percentile(ss,50):.3f} "
          f"p95={np.percentile(ss,95):.3f} max={ss.max():.3f}")
    for r in std:
        if r["profile"]["shadow_slope"] < 0.45 or r["profile"]["shadow_slope"] > 1.3:
            print(f"  离群 {r['profile']['shadow_slope']:>6.3f}  {r['rel']}")

    table(sorted(std, key=lambda r: -r["profile"]["shadow_lift"])[:12],
          ["shadow_lift", "highlight_roll", "contrast_gain"],
          "STD 暗部抬升最强")
    table(sorted(std, key=lambda r: r["profile"]["highlight_roll"])[:12],
          ["highlight_roll", "mid_shift", "contrast_gain"],
          "STD 压高光最强")
    table(sorted(std, key=lambda r: -r["profile"]["sat_gain"])[:12],
          ["sat_gain", "mono_index", "skin_sat_gain"], "STD 增艳最强")
    table(sorted(std, key=lambda r: r["profile"]["sat_gain"])[:10],
          ["sat_gain", "mono_index", "hue_shift_max"], "STD 去饱和最强")
    table(sorted(recs, key=lambda r: r["profile"]["mono_index"])[:12],
          ["mono_index", "sat_gain", "contrast_gain"], "全库最接近单色")
    table(sorted(std, key=lambda r: -abs(r["profile"]["cast_green"]))[:12],
          ["cast_green", "warmth", "hue_shift_max"], "STD 绿/品红偏移最大")
    table(sorted(std, key=lambda r: -r["profile"]["skin_de"])[:12],
          ["skin_de", "skin_sat_gain", "hue_shift_max"], "STD 肤色改动最大")

    print("\n=== 非 STD 样本（用于确认判别式）===")
    for r in [x for x in recs if x["domain"] != "STD"][:8]:
        p = r["profile"]
        print(f"  {r['domain']:>6} slope={p['shadow_slope']:>7.4f} "
              f"mid={p['mid_shift']:>7.4f} mae={p['identity_mae']:>7.4f}  {r['rel']}")


if __name__ == "__main__":
    sys.exit(main())
