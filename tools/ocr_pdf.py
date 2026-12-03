#!/usr/bin/env python3
"""扫描版 PDF -> Markdown（RapidOCR 中文 OCR）。

用法:
    python tools/ocr_pdf.py <input.pdf> <output.md> [--start N] [--end M] [--dpi 200]

逐页渲染 -> OCR -> 按行合并（同段行自动拼接，短行/数字行保留换行）。
每页 OCR 结果追加写入 <output>.jsonl，支持中断续跑。
"""
import argparse
import json
import os
import re
import sys
import time

import fitz  # PyMuPDF
import numpy as np
from rapidocr_onnxruntime import RapidOCR

CJK = re.compile(r"[\u4e00-\u9fff]")


def page_to_text(ocr, img):
    """返回 (text, n_boxes)。boxes 按 y 排序后做行合并。"""
    res, _ = ocr(img)
    if not res:
        return "", 0
    rows = []
    for box, txt, score in res:
        ys = [p[1] for p in box]
        xs = [p[0] for p in box]
        rows.append((min(ys), max(ys), min(xs), max(xs), txt, score))
    rows.sort(key=lambda r: (r[0], r[2]))

    lines = []
    for r in rows:
        cy = (r[0] + r[1]) / 2
        h = r[1] - r[0]
        placed = False
        for ln in lines:
            if abs(ln["cy"] - cy) < max(h, ln["h"]) * 0.5:
                ln["parts"].append((r[2], r[4]))
                ln["cy"] = (ln["cy"] + cy) / 2
                placed = True
                break
        if not placed:
            lines.append({"cy": cy, "h": h, "parts": [(r[2], r[4])]})

    lines.sort(key=lambda l: l["cy"])
    texts = ["".join(t for _, t in sorted(l["parts"], key=lambda p: p[0])) for l in lines]
    return "\n".join(texts), len(rows)


def merge_lines(text):
    """把 OCR 的硬换行合并成自然段，并识别章节/小节标题。"""
    raw = [ln.strip() for ln in text.split("\n") if ln.strip()]
    # 丢弃纯页码行
    raw = [ln for ln in raw if not re.fullmatch(r"\d{1,3}", ln)]

    # "3.8" + "墨水和炭粉" -> 小节标题
    heads = []
    i = 0
    while i < len(raw):
        s = raw[i]
        if re.fullmatch(r"\d+\.\d+", s) and i + 1 < len(raw) and len(raw[i + 1]) <= 24:
            heads.append(("### " + s + " " + raw[i + 1]).rstrip())
            i += 2
            continue
        m = re.fullmatch(r"(\d+\.\d+)\s*(\S{1,24})", s)
        if m and not re.search(r"[。，；！？、]", m.group(2)):
            heads.append("### " + m.group(1) + " " + m.group(2))
            i += 1
            continue
        m = re.fullmatch(r"(第[一二三四五六七八九十]+章)\s*(.{0,18})", s)
        if m and not re.search(r"[。，；！？]", m.group(2)):
            heads.append(("## " + m.group(1) + " " + m.group(2)).rstrip())
            i += 1
            continue
        heads.append(s)
        i += 1

    out = []
    buf = ""
    for s in heads:
        if s.startswith("#"):
            if buf:
                out.append(buf)
                buf = ""
            out.append(s)
            continue
        if not buf:
            buf = s
            continue
        ends_sentence = buf[-1] in "。！？；：…」』）】"
        short = len(buf) <= 14
        if ends_sentence or short:
            out.append(buf)
            buf = s
        else:
            buf += s
    if buf:
        out.append(buf)
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("pdf")
    ap.add_argument("out")
    ap.add_argument("--start", type=int, default=1)
    ap.add_argument("--end", type=int, default=0)
    ap.add_argument("--dpi", type=int, default=250)
    a = ap.parse_args()

    doc = fitz.open(a.pdf)
    n = len(doc)
    end = a.end or n
    cache = a.out + ".jsonl"
    done = {}
    if os.path.exists(cache):
        for line in open(cache, encoding="utf-8"):
            try:
                o = json.loads(line)
                done[o["page"]] = o["text"]
            except Exception:
                pass
        print(f"续跑：已有 {len(done)} 页缓存", flush=True)

    ocr = RapidOCR()
    zoom = a.dpi / 72.0
    mat = fitz.Matrix(zoom, zoom)
    t0 = time.time()
    max_run = 0

    def flush(all_texts):
        parts = [f"<!-- 来源: {os.path.basename(a.pdf)} | OCR(dpi={a.dpi}) -->\n"]
        for p in sorted(all_texts):
            body = "\n\n".join(merge_lines(all_texts[p]))
            if body.strip():
                parts.append(f"<!-- page {p} -->\n\n{body}")
        with open(a.out, "w", encoding="utf-8") as f:
            f.write("\n\n".join(parts))

    f_cache = open(cache, "a", encoding="utf-8")
    for i in range(a.start - 1, end):
        pg = i + 1
        if pg in done:
            continue
        pix = doc[i].get_pixmap(matrix=mat, colorspace=fitz.csGRAY)
        img = np.frombuffer(pix.samples, dtype=np.uint8).reshape(pix.height, pix.width)
        txt, nb = page_to_text(ocr, img)
        done[pg] = txt
        f_cache.write(json.dumps({"page": pg, "text": txt}, ensure_ascii=False) + "\n")
        f_cache.flush()
        el = time.time() - t0
        cnt = pg - a.start + 1
        print(f"page {pg}/{end} boxes={nb} chars={len(txt)} avg={el/max(cnt,1):.2f}s", flush=True)
        if cnt % 25 == 0:
            flush(done)
            max_run = 0
    f_cache.close()
    flush(done)
    print(f"DONE {a.out} total_pages={len(done)} elapsed={time.time()-t0:.0f}s", flush=True)


if __name__ == "__main__":
    main()
