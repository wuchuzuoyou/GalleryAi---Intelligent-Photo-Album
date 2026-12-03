#!/bin/sh
# A/B 单场景测量:安装指定 APK → 等待解锁+应用前台 → 拼贴+liquid+慢滑 → gfxinfo 分位数
# 用法: sh tools/ab_measure.sh <apk路径> <标签>
set -u
ADB="<ANDROID_SDK>/platform-tools/adb.exe"
SER="-s <device>"
PKG="com.galleryai"
APK="$1"
LABEL="$2"

echo "=== [$LABEL] 安装 $APK ==="
$ADB $SER install -r "$APK" 2>&1 | tail -1
# 压测期间临时保活:先记原值,脚本退出(含 Ctrl-C/异常)时自动还原。
# 2026-11-03 修:`svc power stayon usb` 会把 stay_on_while_plugged_in 永久写成 15
# (BATTERY_PLUGGED_ANY),插线后屏幕永不自动熄屏,用户只能手动锁;且该值跨重启保留。
ORIG_STAYON=$( $ADB $SER shell settings get global stay_on_while_plugged_in 2>/dev/null | tr -d '\r' )
restore_stayon() {
  case "$ORIG_STAYON" in
    ''|null) $ADB $SER shell settings delete global stay_on_while_plugged_in >/dev/null 2>&1 ;;
    *) $ADB $SER shell settings put global stay_on_while_plugged_in "$ORIG_STAYON" >/dev/null 2>&1 ;;
  esac
}
trap restore_stayon EXIT INT TERM
$ADB $SER shell svc power stayon usb >/dev/null 2>&1
$ADB $SER shell am force-stop $PKG
/usr/bin/sleep 1
$ADB $SER shell am start -n $PKG/.MainActivity >/dev/null 2>&1

# 等待解锁 + 应用前台(最多 ~100s)
i=0
while [ $i -lt 20 ]; do
  KG=$( $ADB $SER shell dumpsys window 2>/dev/null | grep -m1 -o 'isKeyguardShowing=[a-z]*' )
  FOCUS=$( $ADB $SER shell dumpsys window 2>/dev/null | grep -m1 mCurrentFocus )
  WK=$( $ADB $SER shell dumpsys power 2>/dev/null | grep -m1 -o 'mWakefulness=[A-Za-z]*' )
  case "$KG$FOCUS$WK" in
    *isKeyguardShowing=false*com.galleryai*Awake*) break ;;
  esac
  echo "  等待前台... (kg=$KG focus=$FOCUS $WK)"
  /usr/bin/sleep 5
  i=$((i+1))
done
if [ $i -ge 20 ]; then echo "[$LABEL] 设备未就绪,放弃"; exit 1; fi

/usr/bin/sleep 6   # 等扫描与网格就绪
# 预热
$ADB $SER shell input swipe 540 1500 540 400 250 >/dev/null 2>&1
/usr/bin/sleep 1.5
$ADB $SER shell input swipe 540 1500 540 400 250 >/dev/null 2>&1
/usr/bin/sleep 2
$ADB $SER shell dumpsys gfxinfo $PKG reset >/dev/null 2>&1
/usr/bin/sleep 0.5
j=0
while [ $j -lt 3 ]; do
  $ADB $SER shell input swipe 540 1500 540 400 250 >/dev/null 2>&1
  /usr/bin/sleep 1.6
  j=$((j+1))
done
echo "--- [$LABEL] 结果 ---"
$ADB $SER shell dumpsys gfxinfo $PKG 2>/dev/null | grep -E "Total frames rendered|Janky frames|50th percentile|90th percentile|95th percentile|99th percentile" | head -6
echo ""
