#!/usr/bin/env python3
"""从画像结果里挑出内置 LUT 短名单，并生成 Kotlin 侧要消费的 lut_library.json。

关键点：每个槽位的选人是**按实测画像打分**的，不是按名字。槽位只是"要覆盖哪种
使用场景"，具体选哪个 LUT 由数据决定。这样美术口味变了或换库，重跑一次即可。

用法：
    python tools/lut/make_shortlist.py            # 读 lut_registry.json
    python tools/lut/make_shortlist.py --top 3    # 每个槽位多看几个候选
"""

from __future__ import annotations

import argparse
import json
import pathlib
import sys

import numpy as np

REG = "outputs/lut-analysis/lut_registry.json"
OUT = "outputs/lut-analysis"


class Slot:
    def __init__(self, sid, name, scene, intent, score, need=None, pen=None):
        self.sid = sid          # 槽位 id（Kotlin 侧 LutProfile.id 的基础）
        self.name = name        # 中文展示名
        self.scene = scene      # 主题材
        self.intent = intent    # 给用户看的一句话定位
        self.score = score      # 打分函数 p -> float
        self.need = need or (lambda p: True)     # 硬性前置条件
        self.pen = pen or (lambda p: 0.0)        # 额外惩罚


def _f(p, k, d=0.0):
    return float(p.get(k, d))


SLOTS = [
    Slot(
        "clean_natural", "通透自然", "GENERAL",
        "几乎不改色，只把影调归整一遍",
        lambda p: -_f(p, "identity_mae") * 90 - abs(_f(p, "color_warmth")) * 40
                  - abs(_f(p, "cast_green")) * 40 - abs(_f(p, "sat_gain")) * 6,
        need=lambda p: (_f(p, "mono_index") > 0.55 and _f(p, "identity_mae") >= 0.012
                        and abs(_f(p, "sat_gain")) < 0.13
                        and abs(_f(p, "color_warmth")) < 0.05),
    ),
    Slot(
        "warm_portrait", "暖调人像", "PORTRAIT",
        "肤色向暖橘微推，暗部留细节",
        lambda p: _f(p, "color_warmth") * 30 - _f(p, "skin_de") * 1.5
                  - abs(_f(p, "skin_sat_gain") - 0.15) * 4,
        need=lambda p: (_f(p, "mono_index") > 0.55 and _f(p, "color_warmth") > 0.010
                        and _f(p, "skin_de") < 12 and _f(p, "sat_gain") > -0.15),
    ),
    Slot(
        "soft_portrait_low", "奶油柔调", "PORTRAIT",
        "低对比高光柔化，适合逆光柔光人像",
        lambda p: -_f(p, "contrast_gain") * 8 + _f(p, "shadow_lift") * 6
                  + (0.4 if _f(p, "color_warmth") > 0 else 0),
        need=lambda p: (_f(p, "mono_index") > 0.5 and _f(p, "contrast_gain") < -0.03
                        and _f(p, "skin_de") < 10 and _f(p, "sat_gain") > -0.20
                        and _f(p, "shadow_lift") > 0.0),
    ),
    Slot(
        "vivid_landscape", "风光锐彩", "LANDSCAPE",
        "蓝绿分离 + 增艳，天与植被分层",
        lambda p: _f(p, "sat_gain") * 8 + _f(p, "contrast_gain") * 3,
        need=lambda p: (_f(p, "sat_gain") > 0.15 and _f(p, "mono_index") > 0.5
                        and _f(p, "highlight_roll") < 0.06),
    ),
    Slot(
        "golden_hour", "黄金时刻", "LANDSCAPE",
        "全局暖偏 + 高光染金，强化黄昏氛围",
        lambda p: _f(p, "color_warmth") * 25 + _f(p, "contrast_gain") * 6
                  + _f(p, "sat_gain") * 4,
        need=lambda p: (_f(p, "color_warmth") > 0.045 and _f(p, "mono_index") > 0.7
                        and _f(p, "sat_gain") > -0.05 and _f(p, "contrast_gain") > -0.02),
    ),
    Slot(
        "film_cool_street", "冷调胶片", "STREET",
        "冷阴影 + 高光滚降，街拍胶片感",
        lambda p: -_f(p, "color_warmth") * 25 + _f(p, "sat_gain") * 0.5,
        need=lambda p: (_f(p, "color_warmth") < -0.012 and _f(p, "mono_index") > 0.5
                        and _f(p, "sat_gain") > -0.25),
    ),
    Slot(
        "food_bright", "明快食物", "GENERAL",
        "中段提亮 + 暖色加强，餐桌画面通透",
        lambda p: _f(p, "mid_shift") * 10 + _f(p, "color_warmth") * 15
                  + _f(p, "sat_gain") * 6,
        need=lambda p: (_f(p, "mid_shift") > 0.015 and _f(p, "color_warmth") > 0.005
                        and _f(p, "mono_index") > 0.85 and _f(p, "sat_gain") > -0.08
                        and _f(p, "highlight_roll") < 0.05),
    ),
    Slot(
        "night_lift", "夜行提亮", "GENERAL",
        "抬升暗部、保住色彩，夜景不再糊成一团",
        lambda p: _f(p, "shadow_lift") * 12 + _f(p, "contrast_gain") * 4
                  + _f(p, "sat_gain") * 3,
        need=lambda p: (_f(p, "shadow_lift") > 0.025 and _f(p, "mono_index") > 0.6
                        and _f(p, "black_delta") < 0.06 and _f(p, "sat_gain") > -0.14
                        and _f(p, "contrast_gain") > -0.10),
    ),
    Slot(
        "noir_contrast", "高反差", "MINIMAL",
        "去饱和 + 强对比，建筑与极简",
        lambda p: _f(p, "contrast_gain") * 9 - _f(p, "sat_gain") * 4,
        need=lambda p: (_f(p, "contrast_gain") > 0.05 and _f(p, "mono_index") > 0.35
                        and _f(p, "mono_index") < 0.9),
    ),
    Slot(
        "arch_clean", "建筑洁净", "ARCHITECTURE",
        "白平衡归一 + 高光压平，线条干净",
        lambda p: -abs(_f(p, "color_warmth")) * 30 - abs(_f(p, "cast_green")) * 30
                  - _f(p, "highlight_roll") * 10,
        need=lambda p: (_f(p, "mono_index") > 0.7 and _f(p, "highlight_roll") < 0.02
                        and abs(_f(p, "sat_gain")) < 0.15
                        and _f(p, "mid_shift") > -0.03 and _f(p, "shadow_lift") > -0.04),
    ),
    Slot(
        "mono_contrast", "黑白", "GENERAL",
        "黑白源专用，可放心套",
        lambda p: (0.12 - _f(p, "mono_index")) * 10 + _f(p, "contrast_gain") * 5,
        need=lambda p: _f(p, "mono_index") < 0.20,
    ),
    Slot(
        "muted_cool", "低饱和冷调", "LANDSCAPE",
        "中间调偏青冷，压低杂色",
        lambda p: -_f(p, "color_warmth") * 20 + _f(p, "cast_green") * 20
                  - _f(p, "sat_gain") * 3,
        need=lambda p: (_f(p, "cast_green") > 0.010 and _f(p, "sat_gain") < 0.05
                        and _f(p, "mono_index") > 0.6),
    ),
]

