# -*- coding: utf-8 -*-
"""P1-2c 回放对比:Top1 分布与 hueMatch 的影响统计。"""
import json

d = json.load(open(
    r"<home>/AndroidStudioProjects/GalleryAI/outputs/lut-quality/candidates.json",
    encoding="utf-8"))
imgs = d["images"] if isinstance(d, dict) and "images" in d else d
top1 = {}
hm_delta = 0.0
hm_pairs = 0
for img in imgs:
    cands = [c for c in img["candidates"] if c.get("hardFilterPass")]
    if not cands:
        continue
    best = max(cands, key=lambda c: c["matchScore"])
    top1[best["lutId"]] = top1.get(best["lutId"], 0) + 1
    hms = [c["breakdown"]["hueMatch"] for c in img["candidates"]
           if "hueMatch" in c.get("breakdown", {})]
    if hms:
        hm_delta += max(hms) - min(hms)
        hm_pairs += 1
print("Top1 分布:", top1)
print("hueMatch 极差均值: %.3f (n=%d)" % (hm_delta / max(hm_pairs, 1), hm_pairs))
