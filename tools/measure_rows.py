# -*- coding: utf-8 -*-
"""精确测量照片页截图的行/列结构:
- 按整行像素方差找水平内容带(行);
- 每行内按列方差找单元格边界。
"""
import numpy as np
from PIL import Image

src = np.asarray(Image.open(
    r"<PROJECT_ROOT>/.workbuddy/v361b_photos.png").convert("L"),
    dtype=np.float32)
H, W = src.shape
# 跳过状态栏/顶栏,从日期头以下开始
top = int(H * 0.085)
g = src[top:]

# 行方差(每像素行)
row_std = g.std(axis=1)
is_content = row_std > 6.0   # 纯背景/留白 ~0 方差
bands = []
y = 0
while y < len(is_content):
    if is_content[y]:
        y0 = y
        while y < len(is_content) and is_content[y]:
            y += 1
        if y - y0 > 40:   # 忽略微小条带
            bands.append((y0 + top, y + top))
    else:
        y += 1

print("content bands (device px):")
for (y0, y1) in bands:
    seg = src[y0:y1]
    col_std = seg.std(axis=0)
    on = col_std > 6.0
    cells = []
    x = 0
    while x < W:
        if on[x]:
            x0 = x
            while x < W and on[x]:
                x += 1
            if x - x0 > 30:
                cells.append((x0, x))
        else:
            x += 1
    print("  y[%d..%d] h=%d cells=%s" % (y0, y1, y1 - y0, cells))
