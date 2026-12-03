"""ARRI SDR 链路的逐点对拍夹具：PC(AnyCam) 输出 TSV，供 Kotlin 单测/仪表化逐点比对。

只覆盖「源 Adobe Standard 校准 + AWG3 + LogC3 + Look + 显示 LUT + sRGB 编码」，
曝光 k 由 header 给出（两边都按它乘），这样定位差异时不会被曝光混淆。
"""
from __future__ import annotations

import sys
from pathlib import Path

import numpy as np

sys.path.insert(0, r"F:\AnyCam\engine\source")

from anycam.core.dcp import DcpProfile   # noqa: E402
from anycam.core.raw import load_raw     # noqa: E402
from anycam.engines import arri          # noqa: E402

RAW = Path(r"<repo>\work\render-validation\fixtures\IMG_20261127_120713.dng")
DCP = Path(r"F:\AnyCam\engine\inputs\adobe-profiles\commonappdata\Adobe\CameraRaw"
           r"\CameraProfiles\Adobe Standard\Xiaomi 14 Ultra Rear Wide Camera Adobe Standard.dcp")
LUT_ROOT = Path(r"F:\AnyCam\engine\inputs\arri-logc3")
OUT = Path(r"<repo>\galleryai\app\src\test\resources\film\arri_sdr.tsv")
CODES = ["standard", "3110", "2110", "1110", "4220", "8170"]


def sample_points() -> np.ndarray:
    frame = load_raw(RAW)
    flat = frame.cam_rgb.reshape(-1, 3)
    idx = np.linspace(0, flat.shape[0] - 1, 160).astype(np.int64)
    image = flat[idx]
    grid = np.array([[r, g, b] for r in (0.005, 0.05, 0.18, 0.45, 0.8, 0.98)
                     for g in (0.005, 0.18, 0.6) for b in (0.01, 0.18, 0.7)], np.float32)
    return np.vstack([image, grid]).astype(np.float32)


def main() -> None:
    src = DcpProfile(DCP)
    frame = load_raw(RAW)
    k = arri.exposure(frame, src, 0.0)
    pts = sample_points()
    lines = [
        f"# camMul={frame.wb[0]:.7f},{frame.wb[1]:.7f},{frame.wb[2]:.7f}",
        f"# k={k!r}",
        "look\tcamr\tcamg\tcamb\toutr\toutg\toutb",
    ]
    for code in CODES:
        # "standard" 对应电脑端不带 --look：只走 ARRI 显示变换
        look = None if code == "standard" else arri.find_look(LUT_ROOT, code)
        out, _ = arri.render(pts.reshape(-1, 1, 3), src, frame.neutral, k, look=look, display="sdr",
                             root=LUT_ROOT, device="cpu")
        out = out.reshape(-1, 3)
        for c, o in zip(pts, out):
            lines.append(f"{code}\t{c[0]:.6f}\t{c[1]:.6f}\t{c[2]:.6f}\t{o[0]:.6f}\t{o[1]:.6f}\t{o[2]:.6f}")
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text("\n".join(lines) + "\n")
    print(f"{len(pts)} points x {len(CODES)} looks -> {OUT}  k={k:.6f}")


if __name__ == "__main__":
    main()
