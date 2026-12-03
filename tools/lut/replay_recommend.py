#!/usr/bin/env python3
"""P0-1 离线回放器:对 benchmark_set 图片 × 全库 LUT 模拟推荐器全流程,
导出候选全表 candidates.json——"推荐质量"从此可观测、可比对、可回归。

与 Kotlin 的口径对齐(逐项):
  - ColorStats:与 ColorStatsCalculator.kt 同口径(nearest-rank 256 档直方图、
    sRGB 编码域直接加权亮度、chroma=max−min、肤色判定 hue10-50/chroma.10-.60/lum.20-.95)
  - 强度定标:与 LutProfiler.strengthCalibration / make_shortlist.py 同公式(输入画像已
    由 recalibrate_strength.py 重算为 v2,此处直接读)
  - 硬过滤/六维打分/强度提议/理由模板:与 LutRecommender.kt 逐行复刻

已知局限(第一版,方案 §P0-1 风险栏):
  - delta = null:不复刻 CompositionRules 重评(成本最高,第一版占位)——
    否决器/带内决胜不生效,排序 = match × weight × (1+W_AI·boost) 的规则段
  - scene 为简化判定(green/sky → 风光,其余通用):人脸类题材不可达,
    sceneMatch 分项的结论受限——若分布体检显示 sceneMatch 主导,须先修判定

用法:
    python tools/lut/replay_recommend.py --images benchmark_set --out outputs/lut-quality
"""

from __future__ import annotations

import argparse
import datetime
import hashlib
import json
import math
import pathlib
import sys

import numpy as np
from PIL import Image

ROOT = pathlib.Path(__file__).resolve().parents[2]
LIB = ROOT / "outputs/lut-analysis/lut_library.json"

# ---- LutRecommender.kt 参数(2026-09-23 现值,未定标——P0-1 的对象) ----
MIN_MATCH = 0.42
RESCORE_TOP = 5
LAMBDA = 8.0
TIE_BREAK_EPSILON = 0.02
REJECT_DELTA = -0.020
TOP_N = 3
W_AI = 0.35
WEIGHTS = {"scene": 0.26, "tone": 0.20, "warmth": 0.13, "hue": 0.06,
           "sat": 0.10, "skin": 0.15, "intensity": 0.10}   # P1-2 C-2(与 Kotlin AXIS_WEIGHTS 同步)

SCENES = ["GENERAL", "LANDSCAPE", "PORTRAIT", "ARCHITECTURE", "ANIMAL",
          "FLOWER_MACRO", "STREET", "MINIMAL"]

COMPATIBLE = {
    "LANDSCAPE": {"STREET", "MINIMAL"},
    "STREET": {"LANDSCAPE", "PORTRAIT", "ARCHITECTURE"},
    "PORTRAIT": {"STREET"},
    "ARCHITECTURE": {"MINIMAL", "STREET"},
    "MINIMAL": {"ARCHITECTURE", "LANDSCAPE"},
    "ANIMAL": {"PORTRAIT"},
    "FLOWER_MACRO": {"ANIMAL"},
}

STAT_SIZE = 512          # 统计用最长边(App 侧跑在题材判定低分辨率图上,同量级)
REPORT_EDGE = 512


# ---------------------------------------------------------------- ColorStats

def percentile_from_hist(hist: np.ndarray, total: int, p: float) -> float:
    """ColorStatsCalculator.percentileFromHist:nearest-rank,档中心,钳 1.0。"""
    if total <= 0:
        return 0.0
    rank = min(max(int(np.ceil(p / 100.0 * total)), 1), total)
    acc = np.cumsum(hist)
    i = int(np.searchsorted(acc, rank, side="left"))
    return min((i + 0.5) / 255.0, 1.0)


def hue_of(r, g, b, mx, chroma):
    """ColorStatsCalculator.hueOf 向量化(度,0..360)。"""
    with np.errstate(divide="ignore", invalid="ignore"):
        h = np.where(
            mx == r, 60.0 * (((g - b) / chroma) % 6.0),
            np.where(mx == g, 60.0 * (((b - r) / chroma) + 2.0),
                     60.0 * (((r - g) / chroma) + 4.0)),
        )
    return np.where(h < 0, h + 360.0, h)


