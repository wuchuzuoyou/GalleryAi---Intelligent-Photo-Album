#!/usr/bin/env python3
"""生成 Kotlin 单测对拍夹具：DcpRenderer ↔ dcp_reference.py。

用法：
    python gen_fixtures.py
产物：
    app/src/test/resources/dcp_fixture.tsv（无第三方 JSON 依赖，单测直接按行解析）

设计：
  - 颜色取 6×6×6 立方体（含暗部/高光端点）+ 中性灰阶 + 常见肤色/天空/植被色。
  - 三组参数覆盖强度混合与双光源插值：strength=1/1、strength=0.6/1、strength=1/0。
  - 期望值按 8bit 量化（渲染器输出就是 8bit），Kotlin 端容差 ±1/255。
"""

import json
import os
import sys

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import dcp_reference as R  # noqa: E402

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, "..", ".."))
DCP = os.path.join(ROOT, "app/src/main/assets/dcp/xiaomi14u_wide.dcp")
OUT = os.path.join(ROOT, "app/src/test/resources/dcp_fixture.tsv")


def sample_colors():
    cols = []
    steps = [0.0, 0.2, 0.4, 0.6, 0.8, 1.0]
    for r in steps:
        for g in steps:
            for b in steps:
                cols.append((r, g, b))
    # 中性灰阶（验证白平衡不被污染）
    for v in [0.05, 0.18, 0.35, 0.5, 0.65, 0.82, 0.95]:
        cols.append((v, v, v))
    # 典型内容色：肤色 / 天空 / 植被 / 砖红 / 暖光白
    cols += [
        (0.86, 0.64, 0.52), (0.72, 0.50, 0.40), (0.55, 0.36, 0.28),
        (0.35, 0.55, 0.85), (0.20, 0.40, 0.75), (0.60, 0.78, 0.95),
        (0.18, 0.42, 0.18), (0.40, 0.62, 0.25), (0.10, 0.30, 0.12),
        (0.62, 0.22, 0.16), (0.95, 0.88, 0.72), (0.30, 0.28, 0.30),
    ]
    return np.asarray(cols, dtype=np.float32)


def main():
    prof = R.parse_dcp(DCP)
    cols = sample_colors()
    img = cols.reshape(1, -1, 3)

    groups = [
        {"strength": 1.0, "illuminant": 1.0, "space": "srgb"},
        {"strength": 0.6, "illuminant": 1.0, "space": "srgb"},
        {"strength": 1.0, "illuminant": 0.0, "space": "srgb"},
    ]

    cases = []
    for g in groups:
        out = R.apply_profile(img, prof, g["strength"], g["illuminant"], g["space"])[0]
        out8 = np.clip(out * 255.0 + 0.5, 0, 255).astype(int)
        src8 = np.clip(cols * 255.0 + 0.5, 0, 255).astype(int)
        for i in range(len(cols)):
            cases.append({
                "strength": g["strength"],
                "illuminant": g["illuminant"],
                "space": g["space"],
                "in": [int(x) for x in src8[i]],
                "out": [int(x) for x in out8[i]],
            })

    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "w", encoding="utf-8") as f:
        f.write("# strength\tillum\tinR\tinG\tinB\toutR\toutG\toutB\n")
        for c in cases:
            f.write("%.2f\t%.2f\t%d\t%d\t%d\t%d\t%d\t%d\n" % (
                c["strength"], c["illuminant"],
                c["in"][0], c["in"][1], c["in"][2],
                c["out"][0], c["out"][1], c["out"][2],
            ))

    # 自检：均值/极值，防止生成"全黑"之类的坏夹具
    print("cases:", len(cases), "->", OUT)
    print("delta mean:", float(np.abs(np.asarray([c["out"] for c in cases]) -
                                     np.asarray([c["in"] for c in cases])).mean()))


if __name__ == "__main__":
    main()
