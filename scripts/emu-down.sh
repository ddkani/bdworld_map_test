#!/bin/bash
# 에뮬레이터 정상 종료 (quick-boot 스냅샷이 저장되어 다음 기동이 빨라진다)
set -eu
ADB="$HOME/Library/Android/sdk/platform-tools/adb"
"$ADB" emu kill
