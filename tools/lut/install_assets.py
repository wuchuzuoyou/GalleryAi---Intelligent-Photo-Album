#!/usr/bin/env python3
"""把打好的拼图安装进模块 assets（集成期 S1 用）。

刻意做成"要显式调用才会发生"的一步：资产一旦进模块，就会随每次构建打进 APK，
而当前 LUT 来源是个人自用库，版权状态不允许对外发布（详见资产分析报告第 7 节）。
联调时再装，避免"顺手构建出一个带版权资产的内测包"。

用法：
    python tools/lut/install_assets.py            # 安装
    python tools/lut/install_assets.py --check    # 只校验已装的是否与清单一致
    python tools/lut/install_assets.py --remove   # 卸载（发布前清理）
"""

from __future__ import annotations

import argparse
import hashlib
import pathlib
import shutil
import sys

SRC = pathlib.Path("outputs/lut-analysis/tiles")
DST = pathlib.Path("feature/composition/src/main/assets/luts")

LICENSE_NOTE = """# LUT 资产许可说明

本目录下的拼图纹理由 `tools/lut/lut_pack.py` 从外部 LUT 库打包而来。

当前来源：个人自用 LUT 库（作者自制 + Adobe 色彩配置文件衍生 + 厂商官方 App/官网提取）。
**这些资产不得对外分发。** 自用、内测、个人设备安装没有问题；
上架或分发给他人前，必须替换为自研 / CC0 资产，或取得原作者对再分发的明确授权。

替换流程见 `outputs/LUT推荐-架构与集成方案-2026-09-19.md` 第 5 节；
换库后重跑 `lut_pack.py → gen_kotlin.py` 即可，Kotlin 代码不需要改。
"""


def sha1(p: pathlib.Path) -> str:
    return hashlib.sha1(p.read_bytes()).hexdigest()[:16]


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", action="store_true")
    ap.add_argument("--remove", action="store_true")
    args = ap.parse_args()

    if args.remove:
        if DST.exists():
            for f in DST.glob("*.png"):
                f.unlink()
            note = DST / "LICENSE.md"
            if note.exists():
                note.unlink()
            print(f"已清空 {DST}")
        else:
            print(f"{DST} 不存在")
        return 0

    manifest_p = SRC / "manifest.json"
    if not manifest_p.exists():
        print(f"找不到 {manifest_p}，请先跑 tools/lut/lut_pack.py", file=sys.stderr)
        return 1

    import json
    manifest = json.loads(manifest_p.read_text(encoding="utf-8"))["luts"]

    if args.check:
        bad = []
        for it in manifest:
            p = DST / it["tile"]
            if not p.exists():
                bad.append(f"缺失 {it['tile']}")
            elif sha1(p) != it["tileSha1"]:
                bad.append(f"内容不符 {it['tile']}（装在 {sha1(p)}，清单 {it['tileSha1']}）")
        if bad:
            print("校验失败：")
            for b in bad:
                print("  -", b)
            return 1
        print(f"校验通过：{len(manifest)} 个资产与清单一致，合计 "
              f"{sum((DST / i['tile']).stat().st_size for i in manifest) // 1024} KiB")
        return 0

    DST.mkdir(parents=True, exist_ok=True)
    total = 0
    for it in manifest:
        src = SRC / it["tile"]
        dst = DST / it["tile"]
        shutil.copyfile(src, dst)
        assert sha1(dst) == it["tileSha1"], f"{it['tile']} 复制后哈希不符"
        total += dst.stat().st_size
    (DST / "LICENSE.md").write_text(LICENSE_NOTE, encoding="utf-8")
    print(f"已安装 {len(manifest)} 个资产到 {DST}（{total // 1024} KiB）")
    print("提醒：这些资产不得对外分发，见同目录 LICENSE.md")
    return 0


if __name__ == "__main__":
    sys.exit(main())
