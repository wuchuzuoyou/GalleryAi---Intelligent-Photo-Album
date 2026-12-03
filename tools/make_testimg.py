# -*- coding: utf-8 -*-
"""生成删除测试用的纯色图片。"""
from PIL import Image

Image.new("RGB", (600, 800), (200, 80, 120)).save(
    r"<PROJECT_ROOT>/.workbuddy/delete_test.jpg", quality=90
)
print("ok")
