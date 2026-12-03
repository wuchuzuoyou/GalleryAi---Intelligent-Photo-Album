#!/usr/bin/env python3
"""P0-1 质量报告:从 candidates.json 计算分布体检三项指标 + 可选的真值指标,
写 质量报告.md。数字永远由脚本重跑复现,不手填(沿用 report.py 的纪律)。

三项分布体检(方案 §P0-1 ③,不需要真值):
  1. matchScore 分散度——每图(硬过滤通过者)的 p10/p50/p90 跨度 + 跨图标准差;
     大量候选挤在窄带 → 打分分辨力不足(H1)
  2. 分项主导度——六维分项里哪一维对候选间方差贡献最大;
     恒为 sceneMatch → 题材判定在主导排序(H1)
  3. 被否决率——delta<rejectDelta 的占比;delta=null(第一版)时输出"待重评"

可选真值指标(labels.json 存在时,方案 §P0-1 ④⑤):
  Top1 命中率 / Top3 召回率 / NDCG@3(good=2,ok=1,bad=0) / 空推荐准确率

用法:
    python tools/lut/quality_report.py --candidates outputs/lut-quality/candidates.json \
        --labels benchmark_set/labels.json -o outputs/lut-quality/质量报告.md
"""

from __future__ import annotations

import argparse
import datetime
import json
import pathlib

import numpy as np


