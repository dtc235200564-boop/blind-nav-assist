# android_app/ — TV3 (Android App Final & Eyes-Free UX)

Ứng dụng Android Native (Kotlin, Gradle Wrapper `9.6.0`) chạy **100% On-Device** tích hợp trực tiếp module **`:core_engine`** (`BlindNavCoreEngine.kt`) của TV4, bộ nhãn **VN-12** (`ai_pipeline/classes.yaml`) của TV1 và cấu hình hiệu chuẩn (`device_calibration.json`) của TV2 cho thiết bị chuẩn **OnePlus Ace 3V**.

> **Trạng thái: APK Final (`1.0.0-final`) trên nhánh `feature/tv3-app-final`.**
> Mặc định chạy **On-Device thật** (đã tắt chế độ MOCK mặc định; chỉ giữ nút bật Debug Mock phụ khi test không có `.tflite`).

## Kiến trúc & Ghi chú File Chính

### 1. Kết nối Monorepo (`settings.gradle.kts`, `app/build.gradle.kts`)
- Nhúng trực tiếp `includeBuild("../core_engine")` qua dependency `vn.blindnav:core_engine` của TV4.
- Task Gradle `syncTeamConfigsToAssets` tự động đóng gói `../ai_pipeline/classes.yaml` và `../ai_pipeline/depth/data/device_calibration.json` vào `assets/config/` lúc build (vẫn ưu tiên file ghi đè nếu đẩy bằng `adb push` vào `/files/models/`).

### 2. Luồng On-Device Trong `CameraForegroundService`
- `camera/{CameraXController, CameraFpsTracker, CameraTimestampNormalizer}`: CameraX Portrait 30 FPS 1x (`zoomRatio = 1.0f`), `YUV_420_888`, `STRATEGY_KEEP_ONLY_LATEST`, chuẩn hóa `SystemClock.elapsedRealtimeNanos()`.
- `ml/TeamConfigLoader.kt`: Nạp `ClassRegistry` (VN-12) & `CalibrationConfig` (OnePlus Ace 3V).
- `ml/YuvFrameConverter.kt`: Tách kênh Y cho `QualityGate` và chuyển `YUV_420_888` xoay Portrait sang Direct `ByteBuffer` (`NCHW`/`NHWC`) không cấp phát Bitmap rác.
- `ml/Yolo26nLiteRtDetector.kt` + `ml/YoloPostProcessor.kt`: Suy luận YOLO26n VN-12 (`[1, 16, N]`) & COCO (`[1, 84, N]`) + Greedy NMS, chạy luồng nền `YoloInferenceThread` (15–20 FPS).
- `ml/DepthLiteRtEstimator.kt`: Suy luận Depth LiteRT (hỗ trợ cả 1 checkpoint chung `YOLO26n-depth` lẫn 2 checkpoint Indoor/Outdoor `Depth-Anything-V2`), chạy song song trên `DepthInferenceThread` (5–8 FPS).
- `ml/FpsBudgetController.kt`: Tự hạ nhịp FPS YOLO/Depth theo `Mode` (`NORMAL / MODERATE / SEVERE`).
- `service/CameraForegroundService.kt`: Gọi trực tiếp **`BlindNavCoreEngine`** (`onCameraFrame`, `onDetections`, `onDepthMap`, `onStepDetected`, `onThermalModeChanged`, `onEnvironmentChanged`, và `onWatchdogTick` mỗi 100 ms).

