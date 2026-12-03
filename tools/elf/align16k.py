"""给预编译 .so 做 16 KB 页对齐（Android 15+ 16 KB page 设备要求）。

Android 的 linkers 在 16 KB 页上要求：
  * 每个 PT_LOAD 的 p_align >= 0x4000
  * 且 p_vaddr ≡ p_offset (mod 0x4000)   ← 只改 p_align 不够

第三方库（Chaquopy / OpenCV / freetype）无法用 NDK 重链接，这里按"保持 vaddr 不变、
在 LOAD 之间插入 0 填充让 offset 追上 vaddr"的方式重排：代码与数据地址全不变，
只是文件布局变化，因此不会有重定位风险。

用法：
  python tools/elf/align16k.py --check DIR
  python tools/elf/align16k.py --in SRC_DIR --out DST_DIR
"""
from __future__ import annotations

import argparse
import shutil
import struct
import sys
from pathlib import Path

PAGE = 0x4000
PT_LOAD = 1


def parse(path: Path) -> dict:
    data = bytearray(path.read_bytes())
    if data[:4] != b"\x7fELF" or data[4] != 2 or data[5] != 1:
        raise ValueError(f"{path.name}: not ELF64 little-endian")
    e_phoff = struct.unpack_from("<Q", data, 0x20)[0]
    e_shoff = struct.unpack_from("<Q", data, 0x28)[0]
    e_phentsize = struct.unpack_from("<H", data, 0x36)[0]
    e_phnum = struct.unpack_from("<H", data, 0x38)[0]
    e_shentsize = struct.unpack_from("<H", data, 0x3A)[0]
    e_shnum = struct.unpack_from("<H", data, 0x3C)[0]
    phdrs = []
    for i in range(e_phnum):
        at = e_phoff + i * e_phentsize
        p_type, p_flags, p_off, p_vaddr, p_paddr, p_filesz, p_memsz, p_align = struct.unpack_from(
            "<IIQQQQQQ", data, at)
        phdrs.append(dict(at=at, type=p_type, offset=p_off, vaddr=p_vaddr, filesz=p_filesz,
                          memsz=p_memsz, align=p_align))
    shdrs = []
    for i in range(e_shnum):
        at = e_shoff + i * e_shentsize
        sh_name, sh_type, sh_flags, sh_addr, sh_off, sh_size = struct.unpack_from("<IIQQQQ", data, at)
        shdrs.append(dict(at=at, offset=sh_off, type=sh_type))
    return dict(data=data, e_shoff=e_shoff, e_shentsize=e_shentsize, e_shnum=e_shnum,
                phdrs=phdrs, shdrs=shdrs)


def status(path: Path) -> tuple[bool, list[str]]:
    info = parse(path)
    notes = []
    ok = True
    for p in info["phdrs"]:
        if p["type"] != PT_LOAD:
            continue
        if p["align"] < PAGE:
            ok = False
            notes.append(f"align={p['align']:#x}")
        if (p["vaddr"] - p["offset"]) % PAGE != 0:
            ok = False
            notes.append(f"congruence off={p['offset']:#x} vaddr={p['vaddr']:#x}")
    return ok, notes


def align_file(src: Path, dst: Path) -> bool:
    info = parse(src)
    data: bytearray = info["data"]
    loads = sorted((p for p in info["phdrs"] if p["type"] == PT_LOAD), key=lambda p: p["vaddr"])

    inserts: list[tuple[int, int]] = []
    shift = 0
    for p in loads:
        rebased = p["offset"] + shift
        rem = (p["vaddr"] - rebased) % PAGE
        if rem:
            inserts.append((p["offset"], rem))
            shift += rem
        p["new_offset"] = rebased + rem

    if not inserts and all(p["align"] >= PAGE for p in loads):
        shutil.copy2(src, dst)
        return False

    # 重建文件：在原始 offset 处插入 0 填充
    out = bytearray()
    cursor = 0
    total = 0
    for pos, delta in sorted(inserts):
        out += data[cursor:pos]
        out += b"\x00" * delta
        cursor = pos
        total += delta
    out += data[cursor:]

    def new_offset(old: int) -> int:
        return old + sum(d for pos, d in inserts if old >= pos)

    # program headers：LOAD 用重算值，其余按插入点平移；phdr 表本身在第一个插入点之前，位置不变
    for p in info["phdrs"]:
        off = p["new_offset"] if p["type"] == PT_LOAD else new_offset(p["offset"])
        struct.pack_into("<Q", out, p["at"] + 8, off)
        if p["type"] == PT_LOAD:
            struct.pack_into("<Q", out, p["at"] + 48, PAGE)  # p_align

    # section headers：表整体后移 total，逐项 offset 同样平移
    if info["e_shoff"]:
        new_shoff = info["e_shoff"] + total
        struct.pack_into("<Q", out, 0x28, new_shoff)
        for i, s in enumerate(info["shdrs"]):
            at_new = new_shoff + i * info["e_shentsize"]
            if s["type"] == 8:  # SHT_NOBITS 不占文件
                continue
            struct.pack_into("<Q", out, at_new + 24, new_offset(s["offset"]))

    dst.write_bytes(out)
    return True


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", type=Path)
    ap.add_argument("--in", dest="src", type=Path)
    ap.add_argument("--out", dest="dst", type=Path)
    args = ap.parse_args()

    if args.check:
        bad = 0
        total = 0
        for f in sorted(args.check.glob("*.so")):
            total += 1
            ok, notes = status(f)
            if not ok:
                bad += 1
                print(f"  {f.name}: {', '.join(notes)}")
        print(f"total={total} misaligned={bad}")
        sys.exit(0 if bad == 0 else 1)

    if not (args.src and args.dst):
        ap.error("need --in and --out")
    args.dst.mkdir(parents=True, exist_ok=True)
    changed = 0
    for f in sorted(args.src.glob("*.so")):
        ok, _ = status(f)
        if ok:
            shutil.copy2(f, args.dst / f.name)
            continue
        if align_file(f, args.dst / f.name):
            changed += 1
        print(f"aligned {f.name}")
    print(f"changed={changed}")


if __name__ == "__main__":
    main()
