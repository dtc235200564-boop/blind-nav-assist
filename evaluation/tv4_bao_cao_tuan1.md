# Báo cáo Tuần 1 — TV4 (Core Engine & QA)

## Đã xong

| Việc | Kết quả | Nơi xem |
|---|---|---|
| Git Monorepo, quy tắc nhánh | Repo `blind-nav-assist`, nhánh `main` / `dev` / `feature/*` | `CONTRIBUTING.md` |
| Hợp đồng dữ liệu v1.0 | 3 JSON Schema + ví dụ, script kiểm tra | `contracts/`, `scripts/validate_contracts.py` |
| DynamicRingBuffer | Giữ 12 / 16 / 20 khung mới nhất theo chế độ, đổi kích thước lúc chạy, an toàn đa luồng | `core_engine/.../DynamicRingBuffer.kt` |
| QualityGate | Phát hiện nghiêng (\|pitch\| > 45°, \|roll\| > 35°), che lens, tối, mờ từ kênh Y của CameraX | `core_engine/.../QualityGate.kt` |
| ModeAwareWatchdog | NORMAL → DEGRADED → FAIL_SAFE → RECOVER; T_STALE 450/600/750, T_WD_STALL 500, T_DEBOUNCE 1.0 s, T_RECOVER 2.0 s, nhắc lại ≤ 1.5 s | `core_engine/.../ModeAwareWatchdog.kt` |
| Kalman2D + TTC | Trạng thái [u, u_dot, d, d_dot]; lọc bước chân 1.5 Hz (trễ ~0.21 s, đã bù); Proximity ≤ 1.2 m báo ngay; TTC ≤ 2.5 s xác nhận 3 khung | `core_engine/.../Kalman2D.kt` |
| Unit Test | **47 test đạt** (RingBuffer 10, QualityGate 10, Watchdog 13, Kalman 9, Collision 5) | `core_engine/src/test/` |
| Auto-Blur | Làm mờ mặt / biển số cho ảnh, video, thư mục; không ghi đè gốc; xuất báo cáo CSV | `scripts/auto_blur.py` |
| Kịch bản H1–H4 | 15 kịch bản (7 trong nhà, 8 ngoài trời) + nhật ký quay + cách tính kết quả | `evaluation/scenarios_h1_h4.md` |
| Biên bản Gate 1 | Mẫu chương trình họp, bảng số liệu, quyết định | `evaluation/gate1_bien_ban.md` |

## Chưa xong / cần lưu ý

- **Clip H1–H4 thực địa** (Thứ 5, 6): chưa quay → cần quay bù, ưu tiên IN-01, IN-04, OUT-01, OUT-02, OUT-05, OUT-07.
- **Auto-Blur chưa thử trên ảnh có mặt người thật**; bộ phát hiện mặc định (Haar) dễ bỏ sót mặt nghiêng/xa và biển số VN → luôn xem lại bằng mắt; Tuần 2 nên dùng model YOLO cho mặt/biển số.
- **Các ngưỡng là giá trị khởi điểm** (QualityGate, nhiễu Kalman): cần chỉnh khi phát lại clip thật.
- **Gradle wrapper** chưa tạo: chạy `gradle wrapper --gradle-version 9.6.0` một lần trong `core_engine/`.
- **Cần cả nhóm chốt:** tên contracts (hiện FramePacket/SpatialObject/HazardAlert, tài liệu Pipeline dùng DetectionFrame/DepthResult/Alert); ai tích hợp QualityGate vào app.

## Kế hoạch Tuần 2 (TV4)
1. Ghép kết quả YOLO với Depth theo thời điểm trong Ring Buffer; lấy phân vị 25 vùng lõi khung → d_horiz.
2. Risk Scorer (loại vật × khoảng cách × TTC × hướng, chọn hướng né, cooldown, ngắt lời).
3. Step Memory cho ổ gà / bậc xuống ra khỏi khung hình.
4. Unit test cho Risk Scorer; phát lại clip H1–H4 để chỉnh ngưỡng.
