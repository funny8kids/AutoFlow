#!/usr/bin/env bash
set -euo pipefail

APK="app/build/outputs/apk/debug/app-debug.apk"
TEST_APK="app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
OUT="smoke-artifacts"
PKG="com.autoflow.app"
mkdir -p "$OUT"

echo "::group::Wait for emulator"
adb wait-for-device
for i in $(seq 1 90); do
  if [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ]; then
    break
  fi
  sleep 2
done
adb shell getprop sys.boot_completed
adb shell wm size
adb shell getprop ro.build.version.sdk
echo "::endgroup::"

echo "::group::Install APKs"
adb install -r -t "$APK"
adb install -r -t "$TEST_APK"
echo "::endgroup::"

echo "::group::Grant permissions and enable services"
adb shell pm clear "$PKG" >/dev/null 2>&1 || true
for perm in \
  POST_NOTIFICATIONS RECEIVE_SMS READ_SMS SEND_SMS \
  READ_CALENDAR WRITE_CALENDAR \
  ACCESS_COARSE_LOCATION ACCESS_FINE_LOCATION \
  READ_CALL_LOG READ_CONTACTS READ_PHONE_STATE BLUETOOTH_CONNECT; do
  adb shell pm grant "$PKG" "android.permission.$perm" >/dev/null 2>&1 || true
done
adb shell appops set "$PKG" GET_USAGE_STATS allow >/dev/null 2>&1 || true
adb shell appops set "$PKG" SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1 || true
adb shell settings put secure enabled_notification_listeners "$PKG/$PKG.platform.AutoNotificationListener" >/dev/null 2>&1 || true
adb shell settings put secure enabled_accessibility_services "$PKG/$PKG.platform.AutoAccessibilityService" >/dev/null 2>&1 || true
adb shell settings put secure accessibility_enabled 1 >/dev/null 2>&1 || true
echo "permissions granted"
echo "::endgroup::"

echo "::group::Run instrumented emulator smoke"
adb shell svc power stayon true >/dev/null 2>&1 || true
adb shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true
adb shell wm dismiss-keyguard >/dev/null 2>&1 || true
adb logcat -c || true
set +e
timeout 300 adb shell am instrument -w -r \
  -e class com.autoflow.app.EmulatorSmokeTest \
  "$PKG.test/androidx.test.runner.AndroidJUnitRunner" | tee "$OUT/instrumentation.txt"
INSTRUMENT_CODE=${PIPESTATUS[0]}
set -e
echo "instrument exit code: $INSTRUMENT_CODE"
echo "::endgroup::"

echo "::group::Collect diagnostics"
# 测试结束后重新拉起 App（已跳过引导），截取真实首页用于 README 与问题排查。
adb shell svc power stayon true >/dev/null 2>&1 || true
adb shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true
adb shell wm dismiss-keyguard >/dev/null 2>&1 || true
adb shell am start -W -n "$PKG/.MainActivity" >/dev/null 2>&1 || true
sleep 3
adb exec-out screencap -p > "$OUT/smoke-home.png" || true
adb exec-out screencap -p > "$OUT/smoke-screen.png" || true
adb logcat -d -v threadtime > "$OUT/logcat.txt" || true
adb shell dumpsys activity services > "$OUT/services.txt" || true
adb shell dumpsys activity activities > "$OUT/activities.txt" || true
adb shell dumpsys package "$PKG" > "$OUT/package.txt" || true
echo "::endgroup::"

if grep -qE "FATAL EXCEPTION|ANR in $PKG" "$OUT/logcat.txt"; then
  echo "::error::Detected crash or ANR in logcat"
  grep -nE "FATAL EXCEPTION|ANR in $PKG" "$OUT/logcat.txt" || true
  exit 1
fi
if [ "$INSTRUMENT_CODE" -ne 0 ]; then
  echo "::error::Instrumentation failed with code $INSTRUMENT_CODE"
  exit "$INSTRUMENT_CODE"
fi
if ! grep -qE "OK \([0-9]+ test" "$OUT/instrumentation.txt"; then
  echo "::error::No passing test summary found"
  exit 1
fi
if ! grep -q "AutoFlowService" "$OUT/services.txt"; then
  echo "::error::AutoFlowService is not running after launch"
  exit 1
fi
echo "Emulator smoke test passed"
