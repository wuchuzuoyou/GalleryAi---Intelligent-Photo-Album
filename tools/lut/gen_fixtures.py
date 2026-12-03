#!/usr/bin/env python3
"""生成 Kotlin/Python 的 LUT 采样对拍夹具。

为什么需要：LUT 数学在两处实现（Python 参考实现 = 验收仲裁者；Kotlin = 实际出片）。
两边只要有一处轴序或插值写错，表现都是"颜色不对"而不会报错——必须用数据钉死。

夹具内容：
  latticeB64  8bit 量化后的 33³ 格点（[b][g][r] 序，与 .cube 行序一致），base64
  probes      若干采样输入（0..1）
  expected    Python 侧用**同一份量化格点**采出来的输出

Kotlin 侧读出 lattice → Lut3D → sample(probes) → 与 expected 逐值比对。
用量化后的格点是刻意的：这样比较的是"插值实现"本身，不掺杂位深差异。

用法：
    python tools/lut/gen_fixtures.py
    python tools/lut/gen_fixtures.py --strength   # 只生成强度定标夹具(不依赖 LUT 源库)
"""

from __future__ import annotations

import argparse
import base64
import json
import pathlib
import sys

import numpy as np

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))

from cube_io import CubeLut, read_cube, sample      # noqa: E402

LUT_ROOT = pathlib.Path("D:/百度网盘下载软件/胡子的松下Lut")
DEF_OUT = "feature/composition/src/test/resources/lut_parity.json"
DEF_STRENGTH_OUT = "feature/composition/src/test/resources/lut_strength_parity.json"


def strength_cases() -> list[dict]:
    """强度定标对拍夹具(P0-3):固定画像输入 → 期望输出。

    与 Kotlin LutProfiler.strengthCalibration 严格同公式:
        aggr = max(|contrast|/0.15, |sat|/0.35, |warmth|/0.10, |green|/0.10,
                   skinDe/10, |lift|/0.18, |roll|/0.25)
        maxStrength = clip(0.9/(0.5+aggr), 0.5, 1.0)
        defaultStrength = min(maxStrength, 0.7)
    用例覆盖:全零边界 + 7 个维度各自主导 aggr≈0.2/0.8/2.0 三档 + 混合点。
    """
    def case(cid, warmth=0.0, green=0.0, sat=0.0, contrast=0.0, skin=0.0,
             lift=0.0, roll=0.0):
        a = max(abs(contrast) / 0.15, abs(sat) / 0.35, abs(warmth) / 0.10,
                abs(green) / 0.10, skin / 10.0, abs(lift) / 0.18,
                abs(roll) / 0.25)
        mx = min(max(0.9 / (0.5 + a), 0.5), 1.0)
        return {
            "id": cid,
            "in": {"warmthShift": warmth, "castGreen": green,
                   "saturationGain": sat, "contrastGain": contrast,
                   "skinDe": skin, "liftShadow": lift, "rollHighlight": roll},
            "expected": {"aggressiveness": round(a, 8),
                         "maxStrength": round(mx, 8),
                         "defaultStrength": round(min(mx, 0.7), 8)},
        }

    # 单维主导三档:aggr ≈ 0.2 / 0.8 / 2.0(rollHighlight 与 liftShadow 各含正负)
    dims = [
        ("contrast", {"contrast": 0.03}, {"contrast": 0.12}, {"contrast": 0.30}),
        ("sat", {"sat": 0.07}, {"sat": 0.28}, {"sat": 0.70}),
        ("warmth", {"warmth": 0.02}, {"warmth": 0.08}, {"warmth": 0.20}),
        ("green", {"green": 0.02}, {"green": 0.08}, {"green": 0.20}),
        ("skin", {"skin": 2.0}, {"skin": 8.0}, {"skin": 20.0}),
        ("lift_p", {"lift": 0.036}, {"lift": 0.144}, {"lift": 0.36}),
        ("lift_n", {"lift": -0.036}, {"lift": -0.144}, {"lift": -0.36}),
        ("roll_p", {"roll": 0.05}, {"roll": 0.20}, {"roll": 0.50}),
        ("roll_n", {"roll": -0.05}, {"roll": -0.20}, {"roll": -0.50}),
    ]
    cases = [case("all_zero")]
    for name, lo, mid, hi in dims:
        cases.append(case(f"{name}_aggr020", **lo))
        cases.append(case(f"{name}_aggr080", **mid))
        cases.append(case(f"{name}_aggr200", **hi))
    # 混合点:贴近真实 LUT 画像的多维组合
    cases += [
        case("mixed_mild", warmth=0.021, green=-0.004, sat=0.082,
             contrast=0.031, skin=1.7, lift=0.012, roll=-0.030),
        case("mixed_aggr", warmth=0.063, green=0.041, sat=0.26,
             contrast=0.14, skin=6.2, lift=0.077, roll=-0.091),
        case("mixed_extreme", warmth=-0.09, green=-0.06, sat=-0.31,
             contrast=0.22, skin=11.0, lift=-0.17, roll=0.24),
    ]
    return cases


