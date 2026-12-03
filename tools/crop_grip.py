# -*- coding: utf-8 -*-
"""放大 v361b 滚动截图里的竖向玻璃胶囊(左侧握持态)。"""
from PIL import Image

src = Image.open(r"<PROJECT_ROOT>/.workbuddy/v361b_photos_scrolled.png")
w, h = src.size
print("size:", w, h)
# 用户截图里胶囊在右侧;我的截图在左侧。裁左缘 0..w*0.28,竖向 0.52h..1.0h
crop = src.crop((0, int(h*0.52), int(w*0.30), h))
crop = crop.resize((crop.width*2, crop.height*2))
crop.save(r"<PROJECT_ROOT>/.workbuddy/grip_zoom.png")
print("saved", crop.size)
