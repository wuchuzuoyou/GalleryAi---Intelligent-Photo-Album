# -*- coding: utf-8 -*-
"""裁剪握持态截图: grip_right / grip_settled 的右下区域放大。"""
from PIL import Image

for name in ("grip_right", "grip_settled"):
    src = Image.open(
        r"<PROJECT_ROOT>/.workbuddy/%s.png" % name
    )
    w, h = src.size
    crop = src.crop((int(w * 0.62), int(h * 0.45), w, h))
    crop = crop.resize((int(crop.width * 1.5), int(crop.height * 1.5)))
    out = r"<PROJECT_ROOT>/.workbuddy/%s_crop.png" % name
    crop.save(out)
    print(name, w, h, "->", crop.size)
