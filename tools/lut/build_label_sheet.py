#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""真值集极速标注:把「一张图 × 12 个候选 LUT」渲染成一张拼图,照着敲一行字即可。

## 为什么要有这个工具(vc185 / 规划 §2.1)
`benchmark_set/labels.json` 一直是 24 条空壳(`good`/`ok` 全空),导致
`minMatch` / `lambda` / `rejectDelta` 这些阈值**无法被证伪**,只能拍脑袋调。
而"对着 JSON 从 80 个英文 id 里盲填"这件事人根本做不到 —— 大脑记不住
每个 LUT 套在这张图上的具体长相。

所以把顺序倒过来:**先看图,再报编号**。脚本负责
  1. 为每张图挑 12 个有代表性的候选(规则 Top-5 + HNCS + 冷暖胶片 + 黑白 + 负样本);
  2. 按各 LUT 的 `defaultStrength`(App 的默认强度)渲染,和真机观感一致;
  3. 拼成 4×4:左上角是原图,其余 12 格编号 1~12;
  4. 打印一行标注模板,用户只需补 `g:`(很好) / `o:`(能用) / `v:`(翻车)。

## 用法
    python tools/lut/build_label_sheet.py                    # 24 张基准图
    python tools/lut/build_label_sheet.py --cell 260 --imgs 8
    python tools/lut/build_label_sheet.py --add-dir D:/新增图 # 扩到 36 张
    python tools/lut/build_label_sheet.py --apply annotations.txt

标注文件格式(每行一张图,可以只写一部分):

    img_00: g:1,4,7  o:2,5  v:9,12
    img_01: g:3 o:1,6

