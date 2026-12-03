# -*- coding: utf-8 -*-
"""裁剪 grip_dark 的右侧胶囊区域。"""
from PIL import Image

src = Image.open(
    r"<PROJECT_ROOT>/.workbuddy/grip_dark.png"
)
w, h = src.size
crop = src.crop((int(w * 0.55), int(h * 0.35), w, int(h * 0.95)))
crop = crop.resize((int(crop.width * 1.5), int(crop.height * 1.5)))
crop.save(
    r"<PROJECT_ROOT>/.workbuddy/grip_dark_crop.png"
)
print("ok", crop.size)
