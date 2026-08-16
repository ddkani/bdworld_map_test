package com.example.map_test;

import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.os.Bundle;
import android.util.Log;
import android.widget.TextView;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.naver.maps.geometry.LatLng;
import com.naver.maps.map.CameraAnimation;
import com.naver.maps.map.CameraUpdate;
import com.naver.maps.map.LocationTrackingMode;
import com.naver.maps.map.MapFragment;
import com.naver.maps.map.NaverMap;
import com.naver.maps.map.NaverMapSdk;
import com.naver.maps.map.OnMapReadyCallback;
import com.naver.maps.map.overlay.Marker;
import com.naver.maps.map.util.FusedLocationSource;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Naver Map SDK 스모크 테스트. 각 기능이 따르는 공식 가이드 페이지:
 * - 지도 표시 + 서울시청 고정 마커(캡션)
 *   https://navermaps.github.io/android-map-sdk/guide-ko/1.html?q= (시작하기)
 *   https://navermaps.github.io/android-map-sdk/guide-ko/2-1.html?q= (지도 객체)
 * - 카메라 이동 버튼
 *   https://navermaps.github.io/android-map-sdk/guide-ko/3-2.html?q= (카메라 이동)
 * - 남산 마커 생성/제거 버튼 — 오버레이 부착·해제 규약 데모
 *   https://navermaps.github.io/android-map-sdk/guide-ko/5-1.html?q= (오버레이 공통)
 *   https://navermaps.github.io/android-map-sdk/guide-ko/5-2.html?q= (마커)
 * - 현재 위치 추적(NoFollow/Follow) + 역지오코딩으로 시/군 표시 (Android Geocoder)
 *   https://navermaps.github.io/android-map-sdk/guide-ko/4-2.html?q= (위치)
 *
 * 같은 페이지의 로컬 미러: docs/sdk-guide/guide-ko/ (오프라인 열람용)
 *
 * BuildConfig/R은 namespace(com.example.map_test)에 생성되므로 import 없이 바로 쓴다.
 * applicationId(com.example.myapplication)와 다른 것은 의도 — app/build.gradle 참고.
 */
public class MainActivity extends AppCompatActivity implements OnMapReadyCallback {

    private static final String TAG = "MapTest";
    // FusedLocationSource가 권한 요청/응답을 스스로 매칭하는 데 쓰는 코드 (임의 값)
    private static final int LOCATION_PERMISSION_REQUEST_CODE = 1000;

    // NaverMap의 초기 카메라 기본 위치가 서울시청이라, 시청 마커는 실행 직후 바로 보인다.
    private static final LatLng CITY_HALL = new LatLng(37.5666102, 126.9783881);
    // 카메라 이동 목적지는 마커와 다른 곳(남산)으로 — 이동 전후가 화면(스크린샷)으로 구분된다.
    private static final LatLng NAMSAN = new LatLng(37.5512168, 126.9882624);

    // 위치 콜백은 수 초 간격으로 계속 오므로, 이만큼 움직였을 때만 역지오코딩을 다시 한다.
    private static final float GEOCODE_MIN_MOVE_METERS = 100f;

    private NaverMap naverMap;                  // onMapReady 이후에만 유효
    private FusedLocationSource locationSource; // SDK가 제공하는 Play services 기반 위치 소스
    private Marker namsanMarker;                // 생성/제거 버튼이 공유하는 단일 마커 (null = 아직 미생성)
    private Location lastGeocodedLocation;      // 역지오코딩 낭비를 막는 기준점 — 성공 시에만 갱신
    private boolean geocodeInFlight;            // 위치 콜백(약 1초 간격)이 요청을 중복으로 쌓는 것 방지

