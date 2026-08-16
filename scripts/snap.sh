#!/bin/bash
# 현재 에뮬레이터 화면을 PNG 로 저장. 사용: scripts/snap.sh [출력경로]
set -eu
ADB="$HOME/Library/Android/sdk/platform-tools/adb"
OUT="${1:-shot-$(date +%H%M%S).png}"
"$ADB" exec-out screencap -p > "$OUT"
echo "$OUT"
