#!/usr/bin/env python3
"""把悬浮底栏的液态玻璃观感恢复到 3.10.35(vc124)时期的默认档。

背景
----
3.10.35 的玻璃代码与当前 HEAD 完全一致(`git diff 08f633c..HEAD` 对
ReferenceBottomBar / GlassNavBar / liquid / GlassSettingsScreen 无改动),
所以"观感不对"只可能来自设备上的 SharedPreferences 值——测试期用 run-as
做过 prefs A/B,可能把 glass_nav 或 bar_style 留下了非默认值。

做法
----
1. force-stop,避免 App 退出时把内存里的旧值写回覆盖我们的修改;
2. 拉出 ui_prefs.xml(同时留一份 .bak.<时间戳> 在本地 tools/_prefs_backup/);
3. 置 glass_nav=true、bar_style=liquid,并**删掉**各玻璃参数键——
   缺失键在 BottomBarPrefs.tweaks() 里会自动回落到设计默认值
   (19dp 模糊 / 58% 浓度 / 13dp 折射 / 16% 边缘 / 0.68 高光 / 色散开 / 色彩增强开
   / 投影 1.0 / 药丸 0.26+1.0+0.55),比硬写一遍数字更干净,也能顺带清掉
   测试期被调歪的值;
4. 用 stdin 推回(run-as 有写权限),回读校验后拉起 App。

用法
----
    python tools/restore_glass.py              # 恢复
    python tools/restore_glass.py --dry-run    # 只打印将要做的改动
    python tools/restore_glass.py --restore-backup  # 用最近一份备份回滚
"""

from __future__ import annotations

import argparse
import os
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

ADB = r"<ANDROID_SDK>\platform-tools\adb.exe"
PKG = "com.galleryai"
PREFS = "shared_prefs/ui_prefs.xml"
BACKUP_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "_prefs_backup")

# 需要清掉、让代码默认值生效的键(见 BottomBarPrefs.tweaks())
TWEAK_KEYS = [
    "bar_blur_radius",
    "bar_tint_alpha",
    "bar_liq_refraction",
    "bar_liq_edge",
    "bar_liq_highlight",
    "bar_dispersion",
    "bar_vibrancy",
    "bar_shadow",
    "pill_tint",
    "pill_lens",
    "pill_border",
]


def adb(serial: str, *args: str, stdin: bytes | None = None) -> bytes:
    cmd = [ADB, "-s", serial, *args]
    p = subprocess.run(cmd, input=stdin, capture_output=True)
    if p.returncode != 0:
        raise RuntimeError(
            "adb 失败: %s\n%s" % (" ".join(cmd), p.stderr.decode("utf-8", "replace"))
        )
    return p.stdout


def read_prefs(serial: str) -> str:
    """读取 ui_prefs.xml;不存在时返回空字符串(由调用方造一份最小的)。"""
    out = adb(serial, "shell", "run-as", PKG, "cat", PREFS)
    return out.decode("utf-8", "replace")


def apply_restore(xml_text: str) -> tuple[str, list[str]]:
    """返回 (新 xml, 变更说明)。"""
    changes: list[str] = []
    if xml_text.strip():
        root = ET.fromstring(xml_text)
    else:
        root = ET.Element("map")
        changes.append("新建 ui_prefs.xml")

    def set_value(tag: str, name: str, value: str) -> None:
        node = root.find(f"{tag}[@name='{name}']")
        if node is None:
            node = ET.SubElement(root, tag, {"name": name})
            changes.append(f"{name}: (无) -> {value}")
        elif node.get("value") != value:
            changes.append(f"{name}: {node.get('value')} -> {value}")
            node.set("value", value)

    set_value("boolean", "glass_nav", "true")
    set_value("string", "bar_style", "liquid")

    for key in TWEAK_KEYS:
        for child in list(root):
            if child.get("name") == key:
                changes.append(f"{key}: {child.get('value')} -> (删除,回落默认)")
                root.remove(child)

    body = ET.tostring(root, encoding="unicode")
    # SharedPreferences 不接受自闭合标签外的任何简写,统一成 <x name=".." value=".." />
    body = body.replace(" />", "/>")
    xml_out = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n" + body + "\n"
    return xml_out, changes


def push_prefs(serial: str, xml_text: str) -> None:
    adb(
        serial,
        "shell",
        "run-as",
        PKG,
        "sh",
        "-c",
        f"cat > {PREFS}",
        stdin=xml_text.encode("utf-8"),
    )


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--serial", default="<device>", help="设备序列号")
    ap.add_argument("--dry-run", action="store_true")
    ap.add_argument("--restore-backup", action="store_true")
    ap.add_argument("--no-start", action="store_true", help="改完不拉起 App")
    args = ap.parse_args()

    os.makedirs(BACKUP_DIR, exist_ok=True)
    stamp = time.strftime("%Y%m%d-%H%M%S")

    if args.restore_backup:
        files = sorted(f for f in os.listdir(BACKUP_DIR) if f.endswith(".xml"))
        if not files:
            print("没有可用备份")
            return 2
        src = os.path.join(BACKUP_DIR, files[-1])
        xml_text = open(src, encoding="utf-8").read()
        print(f"用备份回滚: {src}")
        changes = ["整份回滚"]
    else:
        adb(args.serial, "shell", "am", "force-stop", PKG)
        cur = read_prefs(args.serial)
        if cur.strip():
            bak = os.path.join(BACKUP_DIR, f"ui_prefs-{stamp}.xml")
            open(bak, "w", encoding="utf-8", newline="\n").write(cur)
            print(f"已备份当前 prefs -> {bak}")
            print("当前值:")
            for line in cur.splitlines():
                if any(k in line for k in ("glass_nav", "bar_style", "bar_liq", "pill_")):
                    print("  " + line.strip())
        else:
            print("设备上没有 ui_prefs.xml(可能未启动过 App),将新建")
        xml_text, changes = apply_restore(cur)

    if not changes:
        print("\n已经是目标状态,无需改动。")
        return 0

    print("\n将执行:")
    for c in changes:
        print("  - " + c)

    if args.dry_run:
        print("\n(dry-run,未写入)")
        return 0

    push_prefs(args.serial, xml_text)
    back = read_prefs(args.serial)
    ok = 'name="glass_nav" value="true"' in back.replace("'", '"') and "liquid" in back
    print("\n回读校验:", "通过" if ok else "失败(请检查写入权限)")
    for line in back.splitlines():
        if any(k in line for k in ("glass_nav", "bar_style")):
            print("  " + line.strip())

    if ok and not args.no_start:
        adb(args.serial, "shell", "am", "start", "-n", f"{PKG}/.MainActivity")
        print("已拉起 App")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
