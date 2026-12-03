#!/usr/bin/env python3
"""EPUB / AZW3 -> Markdown 抽取器。

用法:
    python tools/extract_ebook.py <input.epub|azw3> <output.md>

按 OPF spine 顺序抽取正文，保留标题层级（h1-h6 -> #）、段落、列表、图注占位。
AZW3: 先用 mobi 包解包为临时目录，再按 epub 流程处理。
"""
import io
import os
import re
import sys
import zipfile
import posixpath
import html
from html.parser import HTMLParser

BLOCK = {"p", "div", "br", "li", "tr", "blockquote", "section", "article", "figure", "figcaption", "td"}
SKIP = {"script", "style", "head"}


class TextExtractor(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.buf = []
        self.skip_depth = 0
        self.href = None

    def handle_starttag(self, tag, attrs):
        a = dict(attrs)
        if tag in SKIP:
            self.skip_depth += 1
        elif tag == "img":
            src = a.get("src") or ""
            alt = (a.get("alt") or "").strip()
            if src and "cover" not in src.lower():
                name = posixpath.basename(src)
                self.buf.append(f"\n[插图 {name}{(' — ' + alt) if alt else ''}]\n")
        elif tag in ("h1", "h2", "h3", "h4", "h5", "h6"):
            self.buf.append("\n\n" + "#" * int(tag[1]) + " ")
        elif tag == "li":
            self.buf.append("\n- ")
        elif tag in BLOCK:
            self.buf.append("\n")

    def handle_endtag(self, tag):
        if tag in SKIP:
            self.skip_depth = max(0, self.skip_depth - 1)
        elif tag in ("h1", "h2", "h3", "h4", "h5", "h6"):
            self.buf.append("\n")
        elif tag in BLOCK:
            self.buf.append("\n")

    def handle_data(self, data):
        if self.skip_depth == 0:
            self.buf.append(data)


BOLD_HEADING_PATTERNS = [
    # calibre 风格: <p><a><span><span class="bold">标题</span></span></a></p>
    re.compile(r"<p[^>]*>\s*<a [^>]*>\s*<span[^>]*>\s*<span[^>]*bold[^>]*>(.*?)</span>\s*</span>\s*</a>\s*</p>", re.S),
    # calibre 风格: <p><span><span class="bold">标题</span></span></p>
    re.compile(r"<p[^>]*>\s*<span[^>]*>\s*<span[^>]*bold[^>]*>(.*?)</span>\s*</span>\s*</p>", re.S),
    # 简单加粗段落
    re.compile(r"<p[^>]*>\s*<span[^>]*bold[^>]*>(.*?)</span>\s*</p>", re.S),
]


def promote_bold_headings(raw):
    """把"整段只有加粗文字"的段落提升为 h3，供 calibre 系 epub 补偿缺失的标题标签。"""
    def repl(m):
        inner = m.group(1)
        plain = re.sub(r"<[^>]+>", "", inner)
        plain = html.unescape(plain).strip()
        if not plain or len(plain) > 45 or re.search(r"[。，；！？]", plain):
            return m.group(0)
        return f"<h3>{inner}</h3>"

    for pat in BOLD_HEADING_PATTERNS:
        raw = pat.sub(repl, raw)
    return raw


def clean(text):
    text = text.replace("\u3000", " ").replace("\xa0", " ")
    text = re.sub(r"[ \t]+\n", "\n", text)
    text = re.sub(r"\n{3,}", "\n\n", text)
    lines = [ln.rstrip() for ln in text.split("\n")]
    out = []
    for ln in lines:
        s = ln.strip()
        if s in ("-",):
            continue
        out.append(ln if s else "")
    text = "\n".join(out)
    text = re.sub(r"\n{3,}", "\n\n", text)
    # 去掉短小的纯页码行
    text = re.sub(r"\n\s*\d{1,4}\s*\n(?=\n|\Z)", "\n", text)
    return text.strip()


def opf_spine(z, opf_path):
    data = z.read(opf_path).decode("utf-8", "ignore")
    base = posixpath.dirname(opf_path)

    def resolve(p):
        p = p.replace("\\", "/")
        return posixpath.normpath(posixpath.join(base, p)) if base else posixpath.normpath(p)

    manifest = {}
    for m in re.finditer(r"<item\b[^>]*>", data):
        tag = m.group(0)
        idm = re.search(r'id="([^"]+)"', tag)
        href = re.search(r'href="([^"]+)"', tag)
        mt = re.search(r'media-type="([^"]+)"', tag)
        if idm and href:
            manifest[idm.group(1)] = (resolve(html.unescape(href.group(1))), mt.group(1) if mt else "")
    order = []
    for m in re.finditer(r"<itemref\b[^>]*>", data):
        idref = re.search(r'idref="([^"]+)"', m.group(0))
        if idref and idref.group(1) in manifest:
            order.append(manifest[idref.group(1)])
    if not order:
        order = [(n, "application/xhtml+xml") for n in sorted(z.namelist())
                 if n.lower().endswith((".html", ".xhtml", ".htm"))]
    return order


def find_opf(z):
    for n in z.namelist():
        if n.lower().endswith(".opf"):
            return n
    raise SystemExit("找不到 OPF")


def export(z, out_path, title):
    order = opf_spine(z, find_opf(z))
    parts = [f"<!-- 来源: {title} -->\n"]
    seen = set()
    for path, mt in order:
        if path in seen or not mt or "html" not in (mt or ""):
            continue
        seen.add(path)
        try:
            raw = z.read(path).decode("utf-8", "ignore")
        except KeyError:
            continue
        p = TextExtractor()
        p.feed(promote_bold_headings(raw))
        txt = clean("".join(p.buf))
        if len(txt) < 20:
            continue
        parts.append(txt)
    body = "\n\n".join(parts)
    with open(out_path, "w", encoding="utf-8") as f:
        f.write(body)
    return len(body), len(seen)


def main():
    src, dst = sys.argv[1], sys.argv[2]
    if src.lower().endswith(".azw3"):
        import mobi
        tmp, filepath = mobi.extract(src)
        target = filepath
        if target.lower().endswith((".azw", ".mobi")):
            raise SystemExit(f"mobi 解包未得到 epub/html: {target}")
        if os.path.isdir(target):
            cands = [os.path.join(r, f) for r, _, fs in os.walk(target) for f in fs if f.lower().endswith(".epub")]
            if not cands:
                raise SystemExit(f"目录内无 epub: {target}")
            target = cands[0]
        with zipfile.ZipFile(target) as z:
            n, k = export(z, dst, os.path.basename(src))
    else:
        with zipfile.ZipFile(src) as z:
            n, k = export(z, dst, os.path.basename(src))
    print(f"OK {dst} chars={n}")


if __name__ == "__main__":
    main()
