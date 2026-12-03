# -*- coding: utf-8 -*-
"""裁剪 LUT 面板下半部(AI 结果列表)。"""
from PIL import Image

src = Image.open(r"<home>/AndroidStudioProjects/GalleryAI/.workbuddy/pad_lut_ai2.png")
w, h = src.size
crop = src.crop((0, int(h * 0.75), w, h))
crop.save(r"<home>/AndroidStudioProjects/GalleryAI/.workbuddy/pad_lut_ai2_crop.png")
print("saved", crop.size)
