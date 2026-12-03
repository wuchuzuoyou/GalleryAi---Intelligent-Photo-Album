#!/usr/bin/env python3
"""Adobe CUBE (.cube) LUT 的读取与三线性采样 —— 全工程唯一的 LUT 数学源。

设计约束（与 Android 侧的 Kotlin 实现必须逐字等价）：
  1. 输入/输出都是**非线性 sRGB 编码值** 0..1，不做任何色彩空间转换。
     .cube 的作者就是在 gamma 编码值上设计的；任何线性域采样都是错的。
  2. 采样 = 三线性插值（8 角点加权），不是最近邻、不是单纯形。
  3. .cube 数据行序按 Adobe 规范：**红色变化最快，绿色次之，蓝色最慢**。
     因此 reshape(N,N,N) 得到的是 [b][g][r]，采样时要按 (b_idx, g_idx, r_idx) 取值。
     本文件的 `axis_check()` 用真实语料验证这个假设，见 scan_luts.py 的汇总。
"""

from __future__ import annotations

import dataclasses
import pathlib

import numpy as np

__all__ = ["CubeLut", "read_cube", "sample", "axis_check", "srgb_to_linear", "linear_to_srgb"]


@dataclasses.dataclass
class CubeLut:
    """一个解析完成的 LUT。data 形状 (N, N, N, 3)，索引顺序 [b, g, r]。"""

    path: pathlib.Path
    title: str
    size: int                 # LUT_3D_SIZE（1D LUT 时为 None）
    size_1d: int | None
    domain_min: np.ndarray    # (3,)
    domain_max: np.ndarray    # (3,)
    data: np.ndarray          # (N, N, N, 3) float32，[b, g, r] 序
    raw_rows: int             # 数据行数（校验用）
    encoding: str

    @property
    def is_3d(self) -> bool:
        return self.size > 0 and self.data.ndim == 4

    def to_tile(self, dtype=np.uint8) -> np.ndarray:
        """打包成 2D 拼图纹理，形状 (H, W, 4) = (N, N*N, 4)。

        布局（Kotlin 侧 Lut3D 与 AGSL 着色器必须与之一致）：
            **行 = b；列 = g * N + r**
        data 本身是 [b][g][r]，把 (g, r) 两维摊平即可得到列索引，
        所以 tile = data.reshape(N, N*N, 3)，不需要 transpose。
        """
        n = self.size
        tile = self.data.reshape(n, n * n, 3)
        out = np.ones((n, n * n, 4), dtype=np.float32)
        out[..., :3] = tile
        if dtype == np.uint8:
            return np.clip(np.round(out * 255.0), 0, 255).astype(np.uint8)
        return out


def read_cube(path: pathlib.Path) -> CubeLut:
    """解析 .cube。宽容处理 BOM、GBK、CRLF、注释与空行。"""
    raw = pathlib.Path(path).read_bytes()
    encoding = "utf-8"
    for enc in ("utf-8-sig", "utf-8", "gbk"):
        try:
            text = raw.decode(enc)
            encoding = enc
            break
        except UnicodeDecodeError:
            continue
    else:  # pragma: no cover - 二进制垃圾文件
        raise ValueError(f"{path}: 无法解码为文本，可能不是 .cube")

    title = ""
    size = 0
    size_1d = None
    dmin = np.array([0.0, 0.0, 0.0], dtype=np.float32)
    dmax = np.array([1.0, 1.0, 1.0], dtype=np.float32)
    rows: list[tuple[float, float, float]] = []

    for line in text.splitlines():
        s = line.strip()
        if not s or s.startswith("#"):
            continue
        up = s.upper()
        if up.startswith("TITLE"):
            title = s[5:].strip().strip('"')
        elif up.startswith("LUT_3D_SIZE"):
            size = int(s.split()[1])
        elif up.startswith("LUT_1D_SIZE"):
            size_1d = int(s.split()[1])
        elif up.startswith("DOMAIN_MIN"):
            dmin = np.array([float(x) for x in s.split()[1:4]], dtype=np.float32)
        elif up.startswith("DOMAIN_MAX"):
            dmax = np.array([float(x) for x in s.split()[1:4]], dtype=np.float32)
        else:
            parts = s.split()
            if len(parts) >= 3:
                try:
                    rows.append((float(parts[0]), float(parts[1]), float(parts[2])))
                except ValueError:
                    continue

    arr = np.asarray(rows, dtype=np.float32)
    if size > 0:
        expect = size ** 3
        if arr.shape[0] != expect:
            raise ValueError(f"{path}: 数据行 {arr.shape[0]} != LUT_3D_SIZE^3 = {expect}")
        # 红最快 → reshape 后是 [b][g][r]
        data = arr.reshape(size, size, size, 3)
    else:
        data = arr.reshape(-1, 3)   # 1D LUT 不参与三维采样

    return CubeLut(
        path=pathlib.Path(path),
        title=title,
        size=size,
        size_1d=size_1d,
        domain_min=dmin,
        domain_max=dmax,
        data=data,
        raw_rows=arr.shape[0],
        encoding=encoding,
    )


