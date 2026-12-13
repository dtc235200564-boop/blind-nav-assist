# android_app/ — TV3 (Android & UX)

Project Android Native (Kotlin, Gradle Wrapper) cho Hệ thống Hỗ trợ Di chuyển Thông minh dành cho Người Khiếm thị.

> **Trạng thái hiện tại: Ngày 1 – Tuần 1 (App khung + Mock Detector + Mock Depth).**
> Ứng dụng hiện chỉ chạy dữ liệu **MOCK**, chưa tích hợp CameraX, cảm biến, model ML thật hay Core Engine của TV4, và **không được sử dụng để hỗ trợ di chuyển thực tế**.

## Ghi chú cấu trúc mã nguồn (Ngày 1)

### Cấu hình Gradle & Project
- `settings.gradle.kts`: Khai báo tên project `BlindNavAssist` và module `:app`.
- `build.gradle.kts`: Cấu hình plugin Gradle gốc.
- `gradle/libs.versions.toml`: Danh mục phiên bản phụ thuộc (AGP `9.4.1`, AndroidX Core/AppCompat/Material/Activity/ConstraintLayout, JUnit 4).
- `gradle.properties`: Tùy chọn JVM, AndroidX, `nonTransitiveRClass`.
- `gradlew`, `gradlew.bat`, `gradle/wrapper/*`: Gradle Wrapper chính thức (`Gradle 9.6.0`).
- `app/build.gradle.kts`: Cấu hình module `:app` (`compileSdk = 37`, `buildToolsVersion = "36.0.0"`, `minSdk = 26`, `targetSdk = 36`, ViewBinding, Java/Kotlin 17).
- `app/proguard-rules.pro`: Cấu hình ProGuard/R8 mặc định.
- `local.properties`: Đường dẫn Android SDK cục bộ (được `.gitignore` bỏ qua, **không commit**).

### Mã nguồn Kotlin (`app/src/main/java/com/blindnav/assist/`)
- `time/MonotonicClock.kt`: Interface đồng hồ đơn điệu và `AndroidMonotonicClock` dùng `SystemClock.elapsedRealtimeNanos()`.
- `contract/StagingContracts.kt`: 4 kiểu dữ liệu staging tạm thời phía Android (`DetectionFrame`, `DepthResult`, `Alert`, `Mode`), thống nhất đơn vị mét và `timestampNs` (không thay thế `contracts/` của TV4).
- `contract/Tv4ContractCompatibility.kt`: Adapter chuẩn bị ánh xạ tương thích với `contracts/` v1.0 của TV4 (`FramePacket`, `SpatialObject`, `HazardAlert`).
- `mock/detector/ObjectDetector.kt`: Interface bộ nhận diện vật thể để thay bằng YOLO thật ở các ngày sau.
- `mock/detector/MockObjectDetector.kt`: Bộ nhận diện giả lập 6 lớp COCO (`person`, `bicycle`, `car`, `motorbike`, `chair`, `table`), hỗ trợ đổi kịch bản kiểm thử.
- `mock/depth/DepthEstimator.kt`: Interface bộ đo khoảng cách để thay bằng mô hình Depth thật ở các ngày sau.
- `mock/depth/MockDepthEstimator.kt`: Bộ ước lượng khoảng cách giả lập theo đơn vị mét, gắn nhãn `MOCK_DEPTH_NOT_REAL`, hỗ trợ đổi cấu hình kiểm thử và bảo toàn `frameId`/`timestampNs`.
- `pipeline/MockPipelineSnapshot.kt`: Model kết quả 1 chu kỳ khung hình giả lập và trạng thái vòng đời `PipelineRunState`.
- `pipeline/MockPipelineCoordinator.kt`: Điều phối `MockObjectDetector` + `MockDepthEstimator`, đảm bảo nhất quán `frameId` & `timestampNs` và ghi Logcat.
- `ui/MainUiState.kt`: State model tách biệt khỏi Activity.
- `ui/MainUiFormatter.kt`: Định dạng dữ liệu giả lập thành chuỗi hiển thị cho màn hình kiểm thử.
- `ui/MainActivity.kt`: Màn hình kiểm thử tối giản hiển thị cảnh báo MOCK, trạng thái hệ thống, vật thể và khoảng cách giả lập.

### Tài nguyên & Manifest (`app/src/main/`)
- `AndroidManifest.xml`: Khai báo `MainActivity` (chưa thêm quyền Camera/Service ngoài phạm vi Ngày 1).
- `res/layout/activity_main.xml`: Bố cục giao diện kiểm thử tối giản + banner cảnh báo MOCK.
- `res/values/strings.xml`, `colors.xml`, `themes.xml`: Chuỗi tiếng Việt, bảng màu tương phản cao, theme Material3.

### Unit Test (`app/src/test/java/com/blindnav/assist/`)
- `mock/MockDetectorAndDepthTest.kt`: Kiểm tra 6 lớp giả lập, bbox/confidence/trackId, cờ `isMock`, đơn vị mét và đổi cấu hình Depth.
- `pipeline/MockPipelineCoordinatorTest.kt`: Kiểm tra `frameId` tăng đều, `timestampNs` đơn điệu khớp giữa Detector và Depth, và đầu ra log.
- `contract/Tv4ContractCompatibilityTest.kt`: Kiểm tra adapter tương thích khóa & enum với `contracts/` v1.0 của TV4.

## Lệnh build và kiểm thử (Windows PowerShell)

```powershell
cd android_app
.\gradlew.bat testDebugUnitTest assembleDebug
```
