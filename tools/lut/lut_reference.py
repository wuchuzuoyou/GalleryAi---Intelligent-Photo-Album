#!/usr/bin/env python3
"""LUT 离线参考实现 + 色彩差异工具。

本文件是 App 端渲染结果的**仲裁者**：
  - `apply_to_image()` 是"正确答案"，Kotlin 侧输出与它的 ΔE00 必须小于门槛。
  - `ciede2000()` 提供量化口径，用于验收（不接受"看起来差不多"）。

口径（与 cube_io.py 一致，不可更改）：
  - 输入/输出均为**非线性 sRGB 编码值** 0..1；
  - 强度混合在同一 sRGB 域做线性插值：out = lerp(orig, lut(orig), t)；
  - 不做任何色彩空间转换（转换属于调用方的责任，不在 LUT 数学里）。
"""

from __future__ import annotations

import pathlib

import numpy as np

from cube_io import CubeLut, read_cube, sample

__all__ = [
    "apply_to_image", "apply_with_strength", "ciede2000",
    "srgb_to_lab", "hsv_sat", "hue_deg", "compare_images",
]

_M_RGB2XYZ = np.array([
    [0.4124564, 0.3575761, 0.1804375],
    [0.2126729, 0.7151522, 0.0721750],
    [0.0193339, 0.1191920, 0.9503041],
], dtype=np.float64)
_WHITE_D65 = np.array([0.95047, 1.00000, 1.08883], dtype=np.float64)


def _srgb_to_linear(c: np.ndarray) -> np.ndarray:
    c = np.asarray(c, dtype=np.float64)
    return np.where(c <= 0.04045, c / 12.92, ((c + 0.055) / 1.055) ** 2.4)


def srgb_to_lab(rgb: np.ndarray) -> np.ndarray:
    """sRGB 编码值 0..1 → CIE Lab (D65)。输入形状 (..., 3)。"""
    lin = _srgb_to_linear(rgb)
    xyz = lin @ _M_RGB2XYZ.T
    xyz = xyz / _WHITE_D65
    eps, kappa = 216 / 24389, 24389 / 27

    def f(t):
        return np.where(t > eps, np.cbrt(t), (kappa * t + 16) / 116)

    fx, fy, fz = f(xyz[..., 0]), f(xyz[..., 1]), f(xyz[..., 2])
    return np.stack([116 * fy - 16, 500 * (fx - fy), 200 * (fy - fz)], axis=-1)


def ciede2000(lab1: np.ndarray, lab2: np.ndarray) -> np.ndarray:
    """CIEDE2000 色差。返回逐像素 ΔE00（数组同形，去掉末维）。"""
    lab1 = np.asarray(lab1, dtype=np.float64)
    lab2 = np.asarray(lab2, dtype=np.float64)
    L1, a1, b1 = lab1[..., 0], lab1[..., 1], lab1[..., 2]
    L2, a2, b2 = lab2[..., 0], lab2[..., 1], lab2[..., 2]

    C1 = np.hypot(a1, b1)
    C2 = np.hypot(a2, b2)
    Cbar = (C1 + C2) / 2
    G = 0.5 * (1 - np.sqrt(Cbar ** 7 / (Cbar ** 7 + 25 ** 7 + 1e-30)))

    a1p = (1 + G) * a1
    a2p = (1 + G) * a2
    C1p = np.hypot(a1p, b1)
    C2p = np.hypot(a2p, b2)

    h1p = np.degrees(np.arctan2(b1, a1p)) % 360
    h2p = np.degrees(np.arctan2(b2, a2p)) % 360

    dLp = L2 - L1
    dCp = C2p - C1p

    dhp = h2p - h1p
    dhp = np.where(dhp > 180, dhp - 360, dhp)
    dhp = np.where(dhp < -180, dhp + 360, dhp)
    dhp = np.where((C1p * C2p) == 0, 0.0, dhp)
    dHp = 2 * np.sqrt(C1p * C2p) * np.sin(np.radians(dhp) / 2)

    Lbp = (L1 + L2) / 2
    Cbp = (C1p + C2p) / 2

    hsum = h1p + h2p
    hdiff = np.abs(h1p - h2p)
    hbp = np.where(
        (C1p * C2p) == 0, hsum,
        np.where(hdiff <= 180, hsum / 2,
                 np.where(hsum < 360, (hsum + 360) / 2, (hsum - 360) / 2)),
    )

    T = (1
         - 0.17 * np.cos(np.radians(hbp - 30))
         + 0.24 * np.cos(np.radians(2 * hbp))
         + 0.32 * np.cos(np.radians(3 * hbp + 6))
         - 0.20 * np.cos(np.radians(4 * hbp - 63)))
    dtheta = 30 * np.exp(-(((hbp - 275) / 25) ** 2))
    Rc = 2 * np.sqrt(Cbp ** 7 / (Cbp ** 7 + 25 ** 7 + 1e-30))
    Sl = 1 + (0.015 * (Lbp - 50) ** 2) / np.sqrt(20 + (Lbp - 50) ** 2)
    Sc = 1 + 0.045 * Cbp
    Sh = 1 + 0.015 * Cbp * T
    Rt = -np.sin(np.radians(2 * dtheta)) * Rc

    return np.sqrt(
        (dLp / Sl) ** 2 + (dCp / Sc) ** 2 + (dHp / Sh) ** 2
        + Rt * (dCp / Sc) * (dHp / Sh)
    )


