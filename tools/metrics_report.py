# -*- coding: utf-8 -*-
"""分析构图指标 JSONL,输出阶段分位数与候选池统计。

数据来源(debug 包):分析指标落在
    filesDir/metrics/composition_metrics.jsonl
取回:
    adb exec-out run-as com.galleryai cat files/metrics/composition_metrics.jsonl > metrics.jsonl
用法:
    python tools/metrics_report.py metrics.jsonl [--top 10]

输出用于回答 M2 的第一个问题:**先优化哪一段**——按 P95 排序,而不是凭源码猜。
"""
import argparse
import json
import statistics
import sys
from pathlib import Path

STAGE_ORDER = ["pre", "genA", "nimaB", "orig", "rulesC", "rot", "tail"]


def pct(values, p):
    """最近邻分位数,与 Kotlin 侧 CompositionMetrics.percentile 同口径。"""
    if not values:
        return 0
    s = sorted(values)
    rank = -(-p * len(s) // 100)          # ceil
    return s[max(0, min(len(s) - 1, rank - 1))]


def load(path):
    records = []
    for lineno, line in enumerate(Path(path).read_text(encoding="utf-8").splitlines(), 1):
        line = line.strip()
        if not line:
            continue
        try:
            records.append(json.loads(line))
        except json.JSONDecodeError as e:
            print("第 %d 行解析失败,已跳过:%s" % (lineno, e), file=sys.stderr)
    return records


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("path")
    ap.add_argument("--top", type=int, default=10, help="阶段耗时排序展示条数")
    ap.add_argument("--config", type=int, default=None,
                    help="只看某个规则并发档(records 里的 rulesParallelism)")
    args = ap.parse_args()

    records = load(args.path)
    if not records:
        print("没有可用的记录(文件为空或全部解析失败)")
        return 1

    # 配置分布:不同配置的样本混在一起统计,分位数会骗人
    from collections import Counter
    dist = Counter(r.get("rulesParallelism", -1) for r in records)
    print("配置分布(rulesParallelism):%s"
          % ", ".join("%s×%d" % (k if k >= 0 else "未标记", v) for k, v in sorted(dist.items())))
    if args.config is not None:
        records = [r for r in records if r.get("rulesParallelism") == args.config]
        if not records:
            print("该配置下没有样本")
            return 1

    n = len(records)
    print("样本数:%d" % n)

    totals = [r.get("totalMs", 0) for r in records]
    print("全链路耗时:P50=%d ms  P95=%d ms  max=%d ms  mean=%.1f ms"
          % (pct(totals, 50), pct(totals, 95), max(totals), statistics.mean(totals)))

    print("\n阶段耗时(ms)")
    print("%-8s %8s %8s %8s %8s %7s" % ("stage", "P50", "P95", "max", "mean", "占比P95"))
    rows = []
    for stage in STAGE_ORDER:
        vals = [r["stages"][stage] for r in records if stage in r.get("stages", {})]
        if not vals:
            continue
        rows.append((stage, pct(vals, 50), pct(vals, 95), max(vals), statistics.mean(vals)))
    total_p95 = pct(totals, 95) or 1
    for stage, p50, p95, mx, mean in sorted(rows, key=lambda x: -x[2])[: args.top]:
        print("%-8s %8d %8d %8d %8.1f %6.1f%%" % (stage, p50, p95, mx, mean, 100.0 * p95 / total_p95))

    print("\n候选池")
    gen = [r["pool"]["generated"] for r in records if "pool" in r]
    kept = [r["pool"]["kept"] for r in records if "pool" in r]
    win = [r["pool"]["windowAdded"] for r in records if "pool" in r]
    fin = [r["pool"]["final"] for r in records if "pool" in r]
    if gen:
        rate = [k / g for k, g in zip(kept, gen) if g]
        print("生成候选:P50=%d  P95=%d" % (pct(gen, 50), pct(gen, 95)))
        print("粗筛保留:P50=%d  P95=%d   保留率 mean=%.1f%%  min=%.1f%%"
              % (pct(kept, 50), pct(kept, 95),
                 100.0 * statistics.mean(rate) if rate else 0,
                 100.0 * min(rate) if rate else 0))
        print("窗口补入:P50=%d  进入评分:P50=%d" % (pct(win, 50), pct(fin, 50)))
        scored = [r.get("scored", 0) for r in records]
        rotated = [r.get("rotated", 0) for r in records]
        print("评分候选:P50=%d (其中旋转 P50=%d)" % (pct(scored, 50), pct(rotated, 50)))
        degraded = sum(1 for r in records if not r.get("nimaAvailable", True))
        print("NIMA 降级样本:%d / %d" % (degraded, n))

    print("\n提示:粗筛保留率的目标(参考优质候选召回 ≥95%)需要「参考优质框」作分母。"
          "本文件 entries 里每条候选带 rect/kept/centerScore,配合人工标注的优质框即可离线计算;"
          "当前先看 min 与窗口补入是否兜住了被误筛的位置。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
