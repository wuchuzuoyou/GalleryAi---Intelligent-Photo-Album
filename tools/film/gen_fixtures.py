#!/usr/bin/env python3
"""生成 Kotlin RAW 引擎的对拍夹具：FilmEngine ↔ AnythingFuji 参考实现。

用法：
    python gen_fixtures.py [--raw D:/下载/IMG_20261011_081732.dng] [--stride 20]

产物（app/src/test/resources/film/）：
    camrgb.bin      float32 [N,3]  线性相机 RGB（rawpy raw color，未乘 WB）
    cam_to_pp.bin   float32 [9]    cam_to_pp 矩阵（行主序）+ total_gain 已并入
    meta.txt        文本            cct / n / stride / look 列表 / wb / base_ev
    src_hsm.bin     float32 [90*30*3]  按 cct 混合后的 14U 主摄 HueSatMap（表1→表2）
    out_<film>.bin  float32 [N,3]  参考引擎输出（sRGB 编码，[0,1]）

为什么要 stride 抽样而不是裁一块：
  颜色引擎逐像素、无空间算子（颗粒是独立文件），所以抽样不改变任何像素的结果；
  但抽样能覆盖天空/石材/杨柳/暗部，比单块裁切更能暴露色域边界的口径问题。

母本版本：AnythingFuji-1.0.0（anythingfuji/dcp.py + gpu_engine.py，torch CPU）。
"""
import argparse
import os
import sys
from pathlib import Path

import numpy as np

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
sys.path.insert(0, str(HERE))
# 参考实现放在工作区根下（不进 git）：<repo>/work/dcp_transplant/AnythingFuji
for cand in (HERE.parents[3] / "work/dcp_transplant/AnythingFuji",
             Path(r"<repo>\work\dcp_transplant\AnythingFuji")):
    if (cand / "anythingfuji").is_dir():
        sys.path.insert(0, str(cand))
        break
else:
    raise SystemExit("找不到 AnythingFuji 参考实现，请先解压到 work/dcp_transplant/AnythingFuji")

DEFAULT_RAW = Path(r"D:\下载\IMG_20261011_081732.dng")
DEFAULT_DCP = ROOT / "app/src/main/assets/dcp/xiaomi14u_wide.dcp"
OUT_DIR = ROOT / "app/src/test/resources/film"

