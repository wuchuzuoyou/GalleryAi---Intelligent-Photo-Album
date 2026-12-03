#!/bin/sh
# 采集一次构图分析的阶段耗时(真机)。
#
# 前置:手机已连接、debug 包已装(脚本会自己再装一次)、**屏幕已解锁**
#      (息屏/锁屏时 tap 无效且截图全黑)。
# 用法:  sh tools/run_analysis_probe.sh [等待秒数,默认 45]
#
# 注意:调用环境的 PATH 不保证含 /usr/bin(WorkBuddy 工具壳的 safe-bin),
# 因此脚本内的 sleep 一律写绝对路径;照片格坐标每次从 dump 现算,不写死。
set -u

ADB=<ANDROID_SDK>/platform-tools/adb.exe
DEV=<device>
WAIT=${1:-45}
ROOT="<PROJECT_ROOT>"
APK="$ROOT/app/build/outputs/apk/debug/app-debug.apk"
PY="<USER_HOME>/.workbuddy/binaries/python/versions/3.13.12/python.exe"
TMP="$ROOT/build/exif_test"
CROP_TAP="1256 3032"   # 查看器底部「构图」图标区中心(其下方文字标签不可点)

mkdir -p "$TMP" 2>/dev/null
A() { "$ADB" -s "$DEV" "$@"; }

A install -r "$APK" | tail -1
A shell am force-stop com.galleryai
A logcat -c

# 息屏/锁屏时 tap 与截图全部失效(截出来是全黑),先唤醒并确认状态
A shell input keyevent KEYCODE_WAKEUP
/usr/bin/sleep 1
if ! A shell dumpsys power | grep -q "mWakefulness=Awake"; then
  echo "!! 设备未唤醒,请点亮并解锁屏幕后重试"; exit 2
fi

A shell monkey -p com.galleryai -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
/usr/bin/sleep 6

A shell uiautomator dump /sdcard/probe.xml >/dev/null 2>&1
A shell cat /sdcard/probe.xml > "$TMP/probe_grid.xml"
TILE=$("$PY" "$ROOT/tools/pick_tile.py" "$TMP/probe_grid.xml") || {
  echo "!! 不在照片网格页(或锁屏遮挡),无法采集"; exit 1
}
echo "照片格点击点: $TILE"
A shell input tap $TILE
/usr/bin/sleep 3

A shell uiautomator dump /sdcard/probe2.xml >/dev/null 2>&1
A shell cat /sdcard/probe2.xml > "$TMP/probe2.xml"
if ! grep -q '构图' "$TMP/probe2.xml"; then
  echo "!! 未进入查看器(锁屏?页面不符?);dump 见 $TMP/probe2.xml"; exit 1
fi
A shell input tap $CROP_TAP
echo "分析中,等待 ${WAIT}s ..."
/usr/bin/sleep "$WAIT"
A logcat -d -s Rules:I ComposeEngine:I | grep -E "axis profile|single-rules|timing:|analyze done|scores:"
