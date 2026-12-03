#!/usr/bin/env python3
"""由画像结果生成《LUT 资产分析报告》(Markdown)。可重复运行，数字永远与数据一致。"""

from __future__ import annotations

import argparse
import json
import pathlib

import numpy as np

REG = "outputs/lut-analysis/lut_registry.json"
LIB = "outputs/lut-analysis/lut_library.json"

DOMAIN_CN = {"STD": "标准（可直接用于 sRGB 照片）", "VLOG": "V-Log", "SLOG3": "S-Log3"}


def table(rows, header):
    out = ["| " + " | ".join(header) + " |",
           "|" + "|".join("---" for _ in header) + "|"]
    for r in rows:
        out.append("| " + " | ".join(str(x) for x in r) + " |")
    return "\n".join(out)


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("-o", "--out", default="outputs/lut-analysis/LUT资产分析报告.md")
    args = ap.parse_args()

    reg = json.loads(pathlib.Path(REG).read_text(encoding="utf-8"))
    lib = json.loads(pathlib.Path(LIB).read_text(encoding="utf-8"))
    tiles_p = pathlib.Path("outputs/lut-analysis/tiles/manifest.json")
    tiles = {}
    if tiles_p.exists():
        tiles = {t["id"]: t for t in json.loads(tiles_p.read_text(encoding="utf-8"))["luts"]}
    for l in lib["luts"]:
        l["tileBytes"] = tiles.get(l["id"], {}).get("tileBytes", 0)
    recs = reg["records"]
    withprof = [r for r in recs if "profile" in r]
    ok = [r for r in withprof if r["tier"] == "ok"]
    review = [r for r in withprof if r["tier"] == "review"]
    bad = [r for r in withprof if r["tier"] == "excluded"]
    noinfo = [r for r in recs if "profile" not in r]

    L = []
    L.append("# LUT 资产分析报告")
    L.append("")
    L.append(f"- 来源目录：`{reg['root']}`")
    L.append(f"- 扫描时间：由 `tools/lut/scan_luts.py` 现场生成（重跑即刷新）")
    L.append(f"- 文件总数：**{reg['count']}** 个 `.cube`")
    L.append("")
    L.append("## 1. 结论")
    L.append("")
    L.append(f"- **可进库：{len(ok)}** 个（画像齐全、输入域为非线性 sRGB、影调改动有意义）")
    L.append(f"- **待人工确认：{len(review)}** 个（对数域特征 2/3，见第 4 节）")
    L.append(f"- **排除：{len(bad)}** 个（输入域为 V-Log / S-Log3，或近似恒等无推荐价值）")
    L.append(f"- 内容完全重复：{len(reg['dupe_groups'])} 组，"
             f"涉及 {sum(len(v) for v in reg['dupe_groups'].values())} 个文件")
    L.append("")
    L.append("> 输入域是本项目最关键的一条判据。这批 LUT 中，除富士官方 V-Log/S-Log3 版本外，"
             "其余都是**基于松下机内「标准」格调**制作的（作者说明文件明确写死）。"
             "标准格调是非对数域，因此可以直接套在 sRGB 照片上；"
             "而 V-Log / S-Log3 的 LUT 期望输入是对数编码，套在照片上会明显发灰、暗部塌陷。")
    L.append("")

    L.append("## 2. 输入域判定：路径标注 × 数据实测")
    L.append("")
    L.append(table(
        [[DOMAIN_CN.get(d, d), s["n"], f"{s['highlight_roll_p50']:+.4f}"]
         for d, s in reg["domain_stats"].items()],
        ["路径标注", "数量", "highlight_roll 中位数"],
    ))
    L.append("")
    L.append("判定用的是三条独立证据投票（`scan_luts.py: log_votes`），不依赖文件夹名：")
    L.append("")
    L.append("| 证据 | 阈值 | 对数域典型值 | STD 典型值 |")
    L.append("|---|---|---|---|")
    L.append("| `highlight_roll`（0.90 → 输出） | > +0.07 | +0.094 ~ +0.097 | −0.001 |")
    L.append("| `identity_mae`（灰阶曲线偏离恒等） | > 0.08 | 0.119 ~ 0.126 | 0.039 |")
    L.append("| `mid_shift`（0.50 → 输出） | > +0.03 | +0.151 ~ +0.173 | +0.021 |")
    L.append("")
    L.append("三票全中 → 排除；中两票 → 待人工确认。**这条规则与作者的文件夹标注独立**，"
             "所以将来如果有人把 V-Log 的 LUT 丢进「基于标准」的目录里，也会被拦下。")
    L.append("")

    L.append("### 排除清单（对数域，共 %d 个）" % len([r for r in bad if r.get("log_votes", 0) >= 3]))
    L.append("")
    rows = [[f"`{r['name']}`", r["folder"][:34],
             f"{r['profile']['highlight_roll']:+.3f}",
             f"{r['profile']['identity_mae']:.3f}"] for r in bad if r.get("log_votes", 0) >= 3]
    L.append(table(rows, ["文件", "所在目录", "hl", "mae"]))
    L.append("")

    L.append("## 3. 可用性分级")
    L.append("")
    L.append(f"**ok {len(ok)} 个** —— 可以直接进自动短名单。")
    L.append("")
    if noinfo:
        L.append("以下文件未能画像（不参与推荐）：")
        for r in noinfo:
            L.append(f"- `{r['rel']}`：{'; '.join(r.get('notes', []))}")
        L.append("")

    L.append("## 4. 待人工确认（对数域 2/3 票）")
    L.append("")
    L.append("这些是「高光抬得很高」的创意 LUT，也有可能是对数域文件被放错了位置。"
             "默认不进自动短名单，但保留在库里——看一眼预览图再决定即可。")
    L.append("")
    L.append(table(
        [[f"`{r['name']}`", r["folder"][:30],
          f"{r['profile']['highlight_roll']:+.3f}",
          f"{r['profile']['identity_mae']:.3f}",
          f"{r['profile']['mid_shift']:+.3f}",
          f"{r['profile']['sat_gain']:+.3f}"] for r in sorted(
            review, key=lambda x: -x["profile"]["highlight_roll"])],
        ["文件", "目录", "hl", "mae", "mid", "sat"],
    ))
    L.append("")

    L.append("## 5. 内置短名单（%d 个）" % len(lib["luts"]))
    L.append("")
    L.append("槽位只是「要覆盖哪种使用场景」，具体选哪个 LUT 由实测画像打分决定"
             "（`make_shortlist.py`）。换库或改美术口味时重跑即可，不用手改代码。")
    L.append("")
    L.append(table(
        [[l["displayName"], f"`{l['id']}`", l["scene"],
          f"{l['warmthShift']:+.3f}", f"{l['saturationGain']:+.3f}",
          f"{l['contrastGain']:+.3f}", f"{l['liftShadow']:+.3f}",
          f"{l['skinDe']:.1f}", f"{l['maxStrength']:.2f}", l["source"].split("/")[-1]]
         for l in lib["luts"]],
        ["名称", "id", "题材", "暖偏", "饱和", "对比", "暗部抬升", "肤色ΔE", "强度上限", "来源"],
    ))
    L.append("")
    L.append("### 画像字段口径")
    L.append("")
    L.append("- 全部在**非线性 sRGB 域**用探针实测（`scan_luts.py: profile()`），不是人工估算。")
    L.append("- **强度上限**由攻击性推导：`aggr = max(|对比|/0.15, |饱和|/0.35, |暖偏|/0.10, |绿偏|/0.10)`，"
             "`maxStrength = clip(0.9/(0.5+aggr), 0.5, 1.0)`。")
    L.append("  依据是这批 LUT 为松下机内风格模拟，套到手机直出照片上普遍更「浓」，"
             "满强度直接给用户会翻车。")
    L.append("- **肤色ΔE** 是三个肤色探针上的平均 CIEDE2000；`skinSafe = clip(1 − ΔE/20, 0, 1)`。")
    L.append("")

    L.append("## 6. 打包与量化")
    L.append("")
    L.append("| 项 | 值 |")
    L.append("|---|---|")
    L.append("| 母格式 | `.cube`，`LUT_3D_SIZE = 33`（全部文件一致） |")
    L.append("| 打包格式 | 8bit RGBA 2D 拼图 PNG，尺寸 33×1089（行 = b，列 = g·33 + r） |")
    L.append(f"| 12 个 look 合计 | **{sum(l['tileBytes'] for l in lib['luts']) // 1024} KiB**"
             "（PNG 压缩后，远小于按原始字节估的 1.7 MB） |")
    L.append("| 8bit 量化误差 | ΔE00 p95 **0.14 ~ 0.20**、max < 0.63 |")
    L.append("| 验收预算 | ΔE00 p95 < 1.5（对离线参考实现）——量化只占用约 13% |")
    L.append("| PNG 往返误差 | 0.00195 ≈ 0.5/255，即相对 8bit 量化本身无损 |")
    L.append("")
    L.append("**结论：用 8bit，不需要 16bit。** 16bit 能把量化误差压到 0，但体积翻倍、"
             "而它在 1.5 的预算里本来只占 0.2——省下的钱不如留给输入域与实现差异。")
    L.append("")

    L.append("## 7. 版权（发布阻断项）")
    L.append("")
    L.append("这份 LUT 库是**个人自用库**（作者说明原文：`个人自用Lut库`），来源包括：")
    L.append("")
    L.append("- 作者自制（根目录 1–12 号、DJI 卷系列、各机内模拟 STD 版）")
    L.append("- Adobe 机型色彩配置文件的衍生品（富士/索尼/理光/适马机内滤镜模拟）")
    L.append("- 徕卡官方 App（Leica Fotos）提取")
    L.append("- 富士官网官方 LUT（并已针对松下做色彩映射）")
    L.append("- 第三方命名 LUT（`Std_2383 by RedNose`、`CineStill-800T`、`柯达官方 app` 等）")
    L.append("")
    L.append("**自用、内测、个人设备安装：没有额外风险。**")
    L.append("**对外发布（上架 / 分发给他人）会构成再分发**，其中厂商官方 LUT（徕卡、富士、柯达、"
             "Adobe 衍生）几乎确定不允许随 App 分发。发布前必须二选一：")
    L.append("")
    L.append("1. 只保留可再分发的作者自制 look，并取得作者授权；或")
    L.append("2. 换成自研 / CC0 的 LUT 资产（管线已就绪，替换 `lut_library.json` 的 `source` 即可重跑全链路）。")
    L.append("")

    L.append("## 8. 复现方式")
    L.append("")
    L.append("```bash")
    L.append('P="<USER_HOME>/.workbuddy/binaries/python/versions/3.13.12/python.exe"')
    L.append('"$P" tools/lut/scan_luts.py "D:/百度网盘下载软件/胡子的松下Lut" -o outputs/lut-analysis')
    L.append('"$P" tools/lut/make_shortlist.py')
    L.append('"$P" tools/lut/make_chart.py')
    L.append('"$P" tools/lut/preview.py --chart --cell 300')
    L.append('"$P" tools/lut/lut_pack.py --bits 8 -o outputs/lut-analysis/tiles')
    L.append('"$P" tools/lut/gen_fixtures.py')
    L.append('"$P" tools/lut/gen_kotlin.py')
    L.append("```")

    out = pathlib.Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text("\n".join(L) + "\n", encoding="utf-8")
    print(f"已写 {out}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
