# android_app/ — TV3 (Android & UX)

Project Android Native (Kotlin, Gradle Wrapper) cho Hệ thống Hỗ trợ Di chuyển Thông minh dành cho Người Khiếm thị.

> **Trạng thái hiện tại: Ngày 3 – Thứ 4, Tuần 1 (CameraX Foreground Service chạy nền trong túi đeo + Bộ chạy LiteRT NPU Spike đo P50/P95 Gate 1 + Contracts v1.0 + Mock end-to-end).**
> Chưa tích hợp IMU thật/Gait LPF (Thứ 5), YOLO26n COCO (Thứ 5), Onboarding giọng nói (Thứ 6) và chưa có file `.tflite` từ TV2. **Không sử dụng để hỗ trợ di chuyển thực tế.**

## Ghi chú cấu trúc mã nguồn (Cập nhật Ngày 3 / Thứ 4)

### Cấu hình Gradle & Project
- `settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`, `gradlew`, `gradlew.bat`, `gradle/wrapper/*`: Gradle Wrapper `9.6.0`.
- `gradle/libs.versions.toml`: AGP `9.4.1`, AndroidX Core/AppCompat/Material/Activity/ConstraintLayout, CameraX `1.4.2`, **Lifecycle Service `2.10.0`**, **LiteRT `1.4.2`** (`litert`, `litert-gpu`, `litert-gpu-api`), JUnit `4.13.2`.
- `app/build.gradle.kts`: `compileSdk = 37`, `buildToolsVersion = "36.0.0"`, `minSdk = 26`, `targetSdk = 36`, ViewBinding, `noCompress += "tflite"`, Java/Kotlin 17, `versionName = "0.3.0-day3-fgs-npuspike"`.
- `app/src/main/AndroidManifest.xml`: Quyền `CAMERA`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CAMERA`, `POST_NOTIFICATIONS`; khóa `portrait`; khai báo `CameraForegroundService` với `foregroundServiceType="camera"`.

### Mã nguồn Kotlin (`app/src/main/java/com/blindnav/assist/`)
- `time/MonotonicClock.kt`: Đồng hồ đơn điệu `SystemClock.elapsedRealtimeNanos()`.
- `camera/{CameraFpsTracker.kt, CameraTimestampNormalizer.kt, CameraXController.kt}`: CameraX Portrait 30 FPS 1x `STRATEGY_KEEP_ONLY_LATEST`, `YUV_420_888`, hỗ trợ chạy có/không `PreviewView` khi gắn vào `CameraForegroundService`.
- `service/AppPipelineSession.kt`: Phiên dùng chung giữ `MockPipelineCoordinator`, `CameraTelemetry` và `ForegroundServiceStatus` độc lập với vòng đời `MainActivity`.
- `service/CameraForegroundService.kt`: `LifecycleService` (`foregroundServiceType="camera"`) duy trì CameraX khi app xuống nền / bỏ túi đeo, có thông báo liên tục + nút Dừng + log heartbeat `[FGS_CAMERA]` đếm số khung hình thu được khi chạy nền (`bgFrames`).
- `benchmark/BenchmarkStats.kt`: Tính `P50`, `P95`, đánh giá ngưỡng Gate 1 (`≤ 150 ms` Plan A, `150–300 ms` Plan B, `> 300 ms` hình học ngoài trời) và định dạng dòng báo cáo.
- `benchmark/LiteRtNpuSpikeRunner.kt`: Quét `.tflite` từ `getExternalFilesDir("models")` (`adb push`) và `assets/models/`, chạy Warmup (5) + Đo (30) bằng `Interpreter` GPU Delegate (tự fallback CPU XNNPACK 4 luồng và ghi rõ lý do nếu op không hỗ trợ GPU), ghi log `[NPU_SPIKE]` và lưu file báo cáo `.txt` vào `benchmark_logs/`.
- `contract/{StagingContracts.kt, Tv4ContractCompatibility.kt, Tv4ContractModels.kt}`: 4 kiểu staging + kết nối `contracts/` v1.0 (`FramePacket`, `SpatialObject`, `HazardAlert`).
- `mock/detector/*`, `mock/depth/*`, `pipeline/*`, `ui/*`: Mock Detector, Mock Depth, điều phối pipeline và giao diện kiểm thử tối giản.

### Hướng dẫn chạy NPU Spike khi nhận file `.tflite` từ TV2 (không cần build lại APK)
```powershell
# Đẩy model Depth của TV2 lên máy Android test đã cài app:
adb push depth_anything_v2_metric_small_308.tflite /sdcard/Android/data/com.blindnav.assist/files/models/
adb push yolo26n_depth_384.tflite /sdcard/Android/data/com.blindnav.assist/files/models/

# Mở app trên máy test và bấm nút "Chạy NPU Spike (Gate 1)", hoặc xem Logcat:
adb logcat -s BlindNavNpuSpike:D BlindNavFgsCamera:D BlindNavMockPipeline:D
```

### Lệnh build và kiểm thử
```powershell
cd android_app
.\gradlew.bat testDebugUnitTest assembleDebug
```
