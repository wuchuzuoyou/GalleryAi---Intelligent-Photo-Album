#!/bin/sh
# P0 场景矩阵测量:gfxinfo 分位数 × (拼贴/方格) × (慢滑/快甩) × (底栏三态)
# 用法: sh tools/p0_matrix.sh
# 注意:调用环境 PATH 不保证含 /usr/bin,sleep 一律绝对路径。
set -u
ADB="<ANDROID_SDK>/platform-tools/adb.exe"
SER="-s <device>"
PKG="com.galleryai"
PREF_TMP="build/exif_test/ui_prefs.xml"

run_meas() {
  # $1=场景名 $2=swipe参数
  echo "=== $1 ==="
  # 预热 2 次
  $ADB $SER shell input swipe 540 1500 540 400 250 >/dev/null 2>&1
  /usr/bin/sleep 1.5
  $ADB $SER shell input swipe 540 1500 540 400 250 >/dev/null 2>&1
  /usr/bin/sleep 2
  $ADB $SER shell dumpsys gfxinfo $PKG reset >/dev/null 2>&1
  /usr/bin/sleep 0.5
  i=0
  while [ $i -lt 3 ]; do
    $ADB $SER shell input swipe $2 >/dev/null 2>&1
    /usr/bin/sleep 1.6
    i=$((i+1))
  done
  $ADB $SER shell dumpsys gfxinfo $PKG 2>/dev/null | grep -E "Total frames rendered|Janky frames|50th|90th|95th|99th" | head -8
  echo ""
}

set_prefs() {
  # $1=photo_default_layout(0拼贴/1四列) $2=glass_nav(true/false)
  $ADB $SER shell run-as $PKG cat shared_prefs/ui_prefs.xml > "$PREF_TMP" 2>/dev/null
  "<USER_HOME>/.workbuddy/binaries/python/versions/3.13.12/python.exe" -c "
import re,sys
p=sys.argv[1]
s=open(p,encoding='utf-8').read()
s=re.sub(r'<int name=\"photo_default_layout\" value=\"\d+\" />','<int name=\"photo_default_layout\" value=\"$1\" />',s)
s=re.sub(r'<boolean name=\"glass_nav\" value=\"(true|false)\" />','<boolean name=\"glass_nav\" value=\"$2\" />',s)
open(p,'w',encoding='utf-8',newline='\n').write(s)
" "$PREF_TMP"
  $ADB $SER shell "run-as $PKG sh -c 'cat > shared_prefs/ui_prefs.xml'" < "$PREF_TMP"
  $ADB $SER shell am force-stop $PKG
  /usr/bin/sleep 1
  $ADB $SER shell am start -n $PKG/.MainActivity >/dev/null 2>&1
  /usr/bin/sleep 9
}

echo "设备状态: $( $ADB $SER shell dumpsys power | grep -m1 -o 'mWakefulness=[A-Za-z]*') $( $ADB $SER shell dumpsys window | grep -m1 -o 'isKeyguardShowing=[a-z]*')"

# S1 拼贴+liquid+慢滑
set_prefs 0 true
run_meas "S1 拼贴+liquid+慢滑" "540 1500 540 400 250"
# S2 拼贴+liquid+快甩
run_meas "S2 拼贴+liquid+快甩" "540 1500 540 300 100"
# S3 拼贴+无玻璃底栏+慢滑(底栏成本)
set_prefs 0 false
run_meas "S3 拼贴+无玻璃+慢滑" "540 1500 540 400 250"
# S4 方格+liquid+慢滑
set_prefs 1 true
run_meas "S4 方格+liquid+慢滑" "540 1500 540 400 250"
# S5 方格+liquid+快甩
run_meas "S5 方格+liquid+快甩" "540 1500 540 300 100"
# S6 方格+无玻璃+快甩
set_prefs 1 false
run_meas "S6 方格+无玻璃+快甩" "540 1500 540 300 100"

# 恢复用户原设置:拼贴+liquid
set_prefs 0 true
echo "已恢复原设置(拼贴+liquid)。全部场景完成。"
