#!/usr/bin/env python3
"""Markdown -> 单文件 HTML 报告(零依赖)。

为 GalleryAI 的报告交付定制:
- 两套主题:dark(默认,保持与既有调用一致) / light(与 outputs/ 下 LUT 系列报告同款)
- 标题里的 (P0)/(P1)/(P2)/(P3) 自动加严重度色标(h3)
- 支持 代码块 / 表格 / 引用块(callout) / 嵌套列表 / 有序列表 / 行内 `code` **bold** [link](url)
- 表格单元格内的 \\| 转义竖线不会被误切列
- h2 >= 3 个时自动生成目录

用法:
    python tools/md2html.py <input.md> <output.html> [--light]
"""
from __future__ import annotations

import html
import pathlib
import re
import sys

# 严重度色标:h3 标题里出现 P0/P1/P2/P3 即着色。
# 兼容三种写法:`（P0）` / `（P0，说明）` / 行首 `P0-1 任务名`。
SEV_RE = re.compile(r"(?:^|[\s（(])(P[0-3])(?=[\s\-)），,、:：]|$)")

CSS_COMMON = """
*{box-sizing:border-box}
.wrap{max-width:960px;margin:0 auto}
h1{font-size:26px;margin:0 0 10px;padding-bottom:14px;border-bottom:1px solid var(--bd)}
h2{font-size:20px;margin:40px 0 14px;color:var(--accent)}
h3{font-size:16px;margin:28px 0 10px;padding:7px 0 7px 12px;border-left:3px solid var(--accent);
  background:var(--h3bg);border-radius:0 8px 8px 0}
h4{font-size:15px;margin:20px 0 8px;color:var(--tx2)}
p{margin:10px 0}
li{margin:5px 0}
ul,ol{margin:10px 0;padding-left:22px}
a{color:var(--accent)}
table{width:100%;border-collapse:collapse;margin:16px 0;font-size:13.5px;
  background:var(--card);border-radius:10px;overflow:hidden;border:1px solid var(--bd)}
th{background:var(--th);text-align:left;padding:9px 12px;font-weight:600;
  border-bottom:1px solid var(--bd)}
td{padding:9px 12px;border-bottom:1px solid var(--bd);vertical-align:top}
tr:last-child td{border-bottom:none}
code{background:var(--code);padding:1px 6px;border-radius:5px;font-size:12.5px;
  font-family:"Cascadia Mono",Consolas,"JetBrains Mono",monospace;color:var(--codeTx)}
pre{background:var(--pre);border:1px solid var(--bd);border-radius:10px;
  padding:14px 16px;overflow-x:auto;font-size:12.5px;line-height:1.7}
pre code{background:none;padding:0;color:var(--preTx)}
blockquote{margin:16px 0;background:var(--quote);border-left:3px solid var(--accent);
  border-radius:0 10px 10px 0;padding:12px 16px;color:var(--quoteTx);font-size:14px}
blockquote p{margin:6px 0}
hr{border:none;border-top:1px solid var(--bd);margin:36px 0}
.toc{background:var(--card);border:1px solid var(--bd);border-radius:10px;padding:14px 20px;
  margin:18px 0 8px;font-size:13.5px}
.toc b{display:block;margin-bottom:6px;color:var(--tx2)}
.toc a{display:inline-block;margin:2px 14px 2px 0;text-decoration:none}
footer{margin-top:50px;color:var(--tx2);font-size:12.5px;border-top:1px solid var(--bd);padding-top:14px}
h3.sev0{border-left-color:var(--p0);background:var(--sev0)}
h3.sev1{border-left-color:var(--p1);background:var(--sev1)}
h3.sev2{border-left-color:var(--p2);background:var(--sev2)}
h3.sev3{border-left-color:var(--p3);background:var(--sev3)}
"""

