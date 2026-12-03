# -*- coding: utf-8 -*-
"""裁剪 v361b 首屏截图关键区域,细看行结构。"""
from PIL import Image

src = Image.open(r"<PROJECT_ROOT>/.workbuddy/v361b_photos.png")
w, h = src.size
print("size:", w, h)
# 区域 A:row1 右侧(疑似第三格)
src.crop((int(w*0.70), int(h*0.14), w, int(h*0.32))).resize((int(w*0.30*1.6), int(h*0.18*1.6))).save(
    r"<PROJECT_ROOT>/.workbuddy/crop_regionA.png")
# 区域 B:row1 之下的满宽内容顶部
src.crop((0, int(h*0.27), w, int(h*0.50))).save(
    r"<PROJECT_ROOT>/.workbuddy/crop_regionB.png")
print("done")
