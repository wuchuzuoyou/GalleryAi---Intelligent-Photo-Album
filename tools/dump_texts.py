# -*- coding: utf-8 -*-
"""解析 uiautomator dump:输出 text/content-desc 与 bounds 的对应。"""
import re
import sys

path = sys.argv[1]
xml = open(path, encoding="utf-8").read()
for m in re.finditer(r'<node[^>]*?(?:text="([^"]*)")[^>]*?content-desc="([^"]*)"[^>]*?bounds="(\[[^"]*\])"', xml):
    t, d, b = m.group(1), m.group(2), m.group(3)
    if t or d:
        print("t=%r d=%r b=%s" % (t, d, b))
