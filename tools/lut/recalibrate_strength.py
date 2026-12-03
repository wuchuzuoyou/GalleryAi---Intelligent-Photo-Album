#!/usr/bin/env python3
"""P0-3 内置目录强度字段重算:按 C-1 统一口径重算 lut_library.json 的
aggressiveness / maxStrength / defaultStrength,输出 before/after 对照表,
并回写 JSON 供 gen_kotlin.py 重新生成 LutCatalog.kt。

为什么存在:make_shortlist.py 的公式改动后,必须把"画像字段不变、强度三字段
重算"这一步与"重跑 scan_luts(需源 .cube)"解耦——画像数据在 lut_library.json
里就是权威的(round 4 位),重算用它即可,资产(PNG 拼图)零变更。

用法:
    python tools/lut/recalibrate_strength.py            # 重算 + 回写 + 出对照表
    python tools/lut/recalibrate_strength.py --dry-run  # 只出对照表,不回写
"""

from __future__ import annotations

import argparse
import datetime
import json
import pathlib

LIB = pathlib.Path("outputs/lut-analysis/lut_library.json")
REPORT = pathlib.Path("outputs/lut-quality/strength_before_after.md")
CALIBRATION_VERSION = 2   # 写回 LutProfile.version,标记"新口径画像"


def recal(l: dict) -> tuple[float, float, float]:
    aggr = max(abs(l["contrastGain"]) / 0.15,
               abs(l["saturationGain"]) / 0.35,
               abs(l["warmthShift"]) / 0.10,
               abs(l["castGreen"]) / 0.10,
               l["skinDe"] / 10.0,
               abs(l["liftShadow"]) / 0.18,
               abs(l["rollHighlight"]) / 0.25)
    mx = min(max(0.9 / (0.5 + aggr), 0.5), 1.0)
    return round(aggr, 3), round(mx, 3), round(min(mx, 0.7), 3)


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args()

    data = json.loads(LIB.read_text(encoding="utf-8"))
    rows = []
    changed = 0
    for l in data["luts"]:
        old = (l["aggressiveness"], l["maxStrength"], l["defaultStrength"])
        new = recal(l)
        if new != old:
            changed += 1
        rows.append((l["id"], l["displayName"], old, new))
        if not args.dry_run:
            l["aggressiveness"], l["maxStrength"], l["defaultStrength"] = new
            l["version"] = CALIBRATION_VERSION

    lines = [
        "# 内置 LUT 强度字段重算对照(P0-3 口径统一)",
        "",
        f"- 生成时间:{datetime.datetime.now().isoformat(timespec='seconds')}",
        f"- 口径:aggr = max(|contrast|/0.15, |sat|/0.35, |warmth|/0.10, |green|/0.10, "
        f"skinDe/10, |lift|/0.18, |roll|/0.25);max = clip(0.9/(0.5+aggr), 0.5, 1.0);default = min(max, 0.7)",
        f"- 条目总数:{len(rows)},变更条数:**{changed}**",
        "",
        "| id | 名称 | aggr 旧→新 | max 旧→新 | default 旧→新 | 变更 |",
        "|---|---|---|---|---|---|",
    ]
    for lid, name, old, new in rows:
        mark = "✅" if old != new else "—"
        lines.append(
            f"| {lid} | {name} | {old[0]:.3f}→{new[0]:.3f} | {old[1]:.3f}→{new[1]:.3f} "
            f"| {old[2]:.3f}→{new[2]:.3f} | {mark} |"
        )

    REPORT.parent.mkdir(parents=True, exist_ok=True)
    REPORT.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"对照表已写 {REPORT}(共 {len(rows)} 条,变更 {changed} 条)")

    if not args.dry_run:
        LIB.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
        print(f"已回写 {LIB}(version→{CALIBRATION_VERSION});下一步跑 gen_kotlin.py 重新生成 LutCatalog.kt")
    return 0


if __name__ == "__main__":
    import sys
    sys.exit(main())
