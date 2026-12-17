# core_engine/
Phụ trách: TV4. Kotlin thuần (KHÔNG phụ thuộc Android SDK, không thư viện ngoài) để Unit Test chạy được trên máy tính.

## TV3 chỉ cần gọi một class: `BlindNavCoreEngine`
```kotlin
val engine = BlindNavCoreEngine(
    calibration = CalibrationConfig.fromJson(assets.readText("device_calibration.json")), // TV2
    classRegistry = ClassRegistry.fromYaml(assets.readText("classes.yaml")),             // TV1
    hCamM = 0.74f * hUser,   // từ Voice Onboarding
    lStepM = 0.415f * hUser,
)

// Mọi thời điểm: SystemClock.elapsedRealtimeNanos() LÚC CHỤP khung hình. Gọi từ nhiều luồng được.
val q = engine.onCameraFrame(frameId, tsNs, yPlane, w, h, pitchDeg, rollDeg, rowStride)  // q.passed = false -> bỏ khung
val out1 = engine.onDetections(frameId, tsNs, rawBoxes)          // luồng YOLO, tọa độ chuẩn hóa 0..1 Portrait
val out2 = engine.onDepthMap(frameId, tsNs, depth, dw, dh, inferMs) // luồng Depth, D_raw chưa hiệu chuẩn
engine.onWatchdogTick(SystemClock.elapsedRealtimeNanos())?.let(::play) // mỗi ~100 ms
engine.onStepDetected(tsNs, yawDeg)                // TYPE_STEP_DETECTOR
engine.onThermalModeChanged(Mode.MODERATE)         // Thermal API
engine.onEnvironmentChanged(Environment.INDOOR)    // giữ phím giảm âm lượng 1 s

fun handle(out: EngineOutput) {
    val a = out.alert ?: return
    if (out.interruptCurrent) stopCurrentClipAndVibration()
    play(a)  // a.audioClip: STOP "Dừng!" / LEFT "Trái!" / RIGHT "Phải!"; a.hapticPattern: HIGH 1 nhịp, CRITICAL 3 nhịp, FAIL_SAFE 400 ms
}
```
`out.trackedObjects` (SpatialObject) và `out.freeSpace` (Trái/Giữa/Phải) dùng cho Debug Overlay; `toJson()` cho log.

**Quy ước cần khớp với TV3:**
- `pitchDeg` DƯƠNG = camera chúc xuống (đeo đúng ≈ +10°).
- Bản đồ Depth phủ đúng toàn khung ảnh (resize thẳng). Nếu dùng letterbox thì cắt viền trước khi gọi `onDepthMap`.
- Giá trị Depth ≤ 0 / NaN được bỏ qua.

## Các phần bên trong
| File | Việc |
|---|---|
| `BlindNavCoreEngine.kt` | Điểm gọi duy nhất; ghép YOLO ↔ Depth theo frame_id / thời điểm trong Ring Buffer, bù trễ Depth cho Kalman |
| `Mode.kt`, `Environment.kt` | Chế độ nhiệt NORMAL/MODERATE/SEVERE (buffer 12/16/20, T_STALE 450/600/750 ms); INDOOR/OUTDOOR |
| `DynamicRingBuffer.kt` | Giữ N bản ghi mới nhất, đổi kích thước theo chế độ |
| `QualityGate.kt` | Loại khung: nghiêng (\|pitch\| > 45°, \|roll\| > 35°), che lens, tối, mờ |
| `ByteTrack.kt` | Gán track_id ổn định: ghép IoU 2 vòng (khung chắc / khung yếu), giữ mất dấu tối đa 30 khung |
| `SpatialFusion.kt` | Vùng lõi 50% khung → phân vị 25 → affine (In/Out) → bù pitch ra d_horiz, bearing; kiểm chéo Ground-Plane |
| `FreeSpaceAnalyzer.kt` | Lối trống Trái/Giữa/Phải, vật lạ không nhãn, vật ngang đầu H3 (≤ 3 m), hụt chân H2 (thấp hơn ≥ 0.40 m) |
| `Kalman2D.kt` | [u, u_dot, d, d_dot], lọc bước chân 1.5 Hz, TTC; Proximity ≤ 1.2 m, TTC ≤ 2.5 s xác nhận 3 khung |
| `StepMemory.kt` | Nhớ ổ gà / bậc xuống đã ra khỏi mép dưới: trừ L_step mỗi bước, nhắc ≤ 0.8 m, xóa < −0.5 m / quay > 45° / 15 s |
| `RiskScorer.kt` | Chấm điểm: class_weight × khoảng cách × TTC × hướng; chọn mức HIGH/CRITICAL và hướng né |
| `AlertScheduler.kt` | Mỗi lần chỉ phát 1 cảnh báo; cooldown; CRITICAL ngắt HIGH; vào vùng Proximity thì nhắc lại ngay |
| `ModeAwareWatchdog.kt` | NORMAL → DEGRADED → FAIL_SAFE → RECOVER khi cắt YOLO/Depth, camera đứng, ảnh xấu kéo dài |
| `CalibrationConfig.kt`, `ClassRegistry.kt` | Đọc `device_calibration.json` (TV2) và `classes.yaml` (TV1) |
| `Contracts.kt` | `SpatialObject`, `HazardAlert` khớp contracts v1.0, có `toJson()` |

## Chạy Unit Test
Cần JDK 17 trở lên. Trong thư mục `core_engine/`:
```powershell
.\gradlew.bat test
```
Hoặc mở `core_engine/` bằng Android Studio / IntelliJ và bấm ▶ cạnh tên class test.

Test đọc trực tiếp `ai_pipeline/classes.yaml` và `contracts/examples/*.json` của repo. `BlindNavCoreEngineTest` mô phỏng người đi 1.2 m/s vào vật cản
(YOLO 15 FPS, Depth 7.5 FPS trễ 2 khung) và kiểm tra FAIL_SAFE khi cắt Depth, cắt YOLO, che lens.

## Ghép vào app Android (TV3)
Trong `android_app/settings.gradle.kts`:
```kotlin
include(":core_engine")
project(":core_engine").projectDir = file("../core_engine")
```
rồi `implementation(project(":core_engine"))`. Nếu Gradle báo plugin Kotlin đã có trên classpath với phiên bản khác,
xóa `version "2.2.10"` trong `core_engine/build.gradle.kts`, hoặc dùng `includeBuild("../core_engine")`.

## Còn chờ
- Số đo THẬT trên OnePlus Ace 3V trong `device_calibration.json` (TV2): bản hiện tại là số tạm, trùng `CalibrationConfig.SAMPLE`.
  `FusionVectorsTest` đã so khớp công thức với `fusion_test_vectors.json` của TV2 (sai số < 1e-3 m), nhưng chưa chứng minh khoảng cách đúng ngoài thực địa.
- Các ngưỡng (hành lang 0.6 m, vật cản ≥ 15 cm, cooldown...) là giá trị khởi điểm, chỉnh lại sau khi phát lại clip H1–H4.
