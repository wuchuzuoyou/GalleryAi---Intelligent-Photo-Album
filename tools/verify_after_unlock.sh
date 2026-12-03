#!/bin/sh
# 解锁后的一键复测:安装最新 debug 包 → 跑两次分析 → 取回指标 → 与 v3.9.18 基准对比。
#
# 前提:手机已解锁(息屏/锁屏时 tap 无效、截图全黑)、已插线、USB 调试已授权。
# 用法:sh tools/verify_after_unlock.sh
#
# 基准(v3.9.18,同一张自造 EXIF=2 样张,debug 包,24031PN0DC):
#   total  12401 / 13202 ms
#   rulesC  6696 /  7508 ms
#   单候选  104 / 71 ms
#   scores: original=0.66(nima=6.28) top=16:9 f=0.72 o=82 nima=6.54; ...
#   axis-fingerprint: 需与本轮对比逐字一致(4 位小数)
set -u

ADB=<ANDROID_SDK>/platform-tools/adb.exe
DEV=<device>
ROOT="<PROJECT_ROOT>"
PY="<USER_HOME>/.workbuddy/binaries/python/versions/3.13.12/python.exe"
OUT="$ROOT/build/exif_test"
SAMPLE=/sdcard/Pictures/EXIF_FLIP_H.jpg

mkdir -p "$OUT" 2>/dev/null
A() { "$ADB" -s "$DEV" "$@"; }

echo "== 1/6 设备状态 =="
A shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1
/usr/bin/sleep 1
WAKE=$(A shell dumpsys power | grep -m1 -o 'mWakefulness=[A-Za-z]*')
LOCK=$(A shell dumpsys window | grep -m1 -o 'isKeyguardShowing=[a-z]*')
echo "   $WAKE  $LOCK"
case "$LOCK" in
  *true*) echo "!! 仍是锁屏:请先解锁(adb 无法解安全锁屏)"; exit 2;;
esac

echo "== 2/6 安装最新 debug 包 =="
A install -r "$ROOT/app/build/outputs/apk/debug/app-debug.apk" | tail -1

echo "== 3/6 检查样张 =="
if ! A shell ls "$SAMPLE" >/dev/null 2>&1; then
  echo "!! 样张不在 $SAMPLE,重新推送"
  A push "$ROOT/build/exif_test/EXIF_FLIP_H.jpg" "$SAMPLE" >/dev/null 2>&1 || {
    "$PY" "$ROOT/tools/make_exif_flip_sample.py" "$OUT/EXIF_FLIP_H.jpg" >/dev/null
    A push "$OUT/EXIF_FLIP_H.jpg" "$SAMPLE" >/dev/null 2>&1
  }
  A shell content call --uri content://media/external --method scan_file --arg "$SAMPLE" >/dev/null 2>&1
fi

echo "== 4/6 清空旧指标并跑第一次(无头广播) =="
A shell run-as com.galleryai rm -f files/metrics/composition_metrics.jsonl >/dev/null 2>&1
A logcat -c
A shell am start -n com.galleryai/.MainActivity >/dev/null 2>&1   # 脱离 stopped 状态
/usr/bin/sleep 8
A shell am broadcast -a com.galleryai.DEBUG_COMPOSE_PROBE --es path "$SAMPLE" >/dev/null 2>&1
/usr/bin/sleep 45

# HyperOS 的 Greezer 会拒绝投递给 cached 进程的广播(只停在 Enqueued),这里检测并回退 UI 路径
if ! A logcat -d -s ComposeEngine:I 2>&1 | grep -q "timing:"; then
  echo "   无头广播未生效(Greezer/前台限制),改走 UI 路径..."
  sh "$ROOT/tools/run_analysis_probe.sh" 45
fi

echo "== 5/6 阶段耗时与指纹 =="
A logcat -d -s ComposeProbe:I ComposeEngine:I Rules:I 2>&1 \
  | grep -E "timing:|single-rules|axis-fingerprint|scores:|probe ok" | tail -8

echo "== 6/6 指标 JSONL 与统计 =="
A exec-out run-as com.galleryai cat files/metrics/composition_metrics.jsonl > "$OUT/metrics_verify.jsonl" 2>/dev/null
if [ -s "$OUT/metrics_verify.jsonl" ]; then
  "$PY" "$ROOT/tools/metrics_report.py" "$OUT/metrics_verify.jsonl"
else
  echo "   没有指标记录:无头广播可能被拦。改跑 UI 路径:sh tools/run_analysis_probe.sh 40"
fi
echo
echo "对比口径:total / rulesC 应明显低于 v3.9.18 基准(12401/13202、6696/7508);"
echo "axis-fingerprint 必须与上一轮逐字一致——若不同,说明性能改动动了评分,需要回查。"
