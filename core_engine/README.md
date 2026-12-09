# core_engine/
Phụ trách: TV4. Kotlin thuần (KHÔNG phụ thuộc Android SDK) để Unit Test chạy được trên máy tính.

## Đã có
| File | Việc |
|---|---|
| `Mode.kt` | 3 chế độ INDOOR / OUTDOOR / OUTDOOR_BUSY → kích thước buffer 12 / 16 / 20, T_STALE 450 / 600 / 750 ms (chờ chốt ở Gate 1) |
| `DynamicRingBuffer.kt` | Giữ N khung hình mới nhất, đổi kích thước lúc chạy, an toàn đa luồng |
| `QualityGate.kt` | Loại khung xấu: TILT (nghiêng) → LENS_COVERED (che lens) → DARK (tối) → BLUR (mờ). Ngưỡng trong `QualityGateConfig`, cần chỉnh theo dữ liệu thực địa |

## Cách TV3 dùng trong app Android
```kotlin
val buffer = DynamicRingBuffer.forMode<FrameData>(Mode.OUTDOOR)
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

Tuần 1 còn: `ModeAwareWatchdog` (Thứ 4), `Kalman2D` (Thứ 7).
