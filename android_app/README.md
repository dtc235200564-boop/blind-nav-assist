# android_app/ — TV3 (Android & UX)

Project Android Native (Kotlin, Gradle Wrapper) cho Hệ thống Hỗ trợ Di chuyển Thông minh dành cho Người Khiếm thị.

> **Trạng thái hiện tại: Ngày 2 – Thứ 3, Tuần 1 (App khung + Contracts v1.0 end-to-end + CameraX Portrait 30 FPS 1x `KEEP_ONLY_LATEST`).**
> Dữ liệu nhận diện vật thể & đo khoảng cách hiện vẫn là **MOCK** (chưa chạy model ML thật, chưa có Foreground Service / IMU thật / Onboarding / Core Engine) và **không được sử dụng để hỗ trợ di chuyển thực tế**.

## Ghi chú cấu trúc mã nguồn (Cập nhật Ngày 2 / Thứ 3)

### Cấu hình Gradle & Project
- `settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`, `gradlew`, `gradlew.bat`, `gradle/wrapper/*`: Gradle Wrapper `9.6.0`.
- `gradle/libs.versions.toml`: AGP `9.4.1`, AndroidX Core/AppCompat/Material/Activity/ConstraintLayout, **CameraX `1.4.2`** (`camera-core`, `camera-camera2`, `camera-lifecycle`, `camera-view`), JUnit `4.13.2`.
- `app/build.gradle.kts`: `compileSdk = 37`, `buildToolsVersion = "36.0.0"`, `minSdk = 26`, `targetSdk = 36`, ViewBinding, Java/Kotlin 17, `versionName = "0.2.0-day2-camerax"`.
- `local.properties`: Đường dẫn SDK cục bộ (`.gitignore` bỏ qua, không commit).

### Mã nguồn Kotlin (`app/src/main/java/com/blindnav/assist/`)
- `time/MonotonicClock.kt`: Đồng hồ đơn điệu `SystemClock.elapsedRealtimeNanos()` dùng chung toàn pipeline.
- `camera/CameraFpsTracker.kt`: Đo FPS cửa sổ trượt 30 khung và đếm lỗi timestamp không đơn điệu.
- `camera/CameraTimestampNormalizer.kt`: Chuẩn hóa timestamp Camera2 (`SENSOR_REALTIME` vs fallback `SystemClock.elapsedRealtimeNanos()`) đảm bảo tăng đơn điệu.
- `camera/CameraXController.kt`: Cấu hình CameraX `Preview` + `ImageAnalysis` dọc (Portrait), ống kính chính sau **1x** (`zoomRatio = 1.0f`), target **30 FPS** (`CONTROL_AE_TARGET_FPS_RANGE = [30, 30]`), `STRATEGY_KEEP_ONLY_LATEST`, định dạng `YUV_420_888`, chạy trên luồng nền riêng và đóng `ImageProxy` trong `finally`.
- `contract/StagingContracts.kt`: 4 kiểu dữ liệu staging phía Android (`DetectionFrame`, `DepthResult`, `Alert`, `Mode`).
- `contract/Tv4ContractCompatibility.kt`: Adapter ánh xạ tương thích `contracts/` v1.0 của TV4.
- `contract/Tv4ContractModels.kt`: Model Kotlin + `ContractJsonSerializer` xuất JSON hợp lệ theo `contracts/frame_packet.schema.json` và `contracts/spatial_object.schema.json` v1.0.
- `mock/detector/{ObjectDetector.kt, MockObjectDetector.kt}`: Interface + Mock Detector 6 lớp COCO.
- `mock/depth/{DepthEstimator.kt, MockDepthEstimator.kt}`: Interface + Mock Depth theo mét (gắn nhãn `MOCK_DEPTH_NOT_REAL`).
- `pipeline/{MockPipelineSnapshot.kt, MockPipelineCoordinator.kt}`: Điều phối end-to-end (hỗ trợ cả `processCameraFrame` từ CameraX lẫn `stepFrame` offline), đo dấu mốc `elapsedRealtimeNanos` từng bước (`tCam -> tContract -> tDet -> tDepth -> tEnd`) và ghi Logcat `[E2E_STEPS]`.
- `ui/{MainUiState.kt, MainUiFormatter.kt, MainActivity.kt}`: Giao diện kiểm thử có `PreviewView` Portrait, xin quyền `CAMERA`, hiển thị FPS CameraX, thông số 1x, mốc thời gian từng bước và kết quả Mock Detector / Mock Depth.

### Unit Test (`app/src/test/java/com/blindnav/assist/`)
- `camera/CameraHelpersTest.kt`: Kiểm tra tính toán 30 FPS và chuẩn hóa timestamp đơn điệu.
- `mock/MockDetectorAndDepthTest.kt`: Kiểm tra Mock Detector & Mock Depth.
- `pipeline/MockPipelineCoordinatorTest.kt`: Kiểm tra luồng offline + luồng CameraX, thứ tự mốc `elapsedRealtimeNanos` từng bước và log `[E2E_STEPS]`.
- `contract/Tv4ContractCompatibilityTest.kt`: Kiểm tra JSON `FramePacket` / `SpatialObject` & enum `HazardAlert` khớp `contracts/` v1.0.

## Lệnh build và kiểm thử

```powershell
cd android_app
.\gradlew.bat testDebugUnitTest assembleDebug
```
