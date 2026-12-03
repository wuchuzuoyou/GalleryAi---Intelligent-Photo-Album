#!/usr/bin/env python3
"""导出 LUT 对拍:复刻 App 导出管线,与真机导出 JPEG 做 ΔE00 对比。

用法: verify_export.py <导出.jpg> <源候选1.jpg> [源候选2.jpg ...]
管线(与 ImageUtils/CropViewModel 逐字同口径):
  loadBitmap(≤5120) → rotateScaleFill(rot) → 全帧 cropBitmap
  → LutApply(night_lift, strength) → JPEG q95 编码
判据:正确源 + 正确 LUT 的 ΔE00 应显著低于"无 LUT"与"错误源"基线。
"""
import math
import pathlib
import sys

import numpy as np
from PIL import Image

sys.path.insert(0, str(pathlib.Path(__file__).parent))
from cube_io import read_cube
from lut_reference import apply_with_strength, ciede2000, srgb_to_lab

ROT = 2.0          # 真机日志:rot=2.0
STRENGTH = 0.7     # 真机日志:strength=0.7
CUBE = pathlib.Path(r"D:\百度网盘下载软件\胡子的松下Lut\★精选相机模拟LUT（基于标准导入）\柯达胶片KODAK FL.cube")
CMP_W, CMP_H = 1536, 1152   # ΔE 比较分辨率(省内存,统计特征不变)


def cover_scale(w: int, h: int, deg: float) -> float:
    rad = math.radians(deg)
    c, s = abs(math.cos(rad)), abs(math.sin(rad))
    return max((w * c + h * s) / w, (w * s + h * c) / h)


def pipeline(src_path: pathlib.Path, apply_lut: bool) -> np.ndarray:
    """复刻导出管线,返回 0..1 float RGB (H,W,3)。"""
    im = Image.open(src_path)
    # EXIF 归一(相机 JPEG orientation 通常已为 1;非 1 则转正)
    try:
        ex = im.getexif()
        o = ex.get(274, 1)
        ops = {2: Image.FLIP_LEFT_RIGHT, 3: Image.ROTATE_180,
               4: Image.FLIP_TOP_BOTTOM, 5: Image.TRANSPOSE, 6: Image.ROTATE_270,
               7: Image.TRANSVERSE, 8: Image.ROTATE_90}
        if o in ops:
            im = im.transpose(ops[o])
    except Exception:
        pass
    # loadBitmap ≤5120
    m = max(im.size)
    if m > 5120:
        f = 5120 / m
        im = im.resize((round(im.size[0] * f), round(im.size[1] * f)), Image.BILINEAR)
    w, h = im.size
    # rotateScaleFill:postRotate(deg,center)+postScale(cover,center);PIL rotate 为逆时针 → -deg
    r = im.rotate(-ROT, resample=Image.BILINEAR, center=(w / 2, h / 2))
    sc = cover_scale(w, h, ROT)
    cw, ch = max(1, round(w / sc)), max(1, round(h / sc))
    r = r.crop(((w - cw) // 2, (h - ch) // 2, (w - cw) // 2 + cw, (h - ch) // 2 + ch))
    r = r.resize((w, h), Image.BILINEAR)
    arr = np.asarray(r.convert("RGB"), dtype=np.float32) / 255.0
    if apply_lut:
        lut = read_cube(CUBE)
        arr = apply_with_strength(lut, arr, STRENGTH)
    return arr


def to_cmp(arr: np.ndarray) -> np.ndarray:
    im = Image.fromarray((np.clip(arr, 0, 1) * 255).astype(np.uint8)).resize((CMP_W, CMP_H), Image.BILINEAR)
    return np.asarray(im, dtype=np.float32) / 255.0


def delta_e(a: np.ndarray, b: np.ndarray) -> np.ndarray:
    return ciede2000(srgb_to_lab(a), srgb_to_lab(b))


def main() -> None:
    exp_path = pathlib.Path(sys.argv[1])
    cands = [pathlib.Path(p) for p in sys.argv[2:]]
    exp = to_cmp(np.asarray(Image.open(exp_path).convert("RGB"), dtype=np.float32) / 255.0)

    lut = read_cube(CUBE)
    for cand in cands:
        # ① 完整管线(LUT)
        full = to_cmp(pipeline(cand, apply_lut=True))
        de_full = delta_e(exp, full)
        # ② 无 LUT 基线(同一源)
        nolut = to_cmp(pipeline(cand, apply_lut=False))
        de_nolut = delta_e(exp, nolut)
        p = lambda d: (float(np.percentile(d, 50)), float(np.percentile(d, 95)))
        f50, f95 = p(de_full)
        n50, n95 = p(de_nolut)
        print(f"{cand.name}: 带LUT ΔE00 p50={f50:.2f} p95={f95:.2f} | 无LUT基线 p50={n50:.2f} p95={n95:.2f}")


if __name__ == "__main__":
    main()
