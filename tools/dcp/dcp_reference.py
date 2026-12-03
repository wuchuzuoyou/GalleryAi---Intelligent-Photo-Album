#!/usr/bin/env python3
"""DCP (Adobe Camera Profile) 参考实现 —— GalleryAI「DCP 相机外观」模式的唯一口径母本。

作用
----
1. 解析 .dcp（TIFF/IFD 容器）里的相机 profile 标签：ColorMatrix1/2、ForwardMatrix1/2、
   ProfileHueSatMapDims/Data1/Data2、ProfileLookTableDims/Data、ProfileToneCurve、
   BaselineExposureOffset、光源、编码方式。
2. 按 Adobe Camera Raw / DNG SDK 的语义，把 profile 的外观层施加到**已显影的 RGB 图像**上：
       sRGB/P3 编码值 → 线性 → ProPhoto(D50) 工作空间
       → HueSatMap（2.5D HSV 修正，双光源插值）
       → LookTable（3D HSV 修正）
       → ProfileToneCurve（adobeRgbTone：只压 max/min，mid 按比例插值）
       → 回目标色域 → 编码
   ⚠️ 相机矩阵（ColorMatrix/ForwardMatrix）不参与：它描述的是**传感器 RAW 的响应**，
   对已由 ISP 显影的 JPEG 再乘一遍等于二次显影。见 dcp_profile_notes.md。

3. 产出 Kotlin 单测用的对拍夹具（gen_fixtures.py），以及 before/after 对照图。

用法
----
    python dcp_reference.py inspect  "D:/下载/xxx.dcp"
    python dcp_reference.py render   <in.jpg> <out.png> --dcp "D:/下载/xxx.dcp" [--strength 1.0]

依赖：numpy、Pillow（系统 Python 3.13 已装）。
"""

from __future__ import annotations

import json
import math
import os
import struct
from dataclasses import dataclass, field

import numpy as np

# ---------------------------------------------------------------- TIFF/DCP 标签

TAG = {
    50708: "UniqueCameraModel",
    50721: "ColorMatrix1",
    50722: "ColorMatrix2",
    50778: "CalibrationIlluminant1",
    50779: "CalibrationIlluminant2",
    50931: "ProfileName",
    50932: "ProfileCalibrationSignature",
    50936: "ProfileType",
    50937: "ProfileHueSatMapDims",
    50938: "ProfileHueSatMapData1",
    50939: "ProfileHueSatMapData2",
    50940: "ProfileToneCurve",
    50941: "ProfileEmbedPolicy",
    50942: "ProfileCopyright",
    50964: "ForwardMatrix1",
    50965: "ForwardMatrix2",
    50981: "ProfileLookTableDims",
    50982: "ProfileLookTableData",
    51107: "ProfileHueSatMapEncoding",
    51108: "ProfileLookTableEncoding",
    51109: "BaselineExposureOffset",
    51110: "DefaultBlackRender",
}

TYPE_SIZE = {1: 1, 2: 1, 3: 2, 4: 4, 5: 8, 6: 1, 7: 1, 8: 2, 9: 4, 10: 8, 11: 4, 12: 8}

# DNG 光源编号（Adobe dng_tag_values.h，与 EXIF LightSource 不同）
ILLUMINANT = {
    17: "Standard Light A (2856K)",
    18: "Standard Light B",
    19: "Standard Light C",
    20: "D55",
    21: "D65",
    22: "D75",
    23: "D50",
}


@dataclass
class DcpProfile:
    path: str
    name: str = ""
    unique_camera_model: str = ""
    profile_type: str = ""
    copyright: str = ""
    caliber_signature: str = ""
    color_matrix1: list[float] = field(default_factory=list)
    color_matrix2: list[float] = field(default_factory=list)
    forward_matrix1: list[float] = field(default_factory=list)
    forward_matrix2: list[float] = field(default_factory=list)
    illuminant1: int = 0
    illuminant2: int = 0
    hue_sat_dims: tuple[int, int, int] = (0, 0, 0)
    hue_sat1: np.ndarray | None = None       # (hue, sat, val, 3) hue 变化最快
    hue_sat2: np.ndarray | None = None
    hue_sat_encoding: int = 0
    look_dims: tuple[int, int, int] = (0, 0, 0)
    look_table: np.ndarray | None = None
    look_encoding: int = 0
    tone_curve: np.ndarray | None = None     # (N,2)
    baseline_exposure_offset: float = 0.0

    @property
    def lens_key(self) -> str:
        m = self.unique_camera_model.lower()
        for key, tag in (("ultrawide", "ultrawide"), ("telephoto", "tele"), ("wide", "wide")):
            if key in m:
                return tag
        return "wide"


