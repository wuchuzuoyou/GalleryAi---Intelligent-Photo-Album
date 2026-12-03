#!/usr/bin/env python3
"""扫描 LUT 库 → 画像 → 输入域判定 → 出报告与短名单。

用法：
    python tools/lut/scan_luts.py "D:/百度网盘下载软件/胡子的松下Lut" -o outputs/lut-analysis

产出：
    lut_registry.json   每个 LUT 的完整画像（可直接喂给 Kotlin 侧的 LutProfile）
    lut_profiles.csv    表格版，便于人工浏览
    LUT资产分析报告.md   人读报告（输入域判定、可用性、短名单建议）

画像方法是**数据驱动**的：不靠文件名猜，而是把 LUT 套到一组探针色块上直接量
出影调曲线与色彩偏移，再与路径标注交叉验证。输入域判定用三条独立证据投票，
这样即使有人把 V-Log 的 LUT 丢进"基于标准"的文件夹里也能被拦下。

判别式依据（本语料实测）：
                      VLOG     SLOG3      STD
    shadow_slope    0.1023    0.1704   0.6961
    mid_shift      +0.1512   +0.1728  +0.0214
    highlight_roll +0.0968   +0.0945  -0.0007
    identity_mae    0.1186    0.1258   0.0390
对数域 LUT 把 0.90 映射到约 0.99（highlight_roll ≈ +0.09），STD 创意 LUT 则是
±0.02 以内——这条是三个信号里最干净的，单独就能把 27 个对数域文件全挑出来。
"""

from __future__ import annotations

import argparse
import hashlib
import json
import pathlib
import sys

import numpy as np

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))

from cube_io import axis_check, read_cube, sample                     # noqa: E402
from lut_reference import ciede2000, hsv_sat, hue_deg, srgb_to_lab    # noqa: E402

NEUTRAL = np.linspace(0.0, 1.0, 21, dtype=np.float32)
LUMA = np.array([0.2126, 0.7152, 0.0722], dtype=np.float64)

COLOR_PROBES = {
    "skin_light": (0.90, 0.76, 0.68),
    "skin_mid":   (0.76, 0.58, 0.48),
    "skin_deep":  (0.55, 0.38, 0.30),
    "sky_blue":   (0.42, 0.60, 0.88),
    "sky_deep":   (0.18, 0.35, 0.72),
    "foliage":    (0.30, 0.50, 0.22),
    "foliage_dp": (0.16, 0.32, 0.14),
    "sunset":     (0.92, 0.58, 0.32),
    "red":        (0.80, 0.10, 0.10),
    "green":      (0.10, 0.80, 0.10),
    "blue":       (0.10, 0.10, 0.80),
    "cyan":       (0.10, 0.80, 0.80),
    "magenta":    (0.80, 0.10, 0.80),
    "yellow":     (0.80, 0.80, 0.10),
}
SKIN_KEYS = ("skin_light", "skin_mid", "skin_deep")

LOG_HINTS = ("vlog", "v-log", "slog", "s-log", "phantom")
MONO_HINTS = ("bw", "acros", "黑白", "monochrome", "silver", "selenium", "noir", "mono")
WARM_HINTS = ("warm", "gold", "sunset", "暖", "金", "vintage", "retro", "胶片", "film", "柯达")
COOL_HINTS = ("cool", "blue", "ice", "sea", "teal", "冷", "青", "蓝", "powder")
GREEN_HINTS = ("green", "forest", "绿")
CINE_HINTS = ("cine", "cinema", "电影", "2383", "bleach")


def guess_domain(rel: str) -> str:
    low = rel.lower()
    if "slog3" in low or "s-log3" in low:
        return "SLOG3"
    if any(h in low for h in LOG_HINTS):
        return "VLOG"
    return "STD"


