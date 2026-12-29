#!/usr/bin/env bash
# 실제 사용 순서대로 확인한다: 촬영 시작 -> 최근 앱에서 밀어서 종료 -> 화면 끄기 -> 다시 열어 저장.
# 사용법: scripts/recents_test.sh <apk> <결과 폴더>. 에뮬레이터나 기기가 adb에 연결돼 있어야 한다.
set -euo pipefail
# 느린 에뮬레이터에서는 SLOW=5처럼 대기 시간을 늘린다.
pause() { sleep $(($1 * ${SLOW:-1})); }
apk=$1 out=$2 pkg=com.hyungooo.blackcam
mkdir -p "$out"

fail() { echo "FAIL: $*"; adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 || true
  echo "on screen:"; adb shell cat /sdcard/ui.xml | grep -oP '(text|content-desc)="\K[^"]+' || true; adb shell dumpsys activity recents | grep 'Recent #' || true; adb exec-out screencap -p > "$out/fail.png" || true; adb logcat -d > "$out/logcat.txt" || true; exit 1; }
shot() { adb exec-out screencap -p > "$out/$1.png"; }
tap() { # 화면에서 글자가 정확히 일치하는 요소를 누른다
  local b
  for _ in $(seq 20); do
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 || true
    b=$(adb shell cat /sdcard/ui.xml | grep -oiP "text=\"$1\"[^>]*?bounds=\"\K[^\"]+" | head -1 || true)
    if [ -n "$b" ]; then
      read -r x1 y1 x2 y2 <<< "$(tr -c '0-9\n' ' ' <<< "$b")"
      adb shell input tap $(((x1 + x2) / 2)) $(((y1 + y2) / 2)); return
    fi
    pause 1
  done
  fail "'$1' not on screen"
}
service() { adb shell dumpsys activity services $pkg; }
recording() { service | grep -q 'isForeground=true'; }
tasks() { adb shell dumpsys activity recents | grep -c "Recent #.*$pkg" || true; }
# 쓰는 중인 파일은 ls의 크기가 바로 갱신되지 않아서, 실제로 차지한 용량을 본다.
size() { adb shell du -k /sdcard/DCIM/BlackCam | awk '{print $1}'; }

adb install -r -g "$apk"
adb logcat -c
adb shell am start -W -n $pkg/.MainActivity
pause 3; shot 1_idle
tap '촬영 시작'
pause 8; shot 2_recording
recording || fail "service is not in the foreground"
service | grep -E 'isForeground|types=' || true
pid=$(adb shell pidof $pkg)

[ "$(tasks)" -ge 1 ] || fail "app should be in recents before the swipe"
adb shell input keyevent KEYCODE_HOME; pause 2
adb shell input keyevent KEYCODE_APP_SWITCH; pause 3; shot 3_recents
read -r w h <<< "$(adb shell wm size | tail -1 | grep -oP '\d+x\d+' | tr x ' ')"
adb shell input swipe $((w / 2)) $((h / 2)) $((w / 2)) $((h / 20)) 150
pause 3
# 런처가 adb의 밀기를 무시하면 같은 화면의 "모두 지우기"로 지운다. 둘 다 최근 앱에서 작업을 제거한다.
if [ "$(tasks)" -ne 0 ]; then
  echo "swipe ignored, using Clear all"
  adb shell input keyevent KEYCODE_HOME; pause 2
  adb shell input keyevent KEYCODE_APP_SWITCH; pause 3
  adb shell input swipe $((w / 5)) $((h / 2)) $((w * 19 / 20)) $((h / 2)) 400; pause 2
  tap 'Clear all'; pause 3
fi
shot 4_after_removal
[ "$(tasks)" -eq 0 ] || fail "task is still in recents"
recording || fail "recording stopped when the task was removed"
[ "$(adb shell pidof $pkg)" = "$pid" ] || fail "process was restarted"

adb shell input keyevent KEYCODE_HOME
adb shell cmd statusbar expand-notifications; pause 2; shot 5_notification
adb shell cmd statusbar collapse
before=$(size); adb shell input keyevent KEYCODE_SLEEP; pause 15; after=$(size)
echo "file grew with the screen off: $before -> $after KB"
[ "$after" -gt "$before" ] || fail "file is not growing"
adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard; pause 1

adb shell am start -W -n $pkg/.MainActivity
pause 2; shot 6_reopened
tap '사진 찍기'; pause 4
tap '저장'; pause 6; shot 7_saved
if recording; then fail "service still running after save"; fi

adb shell content query --uri content://media/external/video/media --projection _display_name:relative_path:is_pending:duration | tee "$out/videos.txt"
[ "$(grep -c 'BlackCam.*is_pending=0' "$out/videos.txt")" -eq 1 ] || fail "expected exactly one saved video"
adb shell content query --uri content://media/external/images/media --projection _display_name:relative_path | tee "$out/photos.txt"
grep -q BlackCam "$out/photos.txt" || fail "photo was not saved"

# adb pull은 촬영 중에 캐시된 옛 크기만큼만 받을 수 있어서, 갤러리 앱처럼 MediaStore로 읽는다.
id=$(adb shell content query --uri content://media/external/video/media --projection _id | grep -oP '_id=\K\d+' | tail -1)
video="$out/video.mp4"
adb exec-out content read --uri "content://media/external/video/media/$id" > "$video"
ffprobe -v error -show_entries stream=codec_type,codec_name,width,height,duration -of compact "$video"
ffprobe -v error -select_streams v -show_entries packet=pts_time -of csv=p=0 "$video" | tr -d , | sort -n > "$out/pts.txt"
awk 'NR > 1 && $1 - p > g { g = $1 - p } { p = $1 } NR == 1 { s = $1 }
     END { printf "frames=%d length=%.1fs longest gap=%.2fs\n", NR, p - s, g; exit !(p - s > 25 && g < 2) }' "$out/pts.txt" \
  || fail "video is too short or has a gap"
adb logcat -d > "$out/logcat.txt"
echo PASS
