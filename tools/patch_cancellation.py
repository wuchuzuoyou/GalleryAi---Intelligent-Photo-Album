# -*- coding: utf-8 -*-
"""为构图模块所有 catch (Throwable) 分支插入取消重抛。

背景:kotlinx 协程取消抛出的 CancellationException 是 Throwable 的子类,
被降级分支(返回 null / 空列表 / 默认分)吞掉后,换图时的 Job.cancel()
只能等到下一个挂起点才生效——中间的 CPU 循环与 native 推理不会立即停下。
"""
import re
import pathlib

ROOT = pathlib.Path(
    r"<PROJECT_ROOT>\feature\composition"
    r"\src\main\java\com\galleryai\composition"
)
PKG_UTIL = "com.galleryai.composition.util"
CALL = "rethrowIfCancellation()"
IMPORT_LINE = "import com.galleryai.composition.util.rethrowIfCancellation"

FILES = [
    "engine/ComposeEngine.kt",
    "engine/FaceAnalyzer.kt",
    "engine/NimaScorer.kt",
    "engine/SubjectSegmenter.kt",
    "ai/VisionEnhancer.kt",
    "util/ImageUtils.kt",
    "viewmodel/CropViewModel.kt",
]

CATCH_RE = re.compile(r"catch\s*\(\s*(_|\w+)\s*:\s*Throwable\s*\)\s*\{")
HEAD_RE = re.compile(r"catch\s*\(\s*(_|\w+)\s*:\s*Throwable\s*\)\s*\{")


def process(path: pathlib.Path) -> int:
    text = path.read_text(encoding="utf-8")
    count = 0
    out = []
    pos = 0
    for m in CATCH_RE.finditer(text):
        line_start = text.rfind("\n", 0, m.start()) + 1
        prefix = text[line_start:m.start()]
        line_indent = re.match(r"[ \t]*", prefix).group(0)   # 该行的缩进(前面可能有 "} ")
        name = m.group(1)
        if name == "_":
            name = "t"
        out.append(text[pos:m.start()])
        out.append("catch (%s: Throwable) {\n%s    %s.%s" % (name, line_indent, name, CALL))
        pos = m.end()
        count += 1
    out.append(text[pos:])
    text = "".join(out)

    if count == 0:
        return 0

    pkg = re.search(r"^package\s+([\w.]+)", text, re.M).group(1)
    if pkg != PKG_UTIL and IMPORT_LINE not in text:
        imports = list(re.finditer(r"^import .*$", text, re.M))
        last = imports[-1]
        text = text[: last.end()] + "\n" + IMPORT_LINE + text[last.end():]

    path.write_text(text, encoding="utf-8")
    return count


total = 0
for rel in FILES:
    n = process(ROOT / rel)
    total += n
    print("%-28s %2d 处" % (rel, n))
print("合计 %d 处" % total)
