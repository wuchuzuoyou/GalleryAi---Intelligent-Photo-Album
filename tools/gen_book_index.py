#!/usr/bin/env python3
"""扫描 outputs/books 下的 Markdown，生成 README 索引（字数/结构/来源）。"""
import os
import re
import time

ROOT = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "outputs", "books")
META = {
    "构图与取舍.md": ("《构图与取舍》", "李东遥 / 浙江传媒·摄影必修课丛书 / 2019", "EPUB 原生文本"),
    "摄影画面语言.md": ("《摄影画面语言》", "唐东平 / 浙江摄影出版社·北京电影学院教材 / 2020", "AZW3 → EPUB 解包"),
    "电影镜头设计_从构思到银幕.md": (
        "《电影镜头设计：从构思到银幕》插图第2版",
        "史蒂文·卡茨 / 2013",
        "扫描版 PDF → RapidOCR",
    ),
}
OMNIBUS = "摄影实战进阶宝典_全10册.md"


def stats(path):
    d = open(path, encoding="utf-8").read()
    cjk = len(re.findall(r"[\u4e00-\u9fff]", d))
    h2 = len(re.findall(r"^## .+$", d, re.M))
    h3 = len(re.findall(r"^### .+$", d, re.M))
    return cjk, h2, h3


def main():
    rows = []
    files = sorted(f for f in os.listdir(ROOT) if f.endswith(".md") and f != "README.md" and f != OMNIBUS)
    for f in files:
        p = os.path.join(ROOT, f)
        cjk, h2, h3 = stats(p)
        title, author, how = META.get(f, (f[:-3], "", "EPUB 原生文本"))
        rows.append((title, author, how, cjk, h2, h3, f))

    sub = os.path.join(ROOT, "摄影实战进阶宝典")
    subs = sorted(os.listdir(sub)) if os.path.isdir(sub) else []
    sub_cjk = sum(stats(os.path.join(sub, s))[0] for s in subs)

    lines = [
        "<!-- 由 tools/gen_book_index.py 生成 -->",
        "",
        "# 摄影/电影构图参考书库",
        "",
        f"3 本单行本 + 1 套 10 册丛书，共 {sum(r[3] for r in rows) + sub_cjk:,} 汉字。"
        f"（{time.strftime('%Y-%m-%d')} 转换）",
        "",
        "| 书名 | 作者 / 版本 | 汉字数 | 二/三级标题 | 转换方式 | 文件 |",
        "| --- | --- | --- | --- | --- | --- |",
    ]
    for title, author, how, cjk, h2, h3, f in rows:
        lines.append(f"| {title} | {author} | {cjk:,} | {h2}/{h3} | {how} | `{f}` |")
    if subs:
        lines.append(
            f"| 《摄影实战进阶宝典》全10册 | 宁思潇潇、张千里、琳赛·阿德勒 等 / 人民邮电 2020 "
            f"| {sub_cjk:,} | — | EPUB 原生文本 | `摄影实战进阶宝典/`（{len(subs)} 个分册）|"
        )

    lines += [
        "",
        "## 分册清单（摄影实战进阶宝典）",
        "",
    ]
    for i, s in enumerate(subs, 1):
        cjk = stats(os.path.join(sub, s))[0]
        lines.append(f"{i}. `{s}` — {cjk:,} 字")

    lines += [
        "",
        "## 说明",
        "",
        "- 正文为 Markdown 纯文本，`#`/`##`/`###` 对应章/节/小节；`[插图 xxx.jpg]` 是原书图片位置的占位标记（图片本身未导出）。",
        "- 扫描版 PDF 经 250dpi 渲染 + RapidOCR 识别，共 393 页；存在少量形近字错误（如「入/人」「昂/品」），引用原文时以语义为准。",
        "- `摄影实战进阶宝典_全10册.md` 是合订本（与上表 10 个分册内容相同），仅在需要整套检索时使用。",
        "",
        "## 复现",
        "",
        "```bash",
        "python tools/extract_ebook.py <book.epub|azw3> outputs/books/<name>.md",
        "python tools/ocr_pdf.py <scan.pdf> outputs/books/<name>.md --dpi 250",
        "python tools/gen_book_index.py",
        "```",
        "",
    ]
    open(os.path.join(ROOT, "README.md"), "w", encoding="utf-8").write("\n".join(lines))
    print("README.md 已更新")


if __name__ == "__main__":
    main()
