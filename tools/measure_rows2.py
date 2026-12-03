# -*- coding: utf-8 -*-
"""测量指定截图的行/列结构(用法:python tools/measure_rows2.py <png路径>)"""
import sys
import numpy as np
from PIL import Image

path = sys.argv[1] if len(sys.argv) > 1 else \
    r"<PROJECT_ROOT>/.workbuddy/v361c_photos.png"
src = np.asarray(Image.open(path).convert("L"), dtype=np.float32)
H, W = src.shape
top = int(H * 0.085)
g = src[top:]
row_std = g.std(axis=1)
on = row_std > 6.0
y = 0
bands = []
while y < len(on):
    if on[y]:
        y0 = y
        while y < len(on) and on[y]:
            y += 1
        if y - y0 > 40:
            bands.append((y0 + top, y + top))
    else:
        y += 1
for y0, y1 in bands:
    seg = src[y0:y1]
    cs = seg.std(axis=0)
    c = cs > 6.0
    cells = []
    x = 0
    while x < W:
        if c[x]:
            x0 = x
            while x < W and c[x]:
                x += 1
            if x - x0 > 30:
                cells.append((x0, x))
        else:
            x += 1
    print("y[%d..%d] h=%d cells=%s" % (y0, y1, y1 - y0, cells))