def _read_values(buf: bytes, bo: str, typ: int, count: int, pos: int):
    if typ == 2:  # ASCII
        return buf[pos:pos + count].split(b"\x00")[0].decode("latin-1", "replace")
    if typ in (1, 7):
        return list(buf[pos:pos + count])
    if typ == 3:
        return list(struct.unpack(bo + f"{count}H", buf[pos:pos + 2 * count]))
    if typ == 4:
        return list(struct.unpack(bo + f"{count}I", buf[pos:pos + 4 * count]))
    if typ == 9:
        return list(struct.unpack(bo + f"{count}i", buf[pos:pos + 4 * count]))
    if typ == 11:
        return list(struct.unpack(bo + f"{count}f", buf[pos:pos + 4 * count]))
    if typ in (5, 10):
        fmt = "II" if typ == 5 else "ii"
        out, width = [], 8
        for k in range(count):
            n, d = struct.unpack(bo + fmt, buf[pos + k * width: pos + k * width + 8])
            out.append(n / d if d else 0.0)
        return out
    return []


def parse_dcp(path: str) -> DcpProfile:
    buf = open(path, "rb").read()
    bo = "<" if buf[:2] == b"II" else ">"
    ifd = struct.unpack(bo + "I", buf[4:8])[0]
    n = struct.unpack(bo + "H", buf[ifd:ifd + 2])[0]
    prof = DcpProfile(path=path, name=os.path.basename(path))
    raw: dict[str, object] = {}

    for i in range(n):
        e = ifd + 2 + i * 12
        tag, typ, count = struct.unpack(bo + "HHI", buf[e:e + 8])
        size = TYPE_SIZE.get(typ, 1) * count
        pos = e + 8 if size <= 4 else struct.unpack(bo + "I", buf[e + 8:e + 12])[0]
        raw[TAG.get(tag, str(tag))] = _read_values(buf, bo, typ, count, pos)

    prof.unique_camera_model = raw.get("UniqueCameraModel", "") or ""
    prof.profile_type = raw.get("ProfileType", "") or ""
    prof.copyright = raw.get("ProfileCopyright", "") or ""
    prof.caliber_signature = raw.get("ProfileCalibrationSignature", "") or ""
    prof.name = prof.profile_type or prof.name

    def m(name):
        v = raw.get(name) or []
        return [float(x) for x in v]

    prof.color_matrix1 = m("ColorMatrix1")
    prof.color_matrix2 = m("ColorMatrix2")
    prof.forward_matrix1 = m("ForwardMatrix1")
    prof.forward_matrix2 = m("ForwardMatrix2")
    prof.illuminant1 = int((raw.get("CalibrationIlluminant1") or [0])[0])
    prof.illuminant2 = int((raw.get("CalibrationIlluminant2") or [0])[0])
    prof.hue_sat_encoding = int((raw.get("ProfileHueSatMapEncoding") or [0])[0])
    prof.look_encoding = int((raw.get("ProfileLookTableEncoding") or [0])[0])
    prof.baseline_exposure_offset = float((raw.get("BaselineExposureOffset") or [0.0])[0])

    dims = raw.get("ProfileHueSatMapDims") or [0, 0, 0]
    prof.hue_sat_dims = tuple(int(x) for x in dims)
    for key, attr in (("ProfileHueSatMapData1", "hue_sat1"), ("ProfileHueSatMapData2", "hue_sat2")):
        data = raw.get(key)
        if data:
            # DNG 的写入顺序：hue 最外层（最慢），然后 sat，value 最内层。
            # 转成 [hue, sat, value, 3] 便于按色相切片。
            hd, sd, vd = (int(x) for x in dims)
            arr = np.asarray(data, dtype=np.float32).reshape((hd, sd, vd, 3))
            setattr(prof, attr, arr)

    ldims = raw.get("ProfileLookTableDims") or [0, 0, 0]
    prof.look_dims = tuple(int(x) for x in ldims)
    if raw.get("ProfileLookTableData"):
        hd, sd, vd = (int(x) for x in ldims)
        prof.look_table = np.asarray(raw["ProfileLookTableData"], dtype=np.float32).reshape(
            (hd, sd, vd, 3)
        )

    if raw.get("ProfileToneCurve"):
        prof.tone_curve = np.asarray(raw["ProfileToneCurve"], dtype=np.float32).reshape(-1, 2)

    return prof


