# android_app/ — TV3 (Android & UX)

Project Android Native (Kotlin, Gradle Wrapper) cho Hệ thống Hỗ trợ Di chuyển Thông minh dành cho Người Khiếm thị.

> **Trạng thái hiện tại: Ngày 5 – Thứ 6, Tuần 1 (Hoàn thiện toàn bộ phần độc lập Tuần 1 của TV3: Voice Onboarding + IMU Gait LPF + CameraX 30 FPS 1x Foreground Service + LiteRT NPU Spike Depth + YOLO26n COCO Benchmark + Contracts v1.0 + Mock end-to-end).**
> Các tính năng Tuần 2 (`TYPE_STEP_DETECTOR`, `SoundPool`, rung `VibrationEffect`, `Thermal API`, `QualityGate`) chưa triển khai ở Tuần 1. **Không sử dụng để hỗ trợ di chuyển thực tế.**

## Ghi chú cấu trúc mã nguồn (Cập nhật Ngày 5 / Thứ 6)

### Cấu hình Gradle & Manifest
- `gradle/libs.versions.toml`, `app/build.gradle.kts`: AGP `9.4.1`, Gradle `9.6.0`, CameraX `1.4.2`, Lifecycle Service `2.10.0`, LiteRT `1.4.2` (`litert`, `litert-gpu`, `litert-gpu-api`), `noCompress += "tflite"`, `versionName = "0.5.0-day5-onboarding"`.
- `app/src/main/AndroidManifest.xml`: Quyền `CAMERA`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CAMERA`, `POST_NOTIFICATIONS`; `<queries>` cho TTS & Speech Recognizer; khóa `portrait`; khai báo `CameraForegroundService` (`foregroundServiceType="camera"`).

### Mã nguồn Kotlin (`app/src/main/java/com/blindnav/assist/`)
- `time/MonotonicClock.kt`: Đồng hồ đơn điệu `SystemClock.elapsedRealtimeNanos()`.
- `onboarding/UserProfileMath.kt`: Tính `h_cam = 0.74 × H_user` và `L_step = 0.415 × H_user` từ chiều cao người dùng (cm/m).
- `onboarding/VoiceHeightParser.kt`: Phân tích câu nói / chuỗi nhập chiều cao tiếng Việt (`"170"`, `"1m68"`, `"1 mét 70"`, `"một mét sáu lăm"`...).
- `onboarding/MountAlignmentAdvisor.kt`: Máy trạng thái hướng dẫn căn góc không nhìn màn hình (`pitch 10° ± 2°`, `|roll| ≤ 5°`), yêu cầu giữ yên 2.0 giây trước khi xác nhận hoàn tất, có cooldown 2.2 giây chống lặp giọng.
- `onboarding/OnboardingPreferences.kt`: Lưu bền vững `H_user` và trạng thái căn góc vào `SharedPreferences`.
- `onboarding/VoiceOnboardingController.kt`: Điều khiển Android `TextToSpeech` (`vi-VN`, fallback mặc định) và `RecognizerIntent` cho luồng Onboarding.
- `sensor/{ChestOrientationMath.kt, GaitLowPassFilter.kt, ImuSensorController.kt}`: Đọc IMU `pitch`/`roll` tư thế đeo ngực + bộ lọc thông thấp nhịp bước `1.5 Hz`, đổ dữ liệu thật vào `FramePacket.imu`.
- `ml/{YoloInputPreprocessor.kt, YoloPostProcessor.kt, Yolo26nLiteRtDetector.kt, YoloBenchmarkRunner.kt}`: Tiền xử lý `NCHW [1,3,H,W]` / `NHWC`, giải mã `[1,84,N]` + lọc 6 lớp COCO + NMS nhẹ và benchmark FPS 416 vs 512.
- `camera/{CameraFpsTracker.kt, CameraTimestampNormalizer.kt, CameraXController.kt}`: CameraX Portrait 30 FPS 1x `STRATEGY_KEEP_ONLY_LATEST`, `YUV_420_888`.
- `service/{AppPipelineSession.kt, CameraForegroundService.kt}`: Foreground Service duy trì CameraX + IMU chạy nền trong túi đeo.
- `benchmark/{BenchmarkStats.kt, LiteRtNpuSpikeRunner.kt}`: Bộ đo NPU Spike Depth (`P50 / P95 L ≤ 150 ms`) cho Gate 1.
- `contract/*`, `mock/*`, `pipeline/*`, `ui/*`: Kết nối `contracts/` v1.0, Mock Detector/Depth, điều phối pipeline và giao diện kiểm thử.

### Hướng dẫn nạp file `.tflite` đo thực tế (không cần build lại APK)
```powershell
adb push yolo26n_coco_416_fp32.tflite /sdcard/Android/data/com.blindnav.assist/files/models/
adb push yolo26n_coco_512_fp32.tflite /sdcard/Android/data/com.blindnav.assist/files/models/
adb push depth_anything_v2_metric_small_308.tflite /sdcard/Android/data/com.blindnav.assist/files/models/
adb push yolo26n_depth_384.tflite /sdcard/Android/data/com.blindnav.assist/files/models/
```

### Lệnh build và kiểm thử
```powershell
cd android_app
.\gradlew.bat testDebugUnitTest assembleDebug
```
