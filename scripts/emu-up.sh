#!/bin/bash
# 헤드리스 에뮬레이터 기동 + 부팅 완료 대기.
# 사용자 화면에 창을 띄우지 않는다 (-no-window). 이미 떠 있으면 그대로 재사용.
set -eu

SDK="$HOME/Library/Android/sdk"
ADB="$SDK/platform-tools/adb"   # PATH 의 brew adb(구버전)와 서버 충돌을 피하기 위해 절대경로 고정
AVD="${1:-Pixel_8_Pro_API_34}"

if "$ADB" devices | grep -q 'emulator-.*device$'; then
    echo "emulator already running"
    exit 0
fi

nohup "$SDK/emulator/emulator" -avd "$AVD" \
    -no-window -gpu auto-no-window -no-audio -no-boot-anim -memory 4096 \
    >/tmp/emu-headless.log 2>&1 &

"$ADB" wait-for-device shell 'while [ -z "$(getprop sys.boot_completed)" ]; do sleep 2; done'
echo "boot completed"
