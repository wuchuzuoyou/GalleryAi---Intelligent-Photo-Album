#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""设置类页面底部安全区修复（一次性脚本，保留作口径记录）。

问题：MainActivity 开了 enableEdgeToEdge + targetSdk 35，导航栏 insets 不再被
系统自动消费。五个设置页都把 LazyColumn 写成 `padding(bottom = 24.dp)`，
24dp 是拍脑袋的固定值——手势导航下最后一项压在小白条区域，三键导航下被
导航栏整块盖住，滚到底也看不到。

改法：容器加 navigationBarsPadding() 收掉导航栏高度，再用 contentPadding
给 24dp 呼吸位（放 contentPadding 而不是外面 padding，滚到底时最后一项
能完全离开安全区，不会永远被切一刀）。
"""

from __future__ import annotations

import pathlib
import re

BASE = pathlib.Path("app/src/main/java/com/galleryai/ui/settings")
FILES = [
    "SettingsScreen.kt",
    "GlassSettingsScreen.kt",
    "AnimationSettingsScreen.kt",
    "ColorSettingsScreen.kt",
    "LutLibraryScreen.kt",
]

IMPORT_RE = re.compile(r"^import androidx\.compose\.foundation\.layout\.(\w+)$")
NEED = ["PaddingValues", "navigationBarsPadding"]

OLD = "        LazyColumn(modifier = Modifier.padding(bottom = 24.dp)) {"
NEW = """        LazyColumn(
            // 边缘到边后导航栏 insets 不会自动消费:固定 24dp 会让最后一项
            // 压在手势条/三键导航下方,滚到底也露不出来
            modifier = Modifier.navigationBarsPadding(),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {"""


def add_imports(lines: list[str]) -> list[str]:
    idxs = [i for i, l in enumerate(lines) if IMPORT_RE.match(l.rstrip("\n"))]
    if not idxs:
        raise SystemExit("没找到 layout 导入块")
    start, end = idxs[0], idxs[-1]
    names = {IMPORT_RE.match(lines[i].rstrip("\n")).group(1) for i in idxs}
    names.update(NEED)
    block = [f"import androidx.compose.foundation.layout.{n}" for n in sorted(names)]
    return lines[:start] + block + lines[end + 1:]


def main() -> int:
    for name in FILES:
        p = BASE / name
        raw = p.read_text(encoding="utf-8")
        nl = "\r\n" if "\r\n" in raw else "\n"
        lines = raw.split(nl)
        if OLD not in lines:
            print(f"跳过 {name}：未找到预期 LazyColumn 写法")
            continue
        lines = add_imports(lines)
        i = lines.index(OLD)
        lines[i:i + 1] = NEW.split("\n")
        p.write_text(nl.join(lines), encoding="utf-8", newline="")
        print(f"已改 {name}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