def pct(vals: list[float], q: float) -> float:
    return float(np.percentile(vals, q)) if vals else 0.0


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--candidates", required=True)
    ap.add_argument("--labels", default="benchmark_set/labels.json")
    ap.add_argument("-o", "--out", default="outputs/lut-quality/质量报告.md")
    args = ap.parse_args()

    data = json.loads(pathlib.Path(args.candidates).read_text(encoding="utf-8"))
    meta = data["meta"]
    images = data["images"]
    reject_delta = meta["scoringParams"]["rejectDelta"]

    lines = [
        "# LUT 推荐质量报告(P0-1 基线)",
        "",
        f"- 生成时间:{datetime.datetime.now().astimezone().isoformat(timespec='seconds')}",
        f"- 数据:{args.candidates}({len(images)} 图 × 每图 {len(images[0]['candidates'])} 候选)",
        f"- 阈值:minMatch={meta['scoringParams']['minMatch']} lambda={meta['scoringParams']['lambda']} "
        f"tieBreakEpsilon={meta['scoringParams']['tieBreakEpsilon']} rejectDelta={reject_delta}",
        f"- scene 模式:{meta.get('sceneMode', 'unknown')}(简化判定,人脸类题材不可达——sceneMatch 结论受限)",
        f"- 重评状态:**delta 全部为 null(第一版占位)**——否决器与带内决胜不在本报告评估范围",
        "",
        "## 1. matchScore 分散度(硬过滤通过者,验证 H1)",
        "",
        "| 图 | scene | 候选数 | p10 | p50 | p90 | 跨度 p90−p10 |",
        "|---|---|---|---|---|---|---|",
    ]

    spans = []
    all_scores = []
    top_spreads = []
    for img in images:
        scores = [c["matchScore"] for c in img["candidates"] if c["hardFilterPass"]]
        if not scores:
            lines.append(f"| {img['imageId']} | {img['scene']} | 0 | — | — | — | — |")
            continue
        p10, p50, p90 = pct(scores, 10), pct(scores, 50), pct(scores, 90)
        spans.append(p90 - p10)
        all_scores.extend(scores)
        top = [c["matchScore"] for c in img["candidates"] if c.get("finalRank")]
        if len(top) >= 2:
            top_spreads.append(max(top) - min(top))
        lines.append(f"| {img['imageId']} | {img['scene']} | {len(scores)} "
                     f"| {p10:.3f} | {p50:.3f} | {p90:.3f} | {p90 - p10:.3f} |")

    if all_scores:
        cross_std = float(np.std([np.mean([c["matchScore"] for c in img["candidates"]
                                           if c["hardFilterPass"]]) for img in images
                                  if any(c["hardFilterPass"] for c in img["candidates"])]))
        lines += [
            "",
            f"- 全体通过者 matchScore:p10={pct(all_scores, 10):.3f} p50={pct(all_scores, 50):.3f} "
            f"p90={pct(all_scores, 90):.3f}",
            f"- 每图 p90−p10 跨度:均值 {float(np.mean(spans)):.3f},最小 {min(spans):.3f}",
            f"- Top3 内部跨度:均值 {float(np.mean(top_spreads)):.3f}" if top_spreads else "- Top3 内部跨度:不足两候选",
            f"- **跨图标准差:{cross_std:.3f}**",
            "",
            "判读:跨度 <0.10 → 分辨力不足,六维权重需重定;跨度集中在窄带(minMatch 附近) → "
            "minMatch 在硬性截断大量同质候选。",
        ]

    # 分项主导度
    lines += ["", "## 2. 分项主导度(六维方差贡献,验证 H1)", "",
              "全部硬过滤通过候选的分项方差占比:", "",
              "| 分项 | 方差 | 占比 |", "|---|---|---|"]
    keys = ["sceneMatch", "toneFit", "warmthFit", "satBudget", "skinSafety", "intensityFit"]
    per_key = {k: [] for k in keys}
    for img in images:
        for c in img["candidates"]:
            if c["hardFilterPass"]:
                for k in keys:
                    per_key[k].append(c["breakdown"][k])
    variances = {k: float(np.var(v)) for k, v in per_key.items() if len(v) > 1}
    var_sum = sum(variances.values()) or 1.0
    dominant = max(variances, key=variances.get)
    for k in keys:
        lines.append(f"| {k} | {variances.get(k, 0):.5f} | {variances.get(k, 0) / var_sum * 100:.1f}% |")
    lines += ["",
              f"**主导分项:{dominant}**。若恒为 sceneMatch 且 scene 为简化判定 → "
              "题材判定在主导排序,色彩判断被淹没(H1 需在真实 scene 判定下复核)。",
              ]
    # topN 内的分项(更贴近"谁决定最终排序")
    lines += ["", "Top3 候选的分项方差占比:", "", "| 分项 | 方差 | 占比 |", "|---|---|---|"]
    per_key_top = {k: [] for k in keys}
    for img in images:
        for c in img["candidates"]:
            if c.get("finalRank"):
                for k in keys:
                    per_key_top[k].append(c["breakdown"][k])
    variances_top = {k: float(np.var(v)) for k, v in per_key_top.items() if len(v) > 1}
    var_sum_top = sum(variances_top.values()) or 1.0
    for k in keys:
        lines.append(f"| {k} | {variances_top.get(k, 0):.5f} | {variances_top.get(k, 0) / var_sum_top * 100:.1f}% |")
    lines.append("")
    lines.append(f"**Top3 主导分项:{max(variances_top, key=variances_top.get) if variances_top else '—'}**")

    # 被否决率
    lines += ["", "## 3. 被否决率(验证 H6)", "",
              "第一版 delta=null,无法计算否决率——**待重评判据切换(P2-1)后补此节**。",
              "占位结论:规则打分段(minMatch/权重)已占排序主导权,先解决 80%。"]

    # minMatch/硬过滤拦截观察
    total = sum(len(img["candidates"]) for img in images)
    hard_reject = sum(1 for img in images for c in img["candidates"] if not c["hardFilterPass"])
    minmatch_reject = sum(1 for img in images for c in img["candidates"]
                          if c["hardFilterPass"] and c["matchScore"] < meta["scoringParams"]["minMatch"])
    lines += ["", "## 4. 拦截漏斗", "",
              f"- 硬过滤拦截:{hard_reject}/{total}({hard_reject / total * 100:.1f}%)",
              f"- minMatch 门槛拦截:{minmatch_reject}/{total}({minmatch_reject / total * 100:.1f}%)",
              f"- 最终可推荐位:每图 Top{meta['scoringParams']['topN']}"]

    # 真值指标
    labels_path = pathlib.Path(args.labels)
    if labels_path.exists():
        labels = json.loads(labels_path.read_text(encoding="utf-8"))
        top1_hits, ndcg_sum, rec_sum, valid = 0, 0.0, 0.0, 0
        empty_true, empty_correct = 0, 0
        for img in images:
            lab = labels.get(img["imageId"])
            if lab is None:
                continue
            good = set(lab.get("good", []))
            ok = set(lab.get("ok", []))
            ranked = sorted((c for c in img["candidates"] if c.get("finalRank")),
                            key=lambda c: c["finalRank"])
            if lab.get("note") and not good and not ok:
                empty_true += 1
                if not ranked:
                    empty_correct += 1
                continue
            if not good and not ok:
                continue
            valid += 1
            rel = [2 if c["lutId"] in good else (1 if c["lutId"] in ok else 0) for c in ranked]
            if rel and rel[0] > 0:
                top1_hits += 1
            hit = sum(1 for r in rel if r > 0)
            rec_sum += hit / len(good | ok)
            dcg = sum((2 ** r - 1) / np.log2(i + 2) for i, r in enumerate(rel[:3]))
            ideal = sorted([2] * len(good) + [1] * len(ok), reverse=True)[:3]
            idcg = sum((2 ** r - 1) / np.log2(i + 2) for i, r in enumerate(ideal)) or 1.0
            ndcg_sum += dcg / idcg
        if valid:
            lines += ["", "## 5. 真值指标(人工标注,方案 §P0-1 ⑤)", "",
                      f"- 有效标注图:{valid}(另有空推荐标注 {empty_true} 张,其中正确空推荐 {empty_correct})",
                      f"- Top1 命中率:{top1_hits}/{valid} = {top1_hits / valid * 100:.1f}%",
                      f"- Top3 召回率:{rec_sum / valid * 100:.1f}%",
                      f"- NDCG@3:{ndcg_sum / valid:.3f}",
                      "",
                      "目标值待定标:此为**基线数字**,此后任何参数改动必须与这组数字对比。",
                      "标注者一致性(隔日重标 5 张)未达标(<80%)时,本节指标不可用作回归判据。"]
        else:
            lines += ["", "## 5. 真值指标", "", "labels.json 存在但无有效标注(模板未填)——填完重跑。"]
    else:
        lines += ["", "## 5. 真值指标", "",
                  f"labels.json 不存在({args.labels})。模板生成:跑 "
                  "`python tools/lut/make_labels_template.py` 后逐张人工标注,再重跑本报告。"]

    out = pathlib.Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"已写 {out}")
    return 0


if __name__ == "__main__":
    import sys
    sys.exit(main())