# 每个用例：(名字, film, dr, highlight, shadow, color, wb_r, wb_b, cce, fxb)
# 默认用例钉住主路径；tuned 用例把 tone40 / chroma4 / CCE / FX Blue 的非默认分支也拉进对拍。
CASES = (
    ("classic_neg", "classic_neg", 100, 0, 0, 0, 0, 0, 0, 0),
    ("provia", "provia", 100, 0, 0, 0, 0, 0, 0, 0),
    ("classic_neg_tuned", "classic_neg", 200, -1, 2, 1, -2, 2, 1, 1),
)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--raw", type=Path, default=DEFAULT_RAW)
    ap.add_argument("--dcp", type=Path, default=DEFAULT_DCP)
    ap.add_argument("--stride", type=int, default=20)
    args = ap.parse_args()

    from anythingfuji.dcp import load_raw_to_prophoto
    from anythingfuji.gpu_engine import render_image_gpu
    from anythingfuji.looks import DEFAULT_LOOKS_DIR, load_film_look

    cam_rgb, cam_to_pp, info = load_raw_to_prophoto(args.raw, args.dcp, half_size=False)
    print(f"raw {cam_rgb.shape} | CCT={info['cct']:.1f}K | wb={np.round(info['wb'], 4)} "
          f"| baseEV={info['base_ev']:.3f}")

    sub = cam_rgb[::args.stride, ::args.stride]
    n = sub.shape[0] * sub.shape[1]
    flat = np.ascontiguousarray(sub.reshape(-1, 3), dtype=np.float32)
    print(f"sampled {sub.shape[:2]} -> N={n}")

    OUT_DIR.mkdir(parents=True, exist_ok=True)
    flat.tofile(OUT_DIR / "camrgb.bin")
    np.asarray(cam_to_pp, np.float32).reshape(9).tofile(OUT_DIR / "cam_to_pp.bin")
    hsm = np.asarray(info["hsm_table"], np.float32)
    hsm.reshape(-1).tofile(OUT_DIR / "src_hsm.bin")

    looks = sorted({c[1] for c in CASES})
    case_lines = []

    # 中间量：双 HSM 之后的 ProPhoto 值。用来把"HSM 口径错"和"引擎口径错"分开定位。
    import torch
    from anythingfuji.gpu_engine import apply_hsm_t, inverse_hsm_t
    _look0 = load_film_look("classic_neg", DEFAULT_LOOKS_DIR)
    _pp = torch.as_tensor(flat @ np.asarray(cam_to_pp, np.float32).T)
    _src = torch.as_tensor(np.asarray(info["hsm_table"], np.float32))
    _h = _look0["hsm"]
    _w = float(np.clip((1.0 / info["cct"] - 1 / _h["t1"]) / (1 / _h["t2"] - 1 / _h["t1"]), 0, 1))
    _dst = torch.as_tensor((_h["table1"] * (1 - _w) + _h["table2"] * _w).astype(np.float32))
    _post = inverse_hsm_t(apply_hsm_t(_pp, _src, srgb_encoded=info["hsm_srgb"]), _dst)
    np.ascontiguousarray(_post.numpy(), np.float32).tofile(OUT_DIR / "post_hsm.bin")
    print(f"  post_hsm: mean={_post.mean():.5f} | look hsm weight={_w:.3f}")

    for name, film, dr, hl, sh, color, wb_r, wb_b, cce, fxb in CASES:
        look = load_film_look(film, DEFAULT_LOOKS_DIR)
        out = render_image_gpu(
            sub, cam_to_pp, look, cct=info["cct"],
            src_hsm_table=info["hsm_table"], src_hsm_srgb=info["hsm_srgb"],
            use_hsm=True, dr=dr, highlight=hl, shadow=sh, color_step=color,
            wb_r=wb_r, wb_b=wb_b, color_chrome=cce, color_chrome_blue=fxb,
            device="cpu", out_space="srgb",
        )
        arr = np.ascontiguousarray(out.reshape(-1, 3), np.float32)
        arr.tofile(OUT_DIR / f"out_{name}.bin")
        case_lines.append(
            f"case={name} film={film} dr={dr} hl={hl} sh={sh} color={color} "
            f"wbr={wb_r} wbb={wb_b} cce={cce} fxb={fxb}"
        )
        print(f"  {name}: film={film} mean={arr.mean():.4f} "
              f"min={arr.min():.4f} max={arr.max():.4f}")

    (OUT_DIR / "meta.txt").write_text(
        "# 由 tools/film/gen_fixtures.py 生成，勿手改\n"
        f"raw={args.raw.name}\n"
        f"dcp={args.dcp.name}\n"
        f"stride={args.stride}\n"
        f"n={n}\n"
        f"h={sub.shape[0]}\n"
        f"w={sub.shape[1]}\n"
        f"cct={info['cct']:.6f}\n"
        f"base_ev={info['base_ev']:.6f}\n"
        f"hsm_dims={info['hsm_dims'][0]},{info['hsm_dims'][1]},{info['hsm_dims'][2]}\n"
        f"hsm_srgb={int(bool(info['hsm_srgb']))}\n"
        f"wb={','.join('%.6f' % v for v in info['wb'][:3])}\n"
        f"films={','.join(looks)}\n"
        + "\n".join(case_lines) + "\n",
        encoding="utf-8",
    )
    # 真机仪表化测试（FilmDeviceTest）用的期望值：设备端 native 解码与 PC rawpy 的差异
    # 无法为零（不同编译/SIMD），所以只断言聚合量与元数据，并留出实测容差。
    dec = flat.astype(np.float64)  # 已是 stride 抽样的 [0,1] 线性值
    (OUT_DIR / "device_expect.txt").write_text(
        f"cam_mul={','.join('%.6f' % v for v in info['wb'][:3])}\n"
        f"mean_r={dec[:, 0].mean():.6f}\n"
        f"mean_g={dec[:, 1].mean():.6f}\n"
        f"mean_b={dec[:, 2].mean():.6f}\n"
        f"max_r={dec[:, 0].max():.6f}\n"
        f"stride={args.stride}\n"
        f"w={sub.shape[1]}\n"
        f"h={sub.shape[0]}\n"
        f"full_w={cam_rgb.shape[1]}\n"
        f"full_h={cam_rgb.shape[0]}\n",
        encoding="utf-8",
    )

    total = sum(f.stat().st_size for f in OUT_DIR.glob("*"))
    print(f"-> {OUT_DIR}  ({total / 1024:.0f} KB)")


if __name__ == "__main__":
    main()