    // Geocoder는 네트워크 I/O를 하므로 메인 스레드에서 부르면 안 된다 → 전용 단일 스레드
    private final ExecutorService geocodeExecutor = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // 클라이언트 설정은 반드시 setContentView보다 먼저:
        // 레이아웃의 FragmentContainerView가 인플레이트되는 즉시 MapFragment가 만들어지고
        // 인증이 시작되므로, 그 전에 키가 지정되어 있어야 한다.
        NaverMapSdk sdk = NaverMapSdk.getInstance(this);
        sdk.setClient(new NaverMapSdk.NcpKeyClient(BuildConfig.NCP_KEY_ID));
        // 키 누락(800)·패키지명 불일치(401)·쿼터 초과(429) 등 인증 실패를 logcat으로 확인하는 리스너
        sdk.setOnAuthFailedListener(e ->
                Log.e(TAG, "네이버 지도 인증 실패: " + e.getMessage(), e));

        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_main);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main), (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom);
            return insets;
        });

        // 위치 권한이 없으면 setLocationTrackingMode 시점에 이 액티비티로 런타임 권한 요청을 띄운다.
        locationSource = new FusedLocationSource(this, LOCATION_PERMISSION_REQUEST_CODE);

        // XML의 android:name으로 이미 생성된 MapFragment를 찾는다.
        // null 가드는 레이아웃 인플레이트를 거치지 않는 재생성 케이스 대비 — 가이드 정석 패턴.
        MapFragment mapFragment = (MapFragment) getSupportFragmentManager()
                .findFragmentById(R.id.map_fragment);
        if (mapFragment == null) {
            mapFragment = MapFragment.newInstance();
            getSupportFragmentManager().beginTransaction()
                    .add(R.id.map_fragment, mapFragment)
                    .commit();
        }
        // 지도 준비는 비동기 — NaverMap 객체는 onMapReady 콜백 이후에만 유효하다.
        mapFragment.getMapAsync(this);
    }

    @Override
    public void onMapReady(@NonNull NaverMap map) {
        naverMap = map;

        // 오버레이는 생성 후 setMap(지도)을 호출해야 화면에 붙는다. 제거는 setMap(null).
        Marker cityHallMarker = new Marker();
        cityHallMarker.setPosition(CITY_HALL);
        cityHallMarker.setCaptionText("서울시청");
        cityHallMarker.setMap(naverMap);

        // scrollAndZoomTo: 좌표 이동과 줌 변경을 한 번의 CameraUpdate로.
        // animate(Easing)를 붙이면 순간이동 대신 감속 애니메이션으로 이동한다.
        findViewById(R.id.btn_move_camera).setOnClickListener(v ->
                naverMap.moveCamera(
                        CameraUpdate.scrollAndZoomTo(NAMSAN, 16)
                                .animate(CameraAnimation.Easing)));

        // 마커 생성: Marker 객체는 한 번만 만들고, 부착/해제는 setMap으로만 반복한다.
        // (버튼을 여러 번 눌러도 같은 객체를 재부착하므로 중복 마커가 쌓이지 않는다)
        findViewById(R.id.btn_add_marker).setOnClickListener(v -> {
            if (namsanMarker == null) {
                namsanMarker = new Marker();
                namsanMarker.setPosition(NAMSAN);
                namsanMarker.setCaptionText("남산");
            }
            namsanMarker.setMap(naverMap);
        });

        // 마커 제거: setMap(null)이 지도에서 떼는 공식 방법. 객체 자체는 재사용을 위해 남겨 둔다.
        findViewById(R.id.btn_remove_marker).setOnClickListener(v -> {
            if (namsanMarker != null) {
                namsanMarker.setMap(null);
            }
        });

        // 현재 위치: 소스 연결 후 추적 모드를 켜면 권한 요청 → 위치 오버레이 표시 → 위치 콜백 순으로 진행.
        // NoFollow = 오버레이·콜백은 켜되 카메라는 움직이지 않는다 (마커/카메라 데모와 간섭 방지).
        naverMap.setLocationSource(locationSource);
        naverMap.setLocationTrackingMode(LocationTrackingMode.NoFollow);
        naverMap.addOnLocationChangeListener(this::onLocationChange);

        // 내 위치로 이동: Follow 모드가 카메라를 현재 위치로 옮기고 이후 위치 변화를 따라간다.
        // 아직 첫 픽스가 없으면 위치가 잡히는 순간 이동하며, 사용자가 지도를 드래그하면
        // SDK가 NoFollow로 자동 복귀시킨다 — 좌표를 직접 다루지 않는 SDK 정석 방식 (가이드 4-2).
        findViewById(R.id.btn_my_location).setOnClickListener(v ->
                naverMap.setLocationTrackingMode(LocationTrackingMode.Follow));
    }

    private void onLocationChange(@NonNull Location location) {
        if (geocodeInFlight) {
            return;
        }
        if (lastGeocodedLocation != null
                && location.distanceTo(lastGeocodedLocation) < GEOCODE_MIN_MOVE_METERS) {
            return;
        }
        geocodeInFlight = true;
        geocodeExecutor.execute(() -> {
            String name = resolveCityOrCounty(location);
            runOnUiThread(() -> {
                geocodeInFlight = false;
                TextView label = findViewById(R.id.txt_location);
                if (name != null) {
                    // 성공했을 때만 기준점을 갱신한다 — 실패(백엔드 타임아웃 등)면 기준점이
                    // 그대로라서 다음 위치 콜백이 자연스럽게 재시도가 된다.
                    // (에뮬레이터의 GMS 지오코딩 백엔드는 워밍업 전 첫 호출이 곧잘 타임아웃 난다)
                    lastGeocodedLocation = location;
                    label.setText(getString(R.string.location_prefix, name));
                } else {
                    label.setText(getString(R.string.location_failed));
                }
            });
        });
    }

    /**
     * 좌표 → "○○시" 또는 "○○군" 문자열. 실패하면 null.
     * Geocoder는 기기의 지오코딩 백엔드(Play services)에 위임하므로
     * AOSP 이미지나 오프라인 환경에서는 결과가 없을 수 있다.
     */
    private String resolveCityOrCounty(Location location) {
        try {
            Geocoder geocoder = new Geocoder(this, Locale.KOREA);
            // 동기 호출은 API 33부터 deprecated지만 백그라운드 스레드에서는 여전히 유효하고,
            // minSdk 28을 지원하려면 결국 이 경로가 필요해 버전 분기 없이 이것만 쓴다.
            List<Address> results = geocoder.getFromLocation(
                    location.getLatitude(), location.getLongitude(), 1);
            if (results == null || results.isEmpty()) {
                return null;
            }
            Address address = results.get(0);
            // 한국 주소 매핑: adminArea=도/특별시/광역시, locality·subAdminArea=시/군.
            // 행정구역 크기가 작은 쪽부터 훑어 "…시"/"…군"으로 끝나는 첫 구성요소를 고른다.
            // (성남시·완주군처럼 도 아래 시/군이 우선, 서울특별시처럼 광역 단위는 마지막 폴백)
            for (String part : new String[]{
                    address.getLocality(), address.getSubAdminArea(), address.getAdminArea()}) {
                if (part != null && (part.endsWith("시") || part.endsWith("군"))) {
                    return part;
                }
            }
            return address.getAdminArea(); // 시/군이 없는 주소(해외 등)면 광역 단위라도 표시
        } catch (IOException e) {
            Log.w(TAG, "역지오코딩 실패", e);
            return null;
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        // FusedLocationSource가 자신이 요청한 권한 응답이면 소비한다(true).
        // 거부됐다면 추적 모드를 꺼서 SDK가 위치를 계속 기다리지 않게 한다 — 가이드 4-2 패턴.
        if (locationSource.onRequestPermissionsResult(requestCode, permissions, grantResults)) {
            if (!locationSource.isActivated() && naverMap != null) {
                naverMap.setLocationTrackingMode(LocationTrackingMode.None);
            }
            return;
        }
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        geocodeExecutor.shutdown();
    }
}
