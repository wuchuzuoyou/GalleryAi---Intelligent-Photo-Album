# -*- coding: utf-8 -*-
"""裁剪 Pad 推荐方案区截图。"""
from PIL import Image

src = Image.open(r"<home>/AndroidStudioProjects/GalleryAI/.workbuddy/pad_recs.png")
w, h = src.size
print("size", w, h)
crop = src.crop((0, int(h * 0.42), w, int(h * 0.68)))
crop = crop.resize((int(crop.width * 0.85), int(crop.height * 0.85)))
crop.save(r"<home>/AndroidStudioProjects/GalleryAI/.workbuddy/pad_recs_crop.png")
print("saved", crop.size)