# ---------------------------------------------------------------- 色彩空间

def _mat(vals):
    # 行主序：M[i][j] = 输出通道 i 对输入通道 j 的系数；按 v' = M · v 使用（代码里写 v @ M.T）
    return np.asarray(vals, dtype=np.float64).reshape(3, 3)


# 标准基色 → XYZ（D65），IEC 61966-2-1 / Display P3
SRGB_TO_XYZ_D65 = _mat([
    0.4123908, 0.3575843, 0.1804808,
    0.2126390, 0.7151687, 0.0721923,
    0.0193308, 0.1191948, 0.9505322,
])
P3_TO_XYZ_D65 = _mat([
    0.4865709, 0.2656677, 0.1982173,
    0.2289746, 0.6917385, 0.0792869,
    0.0000000, 0.0451134, 1.0439444,
])
# ProPhoto (ROMM RGB) 基色 → XYZ(D50)
PROPHOTO_TO_XYZ_D50 = _mat([
    0.7976749, 0.1351917, 0.0313534,
    0.2880402, 0.7118741, 0.0000857,
    0.0000000, 0.0000000, 0.8252100,
])
# Bradford 色适应 D65 ↔ D50（与 ICC/Adobe 同源）
BRADFORD_D65_TO_D50 = _mat([
    1.0478112, 0.0228866, -0.0501270,
    0.0295424, 0.9904844, -0.0170491,
    -0.0092345, 0.0150436, 0.7521316,
])


def _chain(*mats):
    out = np.eye(3)
    for m in mats:
        out = out @ m
    return out


XYZ_D50_TO_PROPHOTO = np.linalg.inv(PROPHOTO_TO_XYZ_D50)
XYZ_D65_TO_SRGB = np.linalg.inv(SRGB_TO_XYZ_D65)
XYZ_D65_TO_P3 = np.linalg.inv(P3_TO_XYZ_D65)
SRGB_TO_PROPHOTO_D50 = _chain(XYZ_D50_TO_PROPHOTO, BRADFORD_D65_TO_D50, SRGB_TO_XYZ_D65)
P3_TO_PROPHOTO_D50 = _chain(XYZ_D50_TO_PROPHOTO, BRADFORD_D65_TO_D50, P3_TO_XYZ_D65)
PROPHOTO_D50_TO_SRGB = np.linalg.inv(SRGB_TO_PROPHOTO_D50)
PROPHOTO_D50_TO_P3 = np.linalg.inv(P3_TO_PROPHOTO_D50)

ENCODED_TO_LINEAR = np.array(
    [v / 12.92 if v <= 0.04045 else ((v + 0.055) / 1.055) ** 2.4 for v in np.linspace(0, 1, 65536)],
    dtype=np.float32,
)


def srgb_to_linear(v: np.ndarray) -> np.ndarray:
    v = np.clip(v, 0.0, 1.0)
    return np.where(v <= 0.04045, v / 12.92, ((v + 0.055) / 1.055) ** 2.4)


def linear_to_srgb(v: np.ndarray) -> np.ndarray:
    v = np.clip(v, 0.0, 1.0)
    return np.where(v <= 0.0031308, v * 12.92, 1.055 * np.power(v, 1 / 2.4) - 0.055)


# ---------------------------------------------------------------- DCP 外观算子

def rgb_to_hsv(rgb: np.ndarray):
    """Adobe 口径 HSV：h∈[0,6)，s=Δ/max，v=max。"""
    mx = rgb.max(axis=-1)
    mn = rgb.min(axis=-1)
    delta = mx - mn
    h = np.zeros_like(mx)
    safe = delta > 1e-6

    r, g, b = rgb[..., 0], rgb[..., 1], rgb[..., 2]
    idx_r = safe & (mx == r)
    idx_g = safe & (mx == g) & ~idx_r
    idx_b = safe & ~idx_r & ~idx_g
    h[idx_r] = np.mod((g[idx_r] - b[idx_r]) / delta[idx_r], 6.0)
    h[idx_g] = ((b[idx_g] - r[idx_g]) / delta[idx_g]) + 2.0
    h[idx_b] = ((r[idx_b] - g[idx_b]) / delta[idx_b]) + 4.0
    s = np.where(mx > 1e-6, delta / np.maximum(mx, 1e-6), 0.0)
    return h, s, mx


