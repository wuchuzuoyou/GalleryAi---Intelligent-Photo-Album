#!/usr/bin/env python3
"""把 F:/HNCS 烘好的 17 套 HNCS look 注册进 App 内置 LUT 目录（一条龙）。

定位（2026-09-28 实测裁决，见 F:/HNCS/lutpack/v1/cube33/report.md 与决策区）：
  - HNCS look = Lab L 通道 1D 管线 + CLAHE（多数套）——CLAHE 是内容自适应，
    33³ 拼图对「格网图 CLAHE」的编码在真实照片上 ΔE00 p95 ≈ 12–19（不可接受）；
    纯静态段（video / pro_neg_std）也有 33³ 插值地板（RGB max 5/255）。
  - 因此 HNCS 全部 look 在 App 内走 **pipeline JSON 快速路径**（HncsPipeline.apply，
    256 级 1D LUT + 真 CLAHE，位级闭环），LutProfile.hncsLook 字段标记该变体；
  - 33³ 拼图 PNG 仍照常打包（asset/assetSha1 校验链完整、缩略资产在场），
    但不承担 HNCS 处理。

v2 扩容（2026-10-03）：新增 population-fit 6 品牌（olympus/panasonic/pentax/
phaseone/ricoh_gr/sigma）+ 富士 4 预设（provia/classic_chrome_v2/nostalgic_neg_v3/
pro_neg_std），管线 JSON 与位级自验见 lutpack/v1/validation/report_v2_more_looks.md，
cube33 母料见 scripts/bake_cube33_v2.py。

流程：
  1. scan_luts.py  实测画像（F:/HNCS/lutpack/v1/cube33 → outputs/lut-analysis-hncs）
  2. 生成 7 条 lib 条目（画像字段全实测；强度公式与 make_shortlist 同口径）
     幂等合并进 outputs/lut-analysis/lut_library.json
  3. 拼图（8bit）+ 幂等合并 tiles/manifest.json
  4. gen_kotlin.py 重生成 LutCatalog.kt
  5. PNG 安装进 feature/composition/src/main/assets/luts/
"""

from __future__ import annotations

import json
import pathlib
import shutil
import subprocess
import sys

import numpy as np

ROOT = pathlib.Path(__file__).resolve().parents[2]      # GalleryAI 工程根
TOOLS = ROOT / "tools" / "lut"
sys.path.insert(0, str(TOOLS))

from cube_io import read_cube                            # noqa: E402
from lut_pack import quantize, tile_png                  # noqa: E402
from PIL import Image                                    # noqa: E402

HNCS_CUBE_ROOT = pathlib.Path("F:/HNCS/lutpack/v1/cube33")
SCAN_OUT = ROOT / "outputs/lut-analysis-hncs"
LIB = ROOT / "outputs/lut-analysis/lut_library.json"
TILES_DIR = ROOT / "outputs/lut-analysis/tiles"
ASSETS_LUTS = ROOT / "feature/composition/src/main/assets/luts"

