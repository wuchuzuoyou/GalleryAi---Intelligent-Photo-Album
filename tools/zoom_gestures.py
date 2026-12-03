# -*- coding: utf-8 -*-
"""录屏期间的定时双击序列:放大 → 停 → 缩回 → 停 → 再放大。"""
import subprocess
import time

ADB = ["<home>/AppData/Local/Android/Sdk/platform-tools/adb.exe", "-s", "<device>"]


def sh(cmd):
    subprocess.run(ADB + ["shell", cmd], capture_output=True)


def double_tap():
    sh("input tap 900 1400")
    time.sleep(0.12)
    sh("input tap 900 1400")


# 录屏启动后等待 1.5s 再开始动作(录屏建立)
time.sleep(1.5)
double_tap()          # 放大(动画 300ms,HD 层在 1.1x 进入)
time.sleep(1.2)
double_tap()          # 缩回
time.sleep(1.2)
double_tap()          # 再放大
time.sleep(1.2)
double_tap()          # 缩回
print("gestures done")
