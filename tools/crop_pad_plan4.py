# -*- coding: utf-8 -*-
"""裁剪方案 4(AI 视角)卡片区域。"""
from PIL import Image

src = Image.open(r"<home>/AndroidStudioProjects/GalleryAI/.workbuddy/pad_recs.png")
w, h = src.size
crop = src.crop((int(w * 0.72), int(h * 0.42), w, int(h * 0.72)))
crop.save(r"<home>/AndroidStudioProjects/GalleryAI/.workbuddy/pad_plan4.png")
print("saved", crop.size)
