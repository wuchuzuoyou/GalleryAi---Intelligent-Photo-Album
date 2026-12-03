# -*- coding: utf-8 -*-
"""生成 EXIF 镜像(方向 2)样张,用于验证"预览 → 云端输入 → 裁剪 → 保存"四环节方向一致。

设计:画面强不对称,肉眼与脚本都能一语判定
  · 左 25% 纯红、右 25% 纯蓝、中间白底
  · 白底左侧写 "L",右侧写 "R"
  · 左上角一枚绿色方块(第二判据)

EXIF Orientation=2 的语义:存储像素是"水平镜像后"的形态,正确显示应左右翻转。
因此 存储=红左蓝右  →  正确显示 = 红右蓝左。
"""
import sys
from PIL import Image, ImageDraw

OUT = sys.argv[1] if len(sys.argv) > 1 else "exif_flip_h.jpg"
W, H = 1200, 800

img = Image.new("RGB", (W, H), (250, 250, 250))
d = ImageDraw.Draw(img)
band = W // 4
d.rectangle([0, 0, band, H], fill=(220, 30, 30))            # 左:红
d.rectangle([W - band, 0, W, H], fill=(30, 60, 220))        # 右:蓝
d.rectangle([0, 0, 120, 120], fill=(0, 160, 60))            # 左上:绿方块
d.ellipse([W // 2 - 70, H // 2 - 70, W // 2 + 70, H // 2 + 70], fill=(20, 20, 20))  # 中央黑圆

try:
    from PIL import ImageFont
    font = ImageFont.truetype("arial.ttf", 140)
except Exception:
    font = None
d.text((band + 60, H // 2 - 90), "L", fill=(0, 0, 0), font=font)
d.text((W - band - 160, H // 2 - 90), "R", fill=(0, 0, 0), font=font)

exif = Image.Exif()
exif[0x0112] = 2          # ORIENTATION_FLIP_HORIZONTAL
exif[0x010F] = "GalleryAI-Test"       # Make
exif[0x0110] = "EXIF-FLIP-H"          # Model
img.save(OUT, "JPEG", quality=95, exif=exif)
print("written %s  %dx%d  orientation=2(存储:左红右蓝;正确显示应为:左蓝右红)" % (OUT, W, H))
