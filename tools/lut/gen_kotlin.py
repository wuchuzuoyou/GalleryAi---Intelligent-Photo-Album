#!/usr/bin/env python3
"""从 lut_library.json 生成 Kotlin 目录文件 LutCatalog.kt。

为什么生成源码而不是运行时解析 JSON：
  1. 运行时不读 JSON、不解析、不校验——少一层失败点；
  2. 编译期就能发现字段改名、枚举值写错；
  3. 与 Python 侧的分析结果天然一致（同一个数据源生成）。

用法：
    python tools/lut/gen_kotlin.py
    python tools/lut/gen_kotlin.py --out feature/composition/src/main/java/com/galleryai/composition/engine/lut/LutCatalog.kt
"""

from __future__ import annotations

import argparse
import json
import pathlib
import re

LIB = pathlib.Path("outputs/lut-analysis/lut_library.json")
TILES = pathlib.Path("outputs/lut-analysis/tiles/manifest.json")
DEF_OUT = "feature/composition/src/main/java/com/galleryai/composition/engine/lut/LutCatalog.kt"

HEADER = '''package com.galleryai.composition.engine.lut

import com.galleryai.composition.engine.SceneType

/**
 * 内置 LUT 目录 —— **由 tools/lut/gen_kotlin.py 生成，不要手改**。
 *
 * 生成源：outputs/lut-analysis/lut_library.json
 * 画像数据来自 tools/lut/scan_luts.py 的探针实测，不是人工填的估算值。
 *
 * 改库的流程：换 LUT / 改槽位规则 → 重跑 scan_luts.py → make_shortlist.py
 * → lut_pack.py → gen_kotlin.py，然后把 assets/luts 里的拼图一起更新。
 * sourceSha1 是母 .cube 的内容指纹：拼图必须与它同批产出，否则会静默不一致。
 */
object LutCatalog {

    val ALL: List<LutProfile> = listOf(
'''

FOOTER = '''    )

    /** 拼图资产所在目录（相对 assets/）。 */
    const val ASSET_DIR = "luts"

    fun byId(id: String): LutProfile? = ALL.firstOrNull { it.id == id }

    /** 可用题材匹配的候选（题材不匹配时仍返回，由打分降权处理）。 */
    fun all(): List<LutProfile> = ALL
}
'''


_CJK = re.compile(r"[\u4e00-\u9fff\u3400-\u4dbf]")
_ZH_PUNCT = {",": "，", ";": "；", ":": "："}


def zh(s: str) -> str:
    """说明文案里的半角标点转全角（与 tools/fix_punct.py 同一规则）。

    目录 JSON 里的 intent/note 是早期人工录入的，混着半角逗号；中文句子里半角
    标点窄且不占位，读起来断句发虚。在生成端统一转，避免手改 Kotlin 被下次
    重生成冲掉。只在标点至少一侧是汉字时替换，URL、版本号、数字分隔符不受影响。
    """
    out = []
    for i, ch in enumerate(s):
        if ch in _ZH_PUNCT:
            left = s[i - 1] if i else ""
            right = s[i + 1] if i + 1 < len(s) else ""
            if _CJK.search(left) or _CJK.search(right):
                out.append(_ZH_PUNCT[ch])
                continue
        out.append(ch)
    return "".join(out)


def kotlin_profile(l: dict, tile: dict) -> str:
    mono_safe = "true" if l["monoSafe"] else "false"
    # HNCS 变体（pipeline JSON 快速路径标记，2026-09-28）：仅 lib JSON 带该字段时生成
    hncs = f'\n            hncsLook = "{l["hncsLook"]}",' if l.get("hncsLook") else ""
    return f"""        LutProfile(
            id = "{l['id']}",
            displayName = "{l['displayName']}",
            scene = SceneType.{l['scene']},
            intent = "{zh(l['intent'])}",
            note = "{zh(l['note'])}",
            asset = "{tile['tile']}",
            assetSha1 = "{tile['tileSha1']}",
            sourceSha1 = "{l['sourceSha1']}",
            source = "{l['source']}",{hncs}
            warmthShift = {l['warmthShift']}f,
            castGreen = {l['castGreen']}f,
            saturationGain = {l['saturationGain']}f,
            contrastGain = {l['contrastGain']}f,
            liftShadow = {l['liftShadow']}f,
            rollHighlight = {l['rollHighlight']}f,
            skinDe = {l['skinDe']}f,
            skinSafe = {l['skinSafe']}f,
            monoIndex = {l['monoIndex']}f,
            monoSafe = {mono_safe},
            hueAffinity = {l['hueAffinity']}f,
            hueAffinityGain = {l['hueAffinityGain']}f,
            aggressiveness = {l['aggressiveness']}f,
            maxStrength = {l['maxStrength']}f,
            defaultStrength = {l['defaultStrength']}f,
            version = {l['version']},
        ),
"""


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--lib", default=str(LIB))
    ap.add_argument("--tiles", default=str(TILES))
    ap.add_argument("--out", default=DEF_OUT)
    args = ap.parse_args()

    data = json.loads(pathlib.Path(args.lib).read_text(encoding="utf-8"))
    tiles_p = pathlib.Path(args.tiles)
    if not tiles_p.exists():
        raise SystemExit(f"找不到拼图清单 {tiles_p}，请先跑 tools/lut/lut_pack.py")
    tiles = {t["id"]: t for t in json.loads(tiles_p.read_text(encoding="utf-8"))["luts"]}

    missing = [l["id"] for l in data["luts"] if l["id"] not in tiles]
    if missing:
        raise SystemExit(f"以下 LUT 还没打包，先跑 lut_pack.py：{missing}")

    body = "".join(kotlin_profile(l, tiles[l["id"]]) for l in data["luts"])
    out = pathlib.Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(HEADER + body + FOOTER, encoding="utf-8")
    print(f"已写 {out}（{len(data['luts'])} 项）")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
