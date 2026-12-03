# -*- coding: utf-8 -*-
"""从 uiautomator dump 里挑一个「照片格」的点击点。

写死坐标会被布局变化坑死(方格挡/拼贴挡高度不同、多选/滚动都会重排),
所以每次从 dump 现算:

    adb shell uiautomator dump /sdcard/x.xml && adb shell cat /sdcard/x.xml > x.xml
    python tools/pick_tile.py x.xml          # → "900 720"

挑选规则:clickable=true、宽高都 ≥120px、中心落在屏幕上半部分(避开底栏与
顶栏按钮),取面积最大者。找不到时退出码 1,调用方应视为"不在网格页"。
"""
import re
import sys

MIN_SIDE = 120
TOP_FRACTION = 0.55


def main():
    if len(sys.argv) < 2:
        print("用法: python tools/pick_tile.py <dump.xml>", file=sys.stderr)
        return 2
    xml = open(sys.argv[1], encoding="utf-8", errors="replace").read()

    screen = re.search(r'bounds="\[0,0\]\[(\d+),(\d+)\]"', xml)
    screen_h = int(screen.group(2)) if screen else 3200

    best = None
    for tag in re.findall(r"<node[^>]*>", xml):
        if 'clickable="true"' not in tag:
            continue
        b = re.search(r'bounds="\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]"', tag)
        if not b:
            continue
        l, t, r, bo = map(int, b.groups())
        w, h = r - l, bo - t
        if w < MIN_SIDE or h < MIN_SIDE:
            continue
        cy = (t + bo) // 2
        if cy > screen_h * TOP_FRACTION:      # 底栏区域,不是照片格
            continue
        area = w * h
        if best is None or area > best[0]:
            best = (area, (l + r) // 2, cy, (l, t, r, bo))

    if best is None:
        print("没有可点击的照片格(可能不在网格页)", file=sys.stderr)
        return 1
    print("%d %d" % (best[1], best[2]))
    return 0


if __name__ == "__main__":
    sys.exit(main())
