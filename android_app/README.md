# android_app/ — TV3 (Android & UX)

Project Android Native (Kotlin, Gradle Wrapper) cho Hệ thống Hỗ trợ Di chuyển Thông minh dành cho Người Khiếm thị.

> **Trạng thái hiện tại: Ngày 4 – Thứ 5, Tuần 1 (IMU `pitch/roll` + Gait LPF 1.5 Hz + Bộ nhúng & Benchmark YOLO26n COCO 416 vs 512 + CameraX Foreground Service + NPU Spike Depth + Contracts v1.0).**
> Chưa tích hợp Onboarding giọng nói (Thứ 6), Step Detector / SoundPool / Rung / Thermal (Tuần 2) và đang chờ file `.tflite` thực tế từ TV1 & TV2. **Không sử dụng để hỗ trợ di chuyển thực tế.**

## Ghi chú cấu trúc mã nguồn (Cập nhật Ngày 4 / Thứ 5)

### Cấu hình Gradle & Manifest
- `gradle/libs.versions.toml`, `app/build.gradle.kts`: AGP `9.4.1`, Gradle `9.6.0`, CameraX `1.4.2`, Lifecycle Service `2.10.0`, LiteRT `1.4.2` (`litert`, `litert-gpu`, `litert-gpu-api`), `noCompress += "tflite"`, `versionName = "0.4.0-day4-imu-yolo"`.
- `app/src/main/AndroidManifest.xml`: Quyền `CAMERA`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CAMERA`, `POST_NOTIFICATIONS`; khóa `portrait`; khai báo `CameraForegroundService` (`foregroundServiceType="camera"`).

### Mã nguồn Kotlin (`app/src/main/java/com/blindnav/assist/`)
- `time/MonotonicClock.kt`: Đồng hồ đơn điệu `SystemClock.elapsedRealtimeNanos()`.
- `sensor/ChestOrientationMath.kt`: Tính `(pitchDeg, rollDeg)` cho tư thế đeo dọc Portrait trước ngực (`+10°` = chúc xuống `10°`, kiểm tra vùng mục tiêu `pitch 10° ± 2°`, `|roll| ≤ 5°`).
- `sensor/GaitLowPassFilter.kt`: Bộ lọc thông thấp bậc 1 theo thời gian thực (`cutoffHz = 1.5 Hz`) khử dao động nhịp bước chân.
- `sensor/ImuSensorController.kt`: Đọc `SensorManager` (`TYPE_ROTATION_VECTOR` → fallback `TYPE_GRAVITY` → `TYPE_ACCELEROMETER`), áp dụng Gait LPF và đổ trực tiếp `pitchDeg`/`rollDeg` thật vào `FramePacket.imu`.
- `ml/YoloInputPreprocessor.kt`: Tiền xử lý ảnh đầu vào cho YOLO26n LiteRT theo đúng spec **`NCHW [1, 3, H, W]`** (và tự hỗ trợ `NHWC [1, H, W, 3]`), tái sử dụng `ByteBuffer`.
- `ml/YoloPostProcessor.kt`: Giải mã output **`[1, 84, N]`** (và `[1, N, 84]` / `[1, 10, N]`), lọc đúng **6 lớp COCO** (`person`, `bicycle`, `car`, `motorbike`, `chair`, `table`) + Greedy NMS nhẹ.
- `ml/Yolo26nLiteRtDetector.kt`: Triển khai interface `ObjectDetector` bằng LiteRT (GPU Delegate + fallback CPU XNNPACK 4 luồng).
- `ml/YoloBenchmarkRunner.kt`: Tự quét `yolo26n_coco_{416,512}_fp32.tflite`, đo FPS thực tế (bao gồm cả NMS), so sánh 416px vs 512px (mục tiêu ≥ 15 FPS) và lưu báo cáo `.txt` vào `benchmark_logs/`.
- `camera/{CameraFpsTracker.kt, CameraTimestampNormalizer.kt, CameraXController.kt}`: CameraX Portrait 30 FPS 1x `STRATEGY_KEEP_ONLY_LATEST`, `YUV_420_888`.
- `service/{AppPipelineSession.kt, CameraForegroundService.kt}`: Foreground Service duy trì cả CameraX lẫn IMU + Gait LPF chạy nền trong túi đeo.
- `benchmark/{BenchmarkStats.kt, LiteRtNpuSpikeRunner.kt}`: Bộ đo NPU Spike Depth (`P50 / P95 L ≤ 150 ms`) cho Gate 1.
- `contract/*`, `mock/*`, `pipeline/*`, `ui/*`: Kết nối `contracts/` v1.0, Mock Detector/Depth, điều phối pipeline & giao diện kiểm thử.

### Hướng dẫn nạp file `.tflite` đo thực tế (không cần build lại APK)
```powershell
# Đẩy model YOLO26n COCO (TV1) và Depth (TV2) lên máy Android test:
adb push yolo26n_coco_416_fp32.tflite /sdcard/Android/data/com.blindnav.assist/files/models/
adb push yolo26n_coco_512_fp32.tflite /sdcard/Android/data/com.blindnav.assist/files/models/
adb push depth_anything_v2_metric_small_308.tflite /sdcard/Android/data/com.blindnav.assist/files/models/
adb push yolo26n_depth_384.tflite /sdcard/Android/data/com.blindnav.assist/files/models/

# Mở app bấm "Đo FPS YOLO (416/512)" hoặc "NPU Spike Depth" và xem Logcat:
adb logcat -s BlindNavYoloBench:D BlindNavNpuSpike:D BlindNavImu:D BlindNavFgsCamera:D
```

### Lệnh build và kiểm thử
```powershell
cd android_app
.\gradlew.bat testDebugUnitTest assembleDebug
```