### 3. Cảm biến, Chuyển chế độ & Voice Onboarding
- `sensor/{ChestOrientationMath, GaitLowPassFilter, ImuSensorController}`: Đọc `pitch`, `roll`, `yaw` + lọc bước chân `1.5 Hz`.
- `sensor/StepSensorController.kt`: `TYPE_STEP_DETECTOR` + tự fallback sang đỉnh gia tốc kế nếu thiếu hoặc trễ `> 300 ms`.
- `sensor/ThermalMonitorController.kt`: `PowerManager.OnThermalStatusChangedListener` + nhiệt độ pin `BatteryManager`.
- `sensor/AmbientLightAndVolumeToggle.kt`: Giữ phím giảm âm lượng **1 giây** đổi `INDOOR ↔ OUTDOOR`; `TYPE_LIGHT` chỉ gợi ý nhắc nhẹ.
- `onboarding/*`: Nhập chiều cao `H_user` bằng giọng nói/nút ±1 cm (`h_cam = 0.74·H`, `L_step = 0.415·H`) + căn góc TTS `10° ± 2°`, `|roll| ≤ 5°`.

### 4. Phản hồi Không cần nhìn, Debug Overlay & CSV Telemetry
- `feedback/AudioFeedbackController.kt` + `res/raw/clip_{stop,left,right,car,motorbike,stairs,pothole}.wav`: `SoundPool` nạp sẵn 7 clip `≤ 300 ms` (không gọi TTS khi cảnh báo gấp), có cảnh báo Bluetooth A2DP và nút tổng hợp 7 clip giọng Việt offline.
- `feedback/HapticFeedbackController.kt`: 3 mẫu rung (`HIGH` 1 nhịp, `CRITICAL` 3 nhịp, `FAIL_SAFE` 400 ms).
- `ui/DebugOverlayView.kt`: Vẽ đè BBox + nhãn VN-12 + `d_horiz` (m) + 3 hành lang Free-Space + thanh HUD, đi kèm nút **"Màn hình tối bỏ túi"**.
- `telemetry/TelemetryCsvLogger.kt`: Xuất file CSV chuẩn **15 cột** vào `/sdcard/Android/data/com.blindnav.assist/files/telemetry/*.csv` cho TV4 đo 45 phút & độ trễ vật lý.

## Kiểm tra khi demo

- Nếu thiếu file Depth, watchdog vẫn báo STALE. Cảnh báo xe riêng dùng YOLO ≥ 0,40 và ước lượng mặt đất khi IMU còn mới hoặc kích thước bbox. Khoảng cách chưa xác định để trống trong CSV. Không dùng kết quả này để chấm độ chính xác Depth.
- Tên model chứa `dav2` hoặc `depth_anything` dùng ImageNet mean/std. Gắn `raw01` hoặc `builtin_norm` nếu đầu vào đã là RGB 0–1. Kiểm tra summary và đúng checkpoint trong/ngoài trời trước khi chạy.
- Giữ phím giảm âm lượng khi Activity đang nhận phím. Kiểm tra khóa màn hình thật riêng với chế độ bỏ túi. Preview máy thật ưu tiên 4:3 độ phân giải cao, emulator giới hạn tối đa 640×480.

## Lệnh Build, Test & Triển khai lên OnePlus Ace 3V
```powershell
# 1. Build & chạy toàn bộ Unit Test cả :core_engine và :app
cd D:\HOCMAY\blind-nav-assist\android_app
.\gradlew.bat :core_engine:test :app:testDebugUnitTest :app:assembleDebug

# 2. Cài APK Final lên OnePlus Ace 3V
adb install -r app\build\outputs\apk\debug\app-debug.apk

# 3. Đẩy model .tflite thật (TV1 & TV2) vào máy
adb push yolo26n_vn12_fp32.tflite /sdcard/Android/data/com.blindnav.assist/files/models/
adb push yolo26n_depth_384.tflite /sdcard/Android/data/com.blindnav.assist/files/models/

# 4. Kéo log Gate 1 và CSV Telemetry 45 phút cho TV4
adb pull /sdcard/Android/data/com.blindnav.assist/files/benchmark_logs D:\HOCMAY\gate1_logs
adb pull /sdcard/Android/data/com.blindnav.assist/files/telemetry      D:\HOCMAY\telemetry_csv
```