def hsv_to_rgb(h, s, v):
    h = np.mod(h, 6.0)
    s = np.maximum(s, 0.0)
    v = np.maximum(v, 0.0)
    c = v * s
    x = c * (1.0 - np.abs(np.mod(h, 2.0) - 1.0))
    m = v - c
    out = np.zeros(h.shape + (3,), dtype=np.float32)
    conds = [h < 1, (h >= 1) & (h < 2), (h >= 2) & (h < 3),
             (h >= 3) & (h < 4), (h >= 4) & (h < 5), h >= 5]
    pieces = [(c, x, 0), (x, c, 0), (0, c, x), (0, x, c), (x, 0, c), (c, 0, x)]
    for cond, (pr, pg, pb) in zip(conds, pieces):
        out[..., 0] = np.where(cond, pr, out[..., 0])
        out[..., 1] = np.where(cond, pg, out[..., 1])
        out[..., 2] = np.where(cond, pb, out[..., 2])
    return out + m[..., None]


def sample_hsv_table(table: np.ndarray, dims, h, s, v):
    """与 Photon 相机 GLSL `dngSampleHueSatMap` 同构：hue 环绕、sat/value 端点复制。"""
    hue_div, sat_div, val_div = dims
    hs = h * hue_div / 6.0
    ss = s * max(sat_div - 1, 0)
    vs = v * max(val_div - 1, 0)

    h0 = np.floor(hs).astype(np.int32)
    s0 = np.minimum(np.floor(ss).astype(np.int32), max(sat_div - 2, 0))
    v0 = np.minimum(np.floor(vs).astype(np.int32), max(val_div - 2, 0))
    h0 = np.clip(h0, 0, hue_div - 1)
    s0 = np.clip(s0, 0, sat_div - 1)
    v0 = np.clip(v0, 0, val_div - 1)

    h1 = np.where(h0 >= hue_div - 1, 0, h0 + 1)
    s1 = np.minimum(s0 + 1, sat_div - 1)
    v1 = np.minimum(v0 + 1, val_div - 1)
    hf = (hs - h0)[..., None]
    sf = (ss - s0)[..., None]
    vf = (vs - v0)[..., None]

    def at(ss_i, hh_i, vv_i):
        return table[hh_i, ss_i, vv_i]  # [hue, sat, val, 3]

    p000, p001 = at(s0, h0, v0), at(s0, h1, v0)
    p010, p011 = at(s1, h0, v0), at(s1, h1, v0)
    if val_div > 1:
        p000 = p000 + (at(s0, h0, v1) - p000) * vf
        p001 = p001 + (at(s0, h1, v1) - p001) * vf
        p010 = p010 + (at(s1, h0, v1) - p010) * vf
        p011 = p011 + (at(s1, h1, v1) - p011) * vf
    lo = p000 + (p001 - p000) * hf
    hi = p010 + (p011 - p010) * hf
    return lo + (hi - lo) * sf


def apply_hsv_map(rgb: np.ndarray, table: np.ndarray, dims) -> np.ndarray:
    h, s, v = rgb_to_hsv(np.maximum(rgb, 0.0))
    # 查表坐标 clamp 到 [0,1]（DNG：lookup 有界，乘回去的 value 不受此限）
    modify = sample_hsv_table(table, dims, h, s, np.minimum(v, 1.0))
    h2 = np.mod(h + modify[..., 0] * 6.0 / 360.0, 6.0)
    s2 = np.clip(s * modify[..., 1], 0.0, 1.0)
    # SDR 语义：修正后的明度压回 [0,1]
    v2 = np.clip(v * modify[..., 2], 0.0, 1.0)
    return hsv_to_rgb(h2, s2, v2).astype(np.float32)


