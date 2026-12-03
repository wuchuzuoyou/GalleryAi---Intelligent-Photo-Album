# -*- coding: utf-8 -*-
"""裁剪修复后的握持态截图(grip_after)右下区域。"""
from PIL import Image

src = Image.open(
    r"<PROJECT_ROOT>/.workbuddy/grip_after.png"
)
w, h = src.size
crop = src.crop((int(w * 0.62), int(h * 0.45), w, h))
crop = crop.resize((int(crop.width * 1.5), int(crop.height * 1.5)))
crop.save(
    r"<PROJECT_ROOT>/.workbuddy/grip_after_crop.png"
)
print("ok", crop.size)
