# -*- coding: utf-8 -*-
"""从源图生成 GalleryAI 启动图标:
- mipmap-*/ic_launcher.png      传统图标(圆角+透明角)
- mipmap-*/ic_launcher_foreground.png  自适应图标前景层(图案居中,占安全区 66/108)
- 打印自适应背景主色,供 colors.xml 使用
"""
from PIL import Image, ImageDraw
import os

SRC = r"D:\下载\IMG_20260829_105151.png"
RES = r"<PROJECT_ROOT>\app\src\main\res"

DENSITIES = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}

src = Image.open(SRC).convert("RGBA")
w, h = src.size
side = min(w, h)
src = src.crop(((w - side) // 2, (h - side) // 2, (w + side) // 2, (h + side) // 2))  # 居中裁方

# ---- 1) 传统图标:圆角透明 ----
def rounded(im: Image.Image, radius_ratio: float) -> Image.Image:
    size = im.size[0]
    mask = Image.new("L", (size, size), 0)
    d = ImageDraw.Draw(mask)
    r = int(size * radius_ratio)
    d.rounded_rectangle([0, 0, size - 1, size - 1], radius=r, fill=255)
    out = im.copy()
    out.putalpha(mask)
    return out

legacy_src = rounded(src.resize((512, 512), Image.LANCZOS), 0.24)
for dpi, mul in DENSITIES.items():
    size = int(48 * mul)
    out_dir = os.path.join(RES, f"mipmap-{dpi}")
    os.makedirs(out_dir, exist_ok=True)
    legacy_src.resize((size, size), Image.LANCZOS).save(os.path.join(out_dir, "ic_launcher.png"))

# ---- 2) 自适应前景/背景:图案铺满遮罩窗口 ----
# 关键实测:HyperOS 遮罩只显示 108dp 画布中央约 66%(72dp),画布边缘内容不可见。
# - 前景铺满画布(100%) → 图案被放大 1.5 倍,只看到中央一块(真机截图证实)
# - 图案缩放到 66% → 恰好铺满可见窗口,完整设计稿 1:1 呈现
# 背景层取图案暗角色(近黑深蓝),若启动器窗口略大于 66%,露出的窄边与图案
# 暗色边缘融为一体,不可见。
sq = src.resize((512, 512), Image.LANCZOS)
SCALE = 0.66
c = int(512 * 0.10)
corner = Image.new("RGB", (c * 4, c), (0, 0, 0))
corner.paste(sq.crop((0, 0, c, c)).resize((c, c)), (0, 0))
corner.paste(sq.crop((512 - c, 0, 512, c)).resize((c, c)), (c, 0))
corner.paste(sq.crop((0, 512 - c, c, 512)).resize((c, c)), (c * 2, 0))
corner.paste(sq.crop((512 - c, 512 - c, 512, 512)).resize((c, c)), (c * 3, 0))
r, g, b = corner.resize((1, 1), Image.LANCZOS).getpixel((0, 0))
bg_rgb = (int(r) - 6 if r > 6 else 0, int(g) - 6 if g > 6 else 0, int(b) - 6 if b > 6 else 0)
print("adaptive background color: #%02X%02X%02X" % bg_rgb)

for dpi, mul in DENSITIES.items():
    canvas = int(108 * mul)
    out_dir = os.path.join(RES, f"mipmap-{dpi}")
    design = int(canvas * SCALE)
    scaled = sq.resize((design, design), Image.LANCZOS)
    off = (canvas - design) // 2
    fg = Image.new("RGBA", (canvas, canvas), (0, 0, 0, 0))
    fg.paste(scaled, (off, off), scaled)
    fg.save(os.path.join(out_dir, "ic_launcher_foreground.png"))
    bgp = Image.new("RGBA", (canvas, canvas), bg_rgb + (255,))
    bgp.save(os.path.join(out_dir, "ic_launcher_background.png"))

# ---- 3) 背景主色:取源图上部 10%-30% 高度、左右 15%-85% 区域的平均色 ----
top = src.crop((int(512 * 0.15), int(512 * 0.10), int(512 * 0.85), int(512 * 0.30))).resize((1, 1), Image.LANCZOS)
r, g, b, _ = top.getpixel((0, 0))
print("adaptive background color: #%02X%02X%02X" % (r, g, b))
print("done: legacy + foreground icons written")