def profile(lut) -> dict:
    ramp = NEUTRAL[:, None].repeat(3, axis=1).astype(np.float32)
    out = sample(lut, ramp).astype(np.float64)
    lum_in = ramp.astype(np.float64) @ LUMA
    lum_out = out @ LUMA

    def lum_at(v: float) -> float:
        i = int(np.argmin(np.abs(NEUTRAL - v)))
        return float(lum_out[i])

    keys = list(COLOR_PROBES)
    cin = np.array([COLOR_PROBES[k] for k in keys], dtype=np.float64)
    cout = sample(lut, cin.astype(np.float32)).astype(np.float64)

    sat_in, sat_out = hsv_sat(cin), hsv_sat(cout)
    cmask = sat_in > 0.15
    h_in, h_out = hue_deg(cin), hue_deg(cout)
    dh = np.abs(h_out - h_in)
    dh = np.minimum(dh, 360 - dh)
    smask = np.array([k in SKIN_KEYS for k in keys])

    # ---- 色相亲和(P1-2):LUT"最擅长处理"的色相 = 动作最大的纯色探针 ----
    # 动作幅度 = 饱和度变化 + 亮度偏移(纯色探针,非肤色)——幅度最大的那个
    # 探针的色相即 hue_affinity(度, 0..360);gain 为归一动作量 0..1。
    # gain 小的 LUT 色相轴中性(打分时 hueMatch 向 0.5 收敛)。
    PURE_KEYS = ("red", "green", "blue", "cyan", "magenta", "yellow")
    pidx = [keys.index(k) for k in PURE_KEYS]
    pl_in = cin @ LUMA
    pl_out = cout @ LUMA
    action = np.abs(sat_out[pidx] - sat_in[pidx]) + np.abs(
        pl_out[pidx] - pl_in[pidx])
    ai_best = int(np.argmax(action))
    hue_affinity = round(float(h_in[pidx[ai_best]]), 1)
    hue_affinity_gain = round(float(np.clip(action[ai_best] / 0.30, 0.0, 1.0)), 3)

    return {
        "size": lut.size,
        # 影调
        "shadow_slope": round((lum_at(0.15) - lum_at(0.0)) / 0.15, 4),
        "shadow_lift": round(lum_at(0.15) - 0.15, 4),
        "mid_shift": round(lum_at(0.50) - 0.50, 4),
        "highlight_roll": round(lum_at(0.90) - 0.90, 4),
        "black_delta": round(lum_at(0.0), 4),
        "white_delta": round(lum_at(1.0) - 1.0, 4),
        "contrast_gain": round((lum_at(0.85) - lum_at(0.15)) / 0.70 - 1.0, 4),
        "identity_mae": round(float(np.mean(np.abs(lum_out - lum_in))), 4),
        # 色彩（灰轴：设计良好的 LUT 会保持中性，所以这一项通常接近 0）
        "gray_warmth": round(float(np.mean(out[:, 0] - out[:, 2])), 4),
        # 色彩（彩色探针：这才是"暖/冷"的真实倾向，灰轴不偏不代表色偏不存在）
        "color_warmth": round(float(np.mean((cout[:, 0] - cout[:, 2])
                                            - (cin[:, 0] - cin[:, 2]))), 4),
        "cast_green": round(float(np.mean((cout[:, 1] - (cout[:, 0] + cout[:, 2]) / 2)
                                         - (cin[:, 1] - (cin[:, 0] + cin[:, 2]) / 2))), 4),
        "sat_gain": round(float(np.mean((sat_out[cmask] - sat_in[cmask])
                                        / np.maximum(sat_in[cmask], 1e-6))), 4),
        "mono_index": round(float(np.mean(sat_out) / max(np.mean(sat_in), 1e-6)), 4),
        "hue_shift_max": round(float(np.max(dh[cmask])) if cmask.any() else 0.0, 2),
        "hue_affinity": hue_affinity,
        "hue_affinity_gain": hue_affinity_gain,
        # 肤色
        "skin_de": round(float(np.mean(ciede2000(srgb_to_lab(cin[smask]),
                                                 srgb_to_lab(cout[smask])))), 3),
        "skin_sat_gain": round(float(np.mean((sat_out[smask] - sat_in[smask])
                                            / np.maximum(sat_in[smask], 1e-6))), 4),
    }


def log_votes(p: dict) -> dict:
    """三条独立证据投票：对数域 LUT 会同时满足它们。"""
    return {
        "hl": p["highlight_roll"] > 0.07,
        "mae": p["identity_mae"] > 0.08,
        "mid": p["mid_shift"] > 0.03,
        "slope": p["shadow_slope"] < 0.32,
        "black": p["black_delta"] < 0.01,
    }