# 固定映射：不参与打分（HNCS 是自研 look 全量收录；tier 仅供参考）
LOOKS = [
    {"cube": "hasselblad_hncs",         "id": "hncs_hasselblad",          "name": "哈苏 HNCS",
     "scene": "GENERAL",     "intent": "哈苏自然色彩：细腻中间调、真实肤色"},
    {"cube": "hasselblad_hncs_learned", "id": "hncs_hasselblad_learned",  "name": "哈苏 HNCS·学得",
     "scene": "GENERAL",     "intent": "population 学得的 HNCS 变体，影调更浓"},
    {"cube": "hasselblad_hncs_video",   "id": "hncs_hasselblad_video",    "name": "哈苏 HNCS·视频",
     "scene": "GENERAL",     "intent": "无 CLAHE 的视频向 HNCS，影调平顺"},
    {"cube": "fuji_classic_chrome",     "id": "hncs_fuji_classic_chrome", "name": "富士 经典负片",
     "scene": "STREET",      "intent": "Classic Chrome 胶片质感，人文街拍"},
    {"cube": "fuji_pro_neg_hi",         "id": "hncs_fuji_pro_neg_hi",     "name": "富士 Pro Neg·Hi",
     "scene": "PORTRAIT",    "intent": "高对比负片人像，饱和度 +10%"},
    {"cube": "leica_look",              "id": "hncs_leica",               "name": "徕卡",
     "scene": "STREET",      "intent": "徕卡 look：暗部沉稳、影调厚重"},
    {"cube": "nikon_look",              "id": "hncs_nikon",               "name": "尼康",
     "scene": "LANDSCAPE",   "intent": "尼康 look：通透锐利、风光向"},
    # ---- v2 扩容（2026-10-03）：population-fit 6 品牌 + 富士 4 预设 ----
    {"cube": "fuji_provia",             "id": "hncs_fuji_provia",         "name": "富士 Provia",
     "scene": "GENERAL",     "intent": "富士标准正片：均衡通用、色彩克制"},
    {"cube": "fuji_classic_chrome_v2",  "id": "hncs_fuji_cc_v2",          "name": "富士 经典负片 v2",
     "scene": "STREET",      "intent": "经典负片修正版：更准的高光与肤色"},
    # 注：fuji_nostalgic_neg_v3 与 classic_chrome_v2 管线逐位相同（上游网格搜索
    # 均收敛到 toe=0.0/shoulder=0.82/wp=1.0/clip=1.25），装机裁重避免重复芯片；
    # provia 保留（同曲线但 CLAHE clip=3.0，局部对比是真差异）。
    {"cube": "fuji_pro_neg_std",        "id": "hncs_fuji_pro_neg_std",    "name": "富士 Pro Neg·Std",
     "scene": "PORTRAIT",    "intent": "低对比影棚负片人像，输入预降饱和"},
    {"cube": "olympus_look",            "id": "hncs_olympus",             "name": "奥林巴斯",
     "scene": "STREET",      "intent": "奥巴直出色：清新通透、蓝调明快"},
    {"cube": "panasonic_look",          "id": "hncs_panasonic",           "name": "松下",
     "scene": "PORTRAIT",    "intent": "松下 L 系色调：电影感、沉稳偏暖"},
    {"cube": "pentax_look",             "id": "hncs_pentax",              "name": "宾得",
     "scene": "LANDSCAPE",   "intent": "宾得绿：温和胶片感、自然风光"},
    {"cube": "phaseone_look",           "id": "hncs_phaseone",            "name": "飞思",
     "scene": "PORTRAIT",    "intent": "中画幅质感：平滑过渡、影调细腻"},
    {"cube": "ricoh_gr_look",           "id": "hncs_ricoh_gr",            "name": "理光 GR",
     "scene": "STREET",      "intent": "GR 街拍风：高对比、快 snap 质感"},
    {"cube": "sigma_look",              "id": "hncs_sigma",               "name": "适马",
     "scene": "LANDSCAPE",   "intent": "Foveon 质感：色彩浓郁、细节锐利"},
    # ---- v3 扩容（2026-10-04）：Canon + Sony，12 品牌全覆盖 ----
    {"cube": "canon_look",              "id": "hncs_canon",               "name": "佳能",
     "scene": "GENERAL",     "intent": "佳能直出：肤色红润、影调扎实"},
    {"cube": "sony_look",               "id": "hncs_sony",                "name": "索尼",
     "scene": "GENERAL",     "intent": "索尼直出：通透中性、风光清冽"},
    {"cube": "sony_a7v_learned_v2",     "id": "hncs_sony_a7v",            "name": "索尼 a7V·学得",
     "scene": "STREET",      "intent": "a7V raw+jpeg 学得影调（PAVA 单调修正）"},
    {"cube": "sony_a7rvi_learned_v2",   "id": "hncs_sony_a7rvi",          "name": "索尼 a7R VI·学得",
     "scene": "LANDSCAPE",   "intent": "a7R VI 学得影调，高解析风光向"},
]


def _f(p, k, d=0.0):
    return float(p.get(k, d))


def strength_from_profile(p) -> tuple[float, float]:
    """与 make_shortlist.py P0-3 口径（方案 H3）严格同一公式。"""
    aggr = max(abs(_f(p, "contrast_gain")) / 0.15,
               abs(_f(p, "sat_gain")) / 0.35,
               abs(_f(p, "color_warmth")) / 0.10,
               abs(_f(p, "cast_green")) / 0.10,
               _f(p, "skin_de") / 10.0,
               abs(_f(p, "shadow_lift")) / 0.18,
               abs(_f(p, "highlight_roll")) / 0.25)
    max_strength = float(np.clip(0.9 / (0.5 + aggr), 0.5, 1.0))
    return round(aggr, 3), round(max_strength, 3)