def write_strength(out_path: str) -> int:
    cases = strength_cases()
    payload = {"formula": "aggr=max(|c|/0.15,|s|/0.35,|w|/0.10,|g|/0.10,skinDe/10,|l|/0.18,|r|/0.25); max=clip(0.9/(0.5+aggr),0.5,1.0); default=min(max,0.7)",
               "cases": cases}
    p = pathlib.Path(out_path)
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text(json.dumps(payload, ensure_ascii=False, indent=1), encoding="utf-8")
    print(f"已写 {p}(强度定标用例 {len(cases)} 个)")
    return 0

# 用两个性质不同的 LUT：一个温和、一个重口味（重口味更容易暴露插值错误）
CASES = [
    ("clean_natural", "DJI色彩配方Lut by 胡子/叙德味.cube"),
    ("noir_contrast", "FUJI富士Lut/富士胡子自制STD版（松下导入基于标准）/Fuji_BLEACH BYPASS.cube"),
]


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=DEF_OUT)
    ap.add_argument("--probes", type=int, default=256)
    ap.add_argument("--strength", action="store_true",
                    help="只生成强度定标对拍夹具(不读 .cube,无 LUT_ROOT 依赖)")
    args = ap.parse_args()

    if args.strength:
        return write_strength(DEF_STRENGTH_OUT)

    rng = np.random.default_rng(20260919)
    # 探针覆盖三种分布：均匀、贴格点（考察插值边界）、灰轴（考察 b=g=r 对角）
    uniform = rng.random((args.probes, 3), dtype=np.float32)
    n = 33
    grid = rng.integers(0, n, size=(args.probes, 3)).astype(np.float32) / (n - 1)
    gray = np.repeat(rng.random((args.probes, 1), dtype=np.float32), 3, axis=1)
    probes = np.concatenate([uniform, grid, gray], axis=0)
    # 补上 8 个角点，边界最容易写错
    corners = np.array([[r, g, b]
                        for r in (0.0, 1.0) for g in (0.0, 1.0) for b in (0.0, 1.0)],
                       dtype=np.float32)
    probes = np.concatenate([probes, corners], axis=0)

    out: dict = {"probes": probes.tolist(), "cases": []}
    for cid, rel in CASES:
        lut = read_cube(LUT_ROOT / rel)
        assert lut.size == 33, f"{rel} 的 size={lut.size}，夹具目前只按 33 处理"
        q = np.round(lut.data * 255.0) / 255.0
        qlut = CubeLut(path=lut.path, title=lut.title, size=lut.size, size_1d=None,
                       domain_min=lut.domain_min, domain_max=lut.domain_max,
                       data=q.astype(np.float32), raw_rows=lut.raw_rows, encoding=lut.encoding)
        # 8bit 格点按 [b][g][r] 内存序直接取字节
        lattice = (np.round(q * 255.0).astype(np.uint8)).tobytes()
        expected = sample(qlut, probes)
        out["cases"].append({
            "id": cid,
            "size": lut.size,
            "latticeB64": base64.b64encode(lattice).decode("ascii"),
            "expected": np.round(expected, 6).tolist(),
        })
        print(f"{cid}: lattice {len(lattice)} 字节 → base64 {len(out['cases'][-1]['latticeB64'])}")

    p = pathlib.Path(args.out)
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text(json.dumps(out), encoding="utf-8")
    print(f"已写 {p}（探针 {len(probes)} 个，用例 {len(out['cases'])} 个，"
          f"{p.stat().st_size / 1024:.0f} KiB）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