def judge(prof: dict, rel: str, domain: str) -> tuple[str, list[str], int]:
    """返回 (分级, 备注, 对数域票数)。

    分级 ok / review / excluded：
      excluded —— 三条证据同时指向对数域，或【数据】判定为对数域，
                  套在 sRGB 照片上会明显发灰、暗部塌陷，直接不进库；
      review   —— 两票，属于"高光抬得很高"的创意 LUT 也有可能出现，
                  但为了不把垃圾混进库，默认不进自动短名单，留人工过一眼；
      ok       —— 可以进库。
    """
    notes: list[str] = []
    v = log_votes(prof)
    score = int(v["hl"]) + int(v["mae"]) + int(v["mid"])
    tier = "excluded" if score >= 3 else ("review" if score == 2 else "ok")

    if score >= 3:
        notes.append(
            f"数据判定为对数域（hl={prof['highlight_roll']:+.3f} mae={prof['identity_mae']:.3f} "
            f"mid={prof['mid_shift']:+.3f}）→ 套在 sRGB 照片上会明显发灰、暗部塌陷"
        )
    elif score == 2:
        notes.append(
            f"对数域特征 2/3（hl={prof['highlight_roll']:+.3f} mae={prof['identity_mae']:.3f} "
            f"mid={prof['mid_shift']:+.3f}）→ 待人工确认"
        )

    if domain != "STD" and score < 3:
        notes.append("路径标注为对数域但数据不支持，两者不一致")
    if prof["identity_mae"] < 0.012:
        notes.append("近似恒等（几乎不改画面）→ 无推荐价值")
        tier = "excluded"
    if prof["mono_index"] < 0.08:
        notes.append("单色 LUT（黑白）")
    if prof["black_delta"] > 0.10:
        notes.append(f"黑位抬升 {prof['black_delta']:.3f}（暗部会发灰）")
    if prof["white_delta"] < -0.06:
        notes.append(f"白点压低 {prof['white_delta']:.3f}（高光变脏）")
    return tier, notes, score


