#!/bin/bash
# 빌드 → 설치 → 실행. 프로젝트 루트에서 실행할 것.
# 주의: applicationId가 bdworld-android-map-refactor 앱과 동일(com.example.myapplication)해서
# install -r 이 그쪽 설치본을 덮어쓴다. 복원하려면 refactor 쪽 scripts/app-run.sh 재실행.
set -eu
ADB="$HOME/Library/Android/sdk/platform-tools/adb"

./gradlew assembleDebug -q
"$ADB" install -r app/build/outputs/apk/debug/app-debug.apk
# force-stop 없이 재실행하면 기존 태스크로 재진입하며 MapFragment가 직전 카메라 상태를
# 복원한다(초기 카메라가 기본값이 아니게 됨) — 결정적 테스트를 위해 항상 태스크를 비운다.
"$ADB" shell am force-stop com.example.myapplication
# 컴포넌트 표기: 앞은 applicationId, 뒤는 namespace 기준 액티비티 풀네임.
# 이 프로젝트는 appId(com.example.myapplication) ≠ namespace(com.example.map_test)라서
# ".MainActivity" 축약이 통하지 않고 전체 클래스 경로가 필요하다.
"$ADB" shell am start -n com.example.myapplication/com.example.map_test.MainActivity