def main() -> int:
    # ---- 1. 画像（实测）
    if not (SCAN_OUT / "lut_registry.json").exists():
        print("[1/5] scan_luts.py 实测画像…")
        subprocess.run([sys.executable, str(TOOLS / "scan_luts.py"),
                        str(HNCS_CUBE_ROOT), "-o", str(SCAN_OUT)],
                       cwd=str(ROOT), check=True)
    reg = json.loads((SCAN_OUT / "lut_registry.json").read_text(encoding="utf-8"))
    by_rel = {r["rel"]: r for r in reg["records"]}
    print(f"[1/5] registry: {len(by_rel)} 条")

    # ---- 2. lib 条目 + 幂等合并
    entries = []
    for spec in LOOKS:
        rec = by_rel.get(spec["cube"] + ".cube")
        if rec is None:
            raise SystemExit(f"registry 缺 {spec['cube']}.cube")
        p = rec["profile"]
        aggr, max_strength = strength_from_profile(p)
        entries.append({
            "id": spec["id"],
            "displayName": spec["name"],
            "scene": spec["scene"],
            "intent": spec["intent"],
            "source": rec["rel"],
            "sourceSha1": rec["data_hash"],
            "hncsLook": spec["cube"],
            "note": f"{spec['intent']}；来源：HNCS {spec['cube']}（MIT，自研烘焙）",
            "warmthShift": round(_f(p, "color_warmth"), 4),
            "castGreen": round(_f(p, "cast_green"), 4),
            "saturationGain": round(_f(p, "sat_gain"), 4),
            "contrastGain": round(_f(p, "contrast_gain"), 4),
            "liftShadow": round(_f(p, "shadow_lift"), 4),
            "rollHighlight": round(_f(p, "highlight_roll"), 4),
            "skinDe": round(_f(p, "skin_de"), 2),
            "skinSafe": round(float(np.clip(1.0 - _f(p, "skin_de") / 20.0, 0.0, 1.0)), 3),
            "monoIndex": round(_f(p, "mono_index"), 3),
            "monoSafe": _f(p, "mono_index") < 0.2,
            "hueAffinity": round(_f(p, "hue_affinity"), 1),
            "hueAffinityGain": round(_f(p, "hue_affinity_gain"), 3),
            "aggressiveness": aggr,
            "maxStrength": max_strength,
            "defaultStrength": round(min(max_strength, 0.7), 3),
            "tags": rec.get("tags", []),
            "tier": rec.get("tier"),
            "version": 1,
        })
    lib_data = json.loads(LIB.read_text(encoding="utf-8"))
    kept = [l for l in lib_data["luts"] if not l["id"].startswith("hncs_")]
    lib_data["luts"] = kept + entries
    lib_data["count"] = len(lib_data["luts"])
    LIB.write_text(json.dumps(lib_data, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"[2/5] lut_library.json: {len(kept)}+{len(entries)} = {lib_data['count']} 项")

    # ---- 3. 拼图 + manifest 幂等
    TILES_DIR.mkdir(parents=True, exist_ok=True)
    mpath = TILES_DIR / "manifest.json"
    manifest = json.loads(mpath.read_text(encoding="utf-8")) if mpath.exists() else {"luts": []}
    mtiles = {t["id"]: t for t in manifest["luts"]}
    import hashlib
    for spec, item in zip(LOOKS, entries):
        cube = read_cube(HNCS_CUBE_ROOT / (spec["cube"] + ".cube"))
        q = quantize(cube, 8)
        png = tile_png(q, 8)
        out = TILES_DIR / f"{spec['id']}.png"
        png.save(out)
        sha = hashlib.sha1(out.read_bytes()).hexdigest()[:16]
        mtiles[spec["id"]] = {"id": spec["id"], "tile": f"{spec['id']}.png",
                              "tileSha1": sha, "bits": 8}
        print(f"[3/5] tile {spec['id']}.png  sha1={sha}")
    manifest["luts"] = list(mtiles.values())
    mpath.write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")

    # ---- 4. 重生成 LutCatalog.kt
    print("[4/5] gen_kotlin.py 重生成 LutCatalog…")
    subprocess.run([sys.executable, str(TOOLS / "gen_kotlin.py")],
                   cwd=str(ROOT), check=True)

    # ---- 5. 安装 PNG
    ASSETS_LUTS.mkdir(parents=True, exist_ok=True)
    for spec in LOOKS:
        shutil.copy2(TILES_DIR / f"{spec['id']}.png", ASSETS_LUTS / f"{spec['id']}.png")
    print(f"[5/5] 安装 {len(LOOKS)} 张拼图 → {ASSETS_LUTS}")
    print("完成。下一步：拷 pipeline JSON 进 assets/hncs_pipeline/、编译、真机验证。")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