THEMES = {
    "dark": {
        "bg": "#16171a", "card": "#1e2024", "bd": "#2e3138", "tx": "#e6e6e6", "tx2": "#a8adb5",
        "accent": "#5DCAA5", "th": "#25282e", "code": "#25282e", "codeTx": "#9FE1CB",
        "pre": "#111318", "preTx": "#c8d0da", "quote": "#1c2b26", "quoteTx": "#a8c6bb",
        "h3bg": "rgba(93,202,165,.08)", "p0": "#f09595", "p1": "#fac775", "p2": "#85b7eb",
        "p3": "#b4b2a9", "sev0": "rgba(240,149,149,.10)", "sev1": "rgba(250,199,117,.10)",
        "sev2": "rgba(133,183,235,.10)", "sev3": "rgba(180,178,169,.10)",
    },
    "light": {
        "bg": "#f6f7f9", "card": "#ffffff", "bd": "#e6e9ed", "tx": "#1b1f24", "tx2": "#5c6670",
        "accent": "#c86a3c", "th": "#eef1f4", "code": "#f1f3f5", "codeTx": "#a5433a",
        "pre": "#1f2430", "preTx": "#dfe3ea", "quote": "#fdf0e8", "quoteTx": "#6b4a2f",
        "h3bg": "#fdf0e8", "p0": "#c0392b", "p1": "#b9770e", "p2": "#5b7fd4",
        "p3": "#6b7280", "sev0": "#fdecea", "sev1": "#fdf5e4",
        "sev2": "#eaf0fc", "sev3": "#f0f1f3",
    },
}


def inline(s: str) -> str:
    """行内标记:保护 <br> 与 `code` -> 转义 -> bold/链接 -> 还原。"""
    s = re.sub(r"<br\s*/?>", "\x00BR\x00", s)
    codes: list[str] = []

    def stash(m: re.Match[str]) -> str:
        codes.append(m.group(1))
        return f"\x00C{len(codes) - 1}\x00"

    s = re.sub(r"`([^`]+)`", stash, s)
    s = html.escape(s, quote=False)
    s = re.sub(r"\*\*([^*]+)\*\*", r"<strong>\1</strong>", s)
    s = re.sub(r"\[([^\]]+)\]\(([^)]+)\)", r'<a href="\2">\1</a>', s)
    for i, c in enumerate(codes):
        s = s.replace(f"\x00C{i}\x00", f"<code>{html.escape(c, quote=False)}</code>")
    return s.replace("\x00BR\x00", "<br>")


def split_row(line: str) -> list[str]:
    """按未转义的 | 切分,并还原 \\| 。"""
    body = line.strip()
    if body.startswith("|"):
        body = body[1:]
    if body.endswith("|") and not body.endswith("\\|"):
        body = body[:-1]
    return [p.replace(r"\|", "|").strip() for p in re.split(r"(?<!\\)\|", body)]


def slug(text: str, used: dict[str, int]) -> str:
    base = re.sub(r"[^0-9A-Za-z\u4e00-\u9fff]+", "-", text).strip("-").lower() or "sec"
    k = used.get(base, 0)
    used[base] = k + 1
    return base if k == 0 else f"{base}-{k}"