PROFILE_KEYS = ("color_warmth", "cast_green", "sat_gain", "contrast_gain",
                "shadow_lift", "mid_shift", "highlight_roll", "mono_index")


def dist(a: dict, b: dict) -> float:
    """两个画像的加权欧氏距离，用于避免选到效果雷同的两个 LUT。"""
    w = {"color_warmth": 6.0, "cast_green": 6.0, "sat_gain": 3.0, "contrast_gain": 3.0,
         "shadow_lift": 4.0, "mid_shift": 4.0, "highlight_roll": 4.0, "mono_index": 6.0}
    return float(np.sqrt(sum(w[k] * (_f(a, k) - _f(b, k)) ** 2 for k in PROFILE_KEYS)))


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--top", type=int, default=3, help="每槽位打印的候选数")
    ap.add_argument("--min-dist", type=float, default=0.045, help="已选 LUT 之间的最小画像距离")
    ap.add_argument("--allow-review", action="store_true",
                    help="允许候选来自 review 分级（仅在没有 ok 候选时）")
    args = ap.parse_args()

    reg = json.loads(pathlib.Path(REG).read_text(encoding="utf-8"))
    pool = [r for r in reg["records"]
            if r.get("tier") == "ok" and not r.get("duplicate_of")]
    pool_review = [r for r in reg["records"]
                   if r.get("tier") == "review" and not r.get("duplicate_of")]
    print(f"候选池 ok={len(pool)}（另有 review {len(pool_review)}）")

    # 是否给 AI 用：只暴露白名单 id 和一句描述，模型不做任何计算
    chosen: list[dict] = []
    used: set[str] = set()
    for s in SLOTS:
        pool_sorted = sorted((r for r in pool if s.need(r["profile"])),
                             key=lambda r: -s.score(r["profile"]))
        fallback = False
        if not pool_sorted:
            pool_sorted = sorted((r for r in pool_review if s.need(r["profile"])),
                                 key=lambda r: -s.score(r["profile"]))
            fallback = True

        pick = None
        # 首选：未被占用 且 与已选画像差异足够大
        for cand in pool_sorted:
            if cand["rel"] in used:
                continue
            if chosen and min(dist(cand["profile"], c["rec"]["profile"])
                              for c in chosen) < args.min_dist:
                continue
            pick = cand
            break
        # 次选：放宽差异要求，但仍不许重复使用同一个 LUT
        if pick is None:
            pick = next((c for c in pool_sorted if c["rel"] not in used), None)
        # 兜底：宁可与已选相似，也不留空槽
        if pick is None and pool_sorted:
            pick = pool_sorted[0]

        if pick is None:
            print(f"\n[{s.sid}] 没有满足条件的候选 —— 需要人工补一个 LUT")
            continue

        used.add(pick["rel"])
        p = pick["profile"]
        chosen.append({"slot": s, "rec": pick})
        print(f"\n[{s.sid}] {s.name}  ←  {pick['rel']}"
              f"{'  (review 分级兜底)' if fallback else ''}")
        print(f"    warm={_f(p,'color_warmth'):+.3f} green={_f(p,'cast_green'):+.3f} "
              f"sat={_f(p,'sat_gain'):+.3f} contrast={_f(p,'contrast_gain'):+.3f} "
              f"lift={_f(p,'shadow_lift'):+.3f} mid={_f(p,'mid_shift'):+.3f} "
              f"roll={_f(p,'highlight_roll'):+.3f} mono={_f(p,'mono_index'):.2f} "
              f"mae={_f(p,'identity_mae'):.3f} skinΔE={_f(p,'skin_de'):.1f}")
        for i, r in enumerate(pool_sorted[1:args.top], start=2):
            q = r["profile"]
            print(f"      备选{i}: {r['rel']}  (warm={_f(q,'color_warmth'):+.3f} "
                  f"sat={_f(q,'sat_gain'):+.3f} contrast={_f(q,'contrast_gain'):+.3f})")

    # ---------------- 生成 Kotlin 消费的库清单
    lib = []
    for c in chosen:
        s, r, p = c["slot"], c["rec"], c["rec"]["profile"]
        # 强度上限由实测攻击性推导：改动越猛，允许的上限越低。
        # 依据是松下机内风格模拟套到手机照片上普遍偏浓，满强度直接给出去会翻车。
        # 2026-09-23 P0-3 口径统一（方案 H3）：与 Kotlin LutProfiler.strengthCalibration
        # 严格同一公式（此前两端分母/公式各异，靠两个校准点巧合一致）。
        aggr = max(abs(_f(p, "contrast_gain")) / 0.15,
                   abs(_f(p, "sat_gain")) / 0.35,
                   abs(_f(p, "color_warmth")) / 0.10,
                   abs(_f(p, "cast_green")) / 0.10,
                   _f(p, "skin_de") / 10.0,
                   abs(_f(p, "shadow_lift")) / 0.18,
                   abs(_f(p, "highlight_roll")) / 0.25)
        max_strength = float(np.clip(0.9 / (0.5 + aggr), 0.5, 1.0))
        lib.append({
            "id": s.sid,
            "displayName": s.name,
            "scene": s.scene,
            "intent": s.intent,
            "source": r["rel"],
            "sourceSha1": r["data_hash"],
            "note": f"{s.intent}；来源：{r['name']}",
            # 以下字段全部来自实测画像，供推荐打分与强度上限使用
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
            # P1-2 色相亲和:优势色相(度, 0..360)+ 归一动作量(0..1)。
            # gain 低的 LUT 色相轴中性(hueMatch 打分向 0.5 收敛)。
            "hueAffinity": round(_f(p, "hue_affinity"), 1),
            "hueAffinityGain": round(_f(p, "hue_affinity_gain"), 3),
            "aggressiveness": round(aggr, 3),
            "maxStrength": round(max_strength, 3),
            "defaultStrength": round(min(max_strength, 0.7), 3),
            "tags": r["tags"],
            "version": 1,
        })

    (pathlib.Path(OUT) / "lut_library.json").write_text(
        json.dumps({"generatedFrom": reg["root"], "count": len(lib), "luts": lib},
                   ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"\n已写入 {OUT}/lut_library.json（{len(lib)} 项）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
