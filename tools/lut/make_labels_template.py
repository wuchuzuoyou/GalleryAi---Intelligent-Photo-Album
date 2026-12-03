#!/usr/bin/env python3
"""生成 benchmark_set/labels.json 人工标注模板(P0-1 ④)。

从 candidates.json 读每图 Top8 候选作提示(不是限制——good/ok 可以填表外 id),
人工只判"能不能用"的粗粒度三档:
  good: 我会主动用的
  ok:   可接受但不首选
  note: 不该推荐/色彩已成立时写一句话说明(good/ok 留空即表示"不该推荐")

标注纪律(方案 §P0-1 风险栏):隔日重标其中 5 张,一致率 <80% 则真值指标
不可用作回归判据。

用法:
    python tools/lut/make_labels_template.py   # 幂等:已有 labels.json 不覆盖
"""

from __future__ import annotations

import json
import pathlib

ROOT = pathlib.Path(__file__).resolve().parents[2]
CAND = ROOT / "outputs/lut-quality/candidates.json"
OUT = ROOT / "benchmark_set/labels.json"


def main() -> int:
    if OUT.exists():
        print(f"{OUT} 已存在,不覆盖。人工编辑后重跑 quality_report.py。")
        return 0
    data = json.loads(CAND.read_text(encoding="utf-8"))
    labels = {}
    for img in data["images"]:
        top = sorted((c for c in img["candidates"] if c["hardFilterPass"]),
                     key=lambda c: -c["matchScore"])[:8]
        labels[img["imageId"]] = {
            "_file": img["file"],
            "_hintTop8": [c["lutId"] for c in top],
            "good": [],
            "ok": [],
            "note": "",
        }
    OUT.write_text(json.dumps(labels, ensure_ascii=False, indent=1), encoding="utf-8")
    print(f"模板已写 {OUT}({len(labels)} 图)。请人工填写 good/ok/note 后重跑 quality_report.py。")
    return 0


if __name__ == "__main__":
    import sys
    sys.exit(main())
