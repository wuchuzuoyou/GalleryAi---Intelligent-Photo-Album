"""ARRI LogC3 LUT -> GalleryAI 资产（fp16，[b][g][r][c] 布局）。

.cube 文本 87 个 look 共 81MB，直接进 APK 不现实；fp16 后 215KB/个。
布局与 Python 端 `read_cube(...).reshape(n,n,n,3)` 一致：b 最慢、r 最快，
Kotlin 侧按 `((b*n + g)*n + r)*3` 取值。

用法：python tools/arri/convert_luts.py --src "F:/AnyCam/engine/inputs/arri-logc3" --out app/src/main/assets/film/arri
"""
from __future__ import annotations

import argparse
import json
import struct
from pathlib import Path

import numpy as np

MAGIC = b"ARRILUT\x00"
VERSION_F16 = 1
VERSION_F32 = 2


def read_cube(path: Path) -> tuple[int, np.ndarray]:
    n, rows = None, []
    for line in Path(path).read_text(errors="ignore").splitlines():
        s = line.strip()
        if not s or s.startswith("#"):
            continue
        if s.startswith("LUT_3D_SIZE"):
            n = int(s.split()[1])
        elif s[:1].isdigit() or s[:1] in "-.":
            parts = s.split()
            if len(parts) == 3:
                rows.append(parts)
    if n is None:
        raise ValueError(f"{path}: no LUT_3D_SIZE")
    data = np.asarray(rows, dtype=np.float32)
    if data.shape != (n * n * n, 3):
        raise ValueError(f"{path}: expected {n ** 3} rows, got {data.shape[0]}")
    return n, data


def write_bin(path: Path, n: int, data: np.ndarray, dtype: str = "float16") -> int:
    f32 = dtype == "float32"
    payload = data.astype(np.float32 if f32 else np.float16).tobytes()
    blob = MAGIC + struct.pack("<III", VERSION_F32 if f32 else VERSION_F16, n, 1) + payload
    path.write_bytes(blob)
    return len(blob)


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--src", required=True, help="folder with LUTs/ and LookLibrary/")
    ap.add_argument("--out", required=True, help="asset output folder")
    ap.add_argument("--dtype", choices=["float16", "float32"], default="float16")
    args = ap.parse_args()

    root = Path(args.src)
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)

    # SDR 显示变换（HDR 的 65³ 留给后续版本，先不带 2MB 无用资产）
    display = root / "LUTs" / "ARRI_LogC3-to-Gamma24_Rec709_D65-Classic_33.cube"
    n, data = read_cube(display)
    size = write_bin(out / "display_sdr.bin", n, data, args.dtype)
    print(f"display_sdr.bin  {n}^3  {size / 1024:.0f} KB")

    looks = []
    total = 0
    for cube in sorted((root / "LookLibrary").glob("*.cube")):
        code, _, name = cube.stem.partition(" ")
        if not code.isdigit():
            print(f"skip {cube.name}: no 4-digit code")
            continue
        n, data = read_cube(cube)
        size = write_bin(out / f"look_{code}.bin", n, data, args.dtype)
        total += size
        looks.append({"code": code, "name": name.strip() or code, "size": n})
    (out / "looks.json").write_text(json.dumps(looks, ensure_ascii=False, indent=0))
    print(f"{len(looks)} looks  {total / 1024 / 1024:.1f} MB  (avg {total / max(1, len(looks)) / 1024:.0f} KB)")


if __name__ == "__main__":
    main()
