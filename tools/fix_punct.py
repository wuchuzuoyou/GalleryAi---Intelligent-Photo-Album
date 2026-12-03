#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""中文语境标点清洗：把字符串字面量里的半角 , ; : 换成全角 ，；：。

为什么需要它：
  UI 文案长期由多人多轮追加，半角逗号混进中文句子后，断句节奏与字宽都不对
  （半角逗号窄、后面不占位，中文排版里读起来像"卡了一下"）。ui.md 第一阶段
  要求全局清洗，人工逐条改 30+ 文件容易漏，且容易误伤代码。

规则（保守，宁可漏改不可错改）：
  1. 只处理双引号字符串字面量内部，绝不碰代码、注释；
  2. 只在该标点**左右至少一侧是汉字**时才替换 —— "1,000"、"12:30" 不受影响；
  3. `${...}` 模板表达式内部一律跳过；
  4. `"; "` 形式（冒号后跟空格）在转全角时吞掉那个空格，避免"： xxx"的怪间距；
  5. 想改的标点只有 , ; : 三种；括号不在本次范围（会改变文本宽度影响换行，需单独评估）。

用法：
    python tools/fix_punct.py            # 预览（dry-run，不写文件）
    python tools/fix_punct.py --apply    # 落盘
    python tools/fix_punct.py --apply --only LutCatalog.kt
"""

from __future__ import annotations

import argparse
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC_ROOTS = ["app/src/main/java", "feature/composition/src/main/java"]

CJK = re.compile(r"[\u4e00-\u9fff\u3400-\u4dbf]")
STR_LIT = re.compile(r'"((?:[^"\\\n]|\\.)*)"')
MAP = {",": "，", ";": "；", ":": "："}

# 这些文件里的字符串是「给模型看的 prompt 契约」，不是 UI 文案。
# 改标点等于改 prompt，会动 AI 输出行为（且 VisionEnhancerTest 钉死了框架），
# 明确排除，只允许人工逐条处理其中的 UI 提示与错误消息。
EXCLUDE_FILES = {
    "VisionEnhancer.kt",
}


def template_spans(lit: str) -> list[tuple[int, int]]:
    """找出 ${...} 的 [start,end) 区间，嵌套按花括号配平。"""
    spans = []
    i = 0
    while True:
        j = lit.find("${", i)
        if j < 0:
            break
        depth = 1
        k = j + 2
        while k < len(lit) and depth:
            if lit[k] == "{":
                depth += 1
            elif lit[k] == "}":
                depth -= 1
            k += 1
        spans.append((j, k))
        i = k
    return spans


def fix_literal(lit: str) -> tuple[str, list[str]]:
    spans = template_spans(lit)
    out = []
    changes = []
    i = 0
    n = len(lit)
    while i < n:
        if any(s <= i < e for s, e in spans):
            # 模板内部原样复制
            e = next(e for s, e in spans if s <= i < e)
            out.append(lit[i:e])
            i = e
            continue
        ch = lit[i]
        if ch in MAP:
            left = lit[i - 1] if i > 0 else ""
            right = lit[i + 1] if i + 1 < n else ""
            if CJK.search(left) or CJK.search(right):
                out.append(MAP[ch])
                changes.append(f"{ch}->{MAP[ch]} @…{lit[max(0, i-10):i+11]}…")
                i += 1
                # 冒号后跟空格：吞掉，避免全角冒号后多一格
                if ch == ":" and i < n and lit[i] == " " and (i + 1 >= n or not CJK.search(lit[i + 1])):
                    i += 1
                continue
        out.append(ch)
        i += 1
    return "".join(out), changes


def iter_files(only: str | None, allow_excluded: bool = False):
    for root in SRC_ROOTS:
        base = os.path.join(ROOT, root)
        for dirpath, _, files in os.walk(base):
            for f in files:
                if not f.endswith(".kt"):
                    continue
                if f in EXCLUDE_FILES and not allow_excluded:
                    continue
                if only and f != only:
                    continue
                yield os.path.join(dirpath, f)


def parse_ranges(spec: str | None) -> list[tuple[int, int]] | None:
    """把 "232-279,690-720" 解析成区间列表；None 表示不限制。"""
    if not spec:
        return None
    out = []
    for part in spec.split(","):
        part = part.strip()
        if not part:
            continue
        if "-" in part:
            a, b = part.split("-", 1)
            out.append((int(a), int(b)))
        else:
            out.append((int(part), int(part)))
    return out


def in_ranges(lineno: int, ranges: list[tuple[int, int]] | None) -> bool:
    if ranges is None:
        return True
    return any(a <= lineno <= b for a, b in ranges)


def process(path: str, apply: bool, ranges=None) -> tuple[int, list[str]]:
    with open(path, "r", encoding="utf-8", newline="") as fh:
        text = fh.read()
    # 保留原始换行风格
    nl = "\r\n" if "\r\n" in text else "\n"
    lines = text.split(nl)
    total = 0
    log = []
    for idx, line in enumerate(lines):
        if not in_ranges(idx + 1, ranges):
            continue
        stripped = line.lstrip()
        if stripped.startswith("//") or stripped.startswith("*") or stripped.startswith("/*"):
            continue
        if '"' not in line:
            continue

        def repl(m):
            nonlocal total
            new, changes = fix_literal(m.group(1))
            if changes:
                total += len(changes)
                for c in changes:
                    log.append(f"  :{idx + 1} {c}")
                return '"' + new + '"'
            return m.group(0)

        newline = STR_LIT.sub(repl, line)
        if newline != line:
            assert newline.count('"') == line.count('"'), f"引号数变化 {path}:{idx+1}"
            lines[idx] = newline

    if apply and total:
        with open(path, "w", encoding="utf-8", newline="") as fh:
            fh.write(nl.join(lines))
    return total, log


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--apply", action="store_true")
    ap.add_argument("--only", default=None, help="只处理某个文件名，如 LutCatalog.kt")
    ap.add_argument("--lines", default=None, help="只处理指定行区间，如 232-279,690-720")
    ap.add_argument("--quiet", action="store_true")
    ap.add_argument("--allow-excluded", action="store_true",
                    help="连 prompt 契约文件一起处理（必须配合 --lines 限定行区间）")
    args = ap.parse_args()

    ranges = parse_ranges(args.lines)
    grand = 0
    touched = []
    for p in sorted(iter_files(args.only, args.allow_excluded)):
        n, log = process(p, args.apply, ranges)
        if n:
            grand += n
            touched.append((os.path.relpath(p, ROOT).replace("\\", "/"), n))
            if not args.quiet:
                print(f"{os.path.relpath(p, ROOT)}  {n}")
                for l in log:
                    print(l)

    print()
    print(("已写入" if args.apply else "预览") + f"：{grand} 处，{len(touched)} 个文件")
    for f, n in sorted(touched, key=lambda x: -x[1]):
        print(f"  {n:>4}  {f}")
    if not args.apply:
        print("\n加 --apply 落盘")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
