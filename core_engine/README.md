# core_engine/
Phụ trách: TV4. Kotlin thuần (KHÔNG phụ thuộc Android SDK) để Unit Test chạy được trên máy tính.

## Đã có
| File | Việc |
|---|---|
| `Mode.kt` | 3 chế độ theo nhiệt NORMAL / MODERATE / SEVERE → buffer 12 / 16 / 20, T_STALE 450 / 600 / 750 ms |
| `DynamicRingBuffer.kt` | Giữ N khung hình mới nhất, đổi kích thước lúc chạy, an toàn đa luồng |
| `QualityGate.kt` | Loại khung xấu: TILT (\|pitch\| > 45°, \|roll\| > 35°) → LENS_COVERED → DARK → BLUR. Ngưỡng trong `QualityGateConfig` |
| `ModeAwareWatchdog.kt` | NORMAL → DEGRADED → FAIL_SAFE → RECOVER; báo FAIL_SAFE khi cắt luồng YOLO/Depth, camera đứng, ảnh xấu kéo dài |
| `Kalman2D.kt` | Theo dõi [u, u_dot, d, d_dot], lọc bước chân 1.5 Hz, TTC; `CollisionAssessor`: Proximity ≤ 1.2 m báo ngay, TTC ≤ 2.5 s xác nhận 3 khung |

## Cách TV3 dùng trong app Android
```kotlin
val buffer = DynamicRingBuffer.forMode<FrameData>(Mode.NORMAL)
val gate = QualityGate()

// trong ImageAnalysis.Analyzer của CameraX:
val y = image.planes[0]
val bytes = ByteArray(y.buffer.remaining()).also { y.buffer.get(it) }
val q = gate.check(bytes, image.width, image.height, pitchDeg, rollDeg, rowStride = y.rowStride)
if (q.passed) buffer.push(frameData) else { /* báo QualityGate lỗi: q.reason */ }
```

## Chạy Unit Test
Cần JDK 17 trở lên. Lần đầu tạo Gradle wrapper (chỉ một lần, rồi commit các file `gradlew*` và `gradle/`):
```powershell
gradle wrapper --gradle-version 9.6.0
```
Sau đó:
```powershell
.\gradlew.bat test
```
Hoặc mở thư mục `core_engine/` bằng IntelliJ IDEA / Android Studio và bấm ▶ cạnh tên class test.

Tuần 2: ghép YOLO ↔ Depth theo thời điểm, Risk Scorer, Step Memory.
