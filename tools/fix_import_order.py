# -*- coding: utf-8 -*-
"""把批处理追加到末尾的 import 挪到合理位置(项目 import 未严格排序,
统一落到首个 dagger/javax 之前,读起来与相邻项目内 import 同组)。"""
import pathlib
import re

ROOT = pathlib.Path(
    r"<PROJECT_ROOT>\feature\composition"
    r"\src\main\java\com\galleryai\composition"
)
IMP = "import com.galleryai.composition.util.rethrowIfCancellation"
FILES = [
    "engine/ComposeEngine.kt",
    "engine/FaceAnalyzer.kt",
    "engine/NimaScorer.kt",
    "engine/SubjectSegmenter.kt",
    "ai/VisionEnhancer.kt",
    "viewmodel/CropViewModel.kt",
]

for rel in FILES:
    p = ROOT / rel
    lines = p.read_text(encoding="utf-8").split("\n")
    lines = [l for l in lines if l.strip() != IMP]      # 摘掉末尾那行
    idxs = [i for i, l in enumerate(lines) if l.startswith("import ")]

    def last_with(prefix):
        hit = [i for i in idxs if lines[i].startswith(prefix)]
        return hit[-1] if hit else None

    anchor = None
    for prefix in ("import com.galleryai.", "import com.", "import ai.",
                   "import android.", "import "):
        anchor = last_with(prefix)
        if anchor is not None:
            break

    lines.insert(anchor + 1, IMP)
    p.write_text("\n".join(lines), encoding="utf-8")
    print("%-28s → 第 %d 行 import 之后" % (rel, anchor + 1))
