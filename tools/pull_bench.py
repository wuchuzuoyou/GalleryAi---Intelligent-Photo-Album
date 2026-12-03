# -*- coding: utf-8 -*-
"""v3.6 基准集构建:从真机均匀抽样照片拉回本机(拍摄时间跨全库分布)。"""
import re
import subprocess
import sys
import os

ADB = r"<ANDROID_SDK>/platform-tools/adb.exe"
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
LIST = os.path.join(ROOT, ".workbuddy", "all_images.txt")
PULLLIST = os.path.join(ROOT, ".workbuddy", "bench_pull.txt")
OUTDIR = os.path.join(ROOT, "benchmark_set")
COUNT = 24


def main():
    paths = []
    for line in open(LIST, encoding="utf-8"):
        m = re.search(r"_data=(.*)", line.strip())
        if m:
            paths.append(m.group(1))
    step = max(1, len(paths) // COUNT)
    sel = paths[::step][:COUNT]
    with open(PULLLIST, "w", encoding="utf-8") as f:
        f.write("\n".join(sel))

    os.makedirs(OUTDIR, exist_ok=True)
    ok = 0
    for i, p in enumerate(sel):
        ext = ".png" if p.lower().endswith(".png") else ".jpg"
        out = os.path.join(OUTDIR, "img_%02d%s" % (i, ext))
        r = subprocess.run([ADB, "pull", p, out], capture_output=True, text=True)
        if r.returncode == 0:
            ok += 1
        else:
            print("skip:", p, r.stderr.strip()[:100])
    print("pulled %d of %d (library=%d)" % (ok, len(sel), len(paths)))


if __name__ == "__main__":
    main()