def hsv_sat(rgb: np.ndarray) -> np.ndarray:
    """HSV 饱和度 = (max-min)/max（max=0 时记 0）。"""
    rgb = np.asarray(rgb, dtype=np.float64)
    mx = rgb.max(axis=-1)
    mn = rgb.min(axis=-1)
    return np.where(mx > 1e-6, (mx - mn) / np.maximum(mx, 1e-6), 0.0)


def hue_deg(rgb: np.ndarray) -> np.ndarray:
    """HSV 色相角 0..360（度）。"""
    rgb = np.asarray(rgb, dtype=np.float64)
    r, g, b = rgb[..., 0], rgb[..., 1], rgb[..., 2]
    mx = rgb.max(axis=-1)
    mn = rgb.min(axis=-1)
    d = mx - mn
    safe = np.maximum(d, 1e-6)
    h = np.zeros_like(mx)
    h = np.where(mx == r, 60 * (((g - b) / safe) % 6), h)
    h = np.where(mx == g, 60 * (((b - r) / safe) + 2), h)
    h = np.where(mx == b, 60 * (((r - g) / safe) + 4), h)
    h = np.where(d < 1e-6, 0.0, h)
    return h % 360


def apply_to_image(lut: CubeLut, rgb: np.ndarray) -> np.ndarray:
    """对 0..1 浮点图像套 LUT（强度 100%）。形状 (..., 3)。"""
    return np.clip(sample(lut, rgb), 0.0, 1.0)


def apply_with_strength(lut: CubeLut, rgb: np.ndarray, t: float) -> np.ndarray:
    """按强度 t∈[0,1] 与原始像素线性混合。t=0 必须逐像素等于输入。"""
    rgb = np.asarray(rgb, dtype=np.float64)
    if t <= 0.0:
        return rgb.copy()
    if t >= 1.0:
        return apply_to_image(lut, rgb)
    return np.clip(rgb + (apply_to_image(lut, rgb) - rgb) * t, 0.0, 1.0)


def compare_images(a: np.ndarray, b: np.ndarray, mask: np.ndarray | None = None) -> dict:
    """两张 0..1 浮点图对比：ΔE00 分位数 + 最大绝对像素差。mask 为布尔掩码可选。"""
    a = np.asarray(a, dtype=np.float64)
    b = np.asarray(b, dtype=np.float64)
    if mask is not None:
        a = a[mask]
        b = b[mask]
    de = ciede2000(srgb_to_lab(a), srgb_to_lab(b))
    return {
        "de_p50": float(np.percentile(de, 50)),
        "de_p95": float(np.percentile(de, 95)),
        "de_max": float(de.max()),
        "px_max_abs": float(np.abs(a - b).max()) if a.size else 0.0,
        "px_identical": bool(a.size and np.array_equal(a, b)),
        "n": int(a.shape[0]) if a.ndim == 2 else int(a.size // 3),
    }


if __name__ == "__main__":
    import sys

    lut = read_cube(pathlib.Path(sys.argv[1]))
    ramp = np.linspace(0.0, 1.0, 11)[:, None].repeat(3, axis=1)
    out = apply_to_image(lut, ramp)
    for i, (a, b) in enumerate(zip(ramp, out)):
        print(f"  {a[0]:.2f} -> R{b[0]:.4f} G{b[1]:.4f} B{b[2]:.4f}")
