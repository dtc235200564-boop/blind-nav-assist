# Hệ thống Hỗ trợ Di chuyển Thông minh cho Người Khiếm thị

Thị giác máy tính trên Android (Android-First).

## Cấu trúc
```
contracts/     Định dạng dữ liệu chung (JSON Schema): FramePacket, SpatialObject, HazardAlert
ai_pipeline/   TV1 (Detection) & TV2 (Depth, Calibration): Python
android_app/   TV3: App Android (Kotlin)
core_engine/   TV4: Logic an toàn, Kotlin thuần (RingBuffer, QualityGate, Watchdog, Kalman2D)
evaluation/    TV4: Kịch bản & video test H1–H4
scripts/       Script tiện ích dùng chung
```

## Luồng dữ liệu
```
Camera + IMU ─► FramePacket ─► YOLO + Depth ─► SpatialObject[] ─► core_engine ─► HazardAlert ─► Âm thanh / Rung
```

## Thành viên
| | Phụ trách |
|---|---|
| TV1: Triệu Văn Đại | AI Detection, Dataset & Model Export |
| TV2: Hứa Minh Thái | Depth Estimation, Calibration & Kinematics |
| TV3: Tạ Ngọc Dương | Android Platform & Eyes-Free UX |
| TV4: Lý Trọng Nhân | Core Engine, Safety Watchdog & QA |

## Bắt đầu
```bash
git clone <URL-repo>
pip install jsonschema
python scripts/validate_contracts.py
```

Đọc [CONTRIBUTING.md](CONTRIBUTING.md) trước khi push.
