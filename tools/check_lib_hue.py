# -*- coding: utf-8 -*-
"""验证 lut_library.json 的 hue 字段。"""
import json

d = json.load(open(
    r"<home>/AndroidStudioProjects/GalleryAI/outputs/lut-analysis/lut_library.json",
    encoding="utf-8"))
print("count:", d["count"])
for l in d["luts"]:
    print("%-18s hue=%6.1f gain=%.3f" % (l["id"], l.get("hueAffinity", -1), l.get("hueAffinityGain", -1)))
