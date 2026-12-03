#!/usr/bin/env python3
"""dump 驱动的 UI 助手:tap_text(找文本点中心) / dump_texts(列出可见文本)"""
import re, subprocess, sys, time

ADB = r"<ANDROID_SDK>/platform-tools/adb.exe"
SER = "-s <device>"


def sh(*args):
    return subprocess.run([ADB, SER] + list(args), capture_output=True, text=True).stdout


def dump() -> str:
    sh("shell", "uiautomator", "dump", "/sdcard/g.xml")
    out = sh("exec-out", "cat", "/sdcard/g.xml")
    time.sleep(0.3)
    return out


def find_bounds(xml: str, keyword: str):
    """返回包含 keyword 的文本节点 bounds 中心(取第一个匹配)"""
    for m in re.finditer(r'text="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
        t = m.group(1)
        if keyword in t:
            l, tp, r, b = map(int, m.groups()[1:])
            return ((l + r) // 2, (tp + b) // 2), t
    return None, None


def tap_text(keyword: str) -> bool:
    xml = dump()
    c, t = find_bounds(xml, keyword)
    if c is None:
        print(f"[miss] 未找到: {keyword}")
        return False
    sh("shell", "input", "tap", str(c[0]), str(c[1]))
    print(f"[tap] {t!r} @ {c}")
    time.sleep(1.2)
    return True


def texts(n=20):
    xml = dump()
    ts = [t[:18] for t in re.findall(r'text="([^"]{2,24})"', xml) if t.strip()]
    print("可见:", ts[:n])


if __name__ == "__main__":
    cmd = sys.argv[1] if len(sys.argv) > 1 else "texts"
    if cmd == "tap":
        tap_text(sys.argv[2])
    elif cmd == "texts":
        texts(int(sys.argv[2]) if len(sys.argv) > 2 else 20)
