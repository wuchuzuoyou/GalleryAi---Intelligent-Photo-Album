# -*- coding: utf-8 -*-
"""测量查看器照片显示区域占比(修高像素显示小 bug 的验收)。"""
import sys
import numpy as np
from PIL import Image

path = sys.argv[1] if len(sys.argv) > 1 else \
    r"<home>/AndroidStudioProjects/GalleryAI/.workbuddy/hd_fixed.png"
img = np.asarray(Image.open(path).convert("RGB"))
h, w, _ = img.shape
gray = img.mean(axis=2)
mid = gray[int(h * 0.15):int(h * 0.85)]
mask = mid < 230
rows = mask.any(axis=1)
cols = mask.any(axis=0)
ys = np.where(rows)[0]
xs = np.where(cols)[0]
print("screen %dx%d" % (w, h))
if len(xs):
    bw = xs.max() - xs.min()
    bh = ys.max() - ys.min()
    print("photo bbox: x[%d..%d] y[%d..%d] -> %dx%d (%.1f%% x %.1f%%)" % (
        xs.min(), xs.max(), ys.min() + int(h * 0.15), ys.max() + int(h * 0.15),
        bw, bh, bw / w * 100, bh / h * 100))
else:
    print("no photo content detected")