def adobe_rgb_tone(rgb: np.ndarray, curve: np.ndarray) -> np.ndarray:
    """Adobe `adobeRgbTone`：对 max/min 各过曲线，mid 按线性比例插值（保色相）。"""
    xs, ys = curve[:, 0], curve[:, 1]

    def f(v):
        return np.interp(np.clip(v, 0.0, 1.0), xs, ys)

    flat = rgb.reshape(-1, 3)
    mx = flat.max(axis=1)
    mn = flat.min(axis=1)
    fmax = f(mx)
    fmin = f(mn)
    denom = np.where(np.abs(mx - mn) < 1e-6, 1.0, mx - mn)
    out = np.empty_like(flat)
    for c in range(3):
        out[:, c] = fmin + (fmax - fmin) * (flat[:, c] - mn) / denom
    out[np.abs(mx - mn) < 1e-6] = fmin[np.abs(mx - mn) < 1e-6, None]
    return out.reshape(rgb.shape).astype(np.float32)


def apply_profile(img: np.ndarray, prof: DcpProfile, strength: float = 1.0,
                  illuminant_weight: float = 1.0, source_space: str = "srgb") -> np.ndarray:
    """img: 编码域 RGB（0..1，sRGB 或 Display P3）。返回同色域编码域图像。

    illuminant_weight: 0 = 用 Data1（StdA 钨丝灯），1 = 用 Data2（D65 日光），
    中间为线性插值（对应 DNG 的双光源按白点插值）。
    """
    to_pro = SRGB_TO_PROPHOTO_D50 if source_space == "srgb" else P3_TO_PROPHOTO_D50
    from_pro = PROPHOTO_D50_TO_SRGB if source_space == "srgb" else PROPHOTO_D50_TO_P3

    # sRGB 与 Display P3 共用同一条 sRGB 传递函数，两者都要解码到线性
    lin = srgb_to_linear(img.astype(np.float32))
    work = lin @ to_pro.T

    out = work
    if prof.hue_sat1 is not None and prof.hue_sat2 is not None:
        table = prof.hue_sat1 + (prof.hue_sat2 - prof.hue_sat1) * illuminant_weight
        out = apply_hsv_map(out, table, prof.hue_sat_dims)
    if prof.look_table is not None and prof.look_dims[0] > 0:
        out = apply_hsv_map(out, prof.look_table, prof.look_dims)
    if prof.tone_curve is not None:
        out = adobe_rgb_tone(np.clip(out, 0.0, 1.0), prof.tone_curve)
    if prof.baseline_exposure_offset:
        out = out * (2.0 ** prof.baseline_exposure_offset)

    if strength < 1.0:
        out = work + (out - work) * strength

    back = out @ from_pro.T
    if source_space == "srgb":
        return linear_to_srgb(back).astype(np.float32)
    return np.clip(back, 0.0, 1.0).astype(np.float32)


# ---------------------------------------------------------------- CLI

def _load_rgb(path: str):
    from PIL import Image
    im = Image.open(path).convert("RGB")
    return np.asarray(im, dtype=np.float32) / 255.0


def _save_rgb(path: str, arr: np.ndarray):
    from PIL import Image
    Image.fromarray((np.clip(arr, 0, 1) * 255.0 + 0.5).astype(np.uint8)).save(path)


def main():
    import argparse
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)

    ins = sub.add_parser("inspect")
    ins.add_argument("dcp")

    ren = sub.add_parser("render")
    ren.add_argument("image")
    ren.add_argument("out")
    ren.add_argument("--dcp", required=True)
    ren.add_argument("--strength", type=float, default=1.0)
    ren.add_argument("--illuminant", type=float, default=1.0)
    ren.add_argument("--space", default="srgb", choices=["srgb", "p3"])

    args = ap.parse_args()
    if args.cmd == "inspect":
        p = parse_dcp(args.dcp)
        print(json.dumps({
            "name": p.name, "model": p.unique_camera_model, "lens": p.lens_key,
            "hueSatDims": p.hue_sat_dims, "lookDims": p.look_dims,
            "illuminant1": ILLUMINANT.get(p.illuminant1, p.illuminant1),
            "illuminant2": ILLUMINANT.get(p.illuminant2, p.illuminant2),
            "hasToneCurve": p.tone_curve is not None,
            "baselineExposure": p.baseline_exposure_offset,
        }, ensure_ascii=False, indent=2))
        return

    prof = parse_dcp(args.dcp)
    img = _load_rgb(args.image)
    out = apply_profile(img, prof, args.strength, args.illuminant, args.space)
    _save_rgb(args.out, out)
    before = img
    print("mean |delta| per channel:", np.abs(out - before).mean(axis=(0, 1)))
    print("mean luma before/after:", before.mean(), out.mean())


if __name__ == "__main__":
    main()
