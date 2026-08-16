# MapTest — Naver Map SDK 테스트 디렉터리

Naver 지도 Android SDK **3.22.1** 을 실험하는 스모크 테스트베드.
`bdworld-android-map-refactor` 본 프로젝트와 같은 SDK 버전·통합 패턴(로컬 키 주입 + `NcpKeyClient`)을 쓰므로,
여기서 검증한 내용이 본 프로젝트에 그대로 이식된다.

현재 앱 스코프:
- 지도 표시 + 서울시청 고정 마커(캡션) + 인증 실패 로그 리스너(`tag: MapTest`)
- "남산으로 카메라 이동" 버튼 — `CameraUpdate.scrollAndZoomTo(...).animate(Easing)`
- "남산 마커 생성 / 제거" 버튼 — 오버레이 부착·해제 규약(`setMap(지도)` / `setMap(null)`) 데모
- "내 위치로 이동" 버튼 — `LocationTrackingMode.Follow` 전환(카메라가 현재 위치로 이동 후 추종,
  지도 드래그 시 SDK가 NoFollow로 자동 복귀). 고정 좌표 이동(남산 버튼)과의 대비 데모
- 현재 위치의 시/군 표시 — `FusedLocationSource`(NoFollow) + Android `Geocoder` 역지오코딩,
  상단 라벨에 "현재 위치: ○○시/○○군". Geocoder 백엔드(GMS)가 워밍업 전 타임아웃 나면
  다음 위치 콜백에서 자동 재시도한다.

## 빌드·실행

```bash
./gradlew assembleDebug          # JDK 17+ 필요 (AGP 8.9.1)
```

빌드 전에 `local.properties` 에 NCP 키가 있어야 한다 (이 파일은 VCS 에 커밋되지 않는다):

```properties
NCP_KEY_ID=<NCP 콘솔의 Client ID>
```

키가 없으면 빌드는 되지만 지도 대신 회색 화면이 뜨고 logcat 에 `MapTest: 네이버 지도 인증 실패` 가 찍힌다.

### 에뮬레이터 스모크 (scripts/)

```bash
scripts/emu-up.sh      # 헤드리스 에뮬레이터 기동 (기본 Pixel_8_Pro_API_34, 이미 떠 있으면 재사용)
scripts/app-run.sh     # 빌드 → 설치 → (태스크 초기화) → 실행
scripts/snap.sh out.png  # 현재 화면 스크린샷
scripts/emu-down.sh    # 정상 종료 (quick-boot 스냅샷 저장)
```

위치 기능을 에뮬레이터에서 확인하려면 (Play 이미지 필요 — Geocoder가 GMS에 위임):

```bash
adb shell pm grant com.example.myapplication android.permission.ACCESS_FINE_LOCATION
adb shell pm grant com.example.myapplication android.permission.ACCESS_COARSE_LOCATION
adb emu geo fix 126.9783881 37.5666102   # 경도 위도 순 — 서울시청 → "현재 위치: 서울특별시"
```

권한을 미리 부여하지 않으면 앱이 첫 실행에서 런타임 권한 다이얼로그를 띄운다(`FusedLocationSource`가 대행).

## applicationId 가 `com.example.myapplication` 인 이유

NCP 키가 네이버 콘솔에 **`com.example.myapplication` 패키지명으로 등록**되어 있어, 이 값이어야 지도 인증이 통과한다.
코드 패키지(namespace)는 `com.example.map_test` 로 서로 다른 것이 의도된 구성이다. 이 때문에:

- `am start` 컴포넌트는 `com.example.myapplication/com.example.map_test.MainActivity` 전체 경로가 필요하다 (`.MainActivity` 축약 불가).
- **bdworld-android-map-refactor 앱과 appId 가 같아**, 같은 기기에 설치하면 서로 덮어쓴다.
  복원은 해당 프로젝트에서 `scripts/app-run.sh` 재실행.

## SDK 가이드 미러 (`docs/sdk-guide/`)

공식 가이드(guide-ko 19페이지 + 이미지 + 검색 인덱스)를 로컬에 미러링해 오프라인 분석에 쓴다.
`docs/sdk-guide/guide-ko/index.html` 을 브라우저로 열면 스타일·이미지·페이지 간 링크가 그대로 동작한다.

```bash
python3 -m venv .venv && .venv/bin/pip install -r scripts/requirements.txt   # 최초 1회
.venv/bin/python scripts/download_guide.py             # 미러링 (멱등 — 받은 파일은 skip)
.venv/bin/python scripts/download_guide.py --force     # 전체 다시 받기
.venv/bin/python scripts/download_guide.py --extract   # 페이지별 markdown 추출 → docs/sdk-guide/extracted/
```

`--extract` 는 grep 하기 좋은 분석 자료다. 가이드의 Java/Kotlin(또는 Groovy/Kotlin) 언어 탭은
같은 코드를 두 벌 담고 있어서, 이 프로젝트 언어에 맞춰 Java(Gradle 은 Groovy) 탭만 남긴다.

## 공식 데모 앱 (`reference/android-map-sdk/`)

실행 가능한 기능별 예제 전체가 든 공식 데모 저장소의 shallow clone.
`app/src/main/java/com/naver/maps/map/demo/java/` 아래 basic/camera/clustering/event/location/map/misc/option/overlay
카테고리별 Java 예제(그리고 `kotlin/` 에 같은 예제의 Kotlin 판)가 있다. 빌드하지 않고 코드 참조용으로만 쓴다.

```bash
git clone --depth 1 https://github.com/navermaps/android-map-sdk reference/android-map-sdk   # 재수급
```

## 알아 둘 동작

- **재설치 후 카메라 복원**: `adb install -r` 뒤 `force-stop` 없이 `am start` 하면 기존 태스크로
  재진입하며 MapFragment 가 직전 카메라 상태를 복원한다(초기 카메라가 기본값 서울시청이 아니게 됨).
  `scripts/app-run.sh` 는 이 때문에 실행 전에 태스크를 비운다.
- **시/군 판별 규칙**: `Geocoder` 결과의 locality → subAdminArea → adminArea 순으로
  "…시"/"…군"으로 끝나는 첫 구성요소를 고른다 (성남시·완주군 우선, 서울특별시 같은 광역 단위는 폴백).

## 향후 확장 메모

- 진짜 edge-to-edge(시스템 바 밑까지 지도)를 원하면 MainActivity 의 인셋 패딩 리스너를 제거하고
  `naverMap.setContentPadding()` 으로 로고·컨트롤만 밀어내는 것이 정석이다.
