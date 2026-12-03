# -*- coding: utf-8 -*-
"""确认 registry 里 hue_affinity 已生成。"""
import json

d = json.load(open(
    r"<home>/AndroidStudioProjects/GalleryAI/outputs/lut-analysis/lut_registry.json",
    encoding="utf-8"))
n = sum(1 for r in d["records"] if "hue_affinity" in r.get("profile", {}))
print("records with hue_affinity:", n, "/", d["count"], "usable:", d["usable"])
# 抽样看 3 个
shown = 0
for r in d["records"]:
    p = r.get("profile", {})
    if "hue_affinity" in p and r.get("tier") == "ok" and shown < 5:
        print(r["rel"], "-> hue=%s gain=%s" % (p["hue_affinity"], p["hue_affinity_gain"]))
        shown += 1