`--apply` 会把它合并进 `benchmark_set/labels.json`(只覆盖写到的字段)。
"""

from __future__ import annotations

import argparse
import json
import pathlib
import random
import sys

import numpy as np
from PIL import Image, ImageDraw, ImageFont

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))

from cube_io import read_cube                                   # noqa: E402
from lut_reference import apply_with_strength                    # noqa: E402

LIB = pathlib.Path("outputs/lut-analysis/lut_library.json")
BENCH = pathlib.Path("benchmark_set")
LABELS = BENCH / "labels.json"
OUT = pathlib.Path("outputs/lut-labels")

FONT_CANDIDATES = [
    r"C:\Windows\Fonts\msyh.ttc",
    r"C:\Windows\Fonts\msyhbd.ttc",
    r"C:\Windows\Fonts\simhei.ttf",
]
SLOTS = 12
COLS = 4                      # 4 列 × 4 行 = 原图 + 12 候选
BG = (24, 24, 27)
FG = (235, 235, 235)
HINT = (150, 200, 255)
NUM = (255, 214, 102)


def load_font(size: int):
    for p in FONT_CANDIDATES:
        if pathlib.Path(p).exists():
            try:
                return ImageFont.truetype(p, size)
            except OSError:
                continue
    return ImageFont.load_default()


def to_np(img: Image.Image) -> np.ndarray:
    return np.asarray(img.convert("RGB"), dtype=np.float32) / 255.0


def to_img(arr: np.ndarray) -> Image.Image:
    return Image.fromarray(
        np.clip(arr * 255.0 + 0.5, 0, 255).astype(np.uint8), "RGB"
    )


# ---------------------------------------------------------------- LUT 采样

ASSETS = pathlib.Path("feature/composition/src/main/assets/luts")


def load_png_lut(lut_id: str) -> tuple[np.ndarray, int]:
    """读打包后的 33³ 拼图资产(与 App 运行时同一份文件)。

    布局:宽 = size²、高 = size,列 = `g*size + r`、行 = `b`;RGBA 8-bit。
    返回 `cube[r][g][b][c]`,即按 RGB 轴排好序的查找表。
    """
    p = ASSETS / f"{lut_id}.png"
    im = Image.open(p).convert("RGB")
    a = np.asarray(im, dtype=np.float32) / 255.0
    size = im.height
    cube = np.zeros((size, size, size, 3), dtype=np.float32)
    for b in range(size):
        row = a[b].reshape(size, size, 3)          # [g][r]
        cube[:, :, b, :] = row.transpose(1, 0, 2)  # → [r][g][b]
    return cube, size


def apply_cube_np(cube: np.ndarray, size: int, rgb: np.ndarray,
                  strength: float) -> np.ndarray:
    """三线性采样 + 编码域强度混合(与 LutApply.applyRgbInPlace 同口径)。"""
    n1 = size - 1
    t = np.clip(rgb, 0.0, 1.0) * n1
    i0 = np.floor(t).astype(np.int32)
    i1 = np.minimum(i0 + 1, n1)
    f = t - i0
    r0, g0, b0 = i0[..., 0], i0[..., 1], i0[..., 2]
    r1, g1, b1 = i1[..., 0], i1[..., 1], i1[..., 2]
    fr, fg, fb = f[..., 0], f[..., 1], f[..., 2]

    def at(ri, gi, bi):
        return cube[ri, gi, bi]

    c00 = at(r0, g0, b0) + (at(r1, g0, b0) - at(r0, g0, b0)) * fr[..., None]
    c01 = at(r0, g1, b0) + (at(r1, g1, b0) - at(r0, g1, b0)) * fr[..., None]
    c10 = at(r0, g0, b1) + (at(r1, g0, b1) - at(r0, g0, b1)) * fr[..., None]
    c11 = at(r0, g1, b1) + (at(r1, g1, b1) - at(r0, g1, b1)) * fr[..., None]
    c0 = c00 + (c01 - c00) * fg[..., None]
    c1 = c10 + (c11 - c10) * fg[..., None]
    out = c0 + (c1 - c0) * fb[..., None]
    out = np.clip(out, 0.0, 1.0)
    if strength >= 1.0:
        return out
    return rgb + (out - rgb) * strength


# ---------------------------------------------------------------- 候选挑选

def pick_bundle(img_id: str, luts: list[dict], hint: list[str]) -> list[dict]:
    """为一张图挑 12 个候选。规则固定 + 不重复,同一张图每次跑结果一致。"""
    by_id = {x["id"]: x for x in luts}
    picked: list[dict] = []
    seen: set[str] = set()

    def take(lut: dict | None) -> None:
        if lut is None:
            return
        if lut["id"] in seen:
            return
        seen.add(lut["id"])
        picked.append(lut)

    # 1) 规则给出的 Top-5(标注的意义就是复核规则,必须包含它自己选的)
    for lid in hint[:5]:
        take(by_id.get(lid))

    rng = random.Random(f"pick-{img_id}")          # 稳定随机:换机器同结果
    rest = [x for x in luts if x["id"] not in seen]

    # 2) HNCS 代表两款:一套「还原」、一套「风格」(HNCS 是默认首推流派)
    hncs = [x for x in rest if x["id"].startswith("hncs_")]
    if hncs:
        take(rng.choice([x for x in hncs if "learned" in x["id"] or "hasselblad" in x["id"]] or hncs))
    hncs2 = [x for x in rest if x["id"].startswith("hncs_")]
    if hncs2:
        take(rng.choice(hncs2))

    # 3) 冷暖胶片各一款:取画像里偏暖/偏冷最极端的(保证拼图有对照组)
    rest = [x for x in luts if x["id"] not in seen]
    if rest:
        take(max(rest, key=lambda x: x["warmthShift"]))
        rest = [x for x in luts if x["id"] not in seen]
        take(min(rest, key=lambda x: x["warmthShift"]))

    # 4) 黑白一款(monoIndex≈0 的三条里轮换,顺序随图变)
    monos = [x for x in luts if x["monoIndex"] < 0.25]
    if monos:
        take(monos[rng.randrange(len(monos))])

    # 5) 负样本一款:饱和最高、攻击性最强的那些,大概率"套上去就毁图"
    rest = [x for x in luts if x["id"] not in seen]
    if rest:
        take(max(rest, key=lambda x: (x["saturationGain"], x["aggressiveness"])))

    # 6) 不够 12 个就随机补(去重),保证网格永远是满的
    while len(picked) < SLOTS:
        rest = [x for x in luts if x["id"] not in seen]
        if not rest:
            break
        take(rng.choice(rest))

    return picked[:SLOTS]


# ---------------------------------------------------------------- 渲染

def render_sheet(photo: pathlib.Path, bundle: list[dict], root: pathlib.Path,
                 cell: int) -> Image.Image:
    src = Image.open(photo).convert("RGB")
    # 每格统一 cell×cell(contain + 居中补边):竖图横图混在一起时拼图尺寸也一致,
    # 且不像 center-crop 那样把人物头部/边缘裁掉。
    scale = cell / max(src.size)
    src = src.resize(
        (max(1, int(src.width * scale)), max(1, int(src.height * scale))),
        Image.LANCZOS,
    )
    cw, ch = src.size
    base = to_np(src)

    cells: list[tuple[str, np.ndarray, str]] = [("原图", base, "")]
    for i, lut in enumerate(bundle, start=1):
        strength = float(lut.get("defaultStrength") or 0.7)
        if (ASSETS / f"{lut['id']}.png").exists():
            cube, size = load_png_lut(lut["id"])
            arr = apply_cube_np(cube, size, base, strength)
        else:
            # 兜底:没有打包资产时退回原始 .cube(口径一致,只是慢)
            cube = read_cube(root / lut["source"])
            arr = apply_with_strength(cube, base, strength)
        cells.append((lut["displayName"], arr, f"{i}"))

    label_h, pad = 34, 10
    rows = (len(cells) + COLS - 1) // COLS
    W = COLS * cell + (COLS + 1) * pad
    H = rows * (cell + label_h) + (rows + 1) * pad
    canvas = Image.new("RGB", (W, H), BG)
    draw = ImageDraw.Draw(canvas)
    f_name = load_font(17)
    f_num = load_font(30)
    off_x = (cell - cw) // 2
    off_y = (cell - ch) // 2

    for idx, (name, arr, num) in enumerate(cells):
        r, c = divmod(idx, COLS)
        x = pad + c * (cell + pad)
        y = pad + r * (cell + label_h + pad)
        canvas.paste(to_img(arr), (x + off_x, y + off_y))
        if num:
            # 编号画在左上角:标注时眼睛不用来回找
            draw.rectangle([x, y, x + 38, y + 42], fill=(0, 0, 0))
            draw.text((x + 8, y + 4), num, fill=NUM, font=f_num)
        draw.text((x + 3, y + cell + 6), name,
                  fill=HINT if idx == 0 else FG, font=f_name)
    return canvas


# ---------------------------------------------------------------- 标注回写

def apply_annotations(path: pathlib.Path, sheets: dict[str, list[str]]) -> int:
    """把 `img_00: g:1,4 o:2,5` 这类行合并进 labels.json。返回生效条目数。"""
    labels = json.loads(LABELS.read_text(encoding="utf-8")) if LABELS.exists() else {}
    touched = 0
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        if ":" not in line:
            print(f"[跳过] 无法解析:{line}")
            continue
        img_id, body = line.split(":", 1)
        img_id = img_id.strip()
        slots = sheets.get(img_id)
        if slots is None:
            print(f"[跳过] {img_id} 不在这批拼图里")
            continue
        bucket: dict[str, list[str]] = {"good": [], "ok": [], "veto": []}
        key_map = {"g": "good", "o": "ok", "v": "veto"}
        buf = ""
        cur = None
        for ch in body + " ":
            low = ch.lower()
            if low in key_map and (cur is None or not buf.strip().isdigit()):
                cur = key_map[low]
                buf = ""
            elif ch.isdigit():
                buf += ch
            elif ch in ",，、":
                if cur and buf:
                    bucket[cur].append(buf)
                buf = ""
            elif ch == " ":
                if cur and buf:
                    bucket[cur].append(buf)
                buf = ""
        for k, nums in bucket.items():
            ids = []
            for n in nums:
                i = int(n)
                if 1 <= i <= len(slots):
                    ids.append(slots[i - 1])
                else:
                    print(f"[跳过] {img_id} 槽位 {i} 越界")
            bucket[k] = sorted(set(ids))
        entry = labels.setdefault(img_id, {})
        entry.setdefault("_file", entry.get("_file", f"{img_id}.jpg"))
        for k, v in bucket.items():
            if v:
                entry[k] = v
        entry["_labeler"] = "human"
        touched += 1
    LABELS.write_text(json.dumps(labels, ensure_ascii=False, indent=1), encoding="utf-8")
    return touched


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--cell", type=int, default=300, help="每格边长(px)")
    ap.add_argument("--imgs", type=int, default=0, help="只做前 N 张(0 = 全部)")
    ap.add_argument("--add-dir", action="append", default=[], help="追加图片目录(扩样本)")
    ap.add_argument("--apply", help="把标注文件合并进 labels.json")
    ap.add_argument("--out", default=str(OUT))
    args = ap.parse_args()

    lib = json.loads(LIB.read_text(encoding="utf-8"))
    root = pathlib.Path(lib["generatedFrom"])
    luts = lib["luts"]
    labels = json.loads(LABELS.read_text(encoding="utf-8")) if LABELS.exists() else {}
    out = pathlib.Path(args.out)

    # ---- 回写模式 ----
    if args.apply:
        index_path = out / "index.json"
        if not index_path.exists():
            print(f"没有 {index_path},先跑一次出图")
            return 1
        sheets = json.loads(index_path.read_text(encoding="utf-8"))
        n = apply_annotations(pathlib.Path(args.apply), sheets)
        print(f"已合并 {n} 条标注 → {LABELS}")
        return 0

    photos: list[pathlib.Path] = sorted(BENCH.glob("*.jpg"))
    for d in args.add_dir:
        photos += sorted(pathlib.Path(d).glob("*.jpg"))
    if args.imgs:
        photos = photos[: args.imgs]
    if not photos:
        print("没有图片")
        return 1

    out.mkdir(parents=True, exist_ok=True)
    index: dict[str, list[str]] = {}
    print(f"共 {len(photos)} 张;每张 12 个候选(左上角为原图)\n")
    for photo in photos:
        img_id = photo.stem
        hint = (labels.get(img_id) or {}).get("_hintTop8") or []
        bundle = pick_bundle(img_id, luts, hint)
        if len(bundle) < SLOTS:
            print(f"[跳过] {img_id} 候选不足")
            continue
        sheet = render_sheet(photo, bundle, root, args.cell)
        p = out / f"sheet-{img_id}.png"
        sheet.save(p)
        index[img_id] = [x["id"] for x in bundle]
        print(f"已写 {p}  {sheet.size[0]}x{sheet.size[1]}")

    (out / "index.json").write_text(
        json.dumps(index, ensure_ascii=False, indent=1), encoding="utf-8"
    )

    print("\n" + "=" * 66)
    print("标注模板(照着删改,存成 annotations.txt 后 --apply):")
    print("  g: = 很好(会愿意用)  o: = 能用  v: = 翻车(坚决不用)")
    print("=" * 66)
    for img_id in index:
        print(f"{img_id}: g:   o:   v:   ")
    print(f"\n槽位 → LUT id 的对应关系在 {out / 'index.json'}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