def compute_color_stats(px: np.ndarray, w: int, h: int) -> dict:
    """px: (n,3) float32 0..1 sRGB 编码值(行优先,与 Bitmap.getPixels 同序)。"""
    n = w * h
    r, g, b = px[:, 0].astype(np.float64), px[:, 1].astype(np.float64), px[:, 2].astype(np.float64)
    y = 0.2126 * r + 0.7152 * g + 0.0722 * b

    lum_hist = np.bincount(np.clip((y * 255.0).astype(np.int64), 0, 255), minlength=256)
    mx = np.maximum(np.maximum(r, g), b)
    mn = np.minimum(np.minimum(r, g), b)
    chroma = mx - mn
    sat_hist = np.bincount(np.clip((chroma * 255.0).astype(np.int64), 0, 255), minlength=256)

    hue_hist = np.zeros(12)
    skin_count = 0
    skin_hue_sum = 0.0
    colored = chroma > 0.02
    if colored.any():
        hues = hue_of(r[colored], g[colored], b[colored], mx[colored], chroma[colored])
        wgt = chroma[colored]
        bins = np.clip((hues / 360.0 * 12).astype(np.int64), 0, 11)
        hue_hist = np.bincount(bins, weights=wgt, minlength=12)
        if hue_hist.sum() > 0:
            hue_hist = hue_hist / hue_hist.sum()
        skin_mask = ((hues >= 10) & (hues <= 50) &
                     (chroma[colored] >= 0.10) & (chroma[colored] <= 0.60) &
                     (y[colored] >= 0.20) & (y[colored] <= 0.95))
        skin_count = int(skin_mask.sum())
        if skin_count:
            skin_hue_sum = float(hues[skin_mask].sum())

    # 空间项:gradSum(梯度)与 lapSum(拉普拉斯代理),见 Kotlin compute() 邻域差分
    lum2 = y.reshape(h, w)
    grad_sum = 0.0
    lap_sum = 0.0
    if w > 1:
        grad_sum += float(np.abs(lum2[:, 1:] - lum2[:, :-1]).sum())
    if h > 1:
        grad_sum += float(np.abs(lum2[1:, :] - lum2[:-1, :]).sum())
    grad_count = (max(w - 1, 1) * h + max(h - 1, 1) * w)
    lap = np.zeros((h, w))
    cnt = np.ones((h, w))
    if w > 1:
        lap[:, :-1] += lum2[:, 1:]; cnt[:, :-1] += 1
    if h > 1:
        lap[:-1, :] += lum2[1:, :]; cnt[:-1, :] += 1          # down (y+1)
        lap[1:, :] += lum2[:-1, :]; cnt[1:, :] += 1           # up (y-1)
        if w > 1:
            lap[1:, 1:] += lum2[:-1, :-1]; cnt[1:, 1:] += 1   # up-left
    valid = cnt > 0
    lap_sum = float((np.abs(lum2 - lap / np.where(valid, cnt, 1))[valid]).sum())

    inv_n = 1.0 / n
    mean_lum = y.mean()
    variance = max((y * y).mean() - mean_lum * mean_lum, 0.0)
    dominant = int(np.argmax(hue_hist))

    p05 = percentile_from_hist(lum_hist, n, 5.0)
    p50 = percentile_from_hist(lum_hist, n, 50.0)
    p95 = percentile_from_hist(lum_hist, n, 95.0)
    sat_p50 = percentile_from_hist(sat_hist, n, 50.0)
    sat_p90 = percentile_from_hist(sat_hist, n, 90.0)
    mono_ratio = float((chroma < 0.045).sum()) * inv_n
    noise_proxy = lap_sum / n

    return {
        "p05Lum": p05, "p50Lum": p50, "p95Lum": p95,
        "clipShadow": float((y < 0.02).sum()) * inv_n,
        "clipHighlight": float((y > 0.98).sum()) * inv_n,
        "contrastGlobal": float(np.sqrt(variance)),
        "contrastLocal": grad_sum / grad_count,
        "warmth": float((r.sum() - b.sum()) * inv_n),
        "castGreen": float((g.sum() - (r.sum() + b.sum()) * 0.5) * inv_n),
        "satP50": sat_p50, "satP90": sat_p90,
        "hueHist": hue_hist.tolist(),
        "dominantHue": (dominant + 0.5) / 12 * 360.0,
        "skinRatio": skin_count * inv_n,
        "skinWarmth": ((skin_hue_sum / skin_count) - 30.0) / 30.0 if skin_count else 0.0,
        "monoRatio": mono_ratio,
        "noiseProxy": noise_proxy,
        # 派生布尔(与 Kotlin 计算属性同式)
        "isMonochrome": mono_ratio > 0.90,
        "isNearClipping": p95 > 0.85 or (float((y < 0.02).sum()) * inv_n) > 0.20 or sat_p90 > 0.85,
        "isLowLightNoisy": p50 < 0.28 and noise_proxy > 0.055,
    }


