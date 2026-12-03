#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
扫描 Kotlin 源码里「中文语境下的半角标点」。
判定：字符串字面量中，半角 , ; : 的左右至少一侧紧邻 CJK 字符，
      且该标点不是格式化占位/代码语法（简单启发式：排除 %s/${} 等）。

用法：
  python tools/scan_punct.py            # 打印清单
  python tools/scan_punct.py --json     # 输出 JSON 供批量修复
"""
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC_ROOTS = [
    "app/src/main/java",
    "feature/composition/src/main/java",
]

CJK = re.compile(r"[\u4e00-\u9fff\u3400-\u4dbf]")
# 匹配 Kotlin 双引号字符串字面量（含转义），不跨行
STR_LIT = re.compile(r'"((?:[^"\\\n]|\\.)*)"')


def iter_kotlin():
    for root in SRC_ROOTS:
        base = os.path.join(ROOT, root)
        for dirpath, _, files in os.walk(base):
            for f in files:
                if f.endswith(".kt"):
                    yield os.path.join(dirpath, f)


def scan_file(path):
    hits = []
    with open(path, "r", encoding="utf-8") as fh:
        lines = fh.readlines()
    for lineno, line in enumerate(lines, 1):
        stripped = line.lstrip()
        # 跳过纯注释行（// 与 * 开头），注释里的标点不影响 UI
        if stripped.startswith("//") or stripped.startswith("*") or stripped.startswith("/*"):
            continue
        for m in STR_LIT.finditer(line):
            lit = m.group(1)
            if not CJK.search(lit):
                continue
            for i, ch in enumerate(lit):
                if ch not in ",;:":
                    continue
                left = lit[i - 1] if i > 0 else ""
                right = lit[i + 1] if i + 1 < len(lit) else ""
                # 只处理「至少一侧是中文」的情形
                if not (CJK.search(left or " ") or CJK.search(right or " ")):
                    continue
                # 排除代码/格式片段：前后出现 $ { } /* 之类
                if left in "{/$" or right in "}/{":
                    continue
                hits.append({
                    "file": os.path.relpath(path, ROOT).replace("\\", "/"),
                    "line": lineno,
                    "col": m.start(1) + i,
                    "punct": ch,
                    "literal": lit,
                    "context": lit[max(0, i - 12): i + 13],
                })
    return hits


def main():
    all_hits = []
    for p in sorted(iter_kotlin()):
        all_hits.extend(scan_file(p))

    if "--json" in sys.argv:
        print(json.dumps(all_hits, ensure_ascii=False, indent=2))
        return

    by_file = {}
    for h in all_hits:
        by_file.setdefault(h["file"], []).append(h)

    print(f"总计 {len(all_hits)} 处\n")
    for f, hs in sorted(by_file.items(), key=lambda kv: -len(kv[1])):
        print(f"{f}  ({len(hs)})")
        for h in hs:
            print(f"  :{h['line']:<5} [{h['punct']}] …{h['context']}…")
    print()
    print("按文件计数:")
    for f, hs in sorted(by_file.items(), key=lambda kv: -len(kv[1])):
        print(f"  {len(hs):>2}  {f}")


if __name__ == "__main__":
    main()