def sample(lut: CubeLut, rgb: np.ndarray) -> np.ndarray:
    """三线性采样。rgb 形状 (..., 3)，取值 0..1（非线性 sRGB 编码值）。

    与 Kotlin 侧 Lut3D.sample() 必须给出**完全一致**的结果（单测对拍）。
    """
    n = lut.size
    if n <= 0:
        raise ValueError("1D LUT 不支持三维采样")

    x = np.asarray(rgb, dtype=np.float32)
    # DOMAIN 归一 → 格点坐标
    span = np.where((lut.domain_max - lut.domain_min) == 0, 1.0, lut.domain_max - lut.domain_min)
    t = (x - lut.domain_min) / span
    t = np.clip(t, 0.0, 1.0) * (n - 1)

    i0 = np.floor(t).astype(np.int32)
    i1 = np.minimum(i0 + 1, n - 1)
    f = (t - i0)[..., None]          # (...,1)

    r0, g0, b0 = i0[..., 0], i0[..., 1], i0[..., 2]
    r1, g1, b1 = i1[..., 0], i1[..., 1], i1[..., 2]

    d = lut.data
    c000 = d[b0, g0, r0]
    c001 = d[b0, g0, r1]
    c010 = d[b0, g1, r0]
    c011 = d[b0, g1, r1]
    c100 = d[b1, g0, r0]
    c101 = d[b1, g0, r1]
    c110 = d[b1, g1, r0]
    c111 = d[b1, g1, r1]

    fr = (t[..., 0] - i0[..., 0])[..., None]
    fg = (t[..., 1] - i0[..., 1])[..., None]
    fb = (t[..., 2] - i0[..., 2])[..., None]

    def lerp(a, b, w):
        return a + (b - a) * w

    c00 = lerp(c000, c001, fr)
    c01 = lerp(c010, c011, fr)
    c10 = lerp(c100, c101, fr)
    c11 = lerp(c110, c111, fr)
    c0 = lerp(c00, c01, fg)
    c1 = lerp(c10, c11, fg)
    del f
    return lerp(c0, c1, fb)


def axis_check(lut: CubeLut, tol: float = 0.02) -> bool:
    """验证"红最快"的轴序假设。

    做法：沿红轴在 g=b=0 的棱上，输出亮度应当非递减（输入红从 0 加到 1，
    画面只会变亮）。若把轴序搞错，取到的是沿蓝轴的棱，单调性会大面积崩掉。
    """
    if not lut.is_3d:
        return True
    edge = np.zeros((lut.size, 3), dtype=np.float32)
    edge[:, 0] = np.linspace(0.0, 1.0, lut.size)
    y = sample(lut, edge)
    lum = y @ np.array([0.2126, 0.7152, 0.0722], dtype=np.float32)
    drops = np.sum(np.diff(lum) < -tol)
    return bool(drops <= max(1, lut.size * 0.05))


def srgb_to_linear(c: np.ndarray) -> np.ndarray:
    c = np.asarray(c, dtype=np.float32)
    return np.where(c <= 0.04045, c / 12.92, ((c + 0.055) / 1.055) ** 2.4).astype(np.float32)


def linear_to_srgb(c: np.ndarray) -> np.ndarray:
    c = np.clip(np.asarray(c, dtype=np.float32), 0.0, None)
    return np.where(c <= 0.0031308, c * 12.92, 1.055 * (c ** (1 / 2.4)) - 0.055).astype(np.float32)


if __name__ == "__main__":
    import sys

    for p in sys.argv[1:]:
        lut = read_cube(pathlib.Path(p))
        print(f"{lut.path.name}\tsize={lut.size}\t1d={lut.size_1d}\ttitle={lut.title!r}"
              f"\trows={lut.raw_rows}\tenc={lut.encoding}\taxis_ok={axis_check(lut)}")