# ------------------------------------------------------- LutRecommender 复刻

def scene_match(actual: str, target: str) -> float:
    if actual == target:
        return 1.0
    if target == "GENERAL":
        return 0.6
    if actual == "GENERAL":
        return 0.5
    if actual in COMPATIBLE and target in COMPATIBLE[actual]:
        return 0.6
    if target in COMPATIBLE and actual in COMPATIBLE[target]:
        return 0.6
    return 0.1


def passes_hard_filter(s: dict, p: dict) -> bool:
    if s["isMonochrome"] and not p["monoSafe"]:
        return False
    if s["clipHighlight"] > 0.15 and p["contrastGain"] > 0.02:
        return False
    if s["clipShadow"] > 0.20 and p["contrastGain"] > 0.02:
        return False
    if s["satP90"] > 0.85 and p["saturationGain"] > 0.05:
        return False
    if s["isLowLightNoisy"] and p["saturationGain"] > 0.15:
        return False
    if s["p05Lum"] > 0.12 and p["liftShadow"] > 0.06:
        return False
    return True


def breakdown(s: dict, scene: str, p: dict) -> dict:
    """七维分项(LutRecommender.kt 逐行复刻;P1-2 加 hueMatch)。"""
    sm = scene_match(scene, p["scene"])
    # toneFit
    lift_need = min(max((0.22 - s["p05Lum"]) / 0.22, 0.0), 1.0) * 0.10
    lift_fit = 1 - min(1.0, abs(p["liftShadow"] - lift_need) / 0.10)
    roll_need = -min(max((s["p95Lum"] - 0.90) / 0.10, 0.0), 1.0) * 0.06
    roll_fit = 1 - min(1.0, abs(p["rollHighlight"] - roll_need) / 0.08)
    tf = min(max(0.6 * lift_fit + 0.4 * roll_fit, 0.0), 1.0)
    # warmthFit
    same = (s["warmth"] >= 0) == (p["warmthShift"] >= 0)
    wf = 0.5 if not same else min(max(1 - min(1.0, abs(s["warmth"]) * abs(p["warmthShift"]) / 0.012) * 0.5, 0.0), 1.0)
    # hueMatch(P1-2:与 LutRecommender.hueMatch 同口径)
    if p.get("monoIndex", 1.0) < 0.2 or p.get("saturationGain", 0.0) <= 0:
        hm = 0.5
    elif p.get("hueAffinityGain", 0.0) <= 0.35:
        hm = 0.5
    elif not any(v > 0 for v in s["hueHist"]):
        hm = 0.5
    else:
        d = abs(s["dominantHue"] - p.get("hueAffinity", 0.0)) % 360.0
        if d > 180.0:
            d = 360.0 - d
        hm = min(max((math.cos(math.radians(d)) + 1) / 2, 0.0), 1.0)
    # satBudget
    if p["saturationGain"] <= 0:
        sb = 1.0
    else:
        headroom = 1 - min(max((s["satP90"] - 0.50) / 0.40, 0.0), 1.0)
        gain_norm = min(max(p["saturationGain"] / 0.35, 0.0), 1.0)
        sb = min(max(1 - gain_norm * (1 - headroom), 0.0), 1.0)
    # skinSafety
    exposure = min(max(s["skinRatio"] / 0.15, 0.0), 1.0)
    sk = 1.0 if exposure <= 0 else min(max(1 - (1 - p["skinSafe"]) * exposure, 0.0), 1.0)
    # intensityFit
    dark = min(max((0.30 - s["p50Lum"]) / 0.30, 0.0), 1.0)
    flat = min(max((0.16 - s["contrastGlobal"]) / 0.16, 0.0), 1.0)
    need = 0.5 * dark + 0.5 * flat
    it = min(max(1 - min(1.0, abs(p["aggressiveness"] - need * 1.4)) * 0.6, 0.0), 1.0)
    return {"sceneMatch": sm, "toneFit": tf, "warmthFit": wf, "hueMatch": hm,
            "satBudget": sb, "skinSafety": sk, "intensityFit": it}