def tags_for(rel: str, prof: dict) -> list[str]:
    low = rel.lower()
    t: list[str] = []
    if any(h in low for h in MONO_HINTS) or prof["mono_index"] < 0.25:
        t.append("mono")
    if any(h in low for h in WARM_HINTS) or prof["color_warmth"] > 0.03:
        t.append("warm")
    if any(h in low for h in COOL_HINTS) or prof["color_warmth"] < -0.03:
        t.append("cool")
    if any(h in low for h in GREEN_HINTS) or prof["cast_green"] > 0.02:
        t.append("green")
    if any(h in low for h in CINE_HINTS):
        t.append("cine")
    if prof["sat_gain"] > 0.25:
        t.append("vivid")
    if prof["sat_gain"] < -0.15:
        t.append("muted")
    if prof["contrast_gain"] > 0.10:
        t.append("contrasty")
    if prof["contrast_gain"] < -0.10:
        t.append("flat")
    if prof["shadow_lift"] > 0.03:
        t.append("lifted")
    if prof["highlight_roll"] < -0.04:
        t.append("rolled")
    return t


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("root")
    ap.add_argument("-o", "--out", default="outputs/lut-analysis")
    args = ap.parse_args()

    root = pathlib.Path(args.root)
    outdir = pathlib.Path(args.out)
    outdir.mkdir(parents=True, exist_ok=True)

    files = sorted(root.rglob("*.cube"))
    print(f"发现 {len(files)} 个 .cube")

    records = []
    for p in files:
        rel = p.relative_to(root).as_posix()
        try:
            lut = read_cube(p)
        except Exception as e:                                   # noqa: BLE001
            records.append({"rel": rel, "tier": "excluded", "usable": False,
                            "notes": [f"解析失败:{e}"]})
            continue
        if lut.size == 0:
            records.append({"rel": rel, "tier": "excluded", "usable": False,
                            "notes": [f"1D LUT(LUT_1D_SIZE={lut.size_1d}),本项目不支持"]})
            continue

        prof = profile(lut)
        domain = guess_domain(rel)
        tier, notes, score = judge(prof, rel, domain)
        records.append({
            "rel": rel, "name": p.stem, "folder": p.parent.relative_to(root).as_posix(),
            "bytes": p.stat().st_size, "title": lut.title, "encoding": lut.encoding,
            "data_hash": hashlib.sha1(np.ascontiguousarray(lut.data, dtype=np.float32)
                                      .tobytes()).hexdigest()[:16],
            "domain": domain, "tier": tier, "usable": tier != "excluded",
            "log_votes": score, "notes": notes, "tags": tags_for(rel, prof),
            "axis_edge_ok": axis_check(lut), "profile": prof,
        })

    # ---- 内容级去重：同一 LUT 常同时躺在原目录与"★精选"目录
    by_hash: dict[str, list[dict]] = {}
    for r in records:
        by_hash.setdefault(r.get("data_hash", "?"), []).append(r)
    dupe_groups = {h: [x["rel"] for x in v] for h, v in by_hash.items() if len(v) > 1}

    def pick_canonical(group: list[dict]) -> str:
        """同内容多份拷贝时选一份作代表：优先"★精选"，其次路径最短。"""
        def rank(r: dict):
            return (0 if "精选" in r["folder"] else 1, len(r["rel"]), r["rel"])
        return sorted(group, key=rank)[0]["rel"]

    canonical = {pick_canonical(v): [x["rel"] for x in v] for v in by_hash.values() if len(v) > 1}
    for r in records:
        dup = by_hash.get(r.get("data_hash", "?"), [])
        if len(dup) > 1:
            r["duplicate_of"] = None if r["rel"] in canonical else pick_canonical(dup)
            r["dup_group"] = sorted(x["rel"] for x in dup)

    # ---- 语义反向校验轴序：暖调名 vs 冷调名 的彩色暖偏必须有序
    warm = [r["profile"]["color_warmth"] for r in records
            if r.get("usable") and "warm" in r.get("tags", [])]
    cool = [r["profile"]["color_warmth"] for r in records
            if r.get("usable") and "cool" in r.get("tags", [])]
    warm_med = float(np.median(warm)) if warm else 0.0
    cool_med = float(np.median(cool)) if cool else 0.0
    verdict = "通过" if warm_med > cool_med + 0.02 else "**未通过——通道序可能相反**"

    by_domain: dict[str, list[float]] = {}
    for r in records:
        if "profile" in r:
            by_domain.setdefault(r["domain"], []).append(r["profile"]["highlight_roll"])
    domain_stats = {d: {"n": len(v), "highlight_roll_p50": round(float(np.median(v)), 4)}
                    for d, v in sorted(by_domain.items())}

    summary = {
        "root": str(root), "count": len(records),
        "usable": sum(1 for r in records if r.get("usable")),
        "tier_ok": sum(1 for r in records if r.get("tier") == "ok"),
        "tier_review": sum(1 for r in records if r.get("tier") == "review"),
        "tier_excluded": sum(1 for r in records if r.get("tier") == "excluded"),
        "dupe_groups": dupe_groups,
        "axis_order_verdict": {"warm_median": round(warm_med, 4),
                               "cool_median": round(cool_med, 4), "verdict": verdict},
        "axis_edge_failed": [r["rel"] for r in records if not r.get("axis_edge_ok", True)],
        "domain_stats": domain_stats,
        "records": records,
    }
    (outdir / "lut_registry.json").write_text(
        json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")

    cols = ["rel", "domain", "tier", "tags"] + sorted(
        {k for r in records for k in r.get("profile", {})})
    lines = [",".join(cols)]
    for r in records:
        if "profile" not in r:
            continue
        row = [r["rel"], r["domain"], r["tier"], "|".join(r["tags"])] + \
              [str(r["profile"].get(c, "")) for c in cols[4:]]
        lines.append(",".join('"' + str(x).replace('"', "''") + '"' if "," in str(x) else str(x)
                              for x in row))
    (outdir / "lut_profiles.csv").write_text("\n".join(lines), encoding="utf-8")

    print(f"可用 {summary['usable']} / {summary['count']}"
          f"（ok {summary['tier_ok']} / review {summary['tier_review']}"
          f" / excluded {summary['tier_excluded']}）")
    print(f"内容重复组 {len(dupe_groups)}，涉及 {sum(len(v) for v in dupe_groups.values())} 个文件")
    print(f"轴序语义校验：暖 {warm_med:+.4f} vs 冷 {cool_med:+.4f} → {verdict}")
    print(f"输入域 highlight_roll 中位：{domain_stats}")
    for r in records:
        if r.get("tier") == "review":
            print(f"  待确认：{r['rel']}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
