# -*- coding: utf-8 -*-
"""看 candidates.json 结构。"""
import json

d = json.load(open(
    r"<home>/AndroidStudioProjects/GalleryAI/outputs/lut-quality/candidates.json",
    encoding="utf-8"))
print(type(d))
if isinstance(d, dict):
    print("keys:", list(d.keys())[:6])
    imgs = d.get("images", d.get("results", []))
    if imgs:
        one = imgs[0]
        print("img keys:", list(one.keys())[:8] if isinstance(one, dict) else type(one))
        if isinstance(one, dict):
            for k in ("candidates", "luts", "rows"):
                if k in one:
                    print(k, "first:", json.dumps(one[k][0], ensure_ascii=False)[:300])
                    break