def match_score(bd: dict) -> float:
    return min(max(WEIGHTS["scene"] * bd["sceneMatch"] + WEIGHTS["tone"] * bd["toneFit"] +
                   WEIGHTS["warmth"] * bd["warmthFit"] + WEIGHTS["hue"] * bd["hueMatch"] +
                   WEIGHTS["sat"] * bd["satBudget"] +
                   WEIGHTS["skin"] * bd["skinSafety"] + WEIGHTS["intensity"] * bd["intensityFit"], 0.0), 1.0)


def propose_strength(s: dict, p: dict) -> float:
    strength = p["defaultStrength"]
    if s["isNearClipping"]:
        strength *= 0.7
    if s["satP90"] > 0.75 and p["saturationGain"] > 0:
        strength *= 0.8
    if s["isMonochrome"] and p["monoSafe"]:
        strength = min(strength, 0.8)
    return min(max(strength, 0.0), p["maxStrength"])


def reason_for(s: dict, scene: str, p: dict, strength: float) -> str:
    if p["monoIndex"] < 0.2 and not s["isMonochrome"]:
        basis = "画面结构为主,转成黑白能压掉干扰色"
    elif s["isMonochrome"]:
        basis = "原图已是单色"
    elif s["skinRatio"] > 0.10:
        basis = f"肤色占画面 {round(s['skinRatio'] * 100)}%"
    elif s["p05Lum"] < 0.10:
        basis = f"画面偏暗,最暗处亮度仅 {s['p05Lum']:.2f}"
    elif s["p95Lum"] > 0.94:
        basis = f"高光接近溢出({s['p95Lum']:.2f})"
    elif s["satP90"] > 0.75:
        basis = f"已属高饱和({s['satP90']:.2f})"
    elif s["warmth"] > 0.05:
        basis = "画面本身偏暖"
    elif s["warmth"] < -0.05:
        basis = "画面本身偏冷"
    elif s["castGreen"] > 0.03:
        basis = f"存在绿色偏移({s['castGreen']:.3f})"
    elif scene != "GENERAL":
        basis = f"题材判定为{scene}"
    else:
        basis = "影调分布均衡"
    effect = {
        abs(p["warmthShift"]) > 0.05: "这个 look 会把整体推向暖调" if p["warmthShift"] > 0 else "这个 look 会把整体推向冷调",
        p["saturationGain"] > 0.15: "这个 look 会明显提高饱和",
        p["saturationGain"] < -0.15: "这个 look 会压低饱和",
        p["contrastGain"] > 0.08: "这个 look 会加强反差",
        p["contrastGain"] < -0.08: "这个 look 会柔化反差",
        p["liftShadow"] > 0.03: "这个 look 会抬升暗部",
        p["rollHighlight"] < -0.03: "这个 look 会压住高光",
    }.get(True, "这个 look 改动克制")
    return f"{basis},{effect};建议强度 {round(strength * 100)}%。"


def simple_scene(px: np.ndarray, w: int, h: int) -> str:
    """简化题材判定(局限:人脸类不可达,见文件头注释)。"""
    r, g, b = px[:, 0], px[:, 1], px[:, 2]
    chroma = np.maximum(np.maximum(r, g), b) - np.minimum(np.minimum(r, g), b)
    mx = np.maximum(np.maximum(r, g), b)
    colored = chroma > 0.02
    green_ratio = 0.0
    sky_ratio = 0.0
    if colored.any():
        hue = hue_of(r[colored], g[colored], b[colored], mx[colored], chroma[colored])
        green_ratio = float(((hue >= 60) & (hue <= 170) & (chroma[colored] > 0.08)).sum()) / (w * h)
    upper = slice(0, max(1, int(h * 0.4)) * w)
    rr, gg, bb = r[upper], g[upper], b[upper]
    sky_mask = (bb > 0.55) & (bb > rr) & (gg > rr * 0.9)
    sky_ratio = float(sky_mask.sum()) / (w * h)
    return "LANDSCAPE" if (green_ratio > 0.25 or sky_ratio > 0.30) else "GENERAL"


