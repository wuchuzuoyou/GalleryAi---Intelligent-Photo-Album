"""按 JcamExport.linearDng 的结构生成一张 10bit packed Linear DNG，测试 libraw(rawpy) 能否解码。

若 rawpy 读不出正确像素，说明 JTL 的 Linear DNG 在本 App 的 libraw 链路上根本不可解，
「成片打不开」就不是设备差异而是自有格式与解码路径不匹配。
"""
import struct
import sys
from pathlib import Path

import numpy as np

W, H = 512, 384
OUT = Path(r"<repo>\work\jtl-linear-dng\probe.dng")


def pack10(rgb: np.ndarray) -> bytes:
    """每像素 R,G,B 各 10bit，按行紧密打包（30bit/px，与 JcamExport 一致）。"""
    bits = []
    for row in rgb.reshape(-1, 3):
        for v in row:
            bits.append(int(v) & 0x3FF)
    out = bytearray()
    acc = 0
    nbits = 0
    for b in bits:
        acc |= b << nbits
        nbits += 10
        while nbits >= 8:
            out.append(acc & 0xFF)
            acc >>= 8
            nbits -= 8
    if nbits:
        out.append(acc & 0xFF)
    return bytes(out)


def build_dng(pixels: bytes) -> bytes:
    # 渐变色：左上暗、右下亮，含中性灰与彩色区块
    y, x = np.mgrid[0:H, 0:W]
    r = (x / W * 1023).astype(np.int32)
    g = (y / H * 1023).astype(np.int32)
    b = ((x + y) / (W + H) * 1023).astype(np.int32)
    rgb = np.stack([r, g, b], axis=-1)

    name = b"GalleryAI JTL Linear sRGB\x00"
    matrix = [3240454, -1537139, -498531, -969266, 1876011, 41556, 55643, -204026, 1057225]
    rational = []
    for m in matrix:
        rational += [m, 1_000_000]

    def nums(tag, typ, vals):
        size = {3: 2, 4: 4, 5: 4, 10: 4}.get(typ, 1)
        fmt = {1: "B", 3: "H", 4: "I", 5: "I", 10: "i"}[typ]
        count = len(vals) // 2 if typ in (5, 10) else len(vals)
        data = b"".join(struct.pack("<" + fmt, v) for v in vals)
        return (tag, typ, count, data)

    fields = [
        nums(256, 4, [W]), nums(257, 4, [H]), nums(258, 3, [10, 10, 10]),
        nums(259, 3, [1]), nums(262, 3, [34892]), nums(273, 4, [0]), nums(274, 3, [1]),
        nums(277, 3, [3]), nums(278, 4, [H]), nums(279, 4, [len(pixels)]), nums(284, 3, [1]),
        (50706, 1, 4, bytes([1, 4, 0, 0])), (50707, 1, 4, bytes([1, 1, 0, 0])),
        (50708, 2, len(name), name),
        nums(50717, 4, [1023, 1023, 1023]), nums(50721, 10, rational),
        nums(50728, 5, [1, 1, 1, 1, 1, 1]), nums(50778, 3, [21]),
    ]
    inline_end = 8 + 2 + len(fields) * 12 + 4
    footer = sum((len(f[3]) + 1) & ~1 for f in fields if len(f[3]) > 4)
    head = bytearray(inline_end + footer)
    struct.pack_into("<2sHI", head, 0, b"II", 42, 8)
    struct.pack_into("<H", head, 8, len(fields))
    aux = inline_end
    pos = 10
    for tag, typ, count, data in fields:
        struct.pack_into("<HHI", head, pos, tag, typ, count)
        if tag == 273:
            struct.pack_into("<I", head, pos + 8, len(head))
        elif len(data) <= 4:
            head[pos + 8:pos + 12] = data.ljust(4, b"\x00")
        else:
            struct.pack_into("<I", head, pos + 8, aux)
            head[aux:aux + len(data)] = data
            aux += (len(data) + 1) & ~1
        pos += 12
    return bytes(head) + pixels


def main() -> None:
    y, x = np.mgrid[0:H, 0:W]
    rgb = np.stack([(x / W * 1023), (y / H * 1023), ((x + y) / (W + H) * 1023)], axis=-1).astype(np.int32)
    expected = ((W * 30 + 7) // 8) * H
    pixels = pack10(rgb)
    print(f"packed {len(pixels)} bytes, expected {expected}")
    assert len(pixels) == expected, "packing mismatch"
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_bytes(build_dng(pixels))
    print(f"wrote {OUT} ({OUT.stat().st_size} bytes)")

    import rawpy
    try:
        with rawpy.imread(str(OUT)) as raw:
            print("rawpy opened:", raw.sizes.width, raw.sizes.height, "filters", raw.raw_pattern is not None)
            out = raw.postprocess(gamma=(1, 1), no_auto_bright=True, output_bps=8, output_color=rawpy.ColorSpace.sRGB)
            print("postprocess ok", out.shape, "mean", float(out.mean()), "min", int(out.min()), "max", int(out.max()))
    except Exception as exc:  # noqa: BLE001
        print("rawpy FAILED:", type(exc).__name__, exc)


if __name__ == "__main__":
    main()
