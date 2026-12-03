# -*- coding: utf-8 -*-
"""方案 4 图标区高倍放大。"""
from PIL import Image

src = Image.open(r"<home>/AndroidStudioProjects/GalleryAI/.workbuddy/pad_recs.png")
w, h = src.size
crop = src.crop((int(w * 0.85), int(h * 0.48), w, int(h * 0.66)))
crop = crop.resize((int(crop.width * 1.8), int(crop.height * 1.8)))
crop.save(r"<home>/AndroidStudioProjects/GalleryAI/.workbuddy/pad_plan4b.png")
print("saved", crop.size)