# ------------------------------------------------------------------ 主流程

def load_image(path: pathlib.Path, edge: int = REPORT_EDGE) -> tuple[np.ndarray, int, int]:
    img = Image.open(path).convert("RGB")
    w, h = img.size
    scale = edge / max(w, h)
    if scale < 1.0:
        img = img.resize((max(1, int(w * scale)), max(1, int(h * scale))), Image.BILINEAR)
    w, h = img.size
    return np.asarray(img, dtype=np.float64) / 255.0, w, h


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--images", default="benchmark_set")
    ap.add_argument("--out", default="outputs/lut-quality")
    args = ap.parse_args()

    img_dir = ROOT / args.images
    out_dir = ROOT / args.out
    out_dir.mkdir(parents=True, exist_ok=True)

    lib = json.loads(LIB.read_text(encoding="utf-8"))
    luts = lib["luts"]
    catalog_sha = hashlib.sha1(
        (ROOT / "feature/composition/src/main/java/com/galleryai/composition/engine/lut/LutCatalog.kt")
        .read_bytes()).hexdigest()

    images = sorted(img_dir.glob("*.jpg")) + sorted(img_dir.glob("*.png"))
    results = []
    for i, path in enumerate(images):
        px, w, h = load_image(path)
        stats = compute_color_stats(px.reshape(-1, 3), w, h)
        scene = simple_scene(px.reshape(-1, 3), w, h)

        cands = []
        for p in luts:
            hard_pass = passes_hard_filter(stats, p)
            bd = breakdown(stats, scene, p)
            m = match_score(bd) * 1.0      # weightMultiplier:回放按无反馈历史 = 1.0
            strength = propose_strength(stats, p)
            entry = {
                "lutId": p["id"],
                "hardFilterPass": hard_pass,
                "breakdown": {k: round(v, 4) for k, v in bd.items()},
                "matchScore": round(m, 4),
                "strength": round(strength, 4),
                "delta": None,          # 第一版占位:重评未复刻
                "reason": reason_for(stats, scene, p, strength) if hard_pass else "",
            }
            cands.append(entry)

        # Kotlin 排序口径:硬过滤通过 → match ≥ minMatch → 按 match 降序取 topN
        passed = sorted((c for c in cands if c["hardFilterPass"] and c["matchScore"] >= MIN_MATCH),
                        key=lambda c: -c["matchScore"])
        for rank, c in enumerate(passed[:TOP_N], 1):
            c["finalRank"] = rank
        for c in cands:
            c.setdefault("finalRank", None)

        results.append({
            "imageId": f"img_{i:02d}",
            "file": path.name,
            "scene": scene,
            "colorStats": {k: (round(v, 4) if isinstance(v, float) else v)
                           for k, v in stats.items() if k not in ("hueHist",)},
            "candidates": cands,
        })
        passed_count = sum(1 for c in cands if c["hardFilterPass"] and c["matchScore"] >= MIN_MATCH)
        print(f"img_{i:02d} {path.name} scene={scene} 通过硬过滤+门槛 {passed_count}/{len(cands)}"
              f" top1={passed[0]['lutId'] if passed else '-'}({passed[0]['matchScore']:.3f})" if passed
              else f"img_{i:02d} {path.name} scene={scene} 无候选通过")

    payload = {
        "meta": {
            "generatedAt": datetime.datetime.now().astimezone().isoformat(timespec="seconds"),
            "appVersion": "replay(v2-calibration)",
            "lutCatalogSha1": catalog_sha,
            "sceneMode": "simple(green/sky→LANDSCAPE,else GENERAL)",
            "scoringParams": {
                "minMatch": MIN_MATCH, "rescoreTop": RESCORE_TOP, "lambda": LAMBDA,
                "tieBreakEpsilon": TIE_BREAK_EPSILON, "rejectDelta": REJECT_DELTA,
                "topN": TOP_N, "weights": WEIGHTS, "wAi": W_AI,
            },
        },
        "images": results,
    }
    out_file = out_dir / "candidates.json"
    out_file.write_text(json.dumps(payload, ensure_ascii=False, indent=1), encoding="utf-8")
    print(f"\n已写 {out_file}({len(results)} 图 × {len(luts)} LUT)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