def convert(md: str) -> str:
    lines = md.split("\n")
    out: list[str] = []
    used: dict[str, int] = {}
    headings: list[tuple[int, str, str]] = []
    i, n = 0, len(lines)

    while i < n:
        line = lines[i].rstrip()

        if line.startswith("```"):
            buf: list[str] = []
            i += 1
            while i < n and not lines[i].startswith("```"):
                buf.append(lines[i])
                i += 1
            i += 1
            out.append("<pre><code>" + html.escape("\n".join(buf), quote=False) + "</code></pre>")
            continue

        if line.startswith("|") and i + 1 < n and re.match(r"^\|[\s:|-]+\|$", lines[i + 1].strip()):
            header = split_row(line)
            i += 2
            out.append("<table><thead><tr>" + "".join(f"<th>{inline(h)}</th>" for h in header) + "</tr></thead><tbody>")
            while i < n and lines[i].strip().startswith("|"):
                out.append("<tr>" + "".join(f"<td>{inline(c)}</td>" for c in split_row(lines[i])) + "</tr>")
                i += 1
            out.append("</tbody></table>")
            continue

        m = re.match(r"^(#{1,6})\s+(.*)$", line)
        if m:
            lvl = len(m.group(1))
            text = m.group(2).strip()
            plain = re.sub(r"[*`]", "", text)
            sid = slug(plain, used)
            sev = SEV_RE.search(text)
            cls = f' class="sev{sev.group(1)[1]}"' if (sev and lvl == 3) else ""
            if lvl <= 3:
                headings.append((lvl, text, sid))
            out.append(f'<h{lvl} id="{sid}"{cls}>{inline(text)}</h{lvl}>')
            i += 1
            continue

        if re.match(r"^-{3,}$", line.strip()):
            out.append("<hr>")
            i += 1
            continue

        if line.startswith(">"):
            buf: list[str] = []
            while i < n and lines[i].startswith(">"):
                buf.append(lines[i].lstrip(">").strip())
                i += 1
            joined = " ".join(x for x in buf if x)
            out.append(f"<blockquote><p>{inline(joined)}</p></blockquote>")
            continue

        if re.match(r"^\s*(?:[-*+]|\d+\.)\s+", line):
            items: list[tuple[int, str, bool]] = []
            while i < n and re.match(r"^\s*(?:[-*+]|\d+\.)\s+", lines[i]):
                cur = lines[i].rstrip()
                indent = len(cur) - len(cur.lstrip())
                ordered = bool(re.match(r"^\s*\d+\.", cur))
                text = re.sub(r"^\s*(?:[-*+]|\d+\.)\s+", "", cur)
                items.append((indent, text, ordered))
                i += 1
            base = min(x[0] for x in items)
            ordered_top = items[0][2]
            tag = "ol" if ordered_top else "ul"
            out.append(f"<{tag}>")
            depth = 0
            for indent, text, _o in items:
                want = 1 if indent > base else 0
                while depth < want:
                    out.append("<ul>")
                    depth += 1
                while depth > want:
                    out.append("</ul>")
                    depth -= 1
                out.append(f"<li>{inline(text)}</li>")
            while depth > 0:
                out.append("</ul>")
                depth -= 1
            out.append(f"</{tag}>")
            continue

        if not line.strip():
            i += 1
            continue

        buf: list[str] = []
        while i < n and lines[i].strip() and not re.match(
            r"^(#{1,6}\s|```|\||>|\s*(?:[-*+]|\d+\.)\s|-{3,}$)", lines[i]
        ):
            buf.append(lines[i].strip())
            i += 1
        if buf:
            out.append(f"<p>{inline(' '.join(buf))}</p>")
        else:
            i += 1

    body = "\n".join(out)
    toc = [h for h in headings if h[0] == 2]
    if len(toc) >= 3:
        links = "".join(
            f'<a href="#{sid}">{html.escape(re.sub(r"[*`]", "", t))}</a>' for _, t, sid in toc
        )
        body = body.replace("<h2", f'<div class="toc"><b>目录</b>{links}</div>\n<h2', 1)
    return body, (headings[0][1] if headings else "报告")


def main() -> int:
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    theme = "light" if "--light" in sys.argv else "dark"
    if len(args) < 2:
        print(__doc__)
        return 2
    src, dst = pathlib.Path(args[0]), pathlib.Path(args[1])
    body, title = convert(src.read_text(encoding="utf-8"))
    vars_ = THEMES[theme]
    root = ";".join(f"--{k}:{v}" for k, v in vars_.items())
    css = f":root{{{root}}}" + CSS_COMMON
    font = (
        '-apple-system,"Segoe UI","PingFang SC","Microsoft YaHei",sans-serif'
        if theme == "dark"
        else '"Segoe UI","PingFang SC","Microsoft YaHei",sans-serif'
    )
    tpl = (
        '<!DOCTYPE html>\n<html lang="zh-CN">\n<head>\n<meta charset="UTF-8">\n'
        '<meta name="viewport" content="width=device-width, initial-scale=1.0">\n'
        "<title>{{TITLE}}</title>\n<style>\n"
        f"body{{background:var(--bg);color:var(--tx);font:15px/1.75 {font};margin:0;"
        "padding:40px 24px 80px}}\n{{CSS}}\n</style>\n</head>\n<body>\n<div class=\"wrap\">\n"
        "{{BODY}}\n<footer>由 <code>tools/md2html.py</code> 从同名 Markdown 生成 · "
        "内容与 Markdown 严格一致</footer>\n</div>\n</body>\n</html>\n"
    )
    html_doc = (
        tpl.replace("{{TITLE}}", html.escape(re.sub(r"[*`]", "", title)))
        .replace("{{CSS}}", css)
        .replace("{{BODY}}", body)
    )
    dst.write_text(html_doc, encoding="utf-8")
    print(f"ok {dst} ({dst.stat().st_size} bytes, theme={theme})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
